'use strict';

const DEFAULT_MAX_ATTEMPTS = 5;
const DEFAULT_WINDOW_MS = 15 * 60 * 1000; // 15 minutes
const DEFAULT_LOCKOUT_MS = 5 * 60 * 1000;  // 5 minutes

const loginFailures = new Map(); // ip -> { count, firstAttemptAt, lockedUntil }

function getClientIp(req) {
  if (!req) return 'unknown';
  const cfIp = req.headers && req.headers['cf-connecting-ip'];
  if (cfIp && typeof cfIp === 'string') return cfIp.trim();
  const xff = req.headers && req.headers['x-forwarded-for'];
  if (xff && typeof xff === 'string') return xff.split(',')[0].trim();
  return req.ip || (req.socket && req.socket.remoteAddress) || 'unknown';
}

function checkLoginRateLimit(req, options = {}) {
  const maxAttempts = options.maxAttempts || DEFAULT_MAX_ATTEMPTS;
  const windowMs = options.windowMs || DEFAULT_WINDOW_MS;
  const ip = getClientIp(req);
  const now = Date.now();
  const entry = loginFailures.get(ip);

  if (!entry) {
    return { blocked: false, retryAfterSeconds: 0, remainingAttempts: maxAttempts, ip };
  }

  if (entry.lockedUntil && entry.lockedUntil > now) {
    return {
      blocked: true,
      retryAfterSeconds: Math.max(1, Math.ceil((entry.lockedUntil - now) / 1000)),
      remainingAttempts: 0,
      ip
    };
  }

  if (now - entry.firstAttemptAt > windowMs || (entry.lockedUntil && entry.lockedUntil <= now)) {
    loginFailures.delete(ip);
    return { blocked: false, retryAfterSeconds: 0, remainingAttempts: maxAttempts, ip };
  }

  return {
    blocked: false,
    retryAfterSeconds: 0,
    remainingAttempts: Math.max(0, maxAttempts - entry.count),
    ip
  };
}

function recordFailedLoginAttempt(req, options = {}) {
  const maxAttempts = options.maxAttempts || DEFAULT_MAX_ATTEMPTS;
  const windowMs = options.windowMs || DEFAULT_WINDOW_MS;
  const lockoutMs = options.lockoutMs || DEFAULT_LOCKOUT_MS;
  const ip = getClientIp(req);
  const now = Date.now();

  let entry = loginFailures.get(ip);
  if (!entry || (now - entry.firstAttemptAt > windowMs) || (entry.lockedUntil && entry.lockedUntil <= now)) {
    entry = { count: 0, firstAttemptAt: now, lockedUntil: 0 };
  }

  entry.count += 1;
  if (entry.count >= maxAttempts) {
    entry.lockedUntil = now + lockoutMs;
  }
  loginFailures.set(ip, entry);

  return {
    blocked: Boolean(entry.lockedUntil && entry.lockedUntil > now),
    attempts: entry.count,
    remainingAttempts: Math.max(0, maxAttempts - entry.count),
    retryAfterSeconds: entry.lockedUntil > now ? Math.ceil((entry.lockedUntil - now) / 1000) : 0
  };
}

function resetLoginRateLimit(req) {
  const ip = getClientIp(req);
  loginFailures.delete(ip);
}

function clearAllLoginRateLimits() {
  loginFailures.clear();
}

module.exports = {
  DEFAULT_MAX_ATTEMPTS,
  DEFAULT_LOCKOUT_MS,
  checkLoginRateLimit,
  recordFailedLoginAttempt,
  resetLoginRateLimit,
  clearAllLoginRateLimits
};
