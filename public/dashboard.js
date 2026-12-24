'use strict';

(function () {
  let countdownTimer = null;
  let currentIntervalSec = 10;
  let remainingSeconds = 10;
  let isFetching = false;

  // DOM Elements
  const themeToggle = document.getElementById('themeToggle');
  const refreshIntervalSelect = document.getElementById('refreshInterval');
  const refreshCountdownBadge = document.getElementById('refreshCountdownBadge');
  const btnManualRefresh = document.getElementById('btnManualRefresh');
  const iconRefresh = document.getElementById('iconRefresh');
  const textRefresh = document.getElementById('textRefresh');
  const btnSaveConcurrency = document.getElementById('btnSaveConcurrency');
  const inputConcurrency = document.getElementById('inputConcurrency');
  const btnTriggerCleanup = document.getElementById('btnTriggerCleanup');
  const btnClearErrors = document.getElementById('btnClearErrors');
  const inputGuestMaxMb = document.getElementById('inputGuestMaxMb');
  const btnSaveGuestLimit = document.getElementById('btnSaveGuestLimit');
  const inputGuestMaxConcurrent = document.getElementById('inputGuestMaxConcurrent');
  const btnSaveGuestConcurrency = document.getElementById('btnSaveGuestConcurrency');
  const btnEnableGuest = document.getElementById('btnEnableGuest');
  const btnDisableGuest = document.getElementById('btnDisableGuest');
  const btnForceLogoutGuests = document.getElementById('btnForceLogoutGuests');
  const guestLimitFeedback = document.getElementById('guestLimitFeedback');
  const guestPresetButtons = document.querySelectorAll('.btn-guest-preset');
  const inputAdminMaxSessions = document.getElementById('inputAdminMaxSessions');
  const btnSaveAdminMaxSessions = document.getElementById('btnSaveAdminMaxSessions');
  const btnForceLogoutOtherAdmins = document.getElementById('btnForceLogoutOtherAdmins');
  const btnForceLogoutAllAdmins = document.getElementById('btnForceLogoutAllAdmins');
  const adminLimitFeedback = document.getElementById('adminLimitFeedback');
  const adminSessionPresetButtons = document.querySelectorAll('.btn-admin-session-preset');
  const inputServerStorageQuotaMb = document.getElementById('inputServerStorageQuotaMb');
  const btnSaveStorageQuota = document.getElementById('btnSaveStorageQuota');
  const storageQuotaFeedback = document.getElementById('storageQuotaFeedback');
  const inputCurrentAdminPwd = document.getElementById('inputCurrentAdminPwd');
  const inputNewAdminUsername = document.getElementById('inputNewAdminUsername');
  const inputNewAdminPwd = document.getElementById('inputNewAdminPwd');
  const chkLogoutOtherAdmins = document.getElementById('chkLogoutOtherAdmins');
  const btnChangeAdminCredentials = document.getElementById('btnChangeAdminCredentials');
  const adminCredsFeedback = document.getElementById('adminCredsFeedback');
  const btnRefreshSessions = document.getElementById('btnRefreshSessions');
  const liveSessionsList = document.getElementById('liveSessionsList');
  const liveSessionCountBadge = document.getElementById('liveSessionCountBadge');
  const simpleServerDashBadge = document.getElementById('simpleServerDashBadge');
  const btnDashStartSimple = document.getElementById('btnDashStartSimple');
  const btnDashStopSimple = document.getElementById('btnDashStopSimple');
  const btnDashOpenSimple = document.getElementById('btnDashOpenSimple');
  const btnDashRefreshSimple = document.getElementById('btnDashRefreshSimple');
  const metricSimpleServerStatus = document.getElementById('metricSimpleServerStatus');
  const linkSimpleServerDashUrl = document.getElementById('linkSimpleServerDashUrl');
  const metricSimpleServerRoot = document.getElementById('metricSimpleServerRoot');
  const metricSimpleServerMeta = document.getElementById('metricSimpleServerMeta');
  const simpleServerDashFeedback = document.getElementById('simpleServerDashFeedback');

  // 1. Theme toggle
  if (themeToggle) {
    themeToggle.addEventListener('click', () => {
      const current = document.documentElement.getAttribute('data-theme') || 'dark';
      const next = current === 'dark' ? 'light' : 'dark';
      document.documentElement.setAttribute('data-theme', next);
      localStorage.setItem('ffstudio-theme', next);
    });
  }

  // 2. Countdown & Auto-Refresh Logic
  function updateCountdownDisplay() {
    if (!refreshCountdownBadge) return;
    if (currentIntervalSec <= 0) {
      refreshCountdownBadge.textContent = 'Paused';
      refreshCountdownBadge.style.color = 'var(--dash-muted)';
      refreshCountdownBadge.style.background = 'rgba(255,255,255,0.05)';
    } else {
      refreshCountdownBadge.textContent = `${remainingSeconds}s`;
      refreshCountdownBadge.style.color = 'var(--dash-primary)';
      refreshCountdownBadge.style.background = 'rgba(56,189,248,0.12)';
    }
  }

  function startCountdownTimer() {
    if (countdownTimer) {
      clearInterval(countdownTimer);
      countdownTimer = null;
    }

    if (currentIntervalSec <= 0) {
      updateCountdownDisplay();
      return;
    }

    remainingSeconds = currentIntervalSec;
    updateCountdownDisplay();

    countdownTimer = setInterval(() => {
      remainingSeconds--;
      if (remainingSeconds <= 0) {
        remainingSeconds = currentIntervalSec;
        triggerRefresh(false);
      }
      updateCountdownDisplay();
    }, 1000);
  }

  function setupAutoRefresh(intervalMs) {
    const sec = Math.floor(intervalMs / 1000);
    currentIntervalSec = sec;
    remainingSeconds = sec;
    startCountdownTimer();
  }

  // Auto-refresh interval change listener
  if (refreshIntervalSelect) {
    // Restore saved preference if exists
    const saved = localStorage.getItem('dashboard_refresh_interval');
    if (saved !== null) {
      refreshIntervalSelect.value = saved;
      currentIntervalSec = Math.floor(parseInt(saved, 10) / 1000);
    }

    refreshIntervalSelect.addEventListener('change', (e) => {
      const ms = parseInt(e.target.value, 10);
      localStorage.setItem('dashboard_refresh_interval', String(ms));
      setupAutoRefresh(ms);
    });
  }

  // Manual refresh button listener
  if (btnManualRefresh) {
    btnManualRefresh.addEventListener('click', () => {
      remainingSeconds = currentIntervalSec;
      updateCountdownDisplay();
      triggerRefresh(true);
    });
  }

  // Re-sync on tab visibility change (e.g. mobile tab resume)
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden && currentIntervalSec > 0) {
      remainingSeconds = currentIntervalSec;
      updateCountdownDisplay();
      triggerRefresh(false);
    }
  });

  async function triggerRefresh(isManual = false) {
    if (isFetching) return;
    isFetching = true;

    if (iconRefresh) iconRefresh.classList.add('spin');
    if (textRefresh && isManual) textRefresh.textContent = 'Updating...';

    await Promise.allSettled([
      fetchDashboardStats(),
      refreshSimpleServerPanel()
    ]);

    if (iconRefresh) {
      setTimeout(() => {
        iconRefresh.classList.remove('spin');
      }, 350);
    }
    if (textRefresh) textRefresh.textContent = 'Refresh';

    isFetching = false;
  }

  // 3. Clear Warnings & Errors
  if (btnClearErrors) {
    btnClearErrors.addEventListener('click', async () => {
      btnClearErrors.disabled = true;
      btnClearErrors.textContent = 'Clearing...';
      try {
        const res = await fetch('/api/analytics/clear-errors', {
          method: 'POST',
          credentials: 'same-origin'
        });
        const data = await res.json();
        if (data.success) {
          await Promise.allSettled([
      fetchDashboardStats(),
      refreshSimpleServerPanel()
    ]);
        } else {
          alert('Failed to clear warnings: ' + (data.error || 'Unknown error'));
        }
      } catch (err) {
        alert('Error clearing warnings: ' + err.message);
      } finally {
        btnClearErrors.disabled = false;
        btnClearErrors.textContent = 'Clear Warnings';
      }
    });
  }

  // 4. Set concurrency button
  if (btnSaveConcurrency && inputConcurrency) {
    btnSaveConcurrency.addEventListener('click', async () => {
      const val = parseInt(inputConcurrency.value, 10);
      if (isNaN(val) || val < 1 || val > 10) {
        alert('Please enter a concurrency value between 1 and 10');
        return;
      }
      try {
        const res = await fetch('/api/queue/concurrency', {
          method: 'POST',
          credentials: 'same-origin',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ limit: val })
        });
        const data = await res.json();
        if (data.success) {
          triggerRefresh(false);
        } else {
          alert('Failed to update concurrency: ' + (data.error || 'Unknown error'));
        }
      } catch (err) {
        alert('Error: ' + err.message);
      }
    });
  }

  // 5b. Dynamic Guest Policy Controls (Admin: Enable/Disable Login, Concurrency, File Size / No Upload)
  async function saveGuestSettings(payload, activeBtn = null) {
    if (guestLimitFeedback) {
      guestLimitFeedback.style.color = 'var(--dash-muted)';
      guestLimitFeedback.textContent = 'Updating guest policy...';
    }
    if (activeBtn) activeBtn.disabled = true;
    try {
      const res = await fetch('/api/analytics/guest-limits', {
        method: 'POST',
        credentials: 'same-origin',
        cache: 'no-store',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload)
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok || !data.success) {
        if (guestLimitFeedback) {
          guestLimitFeedback.style.color = 'var(--dash-danger)';
          guestLimitFeedback.textContent = data.error || `Failed (HTTP ${res.status})`;
        }
        return;
      }
      if (guestLimitFeedback) {
        guestLimitFeedback.style.color = 'var(--dash-success)';
        guestLimitFeedback.textContent = data.message || 'Guest settings updated.';
      }
      if (data.guestLimits) {
        renderGuestLimits(data.guestLimits);
      }
      await triggerRefresh(false);
    } catch (err) {
      if (guestLimitFeedback) {
        guestLimitFeedback.style.color = 'var(--dash-danger)';
        guestLimitFeedback.textContent = 'Error updating settings: ' + err.message;
      }
    } finally {
      if (activeBtn) activeBtn.disabled = false;
    }
  }

  if (btnEnableGuest) {
    btnEnableGuest.addEventListener('click', () => {
      saveGuestSettings({ allowGuest: true }, btnEnableGuest);
    });
  }

  if (btnDisableGuest) {
    btnDisableGuest.addEventListener('click', () => {
      saveGuestSettings({ allowGuest: false }, btnDisableGuest);
    });
  }

  if (btnForceLogoutGuests) {
    btnForceLogoutGuests.addEventListener('click', async () => {
      const ok = window.confirm(
        'Force logout ALL active guests right now?\n\n' +
        '• Logs out every active guest immediately\n' +
        '• Stops all active and queued guest jobs (Media, Image, PDF)\n' +
        '• Immediately auto-cleans all guest files via the 30m Auto-Cleanup system\n' +
        '(Admin sessions, jobs, and files will NOT be affected.)'
      );
      if (!ok) return;

      if (guestLimitFeedback) {
        guestLimitFeedback.style.color = 'var(--dash-muted)';
        guestLimitFeedback.textContent = 'Forcing guest logout, cancelling guest jobs, and cleaning guest files...';
      }
      btnForceLogoutGuests.disabled = true;
      try {
        const res = await fetch('/api/analytics/force-logout-guests', {
          method: 'POST',
          credentials: 'same-origin',
          cache: 'no-store'
        });
        const data = await res.json().catch(() => ({}));
        if (!res.ok || !data.success) {
          if (guestLimitFeedback) {
            guestLimitFeedback.style.color = 'var(--dash-danger)';
            guestLimitFeedback.textContent = data.error || `Force guest logout failed (HTTP ${res.status})`;
          }
          return;
        }
        if (guestLimitFeedback) {
          guestLimitFeedback.style.color = 'var(--dash-success)';
          guestLimitFeedback.textContent = data.message || 'All guest sessions, jobs, and files cleared.';
        }
        if (data.guestLimits) {
          renderGuestLimits(data.guestLimits);
        }
        await triggerRefresh(false);
      } catch (err) {
        if (guestLimitFeedback) {
          guestLimitFeedback.style.color = 'var(--dash-danger)';
          guestLimitFeedback.textContent = 'Force guest logout error: ' + err.message;
        }
      } finally {
        btnForceLogoutGuests.disabled = false;
      }
    });
  }

  if (btnSaveGuestConcurrency && inputGuestMaxConcurrent) {
    btnSaveGuestConcurrency.addEventListener('click', () => {
      const raw = String(inputGuestMaxConcurrent.value || '').trim();
      const n = parseInt(raw, 10);
      if (raw === '' || isNaN(n) || n < 1 || n > 50 || String(n) !== raw) {
        if (guestLimitFeedback) {
          guestLimitFeedback.style.color = 'var(--dash-danger)';
          guestLimitFeedback.textContent = 'Max concurrent guest jobs must be an integer between 1 and 50.';
        }
        return;
      }
      saveGuestSettings({ maxConcurrentJobs: n }, btnSaveGuestConcurrency);
    });
  }

  if (btnSaveGuestLimit && inputGuestMaxMb) {
    btnSaveGuestLimit.addEventListener('click', () => {
      const raw = String(inputGuestMaxMb.value || '').trim();
      const num = parseFloat(raw);
      if (raw === '' || isNaN(num) || num < 0 || num > 102400) {
        if (guestLimitFeedback) {
          guestLimitFeedback.style.color = 'var(--dash-danger)';
          guestLimitFeedback.textContent = 'Enter 0 (Unlimited), or 0.001–102400 MB, or click "No Upload".';
        }
        return;
      }
      saveGuestSettings({ maxUploadMb: num }, btnSaveGuestLimit);
    });
  }

  if (guestPresetButtons && guestPresetButtons.length > 0) {
    guestPresetButtons.forEach((btn) => {
      btn.addEventListener('click', () => {
        const val = btn.getAttribute('data-guest-limit');
        if (val === 'default') {
          saveGuestSettings({ maxUploadMb: null }, btn);
        } else if (val === 'no-upload') {
          if (inputGuestMaxMb) inputGuestMaxMb.value = '';
          saveGuestSettings({ maxUploadMb: 'no-upload' }, btn);
        } else {
          const num = parseFloat(val);
          if (inputGuestMaxMb && !isNaN(num)) inputGuestMaxMb.value = num;
          saveGuestSettings({ maxUploadMb: num }, btn);
        }
      });
    });
  }

  // 5c. Admin Multi-Login & Force Admin Logout Controls
  function renderAdminSessionLimits(al) {
    if (!al) return;
    const badgeEl = document.getElementById('adminMaxSessionsBadge');
    const activeEl = document.getElementById('metricActiveAdminSessions');
    const srcEl = document.getElementById('metricAdminLimitSource');

    if (badgeEl) {
      badgeEl.textContent = al.isUnlimited ? 'Unlimited' : `Max ${al.maxAdminSessions}`;
      badgeEl.className = al.isUnlimited ? 'status-badge status-healthy' : 'status-badge status-warning';
    }
    if (activeEl) {
      const n = Number(al.activeAdminSessions || 0);
      activeEl.textContent = al.isUnlimited
        ? `${n} active`
        : `${n} / ${al.maxAdminSessions} active`;
    }
    if (srcEl) {
      srcEl.textContent = al.source === 'dashboard'
        ? 'Dashboard (SQLite)'
        : (al.source === 'env' ? 'Environment (.env)' : 'Default (Unlimited)');
    }
    if (inputAdminMaxSessions && document.activeElement !== inputAdminMaxSessions) {
      inputAdminMaxSessions.value = al.isUnlimited ? 0 : (al.maxAdminSessions || 0);
    }
  }

  async function saveAdminSessionSettings(maxAdminSessions, activeBtn = null) {
    if (adminLimitFeedback) {
      adminLimitFeedback.style.color = 'var(--dash-muted)';
      adminLimitFeedback.textContent = 'Updating admin login limit...';
    }
    if (activeBtn) activeBtn.disabled = true;
    try {
      const res = await fetch('/api/analytics/admin-limits', {
        method: 'POST',
        credentials: 'same-origin',
        cache: 'no-store',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ maxAdminSessions })
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok || !data.success) {
        if (adminLimitFeedback) {
          adminLimitFeedback.style.color = 'var(--dash-danger)';
          adminLimitFeedback.textContent = data.error || `Failed (HTTP ${res.status})`;
        }
        return;
      }
      if (adminLimitFeedback) {
        adminLimitFeedback.style.color = 'var(--dash-success)';
        adminLimitFeedback.textContent = data.message || 'Admin login limit updated.';
      }
      if (data.adminSessionLimits) renderAdminSessionLimits(data.adminSessionLimits);
      await triggerRefresh(false);
    } catch (err) {
      if (adminLimitFeedback) {
        adminLimitFeedback.style.color = 'var(--dash-danger)';
        adminLimitFeedback.textContent = 'Error updating admin limit: ' + err.message;
      }
    } finally {
      if (activeBtn) activeBtn.disabled = false;
    }
  }

  if (btnSaveAdminMaxSessions && inputAdminMaxSessions) {
    btnSaveAdminMaxSessions.addEventListener('click', () => {
      const raw = String(inputAdminMaxSessions.value || '').trim();
      const n = parseInt(raw, 10);
      if (raw === '' || isNaN(n) || n < 0 || n > 50 || String(n) !== raw) {
        if (adminLimitFeedback) {
          adminLimitFeedback.style.color = 'var(--dash-danger)';
          adminLimitFeedback.textContent = 'Enter an integer between 0 (Unlimited) and 50.';
        }
        return;
      }
      saveAdminSessionSettings(n, btnSaveAdminMaxSessions);
    });
  }

  if (adminSessionPresetButtons && adminSessionPresetButtons.length > 0) {
    adminSessionPresetButtons.forEach((btn) => {
      btn.addEventListener('click', () => {
        const val = parseInt(btn.getAttribute('data-admin-limit'), 10);
        if (!isNaN(val)) {
          if (inputAdminMaxSessions) inputAdminMaxSessions.value = val;
          saveAdminSessionSettings(val, btn);
        }
      });
    });
  }

  async function triggerForceLogoutAdmins(scope, activeBtn) {
    const confirmMsg = scope === 'others'
      ? 'Log out all OTHER active admin devices/browsers while keeping this session logged in?'
      : 'Force logout ALL active admin sessions everywhere (including this device)? You will need to sign in again.';
    if (!window.confirm(confirmMsg)) return;

    if (adminLimitFeedback) {
      adminLimitFeedback.style.color = 'var(--dash-muted)';
      adminLimitFeedback.textContent = 'Revoking admin sessions...';
    }
    if (activeBtn) activeBtn.disabled = true;
    try {
      const res = await fetch('/api/analytics/force-logout-admins', {
        method: 'POST',
        credentials: 'same-origin',
        cache: 'no-store',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ scope })
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok || !data.success) {
        if (adminLimitFeedback) {
          adminLimitFeedback.style.color = 'var(--dash-danger)';
          adminLimitFeedback.textContent = data.error || `Failed (HTTP ${res.status})`;
        }
        return;
      }
      if (!data.keptCurrent) {
        try { localStorage.removeItem('ayush_session_token'); } catch (e) {}
        window.location.href = '/login?logout=1';
        return;
      }
      if (adminLimitFeedback) {
        adminLimitFeedback.style.color = 'var(--dash-success)';
        adminLimitFeedback.textContent = data.message || 'Other admin sessions logged out.';
      }
      if (data.adminSessionLimits) renderAdminSessionLimits(data.adminSessionLimits);
      await triggerRefresh(false);
    } catch (err) {
      if (adminLimitFeedback) {
        adminLimitFeedback.style.color = 'var(--dash-danger)';
        adminLimitFeedback.textContent = 'Error logging out admins: ' + err.message;
      }
    } finally {
      if (activeBtn) activeBtn.disabled = false;
    }
  }

  if (btnForceLogoutOtherAdmins) {
    btnForceLogoutOtherAdmins.addEventListener('click', () => triggerForceLogoutAdmins('others', btnForceLogoutOtherAdmins));
  }
  if (btnForceLogoutAllAdmins) {
    btnForceLogoutAllAdmins.addEventListener('click', () => triggerForceLogoutAdmins('all', btnForceLogoutAllAdmins));
  }

  // 5d. Server Storage Quota Control
  if (btnSaveStorageQuota && inputServerStorageQuotaMb) {
    btnSaveStorageQuota.addEventListener('click', async () => {
      const raw = String(inputServerStorageQuotaMb.value || '').trim();
      const num = parseFloat(raw);
      if (raw === '' || isNaN(num) || num < 0 || num > 1024000 || (num > 0 && num < 10)) {
        if (storageQuotaFeedback) {
          storageQuotaFeedback.style.color = 'var(--dash-danger)';
          storageQuotaFeedback.textContent = 'Enter 0 (Unlimited) or 10–1024000 MB.';
        }
        return;
      }
      btnSaveStorageQuota.disabled = true;
      try {
        const res = await fetch('/api/analytics/storage-quota', {
          method: 'POST',
          credentials: 'same-origin',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ maxStorageMb: num })
        });
        const data = await res.json().catch(() => ({}));
        if (!res.ok || !data.success) throw new Error(data.error || `HTTP ${res.status}`);
        if (storageQuotaFeedback) {
          storageQuotaFeedback.style.color = 'var(--dash-success)';
          storageQuotaFeedback.textContent = data.message;
        }
        await triggerRefresh(false);
      } catch (err) {
        if (storageQuotaFeedback) {
          storageQuotaFeedback.style.color = 'var(--dash-danger)';
          storageQuotaFeedback.textContent = err.message;
        }
      } finally {
        btnSaveStorageQuota.disabled = false;
      }
    });
  }

  // 5e. Change Admin Password / Username
  if (btnChangeAdminCredentials) {
    btnChangeAdminCredentials.addEventListener('click', async () => {
      const currentPassword = inputCurrentAdminPwd ? inputCurrentAdminPwd.value : '';
      const newUsername = inputNewAdminUsername ? inputNewAdminUsername.value.trim() : '';
      const newPassword = inputNewAdminPwd ? inputNewAdminPwd.value : '';
      const logoutOthers = Boolean(chkLogoutOtherAdmins && chkLogoutOtherAdmins.checked);

      if (!currentPassword || !newPassword || newPassword.length < 6) {
        if (adminCredsFeedback) {
          adminCredsFeedback.style.color = 'var(--dash-danger)';
          adminCredsFeedback.textContent = 'Enter current password and a new password (min 6 chars).';
        }
        return;
      }
      btnChangeAdminCredentials.disabled = true;
      try {
        const res = await fetch('/api/auth/change-password', {
          method: 'POST',
          credentials: 'same-origin',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ currentPassword, newPassword, newUsername, logoutOthers })
        });
        const data = await res.json().catch(() => ({}));
        if (!res.ok || !data.success) throw new Error(data.error || `HTTP ${res.status}`);
        if (adminCredsFeedback) {
          adminCredsFeedback.style.color = 'var(--dash-success)';
          adminCredsFeedback.textContent = data.message || 'Updated!';
        }
        if (inputCurrentAdminPwd) inputCurrentAdminPwd.value = '';
        if (inputNewAdminPwd) inputNewAdminPwd.value = '';
        await refreshLiveSessions();
      } catch (err) {
        if (adminCredsFeedback) {
          adminCredsFeedback.style.color = 'var(--dash-danger)';
          adminCredsFeedback.textContent = err.message;
        }
      } finally {
        btnChangeAdminCredentials.disabled = false;
      }
    });
  }

  // 5f. Live Active Sessions Viewer & Individual Kick
  async function refreshLiveSessions() {
    if (!liveSessionsList) return;
    try {
      const res = await fetch(`/api/analytics/sessions?t=${Date.now()}`, {
        credentials: 'same-origin',
        cache: 'no-store'
      });
      if (!res.ok) return;
      const data = await res.json().catch(() => ({}));
      const list = Array.isArray(data.sessions) ? data.sessions : [];
      if (liveSessionCountBadge) liveSessionCountBadge.textContent = `${list.length} active`;
      if (list.length === 0) {
        liveSessionsList.innerHTML = '<div style="color:var(--dash-muted); padding:12px 0; text-align:center;">No active sessions found.</div>';
        return;
      }
      liveSessionsList.innerHTML = list.map((s) => {
        const roleColor = s.role === 'admin' ? 'var(--dash-primary)' : 'var(--dash-warning)';
        const lastTime = s.lastActive ? new Date(s.lastActive).toLocaleTimeString() : 'Now';
        const expTime = s.expiresAt ? new Date(s.expiresAt).toLocaleTimeString() : '-';
        return `
          <div class="metric-item" style="gap:8px;">
            <div style="display:flex; flex-direction:column; gap:2px;">
              <span style="font-size:13px; font-weight:600; color:${roleColor};">${escapeHtml(s.role.toUpperCase())} · ${escapeHtml(s.username)}${s.isCurrent ? ' (This Device)' : ''}</span>
              <span style="font-size:11px; color:var(--dash-muted);">Last active: ${escapeHtml(lastTime)} · Expires: ${escapeHtml(expTime)}</span>
            </div>
            <button class="btn-dash btn-kick-session" data-session-id="${escapeHtml(s.sessionId)}" type="button" style="padding:4px 10px; font-size:11px; color:var(--dash-danger); border-color:rgba(239,68,68,0.45);">${s.isCurrent ? 'Logout Self' : 'Kick'}</button>
          </div>
        `;
      }).join('');

      liveSessionsList.querySelectorAll('.btn-kick-session').forEach((btn) => {
        btn.addEventListener('click', async () => {
          const sid = btn.getAttribute('data-session-id');
          if (!sid) return;
          btn.disabled = true;
          try {
            const kRes = await fetch(`/api/analytics/sessions/${encodeURIComponent(sid)}/kick`, {
              method: 'POST',
              credentials: 'same-origin'
            });
            const kData = await kRes.json().catch(() => ({}));
            if (kRes.ok && kData.success) {
              await refreshLiveSessions();
              await triggerRefresh(false);
            }
          } finally {
            btn.disabled = false;
          }
        });
      });
    } catch (e) {}
  }

  if (btnRefreshSessions) {
    btnRefreshSessions.addEventListener('click', () => refreshLiveSessions());
  }

  function renderGuestLimits(gl) {
    if (!gl) return;
    const badgeEl = document.getElementById('guestUploadLimitBadge');
    const allowEl = document.getElementById('metricAllowGuest');
    const srcEl = document.getElementById('metricGuestLimitSource');

    if (badgeEl) {
      if (gl.isUploadBlocked) {
        badgeEl.textContent = 'No Upload';
        badgeEl.className = 'status-badge status-danger';
      } else {
        badgeEl.textContent = gl.isUnlimited ? 'Unlimited' : `${gl.maxUploadMb} MB`;
        badgeEl.className = gl.allowGuest ? 'status-badge status-healthy' : 'status-badge status-warning';
      }
    }
    if (allowEl) {
      allowEl.textContent = gl.allowGuest
        ? 'Enabled'
        : `Disabled (active guests expire after ${gl.inactiveRevokeMinutes || 40}m idle)`;
      allowEl.style.color = gl.allowGuest ? 'var(--dash-success)' : 'var(--dash-warning)';
    }
    if (btnEnableGuest && btnDisableGuest) {
      btnEnableGuest.style.borderColor = gl.allowGuest ? 'var(--dash-success)' : 'var(--dash-border)';
      btnEnableGuest.style.color = gl.allowGuest ? 'var(--dash-success)' : 'var(--dash-text)';
      btnDisableGuest.style.borderColor = !gl.allowGuest ? 'var(--dash-warning)' : 'var(--dash-border)';
      btnDisableGuest.style.color = !gl.allowGuest ? 'var(--dash-warning)' : 'var(--dash-text)';
    }
    if (inputGuestMaxConcurrent && document.activeElement !== inputGuestMaxConcurrent) {
      inputGuestMaxConcurrent.value = gl.maxConcurrentJobs || 1;
    }
    if (srcEl) {
      const srcLabel = gl.source === 'dashboard'
        ? (gl.isUploadBlocked ? 'Dashboard (No Upload)' : 'Dashboard (SQLite)')
        : (gl.source === 'env' ? 'Environment (.env)' : 'Default (100 MB)');
      srcEl.textContent = srcLabel;
    }
    if (inputGuestMaxMb && document.activeElement !== inputGuestMaxMb) {
      if (gl.isUploadBlocked) {
        inputGuestMaxMb.value = '';
        inputGuestMaxMb.placeholder = 'No Upload (blocked)';
      } else {
        inputGuestMaxMb.placeholder = '0 = Unlimited';
        inputGuestMaxMb.value = gl.isUnlimited ? 0 : (gl.maxUploadMb ?? 100);
      }
    }
  }

  // 5. Run cleanup button
  if (btnTriggerCleanup) {
    btnTriggerCleanup.addEventListener('click', async () => {
      btnTriggerCleanup.disabled = true;
      btnTriggerCleanup.classList.add('is-working');
      btnTriggerCleanup.textContent = 'Cleaning...';
      try {
        const res = await fetch('/api/cleanup/run', {
          method: 'POST',
          credentials: 'same-origin'
        });
        const data = await res.json();
        alert(`Cleanup finished: ${data.totalDeleted || 0} files deleted.`);
        triggerRefresh(false);
      } catch (e) {
        alert('Cleanup error: ' + e.message);
      } finally {
        btnTriggerCleanup.disabled = false;
        btnTriggerCleanup.classList.remove('is-working');
        btnTriggerCleanup.textContent = 'Run Cleanup';
      }
    });
  }

  function escapeHtml(str) {
    if (str === null || str === undefined) return '';
    return String(str)
      .replace(/&/g, '&amp;')
      .replace(/'/g, '&#39;')
      .replace(/"/g, '&quot;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;');
  }

  function formatDuration(sec) {
    const s = Math.floor(sec % 60);
    const m = Math.floor((sec / 60) % 60);
    const h = Math.floor((sec / 3600) % 24);
    const d = Math.floor(sec / 86400);
    const parts = [];
    if (d > 0) parts.push(`${d}d`);
    if (h > 0) parts.push(`${h}h`);
    if (m > 0) parts.push(`${m}m`);
    parts.push(`${s}s`);
    return parts.join(' ');
  }

  async function fetchDashboardStats() {
    try {
      const res = await fetch(`/api/analytics/stats?t=${Date.now()}`, {
        credentials: 'same-origin',
        cache: 'no-store'
      });
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const data = await res.json();
      renderDashboard(data);
    } catch (e) {
      console.warn('[Dashboard] Failed to fetch stats:', e.message);
      const badge = document.getElementById('serverStatusBadge');
      const text = document.getElementById('serverStatusText');
      if (badge && text) {
        badge.className = 'status-badge status-danger';
        text.textContent = 'Offline';
      }
    }
  }

  function renderDashboard(data) {
    if (!data) return;

    // 1. Server status & uptime
    const serverBadge = document.getElementById('serverStatusBadge');
    const serverText = document.getElementById('serverStatusText');
    const uptimeBadge = document.getElementById('uptimeBadge');

    if (serverBadge && serverText) {
      serverBadge.className = 'status-badge status-healthy';
      serverText.textContent = 'Online';
    }

    if (uptimeBadge && data.server) {
      uptimeBadge.textContent = 'Uptime: ' + formatDuration(data.server.uptimeSeconds || 0);
    }

    // 2. Stat Cards
    const completedEl = document.getElementById('statCompletedJobs');
    const successRateEl = document.getElementById('statSuccessRate');
    if (completedEl && data.processing) {
      completedEl.textContent = data.processing.completedJobs || 0;
      const total = data.processing.totalJobs || 0;
      const success = data.processing.completedJobs || 0;
      const rate = total > 0 ? Math.round((success / total) * 100) : 100;
      if (successRateEl) {
        successRateEl.textContent = `Success rate: ${rate}% (${total} total)`;
      }
    }

    const activeEl = document.getElementById('statActiveJobs');
    const queuedEl = document.getElementById('statQueuedJobs');
    if (activeEl && data.ffmpeg) {
      activeEl.textContent = `${data.ffmpeg.activeWorkers || 0} / ${data.ffmpeg.maxConcurrency || 1}`;
      if (inputConcurrency) {
        inputConcurrency.value = data.ffmpeg.maxConcurrency || 1;
      }
    }
    if (queuedEl && data.processing) {
      queuedEl.textContent = `${data.processing.queuedJobs || 0} jobs waiting in queue`;
    }

    const procRamEl = document.getElementById('statProcessRam');
    const heapRamEl = document.getElementById('statHeapRam');
    if (procRamEl && data.server?.processMemory) {
      procRamEl.textContent = data.server.processMemory.rssFormatted || '0 MB';
      if (heapRamEl) {
        heapRamEl.textContent = `Heap: ${data.server.processMemory.heapUsedFormatted || '0 MB'}`;
      }
    }

    const freeStorageEl = document.getElementById('statFreeStorage');
    const totalStorageEl = document.getElementById('statTotalStorage');
    if (freeStorageEl && data.storage?.diskStorage) {
      freeStorageEl.textContent = data.storage.diskStorage.freeFormatted || '0 GB';
      if (totalStorageEl) {
        totalStorageEl.textContent = `Total capacity: ${data.storage.diskStorage.totalFormatted || '0 GB'}`;
      }
    }

    // 3. System Metrics Panel
    const platformEl = document.getElementById('metricPlatform');
    if (platformEl && data.server) {
      const envTag = data.server.isAndroidApp ? '(Android App)' : (data.server.isTermux ? '(Termux)' : '');
      platformEl.textContent = `${data.server.platform || 'Linux'} ${envTag}`.trim();
    }

    const nodeEl = document.getElementById('metricNodeVersion');
    if (nodeEl && data.server) {
      nodeEl.textContent = data.server.nodeVersion || '';
    }

    const ramLoadEl = document.getElementById('metricSystemRamLoad');
    const progressRamEl = document.getElementById('progressSystemRam');
    if (ramLoadEl && data.server?.systemMemory) {
      const pct = data.server.systemMemory.usedPercent || 0;
      ramLoadEl.textContent = `${pct}% (${data.server.systemMemory.freeFormatted} free)`;
      if (progressRamEl) {
        progressRamEl.style.width = `${pct}%`;
        progressRamEl.style.background = pct > 85 ? 'var(--dash-danger)' : (pct > 70 ? 'var(--dash-warning)' : 'var(--dash-primary)');
      }
    }

    // 4. Processing Metrics Panel
    const qCountEl = document.getElementById('metricQueuedCount');
    if (qCountEl && data.processing) qCountEl.textContent = data.processing.queuedJobs || 0;

    const actCountEl = document.getElementById('metricActiveWorkers');
    if (actCountEl && data.ffmpeg) actCountEl.textContent = data.ffmpeg.activeWorkers || 0;

    const avgDurEl = document.getElementById('metricAvgDuration');
    if (avgDurEl && data.processing) avgDurEl.textContent = `${data.processing.avgProcessingTimeSeconds || 0}s`;

    const mediaSizeEl = document.getElementById('metricTotalMediaSize');
    if (mediaSizeEl && data.processing) mediaSizeEl.textContent = data.processing.totalProcessedMediaSize || '0 B';

    // 5. Image Studio Metrics Panel
    const imgBadge = document.getElementById('badgeImageStatus');
    if (imgBadge && data.image) {
      if (data.image.isProcessing) {
        imgBadge.className = 'status-badge status-warning';
        imgBadge.textContent = `Active (${data.image.currentOperation || 'processing'})`;
      } else {
        imgBadge.className = 'status-badge status-healthy';
        imgBadge.textContent = 'Idle';
      }
    }
    const imgCompEl = document.getElementById('metricImageCompleted');
    if (imgCompEl && data.image) imgCompEl.textContent = data.image.totalProcessed || 0;

    const imgFailEl = document.getElementById('metricImageFailed');
    if (imgFailEl && data.image) imgFailEl.textContent = data.image.failed || 0;

    const imgAvgDurEl = document.getElementById('metricImageAvgDuration');
    if (imgAvgDurEl && data.image) imgAvgDurEl.textContent = `${data.image.avgProcessingTimeSeconds || 0}s`;

    const imgSizeEl = document.getElementById('metricImageTotalSize');
    if (imgSizeEl && data.image) imgSizeEl.textContent = data.image.totalProcessedSize || '0 B';

    // 6. PDF Studio Metrics Panel
    const pdfBadge = document.getElementById('badgePdfStatus');
    if (pdfBadge && data.pdf) {
      if (data.pdf.isProcessing) {
        pdfBadge.className = 'status-badge status-warning';
        pdfBadge.textContent = `Active (${data.pdf.currentTool || 'processing'})`;
      } else {
        pdfBadge.className = 'status-badge status-healthy';
        pdfBadge.textContent = 'Idle';
      }
    }
    const pdfCompEl = document.getElementById('metricPdfCompleted');
    if (pdfCompEl && data.pdf) pdfCompEl.textContent = data.pdf.totalProcessed || 0;

    const pdfFailEl = document.getElementById('metricPdfFailed');
    if (pdfFailEl && data.pdf) pdfFailEl.textContent = data.pdf.failed || 0;

    const pdfAvgDurEl = document.getElementById('metricPdfAvgDuration');
    if (pdfAvgDurEl && data.pdf) pdfAvgDurEl.textContent = `${data.pdf.avgProcessingTimeSeconds || 0}s`;

    const pdfSizeEl = document.getElementById('metricPdfTotalSize');
    if (pdfSizeEl && data.pdf) pdfSizeEl.textContent = data.pdf.totalProcessedSize || '0 B';

    // 7. Storage Panel
    const appStorageBadge = document.getElementById('appStorageBadge');
    if (appStorageBadge && data.storage?.totalAppStorage) {
      appStorageBadge.textContent = `${data.storage.totalAppStorage.formatted} used`;
    }

    const sTempEl = document.getElementById('storageTempUploads');
    if (sTempEl && data.storage?.tempUploads) sTempEl.textContent = data.storage.tempUploads.formatted || '0 B';

    const sProcEl = document.getElementById('storageProcessed');
    if (sProcEl && data.storage?.processed) sProcEl.textContent = data.storage.processed.formatted || '0 B';

    const sPdfEl = document.getElementById('storagePdfOutputs');
    if (sPdfEl && data.storage?.pdfOutputs) sPdfEl.textContent = data.storage.pdfOutputs.formatted || '0 B';

    const sThumbsEl = document.getElementById('storageThumbs');
    if (sThumbsEl && data.storage?.tempThumbs) sThumbsEl.textContent = data.storage.tempThumbs.formatted || '0 B';

    const sRetentionEl = document.getElementById('storageRetention');
    if (sRetentionEl && data.storage) sRetentionEl.textContent = `${data.storage.retentionMinutes || 30} minutes`;

    // 7b. Guest Policy & Quota Panel
    if (data.guestLimits) {
      renderGuestLimits(data.guestLimits);
    }

    // 8. Admin Sessions & Multi-Login Panel
    if (data.adminSessionLimits) {
      renderAdminSessionLimits(data.adminSessionLimits);
    }

    // 9. Battery & Temperature + Server Storage Quota
    const battEl = document.getElementById('metricBatteryStatus');
    if (battEl) {
      const b = data.battery;
      if (b && b.available) {
        const tempTxt = b.temperatureC !== null ? ` · ${b.temperatureC}°C` : '';
        battEl.textContent = `${b.percentage}% (${b.status}${tempTxt})`;
        battEl.style.color = b.isOverheating || b.isLow ? 'var(--dash-danger)' : 'var(--dash-success)';
      } else {
        battEl.textContent = 'Not available on host';
        battEl.style.color = 'var(--dash-muted)';
      }
    }
    if (data.storageQuota && inputServerStorageQuotaMb && document.activeElement !== inputServerStorageQuotaMb) {
      inputServerStorageQuotaMb.value = data.storageQuota.isUnlimited ? 0 : (data.storageQuota.maxStorageMb || 0);
    }
    refreshLiveSessions();

    // 6. Recent Errors Panel
    const errorContainer = document.getElementById('errorListContainer');
    const errorBadge = document.getElementById('errorCountBadge');
    const recentErrors = data.processing?.recentErrors || [];

    if (errorBadge) {
      errorBadge.textContent = `${recentErrors.length} Issue(s)`;
      errorBadge.className = recentErrors.length > 0 ? 'status-badge status-warning' : 'status-badge status-healthy';
    }

    if (errorContainer) {
      if (recentErrors.length === 0) {
        errorContainer.innerHTML = '<div style="color:var(--dash-muted); padding:16px 0; text-align:center;">No recent errors or warnings. Server is running smoothly.</div>';
      } else {
        errorContainer.innerHTML = recentErrors.map(err => {
          let timeDisplay = 'Earlier';
          if (err.completedAt) {
            try {
              timeDisplay = new Date(err.completedAt).toLocaleTimeString();
            } catch (e) {}
          }
          return `
            <div class="error-item">
              <div><strong>${escapeHtml(err.name || 'Job issue')}</strong> (${escapeHtml(err.operation || 'process')}):</div>
              <div style="color:var(--dash-danger); margin-top:2px;">${escapeHtml(err.error || 'Interrupted or failed')}</div>
              <div style="color:var(--dash-muted); font-size:11px; margin-top:2px;">${escapeHtml(timeDisplay)}</div>
            </div>
          `;
        }).join('');
      }
    }
  }

  async function refreshCapabilities() {
    const grid = document.getElementById('capabilitiesGrid');
    const badge = document.getElementById('capabilitiesSummaryBadge');
    if (!grid) return;
    try {
      const res = await fetch('/api/system/capabilities', { credentials: 'include' });
      const data = await res.json();
      if (!res.ok || !data.success || !data.capabilities) return;
      const caps = data.capabilities;

      const coreEntries = [
        { label: 'Node.js', item: caps.nodejs, toolType: 'system' },
        { label: 'SQLite (WAL)', item: caps.sqlite, toolType: 'system' },
        { label: 'Sharp', item: caps.sharp, toolType: 'system' },
        { label: 'Sharp WASM', item: caps.sharpWasm, toolType: 'system' }
      ];

      const cliEntries = Array.isArray(caps.dynamicTools) && caps.dynamicTools.length > 0
        ? caps.dynamicTools
            .filter((t) => String(t.id || '').toLowerCase() !== 'node')
            .map((t) => ({
              label: t.label || t.id,
              item: t,
              toolType: t.toolType || 'system'
            }))
        : [
            { label: 'FFmpeg', item: caps.ffmpeg, toolType: caps.ffmpeg?.toolType || 'system' },
            { label: 'FFprobe', item: caps.ffprobe, toolType: caps.ffprobe?.toolType || 'system' },
            { label: 'qpdf', item: caps.qpdf, toolType: caps.qpdf?.toolType || 'system' },
            { label: 'Ghostscript', item: caps.ghostscript, toolType: caps.ghostscript?.toolType || 'system' },
            { label: 'Poppler', item: caps.poppler, toolType: caps.poppler?.toolType || 'system' },
            { label: 'pdftoppm', item: caps.pdftoppm, toolType: caps.pdftoppm?.toolType || 'system' },
            { label: 'pdfinfo', item: caps.pdfinfo, toolType: caps.pdfinfo?.toolType || 'system' }
          ];

      const entries = [...coreEntries, ...cliEntries];
      const availableCount = entries.filter((e) => e.item && e.item.available).length;
      if (badge) {
        badge.textContent = `${availableCount}/${entries.length} Ready`;
        badge.className = availableCount === entries.length ? 'status-badge status-healthy' : 'status-badge status-warning';
      }
      grid.innerHTML = entries.map(({ label, item, toolType }) => {
        const ok = Boolean(item && item.available);
        const ver = item?.version ? `v${String(item.version).replace(/^v/, '')}` : (ok ? 'Available' : 'Not installed');
        const isUser = String(toolType || '').toLowerCase() === 'user';
        const typeBadgeBg = isUser ? 'rgba(245,158,11,0.16)' : 'rgba(56,189,248,0.14)';
        const typeBadgeColor = isUser ? 'var(--dash-warning)' : 'var(--dash-primary)';
        const typeBadgeText = isUser ? 'USER' : 'SYSTEM';
        const detail = !ok && item?.error ? `<div style="font-size:10px; color:var(--dash-danger); margin-top:2px;">${escapeHtml(item.error)}</div>` : '';
        return `
          <div class="metric-item" style="border:1px solid var(--dash-border); border-radius:8px; padding:8px 10px;">
            <div>
              <div style="display:flex; align-items:center; gap:6px; flex-wrap:wrap;">
                <span class="metric-label">${escapeHtml(label)}</span>
                <span style="font-size:10px; font-weight:700; padding:1px 6px; border-radius:4px; background:${typeBadgeBg}; color:${typeBadgeColor}; letter-spacing:0.3px;">${typeBadgeText}</span>
              </div>
              ${detail}
            </div>
            <span class="metric-value" style="color:${ok ? 'var(--dash-success)' : 'var(--dash-danger)'}; font-size:12px;">${ok ? '✓ ' : '✕ '}${escapeHtml(ver)}</span>
          </div>
        `;
      }).join('');
    } catch (_) {}
  }

  async function refreshSimpleServerPanel() {
    if (!simpleServerDashBadge) return;
    try {
      const res = await fetch(`/api/simpleserver-status?t=${Date.now()}`, {
        credentials: 'same-origin',
        cache: 'no-store'
      });
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      const data = await res.json();
      const port = Number(data.port) || 5000;
      const isOnline = Boolean(data.online);
      const isEmbedded = Boolean(data.embedded);
      const resolver = window.AyushPortResolver;
      const target = resolver
        ? resolver.resolvePortTarget(port, data.subdomain || 'app', data.publicUrl || null)
        : { url: `http://${window.location.hostname || 'localhost'}:${port}`, label: `Open :${port}` };

      simpleServerDashBadge.textContent = isOnline ? `🟢 Running (:${port})` : `⚪ Stopped (:${port})`;
      simpleServerDashBadge.className = isOnline ? 'status-badge status-healthy' : 'status-badge status-warning';
      simpleServerDashBadge.style.background = isOnline ? '' : 'rgba(148,163,184,0.14)';
      simpleServerDashBadge.style.color = isOnline ? '' : 'var(--dash-muted)';

      if (metricSimpleServerStatus) {
        metricSimpleServerStatus.textContent = isOnline ? `Running on :${port}` : `Stopped (Port :${port})`;
        metricSimpleServerStatus.style.color = isOnline ? 'var(--dash-success)' : 'var(--dash-muted)';
      }
      if (linkSimpleServerDashUrl && target.url && target.url !== '#') {
        linkSimpleServerDashUrl.href = target.url;
        linkSimpleServerDashUrl.textContent = target.url;
      }
      if (btnDashOpenSimple && target.url && target.url !== '#') {
        btnDashOpenSimple.href = target.url;
      }
      if (metricSimpleServerRoot) {
        metricSimpleServerRoot.textContent = data.rootDir || (isEmbedded ? 'Default Android Storage' : 'External / APK Controlled');
      }
      if (metricSimpleServerMeta) {
        const lanText = data.allowLan === true ? 'LAN: ON' : (data.allowLan === false ? 'Localhost Only' : 'LAN: Auto');
        const authText = data.authMode ? `Auth: ${data.authMode}` : 'SHTTPS';
        metricSimpleServerMeta.textContent = `${lanText} • ${authText}`;
      }
      if (btnDashStartSimple) {
        const canStart = isEmbedded && !isOnline;
        btnDashStartSimple.disabled = !canStart;
        btnDashStartSimple.style.opacity = canStart ? '1' : '0.5';
      }
      if (btnDashStopSimple) {
        const canStop = isEmbedded && isOnline;
        btnDashStopSimple.disabled = !canStop;
        btnDashStopSimple.style.opacity = canStop ? '1' : '0.5';
      }
      if (simpleServerDashFeedback && !isEmbedded) {
        simpleServerDashFeedback.textContent = 'Remote Start/Stop is active when running inside the AyushServer Studio Android App; external SHTTPS status probe is active.';
      }
    } catch (err) {
      if (simpleServerDashBadge) {
        simpleServerDashBadge.textContent = 'Unavailable';
        simpleServerDashBadge.className = 'status-badge status-warning';
      }
    }
  }

  async function toggleSimpleServer(action) {
    const startBtn = btnDashStartSimple;
    const stopBtn = btnDashStopSimple;
    if (startBtn) startBtn.disabled = true;
    if (stopBtn) stopBtn.disabled = true;
    if (simpleServerDashBadge) {
      simpleServerDashBadge.textContent = action === 'start' ? 'Starting...' : 'Stopping...';
      simpleServerDashBadge.className = 'status-badge status-warning';
    }
    if (simpleServerDashFeedback) {
      simpleServerDashFeedback.textContent = action === 'start'
        ? 'Starting Simple HTTP Server...'
        : 'Stopping Simple HTTP Server...';
      simpleServerDashFeedback.style.color = 'var(--dash-muted)';
    }
    try {
      const res = await fetch(`/api/simpleserver/${action}`, {
        method: 'POST',
        credentials: 'same-origin'
      });
      const data = await res.json().catch(() => ({}));
      if (!res.ok || !data.success) {
        throw new Error(data.error || `Failed to ${action} Simple HTTP Server`);
      }
      if (simpleServerDashFeedback) {
        simpleServerDashFeedback.textContent = action === 'start'
          ? 'Simple HTTP Server start requested — syncing live status...'
          : 'Simple HTTP Server stop requested — syncing live status...';
        simpleServerDashFeedback.style.color = 'var(--dash-success)';
      }
      setTimeout(refreshSimpleServerPanel, 550);
      setTimeout(refreshSimpleServerPanel, 1300);
    } catch (err) {
      if (simpleServerDashFeedback) {
        simpleServerDashFeedback.textContent = err.message;
        simpleServerDashFeedback.style.color = 'var(--dash-danger)';
      }
      await refreshSimpleServerPanel();
    }
  }

  if (btnDashStartSimple) {
    btnDashStartSimple.addEventListener('click', () => toggleSimpleServer('start'));
  }
  if (btnDashStopSimple) {
    btnDashStopSimple.addEventListener('click', () => toggleSimpleServer('stop'));
  }
  if (btnDashRefreshSimple) {
    btnDashRefreshSimple.addEventListener('click', refreshSimpleServerPanel);
  }

  // Initial load and start timer
  const initialMs = refreshIntervalSelect ? parseInt(refreshIntervalSelect.value, 10) : 10000;
  triggerRefresh(false);
  refreshCapabilities();
  setupAutoRefresh(initialMs);
})();
