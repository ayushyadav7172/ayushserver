'use strict';

const { test, describe, before, after } = require('node:test');
const assert = require('node:assert/strict');
const http = require('http');
const fs = require('fs');
const path = require('path');
const os = require('os');

const { app } = require('../../server');
const {
  findExecutable,
  resolveToolExecutable,
  getSystemCapabilitiesAsync
} = require('../../utils/nativeTools');
const {
  isAndroidAppMode,
  setAndroidWakeLock,
  getAndroidBatteryStatus,
  getSafRoots,
  browseSafDirectory,
  stageSafFile,
  exportFileToSaf
} = require('../../utils/androidBridge');

describe('Android Capabilities, Native Tools & Bridge Integration', () => {
  let server;
  let baseUrl;

  before(async () => {
    await new Promise((resolve) => {
      server = app.listen(0, '127.0.0.1', () => {
        baseUrl = `http://127.0.0.1:${server.address().port}`;
        resolve();
      });
    });
  });

  after(async () => {
    if (server) {
      await new Promise((resolve) => server.close(resolve));
    }
  });

  test('GET /api/system/capabilities returns live capability status for all required engines', async () => {
    const res = await fetch(`${baseUrl}/api/system/capabilities`);
    assert.strictEqual(res.status, 200);
    const data = await res.json();

    assert.strictEqual(data.success, true);
    assert.ok(data.capabilities);

    const requiredKeys = [
      'nodejs',
      'sqlite',
      'ffmpeg',
      'ffprobe',
      'qpdf',
      'ghostscript',
      'poppler',
      'pdftoppm',
      'pdfinfo',
      'sharp',
      'sharpWasm'
    ];
    for (const key of requiredKeys) {
      assert.ok(data.capabilities[key], `Missing capability key: ${key}`);
      assert.strictEqual(typeof data.capabilities[key].available, 'boolean');
    }

    assert.strictEqual(data.capabilities.nodejs.available, true);
    assert.strictEqual(data.capabilities.sqlite.available, true);
    assert.strictEqual(data.capabilities.sharp.available, true);
    assert.ok(Array.isArray(data.capabilities.dynamicTools));
    const ffmpegDyn = data.capabilities.dynamicTools.find((t) => t.id === 'ffmpeg');
    const jqDyn = data.capabilities.dynamicTools.find((t) => t.id === 'jq');
    assert.ok(ffmpegDyn && ffmpegDyn.toolType === 'system');
    assert.ok(jqDyn && jqDyn.toolType === 'user');
    assert.ok(data.storage && typeof data.storage.sdcardAccessible === 'boolean');
    assert.ok(data.wakeLock && typeof data.wakeLock.mode === 'string');
  });

  test('resolveToolExecutable respects AYUSHSERVER_BIN_* override for executable files and ignores non-existent paths', () => {
    const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'ayush_tool_test_'));
    const fakeTool = path.join(tmpDir, 'libayush_qpdf.so');
    fs.writeFileSync(fakeTool, '#!/bin/sh\necho fake\n');
    fs.chmodSync(fakeTool, 0o755);

    const prev = process.env.AYUSHSERVER_BIN_QPDF;
    try {
      process.env.AYUSHSERVER_BIN_QPDF = fakeTool;
      assert.strictEqual(findExecutable('qpdf'), fakeTool);
      assert.strictEqual(resolveToolExecutable('qpdf'), fakeTool);

      process.env.AYUSHSERVER_BIN_QPDF = path.join(tmpDir, 'does_not_exist');
      assert.notStrictEqual(findExecutable('qpdf'), process.env.AYUSHSERVER_BIN_QPDF);
    } finally {
      if (prev === undefined) delete process.env.AYUSHSERVER_BIN_QPDF;
      else process.env.AYUSHSERVER_BIN_QPDF = prev;
      fs.rmSync(tmpDir, { recursive: true, force: true });
    }
  });

  test('getSystemCapabilitiesAsync gracefully handles missing tool binary without crashing', async () => {
    const prevPath = process.env.PATH;
    const prevFfmpeg = process.env.AYUSHSERVER_BIN_FFMPEG;
    try {
      process.env.PATH = '';
      delete process.env.AYUSHSERVER_BIN_FFMPEG;
      const caps = await getSystemCapabilitiesAsync();
      assert.strictEqual(caps.ffmpeg.available, false);
      assert.ok(caps.ffmpeg.error);
      // Pure JS / WASM / built-in engines remain available
      assert.strictEqual(caps.nodejs.available, true);
      assert.strictEqual(caps.sqlite.available, true);
      assert.strictEqual(caps.sharp.available, true);
    } finally {
      process.env.PATH = prevPath;
      if (prevFfmpeg !== undefined) process.env.AYUSHSERVER_BIN_FFMPEG = prevFfmpeg;
    }
  });

  test('androidBridge communicates securely with authenticated local Kotlin bridge', async () => {
    const bridgeRequests = [];
    const expectedToken = 'test_bridge_secret_123';

    const bridgeServer = http.createServer((req, res) => {
      if (req.headers['x-bridge-token'] !== expectedToken) {
        res.writeHead(401, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ error: 'Unauthorized' }));
        return;
      }
      let body = '';
      req.on('data', (c) => { body += c; });
      req.on('end', () => {
        bridgeRequests.push({ method: req.method, url: req.url, body });
        res.writeHead(200, { 'Content-Type': 'application/json' });
        if (req.url === '/bridge/battery') {
          res.end(JSON.stringify({ available: true, percentage: 87, status: 'DISCHARGING', temperature: 31.4 }));
        } else if (req.url === '/bridge/saf/roots') {
          res.end(JSON.stringify({ roots: [{ id: 'tree1', name: 'Downloads', path: '/saf/tree1' }] }));
        } else if (req.url.startsWith('/bridge/saf/browse')) {
          res.end(JSON.stringify({
            currentDir: '/saf',
            parentDir: null,
            items: [{ name: 'Downloads', path: '/saf/tree1', isDirectory: true }]
          }));
        } else if (req.url === '/bridge/saf/stage-in') {
          res.end(JSON.stringify({ localPath: '/tmp/staged.mp4' }));
        } else if (req.url === '/bridge/saf/export') {
          res.end(JSON.stringify({ exportedUri: 'content://doc/1' }));
        } else {
          res.end(JSON.stringify({ ok: true }));
        }
      });
    });

    await new Promise((resolve) => bridgeServer.listen(0, '127.0.0.1', resolve));
    const bridgeUrl = `http://127.0.0.1:${bridgeServer.address().port}`;
    const prevUrl = process.env.AYUSHSERVER_BRIDGE_URL;
    const prevTok = process.env.AYUSHSERVER_BRIDGE_TOKEN;

    try {
      process.env.AYUSHSERVER_BRIDGE_URL = bridgeUrl;
      process.env.AYUSHSERVER_BRIDGE_TOKEN = expectedToken;

      assert.strictEqual(isAndroidAppMode(), true);
      await setAndroidWakeLock(true, 'TestJob');
      await setAndroidWakeLock(false, 'TestJob');

      const batt = await getAndroidBatteryStatus();
      assert.strictEqual(batt.percentage, 87);

      const roots = await getSafRoots();
      assert.strictEqual(roots.length, 1);
      assert.strictEqual(roots[0].path, '/saf/tree1');

      const browse = await browseSafDirectory('/saf');
      assert.strictEqual(browse.items[0].name, 'Downloads');

      const staged = await stageSafFile('/saf/tree1/video.mp4', '/tmp');
      assert.strictEqual(staged.localPath, '/tmp/staged.mp4');

      const exported = await exportFileToSaf('/tmp/out.mp4', '/saf/tree1', 'out.mp4');
      assert.strictEqual(exported.exportedUri, 'content://doc/1');

      assert.strictEqual(bridgeRequests.length, 7);
    } finally {
      if (prevUrl === undefined) delete process.env.AYUSHSERVER_BRIDGE_URL;
      else process.env.AYUSHSERVER_BRIDGE_URL = prevUrl;
      if (prevTok === undefined) delete process.env.AYUSHSERVER_BRIDGE_TOKEN;
      else process.env.AYUSHSERVER_BRIDGE_TOKEN = prevTok;
      await new Promise((resolve) => bridgeServer.close(resolve));
    }
  });
});
