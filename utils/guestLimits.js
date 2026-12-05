'use strict';

const { databaseManager } = require('../database/database');

const GUEST_DISABLED_INACTIVITY_MS = 40 * 60 * 1000; // 40 minutes idle timeout when guest login is disabled
const activeGuestDirectJobs = new Map(); // guestKey -> active direct count (Image / PDF studios)

function createHttpError(status, message) {
  const err = new Error(message);
  err.status = status;
  return err;
}

function getClientIp(req) {
  if (!req) return 'unknown';
  const cfIp = req.headers && req.headers['cf-connecting-ip'];
  if (cfIp && typeof cfIp === 'string') return cfIp.trim();
  const xff = req.headers && req.headers['x-forwarded-for'];
  if (xff && typeof xff === 'string') return xff.split(',')[0].trim();
  return req.ip || (req.socket && req.socket.remoteAddress) || 'unknown';
}

function safeGetSetting(key) {
  try {
    if (!databaseManager || !databaseManager.db) return undefined;
    return databaseManager.getSetting(key, null);
  } catch (e) {
    return undefined;
  }
}

// -------------------- 1. GUEST LOGIN ENABLE / DISABLE --------------------
function getGuestAllowConfig() {
  const persisted = safeGetSetting('allow_guest');
  if (typeof persisted === 'boolean') {
    return { allowGuest: persisted, source: 'dashboard' };
  }
  if (persisted !== undefined && persisted !== null && String(persisted).trim() !== '') {
    const norm = String(persisted).trim().toLowerCase();
    if (['true', '1', 'yes', 'on'].includes(norm)) return { allowGuest: true, source: 'dashboard' };
    if (['false', '0', 'no', 'off'].includes(norm)) return { allowGuest: false, source: 'dashboard' };
  }

  const raw = process.env.ALLOW_GUEST;
  if (raw !== undefined && raw !== null && String(raw).trim() !== '') {
    const normalized = String(raw).trim().toLowerCase();
    return {
      allowGuest: !['false', '0', 'no', 'off'].includes(normalized),
      source: 'env'
    };
  }
  return { allowGuest: false, source: 'default' };
}

function isGuestAllowed() {
  return getGuestAllowConfig().allowGuest;
}

function setGuestAllowed(rawAllow) {
  if (rawAllow === null || rawAllow === undefined || String(rawAllow).trim() === '' ||
      String(rawAllow).trim().toLowerCase() === 'default' || String(rawAllow).trim().toLowerCase() === 'reset') {
    databaseManager.setSetting('allow_guest', null);
    return getGuestAllowConfig();
  }
  if (typeof rawAllow === 'boolean') {
    databaseManager.setSetting('allow_guest', rawAllow);
    return getGuestAllowConfig();
  }
  const norm = String(rawAllow).trim().toLowerCase();
  if (['true', '1', 'yes', 'on', 'enable', 'enabled'].includes(norm)) {
    databaseManager.setSetting('allow_guest', true);
    return getGuestAllowConfig();
  }
  if (['false', '0', 'no', 'off', 'disable', 'disabled'].includes(norm)) {
    databaseManager.setSetting('allow_guest', false);
    return getGuestAllowConfig();
  }
  throw new Error('allowGuest must be true or false (or "default" to reset).');
}

// -------------------- 2. MAX CONCURRENT GUEST JOBS --------------------
function getGuestConcurrentJobsConfig() {
  const persisted = safeGetSetting('guest_max_concurrent_jobs');
  if (persisted !== undefined && persisted !== null && String(persisted).trim() !== '') {
    const n = parseInt(persisted, 10);
    if (Number.isFinite(n) && n >= 1) {
      return { maxConcurrentJobs: n, source: 'dashboard' };
    }
  }

  const envRaw = process.env.GUEST_MAX_CONCURRENT_JOBS;
  if (envRaw !== undefined && envRaw !== null && String(envRaw).trim() !== '') {
    const n = parseInt(envRaw, 10);
    if (Number.isFinite(n) && n >= 1) {
      return { maxConcurrentJobs: n, source: 'env' };
    }
  }

  return { maxConcurrentJobs: 1, source: 'default' };
}

function getGuestMaxConcurrentJobs() {
  return getGuestConcurrentJobsConfig().maxConcurrentJobs;
}

