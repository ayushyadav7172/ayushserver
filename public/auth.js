'use strict';

/**
 * Shared Authentication & Role-Based Access Control (RBAC) Client Guard
 * - Verifies session status on page load.
 * - Enforces 1-hour auto-logout and 401 redirect.
 * - Locks "Local Storage (Server)" for guest users across Media, Image, and PDF studios.
 * - Injects Topbar User Badge and Logout button.
 */
(function () {
  // Inject auth-specific styles
  const style = document.createElement('style');
  style.id = 'auth-guard-styles';
  style.textContent = `
    .auth-user-badge {
      display: inline-flex;
      align-items: center;
      gap: 6px;
      font-size: 12px;
      font-weight: 600;
      padding: 4px 10px;
      border-radius: 20px;
      line-height: 1.2;
    }
    .auth-user-badge.admin {
      background: rgba(59, 130, 246, 0.15);
      border: 1px solid rgba(59, 130, 246, 0.35);
      color: #60a5fa;
    }
    .auth-user-badge.guest {
      background: rgba(245, 158, 11, 0.15);
      border: 1px solid rgba(245, 158, 11, 0.35);
      color: #fbbf24;
    }
    .btn-logout {
      font-size: 12px;
      font-weight: 600;
      padding: 5px 12px;
      border-radius: 8px;
      border: 1px solid var(--border-color, rgba(255, 255, 255, 0.15));
      background: rgba(255, 255, 255, 0.05);
      color: inherit;
      cursor: pointer;
      transition: all 0.15s ease;
    }
    .btn-logout:hover {
      background: rgba(239, 68, 68, 0.15);
      border-color: rgba(239, 68, 68, 0.35);
      color: #f87171;
    }
    @media (max-width: 640px) {
      .auth-user-badge {
        font-size: 11px !important;
        padding: 3px 7px !important;
        gap: 4px !important;
        white-space: nowrap;
      }
      .badge-user-name {
        display: none !important;
      }
      .btn-logout {
        font-size: 11px !important;
        padding: 4px 8px !important;
        white-space: nowrap;
      }
      #authBadgeContainer {
        gap: 4px !important;
      }
    }
    .mode-btn-locked {
      opacity: 0.6 !important;
      cursor: not-allowed !important;
      position: relative;
      background: rgba(255, 255, 255, 0.02) !important;
    }
    .mode-btn-locked:hover {
      border-color: rgba(239, 68, 68, 0.4) !important;
    }
    .auth-lock-banner {
      background: rgba(245, 158, 11, 0.1);
      border: 1px solid rgba(245, 158, 11, 0.3);
      color: #fbbf24;
      padding: 10px 14px;
      border-radius: 8px;
      font-size: 13px;
      margin-bottom: 14px;
      display: flex;
      align-items: center;
      gap: 8px;
    }
  `;
  document.head.appendChild(style);

  let logoutTimer = null;
  const TOKEN_STORAGE_KEY = 'ayush_session_token';

  function getStoredAuthToken() {
    try {
      return localStorage.getItem(TOKEN_STORAGE_KEY) || '';
    } catch (e) {
      return '';
    }
  }

  function clearStoredAuthToken() {
    try {
      localStorage.removeItem(TOKEN_STORAGE_KEY);
    } catch (e) {}
  }

  function scheduleAutoLogout(expiresAt) {
    if (logoutTimer) clearTimeout(logoutTimer);
    if (!expiresAt) return;

    const remainingMs = Math.max(0, expiresAt - Date.now());
    const safeDelayMs = Math.min(remainingMs, 2147000000);
    console.log(`[Auth] Session expires in ${Math.round(remainingMs / 1000)}s`);

    logoutTimer = setTimeout(async () => {
      // Re-check backend before logging out (handles sliding sessions and mobile sleep/resume)
      try {
        const headers = {};
        const storedToken = getStoredAuthToken();
        if (storedToken) headers['X-Auth-Token'] = storedToken;
        const checkRes = await originalFetch(`/api/auth/status?t=${Date.now()}`, {
          credentials: 'same-origin',
          cache: 'no-store',
          headers
        });
        const checkData = await checkRes.json().catch(() => ({}));
        if (checkData.authenticated && checkData.expiresAt) {
          window.authExpiresAt = checkData.expiresAt;
          scheduleAutoLogout(checkData.expiresAt);
          return;
        }
        if (checkRes.status >= 500) {
          scheduleAutoLogout(Date.now() + 30000);
          return;
        }
      } catch (e) {
        // Server restarting / temporary network interruption — retry check shortly without logging out
        scheduleAutoLogout(Date.now() + 30000);
        return;
      }

      clearStoredAuthToken();
      alert('Your session has expired. Please log in again.');
      window.location.href = '/login?expired=1';
    }, safeDelayMs);
  }

  // Intercept global fetch for fallback session header & 401 Unauthorized responses
  const originalFetch = window.fetch;
  window.fetch = async function (...args) {
    let [resource, init] = args;
    const urlStr = typeof resource === 'string' ? resource : (resource && resource.url ? resource.url : '');
    const isSameOrigin = !urlStr || urlStr.startsWith('/') || urlStr.startsWith(window.location.origin);
    const storedToken = getStoredAuthToken();

    if (storedToken && isSameOrigin) {
      init = init ? { ...init } : {};
      if (!init.credentials) init.credentials = 'same-origin';
      if (init.headers instanceof Headers) {
        if (!init.headers.has('X-Auth-Token') && !init.headers.has('Authorization')) {
          init.headers.set('X-Auth-Token', storedToken);
        }
      } else {
        init.headers = { ...(init.headers || {}) };
        if (!init.headers['X-Auth-Token'] && !init.headers['x-auth-token'] && !init.headers['Authorization']) {
          init.headers['X-Auth-Token'] = storedToken;
        }
      }
      args = [resource, init];
    }

    const response = await originalFetch.apply(this, args);
    if (
      response.status === 401 &&
      !window.location.pathname.startsWith('/login') &&
      !urlStr.includes('/api/auth/change-password') &&
      !urlStr.includes('/api/auth/login')
    ) {
      // Verify session truly ended before clearing localStorage (protects against restart races)
      let confirmedInvalid = false;
      try {
        const stHeaders = storedToken ? { 'X-Auth-Token': storedToken } : {};
        const stRes = await originalFetch(`/api/auth/status?t=${Date.now()}`, {
          credentials: 'same-origin',
          cache: 'no-store',
          headers: stHeaders
        });
        if (stRes.ok) {
          const stData = await stRes.json().catch(() => ({}));
          if (stData && stData.authenticated === false) confirmedInvalid = true;
        }
      } catch (e) {}

      if (confirmedInvalid) {
        clearStoredAuthToken();
        console.warn('[Auth] Session rejected by backend. Redirecting to login.');
        window.location.href = '/login?expired=1';
      }
    }
    return response;
  };

  async function performLogout() {
    const storedToken = getStoredAuthToken();
    try {
      const headers = {};
      if (storedToken) headers['X-Auth-Token'] = storedToken;
      await fetch('/api/auth/logout', { method: 'POST', credentials: 'same-origin', headers });
    } catch (e) {}
    clearStoredAuthToken();
    window.location.href = '/login?logout=1';
  }

  function injectTopbarUser(user) {
    const topbarActions = document.querySelector('.topbar-actions');
    if (!topbarActions) return;

    // Avoid duplicate injection
    if (document.getElementById('authBadgeContainer')) return;

    const container = document.createElement('div');
    container.id = 'authBadgeContainer';
    container.style.display = 'inline-flex';
    container.style.alignItems = 'center';
    container.style.gap = '8px';

    const badge = document.createElement('span');
    badge.className = `auth-user-badge ${user.role}`;
    badge.innerHTML = user.role === 'admin'
      ? `🛡️ Admin <span class="badge-user-name">(${escapeHtml(user.username)})</span>`
      : '👤 Guest';
    badge.title = user.role === 'admin'
      ? 'Administrator - Full Server & Storage Access'
      : 'Guest User - Remote Upload Mode Only';

    const btnLogout = document.createElement('button');
    btnLogout.id = 'btnTopLogout';
    btnLogout.className = 'btn-logout';
    btnLogout.type = 'button';
    btnLogout.textContent = user.role === 'admin' ? 'Logout' : 'Sign In';
    btnLogout.title = user.role === 'admin' ? 'End admin session' : 'Sign in as administrator';
    btnLogout.addEventListener('click', performLogout);

    container.appendChild(badge);
    container.appendChild(btnLogout);

    // Insert as first element in topbar-actions
    topbarActions.insertBefore(container, topbarActions.firstChild);
  }

  function lockLocalStorageForGuests() {
    // 1. Media Studio Lock
    const btnMediaLocal = document.getElementById('btnMediaModeLocal');
    const btnMediaRemote = document.getElementById('btnMediaModeRemote');
    const mediaLocalSection = document.getElementById('mediaLocalSection');
    const mediaRemoteSection = document.getElementById('mediaRemoteSection');

    if (btnMediaLocal) {
      btnMediaLocal.disabled = true;
      btnMediaLocal.classList.add('mode-btn-locked');
      btnMediaLocal.innerHTML = '<span>🔒 Local Storage (Admin Only)</span>';
      btnMediaLocal.title = 'Locked: Local server storage browsing is only available to Admin.';
      btnMediaLocal.addEventListener('click', (e) => {
        e.preventDefault();
        e.stopPropagation();
        alert('Local phone storage is locked in Guest mode. Please sign in with Admin credentials to access /sdcard.');
      });

      // Switch to Remote Upload mode automatically
      if (btnMediaRemote) {
        btnMediaRemote.click();
      } else {
        if (mediaLocalSection) mediaLocalSection.style.display = 'none';
        if (mediaRemoteSection) mediaRemoteSection.style.display = 'block';
      }

      // Hide storage setup banner
      const storageNoticeBanner = document.getElementById('storageNoticeBanner');
      if (storageNoticeBanner) storageNoticeBanner.style.display = 'none';
    }

    // 2. Image Studio Lock
    const btnImageLocal = document.getElementById('btnImageModeLocal');
    const btnImageRemote = document.getElementById('btnImageModeRemote');
    const imageLocalSection = document.getElementById('imageLocalSection');
    const imageRemoteSection = document.getElementById('imageRemoteSection');

    if (btnImageLocal) {
      btnImageLocal.disabled = true;
      btnImageLocal.classList.add('mode-btn-locked');
      btnImageLocal.innerHTML = '<span>🔒 Local Storage (Admin Only)</span>';
      btnImageLocal.title = 'Locked: Local server storage browsing is only available to Admin.';
      btnImageLocal.addEventListener('click', (e) => {
        e.preventDefault();
        e.stopPropagation();
        alert('Local phone storage is locked in Guest mode. Please sign in with Admin credentials.');
      });

      if (btnImageRemote) {
        btnImageRemote.click();
      } else {
        if (imageLocalSection) imageLocalSection.style.display = 'none';
        if (imageRemoteSection) imageRemoteSection.style.display = 'block';
      }
    }

    // 3. PDF Studio Lock
    const btnPdfLocal = document.getElementById('btnPdfModeLocal');
    const btnPdfRemote = document.getElementById('btnPdfModeRemote');
    const pdfLocalSection = document.getElementById('pdfLocalSection');
    const pdfRemoteSection = document.getElementById('pdfRemoteSection');

    if (btnPdfLocal) {
      btnPdfLocal.disabled = true;
      btnPdfLocal.classList.add('mode-btn-locked');
      btnPdfLocal.innerHTML = '<span>🔒 Local Storage (Admin Only)</span>';
      btnPdfLocal.title = 'Locked: Local server storage browsing is only available to Admin.';
      btnPdfLocal.addEventListener('click', (e) => {
        e.preventDefault();
        e.stopPropagation();
        alert('Local phone storage is locked in Guest mode. Please sign in with Admin credentials.');
      });

      if (btnPdfRemote) {
        btnPdfRemote.click();
      } else {
        if (pdfLocalSection) pdfLocalSection.style.display = 'none';
        if (pdfRemoteSection) pdfRemoteSection.style.display = 'block';
      }
    }

    // 4. Dashboard Lock: Guests cannot access Dashboard
    const pathname = window.location.pathname;
    if (pathname === '/dashboard' || pathname === '/dashboard/' || pathname === '/dashboard.html') {
      alert('Access Denied: The live diagnostics dashboard is restricted to Admin users.');
      window.location.replace('/?denied=1');
    }

    // 5. Home Page Custom Port Launcher: Hidden for Guests (Admin Only)
    const customPortCard = document.getElementById('customPortCard');
    if (customPortCard) {
      customPortCard.style.display = 'none';
    }
  }

  function lockGuestUploadsIfBlocked(guestLimits) {
    if (!guestLimits || !guestLimits.isUploadBlocked) return;
    document.querySelectorAll('.upload-dropzone').forEach((zone) => {
      zone.style.opacity = '0.55';
      zone.style.cursor = 'not-allowed';
      zone.style.borderColor = 'rgba(239, 68, 68, 0.45)';
      const titleEl = zone.querySelector('.dropzone-title');
      const noteEl = zone.querySelector('.dropzone-note');
      if (titleEl) titleEl.textContent = 'Uploads Disabled by Admin (No Upload Mode)';
      if (noteEl) noteEl.textContent = 'Guest file uploads are currently blocked.';
      const fileInput = zone.querySelector('input[type="file"]');
      if (fileInput) {
        fileInput.disabled = true;
      }
      zone.addEventListener('click', (e) => {
        e.preventDefault();
        e.stopPropagation();
        alert('Guest file uploads are currently disabled by the server administrator (No Upload mode).');
      }, true);
    });
  }

  function renderGuestSessionNotice(expiresAt, guestLimits) {
    if (document.getElementById('guestExpiryNoticeBar')) return;
    const container = document.querySelector('main, .container, .studio-shell') || document.body;
    if (!container) return;

    const bar = document.createElement('div');
    bar.id = 'guestExpiryNoticeBar';
    bar.className = 'auth-lock-banner';
    bar.style.cssText = 'margin:8px 16px; justify-content:space-between; flex-wrap:wrap; font-size:12px;';

    const msgSpan = document.createElement('span');
    const timeSpan = document.createElement('span');
    timeSpan.style.fontWeight = '600';
    timeSpan.style.fontVariantNumeric = 'tabular-nums';

    const updateTimer = () => {
      const remMs = expiresAt ? Math.max(0, expiresAt - Date.now()) : 0;
      const mins = Math.floor(remMs / 60000);
      const secs = Math.floor((remMs % 60000) / 1000);
      const disabledNote = (guestLimits && guestLimits.allowGuest === false)
        ? ' ⚠️ Guest login disabled by Admin (idle timeout active).'
        : '👤 Guest Mode: Remote Upload only.';
      msgSpan.textContent = disabledNote;
      timeSpan.textContent = expiresAt ? `Session ends in ${mins}m ${String(secs).padStart(2, '0')}s` : '';
    };

    updateTimer();
    const tId = setInterval(() => {
      if (!document.body.contains(bar)) {
        clearInterval(tId);
        return;
      }
      updateTimer();
    }, 1000);

    bar.appendChild(msgSpan);
    bar.appendChild(timeSpan);
    if (container.firstChild) {
      container.insertBefore(bar, container.firstChild);
    } else {
      container.appendChild(bar);
    }
  }

  function escapeHtml(str) {
    if (!str) return '';
    return String(str)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }

  async function initAuthGuard() {
    // Skip auth guard on login page itself
    if (window.location.pathname.startsWith('/login')) {
      return;
    }

    try {
      const headers = {};
      const storedToken = getStoredAuthToken();
      if (storedToken) headers['X-Auth-Token'] = storedToken;

      const res = await fetch(`/api/auth/status?t=${Date.now()}`, {
        credentials: 'same-origin',
        cache: 'no-store',
        headers
      });
      const data = await res.json().catch(() => ({}));

      // If server has no admin yet, redirect to login page for first-time registration
      if (!data.hasAdmin) {
        clearStoredAuthToken();
        sessionStorage.setItem('redirectAfterLogin', window.location.pathname + window.location.search);
        window.location.replace('/login');
        return;
      }

      // If not authenticated (neither admin nor guest)
      if (!data.authenticated) {
        clearStoredAuthToken();
        sessionStorage.setItem('redirectAfterLogin', window.location.pathname + window.location.search);
        window.location.replace('/login');
        return;
      }

      // Authenticated! Store globally
      window.currentUser = data.user;
      window.authExpiresAt = data.expiresAt;
      if (data.guestLimits) {
        window.guestLimits = data.guestLimits;
      }

      // Inject topbar user badge & logout
      injectTopbarUser(data.user);

      // Schedule 1-hour auto-logout
      if (data.expiresAt) {
        scheduleAutoLogout(data.expiresAt);
      }

      // If user is a Guest, lock all local storage options (and lock uploads if No Upload mode is active)
      if (data.user.role === 'guest') {
        lockLocalStorageForGuests();
        lockGuestUploadsIfBlocked(data.guestLimits);
        renderGuestSessionNotice(data.expiresAt, data.guestLimits);
      } else if (data.user.role === 'admin') {
        const customPortCard = document.getElementById('customPortCard');
        if (customPortCard) {
          customPortCard.style.display = '';
        }
      }

      window.dispatchEvent(new CustomEvent('ayush:auth-ready', { detail: data.user }));
    } catch (err) {
      console.error('[Auth Guard] Status check error:', err);
    }
  }

  // Register PWA Service Worker for standalone app experience
  if ('serviceWorker' in navigator && (window.location.protocol === 'http:' || window.location.protocol === 'https:')) {
    window.addEventListener('load', () => {
      navigator.serviceWorker.register('/sw.js').catch(() => {});
    });
  }

  // Re-sync session when returning to a closed/backgrounded tab on mobile
  window.addEventListener('pageshow', (event) => {
    if (event.persisted && !window.location.pathname.startsWith('/login')) {
      initAuthGuard();
    }
  });

  document.addEventListener('visibilitychange', () => {
    if (!document.hidden && !window.location.pathname.startsWith('/login')) {
      const storedToken = getStoredAuthToken();
      const headers = storedToken ? { 'X-Auth-Token': storedToken } : {};
      originalFetch(`/api/auth/status?t=${Date.now()}`, {
        credentials: 'same-origin',
        cache: 'no-store',
        headers
      })
        .then(r => r.json().catch(() => null))
        .then(data => {
          if (data && data.authenticated && data.expiresAt) {
            window.authExpiresAt = data.expiresAt;
            scheduleAutoLogout(data.expiresAt);
          }
        })
        .catch(() => {});
    }
  });

  // Run on DOM ready
  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', initAuthGuard);
  } else {
    initAuthGuard();
  }
})();
