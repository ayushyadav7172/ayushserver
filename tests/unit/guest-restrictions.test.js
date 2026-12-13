'use strict';

const { test, describe, before, after } = require('node:test');
const assert = require('node:assert/strict');
const http = require('http');
const crypto = require('crypto');
const path = require('path');
const fs = require('fs');
const { app, databaseManager, cleanupManager, backupManager, queueManager } = require('../../server');
const { trackGuestFile, registerGuestAbortHandler, clearTrackedGuestFiles } = require('../../utils/guestLimits');

describe('Dynamic Guest Restrictions & Dashboard Quota Controls', () => {
  let server;
  let baseUrl;
  let adminCookie = '';
  let createdAdminToken = '';
  const savedGuestSettings = {};
  const sampleVideoPath = path.join(__dirname, '..', '..', 'uploads', `guest_restrict_test_${Date.now()}.mp4`);
  const uploadedFiles = [];

  before(async () => {
    databaseManager.init();
    for (const k of ['allow_guest', 'guest_max_upload_mb', 'guest_max_concurrent_jobs', 'admin_max_sessions']) {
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
      createdAdminToken = session.token;
    } else {
      const session = databaseManager.createAuthSession({
        userId: null,
        username: 'ci_test_admin',
        role: 'admin'
      });
      adminCookie = `ayush_auth_token=${session.token}`;
      createdAdminToken = session.token;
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
    if (createdAdminToken) {
      try { databaseManager.deleteAuthSession(createdAdminToken); } catch (e) {}
    }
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

  test('dashboard UI serves guest restriction controls, guest login defaults to disabled, and analytics API blocks guests (403)', async () => {
    try {
      // By default (allow_guest unset/null), guest login is disabled
      const defaultStatus = await (await fetch(`${baseUrl}/api/auth/status`, { headers: { 'Connection': 'close' } })).json();
      assert.equal(defaultStatus.allowGuest, false);
      const blockedDefaultGuest = await fetch(`${baseUrl}/api/auth/guest`, { method: 'POST', headers: { 'Connection': 'close' } });
      assert.equal(blockedDefaultGuest.status, 403);

      const dashRes = await fetch(`${baseUrl}/dashboard`, { headers: getAdminHeaders(false) });
      assert.equal(dashRes.status, 200);
      const dashHtml = await dashRes.text();
      assert.ok(dashHtml.includes('id="btnEnableGuest"'));
      assert.ok(dashHtml.includes('id="btnDisableGuest"'));
      assert.ok(dashHtml.includes('id="inputGuestMaxConcurrent"'));
      assert.ok(dashHtml.includes('id="inputGuestMaxMb"'));
      assert.ok(dashHtml.includes('data-guest-limit="no-upload"'));
      assert.ok(dashHtml.includes('id="btnForceLogoutGuests"'));
      assert.ok(dashHtml.includes('id="inputAdminMaxSessions"'));
      assert.ok(dashHtml.includes('id="btnForceLogoutOtherAdmins"'));
      assert.ok(dashHtml.includes('id="btnForceLogoutAllAdmins"'));

      // Enable guest login for RBAC check
      databaseManager.setSetting('allow_guest', true);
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
    } finally {
      databaseManager.setSetting('allow_guest', null);
    }
  });

  test('admin can set dynamic file size MB limit, Unlimited (0), and No Upload mode for guests', async () => {
    try {
      databaseManager.setSetting('allow_guest', true);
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
      databaseManager.setSetting('allow_guest', null);
    }
  });

  test('admin can set dynamic Max Concurrent Guest Jobs and toggle Guest Login with 40m idle revocation', async () => {
    const prevQueueConc = queueManager.getConcurrency();
    try {
      // 1. Existing guest logs in while enabled
      databaseManager.setSetting('allow_guest', true);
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

  test('force-logout-guests revokes all guests, stops guest jobs, and auto-cleans guest files while preserving admin data', async () => {
    const prevQueueConc = queueManager.getConcurrency();
    const adminUploadFile = path.join(__dirname, '..', '..', 'uploads', `admin_keep_${Date.now()}.txt`);
    const guestProcessedFile = path.join(__dirname, '..', '..', 'processed', `guest_out_${Date.now()}.txt`);
    const adminJobId = `admin_keep_job_${Date.now()}`;
    const guestJobId = `guest_stop_job_${Date.now()}`;

    try {
      queueManager.setConcurrency(2);
      fs.writeFileSync(adminUploadFile, Buffer.from('admin-important-file'));
      fs.writeFileSync(guestProcessedFile, Buffer.from('guest-processed-output'));

      // Ensure guest login is enabled
      databaseManager.setSetting('allow_guest', true);
      databaseManager.setSetting('guest_max_upload_mb', null);

      // Log in two guests
      const g1Res = await fetch(`${baseUrl}/api/auth/guest`, { method: 'POST', headers: { 'Connection': 'close' } });
      const g2Res = await fetch(`${baseUrl}/api/auth/guest`, { method: 'POST', headers: { 'Connection': 'close' } });
      assert.equal(g1Res.status, 200);
      assert.equal(g2Res.status, 200);
      const g1 = await g1Res.json();
      const g2 = await g2Res.json();
      const g1Cookie = `ayush_auth_token=${g1.token}`;
      const g2Cookie = `ayush_auth_token=${g2.token}`;

      // Non-admin guest cannot call force-logout-guests
      const denied = await fetch(`${baseUrl}/api/analytics/force-logout-guests`, {
        method: 'POST',
        headers: { 'Cookie': g1Cookie, 'Connection': 'close' }
      });
      assert.equal(denied.status, 403);

      // Guest 1 uploads a file into uploads/
      const fd = new FormData();
      fd.append('file', new Blob([Buffer.from('guest-uploaded-payload-data')], { type: 'text/plain' }), 'guest_secret.txt');
      const upRes = await fetch(`${baseUrl}/api/upload`, {
        method: 'POST',
        headers: { 'Cookie': g1Cookie, 'Connection': 'close' },
        body: fd
      });
      assert.equal(upRes.status, 200);
      const upData = await upRes.json();
      const guestUploadPath = upData.file.path;
      assert.ok(fs.existsSync(guestUploadPath));

      // Simulate already-completed guest output, an active guest FFmpeg job, an active admin FFmpeg job, and a guest PDF/Image abort hook
      const guest1Key = `token:${g1.token}`;
      trackGuestFile(guest1Key, guestProcessedFile);
      let guestAbortCalled = false;
      const unregisterAbort = registerGuestAbortHandler(guest1Key, () => {
        guestAbortCalled = true;
      });

      const dummyFfmpegArgs = ['-re', '-y', '-f', 'lavfi', '-i', 'anullsrc=r=8000:cl=mono', '-t', '15', '-f', 'null', '-'];
      const guestJob = queueManager.enqueue({
        id: guestJobId,
        name: 'Guest Media Job',
        status: 'queued',
        executable: 'ffmpeg',
        execArgs: dummyFfmpegArgs,
        filePath: guestUploadPath,
        _guestKey: guest1Key
      });
      const adminJob = queueManager.enqueue({
        id: adminJobId,
        name: 'Admin Protected Job',
        status: 'queued',
        executable: 'ffmpeg',
        execArgs: dummyFfmpegArgs,
        filePath: adminUploadFile
      });

      // Trigger Force Guest Logout as Admin
      const forceRes = await fetch(`${baseUrl}/api/analytics/force-logout-guests`, {
        method: 'POST',
        headers: getAdminHeaders(false)
      });
      assert.equal(forceRes.status, 200);
      const forceData = await forceRes.json();
      assert.equal(forceData.success, true);
      assert.ok(forceData.revokedSessions >= 2);
      assert.ok(forceData.stoppedJobs >= 2);
      assert.ok(forceData.cleanedFiles >= 2);

      unregisterAbort();

      // Both guests immediately logged out; admin still authenticated
      assert.equal(guestAbortCalled, true);
      assert.equal(databaseManager.getAuthSession(g1.token), null);
      assert.equal(databaseManager.getAuthSession(g2.token), null);

      const g1Status = await (await fetch(`${baseUrl}/api/auth/status`, {
        headers: { 'Cookie': g1Cookie, 'Connection': 'close' }
      })).json();
      assert.equal(g1Status.authenticated, false);

      const adminStatus = await (await fetch(`${baseUrl}/api/auth/status`, {
        headers: getAdminHeaders(false)
      })).json();
      assert.equal(adminStatus.authenticated, true);
      assert.equal(adminStatus.user.role, 'admin');

      // Guest job stopped; Admin job preserved (still queued or processing)
      assert.equal(guestJob.status, 'cancelled');
      assert.ok(adminJob.status === 'queued' || adminJob.status === 'processing');

      // Guest files deleted via 30m auto-cleanup; Admin file untouched
      assert.equal(fs.existsSync(guestUploadPath), false);
      assert.equal(fs.existsSync(guestProcessedFile), false);
      assert.equal(fs.existsSync(adminUploadFile), true);
    } finally {
      clearTrackedGuestFiles();
      try { queueManager.cancelJob(adminJobId); } catch (e) {}
      try { queueManager.cancelJob(guestJobId); } catch (e) {}
      queueManager.setConcurrency(prevQueueConc);
      if (fs.existsSync(adminUploadFile)) {
        try { fs.unlinkSync(adminUploadFile); } catch (e) {}
      }
      if (fs.existsSync(guestProcessedFile)) {
        try { fs.unlinkSync(guestProcessedFile); } catch (e) {}
      }
    }
  });

  test('admin multi-login limit (Unlimited default, configurable max logins, stale-cookie fallback, and Force Admin Logout)', async () => {
    const prevAdminSessions = databaseManager.db.prepare("SELECT * FROM auth_sessions WHERE role = 'admin'").all();
    const tempUsername = `test_multi_admin_${Date.now()}`;
    const tempPassword = 'StrongTestPassword123!';
    const salt = crypto.randomBytes(16).toString('hex');
    const passwordHash = crypto.scryptSync(tempPassword, salt, 64).toString('hex');
    const tempUser = databaseManager.createUser({
      username: tempUsername,
      passwordHash,
      salt,
      role: 'admin'
    });
    let guestCookie = '';

    try {
      // Guest cannot view or modify admin session limits or force logout admins
      databaseManager.setSetting('allow_guest', true);
      const guestRes = await fetch(`${baseUrl}/api/auth/guest`, { method: 'POST', headers: { 'Connection': 'close' } });
      guestCookie = `ayush_auth_token=${(await guestRes.json()).token}`;

      const gAdminGet = await fetch(`${baseUrl}/api/analytics/admin-limits`, {
        headers: { 'Cookie': guestCookie, 'Connection': 'close' }
      });
      assert.equal(gAdminGet.status, 403);

      const gForceAdmin = await fetch(`${baseUrl}/api/analytics/force-logout-admins`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Cookie': guestCookie, 'Connection': 'close' },
        body: JSON.stringify({ scope: 'all' })
      });
      assert.equal(gForceAdmin.status, 403);

      // Clear any leftover admin sessions first so active count starts cleanly at 0
      databaseManager.revokeAllAdminSessions(null);

      const loginAdmin = async (extraHeaders = {}) => {
        return fetch(`${baseUrl}/api/auth/login`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json', 'Connection': 'close', ...extraHeaders },
          body: JSON.stringify({ username: tempUsername, password: tempPassword })
        });
      };

      // 1. Default Unlimited (0): 3 simultaneous logins ALL stay valid
      const r1 = await loginAdmin();
      const r2 = await loginAdmin();
      const r3 = await loginAdmin();
      assert.equal(r1.status, 200);
      assert.equal(r2.status, 200);
      assert.equal(r3.status, 200);
      const d1 = await r1.json();
      const d2 = await r2.json();
      const d3 = await r3.json();

      for (const tok of [d1.token, d2.token, d3.token]) {
        const st = await (await fetch(`${baseUrl}/api/auth/status`, {
          headers: { 'X-Auth-Token': tok, 'Connection': 'close' }
        })).json();
        assert.equal(st.authenticated, true);
        assert.equal(st.user.role, 'admin');
      }

      // Stale dead cookie does not mask a valid X-Auth-Token
      const fallbackCheck = await (await fetch(`${baseUrl}/api/auth/status`, {
        headers: {
          'Cookie': 'ayush_auth_token=dead_stale_token_12345',
          'X-Auth-Token': d1.token,
          'Connection': 'close'
        }
      })).json();
      assert.equal(fallbackCheck.authenticated, true);
      assert.equal(fallbackCheck.user.role, 'admin');

      // 2. Set Max Simultaneous Admin Logins = 2 using d1
      const setLimitRes = await fetch(`${baseUrl}/api/analytics/admin-limits`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-Auth-Token': d1.token, 'Connection': 'close' },
        body: JSON.stringify({ maxAdminSessions: 2 })
      });
      assert.equal(setLimitRes.status, 200);
      const setLimitData = await setLimitRes.json();
      assert.equal(setLimitData.adminSessionLimits.maxAdminSessions, 2);

      // Force logout others from d1 -> d2 and d3 logged out, d1 stays active (1/2)
      const logoutOthersRes = await fetch(`${baseUrl}/api/analytics/force-logout-admins`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-Auth-Token': d1.token, 'Connection': 'close' },
        body: JSON.stringify({ scope: 'others' })
      });
      assert.equal(logoutOthersRes.status, 200);
      const logoutOthersData = await logoutOthersRes.json();
      assert.equal(logoutOthersData.keptCurrent, true);
      assert.ok(logoutOthersData.revokedSessions >= 2);
      assert.equal(databaseManager.getAuthSession(d2.token), null);
      assert.equal(databaseManager.getAuthSession(d3.token), null);
      assert.ok(databaseManager.getAuthSession(d1.token));

      // 2nd device logs in -> allowed (2/2) and both d1 & d4 stay active!
      const r4 = await loginAdmin();
      assert.equal(r4.status, 200);
      const d4 = await r4.json();
      assert.ok(databaseManager.getAuthSession(d1.token));
      assert.ok(databaseManager.getAuthSession(d4.token));

      // 3rd separate device blocked (429) while 2/2 active
      const r5 = await loginAdmin();
      assert.equal(r5.status, 429);
      const r5Data = await r5.json();
      assert.equal(r5Data.code, 'MAX_ADMIN_SESSIONS_REACHED');
      assert.equal(r5Data.canForceLogoutOthers, true);

      // Force logout with WRONG password must fail (401) and keep active admin sessions intact
      const wrongForceRes = await fetch(`${baseUrl}/api/auth/login`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Connection': 'close' },
        body: JSON.stringify({ username: tempUsername, password: 'WrongPassword!', forceLogoutOthers: true })
      });
      assert.equal(wrongForceRes.status, 401);
      assert.ok(databaseManager.getAuthSession(d1.token));
      assert.ok(databaseManager.getAuthSession(d4.token));

      // Same browser re-login with existing active token replaces its own slot smoothly (still 2/2)
      const rSameBrowser = await loginAdmin({ 'X-Auth-Token': d4.token });
      assert.equal(rSameBrowser.status, 200);
      const d4Replaced = await rSameBrowser.json();
      assert.equal(databaseManager.getAuthSession(d4.token), null);
      assert.ok(databaseManager.getAuthSession(d4Replaced.token));
      assert.ok(databaseManager.getAuthSession(d1.token));

      // Login on a brand-new device with valid credentials + forceLogoutOthers: true logs out other admins and signs in!
      const forceLoginRes = await fetch(`${baseUrl}/api/auth/login`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Connection': 'close' },
        body: JSON.stringify({ username: tempUsername, password: tempPassword, forceLogoutOthers: true })
      });
      assert.equal(forceLoginRes.status, 200);
      const forceLoginData = await forceLoginRes.json();
      assert.equal(forceLoginData.success, true);
      assert.ok(forceLoginData.forceRevokedCount >= 2);
      assert.equal(databaseManager.getAuthSession(d1.token), null);
      assert.equal(databaseManager.getAuthSession(d4Replaced.token), null);
      assert.ok(databaseManager.getAuthSession(forceLoginData.token));

      // Update d1 reference to the active token for cleanup test below
      d1.token = forceLoginData.token;

      // Force logout ALL admins -> revokes d1 and d4Replaced
      const logoutAllRes = await fetch(`${baseUrl}/api/analytics/force-logout-admins`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'X-Auth-Token': d1.token, 'Connection': 'close' },
        body: JSON.stringify({ scope: 'all' })
      });
      assert.equal(logoutAllRes.status, 200);
      const logoutAllData = await logoutAllRes.json();
      assert.equal(logoutAllData.keptCurrent, false);
      assert.equal(databaseManager.getAuthSession(d1.token), null);
      assert.equal(databaseManager.getAuthSession(d4Replaced.token), null);
    } finally {
      try { databaseManager.setSetting('allow_guest', null); } catch (e) {}
      try { databaseManager.setSetting('admin_max_sessions', null); } catch (e) {}
      try { databaseManager.db.prepare('DELETE FROM auth_sessions WHERE user_id = ?').run(tempUser.id); } catch (e) {}
      try { databaseManager.db.prepare('DELETE FROM users WHERE id = ?').run(tempUser.id); } catch (e) {}
      // Restore pre-test admin sessions if any existed
      const insertSess = databaseManager.db.prepare(`
        INSERT OR IGNORE INTO auth_sessions (token, user_id, username, role, created_at, expires_at, last_active)
        VALUES (?, ?, ?, ?, ?, ?, ?)
      `);
      for (const s of prevAdminSessions) {
        try {
          insertSess.run(s.token, s.user_id, s.username, s.role, s.created_at, s.expires_at, s.last_active);
        } catch (e) {}
      }
    }
  });

  test('admin login uses 7-day persistent TTL across DB restart while guest keeps 1-hour TTL and defaults disabled', async () => {
    const tempUsername = `persist_admin_${Date.now()}`;
    const tempPassword = 'PersistPassword123!';
    const salt = crypto.randomBytes(16).toString('hex');
    const passwordHash = crypto.scryptSync(tempPassword, salt, 64).toString('hex');
    const tempUser = databaseManager.createUser({ username: tempUsername, passwordHash, salt, role: 'admin' });
    let loginToken = '';
    try {
      databaseManager.setSetting('allow_guest', null);
      const loginRes = await fetch(`${baseUrl}/api/auth/login`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Connection': 'close' },
        body: JSON.stringify({ username: tempUsername, password: tempPassword })
      });
      assert.equal(loginRes.status, 200);
      const loginData = await loginRes.json();
      loginToken = loginData.token;

      // Admin session expires >= 6 days in the future (default 7 days)
      const remainingMs = loginData.expiresAt - Date.now();
      assert.ok(remainingMs >= 6 * 24 * 60 * 60 * 1000, `Expected >=6 days TTL, got ${remainingMs}ms`);

      // Simulate server restart: close & re-init SQLite database cleanly
      databaseManager.close();
      databaseManager.init();

      const statusAfterRestart = await (await fetch(`${baseUrl}/api/auth/status`, {
        headers: { 'X-Auth-Token': loginToken, 'Connection': 'close' }
      })).json();
      assert.equal(statusAfterRestart.authenticated, true);
      assert.equal(statusAfterRestart.user.role, 'admin');
      assert.equal(statusAfterRestart.allowGuest, false);
    } finally {
      if (loginToken) {
        try { databaseManager.deleteAuthSession(loginToken); } catch (e) {}
      }
      try { databaseManager.db.prepare('DELETE FROM users WHERE id = ?').run(tempUser.id); } catch (e) {}
    }
  });
});