function setGuestMaxConcurrentJobs(rawLimit) {
  if (rawLimit === null || rawLimit === undefined || String(rawLimit).trim() === '' ||
      String(rawLimit).trim().toLowerCase() === 'default' || String(rawLimit).trim().toLowerCase() === 'reset') {
    databaseManager.setSetting('guest_max_concurrent_jobs', null);
    return getGuestConcurrentJobsConfig();
  }

  const trimmed = String(rawLimit).trim();
  const n = parseInt(trimmed, 10);
  if (!Number.isFinite(n) || n < 1 || n > 50 || trimmed !== String(n)) {
    throw new Error('Max concurrent guest jobs must be an integer between 1 and 50.');
  }
  databaseManager.setSetting('guest_max_concurrent_jobs', n);
  return getGuestConcurrentJobsConfig();
}

// -------------------- 3. GUEST UPLOAD FILE SIZE / NO UPLOAD --------------------
function parseGuestUploadMbValue(raw, source) {
  if (raw === undefined || raw === null || String(raw).trim() === '') return null;
  const normalized = String(raw).trim().toLowerCase();
  if (normalized === 'no-upload' || normalized === 'none' || normalized === 'disabled' || normalized === 'block' || normalized === '-1') {
    return { source, maxMb: -1, maxBytes: 0, isUnlimited: false, isUploadBlocked: true };
  }
  if (normalized === '0' || normalized === 'unlimited') {
    return { source, maxMb: 0, maxBytes: Infinity, isUnlimited: true, isUploadBlocked: false };
  }
  const mb = parseFloat(normalized);
  if (Number.isFinite(mb) && mb > 0) {
    return { source, maxMb: mb, maxBytes: Math.round(mb * 1024 * 1024), isUnlimited: false, isUploadBlocked: false };
  }
  return null;
}

function getGuestUploadLimitConfig() {
  const persisted = safeGetSetting('guest_max_upload_mb');
  const fromDb = parseGuestUploadMbValue(persisted, 'dashboard');
  if (fromDb) return fromDb;

  const fromEnv = parseGuestUploadMbValue(process.env.GUEST_MAX_UPLOAD_MB, 'env');
  if (fromEnv) return fromEnv;

  return {
    source: 'default',
    maxMb: 100,
    maxBytes: 100 * 1024 * 1024,
    isUnlimited: false,
    isUploadBlocked: false
  };
}

function setGuestMaxUploadMb(rawLimitMb) {
  if (rawLimitMb === null || rawLimitMb === undefined || String(rawLimitMb).trim() === '' ||
      String(rawLimitMb).trim().toLowerCase() === 'default' || String(rawLimitMb).trim().toLowerCase() === 'reset') {
    databaseManager.setSetting('guest_max_upload_mb', null);
    return getGuestUploadLimitConfig();
  }

  const normalized = String(rawLimitMb).trim().toLowerCase();
  if (normalized === 'no-upload' || normalized === 'none' || normalized === 'disabled' || normalized === 'block' || normalized === '-1') {
    databaseManager.setSetting('guest_max_upload_mb', 'none');
    return getGuestUploadLimitConfig();
  }

  if (normalized === '0' || normalized === 'unlimited') {
    databaseManager.setSetting('guest_max_upload_mb', 0);
    return getGuestUploadLimitConfig();
  }

  const mb = parseFloat(normalized);
  if (!Number.isFinite(mb) || mb < 0 || mb > 102400) {
    throw new Error('Guest file size limit must be between 0.001 and 102400 MB, 0 (unlimited), or "no-upload".');
  }

  const rounded = Math.round(mb * 1000) / 1000;
  databaseManager.setSetting('guest_max_upload_mb', rounded);
  return getGuestUploadLimitConfig();
}

function getGuestMaxUploadBytes() {
  return getGuestUploadLimitConfig().maxBytes;
}

// -------------------- 4. SNAPSHOT & ENFORCEMENT HELPERS --------------------
function getGuestLimitsSnapshot() {
  const allowCfg = getGuestAllowConfig();
  const uploadLimitCfg = getGuestUploadLimitConfig();
  const concCfg = getGuestConcurrentJobsConfig();
  return {
    allowGuest: allowCfg.allowGuest,
    allowGuestSource: allowCfg.source,
    inactiveRevokeMinutes: Math.round(GUEST_DISABLED_INACTIVITY_MS / 60000),
    maxUploadMb: uploadLimitCfg.maxMb,
    maxUploadBytes: Number.isFinite(uploadLimitCfg.maxBytes) ? uploadLimitCfg.maxBytes : null,
    isUnlimited: Boolean(uploadLimitCfg.isUnlimited),
    isUploadBlocked: Boolean(uploadLimitCfg.isUploadBlocked),
    source: uploadLimitCfg.source,
    maxConcurrentJobs: concCfg.maxConcurrentJobs,
    maxConcurrentJobsSource: concCfg.source
  };
}

