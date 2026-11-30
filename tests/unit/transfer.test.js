'use strict';

const { test, describe, before, after } = require('node:test');
const assert = require('node:assert/strict');
const http = require('http');
const express = require('express');
const path = require('path');
const fs = require('fs');
const crypto = require('crypto');
const { DatabaseManager } = require('../../database/database');
const { createTransferRouter } = require('../../transfer-routes');

describe('Share & File Transfer Studio Unit Tests', () => {
  let server;
  let baseUrl;
  let dbManager;
  const testDbDir = path.join(__dirname, '..', 'fixtures');
  const testDbPath = path.join(testDbDir, `transfer-test-${Date.now()}.db`);
  const testVaultDir = path.join(__dirname, '..', '..', 'uploads', 'vault');

  before(async () => {
    if (!fs.existsSync(testDbDir)) {
      fs.mkdirSync(testDbDir, { recursive: true });
    }
    if (!fs.existsSync(testVaultDir)) {
      fs.mkdirSync(testVaultDir, { recursive: true });
    }

    dbManager = new DatabaseManager(testDbPath);
    dbManager.init();

    const app = express();
    app.use(express.json());

    const router = createTransferRouter({
      databaseManager: dbManager,
      getLocalIP: () => '192.168.1.50',
      formatBytes: (b) => `${b} B`,
      serverPort: 3000
    });

    app.use('/api/transfer', router);

    server = http.createServer(app);
    await new Promise((resolve) => {
      server.listen(0, '127.0.0.1', () => {
        const addr = server.address();
        baseUrl = `http://127.0.0.1:${addr.port}`;
        resolve();
      });
    });
  });

  after(async () => {
    if (server) {
      await new Promise((resolve) => server.close(resolve));
    }
    if (dbManager) {
      dbManager.close();
    }
    // Clean up test DB files
    [testDbPath, `${testDbPath}-wal`, `${testDbPath}-shm`].forEach((f) => {
      if (fs.existsSync(f)) {
        try { fs.unlinkSync(f); } catch (e) {}
      }
    });
  });

  // ======================== DATABASE VAULT UNIT TESTS ========================
  test('DatabaseManager: generateVaultCode produces 6-digit code', () => {
    const code = dbManager.generateVaultCode();
    assert.strictEqual(typeof code, 'string');
    assert.strictEqual(code.length, 6);
    assert.ok(/^\d{6}$/.test(code));
  });

  test('DatabaseManager: createVaultShare creates record and hashes PIN', () => {
    const share = dbManager.createVaultShare({
      originalName: 'report.pdf',
      storedFilename: '123-report.pdf',
      filePath: '/tmp/test.pdf',
      mimeType: 'application/pdf',
      fileSize: 2048,
      pin: '9876',
      ttlMinutes: 30,
      senderDevice: 'Pixel 8'
    });

    assert.ok(share.id);
    assert.ok(share.code);
    assert.strictEqual(share.originalName, 'report.pdf');
    assert.strictEqual(share.fileSize, 2048);
    assert.strictEqual(share.requiresPin, true);
    assert.strictEqual(share.senderDevice, 'Pixel 8');

    // Retrieve and verify PIN
    const fetched = dbManager.getVaultShare(share.code);
    assert.ok(fetched);
    assert.strictEqual(fetched.originalName, 'report.pdf');
    assert.strictEqual(fetched.requiresPin, true);

    const wrongPin = dbManager.verifyVaultPin(share.code, '1111');
    assert.strictEqual(wrongPin, false);

    const correctPin = dbManager.verifyVaultPin(share.code, '9876');
    assert.strictEqual(correctPin, true);

    // Clean up
    dbManager.deleteVaultShare(share.id);
    assert.strictEqual(dbManager.getVaultShare(share.code), null);
  });

  test('DatabaseManager: recordVaultDownload auto-deletes when max downloads reached', () => {
    const share = dbManager.createVaultShare({
      originalName: 'single-use.txt',
      storedFilename: 'single-use.txt',
      filePath: path.join(testVaultDir, 'single-use.txt'),
      fileSize: 10,
      maxDownloads: 1
    });

    // Write a tiny dummy file to disk
    fs.writeFileSync(share.filePath || path.join(testVaultDir, 'single-use.txt'), 'hello');

    // Download once
    const updated = dbManager.recordVaultDownload(share.id);
    assert.strictEqual(updated.download_count, 1);

    // After reaching max downloads (1), share is removed
    const after = dbManager.getVaultShare(share.code);
    assert.strictEqual(after, null);
  });

  // ======================== API ROUTE TESTS ========================
  test('GET /api/transfer/network-info returns server IP and port', async () => {
    const res = await fetch(`${baseUrl}/api/transfer/network-info`);
    assert.strictEqual(res.status, 200);
    const data = await res.json();
    assert.strictEqual(data.success, true);
    assert.strictEqual(data.ip, '192.168.1.50');
    assert.strictEqual(data.port, 3000);
  });

  test('POST /api/transfer/rooms generates a 6-digit room code', async () => {
    const res = await fetch(`${baseUrl}/api/transfer/rooms`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({})
    });
    assert.strictEqual(res.status, 200);
    const data = await res.json();
    assert.strictEqual(data.success, true);
    assert.strictEqual(typeof data.room, 'string');
    assert.strictEqual(data.room.length, 6);
  });

  test('GET /api/transfer/peers returns empty list for unoccupied room', async () => {
    const res = await fetch(`${baseUrl}/api/transfer/peers?room=emptyroom99`);
    assert.strictEqual(res.status, 200);
    const data = await res.json();
    assert.strictEqual(data.success, true);
    assert.deepStrictEqual(data.peers, []);
  });

  test('POST /api/transfer/signal returns 400 on missing required fields', async () => {
    const res = await fetch(`${baseUrl}/api/transfer/signal`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ from: 'peer1' }) // missing 'to' and 'type'
    });
    assert.strictEqual(res.status, 400);
    const data = await res.json();
    assert.strictEqual(data.success, false);
  });

  test('POST /api/transfer/signal returns 404 when target peer is offline', async () => {
    const res = await fetch(`${baseUrl}/api/transfer/signal`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        from: 'peer1',
        to: 'offline_peer_999',
        type: 'ping'
      })
    });
    assert.strictEqual(res.status, 404);
    const data = await res.json();
    assert.strictEqual(data.success, false);
    assert.match(data.error, /offline/i);
  });

  // ======================== VAULT DROP BOX LIFECYCLE TESTS ========================
  test('Vault Drop Box: Upload, check info, verify PIN, download, and auto-delete', async () => {
    const testContent = 'AyushServer Transfer Studio Test Content 2026';
    const boundary = '----WebKitFormBoundaryTest123456';
    const postData = [
      `--${boundary}`,
      'Content-Disposition: form-data; name="pin"',
      '',
      '4321',
      `--${boundary}`,
      'Content-Disposition: form-data; name="file"; filename="test-doc.txt"',
      'Content-Type: text/plain',
      '',
      testContent,
      `--${boundary}--`,
      ''
    ].join('\r\n');

    // 1. Upload to vault
    const uploadRes = await fetch(`${baseUrl}/api/transfer/vault/upload`, {
      method: 'POST',
      headers: {
        'Content-Type': `multipart/form-data; boundary=${boundary}`
      },
      body: postData
    });

    assert.strictEqual(uploadRes.status, 200);
    const uploadData = await uploadRes.json();
    assert.strictEqual(uploadData.success, true);
    assert.ok(uploadData.share.code);
    assert.strictEqual(uploadData.share.originalName, 'test-doc.txt');
    assert.strictEqual(uploadData.share.requiresPin, true);

    const shareCode = uploadData.share.code;

    // 2. Query file info without PIN
    const infoRes = await fetch(`${baseUrl}/api/transfer/vault/${shareCode}`);
    assert.strictEqual(infoRes.status, 200);
    const infoData = await infoRes.json();
    assert.strictEqual(infoData.success, true);
    assert.strictEqual(infoData.share.originalName, 'test-doc.txt');
    assert.strictEqual(infoData.share.requiresPin, true);

    // 3. Try to download with wrong PIN -> should fail 401
    const wrongPinRes = await fetch(`${baseUrl}/api/transfer/vault/${shareCode}/download`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pin: '0000' })
    });
    assert.strictEqual(wrongPinRes.status, 401);

    // 4. Download with correct PIN -> should succeed and stream content
    const correctPinRes = await fetch(`${baseUrl}/api/transfer/vault/${shareCode}/download`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ pin: '4321' })
    });
    assert.strictEqual(correctPinRes.status, 200);
    assert.strictEqual(correctPinRes.headers.get('content-disposition'), 'attachment; filename="test-doc.txt"');
    const downloadedText = await correctPinRes.text();
    assert.strictEqual(downloadedText, testContent);

    // 5. Check auto-delete on max downloads reached (single use)
    // Wait brief tick for finish handler
    await new Promise((r) => setTimeout(r, 100));
    const recheckRes = await fetch(`${baseUrl}/api/transfer/vault/${shareCode}`);
    assert.strictEqual(recheckRes.status, 404);
  });

  test('Vault Drop Box: Direct GET download for native browser download manager', async () => {
    const boundary = '----TestBoundary' + Date.now();
    const testContent = 'Direct GET test for browser download';
    const postData = [
      `--${boundary}`,
      'Content-Disposition: form-data; name="pin"',
      '',
      '5566',
      `--${boundary}`,
      'Content-Disposition: form-data; name="file"; filename="get-doc.txt"',
      'Content-Type: text/plain',
      '',
      testContent,
      `--${boundary}--`,
      ''
    ].join('\r\n');

    const uploadRes = await fetch(`${baseUrl}/api/transfer/vault/upload`, {
      method: 'POST',
      headers: { 'Content-Type': `multipart/form-data; boundary=${boundary}` },
      body: postData
    });

    const uploadData = await uploadRes.json();
    assert.strictEqual(uploadData.success, true);
    const code = uploadData.share.code;

    // Wrong PIN via GET
    const wrongGet = await fetch(`${baseUrl}/api/transfer/vault/${code}/download?pin=wrong`);
    assert.strictEqual(wrongGet.status, 401);

    // Correct PIN via GET (Native Browser Download URL)
    const correctGet = await fetch(`${baseUrl}/api/transfer/vault/${code}/download?pin=5566`);
    assert.strictEqual(correctGet.status, 200);
    assert.strictEqual(correctGet.headers.get('content-disposition'), 'attachment; filename="get-doc.txt"');
    const text = await correctGet.text();
    assert.strictEqual(text, testContent);
  });

  test('Turbo LAN Peer Stream: Upload and direct browser download stream', async () => {
    const boundary = '----PeerBoundary' + Date.now();
    const testContent = 'P2P Turbo direct stream payload';
    const transferId = 'test_xfer_' + Date.now();
    const postData = [
      `--${boundary}`,
      'Content-Disposition: form-data; name="file"; filename="p2p-test.mp4"',
      'Content-Type: video/mp4',
      '',
      testContent,
      `--${boundary}--`,
      ''
    ].join('\r\n');

    // 1. Upload peer stream
    const uploadRes = await fetch(`${baseUrl}/api/transfer/peer-stream/upload?transferId=${transferId}&senderName=AyushPhone`, {
      method: 'POST',
      headers: { 'Content-Type': `multipart/form-data; boundary=${boundary}` },
      body: postData
    });

    assert.strictEqual(uploadRes.status, 200);
    const uploadJson = await uploadRes.json();
    assert.strictEqual(uploadJson.success, true);
    assert.strictEqual(uploadJson.transferId, transferId);
    assert.strictEqual(uploadJson.filename, 'p2p-test.mp4');

    // 2. Download peer stream via native GET download link
    const dlRes = await fetch(`${baseUrl}/api/transfer/peer-stream/${transferId}/download`);
    assert.strictEqual(dlRes.status, 200);
    assert.strictEqual(dlRes.headers.get('content-disposition'), 'attachment; filename="p2p-test.mp4"');
    assert.strictEqual(dlRes.headers.get('content-type'), 'video/mp4');
    const received = await dlRes.text();
    assert.strictEqual(received, testContent);

    // 3. Auto-delete check after download finishes
    await new Promise((r) => setTimeout(r, 2200));
    const recheckRes = await fetch(`${baseUrl}/api/transfer/peer-stream/${transferId}/download`);
    assert.strictEqual(recheckRes.status, 404);
  });
});
