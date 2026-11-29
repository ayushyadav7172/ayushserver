'use strict';

const express = require('express');
const path = require('path');
const fs = require('fs');
const os = require('os');
const crypto = require('crypto');
const multer = require('multer');
const { streamZipDirectory } = require('./services/zip-archiver');

function createTransferRouter({
  databaseManager,
  getLocalIP,
  formatBytes,
  serverPort = 3000,
  requireAdminAccess,
  assertPathAllowed,
  getAllowedParent,
  getAllowedRootsForUi
}) {
  const router = express.Router();

  // Storage setup for Vault drop box (temporary offline fallback)
  const VAULT_DIR = path.join(__dirname, 'uploads', 'vault');
  if (!fs.existsSync(VAULT_DIR)) {
    fs.mkdirSync(VAULT_DIR, { recursive: true });
  }

  const vaultStorage = multer.diskStorage({
    destination: (req, file, cb) => cb(null, VAULT_DIR),
    filename: (req, file, cb) => {
      const ext = path.extname(file.originalname);
      const safeBase = path.basename(file.originalname, ext).replace(/[^a-zA-Z0-9_\-\.]/g, '_').slice(0, 50);
      const unique = crypto.randomBytes(8).toString('hex');
      cb(null, `${Date.now()}-${unique}-${safeBase}${ext}`);
    }
  });

  const uploadVault = multer({
    storage: vaultStorage,
    limits: { fileSize: 2 * 1024 * 1024 * 1024 } // 2GB limit for offline vault
  });

  // Active SSE peers map: peerId -> { id, name, type, room, ip, ua, res, pingTimer }
  const peers = new Map();

  // Active rooms registry (custom 6-digit codes and active timestamps)
  const activeRooms = new Map();

  function getPeersInRoom(room, excludePeerId = null) {
    const list = [];
    for (const [id, peer] of peers.entries()) {
      if (peer.room === room && id !== excludePeerId) {
        list.push({
          id: peer.id,
          name: peer.name,
          type: peer.type,
          room: peer.room,
          ip: peer.ip,
          connectedAt: peer.connectedAt
        });
      }
    }
    return list;
  }

  function broadcastToRoom(room, event, data, excludePeerId = null) {
    const payload = `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`;
    for (const [id, peer] of peers.entries()) {
      if (peer.room === room && id !== excludePeerId) {
        try {
          peer.res.write(payload);
        } catch (e) {
          // Connection likely closed
        }
      }
    }
  }

  function sendToPeer(peerId, event, data) {
    const peer = peers.get(peerId);
    if (!peer || !peer.res) return false;
    try {
      peer.res.write(`event: ${event}\ndata: ${JSON.stringify(data)}\n\n`);
      return true;
    } catch (e) {
      return false;
    }
  }

  // Periodic cleanup of expired vault files
  const cleanupTimer = setInterval(() => {
    try {
      if (databaseManager) {
        databaseManager.cleanupExpiredVaultShares();
      }
    } catch (err) {
      console.warn('[Transfer] Vault cleanup error:', err.message);
    }
  }, 5 * 60 * 1000);

  if (cleanupTimer.unref) {
    cleanupTimer.unref();
  }

  // ======================== SSE DISCOVERY & SIGNALING ========================

  router.get('/events', (req, res) => {
    const peerId = (req.query.peerId && String(req.query.peerId).trim()) || (crypto.randomUUID ? crypto.randomUUID() : crypto.randomBytes(16).toString('hex'));
    const deviceName = (req.query.deviceName && String(req.query.deviceName).trim().slice(0, 50)) || 'Unknown Device';
    const deviceType = (req.query.deviceType && String(req.query.deviceType).trim()) || 'mobile';
    const room = (req.query.room && String(req.query.room).trim().toLowerCase()) || 'lan';

    // Client IP detection
    const clientIp = (req.headers['x-forwarded-for'] || req.socket.remoteAddress || '').split(',')[0].trim();

    // Prevent socket idle timeout for long-lived SSE connections
    if (req.socket) {
      req.socket.setTimeout(0);
      req.socket.setNoDelay?.(true);
      req.socket.setKeepAlive?.(true);
    }

    // Prepare SSE headers
    res.setHeader('Content-Type', 'text/event-stream');
    res.setHeader('Cache-Control', 'no-cache, no-transform');
    res.setHeader('Connection', 'keep-alive');
    res.setHeader('X-Accel-Buffering', 'no');
    res.flushHeaders?.();

    // Advise browser client to wait 3s before retrying dropped connections
    res.write('retry: 3000\n\n');

    // If an existing peer with this ID exists, cleanly close the previous socket
    if (peers.has(peerId)) {
      const oldPeer = peers.get(peerId);
      if (oldPeer.pingTimer) clearInterval(oldPeer.pingTimer);
      try {
        oldPeer.res.end();
      } catch (e) {}
      peers.delete(peerId);
    }

    // Ping timer every 20 seconds
    const pingTimer = setInterval(() => {
      try {
        res.write(': ping\n\n');
      } catch (e) {
        clearInterval(pingTimer);
      }
    }, 20000);

    const peerInfo = {
      id: peerId,
      name: deviceName,
      type: deviceType,
      room,
      ip: clientIp,
      connectedAt: Date.now(),
      res,
      pingTimer
    };

    peers.set(peerId, peerInfo);

    // Track active room
    if (room !== 'lan') {
      activeRooms.set(room, Date.now());
    }

    // Send initial handshake to connecting peer
    const initialPeers = getPeersInRoom(room, peerId);
    res.write(`event: init\ndata: ${JSON.stringify({
      peerId,
      room,
      peers: initialPeers,
      serverTime: Date.now()
    })}\n\n`);

    // Notify other peers in this room that a new peer joined
    broadcastToRoom(room, 'peer-joined', {
      peer: {
        id: peerInfo.id,
        name: peerInfo.name,
        type: peerInfo.type,
        room: peerInfo.room,
        ip: peerInfo.ip
      }
    }, peerId);

    // Handle disconnect
    req.on('close', () => {
      clearInterval(pingTimer);
      // Only delete if this instance is still the registered peer connection
      if (peers.get(peerId) === peerInfo) {
        peers.delete(peerId);
        broadcastToRoom(room, 'peer-left', { peerId }, peerId);
      }
    });
  });

  // Relay WebRTC signaling messages (offer, answer, candidate, file-meta, accept, reject, etc.)
  router.post('/signal', express.json({ limit: '2mb' }), (req, res) => {
    const { from, to, type, payload } = req.body || {};

    if (!from || !to || !type) {
      return res.status(400).json({ success: false, error: 'Missing required signaling fields: from, to, type' });
    }

    const sent = sendToPeer(to, 'signal', {
      from,
      type,
      payload: payload || null,
      timestamp: Date.now()
    });

    if (!sent) {
      return res.status(404).json({ success: false, error: 'Target peer is offline or disconnected' });
    }

    res.json({ success: true });
  });

  // Get active peers in a room
  router.get('/peers', (req, res) => {
    const room = (req.query.room && String(req.query.room).trim().toLowerCase()) || 'lan';
    const exclude = req.query.exclude ? String(req.query.exclude).trim() : null;
    res.json({
      success: true,
      room,
      peers: getPeersInRoom(room, exclude)
    });
  });

  // Generate or join 6-digit room code
  router.post('/rooms', express.json(), (req, res) => {
    let roomCode = req.body && req.body.room ? String(req.body.room).trim().toLowerCase() : null;
    if (!roomCode) {
      // Generate a new 6-digit numeric room code
      roomCode = String(Math.floor(100000 + Math.random() * 900000));
    }
    activeRooms.set(roomCode, Date.now());

    const hostIp = typeof getLocalIP === 'function' ? getLocalIP() : 'localhost';
    const roomUrl = `http://${hostIp}:${serverPort}/transfer?room=${roomCode}`;

    res.json({
      success: true,
      room: roomCode,
      url: roomUrl
    });
  });

  // Get server network details (useful for QR code generation and direct LAN connection)
  router.get('/network-info', (req, res) => {
    const hostIp = typeof getLocalIP === 'function' ? getLocalIP() : 'localhost';
    res.json({
      success: true,
      ip: hostIp,
      port: serverPort,
      url: `http://${hostIp}:${serverPort}/transfer`
    });
  });

  // ======================== VAULT DROP BOX (OFFLINE ASYNC) ========================

  // Upload file to vault with 6-digit PIN and TTL
  router.post('/vault/upload', (req, res) => {
    uploadVault.single('file')(req, res, (err) => {
      if (err) {
        return res.status(400).json({ success: false, error: err.message || 'File upload failed' });
      }

      if (!req.file) {
        return res.status(400).json({ success: false, error: 'No file provided' });
      }

      try {
        const pin = req.body.pin ? String(req.body.pin).trim() : null;
        const ttlMinutes = req.body.ttlMinutes ? parseInt(req.body.ttlMinutes, 10) : 60;
        const maxDownloads = req.body.maxDownloads ? parseInt(req.body.maxDownloads, 10) : 1;
        const senderDevice = req.body.senderDevice ? String(req.body.senderDevice).trim() : 'Anonymous';

        const share = databaseManager.createVaultShare({
          originalName: req.file.originalname,
          storedFilename: req.file.filename,
          filePath: req.file.path,
          mimeType: req.file.mimetype,
          fileSize: req.file.size,
          pin,
          ttlMinutes,
          maxDownloads,
          senderDevice
        });

        res.json({
          success: true,
          share: {
            code: share.code,
            originalName: share.originalName,
            fileSize: share.fileSize,
            fileSizeFormatted: formatBytes ? formatBytes(share.fileSize) : `${(share.fileSize / 1024 / 1024).toFixed(2)} MB`,
            requiresPin: share.requiresPin,
            maxDownloads: share.maxDownloads,
            expiresAt: share.expiresAt,
            senderDevice: share.senderDevice
          }
        });
      } catch (saveErr) {
        // Cleanup uploaded file on DB error
        if (req.file && req.file.path && fs.existsSync(req.file.path)) {
          try { fs.unlinkSync(req.file.path); } catch (e) {}
        }
        res.status(500).json({ success: false, error: saveErr.message || 'Failed to save vault share' });
      }
    });
  });

  // Check vault share details before downloading
  router.get('/vault/:code', (req, res) => {
    const code = req.params.code;
    const share = databaseManager.getVaultShare(code);

    if (!share) {
      return res.status(404).json({ success: false, error: 'Share not found or expired' });
    }

    res.json({
      success: true,
      share: {
        code: share.code,
        originalName: share.originalName,
        fileSize: share.fileSize,
        fileSizeFormatted: formatBytes ? formatBytes(share.fileSize) : `${(share.fileSize / 1024 / 1024).toFixed(2)} MB`,
        mimeType: share.mimeType,
        requiresPin: share.requiresPin,
        maxDownloads: share.maxDownloads,
        downloadCount: share.downloadCount,
        senderDevice: share.senderDevice,
        expiresAt: share.expiresAt
      }
    });
  });

  // Download file from vault
  router.post('/vault/:code/download', express.json(), (req, res) => {
    const code = req.params.code;
    const pin = req.body && req.body.pin ? String(req.body.pin).trim() : null;

    const share = databaseManager.getVaultShare(code);
    if (!share) {
      return res.status(404).json({ success: false, error: 'Share not found or expired' });
    }

    if (share.requiresPin) {
      const pinValid = databaseManager.verifyVaultPin(code, pin);
      if (!pinValid) {
        return res.status(401).json({ success: false, error: 'Invalid PIN. Please check the PIN provided by the sender.' });
      }
    }

    if (!share.filePath || !fs.existsSync(share.filePath)) {
      databaseManager.deleteVaultShare(share.id);
      return res.status(404).json({ success: false, error: 'Stored file is missing or already removed' });
    }

    // Set streaming download headers
    res.setHeader('Content-Type', share.mimeType || 'application/octet-stream');
    res.setHeader('Content-Length', share.fileSize);
    res.setHeader('Content-Disposition', `attachment; filename="${encodeURIComponent(share.originalName)}"`);

    const stream = fs.createReadStream(share.filePath);
    stream.on('error', (err) => {
      if (!res.headersSent) {
        res.status(500).json({ success: false, error: 'Error reading file stream' });
      }
    });

    res.on('finish', () => {
      // Record download and auto-delete if max downloads reached
      try {
        databaseManager.recordVaultDownload(share.id);
      } catch (e) {
        console.warn('[Vault] Failed to record download:', e.message);
      }
    });

    stream.pipe(res);
  });

  // Delete vault share
  router.delete('/vault/:code', (req, res) => {
    const code = req.params.code;
    const deleted = databaseManager.deleteVaultShare(code);
    res.json({ success: !!deleted });
  });

  // ==================== DIRECT STORAGE EXPLORER & DOWNLOAD (ADMIN ONLY) ====================

  const adminAuthMiddleware = typeof requireAdminAccess === 'function'
    ? requireAdminAccess()
    : (req, res, next) => {
        if (req.user && req.user.role === 'admin') return next();
        if (req.user && req.user.role === 'guest') {
          return res.status(403).json({ success: false, error: 'Access denied: Local server storage and administration are restricted to Admin.' });
        }
        if (databaseManager && typeof databaseManager.hasAnyAdmin === 'function' && !databaseManager.hasAnyAdmin()) {
          return next();
        }
        return res.status(401).json({ success: false, error: 'Authentication required: Please log in with admin credentials.' });
      };

  const safeAssertPath = (targetPath, label = 'Path') => {
    if (typeof assertPathAllowed === 'function') {
      return assertPathAllowed(targetPath, label);
    }
    if (!targetPath || typeof targetPath !== 'string' || targetPath.includes('\0') || /%00/i.test(targetPath)) {
      const err = new Error(`${label} is invalid or outside allowed storage roots.`);
      err.status = 403;
      throw err;
    }
    const resolved = path.resolve(targetPath);
    const allowedRoots = ['/sdcard', '/storage', os.homedir()];
    const isInside = allowedRoots.some(r => resolved === r || resolved.startsWith(r + path.sep));
    if (!isInside) {
      const err = new Error(`${label} is outside allowed storage roots.`);
      err.status = 403;
      throw err;
    }
    return resolved;
  };

  // 1. Browse Storage Directory
  router.get('/storage/browse', adminAuthMiddleware, (req, res) => {
    try {
      const rawPath = (req.query.path || req.query.dir) ? String(req.query.path || req.query.dir).trim() : '';
      const allowedRoots = typeof getAllowedRootsForUi === 'function'
        ? getAllowedRootsForUi()
        : ['/sdcard', '/storage/emulated/0', os.homedir()].filter(d => {
            try { return fs.existsSync(d); } catch (e) { return false; }
          });
      const fallbackDir = ['/sdcard', '/storage/emulated/0', os.homedir()].find(d => {
        try { return d && fs.existsSync(d); } catch (e) { return false; }
      }) || allowedRoots[0] || os.homedir();

      let targetDir;
      if (!rawPath) {
        targetDir = fallbackDir;
      } else {
        try {
          targetDir = safeAssertPath(rawPath, 'Directory');
        } catch (pathErr) {
          return res.status(pathErr.status || 403).json({ success: false, error: pathErr.message });
        }
      }

      if (!fs.existsSync(targetDir)) {
        return res.status(404).json({ success: false, error: 'Directory does not exist' });
      }

      const dirStat = fs.statSync(targetDir);
      if (!dirStat.isDirectory()) {
        return res.status(400).json({ success: false, error: 'Specified path is a file, not a directory' });
      }

      let entries = [];
      try {
        entries = fs.readdirSync(targetDir, { withFileTypes: true });
      } catch (readErr) {
        return res.status(403).json({ success: false, error: `Permission denied reading directory: ${readErr.message}` });
      }

      const items = [];
      for (const ent of entries) {
        if (ent.name.startsWith('.')) continue; // ignore hidden files
        const fullPath = path.join(targetDir, ent.name);
        try {
          const itemStat = fs.statSync(fullPath);
          const isDir = itemStat.isDirectory();
          items.push({
            name: ent.name,
            isDirectory: isDir,
            path: fullPath,
            size: isDir ? 0 : itemStat.size,
            sizeFormatted: isDir ? '--' : (typeof formatBytes === 'function' ? formatBytes(itemStat.size) : `${itemStat.size} B`),
            mtime: itemStat.mtime.toISOString(),
            ext: isDir ? '' : path.extname(ent.name).toLowerCase()
          });
        } catch (e) {
          // Skip unreadable files or broken links
        }
      }

      items.sort((a, b) => {
        if (a.isDirectory && !b.isDirectory) return -1;
        if (!a.isDirectory && b.isDirectory) return 1;
        return a.name.localeCompare(b.name, undefined, { numeric: true, sensitivity: 'base' });
      });

      const parentDir = typeof getAllowedParent === 'function'
        ? getAllowedParent(targetDir)
        : (path.dirname(targetDir) !== targetDir ? path.dirname(targetDir) : null);

      res.json({
        success: true,
        currentDir: targetDir,
        parentDir,
        allowedRoots,
        items
      });
    } catch (err) {
      res.status(500).json({ success: false, error: `Failed to browse storage: ${err.message}` });
    }
  });

  // 2. Direct 1-Click File Download
  router.get('/storage/file', adminAuthMiddleware, (req, res) => {
    try {
      const rawPath = (req.query.path || req.query.file) ? String(req.query.path || req.query.file).trim() : '';
      if (!rawPath) {
        return res.status(400).json({ success: false, error: 'Path query parameter is required' });
      }

      let filePath;
      try {
        filePath = safeAssertPath(rawPath, 'File');
      } catch (pathErr) {
        return res.status(pathErr.status || 403).json({ success: false, error: pathErr.message });
      }

      if (!fs.existsSync(filePath)) {
        return res.status(404).json({ success: false, error: 'Requested file does not exist' });
      }

      const stat = fs.statSync(filePath);
      if (!stat.isFile()) {
        return res.status(400).json({ success: false, error: 'Target is a directory. Use /api/transfer/storage/zip to download folders.' });
      }

      const fileName = path.basename(filePath);
      res.setHeader('Content-Type', 'application/octet-stream');
      res.setHeader('Content-Length', stat.size);
      res.setHeader('Content-Disposition', `attachment; filename*=UTF-8''${encodeURIComponent(fileName)}`);

      const stream = fs.createReadStream(filePath);
      stream.on('error', (err) => {
        if (!res.headersSent) {
          res.status(500).json({ success: false, error: `Error streaming file: ${err.message}` });
        }
      });
      stream.pipe(res);
    } catch (err) {
      if (!res.headersSent) {
        res.status(500).json({ success: false, error: `Download error: ${err.message}` });
      }
    }
  });

  // 3. Direct Folder Download as ZIP (Pure Node on-the-fly streaming)
  router.get('/storage/zip', adminAuthMiddleware, async (req, res) => {
    try {
      const rawPath = (req.query.path || req.query.dir) ? String(req.query.path || req.query.dir).trim() : '';
      if (!rawPath) {
        return res.status(400).json({ success: false, error: 'Path query parameter is required' });
      }

      let folderPath;
      try {
        folderPath = safeAssertPath(rawPath, 'Folder');
      } catch (pathErr) {
        return res.status(pathErr.status || 403).json({ success: false, error: pathErr.message });
      }

      // 1. Root storage protection: Do not allow whole-device root storage zipping
      const resolvedTarget = path.resolve(folderPath);
      const protectedRoots = ['/sdcard', '/storage/emulated/0', '/storage/self/primary', '/storage', '/', os.homedir(), process.env.HOME].filter(Boolean);
      const isRootTarget = protectedRoots.some(r => {
        try {
          return resolvedTarget === r || (fs.existsSync(r) && fs.realpathSync(resolvedTarget) === fs.realpathSync(r));
        } catch (e) {
          return resolvedTarget === r;
        }
      });

      if (isRootTarget) {
        return res.status(400).json({
          success: false,
          error: 'Cannot download entire root phone storage as ZIP. Please open a specific subfolder (e.g. Download, Documents) to download as ZIP.'
        });
      }

      // 2. Android system folder protection: Do not allow zipping system Android folder
      const folderName = path.basename(resolvedTarget);
      if (folderName.toLowerCase() === 'android' || resolvedTarget.toLowerCase().endsWith('/android')) {
        return res.status(400).json({
          success: false,
          error: 'Cannot download Android system folder as ZIP.'
        });
      }

      if (!fs.existsSync(folderPath)) {
        return res.status(404).json({ success: false, error: 'Requested directory does not exist' });
      }

      const stat = fs.statSync(folderPath);
      if (!stat.isDirectory()) {
        return res.status(400).json({ success: false, error: 'Target is a file. Use /api/transfer/storage/file to download files.' });
      }

      const zipFileName = `${folderName || 'folder'}.zip`;

      res.setHeader('Content-Type', 'application/zip');
      res.setHeader('Content-Disposition', `attachment; filename*=UTF-8''${encodeURIComponent(zipFileName)}`);

      await streamZipDirectory(folderPath, res);
    } catch (err) {
      if (!res.headersSent) {
        res.status(500).json({ success: false, error: `Failed to create ZIP: ${err.message}` });
      }
    }
  });

  return router;
}

module.exports = {
  createTransferRouter
};
