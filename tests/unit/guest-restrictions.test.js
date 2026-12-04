'use strict';

const { test, describe, before, after } = require('node:test');
const assert = require('node:assert/strict');
const http = require('http');
const path = require('path');
const fs = require('fs');
const { app, databaseManager, cleanupManager, backupManager, queueManager } = require('../../server');

describe('Dynamic Guest Restrictions & Dashboard Quota Controls', () => {
  let server;
  let baseUrl;
  let adminCookie = '';
  const savedGuestSettings = {};
  const sampleVideoPath = path.join(__dirname, '..', '..', 'uploads', `guest_restrict_test_${Date.now()}.mp4`);
  const uploadedFiles = [];

  before(async () => {
    databaseManager.init();
    for (const k of ['allow_guest', 'guest_max_upload_mb', 'guest_max_concurrent_jobs']) {
      savedGuestSettings[k] = databaseManager.getSetting(k, null);
      databaseManager.setSetting(k, null);
    }

    if (!fs.existsSync(sampleVideoPath)) {
      fs.writeFileSync(sampleVideoPath, Buffer.from('dummy-mp4-data'));
    }

    if (databaseManager.hasAnyAdmin()) {
      const admin = databaseManager.getAllAdmins()[0];
      const session = databaseManager.createAuthSession({
        userId: admin ? admin.id : null,
        username: admin ? admin.username : 'admin',
        role: 'admin'
      });
      adminCookie = `ayush_auth_token=${session.token}`;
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
    for (const p of [sampleVideoPath, ...uploadedFiles]) {
      try { if (p && fs.existsSync(p)) fs.unlinkSync(p); } catch (e) {}
    }
    for (const [k, v] of Object.entries(savedGuestSettings)) {
      try { databaseManager.setSetting(k, v); } catch (e) {}
    }
    if (cleanupManager && typeof cleanupManager.stopScheduler === 'function') cleanupManager.stopScheduler();
    if (backupManager && typeof backupManager.stopScheduler === 'function') backupManager.stopScheduler();
    if (queueManager && typeof queueManager.shutdown === 'function') queueManager.shutdown();
    if (server) {
      if (typeof server.closeAllConnections === 'function') server.closeAllConnections();
      await new Promise((r) => server.close(r));
    }
  });

  function getAdminHeaders(json = true) {
    const headers = { 'Connection': 'close' };
    if (json) headers['Content-Type'] = 'application/json';
    if (adminCookie) headers['Cookie'] = adminCookie;
    return headers;
  }

  test('dashboard UI serves guest restriction controls and analytics API blocks guests (403)', async () => {
    const dashRes = await fetch(`${baseUrl}/dashboard`, { headers: getAdminHeaders(false) });
    assert.equal(dashRes.status, 200);
    const dashHtml = await dashRes.text();
    assert.ok(dashHtml.includes('id="btnEnableGuest"'));
    assert.ok(dashHtml.includes('id="btnDisableGuest"'));
    assert.ok(dashHtml.includes('id="inputGuestMaxConcurrent"'));
    assert.ok(dashHtml.includes('id="inputGuestMaxMb"'));
    assert.ok(dashHtml.includes('data-guest-limit="no-upload"'));

    const guestRes = await fetch(`${baseUrl}/api/auth/guest`, { method: 'POST', headers: { 'Connection': 'close' } });
    assert.equal(guestRes.status, 200);
    const guestData = await guestRes.json();
    const guestCookie = `ayush_auth_token=${guestData.token}`;

    const forbiddenGet = await fetch(`${baseUrl}/api/analytics/guest-limits`, {
      headers: { 'Cookie': guestCookie, 'Connection': 'close' }
    });
    assert.equal(forbiddenGet.status, 403);

    const forbiddenPost = await fetch(`${baseUrl}/api/analytics/guest-limits`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Cookie': guestCookie, 'Connection': 'close' },
      body: JSON.stringify({ maxUploadMb: 500 })
    });
    assert.equal(forbiddenPost.status, 403);
  });

  test('admin can set dynamic file size MB limit, Unlimited (0), and No Upload mode for guests', async () => {
    try {
      const guestRes = await fetch(`${baseUrl}/api/auth/guest`, { method: 'POST', headers: { 'Connection': 'close' } });
      const guestData = await guestRes.json();
      const guestCookie = `ayush_auth_token=${guestData.token}`;

      const uploadForGuest = async (buf = Buffer.alloc(4096, 0xab)) => {
        const fd = new FormData();
        fd.append('file', new Blob([buf], { type: 'image/png' }), 'test.png');
        return fetch(`${baseUrl}/api/upload`, {
          method: 'POST',
          headers: { 'Cookie': guestCookie, 'Connection': 'close' },
          body: fd
        });
      };

      // 1. Custom 0.001 MB limit (~1 KB) blocks 4 KB upload with 413
      const tinyRes = await fetch(`${baseUrl}/api/analytics/guest-limits`, {
        method: 'POST',
        headers: getAdminHeaders(),
        body: JSON.stringify({ maxUploadMb: 0.001 })
      });
      assert.equal(tinyRes.status, 200);
      assert.equal((await uploadForGuest()).status, 413);

      // 2. Unlimited (0) allows 4 KB upload with 200
      const unlimRes = await fetch(`${baseUrl}/api/analytics/guest-limits`, {
        method: 'POST',
        headers: getAdminHeaders(),
        body: JSON.stringify({ maxUploadMb: 0 })
      });
      assert.equal(unlimRes.status, 200);
      const unlimData = await unlimRes.json();
      assert.equal(unlimData.guestLimits.isUnlimited, true);

      const okUpload = await uploadForGuest();
      assert.equal(okUpload.status, 200);
      const okJson = await okUpload.json();
      uploadedFiles.push(okJson.file.path);

      // 3. No Upload blocks both /api/upload (403) and direct PDF upload /api/pdf/unlock (403)
      const noUpRes = await fetch(`${baseUrl}/api/analytics/guest-limits`, {
        method: 'POST',
        headers: getAdminHeaders(),
        body: JSON.stringify({ maxUploadMb: 'no-upload' })
      });
      assert.equal(noUpRes.status, 200);
      const noUpData = await noUpRes.json();
      assert.equal(noUpData.guestLimits.isUploadBlocked, true);
      assert.equal(noUpData.guestLimits.maxUploadBytes, 0);

      assert.equal((await uploadForGuest(Buffer.from('ok'))).status, 403);

      const pdfFd = new FormData();
      pdfFd.append('file', new Blob([Buffer.from('%PDF-1.4\n')], { type: 'application/pdf' }), 'blocked.pdf');
      const blockedPdf = await fetch(`${baseUrl}/api/pdf/unlock`, {
        method: 'POST',
        headers: { 'Cookie': guestCookie, 'Connection': 'close' },
        body: pdfFd
      });
      assert.equal(blockedPdf.status, 403);

      // 4. Stats endpoint exposes live guestLimits with no-store headers
      const statsRes = await fetch(`${baseUrl}/api/analytics/stats`, { headers: getAdminHeaders(false) });
      assert.equal(statsRes.status, 200);
      assert.equal(statsRes.headers.get('cloudflare-cdn-cache-control'), 'no-store');
      const statsData = await statsRes.json();
      assert.equal(statsData.guestLimits.isUploadBlocked, true);
    } finally {
      databaseManager.setSetting('guest_max_upload_mb', null);
    }
  });

  test('admin can set dynamic Max Concurrent Guest Jobs and toggle Guest Login with 40m idle revocation', async () => {
    const prevQueueConc = queueManager.getConcurrency();
    try {
      // 1. Existing guest logs in while enabled
      const guestRes = await fetch(`${baseUrl}/api/auth/guest`, { method: 'POST', headers: { 'Connection': 'close' } });
      assert.equal(guestRes.status, 200);
      const guestData = await guestRes.json();
      const guestCookie = `ayush_auth_token=${guestData.token}`;

      // 2. Dynamic Max Concurrent Guest Jobs
      const badConc = await fetch(`${baseUrl}/api/analytics/guest-limits`, {
        method: 'POST',
        headers: getAdminHeaders(),
        body: JSON.stringify({ maxConcurrentJobs: 0 })
      });
      assert.equal(badConc.status, 400);

      const setConc = await fetch(`${baseUrl}/api/analytics/guest-limits`, {
        method: 'POST',
        headers: getAdminHeaders(),
        body: JSON.stringify({ maxConcurrentJobs: 2 })
      });
      assert.equal(setConc.status, 200);
      assert.equal((await setConc.json()).guestLimits.maxConcurrentJobs, 2);

      queueManager.setConcurrency(2);
      const guestKey = `token:${guestData.token}`;
      const fakeId1 = `guest_dyn_1_${Date.now()}`;
      const fakeId2 = `guest_dyn_2_${Date.now()}`;
      queueManager.activeJobs.set(fakeId1, { job: { id: fakeId1, status: 'processing', _guestKey: guestKey }, settled: false });
      queueManager.activeJobs.set(fakeId2, { job: { id: fakeId2, status: 'processing', _guestKey: guestKey }, settled: false });
      try {
        const blockedRes = await fetch(`${baseUrl}/api/process-direct`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json', 'Cookie': guestCookie, 'Connection': 'close' },
          body: JSON.stringify({ filePath: sampleVideoPath, operation: 'convert', options: { format: 'mp4' } })
        });
        assert.equal(blockedRes.status, 429);
      } finally {
        queueManager.activeJobs.delete(fakeId1);
        queueManager.activeJobs.delete(fakeId2);
      }

      // 3. Disable Guest Login -> new logins blocked (403), existing guest stays active temporarily
      const disRes = await fetch(`${baseUrl}/api/analytics/guest-limits`, {
        method: 'POST',
        headers: getAdminHeaders(),
        body: JSON.stringify({ allowGuest: false })
      });
      assert.equal(disRes.status, 200);
      assert.equal((await disRes.json()).guestLimits.allowGuest, false);

      const newBlocked = await fetch(`${baseUrl}/api/auth/guest`, { method: 'POST', headers: { 'Connection': 'close' } });
      assert.equal(newBlocked.status, 403);

      const activeCheck = await fetch(`${baseUrl}/api/auth/status`, {
        headers: { 'Cookie': guestCookie, 'Connection': 'close' }
      });
      const activeData = await activeCheck.json();
      assert.equal(activeData.authenticated, true);
      assert.equal(activeData.user.role, 'guest');

      // 4. Simulate 40 minutes of inactivity -> existing guest session revoked
      databaseManager.db.prepare('UPDATE auth_sessions SET last_active = ? WHERE token = ?')
        .run(Date.now() - (41 * 60 * 1000), guestData.token);

      const expiredCheck = await fetch(`${baseUrl}/api/auth/status`, {
        headers: { 'Cookie': guestCookie, 'Connection': 'close' }
      });
      const expiredData = await expiredCheck.json();
      assert.equal(expiredData.authenticated, false);
      assert.equal(databaseManager.getAuthSession(guestData.token), null);

      // 5. DB helper revokes only idle guest sessions and preserves active ones
      const activeGuest = databaseManager.createAuthSession({ username: 'guest_active', role: 'guest' });
      const idleGuest = databaseManager.createAuthSession({ username: 'guest_idle', role: 'guest' });
      databaseManager.db.prepare('UPDATE auth_sessions SET last_active = ? WHERE token = ?')
        .run(Date.now() - (41 * 60 * 1000), idleGuest.token);

      const revokedCount = databaseManager.revokeInactiveGuestSessions(40 * 60 * 1000);
      assert.ok(revokedCount >= 1);
      assert.equal(databaseManager.getAuthSession(idleGuest.token), null);
      assert.ok(databaseManager.getAuthSession(activeGuest.token));
      databaseManager.deleteAuthSession(activeGuest.token);

      // 6. Enable Guest Login again -> new guests allowed
      const enRes = await fetch(`${baseUrl}/api/analytics/guest-limits`, {
        method: 'POST',
        headers: getAdminHeaders(),
        body: JSON.stringify({ allowGuest: true })
      });
      assert.equal(enRes.status, 200);
      const guestAfterEnable = await fetch(`${baseUrl}/api/auth/guest`, { method: 'POST', headers: { 'Connection': 'close' } });
      assert.equal(guestAfterEnable.status, 200);
    } finally {
      queueManager.setConcurrency(prevQueueConc);
      databaseManager.setSetting('allow_guest', null);
      databaseManager.setSetting('guest_max_concurrent_jobs', null);
    }
  });
});