function getGuestIdentityKey(req) {
  if (!req || !req.user || req.user.role !== 'guest') return null;
  if (req.authSession && req.authSession.token) {
    return `token:${req.authSession.token}`;
  }
  return `ip:${getClientIp(req)}:user:${req.user.username || 'guest'}`;
}

function getGuestActiveMediaCount(req, queueManager, jobsMap) {
  const guestKey = getGuestIdentityKey(req);
  if (!guestKey) return 0;

  let count = 0;
  const seenIds = new Set();

  if (queueManager && queueManager.activeJobs) {
    for (const [id, ctx] of queueManager.activeJobs.entries()) {
      if (ctx && ctx.job && ctx.job._guestKey === guestKey) {
        seenIds.add(id);
        count++;
      }
    }
  }
  if (queueManager && Array.isArray(queueManager.queue)) {
    for (const qItem of queueManager.queue) {
      const id = typeof qItem === 'string' ? qItem : qItem && qItem.id;
      if (!id || seenIds.has(id)) continue;
      const job = jobsMap ? jobsMap.get(id) : null;
      if (job && job._guestKey === guestKey && (job.status === 'queued' || job.status === 'processing')) {
        seenIds.add(id);
        count++;
      }
    }
  }
  return count;
}

function getGuestTotalActiveJobs(req, queueManager, jobsMap) {
  const guestKey = getGuestIdentityKey(req);
  if (!guestKey) return 0;
  const directCount = activeGuestDirectJobs.get(guestKey) || 0;
  const mediaCount = getGuestActiveMediaCount(req, queueManager, jobsMap);
  return directCount + mediaCount;
}

function assertGuestConcurrentJobLimit(req, queueManager, jobsMap) {
  const guestKey = getGuestIdentityKey(req);
  if (!guestKey) return null;

  const limit = getGuestMaxConcurrentJobs();
  const current = getGuestTotalActiveJobs(req, queueManager, jobsMap);
  if (current >= limit) {
    throw createHttpError(
      429,
      `Guest concurrency limit reached (${current}/${limit} active job${limit === 1 ? '' : 's'}). Wait for your current job to finish.`
    );
  }
  return guestKey;
}

function acquireGuestJobSlot(req, queueManager, jobsMap) {
  const guestKey = assertGuestConcurrentJobLimit(req, queueManager, jobsMap);
  if (!guestKey) return () => {};

  activeGuestDirectJobs.set(guestKey, (activeGuestDirectJobs.get(guestKey) || 0) + 1);
  let released = false;
  return () => {
    if (released) return;
    released = true;
    const cur = activeGuestDirectJobs.get(guestKey) || 0;
    if (cur <= 1) activeGuestDirectJobs.delete(guestKey);
    else activeGuestDirectJobs.set(guestKey, cur - 1);
  };
}

const path = require('path');

function resolveGuestKey(reqOrKey) {
  if (!reqOrKey) return null;
  if (typeof reqOrKey === 'string') return reqOrKey;
  return getGuestIdentityKey(reqOrKey);
}

const trackedGuestFiles = new Map(); // guestKey -> Set<resolvedPath>
const activeGuestAbortHandlers = new Map(); // guestKey -> Set<Function>
const abortedGuestKeys = new Map(); // guestKey -> expiresAtMs

function pruneExpiredAborts() {
  const now = Date.now();
  for (const [k, exp] of abortedGuestKeys.entries()) {
    if (exp <= now) abortedGuestKeys.delete(k);
  }
}

function trackGuestFile(reqOrKey, filePath) {
  const key = resolveGuestKey(reqOrKey);
  if (!key || !filePath || typeof filePath !== 'string') return;
  try {
    const resolved = path.resolve(filePath);
    let set = trackedGuestFiles.get(key);
    if (!set) {
      set = new Set();
      trackedGuestFiles.set(key, set);
    }
    set.add(resolved);
  } catch (e) {}
}

function getTrackedGuestFiles(keys = null) {
  const files = new Set();
  const matchedKeys = new Set();
  const filterSet = Array.isArray(keys) ? new Set(keys) : (keys instanceof Set ? keys : null);

  for (const [k, set] of trackedGuestFiles.entries()) {
    if (filterSet && !filterSet.has(k)) continue;
    matchedKeys.add(k);
    for (const f of set) {
      files.add(f);
    }
  }
  return { keys: Array.from(matchedKeys), files: Array.from(files) };
}

