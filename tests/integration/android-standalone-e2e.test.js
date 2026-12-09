'use strict';

/**
 * End-to-End Verification of the Android Standalone Runtime Bundle
 *
 * Boots the exact packaged `libayush_node.so` binary + extracted `ayushserver_bundle.tgz`
 * + `libayush_ffmpeg.so`, `libayush_ffprobe.so`, `libayush_qpdf.so`, `libayush_gs.so`,
 * `libayush_pdftoppm.so`, `libayush_pdfinfo.so` inside an isolated `env -i` sandbox
 * (zero Termux PATH or LD_LIBRARY_PATH), wired to an authenticated mock Kotlin Bridge.
 */

const { test, describe, before, after } = require('node:test');
const assert = require('node:assert/strict');
const { spawn, execFileSync } = require('node:child_process');
const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const crypto = require('node:crypto');

const REPO_ROOT = path.resolve(__dirname, '..', '..');
const JNILIB_DIR = path.join(REPO_ROOT, 'android', 'app', 'src', 'main', 'jniLibs', 'arm64-v8a');
const SHARE_DIR = path.join(REPO_ROOT, 'android', 'app', 'src', 'main', 'assets', 'native_share');
const BUNDLE_PATH = path.join(REPO_ROOT, 'android', 'app', 'src', 'main', 'assets', 'ayushserver_bundle.tgz');

const HAS_ANDROID_ARTIFACTS =
  fs.existsSync(path.join(JNILIB_DIR, 'libayush_node.so')) &&
  fs.existsSync(BUNDLE_PATH);

