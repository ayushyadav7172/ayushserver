'use strict';

const { test, describe, before, after } = require('node:test');
const assert = require('node:assert/strict');
const http = require('http');
const express = require('express');
const path = require('path');
const fs = require('fs');
const zlib = require('zlib');
const { DatabaseManager } = require('../../database/database');
const { createTransferRouter } = require('../../transfer-routes');

describe('Transfer Studio Direct Storage Security & Penetration Tests', () => {
  let server;
  let baseUrl;
  let dbManager;
  let currentAuthRole = null; // 'admin' | 'guest' | null (unauthenticated)

  const fixturesDir = path.join(__dirname, '..', 'fixtures');
  const testDbPath = path.join(fixturesDir, `transfer-sec-${Date.now()}.db`);
  const testStorageDir = path.join(fixturesDir, `test-storage-tree-${Date.now()}`);
  const subFolder = path.join(testStorageDir, 'documents');
  const testFile1 = path.join(testStorageDir, 'readme.txt');
  const testFile2 = path.join(subFolder, 'secret.pdf');

  before(async () => {
    // Setup test directory tree
    if (!fs.existsSync(fixturesDir)) {
      fs.mkdirSync(fixturesDir, { recursive: true });
    }
    fs.mkdirSync(subFolder, { recursive: true });
    fs.writeFileSync(testFile1, 'Hello World Direct Storage Phone');
    fs.writeFileSync(testFile2, '%PDF-1.4 Mock Document Content Here');

    // Setup DB and register an admin user so hasAnyAdmin() is true
    dbManager = new DatabaseManager(testDbPath);
    dbManager.init();
    dbManager.createUser({ username: 'admin', role: 'admin', passwordHash: 'mock', salt: 'mock' });

    const app = express();
    app.use(express.json());

    // Mock auth middleware simulating session or token authentication
    app.use((req, res, next) => {
      if (currentAuthRole === 'admin') {
        req.user = { userId: 'admin_1', username: 'admin', role: 'admin' };
      } else if (currentAuthRole === 'guest') {
        req.user = { userId: 'guest_1', username: 'guest_user', role: 'guest' };
      } else {
        req.user = null; // unauthenticated
      }
      next();
    });

    const allowedRoots = [testStorageDir, '/sdcard', process.env.HOME].filter(Boolean);

    function mockAssertPathAllowed(targetPath, label = 'Path') {
      if (!targetPath || typeof targetPath !== 'string' || targetPath.includes('\0') || /%00/i.test(targetPath)) {
        const err = new Error(`${label} contains invalid characters or traversal.`);
        err.status = 403;
        throw err;
      }
      const resolved = path.resolve(targetPath);
      const isAllowed = allowedRoots.some(r => resolved === r || resolved.startsWith(r + path.sep));
      if (!isAllowed) {
        const err = new Error(`${label} is outside allowed storage roots.`);
        err.status = 403;
        throw err;
      }
      return resolved;
    }

    function mockRequireAdminAccess() {
      return (req, res, next) => {
        if (req.user && req.user.role === 'admin') return next();
        if (req.user && req.user.role === 'guest') {
          return res.status(403).json({ success: false, error: 'Access denied: Local server storage and administration are restricted to Admin.' });
        }
        if (!dbManager.hasAnyAdmin()) return next();
        return res.status(401).json({ success: false, error: 'Authentication required: Please log in with admin credentials.' });
      };
    }

    const router = createTransferRouter({
      databaseManager: dbManager,
      getLocalIP: () => '127.0.0.1',
      formatBytes: (b) => `${b} B`,
      serverPort: 3000,
      requireAdminAccess: mockRequireAdminAccess,
      assertPathAllowed: mockAssertPathAllowed,
      getAllowedParent: (p) => (path.dirname(p) !== p ? path.dirname(p) : null),
      getAllowedRootsForUi: () => allowedRoots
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
    // Cleanup temporary files
    [testDbPath, `${testDbPath}-wal`, `${testDbPath}-shm`].forEach((f) => {
      if (fs.existsSync(f)) {
        try { fs.unlinkSync(f); } catch (e) {}
      }
    });
    if (fs.existsSync(testStorageDir)) {
      try { fs.rmSync(testStorageDir, { recursive: true, force: true }); } catch (e) {}
    }
  });

  // ==================== ATTACK VECTOR 1: UNAUTHENTICATED INTRUSION ====================
  test('Security Attack: Unauthenticated request to /storage/browse is blocked with 401', async () => {
    currentAuthRole = null; // No user logged in
    const res = await fetch(`${baseUrl}/api/transfer/storage/browse?path=${encodeURIComponent(testStorageDir)}`);
    assert.equal(res.status, 401, 'Unauthenticated user must receive 401');
    const body = await res.json();
    assert.equal(body.success, false);
    assert.match(body.error, /Authentication required/i);
  });

  test('Security Attack: Unauthenticated request to /storage/file is blocked with 401', async () => {
    currentAuthRole = null;
    const res = await fetch(`${baseUrl}/api/transfer/storage/file?path=${encodeURIComponent(testFile1)}`);
    assert.equal(res.status, 401, 'Unauthenticated user must receive 401');
    const body = await res.json();
    assert.equal(body.success, false);
    assert.match(body.error, /Authentication required/i);
  });

  test('Security Attack: Unauthenticated request to /storage/zip is blocked with 401', async () => {
    currentAuthRole = null;
    const res = await fetch(`${baseUrl}/api/transfer/storage/zip?path=${encodeURIComponent(testStorageDir)}`);
    assert.equal(res.status, 401, 'Unauthenticated user must receive 401');
    const body = await res.json();
    assert.equal(body.success, false);
    assert.match(body.error, /Authentication required/i);
  });

  // ==================== ATTACK VECTOR 2: GUEST ROLE PRIVILEGE ESCALATION ====================
  test('Security Attack: Authenticated Guest user trying to browse storage is blocked with 403 Forbidden', async () => {
    currentAuthRole = 'guest'; // Guest user attempting to peek storage
    const res = await fetch(`${baseUrl}/api/transfer/storage/browse?path=${encodeURIComponent(testStorageDir)}`);
    assert.equal(res.status, 403, 'Guest user must be forbidden (403)');
    const body = await res.json();
    assert.equal(body.success, false);
    assert.match(body.error, /Access denied.*restricted to Admin/i);
  });

  test('Security Attack: Authenticated Guest user trying to download a file is blocked with 403 Forbidden', async () => {
    currentAuthRole = 'guest';
    const res = await fetch(`${baseUrl}/api/transfer/storage/file?path=${encodeURIComponent(testFile1)}`);
    assert.equal(res.status, 403, 'Guest user must be forbidden (403)');
    const body = await res.json();
    assert.equal(body.success, false);
    assert.match(body.error, /Access denied.*restricted to Admin/i);
  });

  test('Security Attack: Authenticated Guest user trying to download a folder ZIP is blocked with 403 Forbidden', async () => {
    currentAuthRole = 'guest';
    const res = await fetch(`${baseUrl}/api/transfer/storage/zip?path=${encodeURIComponent(testStorageDir)}`);
    assert.equal(res.status, 403, 'Guest user must be forbidden (403)');
    const body = await res.json();
    assert.equal(body.success, false);
    assert.match(body.error, /Access denied.*restricted to Admin/i);
  });

  // ==================== ATTACK VECTOR 3: DIRECTORY TRAVERSAL & INJECTION ====================
  test('Security Attack: Directory traversal /etc is blocked with 403 Forbidden', async () => {
    currentAuthRole = 'admin'; // Even admin cannot break out of allowed roots
    const res = await fetch(`${baseUrl}/api/transfer/storage/browse?path=/etc`);
    assert.equal(res.status, 403, 'Traversing outside storage roots must yield 403');
    const body = await res.json();
    assert.equal(body.success, false);
    assert.match(body.error, /outside allowed storage roots/i);
  });

  test('Security Attack: Relative path traversal ../../../etc/passwd is blocked with 403 Forbidden', async () => {
    currentAuthRole = 'admin';
    const res = await fetch(`${baseUrl}/api/transfer/storage/file?path=../../../../etc/passwd`);
    assert.equal(res.status, 403, 'Relative path traversal must yield 403');
    const body = await res.json();
    assert.equal(body.success, false);
    assert.match(body.error, /outside allowed storage roots/i);
  });

  test('Security Attack: Null-byte injection is blocked with 403 Forbidden', async () => {
    currentAuthRole = 'admin';
    const res = await fetch(`${baseUrl}/api/transfer/storage/browse?path=${encodeURIComponent(testStorageDir + '%00/etc')}`);
    assert.equal(res.status, 403, 'Null byte injection must yield 403');
  });

  // ==================== LEGITIMATE ADMIN ACCESS & FUNCTIONALITY ====================
  test('Admin Access: Successfully browse phone storage directory', async () => {
    currentAuthRole = 'admin';
    const res = await fetch(`${baseUrl}/api/transfer/storage/browse?path=${encodeURIComponent(testStorageDir)}`);
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.success, true);
    assert.equal(body.currentDir, testStorageDir);
    assert.ok(Array.isArray(body.items));
    assert.equal(body.items.length, 2, 'Should contain documents folder and readme.txt');

    const folderItem = body.items.find(i => i.name === 'documents');
    assert.ok(folderItem);
    assert.equal(folderItem.isDirectory, true);

    const fileItem = body.items.find(i => i.name === 'readme.txt');
    assert.ok(fileItem);
    assert.equal(fileItem.isDirectory, false);
    assert.ok(fileItem.size > 0);
  });

  test('Admin Access: 1-Click download of single file with correct stream headers', async () => {
    currentAuthRole = 'admin';
    const res = await fetch(`${baseUrl}/api/transfer/storage/file?path=${encodeURIComponent(testFile1)}`);
    assert.equal(res.status, 200);
    assert.equal(res.headers.get('content-type'), 'application/octet-stream');
    assert.match(res.headers.get('content-disposition'), /attachment; filename\*=UTF-8''readme\.txt/);

    const content = await res.text();
    assert.equal(content, 'Hello World Direct Storage Phone');
  });

  test('Admin Access: On-the-fly streaming ZIP download of entire folder produces valid ZIP archive', async () => {
    currentAuthRole = 'admin';
    const res = await fetch(`${baseUrl}/api/transfer/storage/zip?path=${encodeURIComponent(testStorageDir)}`);
    assert.equal(res.status, 200);
    assert.equal(res.headers.get('content-type'), 'application/zip');
    assert.match(res.headers.get('content-disposition'), /\.zip/);

    const zipBuffer = Buffer.from(await res.arrayBuffer());
    assert.ok(zipBuffer.length > 50, 'ZIP buffer should contain valid bytes');

    // Verify standard ZIP header (0x04034b50 -> 'PK\x03\x04')
    assert.equal(zipBuffer[0], 0x50);
    assert.equal(zipBuffer[1], 0x4b);
    assert.equal(zipBuffer[2], 0x03);
    assert.equal(zipBuffer[3], 0x04);

    // Verify it contains both files using string scanning or central directory
    const zipString = zipBuffer.toString('binary');
    assert.ok(zipString.includes('readme.txt'), 'ZIP must contain readme.txt');
    assert.ok(zipString.includes('documents/secret.pdf'), 'ZIP must contain documents/secret.pdf');
  });

  test('Admin Access: ZIP download preserves file metadata (timestamps, unix permissions)', async () => {
    currentAuthRole = 'admin';
    const res = await fetch(`${baseUrl}/api/transfer/storage/zip?path=${encodeURIComponent(testStorageDir)}`);
    assert.equal(res.status, 200);
    const zipBuffer = Buffer.from(await res.arrayBuffer());

    // Locate Central Directory Header (0x02014b50)
    const cdSig = Buffer.from([0x50, 0x4b, 0x01, 0x02]);
    const cdIdx = zipBuffer.indexOf(cdSig);
    assert.ok(cdIdx !== -1, 'Central directory header must be present');

    const versionMadeBy = zipBuffer.readUInt16LE(cdIdx + 4);
    assert.equal(versionMadeBy, 0x0314, 'Version made by should be Unix (0x03) + ZIP 2.0 (0x14)');

    const dosTime = zipBuffer.readUInt16LE(cdIdx + 12);
    const dosDate = zipBuffer.readUInt16LE(cdIdx + 14);
    assert.ok(dosTime > 0, 'DOS time must be valid non-zero');
    assert.ok(dosDate > 0, 'DOS date must be valid non-zero');

    const fnLen = zipBuffer.readUInt16LE(cdIdx + 28);
    const extraLen = zipBuffer.readUInt16LE(cdIdx + 30);
    assert.ok(extraLen >= 9, 'Extra field must include Info-ZIP extended timestamp (at least 9 bytes)');

    const extraField = zipBuffer.slice(cdIdx + 46 + fnLen, cdIdx + 46 + fnLen + extraLen);
    assert.equal(extraField.readUInt16LE(0), 0x5455, 'Extra field header ID must be 0x5455 (UT / Extended Timestamp)');
    assert.equal(extraField.readUInt8(4), 0x01, 'Extra field flag must indicate modification time present');
    const mtimeSec = extraField.readUInt32LE(5);
    assert.ok(mtimeSec > 1700000000, 'Modification timestamp must be a valid recent Unix epoch time');
  });

  // ==================== ERROR BOUNDARY CHECKS ====================
  test('Admin Access: Missing path returns 400 Bad Request', async () => {
    currentAuthRole = 'admin';
    const res = await fetch(`${baseUrl}/api/transfer/storage/file`);
    assert.equal(res.status, 400);
    const body = await res.json();
    assert.equal(body.success, false);
  });

  test('Admin Access: Requesting non-existent file returns 404', async () => {
    currentAuthRole = 'admin';
    const nonExistent = path.join(testStorageDir, 'non-existent-file.bin');
    const res = await fetch(`${baseUrl}/api/transfer/storage/file?path=${encodeURIComponent(nonExistent)}`);
    assert.equal(res.status, 404);
  });

  test('Admin Access: Calling /storage/file on a directory returns 400 with helpful error', async () => {
    currentAuthRole = 'admin';
    const res = await fetch(`${baseUrl}/api/transfer/storage/file?path=${encodeURIComponent(subFolder)}`);
    assert.equal(res.status, 400);
    const body = await res.json();
    assert.match(body.error, /directory.*zip/i);
  });

  test('Admin Access: Calling /storage/zip on a file returns 400 with helpful error', async () => {
    currentAuthRole = 'admin';
    const res = await fetch(`${baseUrl}/api/transfer/storage/zip?path=${encodeURIComponent(testFile1)}`);
    assert.equal(res.status, 400);
    const body = await res.json();
    assert.match(body.error, /file.*file/i);
  });

  test('Safety Guard: Attempting to download root storage /sdcard as ZIP is rejected with 400', async () => {
    currentAuthRole = 'admin';
    const res = await fetch(`${baseUrl}/api/transfer/storage/zip?path=/sdcard`);
    assert.equal(res.status, 400);
    const body = await res.json();
    assert.equal(body.success, false);
    assert.match(body.error, /root phone storage/i);
  });

  test('Safety Guard: Attempting to download Android system folder as ZIP is rejected with 400', async () => {
    currentAuthRole = 'admin';
    const res = await fetch(`${baseUrl}/api/transfer/storage/zip?path=/sdcard/Android`);
    assert.equal(res.status, 400);
    const body = await res.json();
    assert.equal(body.success, false);
    assert.match(body.error, /Android system folder/i);
  });
});