function clearTrackedGuestFiles(keys = null) {
  if (!keys) {
    trackedGuestFiles.clear();
    return;
  }
  const list = Array.isArray(keys) ? keys : Array.from(keys);
  for (const k of list) {
    trackedGuestFiles.delete(k);
  }
}

function registerGuestAbortHandler(reqOrKey, abortFn) {
  const key = resolveGuestKey(reqOrKey);
  if (!key || typeof abortFn !== 'function') return () => {};
  let set = activeGuestAbortHandlers.get(key);
  if (!set) {
    set = new Set();
    activeGuestAbortHandlers.set(key, set);
  }
  set.add(abortFn);
  return () => {
    const cur = activeGuestAbortHandlers.get(key);
    if (!cur) return;
    cur.delete(abortFn);
    if (cur.size === 0) activeGuestAbortHandlers.delete(key);
  };
}

function isGuestAborted(reqOrKey) {
  const key = resolveGuestKey(reqOrKey);
  if (!key) return false;
  pruneExpiredAborts();
  const exp = abortedGuestKeys.get(key);
  return Boolean(exp && exp > Date.now());
}

function abortGuestOperations(keys = []) {
  pruneExpiredAborts();
  const targetKeys = new Set(Array.isArray(keys) ? keys.filter(Boolean) : []);
  for (const k of activeGuestAbortHandlers.keys()) targetKeys.add(k);
  for (const k of activeGuestDirectJobs.keys()) targetKeys.add(k);
  for (const k of trackedGuestFiles.keys()) targetKeys.add(k);

  const expireAt = Date.now() + 60 * 1000;
  let abortedCount = 0;

  for (const k of targetKeys) {
    abortedGuestKeys.set(k, expireAt);
    const handlers = activeGuestAbortHandlers.get(k);
    if (handlers) {
      for (const fn of Array.from(handlers)) {
        try {
          fn();
          abortedCount++;
        } catch (e) {}
      }
      activeGuestAbortHandlers.delete(k);
    }
    if (activeGuestDirectJobs.has(k)) {
      abortedCount += activeGuestDirectJobs.get(k) || 0;
      activeGuestDirectJobs.delete(k);
    }
  }

  return {
    abortedKeys: Array.from(targetKeys),
    abortedCount
  };
}

function assertGuestFileSizeAllowed(req, bytes, label = 'File') {
  if (!req || !req.user || req.user.role !== 'guest') return;
  const cfg = getGuestUploadLimitConfig();
  if (cfg.isUploadBlocked) {
    throw createHttpError(403, 'Guest uploads and file processing are disabled by the administrator (No Upload mode).');
  }
  const maxBytes = cfg.maxBytes;
  if (Number.isFinite(maxBytes) && Number.isFinite(bytes) && bytes > maxBytes) {
    const maxMb = Math.round((maxBytes / (1024 * 1024)) * 10) / 10;
    throw createHttpError(413, `${label} exceeds guest maximum file size of ${maxMb} MB.`);
  }
}

// -------------------- 6. ADMIN SESSION MULTI-LOGIN LIMITS --------------------
function getAdminSessionLimitConfig() {
  const dbVal = databaseManager.getSetting('admin_max_sessions', null);
  if (dbVal !== null && dbVal !== undefined && dbVal !== '') {
    const num = parseInt(dbVal, 10);
    if (!isNaN(num) && num >= 0 && num <= 50) {
      return {
        maxAdminSessions: num,
        isUnlimited: num === 0,
        source: 'dashboard'
      };
    }
  }

  const envRaw = process.env.ADMIN_MAX_SESSIONS;
  if (envRaw !== undefined && String(envRaw).trim() !== '') {
    const envNum = parseInt(String(envRaw).trim(), 10);
    if (!isNaN(envNum) && envNum >= 0 && envNum <= 50) {
      return {
        maxAdminSessions: envNum,
        isUnlimited: envNum === 0,
        source: 'env'
      };
    }
  }

  return {
    maxAdminSessions: 0, // Default: Unlimited simultaneous admin logins across devices
    isUnlimited: true,
    source: 'default'
  };
}

function getAdminMaxSessions() {
  return getAdminSessionLimitConfig().maxAdminSessions;
}

function setAdminMaxSessions(value) {
  if (value === null || value === undefined || value === '') {
    databaseManager.setSetting('admin_max_sessions', null);
    return getAdminSessionLimitConfig();
  }
  const n = parseInt(String(value).trim(), 10);
  if (isNaN(n) || n < 0 || n > 50 || String(n) !== String(value).trim()) {
    throw new Error('Max admin logins must be an integer between 0 (Unlimited) and 50.');
  }
  databaseManager.setSetting('admin_max_sessions', n);
  return getAdminSessionLimitConfig();
}