describe('Android Standalone Runtime End-to-End Suite', { skip: !HAS_ANDROID_ARTIFACTS }, () => {
  let sandboxDir;
  let serverDir;
  let dataDir;
  let dbPath;
  let backupsDir;
  let cacheDir;
  let safStorageDir;
  let bridgeServer;
  let bridgePort;
  let bridgeToken;
  let nodeProc;
  let serverPort;
  let baseUrl;
  let adminCookie = '';
  let sampleVideoPath;
  let sampleImagePath;
  let samplePdfPath;
  const bridgeEvents = [];

  async function findFreePort() {
    return new Promise((resolve, reject) => {
      const srv = require('net').createServer();
      srv.listen(0, '127.0.0.1', () => {
        const { port } = srv.address();
        srv.close(() => resolve(port));
      });
      srv.on('error', reject);
    });
  }

  function buildIsolatedEnv() {
    const gsLib = [
      path.join(SHARE_DIR, 'ghostscript/lib'),
      path.join(SHARE_DIR, 'ghostscript/Resource/Init'),
      path.join(SHARE_DIR, 'ghostscript/Resource/Font'),
      path.join(SHARE_DIR, 'ghostscript/iccprofiles')
    ].join(':');

    return {
      PATH: JNILIB_DIR,
      HOME: sandboxDir,
      SHELL: '/system/bin/sh',
      TMPDIR: cacheDir,
      SQLITE_TMPDIR: cacheDir,
      XDG_CACHE_HOME: cacheDir,
      LD_LIBRARY_PATH: JNILIB_DIR,
      PORT: String(serverPort),
      HOST: '127.0.0.1',
      AYUSHSERVER_ANDROID_APP: '1',
      AYUSHSERVER_APP_VERSION: '1.0.0',
      AYUSHSERVER_DATA_DIR: dataDir,
      AYUSHSERVER_DB_PATH: dbPath,
      AYUSHSERVER_BACKUPS_DIR: backupsDir,
      AYUSHSERVER_NATIVE_BIN_DIR: JNILIB_DIR,
      AYUSHSERVER_BIN_FFMPEG: path.join(JNILIB_DIR, 'libayush_ffmpeg.so'),
      AYUSHSERVER_BIN_FFPROBE: path.join(JNILIB_DIR, 'libayush_ffprobe.so'),
      AYUSHSERVER_BIN_QPDF: path.join(JNILIB_DIR, 'libayush_qpdf.so'),
      AYUSHSERVER_BIN_GS: path.join(JNILIB_DIR, 'libayush_gs.so'),
      AYUSHSERVER_BIN_PDFTOPPM: path.join(JNILIB_DIR, 'libayush_pdftoppm.so'),
      AYUSHSERVER_BIN_PDFINFO: path.join(JNILIB_DIR, 'libayush_pdfinfo.so'),
      AYUSHSERVER_BRIDGE_URL: `http://127.0.0.1:${bridgePort}`,
      AYUSHSERVER_BRIDGE_TOKEN: bridgeToken,
      GS_LIB: gsLib,
      FONTCONFIG_FILE: path.join(SHARE_DIR, 'fontconfig/fonts.conf'),
      OPENSSL_CONF: path.join(SHARE_DIR, 'ssl/openssl.cnf'),
      SSL_CERT_FILE: path.join(SHARE_DIR, 'ssl/cacert.pem'),
      NODE_EXTRA_CA_CERTS: path.join(SHARE_DIR, 'ssl/cacert.pem')
    };
  }

  async function startEmbeddedNode() {
    const logs = [];
    nodeProc = spawn(
      path.join(JNILIB_DIR, 'libayush_node.so'),
      [path.join(serverDir, 'server.js')],
      {
        cwd: serverDir,
        env: buildIsolatedEnv(),
        stdio: ['ignore', 'pipe', 'pipe']
      }
    );
    nodeProc.stdout.on('data', (d) => logs.push(d.toString()));
    nodeProc.stderr.on('data', (d) => logs.push(d.toString()));

    const deadline = Date.now() + 20000;
    while (Date.now() < deadline) {
      if (nodeProc.exitCode !== null) {
        throw new Error(`Embedded Node exited early (${nodeProc.exitCode}):\n${logs.join('')}`);
      }
      try {
        const res = await fetch(`${baseUrl}/api/health/live`);
        if (res.status === 200) return;
      } catch (_) {}
      await new Promise((r) => setTimeout(r, 200));
    }
    throw new Error(`Embedded Node failed readiness check:\n${logs.join('')}`);
  }

  async function stopEmbeddedNode() {
    if (!nodeProc || nodeProc.exitCode !== null) return;
    await new Promise((resolve) => {
      const t = setTimeout(() => {
        try { nodeProc.kill('SIGKILL'); } catch (_) {}
        resolve();
      }, 3000);
      nodeProc.once('exit', () => {
        clearTimeout(t);
        resolve();
      });
      nodeProc.kill('SIGTERM');
    });
  }

  before(async () => {
    sandboxDir = fs.mkdtempSync(path.join(os.tmpdir(), 'ayush_android_e2e_'));
    serverDir = path.join(sandboxDir, 'server');
    dataDir = path.join(sandboxDir, 'runtime');
    dbPath = path.join(sandboxDir, 'data', 'ayushserver.db');
    backupsDir = path.join(dataDir, 'backups');
    cacheDir = path.join(sandboxDir, 'cache');
    safStorageDir = path.join(sandboxDir, 'saf_mock_tree');

    for (const d of [serverDir, dataDir, path.dirname(dbPath), backupsDir, cacheDir, safStorageDir, path.join(dataDir, 'uploads')]) {
      fs.mkdirSync(d, { recursive: true });
    }

    // Extract the exact APK backend bundle
    execFileSync('tar', ['-xzf', BUNDLE_PATH, '-C', serverDir]);

    // Generate real sample inputs in SAF mock folder using bundled binaries
    sampleVideoPath = path.join(safStorageDir, 'clip.mp4');
    execFileSync(
      path.join(JNILIB_DIR, 'libayush_ffmpeg.so'),
      ['-y', '-f', 'lavfi', '-i', 'testsrc=duration=2:size=160x120:rate=10', '-f', 'lavfi', '-i', 'sine=frequency=440:duration=2', '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac', sampleVideoPath],
      { env: { PATH: JNILIB_DIR, LD_LIBRARY_PATH: JNILIB_DIR, HOME: sandboxDir, TMPDIR: cacheDir }, stdio: 'ignore' }
    );

    sampleImagePath = path.join(safStorageDir, 'photo.png');
    samplePdfPath = path.join(safStorageDir, 'doc.pdf');
    execFileSync(
      path.join(JNILIB_DIR, 'libayush_node.so'),
      [
        '-e',
        `const sharp = require('sharp');
         const { PDFDocument } = require('pdf-lib');
         const fs = require('fs');
         (async () => {
           await sharp({ create: { width: 120, height: 80, channels: 3, background: { r: 20, g: 120, b: 220 } } }).png().toFile(${JSON.stringify(sampleImagePath)});
           const doc = await PDFDocument.create();
           const p1 = doc.addPage([200, 200]);
           p1.drawText('Page 1', { x: 20, y: 100, size: 18 });
           const p2 = doc.addPage([200, 200]);
           p2.drawText('Page 2', { x: 20, y: 100, size: 18 });
           fs.writeFileSync(${JSON.stringify(samplePdfPath)}, await doc.save());
         })();`
      ],
      { cwd: serverDir, env: { PATH: JNILIB_DIR, LD_LIBRARY_PATH: JNILIB_DIR, HOME: sandboxDir, TMPDIR: cacheDir } }
    );

    // Start authenticated mock Kotlin bridge
    bridgeToken = crypto.randomBytes(16).toString('hex');
    bridgeServer = http.createServer((req, res) => {
      if (req.headers['x-bridge-token'] !== bridgeToken) {
        res.writeHead(401, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ error: 'Unauthorized' }));
        return;
      }
      let raw = '';
      req.on('data', (c) => { raw += c; });
      req.on('end', () => {
        const body = raw ? JSON.parse(raw) : {};
        bridgeEvents.push({ method: req.method, url: req.url });
        res.writeHead(200, { 'Content-Type': 'application/json' });

        if (req.url === '/bridge/wakelock/acquire' || req.url === '/bridge/wakelock/release') {
          return res.end(JSON.stringify({ success: true }));
        }
        if (req.url === '/bridge/battery') {
          return res.end(JSON.stringify({ percentage: 92, temperature: 30.5, status: 'DISCHARGING', plugged: 'UNPLUGGED' }));
        }
        if (req.url === '/bridge/saf/roots') {
          return res.end(JSON.stringify({ roots: [{ id: 'mocktree', name: 'MockDownloads', path: '/saf/mocktree' }] }));
        }
        if (req.url.startsWith('/bridge/saf/browse')) {
          const entries = fs.readdirSync(safStorageDir).map((name) => {
            const full = path.join(safStorageDir, name);
            const st = fs.statSync(full);
            return { name, path: `/saf/mocktree/${name}`, isDirectory: st.isDirectory(), size: st.size };
          });
          return res.end(JSON.stringify({ currentDir: '/saf/mocktree', parentDir: '/saf', items: entries }));
        }
        if (req.url === '/bridge/saf/stage-in') {
          const name = path.basename(body.path);
          const src = path.join(safStorageDir, name);
          const dst = path.join(body.targetDir || path.join(dataDir, 'uploads'), `saf_staged_${name}`);
          fs.copyFileSync(src, dst);
          return res.end(JSON.stringify({ success: true, localPath: dst, size: fs.statSync(dst).size }));
        }
        if (req.url === '/bridge/saf/export') {
          const outName = path.basename(body.filename || body.localPath);
          fs.copyFileSync(body.localPath, path.join(safStorageDir, outName));
          return res.end(JSON.stringify({ success: true, fileName: outName }));
        }
        res.end(JSON.stringify({ ok: true }));
      });
    });
    await new Promise((resolve) => bridgeServer.listen(0, '127.0.0.1', resolve));
    bridgePort = bridgeServer.address().port;

    serverPort = await findFreePort();
    baseUrl = `http://127.0.0.1:${serverPort}`;
    await startEmbeddedNode();
  });

  after(async () => {
    await stopEmbeddedNode();
    if (bridgeServer) {
      await new Promise((resolve) => bridgeServer.close(resolve));
    }
    if (sandboxDir && fs.existsSync(sandboxDir)) {
      fs.rmSync(sandboxDir, { recursive: true, force: true });
    }
  });

  test('serves web UI routes and verifies all 11 native capabilities in isolated runtime', async () => {
    for (const page of ['/', '/media', '/pdf', '/image', '/dashboard']) {
      const r = await fetch(`${baseUrl}${page}`);
      assert.strictEqual(r.status, 200, `Expected 200 for ${page}`);
    }

    const capRes = await fetch(`${baseUrl}/api/system/capabilities`);
    assert.strictEqual(capRes.status, 200);
    const capData = await capRes.json();
    assert.strictEqual(capData.environment.isAndroidApp, true);
    assert.strictEqual(capData.wakeLock.mode, 'android-bridge');
    for (const key of ['nodejs', 'sqlite', 'ffmpeg', 'ffprobe', 'qpdf', 'ghostscript', 'poppler', 'pdftoppm', 'pdfinfo', 'sharp', 'sharpWasm']) {
      assert.strictEqual(capData.capabilities[key].available, true, `Expected ${key} available`);
    }
  });

  test('supports admin registration, login, SAF browsing, and Media Studio conversion + wake lock', async () => {
    const reg = await fetch(`${baseUrl}/api/auth/register-admin`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username: 'admin', password: 'password123' })
    });
    assert.ok([200, 201].includes(reg.status), `Expected 200/201, got ${reg.status}`);
    const setCookie = reg.headers.get('set-cookie');
    assert.ok(setCookie);
    adminCookie = setCookie.split(';')[0];

    const browseRes = await fetch(`${baseUrl}/api/browse?dir=/saf/mocktree&kind=media`, {
      headers: { Cookie: adminCookie }
    });
    assert.strictEqual(browseRes.status, 200);
    const browseData = await browseRes.json();
    assert.ok(browseData.items.some((i) => i.name === 'clip.mp4'));

    // Process SAF-staged video -> mp4
    const procRes = await fetch(`${baseUrl}/api/process-direct`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Cookie: adminCookie },
      body: JSON.stringify({
        filePath: '/saf/mocktree/clip.mp4',
        operation: 'convert',
        options: { format: 'mp4' }
      })
    });
    assert.strictEqual(procRes.status, 200);
    const procData = await procRes.json();
    const jobId = procData.jobId;
    assert.ok(jobId);

    let finalJob = null;
    for (let i = 0; i < 40; i++) {
      const jr = await fetch(`${baseUrl}/api/jobs`, { headers: { Cookie: adminCookie } });
      const jd = await jr.json();
      finalJob = (jd.jobs || []).find((j) => j.id === jobId);
      if (finalJob && ['completed', 'failed'].includes(finalJob.status)) break;
      await new Promise((r) => setTimeout(r, 200));
    }
    assert.strictEqual(finalJob?.status, 'completed');
    await new Promise((r) => setTimeout(r, 500));
    assert.ok(bridgeEvents.some((e) => e.url === '/bridge/wakelock/acquire'));
    assert.ok(bridgeEvents.some((e) => e.url === '/bridge/wakelock/release'));
  });

  test('runs Image Studio (Sharp WASM) and PDF Studio (qpdf, gs, pdftoppm) end-to-end', async () => {
    // Image Studio WebP conversion
    const imgRes = await fetch(`${baseUrl}/api/image/process`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Cookie: adminCookie },
      body: JSON.stringify({
        inputPath: '/saf/mocktree/photo.png',
        operation: 'convert',
        format: 'webp',
        quality: 80
      })
    });
    assert.strictEqual(imgRes.status, 200);
    const imgData = await imgRes.json();
    assert.strictEqual(imgData.success, true);
    assert.strictEqual(imgData.results[0].success, true);

    // Image Studio Resize
    const resizeRes = await fetch(`${baseUrl}/api/image/process`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Cookie: adminCookie },
      body: JSON.stringify({
        inputPath: '/saf/mocktree/photo.png',
        operation: 'resize',
        resize: { mode: 'dimensions', width: 80 }
      })
    });
    assert.strictEqual(resizeRes.status, 200);
    const resizeData = await resizeRes.json();
    assert.strictEqual(resizeData.success, true);
    assert.strictEqual(resizeData.results[0].width, 80);

    // PDF Studio compression (qpdf + Ghostscript)
    const compRes = await fetch(`${baseUrl}/api/pdf/compress`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Cookie: adminCookie },
      body: JSON.stringify({
        inputPath: '/saf/mocktree/doc.pdf',
        preset: 'balanced'
      })
    });
    assert.strictEqual(compRes.status, 200);
    const compData = await compRes.json();
    assert.strictEqual(compData.success, true);

    // PDF Studio render pages -> JPEG (pdftoppm)
    const renderRes = await fetch(`${baseUrl}/api/pdf/pdf-to-images`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Cookie: adminCookie },
      body: JSON.stringify({
        inputPath: '/saf/mocktree/doc.pdf',
        format: 'jpeg',
        dpi: 72
      })
    });
    assert.strictEqual(renderRes.status, 200);
    const renderData = await renderRes.json();
    assert.strictEqual(renderData.success, true);
    assert.strictEqual(renderData.files.length, 2);

    // Export processed file back to SAF folder
    const exportRes = await fetch(`${baseUrl}/api/saf/export`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Cookie: adminCookie },
      body: JSON.stringify({
        localPath: imgData.results[0].outputPath,
        targetSafDir: '/saf/mocktree',
        filename: 'exported_photo.webp'
      })
    });
    assert.strictEqual(exportRes.status, 200);
    assert.ok(fs.existsSync(path.join(safStorageDir, 'exported_photo.webp')));
  });

  test('persists SQLite data, creates backup, and restores across server restart', async () => {
    const backupRes = await fetch(`${baseUrl}/api/backup/run`, {
      method: 'POST',
      headers: { Cookie: adminCookie }
    });
    assert.strictEqual(backupRes.status, 200);
    const backupData = await backupRes.json();
    assert.strictEqual(backupData.success, true);
    assert.ok(backupData.backup.id);

    // Restart embedded Node process and verify admin session/account & backup persisted
    await stopEmbeddedNode();
    await startEmbeddedNode();

    const authRes = await fetch(`${baseUrl}/api/auth/status`, {
      headers: { Cookie: adminCookie }
    });
    assert.strictEqual(authRes.status, 200);
    const authData = await authRes.json();
    assert.strictEqual(authData.authenticated, true);
    assert.strictEqual(authData.user.role, 'admin');

    const restoreRes = await fetch(`${baseUrl}/api/backup/restore`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Cookie: adminCookie },
      body: JSON.stringify({ backupId: backupData.backup.id, confirm: true })
    });
    assert.strictEqual(restoreRes.status, 200);
    const restoreData = await restoreRes.json();
    assert.strictEqual(restoreData.success, true);
  });
});
