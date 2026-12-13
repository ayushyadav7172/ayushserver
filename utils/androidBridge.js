'use strict';

const http = require('http');

function isAndroidAppMode() {
  return Boolean(process.env.AYUSHSERVER_ANDROID_APP === '1' || process.env.AYUSHSERVER_BRIDGE_URL);
}

function getBridgeConfig() {
  const baseUrl = process.env.AYUSHSERVER_BRIDGE_URL || '';
  const token = process.env.AYUSHSERVER_BRIDGE_TOKEN || '';
  if (!baseUrl) return null;
  return { baseUrl: baseUrl.replace(/\/+$/, ''), token };
}

/**
 * Performs an HTTP JSON request to the local Kotlin Android Bridge (127.0.0.1).
 * Always fails safely (returns null or throws explicit error) without hanging.
 */
function bridgeRequest(method, endpoint, body = null, timeoutMs = 4000) {
  const cfg = getBridgeConfig();
  if (!cfg) {
    return Promise.resolve(null);
  }

  return new Promise((resolve, reject) => {
    try {
      const url = new URL(`${cfg.baseUrl}${endpoint}`);
      const payload = body ? JSON.stringify(body) : null;
      const headers = {
        Accept: 'application/json'
      };
      if (cfg.token) {
        headers['X-Bridge-Token'] = cfg.token;
      }
      if (payload) {
        headers['Content-Type'] = 'application/json';
        headers['Content-Length'] = Buffer.byteLength(payload);
      }

      const req = http.request(
        {
          hostname: url.hostname,
          port: url.port,
          path: url.pathname + url.search,
          method,
          headers,
          timeout: timeoutMs
        },
        (res) => {
          let raw = '';
          res.setEncoding('utf8');
          res.on('data', (chunk) => { raw += chunk; });
          res.on('end', () => {
            let parsed = null;
            try {
              parsed = raw ? JSON.parse(raw) : {};
            } catch (_) {
              parsed = { raw };
            }
            if (res.statusCode >= 200 && res.statusCode < 300) {
              resolve(parsed);
            } else {
              const err = new Error(parsed?.error || `Android bridge HTTP ${res.statusCode}`);
              err.status = res.statusCode;
              reject(err);
            }
          });
        }
      );

      req.on('timeout', () => {
        req.destroy(new Error('Android bridge request timed out'));
      });
      req.on('error', reject);
      if (payload) req.write(payload);
      req.end();
    } catch (err) {
      reject(err);
    }
  });
}

async function setAndroidWakeLock(locked, tag = 'AyushServer') {
  if (!getBridgeConfig()) return { available: false };
  const endpoint = locked ? '/bridge/wakelock/acquire' : '/bridge/wakelock/release';
  return bridgeRequest('POST', endpoint, { tag }, 2500);
}

async function getAndroidBatteryStatus() {
  if (!getBridgeConfig()) return null;
  return bridgeRequest('GET', '/bridge/battery', null, 2500);
}

async function getSafRoots() {
  if (!getBridgeConfig()) return [];
  const res = await bridgeRequest('GET', '/bridge/saf/roots', null, 3000);
  return Array.isArray(res?.roots) ? res.roots : [];
}

async function browseSafDirectory(virtualPath) {
  if (!getBridgeConfig()) return null;
  return bridgeRequest('GET', `/bridge/saf/browse?path=${encodeURIComponent(virtualPath || '/saf')}`, null, 5000);
}

async function stageSafFile(virtualPath, targetDir) {
  if (!getBridgeConfig()) return null;
  return bridgeRequest('POST', '/bridge/saf/stage-in', { path: virtualPath, targetDir }, 120000);
}

async function exportFileToSaf(localPath, targetSafDir, filename = null) {
  if (!getBridgeConfig()) return null;
  return bridgeRequest('POST', '/bridge/saf/export', { localPath, targetSafDir, filename }, 120000);
}

async function getAndroidSimpleServerStatus() {
  if (!getBridgeConfig()) return null;
  return bridgeRequest('GET', '/bridge/simpleserver/status', null, 2500);
}

async function startAndroidSimpleServer() {
  if (!getBridgeConfig()) return null;
  return bridgeRequest('POST', '/bridge/simpleserver/start', {}, 5000);
}

async function stopAndroidSimpleServer() {
  if (!getBridgeConfig()) return null;
  return bridgeRequest('POST', '/bridge/simpleserver/stop', {}, 5000);
}

module.exports = {
  isAndroidAppMode,
  getBridgeConfig,
  bridgeRequest,
  setAndroidWakeLock,
  getAndroidBatteryStatus,
  getSafRoots,
  browseSafDirectory,
  stageSafFile,
  exportFileToSaf,
  getAndroidSimpleServerStatus,
  startAndroidSimpleServer,
  stopAndroidSimpleServer
};
