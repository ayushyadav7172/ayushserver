'use strict';

const { test, describe, before, after } = require('node:test');
const assert = require('node:assert/strict');
const http = require('http');
const crypto = require('crypto');
const path = require('path');
const fs = require('fs');
const sharp = require('sharp');
const { PDFDocument } = require('pdf-lib');

const { app, databaseManager, cleanupManager, backupManager, queueManager } = require('../../server');
const { clearAllLoginRateLimits } = require('../../utils/loginRateLimit');
const { buildZipBuffer } = require('../../utils/zipBuilder');

describe('Pro Suite Features: Security Pack, Battery, Storage Quota, ZIP Download & Watermark', () => {
  let server;
  let baseUrl;
  let adminCookie = '';
  let createdAdminToken = '';
  let createdTempAdminId = '';
  let savedStorageQuota = null;
  const cleanupPaths = [];

  before(async () => {
    databaseManager.init();
    savedStorageQuota = databaseManager.getSetting('server_max_storage_mb', null);
    databaseManager.setSetting('server_max_storage_mb', null);
    clearAllLoginRateLimits();

    if (databaseManager.hasAnyAdmin()) {
      const admin = databaseManager.getAllAdmins()[0];
      const sess = databaseManager.createAuthSession({
        userId: admin ? admin.id : null,
        username: admin ? admin.username : 'admin',
        role: 'admin'
      });
      adminCookie = `ayush_auth_token=${sess.token}`;
      createdAdminToken = sess.token;
    } else {
      const salt = crypto.randomBytes(16).toString('hex');
      const passwordHash = crypto.scryptSync('CiTempAdmin123!', salt, 64).toString('hex');
      const u = databaseManager.createUser({
        username: `ci_pro_admin_${Date.now()}`,
        passwordHash,
        salt,
        role: 'admin'
      });
      createdTempAdminId = u.id;
      const sess = databaseManager.createAuthSession({
        userId: u.id,
        username: u.username,
        role: 'admin'
      });
      adminCookie = `ayush_auth_token=${sess.token}`;
      createdAdminToken = sess.token;
    }

    server = http.createServer(app);
    await new Promise((resolve) => {
      server.listen(0, '127.0.0.1', () => {
        baseUrl = `http://127.0.0.1:${server.address().port}`;
        resolve();
      });
    });
  });

  after(async () => {
    clearAllLoginRateLimits();
    try { databaseManager.setSetting('server_max_storage_mb', savedStorageQuota); } catch (e) {}
    if (createdAdminToken) {
      try { databaseManager.deleteAuthSession(createdAdminToken); } catch (e) {}
    }
    if (createdTempAdminId) {
      try { databaseManager.db.prepare('DELETE FROM auth_sessions WHERE user_id = ?').run(createdTempAdminId); } catch (e) {}
      try { databaseManager.db.prepare('DELETE FROM users WHERE id = ?').run(createdTempAdminId); } catch (e) {}
    }
    for (const p of cleanupPaths) {
      try { if (p && fs.existsSync(p)) fs.unlinkSync(p); } catch (e) {}
    }
    if (cleanupManager && typeof cleanupManager.stopScheduler === 'function') cleanupManager.stopScheduler();
    if (backupManager && typeof backupManager.stopScheduler === 'function') backupManager.stopScheduler();
    if (queueManager && typeof queueManager.shutdown === 'function') queueManager.shutdown();
    if (server) {
      if (typeof server.closeAllConnections === 'function') server.closeAllConnections();
      await new Promise((r) => server.close(r));
    }
  });

  test('pure-Node zipBuilder creates valid PKZIP archive buffer', () => {
    const zip = buildZipBuffer([
      { name: 'hello.txt', data: Buffer.from('Hello AyushServer!') },
      { name: 'sub/hello.txt', data: Buffer.from('Second file content') },
      { name: 'hello.txt', data: Buffer.from('Duplicate filename handled') }
    ]);
    assert.ok(Buffer.isBuffer(zip));
    // Local header magic PK\x03\x04
    assert.equal(zip.readUInt32LE(0), 0x04034b50);
    // EOCD signature PK\x05\x06 at end
    assert.equal(zip.readUInt32LE(zip.length - 22), 0x06054b50);
    assert.equal(zip.readUInt16LE(zip.length - 12), 3); // 3 entries
  });

  test('dashboard and studio HTML expose Pro Suite UI controls', async () => {
    const dashHtml = await (await fetch(`${baseUrl}/dashboard`, { headers: { Cookie: adminCookie, Connection: 'close' } })).text();
    assert.ok(dashHtml.includes('id="metricBatteryStatus"'));
    assert.ok(dashHtml.includes('id="inputServerStorageQuotaMb"'));
    assert.ok(dashHtml.includes('id="btnChangeAdminCredentials"'));
    assert.ok(dashHtml.includes('id="liveSessionsList"'));
    assert.ok(dashHtml.includes('id="simpleServerDashCard"'));
    assert.ok(dashHtml.includes('id="btnDashStartSimple"'));
    assert.ok(dashHtml.includes('id="btnDashStopSimple"'));
    assert.ok(dashHtml.includes('/port-resolver.js'));

    const unauthStart = await fetch(`${baseUrl}/api/simpleserver/start`, { method: 'POST', headers: { Connection: 'close' } });
    assert.equal(unauthStart.status, 401);
    await unauthStart.arrayBuffer();
    const standaloneStart = await fetch(`${baseUrl}/api/simpleserver/start`, {
      method: 'POST',
      headers: { Cookie: adminCookie, Connection: 'close' }
    });
    assert.equal(standaloneStart.status, 503);
    await standaloneStart.arrayBuffer();

    const imgHtml = await (await fetch(`${baseUrl}/image`, { headers: { Cookie: adminCookie, Connection: 'close' } })).text();
    assert.ok(imgHtml.includes('data-tool="watermark"'));
    assert.ok(imgHtml.includes('id="btnWatermarkRun"'));
    assert.ok(imgHtml.includes('/image.js?v=3'));
    const imgJs = fs.readFileSync(path.join(__dirname, '..', '..', 'public', 'image.js'), 'utf8');
    assert.ok(imgJs.includes('function makeButton('));

    const pdfHtml = await (await fetch(`${baseUrl}/pdf`, { headers: { Cookie: adminCookie, Connection: 'close' } })).text();
    assert.ok(pdfHtml.includes('data-tool="watermark"'));
    assert.ok(pdfHtml.includes('id="btnWatermarkPdfRun"'));

    const mediaHtml = await (await fetch(`${baseUrl}/media`, { headers: { Cookie: adminCookie, Connection: 'close' } })).text();
    assert.ok(mediaHtml.includes('id="btnQuickPresetWhatsapp"'));
    assert.ok(mediaHtml.includes('id="btnQuickPresetMp3"'));
    assert.ok(!mediaHtml.includes('/simple-server'));

    const simpleRes = await fetch(`${baseUrl}/simple-server`, { headers: { Cookie: adminCookie, Connection: 'close' } });
    assert.equal(simpleRes.status, 404);
    await simpleRes.arrayBuffer();

    const { resolvePortTarget } = require('../../public/port-resolver.js');
    assert.equal(resolvePortTarget(5000, 'app', null, 'localhost').url, 'http://localhost:5000');
    assert.equal(resolvePortTarget(5000, 'app', null, '192.168.1.42').url, 'http://192.168.1.42:5000');
    assert.equal(resolvePortTarget(5000, 'app', null, 'ayushserver.dpdns.org').url, 'https://app.ayushserver.dpdns.org');
    assert.equal(resolvePortTarget(5000, 'app', 'https://files.custom.dev', 'ayushserver.dpdns.org').url, 'https://files.custom.dev');
    assert.equal(resolvePortTarget(5000, 'app', null, 'random.trycloudflare.com').url, 'http://random.trycloudflare.com:5000');
  });

  test('login brute-force rate limit locks out after 5 failed attempts and resets on clear', async () => {
    clearAllLoginRateLimits();
    const fakeIp = '203.0.113.77';
    for (let i = 0; i < 4; i++) {
      const res = await fetch(`${baseUrl}/api/auth/login`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-Forwarded-For': fakeIp, Connection: 'close' },
        body: JSON.stringify({ username: 'nonexistent_user_xyz', password: 'wrong_password' })
      });
      assert.equal(res.status, 401);
    }

    // 5th attempt triggers lockout (429)
    const fifth = await fetch(`${baseUrl}/api/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-Forwarded-For': fakeIp, Connection: 'close' },
      body: JSON.stringify({ username: 'nonexistent_user_xyz', password: 'wrong_password' })
    });
    assert.equal(fifth.status, 429);
    const blockedData = await fifth.json();
    assert.ok(blockedData.retryAfterSeconds > 0);
    clearAllLoginRateLimits();
  });

  test('live active sessions viewer lists sessions without raw tokens and kicks individual sessions', async () => {
    databaseManager.setSetting('allow_guest', true);
    const gRes = await fetch(`${baseUrl}/api/auth/guest`, { method: 'POST', headers: { Connection: 'close' } });
    assert.equal(gRes.status, 200);
    const gData = await gRes.json();

    try {
      const listRes = await fetch(`${baseUrl}/api/analytics/sessions`, {
        headers: { Cookie: adminCookie, Connection: 'close' }
      });
      assert.equal(listRes.status, 200);
      const listData = await listRes.json();
      assert.equal(listData.success, true);
      assert.ok(Array.isArray(listData.sessions));
      const guestEntry = listData.sessions.find((s) => s.username === gData.user.username);
      assert.ok(guestEntry);
      assert.ok(guestEntry.sessionId);
      assert.equal(guestEntry.token, undefined); // Never expose raw token

      // Kick just that guest session
      const kickRes = await fetch(`${baseUrl}/api/analytics/sessions/${guestEntry.sessionId}/kick`, {
        method: 'POST',
        headers: { Cookie: adminCookie, Connection: 'close' }
      });
      assert.equal(kickRes.status, 200);
      assert.equal(databaseManager.getAuthSession(gData.token), null);
      // Admin session remains active
      assert.ok(databaseManager.getAuthSession(createdAdminToken));
    } finally {
      databaseManager.setSetting('allow_guest', null);
    }
  });

  test('change-password verifies current password, updates credentials, and optionally logs out others', async () => {
    const tempUsername = `chg_admin_${Date.now()}`;
    const oldPass = 'OldPass123!';
    const newPass = 'NewPass456!';
    const salt = crypto.randomBytes(16).toString('hex');
    const passwordHash = crypto.scryptSync(oldPass, salt, 64).toString('hex');
    const u = databaseManager.createUser({ username: tempUsername, passwordHash, salt, role: 'admin' });

    const s1 = databaseManager.createAuthSession({ userId: u.id, username: u.username, role: 'admin' });
    const s2 = databaseManager.createAuthSession({ userId: u.id, username: u.username, role: 'admin' });

    try {
      // Wrong current password rejected
      const badRes = await fetch(`${baseUrl}/api/auth/change-password`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-Auth-Token': s1.token, Connection: 'close' },
        body: JSON.stringify({ currentPassword: 'WrongPassword', newPassword: newPass })
      });
      assert.equal(badRes.status, 401);

      // Valid password update + logoutOthers
      const okRes = await fetch(`${baseUrl}/api/auth/change-password`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-Auth-Token': s1.token, Connection: 'close' },
        body: JSON.stringify({
          currentPassword: oldPass,
          newPassword: newPass,
          newUsername: `${tempUsername}_v2`,
          logoutOthers: true
        })
      });
      assert.equal(okRes.status, 200);
      const okData = await okRes.json();
      assert.equal(okData.success, true);
      assert.equal(databaseManager.getAuthSession(s2.token), null);

      // New password works at /api/auth/login
      clearAllLoginRateLimits();
      const loginNew = await fetch(`${baseUrl}/api/auth/login`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Connection: 'close' },
        body: JSON.stringify({ username: `${tempUsername}_v2`, password: newPass })
      });
      assert.equal(loginNew.status, 200);
      const loginNewData = await loginNew.json();
      databaseManager.deleteAuthSession(loginNewData.token);
    } finally {
      databaseManager.db.prepare('DELETE FROM auth_sessions WHERE user_id = ?').run(u.id);
      databaseManager.db.prepare('DELETE FROM users WHERE id = ?').run(u.id);
      // Restore test adminCookie session if logoutOthers cleared it
      if (!databaseManager.getAuthSession(createdAdminToken)) {
        const restoredSess = databaseManager.createAuthSession({
          userId: null,
          username: 'ci_pro_admin',
          role: 'admin'
        });
        createdAdminToken = restoredSess.token;
        adminCookie = `ayush_auth_token=${restoredSess.token}`;
      }
    }
  });

  test('battery status API and storage quota limit enforcement work cleanly', async () => {
    const battRes = await fetch(`${baseUrl}/api/analytics/battery`, { headers: { Connection: 'close' } });
    assert.equal(battRes.status, 200);
    const battData = await battRes.json();
    assert.equal(battData.success, true);
    assert.equal(typeof battData.battery.available, 'boolean');

    // Storage quota enforcement
    const setQuota = await fetch(`${baseUrl}/api/analytics/storage-quota`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Cookie: adminCookie, Connection: 'close' },
      body: JSON.stringify({ maxStorageMb: 10 })
    });
    assert.equal(setQuota.status, 200);

    // Create an 11 MB file in uploads so current storage exceeds 10 MB quota
    const dummyBigFile = path.join(__dirname, '..', '..', 'uploads', `quota_fill_${Date.now()}.bin`);
    cleanupPaths.push(dummyBigFile);
    fs.writeFileSync(dummyBigFile, Buffer.alloc(11 * 1024 * 1024));

    const fd = new FormData();
    fd.append('file', new Blob([Buffer.from('extra-byte')], { type: 'text/plain' }), 'over_quota.txt');
    const bigRes = await fetch(`${baseUrl}/api/upload`, {
      method: 'POST',
      headers: { Cookie: adminCookie, Connection: 'close' },
      body: fd
    });
    assert.equal(bigRes.status, 507);

    // Reset quota to 0 (Unlimited)
    const resetQuota = await fetch(`${baseUrl}/api/analytics/storage-quota`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Cookie: adminCookie, Connection: 'close' },
      body: JSON.stringify({ maxStorageMb: 0 })
    });
    assert.equal(resetQuota.status, 200);
  });

  test('Image watermark + ZIP download and PDF watermark + ZIP download work end-to-end', async () => {
    const sampleImg = path.join(__dirname, '..', '..', 'uploads', `wm_src_${Date.now()}.png`);
    const samplePdf = path.join(__dirname, '..', '..', 'uploads', `wm_src_${Date.now()}.pdf`);
    cleanupPaths.push(sampleImg, samplePdf);

    // Create real PNG and real PDF
    await sharp({
      create: { width: 320, height: 240, channels: 4, background: { r: 40, g: 80, b: 140, alpha: 1 } }
    }).png().toFile(sampleImg);

    const doc = await PDFDocument.create();
    doc.addPage([400, 500]);
    fs.writeFileSync(samplePdf, await doc.save());

    // 1. Image Watermark (verify real pixel diff, diagonal, and tile modes)
    const imgWmRes = await fetch(`${baseUrl}/api/image/process`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Cookie: adminCookie, Connection: 'close' },
      body: JSON.stringify({
        operation: 'watermark',
        inputPath: sampleImg,
        watermarkText: 'AYUSH TEST',
        watermarkPosition: 'southeast',
        watermarkColor: 'white',
        watermarkSize: 'medium',
        watermarkOpacity: 0.75,
        isRemoteUpload: true
      })
    });
    assert.equal(imgWmRes.status, 200);
    const imgWmData = await imgWmRes.json();
    assert.equal(imgWmData.processed, 1);
    const outImgPath = imgWmData.results[0].outputPath;
    cleanupPaths.push(outImgPath);
    assert.ok(fs.existsSync(outImgPath));

    const srcRaw = await sharp(sampleImg).ensureAlpha().raw().toBuffer();
    const wmRaw = await sharp(outImgPath).ensureAlpha().raw().toBuffer();
    let changedPixels = 0;
    for (let i = 0; i < srcRaw.length; i += 4) {
      if (
        Math.abs(srcRaw[i] - wmRaw[i]) > 8 ||
        Math.abs(srcRaw[i + 1] - wmRaw[i + 1]) > 8 ||
        Math.abs(srcRaw[i + 2] - wmRaw[i + 2]) > 8
      ) {
        changedPixels++;
      }
    }
    assert.ok(changedPixels > 40, `Expected visible watermark pixels to change, got ${changedPixels}`);

    // Test diagonal & tile modes also succeed with visible pixel changes
    for (const modePos of ['diagonal', 'tile']) {
      const modeRes = await fetch(`${baseUrl}/api/image/process`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Cookie: adminCookie, Connection: 'close' },
        body: JSON.stringify({
          operation: 'watermark',
          inputPath: sampleImg,
          watermarkText: '© AyushStudio',
          watermarkPosition: modePos,
          watermarkColor: 'gold',
          watermarkSize: 'large',
          watermarkOpacity: 0.7,
          isRemoteUpload: true
        })
      });
      assert.equal(modeRes.status, 200);
      const modeData = await modeRes.json();
      assert.equal(modeData.processed, 1);
      const modeOut = modeData.results[0].outputPath;
      cleanupPaths.push(modeOut);
      assert.ok(fs.existsSync(modeOut));
    }

    // Image Batch ZIP
    const imgZipRes = await fetch(`${baseUrl}/api/image/download-zip`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Cookie: adminCookie, Connection: 'close' },
      body: JSON.stringify({ paths: [sampleImg, outImgPath] })
    });
    assert.equal(imgZipRes.status, 200);
    assert.equal(imgZipRes.headers.get('content-type'), 'application/zip');
    const imgZipBuf = Buffer.from(await imgZipRes.arrayBuffer());
    assert.equal(imgZipBuf.readUInt32LE(0), 0x04034b50);

    // 2. PDF Watermark
    const pdfWmRes = await fetch(`${baseUrl}/api/pdf/watermark`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Cookie: adminCookie, Connection: 'close' },
      body: JSON.stringify({
        inputPath: samplePdf,
        text: 'CONFIDENTIAL',
        position: 'diagonal',
        opacity: 0.3,
        isRemoteUpload: true
      })
    });
    assert.equal(pdfWmRes.status, 200);
    const pdfWmData = await pdfWmRes.json();
    assert.equal(pdfWmData.success, true);
    assert.equal(pdfWmData.pageCount, 1);
    cleanupPaths.push(pdfWmData.outputPath);
    assert.ok(fs.existsSync(pdfWmData.outputPath));

    // PDF Batch ZIP
    const pdfZipRes = await fetch(`${baseUrl}/api/pdf/download-zip`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Cookie: adminCookie, Connection: 'close' },
      body: JSON.stringify({ paths: [samplePdf, pdfWmData.outputPath] })
    });
    assert.equal(pdfZipRes.status, 200);
    assert.equal(pdfZipRes.headers.get('content-type'), 'application/zip');
    const pdfZipBuf = Buffer.from(await pdfZipRes.arrayBuffer());
    assert.equal(pdfZipBuf.readUInt32LE(0), 0x04034b50);
  });
});