function getAdminSessionLimitsSnapshot() {
  const cfg = getAdminSessionLimitConfig();
  let activeAdminSessions = 0;
  try {
    activeAdminSessions = databaseManager.getActiveAdminSessionCount();
  } catch (e) {}
  return {
    maxAdminSessions: cfg.maxAdminSessions,
    isUnlimited: Boolean(cfg.isUnlimited),
    source: cfg.source,
    activeAdminSessions
  };
}

// -------------------- 7. SERVER STORAGE QUOTA LIMIT --------------------
function getServerStorageQuotaConfig() {
  const dbVal = databaseManager.getSetting('server_max_storage_mb', null);
  if (dbVal !== null && dbVal !== undefined && dbVal !== '') {
    const mb = parseFloat(dbVal);
    if (!isNaN(mb) && mb >= 0 && mb <= 1024000) {
      return {
        maxStorageMb: mb,
        maxBytes: mb === 0 ? Infinity : Math.round(mb * 1024 * 1024),
        isUnlimited: mb === 0,
        source: 'dashboard'
      };
    }
  }

  const envRaw = process.env.SERVER_MAX_STORAGE_MB;
  if (envRaw !== undefined && String(envRaw).trim() !== '') {
    const mb = parseFloat(String(envRaw).trim());
    if (!isNaN(mb) && mb >= 0 && mb <= 1024000) {
      return {
        maxStorageMb: mb,
        maxBytes: mb === 0 ? Infinity : Math.round(mb * 1024 * 1024),
        isUnlimited: mb === 0,
        source: 'env'
      };
    }
  }

  return {
    maxStorageMb: 0,
    maxBytes: Infinity,
    isUnlimited: true,
    source: 'default'
  };
}

function setServerStorageQuotaMb(mbInput) {
  if (mbInput === null || mbInput === undefined || mbInput === '') {
    databaseManager.setSetting('server_max_storage_mb', null);
    return getServerStorageQuotaConfig();
  }
  const mb = parseFloat(String(mbInput).trim());
  if (!Number.isFinite(mb) || mb < 0 || mb > 1024000 || (mb > 0 && mb < 10)) {
    throw new Error('Server storage quota must be 0 (Unlimited) or between 10 MB and 1024000 MB.');
  }
  const rounded = Math.round(mb * 10) / 10;
  databaseManager.setSetting('server_max_storage_mb', rounded);
  return getServerStorageQuotaConfig();
}

function assertStorageQuotaAvailable(cleanupManager, incomingBytes = 0) {
  const cfg = getServerStorageQuotaConfig();
  if (cfg.isUnlimited || !Number.isFinite(cfg.maxBytes)) return;
  if (!cleanupManager || typeof cleanupManager.getStorageStats !== 'function') return;

  const stats = cleanupManager.getStorageStats();
  const currentBytes = Number(stats && stats.totalAppStorage && stats.totalAppStorage.bytes) || 0;
  const projected = currentBytes + Math.max(0, Number(incomingBytes) || 0);
  if (projected > cfg.maxBytes) {
    const maxMb = Math.round((cfg.maxBytes / (1024 * 1024)) * 10) / 10;
    const curMb = Math.round((currentBytes / (1024 * 1024)) * 10) / 10;
    throw createHttpError(
      507,
      `Server storage quota reached (${curMb} MB / ${maxMb} MB used). Clean up files or increase quota in Dashboard.`
    );
  }
}

module.exports = {
  GUEST_DISABLED_INACTIVITY_MS,
  getGuestAllowConfig,
  isGuestAllowed,
  setGuestAllowed,
  getGuestConcurrentJobsConfig,
  getGuestMaxConcurrentJobs,
  setGuestMaxConcurrentJobs,
  getGuestUploadLimitConfig,
  setGuestMaxUploadMb,
  getGuestMaxUploadBytes,
  getGuestLimitsSnapshot,
  getGuestIdentityKey,
  getGuestTotalActiveJobs,
  assertGuestConcurrentJobLimit,
  acquireGuestJobSlot,
  assertGuestFileSizeAllowed,
  trackGuestFile,
  getTrackedGuestFiles,
  clearTrackedGuestFiles,
  registerGuestAbortHandler,
  isGuestAborted,
  abortGuestOperations,
  getAdminSessionLimitConfig,
  getAdminMaxSessions,
  setAdminMaxSessions,
  getAdminSessionLimitsSnapshot,
  getServerStorageQuotaConfig,
  setServerStorageQuotaMb,
  assertStorageQuotaAvailable
};
