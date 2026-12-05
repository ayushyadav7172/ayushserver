'use strict';

const { test, describe, before, after } = require('node:test');
const assert = require('node:assert/strict');
const http = require('http');
const path = require('path');
const os = require('os');
const fs = require('fs');
const { app, cleanupManager, backupManager, queueManager } = require('../../server');
const { databaseManager } = require('../../database/database');

describe('API Integration: Server, Health, Analytics, Queue & Storage', () => {
  let server;
  let baseUrl;
  let testPort;
  let adminCookie = '';

  before(async () => {
    databaseManager.init();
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
        testPort = server.address().port;
        baseUrl = `http://127.0.0.1:${testPort}`;
        console.log(`[Integration Test] Server listening on ${baseUrl}`);
        resolve();
      });
    });
  });

  after(async () => {
    if (cleanupManager && typeof cleanupManager.stopScheduler === 'function') cleanupManager.stopScheduler();
    if (backupManager && typeof backupManager.stopScheduler === 'function') backupManager.stopScheduler();
    if (queueManager && typeof queueManager.shutdown === 'function') queueManager.shutdown();
    if (server) {
      if (typeof server.closeAllConnections === 'function') {
        server.closeAllConnections();
      }
      await new Promise(r => server.close(r));
    }
  });

  async function apiGet(route) {
    const headers = { 'Connection': 'close' };
    if (adminCookie) headers['Cookie'] = adminCookie;
    const res = await fetch(`${baseUrl}${route}`, { headers });
    const data = await res.json().catch(() => null);
    return { status: res.status, headers: res.headers, data };
  }

  async function apiPost(route, body = {}) {
    const headers = { 'Content-Type': 'application/json', 'Connection': 'close' };
    if (adminCookie) headers['Cookie'] = adminCookie;
    const res = await fetch(`${baseUrl}${route}`, {
      method: 'POST',
      headers,
      body: JSON.stringify(body)
    });
    const data = await res.json().catch(() => null);
    return { status: res.status, headers: res.headers, data };
  }

  test('GET / returns 200 and loads home dashboard without authentication', async () => {
    const res = await fetch(`${baseUrl}/`, { headers: { 'Connection': 'close' } });
    assert.equal(res.status, 200);
    const html = await res.text();
    assert.ok(html.includes('Termux Utility Studio'));
    assert.ok(html.includes('Simple HTTP Server'));
    assert.ok(html.includes('simpleServerCard'));
  });

  test('GET /dashboard returns 200 and serves HTML view; /docs is removed', async () => {
    const dashRes = await fetch(`${baseUrl}/dashboard`, { headers: { 'Connection': 'close' } });
    assert.equal(dashRes.status, 200);
    const dashHtml = await dashRes.text();
    assert.ok(dashHtml.includes('Live Analytics Dashboard'));

    const docsRes = await fetch(`${baseUrl}/docs`, { headers: { 'Connection': 'close' } });
    assert.equal(docsRes.status, 404, '/docs HTML webpage should be removed from Web UI');
  });

  test('GET /docs/openapi.yaml serves valid OpenAPI 3.1 specification', async () => {
    const res = await fetch(`${baseUrl}/docs/openapi.yaml`);
    assert.equal(res.status, 200);
    const yaml = await res.text();
    assert.ok(yaml.includes('openapi: 3.1.0'));
  });

  test('GET /api/health returns comprehensive system health status', async () => {
    const { status, data } = await apiGet('/api/health');
    assert.equal(status, 200);
    assert.ok(data.status);
    assert.ok(data.uptime);
    assert.ok(data.database);
    assert.ok(data.ffmpeg);
    assert.ok(data.memory);
    assert.ok(data.storage);
  });

  test('GET /api/health/live and GET /api/health/ready return readiness probes', async () => {
    const live = await apiGet('/api/health/live');
    assert.equal(live.status, 200);
    assert.equal(live.data.status, 'ok');

    const ready = await apiGet('/api/health/ready');
    assert.equal(ready.status, 200);
    assert.equal(ready.data.ready, true);
  });

  test('GET /api/analytics/stats and POST /api/analytics/clear-errors manages metrics and clears warnings', async () => {
    const { status, data } = await apiGet('/api/analytics/stats');
    assert.equal(status, 200);
    assert.ok(data.server);
    assert.ok(data.processing);
    assert.ok(data.ffmpeg);
    assert.ok(data.storage);
    assert.equal(typeof data.processing.totalJobs, 'number');

    const clearRes = await apiPost('/api/analytics/clear-errors');
    assert.equal(clearRes.status, 200);
    assert.equal(clearRes.data.success, true);

    const afterClear = await apiGet('/api/analytics/stats');
    assert.equal(afterClear.status, 200);
    assert.equal(afterClear.data.processing.recentErrors.length, 0);
  });

  test('GET and POST /api/queue/concurrency controls queue worker limits', async () => {
    const getStatus = await apiGet('/api/queue/status');
    assert.equal(getStatus.status, 200);
    assert.ok(getStatus.data.maxConcurrency >= 1);

    const updateRes = await apiPost('/api/queue/concurrency', { limit: 2 });
    assert.equal(updateRes.status, 200);
    assert.equal(updateRes.data.maxConcurrency, 2);

    // Invalid limit rejection
    const invalidRes = await apiPost('/api/queue/concurrency', { limit: 99 });
    assert.equal(invalidRes.status, 400);

    // Reset back to 1
    await apiPost('/api/queue/concurrency', { limit: 1 });
  });

  test('GET /api/cleanup/stats and POST /api/cleanup/run executes safe cleanup', async () => {
    const stats = await apiGet('/api/cleanup/stats');
    assert.equal(stats.status, 200);
    assert.ok(stats.data.tempUploads);
    assert.ok(stats.data.diskStorage);

    const runRes = await apiPost('/api/cleanup/run');
    assert.equal(runRes.status, 200);
    assert.equal(typeof runRes.data.totalDeleted, 'number');

    const retRes = await apiPost('/api/cleanup/retention', { minutes: 45 });
    assert.equal(retRes.status, 200);
    assert.equal(retRes.data.retentionMinutes, 45);
  });

  test('GET /api/backup/list and POST /api/backup/run executes atomic backup', async () => {
    const backupRes = await apiPost('/api/backup/run');
    assert.equal(backupRes.status, 200);
    assert.equal(backupRes.data.success, true);
    assert.ok(backupRes.data.backup.filename);
    assert.ok(backupRes.data.backup.checksumSha256);

    const listRes = await apiGet('/api/backup/list');
    assert.equal(listRes.status, 200);
    assert.ok(listRes.data.backups.length >= 1);
  });

  test('GET /api/browse lists safe phone directories and blocks traversal', async () => {
    const safeBrowsePath = process.env.HOME || __dirname;
    const browseRes = await apiGet(`/api/browse?path=${encodeURIComponent(safeBrowsePath)}`);
    assert.equal(browseRes.status, 200);
    assert.ok(Array.isArray(browseRes.data.items) || Array.isArray(browseRes.data.files));

    // Traversal rejection
    const escapeRes = await apiGet('/api/browse?path=/etc');
    assert.equal(escapeRes.status, 403);
  });

  test('GET /api/simpleserver-status returns local port 5000 status and subdomain config', async () => {
    const res = await apiGet('/api/simpleserver-status');
    assert.equal(res.status, 200);
    assert.equal(typeof res.data.online, 'boolean');
    assert.equal(res.data.port, 5000);
    assert.equal(typeof res.data.subdomain, 'string');
    assert.ok(res.data.subdomain.length > 0);
  });

  test('GET /api/port-status/:port validates port range and returns local TCP status', async () => {
    const validRes = await apiGet(`/api/port-status/${testPort}`);
    assert.equal(validRes.status, 200);
    assert.equal(validRes.data.port, testPort);
    assert.equal(validRes.data.online, true);

    const outOfRange = await apiGet('/api/port-status/99999');
    assert.equal(outOfRange.status, 400);

    const invalidStr = await apiGet('/api/port-status/3000abc');
    assert.equal(invalidStr.status, 400);
  });

  test('Mobile views serve scrollable CSS overrides and Cloudflare no-store headers', async () => {
    const [dashHtmlRes, dashCssRes, styleCssRes, loginHtmlRes, imageCssRes, pdfCssRes] = await Promise.all([
      fetch(`${baseUrl}/dashboard`, { headers: { 'Connection': 'close' } }),
      fetch(`${baseUrl}/dashboard.css`, { headers: { 'Connection': 'close' } }),
      fetch(`${baseUrl}/style.css`, { headers: { 'Connection': 'close' } }),
      fetch(`${baseUrl}/login`, { headers: { 'Connection': 'close' } }),
      fetch(`${baseUrl}/image.css`, { headers: { 'Connection': 'close' } }),
      fetch(`${baseUrl}/pdf.css`, { headers: { 'Connection': 'close' } })
    ]);

    assert.equal(dashHtmlRes.status, 200);
    assert.equal(dashHtmlRes.headers.get('cloudflare-cdn-cache-control'), 'no-store');
    assert.ok(String(dashHtmlRes.headers.get('cache-control')).includes('no-store'));
    const dashHtml = await dashHtmlRes.text();
    assert.ok(dashHtml.includes('/dashboard.css?v=3'));

    assert.equal(dashCssRes.status, 200);
    assert.equal(dashCssRes.headers.get('cloudflare-cdn-cache-control'), 'no-store');
    const dashCss = await dashCssRes.text();
    assert.ok(dashCss.includes('overflow-y: auto !important;'));
    assert.ok(dashCss.includes('height: auto !important;'));

    assert.equal(styleCssRes.status, 200);
    const styleCss = await styleCssRes.text();
    assert.ok(styleCss.includes('min-height: 0;'));
    assert.ok(styleCss.includes('overflow: visible !important;'));

    assert.equal(loginHtmlRes.status, 200);
    const loginHtml = await loginHtmlRes.text();
    assert.ok(loginHtml.includes('overflow-y: auto !important;'));

    assert.equal(imageCssRes.status, 200);
    const imageCss = await imageCssRes.text();
    assert.ok(imageCss.includes('-webkit-overflow-scrolling: touch;'));

    assert.equal(pdfCssRes.status, 200);
    const pdfCss = await pdfCssRes.text();
    assert.ok(pdfCss.includes('.pdf-explorer-foot-actions'));
  });

  test('GET /api/auth/status disables caching and restores session cookie via X-Auth-Token fallback', async () => {
    const prevAllowGuest = databaseManager.getSetting('allow_guest', null);
    databaseManager.setSetting('allow_guest', true);
    let guestToken = '';

    try {
      const guestRes = await apiPost('/api/auth/guest');
      assert.equal(guestRes.status, 200);
      assert.ok(guestRes.data.token);
      guestToken = guestRes.data.token;

      // Simulate browser reopen where cookie was cleared but localStorage X-Auth-Token survived
      const statusRes = await fetch(`${baseUrl}/api/auth/status`, {
        headers: {
          'X-Auth-Token': guestToken,
          'Connection': 'close'
        }
      });
      assert.equal(statusRes.status, 200);
      assert.ok(String(statusRes.headers.get('cache-control')).includes('no-store'));
      assert.equal(statusRes.headers.get('cloudflare-cdn-cache-control'), 'no-store');
      const setCookie = statusRes.headers.get('set-cookie') || '';
      assert.ok(setCookie.includes(`ayush_auth_token=${guestToken}`));

      const statusData = await statusRes.json();
      assert.equal(statusData.authenticated, true);
      assert.equal(statusData.user.role, 'guest');
    } finally {
      if (guestToken) {
        await fetch(`${baseUrl}/api/auth/logout`, {
          method: 'POST',
          headers: { 'X-Auth-Token': guestToken, 'Connection': 'close' }
        });
      }
      databaseManager.setSetting('allow_guest', prevAllowGuest);
    }
  });
});
