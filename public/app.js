// Termux FFmpeg Web Studio - Direct Storage Client

// State
let selectedMedia = null;
let currentExplorerDir = '/sdcard';
let explorerAllowedRoots = ['/sdcard'];
let currentParentDir = null;
let currentJobId = null;
let isConversionRunning = false;
let eventSource = null;
let ffmpegCapabilities = null;

// DOM Elements
const sidebar = document.getElementById('appSidebar');
const btnMobileMenu = document.getElementById('btnMobileMenu');
const ffmpegVersionText = document.getElementById('ffmpegVersionText');
const toastContainer = document.getElementById('toastContainer');

async function readApiPayload(res) {
  const raw = await res.text();
  if (!raw) return {};
  try {
    return JSON.parse(raw);
  } catch (err) {
    const message = raw.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim().slice(0, 200);
    return { error: message || `Request failed (${res.status})` };
  }
}

// Explorer DOM
const btnOpenExplorer = document.getElementById('btnOpenExplorer');
const fileExplorerModal = document.getElementById('fileExplorerModal');
const btnCloseExplorer = document.getElementById('btnCloseExplorer');
const btnCancelExplorer = document.getElementById('btnCancelExplorer');
const btnExplorerUp = document.getElementById('btnExplorerUp');
const btnExplorerRefresh = document.getElementById('btnExplorerRefresh');
const explorerBreadcrumbs = document.getElementById('explorerBreadcrumbs');
const explorerItemList = document.getElementById('explorerItemList');
const explorerLoading = document.getElementById('explorerLoading');
const explorerErrorBanner = document.getElementById('explorerErrorBanner');
const directPathInput = document.getElementById('directPathInput');
const btnLoadPath = document.getElementById('btnLoadPath');

// Selected Media DOM
const selectedMediaCard = document.getElementById('selectedMediaCard');
const selectedMediaIcon = document.getElementById('selectedMediaIcon');
const selectedMediaName = document.getElementById('selectedMediaName');
const selectedMediaPath = document.getElementById('selectedMediaPath');
const selectedMetaPills = document.getElementById('selectedMetaPills');
const btnReopenExplorer = document.getElementById('btnReopenExplorer');
const btnProceedToOperations = document.getElementById('btnProceedToOperations');
const targetFileNameDisplay = document.getElementById('targetFileNameDisplay');

// Active Job DOM
const noActiveJobState = document.getElementById('noActiveJobState');
const activeJobMonitor = document.getElementById('activeJobMonitor');
const activeJobTitle = document.getElementById('activeJobTitle');
const activeJobStatusPill = document.getElementById('activeJobStatusPill');
const activeJobCommand = document.getElementById('activeJobCommand');
const activePercentDisplay = document.getElementById('activePercentDisplay') || document.getElementById('percentageText');
const activeTimeDisplay = document.getElementById('activeTimeDisplay') || document.getElementById('timeText');
const activeDurationDisplay = document.getElementById('activeDurationDisplay') || document.getElementById('durationText');
const activeSpeedDisplay = document.getElementById('activeSpeedDisplay') || document.getElementById('speedText');
const activeFilenameDisplay = document.getElementById('activeFilenameDisplay') || document.getElementById('filenameText');
const activeProgressBar = document.getElementById('progressBar') || document.getElementById('activeProgressBar');
const progressBar = activeProgressBar;
const activePulse = document.getElementById('activePulse');
const termuxLiveStatus = document.getElementById('termuxLiveStatus');
let jobPollingInterval = null;
const jobResultPreviewBox = document.getElementById('jobResultPreviewBox');
const mediaPreviewContainer = document.getElementById('mediaPreviewContainer');
const savedPathLocation = document.getElementById('savedPathLocation');
const btnCopySavedPath = document.getElementById('btnCopySavedPath');
const btnUseAsInput = document.getElementById('btnUseAsInput');
const resultMetaSize = document.getElementById('resultMetaSize');
const btnViewActiveLogs = document.getElementById('btnViewActiveLogs');
const btnCancelJob = document.getElementById('btnCancelJob');

// Modal & Logs DOM
const logModal = document.getElementById('logModal');
const modalCmdText = document.getElementById('modalCmdText');
const modalLogContent = document.getElementById('modalLogContent');
const historyContainer = document.getElementById('historyContainer');
const btnRefreshHistory = document.getElementById('btnRefreshHistory');
const btnClearHistory = document.getElementById('btnClearHistory');

// New Helper DOM
const storageNoticeBanner = document.getElementById('storageNoticeBanner');
const btnCopyStorageCmd = document.getElementById('btnCopyStorageCmd');
const explorerSearchInput = document.getElementById('explorerSearchInput');
const btnClearSearch = document.getElementById('btnClearSearch');
const btnDownloadOutput = document.getElementById('btnDownloadOutput');
const btnProminentDownload = document.getElementById('btnProminentDownload');
const btnMediaModeLocal = document.getElementById('btnMediaModeLocal');
const btnMediaModeRemote = document.getElementById('btnMediaModeRemote');
const mediaLocalSection = document.getElementById('mediaLocalSection');
const mediaRemoteSection = document.getElementById('mediaRemoteSection');
const mediaDropzone = document.getElementById('mediaDropzone');
const mediaFileInput = document.getElementById('mediaFileInput');
const mediaUploadProgress = document.getElementById('mediaUploadProgress');
const mediaUploadProgressBar = document.getElementById('mediaUploadProgressBar');
const mediaUploadProgressText = document.getElementById('mediaUploadProgressText');
const mediaUploadSpeedText = document.getElementById('mediaUploadSpeedText');
const mediaUploadTimer = document.getElementById('mediaUploadTimer');
const mediaOutputTimer = document.getElementById('mediaOutputTimer');
let mediaUploadCountdownTimer = null;
let mediaOutputCountdownTimer = null;
let allExplorerItems = [];

function isMediaRemoteMode() {
  return Boolean(btnMediaModeRemote && btnMediaModeRemote.classList.contains('active'));
}

function initMediaUploadTimer() {
  if (!mediaUploadCountdownTimer) {
    mediaUploadCountdownTimer = new AutoCleanupTimer(mediaUploadTimer, 'ffstudio_media_upload_timer', () => {
      showToast('Uploaded file expired (30-minute limit).', 'warning');
      clearSelectedMedia();
    });
  }
  return mediaUploadCountdownTimer;
}

function initMediaOutputTimer() {
  if (!mediaOutputCountdownTimer) {
    mediaOutputCountdownTimer = new AutoCleanupTimer(mediaOutputTimer, 'ffstudio_media_output_timer', () => {
      showToast('Output file expired (30-minute limit).', 'warning');
      if (btnProminentDownload) btnProminentDownload.style.display = 'none';
    });
  }
  return mediaOutputCountdownTimer;
}

// ======================== AUTO-CLEANUP TIMER & SESSION HELPERS ========================
class AutoCleanupTimer {
  constructor(element, storageKey, onExpire) {
    this.element = typeof element === 'string' ? document.getElementById(element) : element;
    this.storageKey = storageKey;
    this.onExpire = onExpire;
    this.interval = null;
    this.expiresAt = null;
    this.label = 'File will be deleted in';
  }

  start(expiresAt, label = 'File will be deleted in') {
    this.stop();
    const parsed = Number(expiresAt);
    if (!parsed || isNaN(parsed)) return;
    this.expiresAt = parsed;
    this.label = label;
    if (this.storageKey) {
      try {
        sessionStorage.setItem(this.storageKey, JSON.stringify({
          expiresAt: this.expiresAt,
          label: this.label
        }));
      } catch (e) {}
    }
    this.tick();
    this.interval = setInterval(() => this.tick(), 1000);
  }

  showExpired() {
    this.stop();
    if (!this.element) return;
    this.element.style.display = 'inline-flex';
    this.element.className = 'countdown-timer-box is-expired';
    this.element.innerHTML = '⚠️ <span>File expired (auto-deleted)</span>';
    if (this.storageKey) {
      try {
        sessionStorage.removeItem(this.storageKey);
        localStorage.removeItem(this.storageKey);
      } catch (e) {}
    }
  }

  recover() {
    if (!this.storageKey) return false;
    try {
      const raw = sessionStorage.getItem(this.storageKey) || localStorage.getItem(this.storageKey);
      if (!raw) return false;
      const data = JSON.parse(raw);
      if (data && data.expiresAt) {
        const exp = Number(data.expiresAt);
        if (exp > Date.now()) {
          this.start(exp, data.label || 'File will be deleted in');
          return true;
        } else {
          this.showExpired();
          if (typeof this.onExpire === 'function') this.onExpire();
          return false;
        }
      }
    } catch (e) {}
    return false;
  }

  tick() {
    if (!this.element) return;
    if (!this.expiresAt || isNaN(this.expiresAt)) {
      this.clear();
      return;
    }
    const remaining = Math.max(0, this.expiresAt - Date.now());
    if (remaining <= 0) {
      this.showExpired();
      if (typeof this.onExpire === 'function') this.onExpire();
      return;
    }

    const mins = Math.floor(remaining / 60000);
    const secs = Math.floor((remaining % 60000) / 1000);
    const formatted = `${String(mins).padStart(2, '0')}:${String(secs).padStart(2, '0')}`;
    this.element.style.display = 'inline-flex';
    this.element.className = 'countdown-timer-box';
    this.element.innerHTML = `⚠️ <span>${this.label} ${formatted}</span>`;
  }

  stop() {
    if (this.interval) {
      clearInterval(this.interval);
      this.interval = null;
    }
  }

  clear() {
    this.stop();
    if (this.element) {
      this.element.style.display = 'none';
      this.element.textContent = '';
    }
    if (this.storageKey) {
      try {
        sessionStorage.removeItem(this.storageKey);
        localStorage.removeItem(this.storageKey);
      } catch (e) {}
    }
  }
}

function getOrCreateSessionId() {
  let sid = null;
  try {
    sid = sessionStorage.getItem('ffstudio_session_id');
    if (!sid) {
      sid = 'sess_' + Date.now() + '_' + Math.random().toString(36).substring(2, 10);
      sessionStorage.setItem('ffstudio_session_id', sid);
    }
  } catch (e) {
    sid = 'sess_' + Date.now();
  }
  return sid;
}

function isRemoteModeActive() {
  return Boolean(btnMediaModeRemote && btnMediaModeRemote.classList.contains('active'));
}

// ======================== ROUTING & TAB NAVIGATION ========================
const ROUTE_CONFIG = {
  'home': 'panel-explorer',
  'explorer': 'panel-explorer',
  'upload': 'panel-explorer',
  'operations': 'panel-operations',
  'active-job': 'panel-active-job',
  'task': 'panel-active-job',
  'history': 'panel-history'
};

const PANEL_CONFIG = {
  'panel-explorer': 'home',
  'panel-operations': 'operations',
  'panel-active-job': 'active-job',
  'panel-history': 'history'
};

function getTabFromHash() {
  const hash = window.location.hash || '';
  const clean = hash.replace(/^#\/?/, '').toLowerCase().trim();
  return clean || null;
}

function handleRouting() {
  let tabId = getTabFromHash();

  // If no hash in URL, restore from localStorage (fallback, default to 'home')
  if (!tabId) {
    const savedTab = localStorage.getItem('activeTab');
    tabId = (savedTab && (ROUTE_CONFIG[savedTab] || document.getElementById(savedTab))) ? savedTab : 'home';
    // Update hash to reflect the active tab
    window.location.hash = `#${tabId}`;
    return; // Updating hash fires 'hashchange' which re-invokes handleRouting
  }

  // Determine which panel (div) corresponds to this tabId
  let panelId = ROUTE_CONFIG[tabId];
  if (!panelId) {
    if (document.getElementById(tabId)) {
      panelId = tabId;
    } else if (document.getElementById(`panel-${tabId}`)) {
      panelId = `panel-${tabId}`;
    } else {
      panelId = 'panel-explorer';
      tabId = 'home';
    }
  }

  const canonicalTab = PANEL_CONFIG[panelId] || tabId;

  // Persist the active tab in localStorage
  localStorage.setItem('activeTab', canonicalTab);

  // Show the correct section (div) while hiding others
  document.querySelectorAll('.content-panel').forEach(panel => {
    if (panel.id === panelId) {
      panel.classList.add('active');
    } else {
      panel.classList.remove('active');
    }
  });

  // Update navigation items active state
  document.querySelectorAll('.nav-item').forEach(item => {
    const target = item.getAttribute('data-target');
    const tab = item.getAttribute('data-tab');
    if (target === panelId || tab === canonicalTab || tab === tabId) {
      item.classList.add('active');
    } else {
      item.classList.remove('active');
    }
  });

  // Panel-specific data refresh
  if (panelId === 'panel-history') {
    loadJobHistory();
  }
}

// Global switchPanel function (sets hash and triggers routing)
function switchPanel(panelId) {
  const tabId = PANEL_CONFIG[panelId] || (panelId ? panelId.replace(/^panel-/, '') : 'home');
  localStorage.setItem('activeTab', tabId);
  if (window.location.hash === `#${tabId}`) {
    handleRouting();
  } else {
    window.location.hash = `#${tabId}`;
  }
}
window.switchPanel = switchPanel;
window.handleRouting = handleRouting;

// Routing Event Listeners
window.addEventListener('hashchange', handleRouting);
window.addEventListener('load', handleRouting);
// window.onload = handleRouting; // Removed: duplicate of addEventListener above

// ======================== GLOBAL HELPER FUNCTIONS ========================

// Helper: Format seconds to HH:MM:SS (needed client-side for trim controls, preview player timestamps)
function formatTime(seconds) {
  if (!seconds || isNaN(seconds)) return '00:00:00';
  const sec = Math.max(0, Math.floor(seconds));
  const h = Math.floor(sec / 3600);
  const m = Math.floor((sec % 3600) / 60);
  const s = sec % 60;
  return [h, m, s].map(v => String(v).padStart(2, '0')).join(':');
}

// Helper: Parse time string (HH:MM:SS or MM:SS or raw seconds) to seconds
function parseTimeToSeconds(str) {
  if (!str) return 0;
  if (typeof str === 'number') return str;
  const clean = String(str).trim();
  const parts = clean.split(':');
  if (parts.length === 3) {
    const h = parseInt(parts[0], 10) || 0;
    const m = parseInt(parts[1], 10) || 0;
    const s = parseFloat(parts[2]) || 0;
    return h * 3600 + m * 60 + s;
  } else if (parts.length === 2) {
    const m = parseInt(parts[0], 10) || 0;
    const s = parseFloat(parts[1]) || 0;
    return m * 60 + s;
  }
  const val = parseFloat(clean);
  return isNaN(val) ? 0 : val;
}

// Helper: Copy text to clipboard (works on both HTTPS and HTTP localhost)
function copyToClipboard(text) {
  if (navigator.clipboard && window.isSecureContext) {
    return navigator.clipboard.writeText(text);
  }
  return new Promise((resolve, reject) => {
    try {
      const textArea = document.createElement('textarea');
      textArea.value = text;
      textArea.style.position = 'fixed';
      textArea.style.left = '-999999px';
      textArea.style.top = '-999999px';
      document.body.appendChild(textArea);
      textArea.focus();
      textArea.select();
      const successful = document.execCommand('copy');
      document.body.removeChild(textArea);
      if (successful) resolve();
      else reject(new Error('execCommand failed'));
    } catch (err) {
      reject(err);
    }
  });
}

// ======================== INITIALIZATION & RESTORE STATE ========================
document.addEventListener('DOMContentLoaded', () => {
  setupThemeToggle();
  setupNavigation();
  setupStorageModeAndUpload();
  setupExplorerListeners();
  setupMultiOpListeners();
  setupCustomCommandListeners();
  checkSystemInfo();
  loadJobHistory();

  // Restore selected file state from localStorage (instant, no redundant analyze call)
  restoreSelectedMediaState();

  handleRouting(); // Show correct section on initial DOM load
  checkActiveJobState(); // Check if job is already running on page load

  // Resize preset dropdown listener
  window.handleResizePresetChange = function(val) {
    const customRow = document.getElementById('customResizeRow');
    if (customRow) {
      customRow.style.display = (val === 'custom') ? 'flex' : 'none';
    }
  };
});

function setupStorageModeAndUpload() {
  // Mode Toggle logic
  function setMode(mode) {
    if (isConversionRunning) {
      showToast('A media conversion is currently running. Please wait for it to finish or stop it before switching modes.', 'warning');
      return;
    }
    if (mode === 'local' && window.currentUser && window.currentUser.role === 'guest') {
      showToast('Local phone storage is locked in Guest mode. Please sign in as Admin.', 'warning');
      return;
    }
    if (mode === 'remote') {
      if (btnMediaModeLocal) btnMediaModeLocal.classList.remove('active');
      if (btnMediaModeRemote) btnMediaModeRemote.classList.add('active');
      if (mediaLocalSection) mediaLocalSection.style.display = 'none';
      if (mediaRemoteSection) mediaRemoteSection.style.display = 'block';
      localStorage.setItem('ffstudio_media_mode', 'remote');
      initMediaUploadTimer().recover();
      initMediaOutputTimer().recover();
    } else {
      if (btnMediaModeRemote) btnMediaModeRemote.classList.remove('active');
      if (btnMediaModeLocal) btnMediaModeLocal.classList.add('active');
      if (mediaRemoteSection) mediaRemoteSection.style.display = 'none';
      if (mediaLocalSection) mediaLocalSection.style.display = 'block';
      localStorage.setItem('ffstudio_media_mode', 'local');
      if (mediaUploadCountdownTimer) {
        mediaUploadCountdownTimer.clear();
        mediaUploadCountdownTimer = null;
      }
      if (mediaOutputCountdownTimer) {
        mediaOutputCountdownTimer.clear();
        mediaOutputCountdownTimer = null;
      }
      if (mediaOutputTimer) {
        mediaOutputTimer.style.display = 'none';
        mediaOutputTimer.innerHTML = '';
      }
      try {
        sessionStorage.removeItem('ffstudio_media_output_timer');
        localStorage.removeItem('ffstudio_media_output_timer');
      } catch (e) {}
    }

    // Reset selected media and form inputs on mode switch
    clearSelectedMedia();
    if (mediaFileInput) mediaFileInput.value = '';
    if (explorerSearchInput) explorerSearchInput.value = '';
  }

  if (btnMediaModeLocal) {
    btnMediaModeLocal.addEventListener('click', () => setMode('local'));
  }
  if (btnMediaModeRemote) {
    btnMediaModeRemote.addEventListener('click', () => setMode('remote'));
  }

  // Restore saved mode preference
  const savedMode = localStorage.getItem('ffstudio_media_mode') || 'local';
  setMode(savedMode);

  // Manual Reset / Clear Session Handler
  const btnClearMediaSession = document.getElementById('btnClearMediaSession');
  if (btnClearMediaSession) {
    btnClearMediaSession.addEventListener('click', () => {
      if (isConversionRunning) {
        showToast('Cannot reset session while a conversion is currently running.', 'warning');
        return;
      }
      if (confirm('Reset your remote session? This clears your temporary session key and reset timers.')) {
        if (mediaUploadCountdownTimer) mediaUploadCountdownTimer.clear();
        if (mediaOutputCountdownTimer) mediaOutputCountdownTimer.clear();
        mediaUploadCountdownTimer = null;
        mediaOutputCountdownTimer = null;
        clearSelectedMedia();
        try {
          sessionStorage.removeItem('ffstudio_session_id');
          localStorage.removeItem('ffstudio_session_id');
        } catch (e) {}
        showToast('Session reset. A fresh session ID has been generated.', 'info');
      }
    });
  }

  // Upload handler
  function uploadFile(file) {
    if (!file) return;
    if (isConversionRunning) {
      showToast('A conversion is already running. Please wait for it to finish or cancel it before uploading.', 'warning');
      return;
    }

    const ALLOWED_MEDIA = new Set([
      '.mp4', '.mkv', '.avi', '.mov', '.webm',
      '.mp3', '.wav', '.m4a', '.aac',
      '.flac', '.ogg', '.opus', '.ts', '.m4v', '.3gp'
    ]);
    const ext = '.' + (file.name.split('.').pop() || '').toLowerCase();
    if (!ALLOWED_MEDIA.has(ext)) {
      showToast(`Unsupported media format (${ext || 'unknown'}). Please upload a video or audio file (.mp4, .mkv, .mp3, etc.).`, 'error');
      return;
    }

    if (mediaUploadProgress) mediaUploadProgress.style.display = 'block';
    if (mediaUploadProgressBar) mediaUploadProgressBar.style.width = '0%';
    if (mediaUploadProgressText) mediaUploadProgressText.textContent = `Uploading ${file.name} (0%)...`;

    const formData = new FormData();
    formData.append('file', file);

    const xhr = new XMLHttpRequest();
    const startTime = Date.now();

    xhr.upload.addEventListener('progress', (e) => {
      if (e.lengthComputable) {
        const percent = Math.min(100, Math.round((e.loaded / e.total) * 100));
        if (mediaUploadProgressBar) mediaUploadProgressBar.style.width = `${percent}%`;
        const elapsedSec = (Date.now() - startTime) / 1000;
        const bytesPerSec = elapsedSec > 0 ? e.loaded / elapsedSec : 0;
        const speedFormatted = (bytesPerSec / (1024 * 1024)).toFixed(1) + ' MB/s';
        if (mediaUploadProgressText) mediaUploadProgressText.textContent = `Uploading ${file.name} (${percent}%)...`;
        if (mediaUploadSpeedText) mediaUploadSpeedText.textContent = speedFormatted;
      }
    });

    xhr.addEventListener('load', async () => {
      if (mediaUploadProgress) mediaUploadProgress.style.display = 'none';
      try {
        const data = JSON.parse(xhr.responseText);
        if (xhr.status >= 200 && xhr.status < 300 && data.success) {
          showToast(`File uploaded successfully: ${file.name}`, 'success');
          const uploadedFile = data.file || (data.files && data.files[0]);
          if (uploadedFile) {
            initMediaUploadTimer().start(uploadedFile.expiresAt, 'File will be deleted in');
            // Analyze the uploaded file and transition to Step 2 Configure
            await selectMediaFile(uploadedFile.path);
          }
        } else {
          showToast(data.error || 'Upload failed.', 'error');
        }
      } catch (err) {
        showToast('Error parsing upload response: ' + err.message, 'error');
      }
    });

    xhr.addEventListener('error', () => {
      if (mediaUploadProgress) mediaUploadProgress.style.display = 'none';
      showToast('Network error during file upload.', 'error');
    });

    xhr.open('POST', '/api/upload');
    xhr.setRequestHeader('X-Session-ID', getOrCreateSessionId());
    xhr.send(formData);
  }

  // Drag and drop listeners on mediaDropzone
  if (mediaDropzone) {
    ['dragenter', 'dragover'].forEach(eventName => {
      mediaDropzone.addEventListener(eventName, (e) => {
        e.preventDefault();
        e.stopPropagation();
        mediaDropzone.classList.add('dragover');
      });
    });

    ['dragleave', 'dragend', 'drop'].forEach(eventName => {
      mediaDropzone.addEventListener(eventName, (e) => {
        e.preventDefault();
        e.stopPropagation();
        mediaDropzone.classList.remove('dragover');
      });
    });

    mediaDropzone.addEventListener('drop', (e) => {
      const dt = e.dataTransfer;
      if (dt && dt.files && dt.files.length > 0) {
        uploadFile(dt.files[0]);
      }
    });
  }

  if (mediaFileInput) {
    mediaFileInput.addEventListener('change', () => {
      if (mediaFileInput.files && mediaFileInput.files.length > 0) {
        uploadFile(mediaFileInput.files[0]);
        mediaFileInput.value = '';
      }
    });
  }
}

// ======================== PROGRESS & SSE FALLBACK ========================

// Central Progress DOM updater: updates progress bar width, percentage, time, speed
function updateProgressStats({ progress, currentTime, totalDuration, speed, filename }) {
  const p = Math.min(100, Math.max(0, parseInt(progress, 10) || 0));
  const curTime = currentTime || '00:00:00';
  const totDur = totalDuration || '00:00:00';

  // Format speed: if N/A or empty, display 'Speed: Calculating...'
  let speedDisplay = 'Speed: Calculating...';
  if (speed && speed !== 'N/A' && speed.trim() !== 'N/A' && speed !== '0.0x' && speed !== '0x') {
    speedDisplay = speed.trim();
  }

  // 1. Progress Bar Width - Required format: document.getElementById('progressBar').style.width = progress + '%';
  const pBar = document.getElementById('progressBar') || document.getElementById('activeProgressBar');
  if (pBar) {
    pBar.style.width = p + '%';
  }
  const altBar = document.getElementById('activeProgressBar');
  if (altBar && altBar !== pBar) {
    altBar.style.width = p + '%';
  }

  // 2. Percentage Text
  const pText = document.getElementById('activePercentDisplay') || document.getElementById('percentageText');
  if (pText) {
    pText.textContent = `${p}%`;
  }
  const altPText = document.getElementById('percentageText');
  if (altPText && altPText !== pText) {
    altPText.textContent = `${p}%`;
  }

  // 3. Elapsed Time Text
  const tText = document.getElementById('activeTimeDisplay') || document.getElementById('timeText');
  if (tText) {
    tText.textContent = curTime;
  }
  const altTText = document.getElementById('timeText');
  if (altTText && altTText !== tText) {
    altTText.textContent = curTime;
  }

  // 4. Target Duration Text
  const dText = document.getElementById('activeDurationDisplay') || document.getElementById('durationText');
  if (dText) {
    dText.textContent = totDur;
  }
  const altDText = document.getElementById('durationText');
  if (altDText && altDText !== dText) {
    altDText.textContent = totDur;
  }

  // 5. Encoding Speed Text: if 'N/A', show 'Speed: Calculating...' instead of breaking
  const sText = document.getElementById('activeSpeedDisplay') || document.getElementById('speedText');
  if (sText) {
    sText.textContent = speedDisplay;
  }
  const altSText = document.getElementById('speedText');
  if (altSText && altSText !== sText) {
    altSText.textContent = speedDisplay;
  }

  // 6. Filename
  if (filename) {
    const fText = document.getElementById('activeFilenameDisplay') || document.getElementById('filenameText');
    if (fText) fText.textContent = filename;
  }

  // 7. Termux Live Status Bar
  const liveStatus = document.getElementById('termuxLiveStatus');
  if (liveStatus) {
    const rawSpd = (!speed || speed === 'N/A' || speed.trim() === 'N/A') ? 'Calculating...' : speed.trim();
    const etaPart = arguments[0]?.etaFormatted ? ` | ETA: ${arguments[0].etaFormatted}` : '';
    liveStatus.textContent = `Time: ${curTime} / ${totDur} | Speed: ${rawSpd}${etaPart} | ${p}%`;
  }
  const etaEl = document.getElementById('activeEtaDisplay');
  if (etaEl) {
    etaEl.textContent = (arguments[0] && arguments[0].etaFormatted) ? arguments[0].etaFormatted : (p >= 100 ? '00:00:00' : '--:--:--');
  }
}

// Polling fallback mechanism: polls /api/current-job with recursive setTimeout if EventSource fails
let jobPollingTimeout = null;
let isPollingFallbackActive = false;

function startPollingFallback() {
  if (isPollingFallbackActive) return;
  isPollingFallbackActive = true;
  console.log('[SSE Fallback] Starting HTTP polling for /api/current-job every 2s');

  const executePoll = () => {
    if (!isPollingFallbackActive) return;
    pollCurrentJob().finally(() => {
      if (isPollingFallbackActive) {
        jobPollingTimeout = setTimeout(executePoll, 2000);
      }
    });
  };

  executePoll();
}

function stopPollingFallback() {
  isPollingFallbackActive = false;
  if (jobPollingTimeout) {
    clearTimeout(jobPollingTimeout);
    jobPollingTimeout = null;
  }
  if (jobPollingInterval) {
    clearInterval(jobPollingInterval);
    jobPollingInterval = null;
  }
  console.log('[SSE Fallback] HTTP polling stopped');
}

async function pollCurrentJob() {
  try {
    const sessionId = getOrCreateSessionId();
    const res = await fetch(`/api/current-job?sessionId=${encodeURIComponent(sessionId)}`);
    if (!res.ok) return;
    const data = await readApiPayload(res);
    if (!data || !data.activeJob) return;

    const job = data.activeJob;
    if (job.status === 'processing') {
      updateProgressStats({
        progress: job.progress || 0,
        currentTime: job.currentTime || '00:00:00',
        totalDuration: job.totalDuration || '00:00:00',
        speed: job.speed || 'N/A',
        filename: job.filename || '-'
      });
    } else if (job.status === 'completed') {
      stopPollingFallback();
      if (eventSource) { try { eventSource.close(); } catch (e) {} eventSource = null; }
      handleJobCompleted(data);
    } else if (job.status === 'failed') {
      stopPollingFallback();
      if (eventSource) { try { eventSource.close(); } catch (e) {} eventSource = null; }
      handleJobFailed(data);
    } else if (job.status === 'cancelled') {
      stopPollingFallback();
      if (eventSource) { try { eventSource.close(); } catch (e) {} eventSource = null; }
      handleJobCancelled(data);
    }
  } catch (err) {
    console.warn('[SSE Fallback] Polling request failed:', err.message);
  }
}

// Check & Restore Active Job State (Preserves UI if user refreshes page)
async function checkActiveJobState() {
  try {
    const sessionId = getOrCreateSessionId();
    const res = await fetch(`/api/current-job?sessionId=${encodeURIComponent(sessionId)}`);
    const data = await readApiPayload(res);
    if (!res.ok || !data.activeJob) return;

    const job = data.activeJob;

    if (job.status === 'processing') {
      console.log('[State Restore] Running job found:', job);
      isConversionRunning = true;
      currentJobId = job.jobId;

      // Only redirect to Active Task panel if user didn't explicitly request another tab in URL
      const currentTab = getTabFromHash();
      if (!currentTab || currentTab === 'home' || currentTab === 'active-job') {
        window.location.hash = '#active-job';
      }

      // Display processing UI
      noActiveJobState.style.display = 'none';
      activeJobMonitor.style.display = 'block';
      jobResultPreviewBox.style.display = 'none';
      if (activePulse) activePulse.style.display = 'inline-block';
      if (btnCancelJob) {
        btnCancelJob.style.display = 'inline-flex';
        btnCancelJob.disabled = false;
        btnCancelJob.innerHTML = '<svg viewBox="0 0 24 24" width="16" height="16" fill="currentColor"><rect x="6" y="6" width="12" height="12" rx="2" ry="2"></rect></svg><span>Stop Conversion</span>';
      }

      // Set titles & command
      activeJobTitle.textContent = `Processing: ${job.filename || 'Task'}`;
      activeJobStatusPill.className = 'status-pill status-processing';
      activeJobStatusPill.textContent = 'Processing';
      activeJobCommand.textContent = job.commandString || 'ffmpeg ...';

      // Update progress values
      updateProgressStats({
        progress: job.progress || 0,
        currentTime: job.currentTime || '00:00:00',
        totalDuration: job.totalDuration || '00:00:00',
        speed: job.speed || 'N/A',
        filename: job.filename || '-'
      });

      // Reconnect to SSE stream to get live updates
      listenJobProgress(job.jobId);
      showToast(`Resumed monitoring: ${job.filename}`, 'info');
    } else if (job.status === 'completed' && (data.isAvailable || data.outputAvailable)) {
      console.log('[State Restore] Completed job with valid output file found:', job);
      currentJobId = job.jobId;
      const currentTab = getTabFromHash();
      if (!currentTab || currentTab === 'home' || currentTab === 'active-job') {
        window.location.hash = '#active-job';
      }
      noActiveJobState.style.display = 'none';
      activeJobMonitor.style.display = 'block';
      handleJobCompleted({
        type: 'status',
        status: 'completed',
        jobId: job.jobId,
        outputFile: job.outputFile,
        activeJob: job
      });
    }
  } catch (err) {
    console.warn('Failed to check active job state:', err.message);
  }
}

// Theme Handling (light / dark)
function applyTheme(theme) {
  const next = theme === 'light' ? 'light' : 'dark';
  document.documentElement.setAttribute('data-theme', next);
  const meta = document.querySelector('meta[name="theme-color"]');
  if (meta) meta.setAttribute('content', next === 'light' ? '#f6f7f9' : '#0f1115');
  const toggle = document.getElementById('themeToggle');
  if (toggle) toggle.setAttribute('aria-label', next === 'light' ? 'Switch to dark theme' : 'Switch to light theme');
  return next;
}

function setupThemeToggle() {
  const toggle = document.getElementById('themeToggle');
  let current = document.documentElement.getAttribute('data-theme') || 'dark';
  applyTheme(current);

  if (toggle) {
    toggle.addEventListener('click', () => {
      current = current === 'light' ? 'dark' : 'light';
      applyTheme(current);
      try { localStorage.setItem('ffstudio-theme', current); } catch (e) {}
    });
  }

  // Follow the OS preference only while the user hasn't chosen explicitly.
  if (window.matchMedia) {
    window.matchMedia('(prefers-color-scheme: light)').addEventListener('change', (e) => {
      let stored = null;
      try { stored = localStorage.getItem('ffstudio-theme'); } catch (err) {}
      if (stored) return;
      current = applyTheme(e.matches ? 'light' : 'dark');
    });
  }
}

// Navigation Handling
function setupNavigation() {
  const navItems = document.querySelectorAll('.nav-item');
  navItems.forEach(item => {
    item.addEventListener('click', () => {
      const tabId = item.getAttribute('data-tab') || (item.getAttribute('data-target') ? PANEL_CONFIG[item.getAttribute('data-target')] : null) || 'home';
      
      // Save active tab in localStorage
      localStorage.setItem('activeTab', tabId);

      // Update URL hash (e.g. #operations)
      if (window.location.hash === `#${tabId}`) {
        handleRouting();
      } else {
        window.location.hash = `#${tabId}`;
      }

      if (window.innerWidth <= 768 && sidebar) {
        sidebar.classList.remove('open');
      }
    });
  });

  if (btnMobileMenu) {
    btnMobileMenu.addEventListener('click', (e) => {
      e.stopPropagation();
      sidebar.classList.toggle('open');
    });
  }

  // Outside click to close mobile navigation drawer
  document.addEventListener('click', (e) => {
    if (window.innerWidth <= 768 && sidebar && sidebar.classList.contains('open')) {
      if (!sidebar.contains(e.target) && btnMobileMenu && !btnMobileMenu.contains(e.target)) {
        sidebar.classList.remove('open');
      }
    }
  });

  // Global Escape key to dismiss modals and close mobile menu
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape') {
      if (fileExplorerModal && fileExplorerModal.style.display !== 'none') {
        closeExplorer();
      } else if (logModal && logModal.style.display !== 'none') {
        closeLogModal();
      } else if (window.innerWidth <= 768 && sidebar && sidebar.classList.contains('open')) {
        sidebar.classList.remove('open');
      }
    }
  });

  if (btnProceedToOperations) {
    btnProceedToOperations.addEventListener('click', () => {
      localStorage.setItem('activeTab', 'operations');
      window.location.hash = '#operations';
    });
  }

  if (btnRefreshHistory) {
    btnRefreshHistory.addEventListener('click', () => {
      loadJobHistory();
      showToast('Job history updated', 'info');
    });
  }

  // Copy Saved Path
  if (btnCopySavedPath) {
    btnCopySavedPath.addEventListener('click', () => {
      const pathText = savedPathLocation.textContent.trim();
      if (pathText) {
        copyToClipboard(pathText).then(() => {
          showToast('Output path copied to clipboard!', 'success');
        }).catch(() => {
          showToast('Failed to copy path', 'warning');
        });
      }
    });
  }

  // Stop / Cancel Active Job Button
  if (btnCancelJob) {
    btnCancelJob.addEventListener('click', async () => {
      const confirmed = window.confirm("Are you sure you want to stop the conversion? Partial files will be deleted.");
      if (!confirmed) return;

      try {
        btnCancelJob.disabled = true;
        btnCancelJob.innerHTML = '<span>Stopping...</span>';

        const sessionId = getOrCreateSessionId();
        const res = await fetch('/api/cancel-job', {
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
            'X-Session-ID': sessionId
          },
          body: JSON.stringify({ jobId: currentJobId, sessionId })
        });
        const data = await readApiPayload(res);
        if (!res.ok || !data.success) {
          throw new Error(data.error || 'Failed to stop conversion');
        }

        handleJobCancelled(data);
      } catch (err) {
        showToast(err.message, 'error');
        if (btnCancelJob) {
          btnCancelJob.disabled = false;
          btnCancelJob.innerHTML = '<svg viewBox="0 0 24 24" width="16" height="16" fill="currentColor"><rect x="6" y="6" width="12" height="12" rx="2" ry="2"></rect></svg><span>Stop Conversion</span>';
        }
      }
    });
  }
  // Clear Job History Button
  if (btnClearHistory) {
    btnClearHistory.addEventListener('click', async () => {
      if (!window.confirm('Are you sure you want to clear job history logs?')) return;
      try {
        const sid = isRemoteModeActive() ? getOrCreateSessionId() : '';
        const headers = sid ? { 'X-Session-ID': sid } : {};
        const res = await fetch('/api/jobs' + (sid ? `?sessionId=${encodeURIComponent(sid)}` : ''), { method: 'DELETE', headers });
        const data = await readApiPayload(res);
        if (data.success) {
          showToast('Job history cleared', 'info');
          loadJobHistory();
        }
      } catch (e) {
        showToast('Failed to clear history: ' + e.message, 'error');
      }
    });
  }

  // Copy Termux Storage Command
  if (btnCopyStorageCmd) {
    btnCopyStorageCmd.addEventListener('click', () => {
      copyToClipboard('termux-setup-storage').then(() => {
        showToast('Copied "termux-setup-storage" to clipboard! Paste it into Termux.', 'success');
      }).catch(() => {
        showToast('Run "termux-setup-storage" in your Termux terminal.', 'info');
      });
    });
  }

  // Clear / Remove Selected File Buttons
  const btnClearSelectedFile = document.getElementById('btnClearSelectedFile');
  if (btnClearSelectedFile) {
    btnClearSelectedFile.addEventListener('click', () => {
      clearSelectedMedia();
      showToast('Selected file removed', 'info');
    });
  }

  const btnRemoveTargetFile = document.getElementById('btnRemoveTargetFile');
  if (btnRemoveTargetFile) {
    btnRemoveTargetFile.addEventListener('click', () => {
      clearSelectedMedia();
      showToast('Selected file removed', 'info');
    });
  }
}

// System Information
async function checkSystemInfo() {
  try {
    const res = await fetch('/api/info');
    const data = await readApiPayload(res);
    if (data.ffmpeg && ffmpegVersionText) {
      ffmpegVersionText.textContent = data.ffmpeg.split(' ')[0] + ' ' + (data.ffmpeg.split(' ')[2] || 'Ready');
    }
    // Check storage permission notice
    if (data.storagePermission === false && storageNoticeBanner) {
      storageNoticeBanner.style.display = 'flex';
    } else if (storageNoticeBanner) {
      storageNoticeBanner.style.display = 'none';
    }
  } catch (err) {
    if (ffmpegVersionText) ffmpegVersionText.textContent = 'FFmpeg Ready';
  }

  // Probe available FFmpeg encoders asynchronously
  try {
    const capRes = await fetch('/api/ffmpeg/capabilities');
    const capData = await readApiPayload(capRes);
    if (capRes.ok && capData.success && capData.encoders) {
      ffmpegCapabilities = capData.encoders;
      applyEncoderAvailabilityToUi(ffmpegCapabilities);
    }
  } catch (_) {}
}

function applyEncoderAvailabilityToUi(caps) {
  if (!caps) return;
  const vSel = document.getElementById('opVideoCodec');
  if (vSel && caps.video) {
    Array.from(vSel.options).forEach(opt => {
      const val = opt.value;
      if (caps.video[val] && !caps.video[val].available) {
        opt.disabled = true;
        if (!opt.textContent.includes('(Unavailable)')) {
          opt.textContent += ' (Unavailable in FFmpeg)';
        }
      }
    });
  }
  const aSel = document.getElementById('opAudioCodec');
  if (aSel && caps.audio) {
    Array.from(aSel.options).forEach(opt => {
      const val = opt.value;
      if (caps.audio[val] && !caps.audio[val].available) {
        opt.disabled = true;
        if (!opt.textContent.includes('(Unavailable)')) {
          opt.textContent += ' (Unavailable in FFmpeg)';
        }
      }
    });
  }
}

// ======================== SERVER-SIDE FILE EXPLORER ========================
function setupExplorerListeners() {
  // Open Explorer
  if (btnOpenExplorer) {
    btnOpenExplorer.addEventListener('click', () => {
      openExplorer(currentExplorerDir || '/sdcard');
    });
  }

  if (btnReopenExplorer) {
    btnReopenExplorer.addEventListener('click', () => {
      const startDir = selectedMedia ? selectedMedia.directory : currentExplorerDir;
      openExplorer(startDir);
    });
  }

  // Close Explorer
  if (btnCloseExplorer) btnCloseExplorer.addEventListener('click', closeExplorer);
  if (btnCancelExplorer) btnCancelExplorer.addEventListener('click', closeExplorer);
  if (fileExplorerModal) {
    fileExplorerModal.addEventListener('click', (e) => {
      if (e.target === fileExplorerModal) closeExplorer();
    });
  }

  const logModalEl = document.getElementById('logModal');
  if (logModalEl) {
    logModalEl.addEventListener('click', (e) => {
      if (e.target === logModalEl) closeLogModal();
    });
  }

  // Up/Back Button
  if (btnExplorerUp) {
    btnExplorerUp.addEventListener('click', () => {
      if (currentParentDir) {
        openExplorer(currentParentDir);
      }
    });
  }

  // Refresh Button
  if (btnExplorerRefresh) {
    btnExplorerRefresh.addEventListener('click', () => {
      openExplorer(currentExplorerDir);
    });
  }

  // Quick Shortcut Chips (in main panel and modal)
  document.querySelectorAll('.chip-shortcut, .mini-shortcut').forEach(chip => {
    chip.addEventListener('click', () => {
      const targetPath = chip.getAttribute('data-path');
      openExplorer(targetPath);
    });
  });

  // Manual Path Input
  if (btnLoadPath) {
    btnLoadPath.addEventListener('click', () => {
      const rawPath = directPathInput ? directPathInput.value.trim() : '';
      if (!rawPath) {
        showToast('Please enter an absolute file path (e.g. /sdcard/Download/movie.mp4)', 'warning');
        if (directPathInput) directPathInput.focus();
        return;
      }
      selectMediaFile(rawPath);
    });
  }

  if (directPathInput) {
    directPathInput.addEventListener('keydown', (e) => {
      if (e.key === 'Enter') {
        btnLoadPath.click();
      }
    });
  }

  // File Search Filter inside Explorer
  if (explorerSearchInput) {
    explorerSearchInput.addEventListener('input', () => {
      const q = explorerSearchInput.value.toLowerCase().trim();
      if (btnClearSearch) btnClearSearch.style.display = q ? 'block' : 'none';
      if (!q) {
        renderExplorerItems(allExplorerItems);
      } else {
        const filtered = allExplorerItems.filter(item => item.name.toLowerCase().includes(q));
        renderExplorerItems(filtered);
      }
    });
  }

  if (btnClearSearch) {
    btnClearSearch.addEventListener('click', () => {
      explorerSearchInput.value = '';
      btnClearSearch.style.display = 'none';
      renderExplorerItems(allExplorerItems);
      explorerSearchInput.focus();
    });
  }
}

async function openExplorer(dirPath) {
  fileExplorerModal.style.display = 'flex';
  explorerLoading.style.display = 'flex';
  explorerErrorBanner.style.display = 'none';
  explorerItemList.innerHTML = '';

  const target = dirPath || currentExplorerDir || '/sdcard';

  try {
    const res = await fetch(`/api/browse?dir=${encodeURIComponent(target)}`);
    const data = await readApiPayload(res);

    explorerLoading.style.display = 'none';

    if (!res.ok || !data.success) {
      throw new Error(data.error || 'Failed to browse directory');
    }

    currentExplorerDir = data.currentDir;
    currentParentDir = data.parentDir;
    if (Array.isArray(data.allowedRoots) && data.allowedRoots.length > 0) {
      explorerAllowedRoots = data.allowedRoots;
    }

    // Up button status
    if (btnExplorerUp) {
      btnExplorerUp.disabled = !data.parentDir;
      btnExplorerUp.style.opacity = data.parentDir ? '1' : '0.4';
    }

    // Render Breadcrumbs
    renderBreadcrumbs(data.currentDir);

    // Show warning banner if error returned
    if (data.error) {
      explorerErrorBanner.style.display = 'block';
      explorerErrorBanner.textContent = data.error;
    }

    // Store items and render
    allExplorerItems = data.items || [];
    if (explorerSearchInput) {
      explorerSearchInput.value = '';
      if (btnClearSearch) btnClearSearch.style.display = 'none';
    }
    renderExplorerItems(allExplorerItems);
  } catch (err) {
    explorerLoading.style.display = 'none';
    explorerErrorBanner.style.display = 'block';
    explorerErrorBanner.textContent = err.message;
    showToast(err.message, 'error');
  }
}

function closeExplorer() {
  fileExplorerModal.style.display = 'none';
}

function renderBreadcrumbs(currentPath) {
  explorerBreadcrumbs.innerHTML = '';

  const normalized = currentPath.replace(/\/+/g, '/');
  const parts = normalized.split('/').filter(Boolean);

  // Root crumb
  const rootSpan = document.createElement('span');
  rootSpan.className = `crumb ${parts.length === 0 ? 'active' : ''}`;
  rootSpan.textContent = '/';
  rootSpan.onclick = () => openExplorer(explorerAllowedRoots[0] || '/sdcard');
  explorerBreadcrumbs.appendChild(rootSpan);

  let accumulated = '';
  parts.forEach((part, index) => {
    accumulated += '/' + part;
    const isLast = (index === parts.length - 1);

    const sep = document.createElement('span');
    sep.className = 'crumb-sep';
    sep.textContent = '/';
    explorerBreadcrumbs.appendChild(sep);

    const crumb = document.createElement('span');
    crumb.className = `crumb ${isLast ? 'active' : ''}`;
    crumb.textContent = part;

    if (!isLast) {
      const target = accumulated;
      crumb.onclick = () => openExplorer(target);
    }
    explorerBreadcrumbs.appendChild(crumb);
  });

  explorerBreadcrumbs.scrollLeft = explorerBreadcrumbs.scrollWidth;
}

function renderExplorerItems(items) {
  explorerItemList.innerHTML = '';

  if (items.length === 0) {
    const emptyMsg = document.createElement('div');
    emptyMsg.className = 'empty-state';
    emptyMsg.style.padding = '30px 10px';
    emptyMsg.innerHTML = `
      <p style="color:var(--text-muted);font-size:0.9rem;">No media files or subfolders found in this directory.</p>
    `;
    explorerItemList.appendChild(emptyMsg);
    return;
  }

  items.forEach(item => {
    const row = document.createElement('div');
    row.className = `explorer-row ${item.isDirectory ? 'folder-row' : 'file-row'}`;

    if (item.isDirectory) {
      row.innerHTML = `
        <div class="explorer-left">
          <span class="explorer-item-icon">📁</span>
          <span class="explorer-item-name" title="${escapeHtml(item.name)}">${escapeHtml(item.name)}</span>
        </div>
        <div class="explorer-right">
          <svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="2" style="color:var(--text-dim);">
            <polyline points="9 18 15 12 9 6"></polyline>
          </svg>
        </div>
      `;
      row.onclick = () => openExplorer(item.path);
    } else {
      const isVideo = ['MP4', 'MKV', 'WEBM', 'AVI', 'MOV', 'TS', 'M4V', '3GP'].includes(item.ext);
      const icon = isVideo ? '🎬' : '🎵';

      row.innerHTML = `
        <div class="explorer-left">
          <span class="explorer-item-icon">${icon}</span>
          <span class="explorer-item-name" title="${escapeHtml(item.name)}">${escapeHtml(item.name)}</span>
        </div>
        <div class="explorer-right" style="display:flex;align-items:center;gap:6px;">
          <a class="meta-pill" style="cursor:pointer;background:var(--accent-soft);color:var(--accent);font-weight:600;text-decoration:none;display:inline-flex;align-items:center;gap:3px;" href="/api/stream-file?path=${encodeURIComponent(item.path)}&download=1" download="${escapeHtml(item.name)}" title="Download to Laptop" onclick="event.stopPropagation();">
            ⬇️ Download
          </a>
          <span class="meta-pill">${item.ext}</span>
          <span class="meta-pill">${item.sizeFormatted}</span>
        </div>
      `;
      row.onclick = () => selectMediaFile(item.path);
    }

    explorerItemList.appendChild(row);
  });
}

// ======================== PERSISTENT STATE & STORAGE HELPERS ========================
function clearSelectedMedia() {
  selectedMedia = null;
  try {
    sessionStorage.removeItem('selectedFilePath');
    sessionStorage.removeItem('selectedFileMetadata');
    localStorage.removeItem('selectedFilePath');
    localStorage.removeItem('selectedFileMetadata');
  } catch (e) {}

  if (selectedMediaCard) selectedMediaCard.style.display = 'none';
  if (selectedMediaName) selectedMediaName.textContent = '';
  if (selectedMediaPath) selectedMediaPath.textContent = '';
  if (selectedMetaPills) selectedMetaPills.innerHTML = '';
  const btnDl = document.getElementById('btnDownloadSelectedMedia');
  if (btnDl) btnDl.style.display = 'none';

  const targetMediaCard = document.getElementById('targetMediaCard');
  if (targetMediaCard) targetMediaCard.style.display = 'none';
  if (targetFileNameDisplay) targetFileNameDisplay.textContent = 'No file selected';

  renderAudioTrackCheckboxes([]);
  renderSubtitleTrackCheckboxes([]);
  updateOperationsSummary();
  updateCustomCmdState();
}

function handleMissingFileError(errMessage) {
  const msg = (errMessage || '').toLowerCase();
  if (msg.includes('not found') || msg.includes('no such file') || msg.includes('does not exist') || msg.includes('enoent')) {
    clearSelectedMedia();
    switchPanel('panel-explorer');
    showToast('The selected file no longer exists on storage. Please select a new file.', 'error');
    return true;
  }
  return false;
}

function populateSelectedMediaUI(data) {
  if (!data) return;

  selectedMedia = data;
  selectedMedia.path = data.filePath || data.path;
  selectedMedia.filePath = data.filePath || data.path;
  selectedMedia.name = data.name || data.filename || selectedMedia.path.split('/').pop();
  selectedMedia.directory = data.directory || selectedMedia.path.substring(0, selectedMedia.path.lastIndexOf('/')) || '/sdcard';

  // 1. Update Explorer preview card
  if (selectedMediaCard) selectedMediaCard.style.display = 'block';
  if (selectedMediaName) selectedMediaName.textContent = selectedMedia.name;
  if (selectedMediaPath) selectedMediaPath.textContent = selectedMedia.filePath;

  const btnDl = document.getElementById('btnDownloadSelectedMedia');
  if (btnDl && selectedMedia.filePath) {
    btnDl.href = `/api/stream-file?path=${encodeURIComponent(selectedMedia.filePath)}&download=1`;
    btnDl.setAttribute('download', selectedMedia.name || 'download');
    btnDl.style.display = 'inline-flex';
  }

  const isVideo = Boolean(selectedMedia.hasVideo !== false && selectedMedia.video);
  const selThumbImg = document.getElementById('selectedMediaThumbImg');
  const selFallback = document.getElementById('selectedMediaIconFallback');
  const tgtThumbImg = document.getElementById('targetMediaThumbImg');
  const tgtFallback = document.getElementById('targetMediaIconFallback');

  if (isVideo) {
    const thumbUrl = `/api/get-thumbnail?path=${encodeURIComponent(selectedMedia.filePath)}`;
    if (selThumbImg) {
      selThumbImg.src = thumbUrl;
      selThumbImg.style.display = 'block';
      selThumbImg.onload = () => { if (selFallback) selFallback.style.display = 'none'; };
      selThumbImg.onerror = () => {
        selThumbImg.style.display = 'none';
        if (selFallback) { selFallback.style.display = 'inline-block'; selFallback.textContent = '🎬'; }
      };
    }
    if (tgtThumbImg) {
      tgtThumbImg.src = thumbUrl;
      tgtThumbImg.style.display = 'block';
      tgtThumbImg.onload = () => { if (tgtFallback) tgtFallback.style.display = 'none'; };
      tgtThumbImg.onerror = () => {
        tgtThumbImg.style.display = 'none';
        if (tgtFallback) { tgtFallback.style.display = 'inline-block'; tgtFallback.textContent = '🎬'; }
      };
    }
  } else {
    if (selThumbImg) selThumbImg.style.display = 'none';
    if (tgtThumbImg) tgtThumbImg.style.display = 'none';
    if (selFallback) { selFallback.style.display = 'inline-block'; selFallback.textContent = '🎵'; }
    if (tgtFallback) { tgtFallback.style.display = 'inline-block'; tgtFallback.textContent = '🎵'; }
  }

  // 2. Update Target badge & Target Media Details Card in Operations Panel
  if (targetFileNameDisplay) {
    targetFileNameDisplay.textContent = selectedMedia.name;
  }
  const targetMediaCard = document.getElementById('targetMediaCard');
  const targetMediaName = document.getElementById('targetMediaName');
  const targetMediaPath = document.getElementById('targetMediaPath');
  const targetMediaPills = document.getElementById('targetMediaPills');

  if (targetMediaCard) targetMediaCard.style.display = 'flex';
  if (targetMediaName) targetMediaName.textContent = selectedMedia.name;
  if (targetMediaPath) targetMediaPath.textContent = selectedMedia.filePath;

  // Render metadata badges
  const pills = [];
  pills.push(`📦 ${selectedMedia.sizeFormatted || '0 B'}`);
  if (selectedMedia.durationFormatted && selectedMedia.durationFormatted !== '00:00:00') {
    pills.push(`⏱ ${selectedMedia.durationFormatted}`);
  }
  if (selectedMedia.video) {
    pills.push(`📐 ${selectedMedia.video.width}x${selectedMedia.video.height}`);
    pills.push(`🎬 ${selectedMedia.video.codec.toUpperCase()} (${selectedMedia.video.fps}fps)`);
  } else {
    pills.push(`🎬 No Video Stream`);
  }
  if (selectedMedia.attachedPictureCount > 0) {
    pills.push(`🖼️ ${selectedMedia.attachedPictureCount} Cover Art (excluded)`);
  }

  const audioStreams = selectedMedia.audioStreams || [];
  if (audioStreams.length > 0) {
    pills.push(`🎵 ${audioStreams.length} Audio ${audioStreams.length === 1 ? 'Track' : 'Tracks'}`);
  } else {
    pills.push(`🔇 No Audio Tracks`);
  }

  const subtitleStreams = selectedMedia.subtitleStreams || [];
  if (subtitleStreams.length > 0) {
    pills.push(`💬 ${subtitleStreams.length} Subtitle ${subtitleStreams.length === 1 ? 'Track' : 'Tracks'}`);
  }

  if (selectedMetaPills) {
    selectedMetaPills.innerHTML = '';
    pills.forEach(text => {
      const pill = document.createElement('span');
      pill.className = 'meta-pill';
      pill.textContent = text;
      selectedMetaPills.appendChild(pill);
    });
  }

  if (targetMediaPills) {
    targetMediaPills.innerHTML = '';
    pills.forEach(text => {
      const pill = document.createElement('span');
      pill.className = 'meta-pill';
      pill.textContent = text;
      targetMediaPills.appendChild(pill);
    });
  }

  // 4. Populate Audio Tracks Checklist (dynamically rendered, checked by default)
  renderAudioTrackCheckboxes(audioStreams);

  // Toggle audio missing banner in Audio Settings
  const audioMissingNotice = document.getElementById('audioMissingNotice');
  const audioSectionBadge = document.getElementById('audioSectionBadge');
  if (audioMissingNotice) {
    audioMissingNotice.style.display = audioStreams.length === 0 ? 'block' : 'none';
  }
  if (audioSectionBadge) {
    audioSectionBadge.textContent = audioStreams.length === 0 ? 'No Audio' : `${audioStreams.length} Track${audioStreams.length > 1 ? 's' : ''}`;
  }

  // 4b. Populate Subtitle Tracks Checklist
  renderSubtitleTrackCheckboxes(subtitleStreams);

  // 5. Auto-fill initial operation values
  const trimEnd = document.getElementById('opTrimEnd');
  if (trimEnd && selectedMedia.durationFormatted && selectedMedia.durationFormatted !== '00:00:00') {
    trimEnd.value = selectedMedia.durationFormatted;
  }
  const resizeW = document.getElementById('opResizeWidth');
  const resizeH = document.getElementById('opResizeHeight');
  const resSelect = document.getElementById('opVideoResolution');
  if (selectedMedia.video) {
    if (resizeW) resizeW.value = selectedMedia.video.width || '';
    if (resizeH) resizeH.value = selectedMedia.video.height || '';
  } else {
    if (resizeW) resizeW.value = '';
    if (resizeH) resizeH.value = '';
  }
  if (resSelect) resSelect.value = 'original';

  // Update Summary & Debug Command Preview
  updateOperationsSummary();

  // Update Custom Command Section
  updateCustomCmdState();
}

function restoreSelectedMediaState() {
  let savedPath = null;
  let savedMetadataStr = null;
  try {
    savedPath = sessionStorage.getItem('selectedFilePath') || localStorage.getItem('selectedFilePath');
    savedMetadataStr = sessionStorage.getItem('selectedFileMetadata') || localStorage.getItem('selectedFileMetadata');
  } catch (e) {}

  if (!savedPath || !savedMetadataStr) {
    if (selectedMediaCard) selectedMediaCard.style.display = 'none';
    const targetMediaCard = document.getElementById('targetMediaCard');
    if (targetMediaCard) targetMediaCard.style.display = 'none';
    if (targetFileNameDisplay) targetFileNameDisplay.textContent = 'No file selected';
    updateCustomCmdState();
    return;
  }

  try {
    const metadata = JSON.parse(savedMetadataStr);
    if (!metadata || (!metadata.filePath && !metadata.path)) {
      throw new Error('Invalid metadata in storage');
    }

    console.log('[State Restore] Restoring selected media from storage (instant, no extra probe):', savedPath);
    // Populate UI immediately from cached metadata (instant UI)
    populateSelectedMediaUI(metadata);

    // Optional background check: verify the file still exists on disk without blocking UI
    fetch(`/api/analyze-media?path=${encodeURIComponent(savedPath)}`)
      .then(async (res) => {
        if (res.status === 404) {
          console.warn('[State Restore] Cached file no longer exists on disk:', savedPath);
          clearSelectedMedia();
        } else if (res.ok) {
          const freshData = await readApiPayload(res);
          if (freshData && freshData.success) {
            freshData.path = freshData.filePath;
            try {
              sessionStorage.setItem('selectedFileMetadata', JSON.stringify(freshData));
            } catch (e) {}
          }
        }
      })
      .catch((err) => {
        console.warn('[State Restore] Background check error:', err.message);
      });
  } catch (err) {
    console.warn('[State Restore] Failed to restore media state from storage:', err.message);
    try {
      sessionStorage.removeItem('selectedFilePath');
      sessionStorage.removeItem('selectedFileMetadata');
      localStorage.removeItem('selectedFilePath');
      localStorage.removeItem('selectedFileMetadata');
    } catch (e) {}
  }
}

// Select Media File & Probe Details (Auto-Detects Audio Tracks & Details via /api/analyze-media)
async function selectMediaFile(filePath) {
  closeExplorer();
  showToast('Analyzing media details and audio tracks...', 'info');

  try {
    const res = await fetch(`/api/analyze-media?path=${encodeURIComponent(filePath)}`);
    const data = await readApiPayload(res);
    if (!res.ok || !data.success) {
      if (res.status === 404 || (data && data.error && (data.error.includes('not found') || data.error.includes('No such file')))) {
        clearSelectedMedia();
        showToast(`File not found: ${filePath}`, 'error');
        return;
      }
      throw new Error(data.error || 'Failed to inspect file');
    }

    selectedMedia = data;
    selectedMedia.path = data.filePath || filePath;
    selectedMedia.filePath = data.filePath || filePath;
    selectedMedia.name = data.filename || data.name || selectedMedia.path.split('/').pop();
    selectedMedia.directory = data.directory || selectedMedia.path.substring(0, selectedMedia.path.lastIndexOf('/')) || '/sdcard';

    // 1. Save state to sessionStorage (tab-isolated)
    try {
      sessionStorage.setItem('selectedFilePath', selectedMedia.filePath);
      sessionStorage.setItem('selectedFileMetadata', JSON.stringify(selectedMedia));
    } catch (storageErr) {
      console.warn('[State Persist] Could not save selected file to sessionStorage:', storageErr.message);
    }

    // 2. Populate UI
    populateSelectedMediaUI(selectedMedia);

    showToast(`Loaded: ${selectedMedia.name}`, 'success');
    if (selectedMediaCard) selectedMediaCard.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
  } catch (err) {
    if (handleMissingFileError(err.message)) return;
    showToast(err.message, 'error');
  }
}

// Render Audio Track Checkboxes
function renderAudioTrackCheckboxes(audioStreams) {
  const container = document.getElementById('audioTracksContainer');
  const prefRow = document.getElementById('audioTrackPreferenceRow');
  const defSelect = document.getElementById('opDefaultAudioTrack');
  if (!container) return;
  container.innerHTML = '';

  if (defSelect) {
    defSelect.innerHTML = '<option value="auto" selected>First Selected Track</option>';
  }
  if (prefRow) {
    prefRow.style.display = (audioStreams && audioStreams.length > 1) ? 'grid' : 'none';
  }

  if (!audioStreams || audioStreams.length === 0) {
    container.innerHTML = `
      <div class="audio-track-empty">
        <span class="empty-hint">No audio tracks detected in this file.</span>
      </div>
    `;
    return;
  }

  audioStreams.forEach((stream, idx) => {
    const item = document.createElement('div');
    item.className = 'audio-track-item';

    const checkboxId = `audio_track_${idx}`;
    const trackVal = stream.index || (stream.streamIndex != null ? `0:${stream.streamIndex}` : '');
    const codecBadge = stream.codec ? stream.codec.toUpperCase() : 'AUDIO';
    const channelsText = stream.channels === 1 ? 'Mono' : (stream.channels === 2 ? 'Stereo' : (stream.channels === 6 ? '5.1' : (stream.channels ? `${stream.channels}ch` : '')));
    const layoutText = stream.channelLayout && stream.channels > 2 ? stream.channelLayout : '';
    const sampleRateText = stream.sampleRate || '';
    const bitrateText = stream.bitrate || '';
    const langText = stream.language ? stream.language.toUpperCase() : 'UND';
    const titleSuffix = stream.title ? ` — ${stream.title}` : '';

    item.innerHTML = `
      <label class="custom-checkbox audio-track-label" for="${checkboxId}">
        <input type="checkbox" id="${checkboxId}" class="audio-track-checkbox" value="${escapeHtml(trackVal)}" data-index="${escapeHtml(stream.index)}" data-lang="${escapeHtml(stream.language || '')}" checked>
        <span class="checkmark"></span>
        <div class="audio-track-text-group">
          <span class="audio-track-title">Track #${idx + 1}: ${escapeHtml(stream.label || ('Audio Track ' + (idx + 1)))}${escapeHtml(titleSuffix)}</span>
          <div class="audio-track-badges">
            <span class="meta-pill-sm">${escapeHtml(codecBadge)}</span>
            <span class="meta-pill-sm">${escapeHtml(trackVal)}</span>
            <span class="meta-pill-sm">${escapeHtml(langText)}</span>
            ${channelsText ? `<span class="meta-pill-sm">${escapeHtml(channelsText)}${layoutText ? ` (${escapeHtml(layoutText)})` : ''}</span>` : ''}
            ${sampleRateText ? `<span class="meta-pill-sm">${escapeHtml(sampleRateText)}</span>` : ''}
            ${bitrateText ? `<span class="meta-pill-sm">${escapeHtml(bitrateText)}</span>` : ''}
            ${stream.isDefault ? '<span class="meta-pill-sm">Default</span>' : ''}
          </div>
        </div>
      </label>
    `;

    container.appendChild(item);

    if (defSelect) {
      const opt = document.createElement('option');
      opt.value = trackVal;
      opt.textContent = `Track #${idx + 1} (${trackVal}) — ${stream.label || langText} (${codecBadge}${channelsText ? ` • ${channelsText}` : ''})`;
      if (stream.isDefault) opt.selected = true;
      defSelect.appendChild(opt);
    }
  });

  // Attach change listener to each audio track checkbox
  container.querySelectorAll('.audio-track-checkbox').forEach(chk => {
    chk.addEventListener('change', () => {
      updateOperationsSummary();
    });
  });
}

function renderSubtitleTrackCheckboxes(subtitleStreams) {
  const container = document.getElementById('subtitlesContainer');
  const subModeContainer = document.getElementById('subModeContainer');
  const subBurnSelect = document.getElementById('subBurnSelect');
  if (!container) return;
  container.innerHTML = '';

  if (!subtitleStreams || subtitleStreams.length === 0) {
    container.innerHTML = `
      <div class="audio-track-empty" id="subEmptyNotice">
        <span class="empty-hint">No subtitle tracks detected in this media file.</span>
      </div>
    `;
    if (subModeContainer) subModeContainer.style.display = 'none';
    if (subBurnSelect) subBurnSelect.innerHTML = '';
    return;
  }

  if (subModeContainer) subModeContainer.style.display = 'block';
  if (subBurnSelect) subBurnSelect.innerHTML = '';

  subtitleStreams.forEach((stream, idx) => {
    const item = document.createElement('div');
    item.className = 'audio-track-item';

    const checkboxId = `sub_track_${idx}`;
    const trackVal = stream.index;
    const codecBadge = stream.codec ? stream.codec.toUpperCase() : 'SUB';
    const langBadge = (stream.language || 'UND').toUpperCase();

    item.innerHTML = `
      <label class="custom-checkbox audio-track-label" for="${checkboxId}">
        <input type="checkbox" id="${checkboxId}" class="subtitle-track-checkbox" value="${escapeHtml(trackVal)}" data-index="${escapeHtml(stream.index)}" data-sub-index="${stream.subIndex}" data-lang="${escapeHtml(stream.language || '')}" checked>
        <span class="checkmark"></span>
        <div class="audio-track-text-group">
          <span class="audio-track-title">${escapeHtml(stream.label || ('Subtitle Track ' + (idx + 1)))}</span>
          <div class="audio-track-badges">
            <span class="meta-pill-sm">${escapeHtml(codecBadge)}</span>
            <span class="meta-pill-sm">${escapeHtml(langBadge)}</span>
            <span class="meta-pill-sm">${escapeHtml(stream.index)}</span>
          </div>
        </div>
      </label>
    `;

    container.appendChild(item);

    if (subBurnSelect) {
      const opt = document.createElement('option');
      opt.value = stream.subIndex;
      opt.textContent = `${stream.label} (${codecBadge} • ${langBadge})`;
      subBurnSelect.appendChild(opt);
    }
  });

  container.querySelectorAll('.subtitle-track-checkbox').forEach(chk => {
    chk.addEventListener('change', () => {
      updateOperationsSummary();
    });
  });
}

// UI Feedback: Live Summary & Debug Command Generator
function checkLosslessWarning() {
  const opCheckLossless = document.getElementById('opCheckLossless');
  const opCheckFormat = document.getElementById('opCheckFormat');
  const opCheckTrim = document.getElementById('opCheckTrim');
  const opCheckResize = document.getElementById('opCheckResize');
  const opCheckAudioOnly = document.getElementById('opCheckAudioOnly');
  const subModeBurn = document.getElementById('subModeBurn');

  const isLossless = Boolean(opCheckLossless && opCheckLossless.checked);
  const isFormat = Boolean(opCheckFormat && opCheckFormat.checked);
  const isBurnSub = Boolean(subModeBurn && subModeBurn.checked);
  const hasFilterOrAudio = Boolean((opCheckTrim && opCheckTrim.checked) || 
                                   (opCheckResize && opCheckResize.checked) || 
                                   (opCheckAudioOnly && opCheckAudioOnly.checked) ||
                                   isBurnSub);

  if (isLossless && isFormat && hasFilterOrAudio) {
    if (isBurnSub) {
      showToast("Lossless mode disabled: Burning subtitles requires video re-encoding.", "warning");
      if (opCheckLossless) opCheckLossless.checked = false;
    } else {
      showToast("Lossless mode is only for container changes. Filters require re-encoding. Lossless mode will be disabled for video.", "warning");
    }
  }
}

// Escape a file path for safe use inside an FFmpeg filter argument
function escapeFilterPath(p) {
  return String(p).replace(/([\\':\[\],;])/g, '\\$1');
}

// Helper to strictly wrap file paths in double quotes for preview commands
function quotePath(p) {
  if (!p) return '""';
  let str = String(p).trim();
  if ((str.startsWith('"') && str.endsWith('"')) || (str.startsWith("'") && str.endsWith("'"))) {
    str = str.slice(1, -1);
  }
  const escaped = str
    .replace(/\\/g, '\\\\')
    .replace(/"/g, '\\"')
    .replace(/\$/g, '\\$')
    .replace(/`/g, '\\`');
  return `"${escaped}"`;
}

function getMediaUiState() {
  const opCheckFormat = document.getElementById('opCheckFormat');
  const opFormatSelect = document.getElementById('opFormatSelect');
  const opCheckLossless = document.getElementById('opCheckLossless');
  const opCheckBrowserCompat = document.getElementById('opCheckBrowserCompat');
  const opCheckResize = document.getElementById('opCheckResize');
  const opVideoCodec = document.getElementById('opVideoCodec');
  const opVideoQualityPreset = document.getElementById('opVideoQualityPreset');
  const opVideoResolution = document.getElementById('opVideoResolution');
  const opVideoFps = document.getElementById('opVideoFps');
  const opResizeWidth = document.getElementById('opResizeWidth');
  const opResizeHeight = document.getElementById('opResizeHeight');
  const opVideoBitrateMode = document.getElementById('opVideoBitrateMode');
  const opVideoBitrateCustom = document.getElementById('opVideoBitrateCustom');
  const opVideoPixelFormat = document.getElementById('opVideoPixelFormat');
  const opCrf = document.getElementById('opCrf');
  const opCheckHwAccel = document.getElementById('opCheckHwAccel');
  const opHwBitrate = document.getElementById('opHwBitrate');

  const opCheckAudio = document.getElementById('opCheckAudio');
  const opAudioCodec = document.getElementById('opAudioCodec');
  const opAudioQualityPreset = document.getElementById('opAudioQualityPreset');
  const opAudioBitrate = document.getElementById('opAudioBitrate');
  const opAudioBitrateCustom = document.getElementById('opAudioBitrateCustom');
  const opAudioSampleRate = document.getElementById('opAudioSampleRate');
  const opAudioChannels = document.getElementById('opAudioChannels');
  const opAudioVolume = document.getElementById('opAudioVolume');
  const opAudioVolumeCustom = document.getElementById('opAudioVolumeCustom');
  const opCheckPreserveAudioMeta = document.getElementById('opCheckPreserveAudioMeta');
  const opDefaultAudioTrack = document.getElementById('opDefaultAudioTrack');
  const opCheckKeepMultiAudioMp4 = document.getElementById('opCheckKeepMultiAudioMp4');

  const opCheckTrim = document.getElementById('opCheckTrim');
  const opTrimStart = document.getElementById('opTrimStart');
  const opTrimEnd = document.getElementById('opTrimEnd');
  const opCheckAudioOnly = document.getElementById('opCheckAudioOnly');

  const subModeBurn = document.getElementById('subModeBurn');
  const subBurnSelect = document.getElementById('subBurnSelect');

  const isFormat = Boolean(opCheckFormat && opCheckFormat.checked);
  const selectedFormat = (opFormatSelect ? opFormatSelect.value : 'mp4').toLowerCase();
  const isAudioContainerFormat = isFormat && ['mp3', 'wav', 'aac', 'flac', 'ogg', 'm4a', 'opus'].includes(selectedFormat);
  const isAudioOnly = Boolean((opCheckAudioOnly && opCheckAudioOnly.checked) || isAudioContainerFormat);
  const isVideoOp = Boolean(opCheckResize && opCheckResize.checked);
  const isAudioOp = Boolean(opCheckAudio && opCheckAudio.checked);
  const isTrim = Boolean(opCheckTrim && opCheckTrim.checked);
  const isBrowserCompat = opCheckBrowserCompat ? Boolean(opCheckBrowserCompat.checked) : true;
  const isHwAccel = Boolean(opCheckHwAccel && opCheckHwAccel.checked);
  const hwBitrate = opHwBitrate ? opHwBitrate.value : '2M';

  const audioCheckboxes = document.querySelectorAll('.audio-track-checkbox');
  const totalAudioTracks = audioCheckboxes.length;
  const checkedAudioTracks = [];
  const checkedAudioLabels = [];
  audioCheckboxes.forEach(chk => {
    if (chk.checked) {
      checkedAudioTracks.push(chk.value);
      const titleSpan = chk.closest('.audio-track-item')?.querySelector('.audio-track-title');
      if (titleSpan) checkedAudioLabels.push(titleSpan.textContent.trim());
    }
  });

  const subCheckboxes = document.querySelectorAll('.subtitle-track-checkbox');
  const totalSubTracks = subCheckboxes.length;
  const checkedSubTracks = [];
  subCheckboxes.forEach(chk => {
    if (chk.checked) checkedSubTracks.push(chk.value);
  });
  const isBurnSub = !isAudioOnly && Boolean(subModeBurn && subModeBurn.checked) && totalSubTracks > 0;
  const subBurnIdx = subBurnSelect && subBurnSelect.value !== '' ? parseInt(subBurnSelect.value, 10) : 0;

  const videoCodec = isVideoOp && opVideoCodec ? opVideoCodec.value : 'auto';
  const videoQualityPreset = isVideoOp && opVideoQualityPreset ? opVideoQualityPreset.value : 'custom';
  const videoResolution = isVideoOp && opVideoResolution ? opVideoResolution.value : 'original';
  const videoFps = isVideoOp && opVideoFps ? opVideoFps.value : 'original';
  const videoBitrateMode = isVideoOp && opVideoBitrateMode ? opVideoBitrateMode.value : 'auto';
  const videoBitrateCustom = opVideoBitrateCustom ? opVideoBitrateCustom.value.trim() : '';
  const videoPixelFormat = isVideoOp && opVideoPixelFormat ? opVideoPixelFormat.value : 'auto';
  const width = opResizeWidth && opResizeWidth.value ? parseInt(opResizeWidth.value, 10) : null;
  const height = opResizeHeight && opResizeHeight.value ? parseInt(opResizeHeight.value, 10) : null;
  const crf = opCrf ? parseInt(opCrf.value, 10) : 23;

  const audioCodec = isAudioOp && opAudioCodec ? opAudioCodec.value : 'auto';
  const audioQualityPreset = isAudioOp && opAudioQualityPreset ? opAudioQualityPreset.value : 'high';
  let audioBitrate = 'auto';
  if (isAudioOp && opAudioBitrate) {
    audioBitrate = opAudioBitrate.value === 'custom'
      ? (opAudioBitrateCustom ? opAudioBitrateCustom.value.trim() : '192k')
      : opAudioBitrate.value;
  }
  const audioSampleRate = isAudioOp && opAudioSampleRate ? opAudioSampleRate.value : 'original';
  const audioChannels = isAudioOp && opAudioChannels ? opAudioChannels.value : 'original';
  let audioVolume = '1.0';
  if (isAudioOp && opAudioVolume) {
    if (opAudioVolume.value === 'custom') {
      const pctVal = opAudioVolumeCustom ? parseFloat(opAudioVolumeCustom.value) : 100;
      audioVolume = (Number.isFinite(pctVal) && pctVal >= 10 && pctVal <= 400) ? String(pctVal / 100) : '1.0';
    } else {
      audioVolume = opAudioVolume.value;
    }
  }
  const preserveAudioMeta = opCheckPreserveAudioMeta ? Boolean(opCheckPreserveAudioMeta.checked) : true;
  const defaultAudioTrack = opDefaultAudioTrack && opDefaultAudioTrack.value !== 'auto' ? opDefaultAudioTrack.value : null;
  const keepMultipleAudioMp4 = opCheckKeepMultiAudioMp4 ? Boolean(opCheckKeepMultiAudioMp4.checked) : false;

  const tracksMute = totalAudioTracks > 0 && checkedAudioTracks.length === 0;
  const muteAudio = tracksMute || audioCodec === 'mute';
  const isLossless = Boolean(isFormat && opCheckLossless && opCheckLossless.checked && !isBurnSub && !isAudioOnly && videoCodec === 'auto');

  return {
    isFormat, selectedFormat, isAudioOnly, isVideoOp, isAudioOp, isTrim,
    isBrowserCompat, isHwAccel, hwBitrate, isLossless,
    totalAudioTracks, checkedAudioTracks, checkedAudioLabels,
    totalSubTracks, checkedSubTracks, isBurnSub, subBurnIdx,
    videoCodec, videoQualityPreset, videoResolution, videoFps,
    videoBitrateMode, videoBitrateCustom, videoPixelFormat, width, height, crf,
    audioCodec, audioQualityPreset, audioBitrate, audioSampleRate, audioChannels, audioVolume, preserveAudioMeta,
    defaultAudioTrack, keepMultipleAudioMp4,
    muteAudio,
    trimStart: (opTrimStart && opTrimStart.value.trim()) || '00:00:00',
    trimEnd: (opTrimEnd && opTrimEnd.value.trim()) || null
  };
}

function updateOperationsSummary() {
  const s = getMediaUiState();
  const summaryBox = document.getElementById('operationsSummaryText');
  const summaryGrid = document.getElementById('conversionSummaryGrid');
  const compatBox = document.getElementById('sumCompatNotices');
  const debugDisplay = document.getElementById('debugCommandDisplay');
  const debugBadge = document.getElementById('debugStatusBadge');

  const crfContainer = document.getElementById('crfSliderContainer');
  const presetsContainer = document.getElementById('resizePresetsContainer');
  const losslessNotice = document.getElementById('losslessEncodingNotice');
  const hwBitrateContainer = document.getElementById('hwBitrateContainer');
  const videoBitrateCustomContainer = document.getElementById('videoBitrateCustomContainer');
  const audioBitrateCustomContainer = document.getElementById('audioBitrateCustomContainer');
  const audioVolumeCustomContainer = document.getElementById('audioVolumeCustomContainer');

  if (hwBitrateContainer) hwBitrateContainer.style.display = s.isHwAccel ? 'block' : 'none';
  if (videoBitrateCustomContainer) videoBitrateCustomContainer.style.display = s.videoBitrateMode === 'custom' ? 'block' : 'none';
  const rawAudioBitrateSelect = document.getElementById('opAudioBitrate');
  if (audioBitrateCustomContainer && rawAudioBitrateSelect) {
    audioBitrateCustomContainer.style.display = rawAudioBitrateSelect.value === 'custom' ? 'block' : 'none';
  }
  const rawAudioVolumeSelect = document.getElementById('opAudioVolume');
  if (audioVolumeCustomContainer && rawAudioVolumeSelect) {
    audioVolumeCustomContainer.style.display = rawAudioVolumeSelect.value === 'custom' ? 'block' : 'none';
  }

  const hideEncodingOptions = s.isFormat && s.isLossless && !s.isVideoOp && !s.isTrim && !s.isAudioOnly && !s.isHwAccel;
  if (crfContainer) crfContainer.style.display = (hideEncodingOptions || s.isHwAccel || s.videoBitrateMode === 'custom') ? 'none' : 'block';
  if (presetsContainer) presetsContainer.style.display = hideEncodingOptions ? 'none' : 'flex';
  if (losslessNotice) losslessNotice.style.display = hideEncodingOptions ? 'block' : 'none';

  const targetFmt = s.isAudioOnly ? (s.isFormat ? s.selectedFormat : 'mp3') : (s.isFormat ? s.selectedFormat : (selectedMedia?.filePath ? selectedMedia.filePath.split('.').pop().toLowerCase() : 'mp4'));

  // Determine effective video/audio display summary and compatibility notices
  const notices = [];
  const srcAudioCodecs = (selectedMedia?.audioStreams || []).map(a => (a.codec || '').toLowerCase()).filter(Boolean);
  const srcVideoCodec = (selectedMedia?.video?.codec || '').toLowerCase();
  const mp4BrowserAudioSafe = ['aac', 'mp3'];
  const effectiveAudioCodec = s.muteAudio
    ? 'Muted (-an)'
    : (selectedMedia && selectedMedia.hasAudio === false
      ? 'No audio track in source'
      : (s.audioCodec === 'copy'
        ? (targetFmt === 'mp4' && s.isBrowserCompat && srcAudioCodecs.some(c => !mp4BrowserAudioSafe.includes(c))
          ? 'AAC-LC (auto-transcoded from incompatible source)'
          : 'Copy Original')
        : (s.audioCodec === 'auto'
          ? (targetFmt === 'webm' ? 'Opus (auto)' : (targetFmt === 'avi' || targetFmt === 'mp3' ? 'MP3 (auto)' : (targetFmt === 'flac' ? 'FLAC (auto)' : (targetFmt === 'wav' ? 'PCM WAV' : 'AAC-LC (auto)'))))
          : s.audioCodec.toUpperCase())));

  if (targetFmt === 'mp4' && s.isBrowserCompat && srcAudioCodecs.some(c => !mp4BrowserAudioSafe.includes(c))) {
    notices.push(`Detected ${srcAudioCodecs.join(', ').toUpperCase()} audio — automatically converting to AAC-LC for full browser MP4 compatibility.`);
  }
  if (selectedMedia && selectedMedia.hasAudio === false && !s.isAudioOnly) {
    notices.push('Input file has no audio stream; output will be video-only.');
  }
  if (targetFmt === 'mp4' && s.isBrowserCompat && s.videoCodec === 'auto' && srcVideoCodec && !['h264', 'avc', 'avc1'].includes(srcVideoCodec) && s.isLossless) {
    notices.push(`Source video (${srcVideoCodec.toUpperCase()}) will be converted to H.264 (yuv420p) for browser playback.`);
  }
  if (selectedMedia && selectedMedia.attachedPictureCount > 0 && !s.isAudioOnly) {
    notices.push(`Detected ${selectedMedia.attachedPictureCount} attached cover picture(s); excluding from video stream via -map 0:V:0?.`);
  }
  const maxSrcCh = (selectedMedia?.audioStreams || []).reduce((m, st) => Math.max(m, parseInt(st.channels || 0, 10)), 0);
  if (targetFmt === 'mp4' && s.isBrowserCompat && !s.isAudioOnly && maxSrcCh > 2 && s.audioChannels === 'original') {
    notices.push(`Detected ${maxSrcCh}-channel audio (e.g. 5.1) — automatically downmixing to Stereo AAC-LC 48kHz for browser playback.`);
  }
  if (targetFmt === 'mp4' && s.isBrowserCompat && !s.isAudioOnly && s.checkedAudioTracks.length > 1) {
    notices.push(s.keepMultipleAudioMp4
      ? `Keeping ${s.checkedAudioTracks.length} audio tracks in MP4; some browsers only play the default track.`
      : `Browser Safe MP4 keeps primary/default track (${s.defaultAudioTrack || s.checkedAudioTracks[0]}) out of ${s.checkedAudioTracks.length} selected tracks.`);
  }

  const presetBitrates = { low: '96k', medium: '128k', high: '192k', very_high: '256k', lossless: '320k' };
  const resolvedAudioRate = s.audioBitrate && s.audioBitrate !== 'auto' ? s.audioBitrate : (presetBitrates[s.audioQualityPreset] || '192k');
  const videoLabel = s.isAudioOnly
    ? 'Disabled (-vn Audio Only)'
    : (s.isLossless && !s.isVideoOp && !s.isTrim
      ? 'Smart Stream Copy (H.264 preserved)'
      : `${s.isHwAccel ? 'H.264 MediaCodec' : (s.videoCodec === 'auto' ? (targetFmt === 'webm' ? 'VP9' : (targetFmt === 'avi' ? 'MPEG-4' : 'H.264 (yuv420p)')) : s.videoCodec.toUpperCase())}${s.videoResolution !== 'original' ? ` • ${s.videoResolution}` : (s.width || s.height ? ` • ${s.width || '?'}x${s.height || '?'}` : '')}${s.videoFps !== 'original' ? ` • ${s.videoFps}fps` : ''} • ${s.videoBitrateMode === 'custom' && s.videoBitrateCustom ? s.videoBitrateCustom : `CRF ${s.crf}`}`);

  const audioLabel = (s.muteAudio || (selectedMedia && selectedMedia.hasAudio === false))
    ? effectiveAudioCodec
    : `${effectiveAudioCodec} • ${resolvedAudioRate}${s.audioSampleRate !== 'original' ? ` • ${s.audioSampleRate} Hz` : ''}${s.audioChannels !== 'original' ? ` • ${s.audioChannels}` : ''}`;

  const operations = [];
  if (s.isAudioOnly) operations.push(`Extract Audio (${targetFmt.toUpperCase()})`);
  else if (s.isFormat) operations.push(`Format: ${targetFmt.toUpperCase()}`);
  if (s.isVideoOp && !s.isAudioOnly) operations.push(`Video: ${videoLabel}`);
  if (s.isAudioOp || (s.isFormat && !s.isAudioOnly)) operations.push(`Audio: ${audioLabel}`);
  if (s.isTrim) operations.push(`Trim: ${s.trimStart} -> ${s.trimEnd || 'End'}`);

  if (summaryBox) {
    summaryBox.textContent = operations.length === 0
      ? 'No operations selected. Enable one above to configure video, audio, or output format.'
      : operations.join(' | ');
  }

  if (summaryGrid) {
    summaryGrid.style.display = selectedMedia ? 'grid' : 'none';
    const setVal = (id, txt) => { const el = document.getElementById(id); if (el) el.textContent = txt; };
    const aud0 = (selectedMedia?.audioStreams || [])[0];
    setVal('sumInputFile', selectedMedia?.name || '-');
    setVal('sumInputMeta', `${selectedMedia?.sizeFormatted || '-'} • ${selectedMedia?.durationFormatted || '00:00:00'}`);
    setVal('sumInputVideo', selectedMedia?.video ? `${selectedMedia.video.codec.toUpperCase()} (${selectedMedia.video.width}x${selectedMedia.video.height}, ${selectedMedia.video.fps || '?'}fps)` : 'No Video');
    setVal('sumInputAudio', aud0 ? `${aud0.codec.toUpperCase()} (${aud0.channels}ch${aud0.sampleRate ? `, ${aud0.sampleRate}` : ''})` : 'None (No Audio Stream)');
    setVal('sumInputTracks', `${s.totalAudioTracks} Audio • ${s.totalSubTracks} Subtitle`);
    setVal('sumOutputFormat', targetFmt.toUpperCase() + (targetFmt === 'mp4' ? ' (+faststart)' : ''));
    setVal('sumOutputVideo', videoLabel);
    setVal('sumOutputAudio', audioLabel);
    const volPct = Math.round((parseFloat(s.audioVolume) || 1.0) * 100);
    setVal('sumOutputTracksVol', `${s.checkedAudioTracks.length} Audio / ${s.checkedSubTracks.length} Sub • Vol: ${volPct}%`);
  }

  if (compatBox) {
    if (notices.length > 0) {
      compatBox.style.display = 'block';
      compatBox.innerHTML = notices.map(n => `<div>⚠️ ${escapeHtml(n)}</div>`).join('');
    } else {
      compatBox.style.display = 'none';
      compatBox.innerHTML = '';
    }
  }

  // Generate Live Command Preview for Debug Console
  if (debugDisplay) {
    if (!selectedMedia || !selectedMedia.filePath) {
      debugDisplay.textContent = 'Select a media file from Phone Storage to preview FFmpeg command.';
      if (debugBadge) debugBadge.textContent = 'Ready';
      return;
    }

    const previewArgs = ['ffmpeg', '-hide_banner', '-stats'];
    if (s.isTrim) {
      previewArgs.push(`-ss ${s.trimStart}`);
      if (s.trimEnd) previewArgs.push(`-to ${s.trimEnd}`);
    }
    previewArgs.push('-i', quotePath(selectedMedia.filePath), '-map_metadata 0');

    if (s.isAudioOnly) {
      previewArgs.push('-vn');
      previewArgs.push(s.checkedAudioTracks.length > 0 ? `-map ${s.checkedAudioTracks[0]}` : '-map 0:a?');
      previewArgs.push(`-c:a ${effectiveAudioCodec.toLowerCase()}`, `-b:a ${resolvedAudioRate}`);
    } else {
      previewArgs.push('-map 0:V:0?');
      if (s.muteAudio) {
        previewArgs.push('-an');
      } else if (s.checkedAudioTracks.length > 0) {
        s.checkedAudioTracks.forEach(trk => previewArgs.push(`-map ${trk}`));
      } else {
        previewArgs.push('-map 0:a?');
      }
      if (!s.isBurnSub && s.checkedSubTracks.length > 0 && !['webm', 'avi', 'gif'].includes(targetFmt)) {
        s.checkedSubTracks.forEach(strk => previewArgs.push(`-map ${strk}`));
        previewArgs.push(targetFmt === 'mp4' || targetFmt === 'mov' ? '-c:s mov_text' : '-c:s copy');
      }
      const volNum = parseFloat(s.audioVolume);
      if (Number.isFinite(volNum) && Math.abs(volNum - 1.0) > 0.01) {
        previewArgs.push(`-af ${volNum > 1.0 ? `volume=${volNum}:precision=float,alimiter=limit=0.98` : `volume=${volNum}`}`);
      }
      previewArgs.push(`# Video: ${videoLabel}`, `# Audio: ${audioLabel}`);
      if (targetFmt === 'mp4' || targetFmt === 'mov') previewArgs.push('-movflags +faststart');
    }

    const baseName = selectedMedia.name ? selectedMedia.name.substring(0, selectedMedia.name.lastIndexOf('.')) : 'output';
    previewArgs.push('-y', quotePath(`${selectedMedia.directory}/${baseName}_processed.${targetFmt}`));
    debugDisplay.textContent = previewArgs.join(' ');
    if (debugBadge && debugBadge.textContent !== 'Running') {
      debugBadge.textContent = 'Preview';
    }
  }
}

// Gather Current Operations Configuration
function gatherOperationsPayload() {
  if (!selectedMedia || !selectedMedia.filePath) return null;
  const s = getMediaUiState();

  const operations = {
    isLosslessCopy: s.isLossless,
    hardwareAccel: s.isHwAccel,
    bitrate: s.hwBitrate,
    muteAudio: s.muteAudio,
    output: {
      format: s.selectedFormat,
      browserCompatible: s.isBrowserCompat,
      faststart: s.selectedFormat === 'mp4' || s.selectedFormat === 'mov' || s.selectedFormat === 'm4a',
      preserveMetadata: s.preserveAudioMeta,
      singleDefaultAudioOnly: s.selectedFormat === 'mp4' && s.isBrowserCompat && !s.keepMultipleAudioMp4
    }
  };

  if (s.isFormat) {
    operations.format = {
      enabled: true,
      format: s.selectedFormat,
      lossless: s.isLossless
    };
  }

  if (s.isVideoOp) {
    operations.resize = {
      enabled: true,
      width: s.width,
      height: s.height,
      crf: s.crf,
      preset: s.videoResolution !== 'original' ? s.videoResolution : null
    };
    operations.video = {
      enabled: true,
      codec: s.videoCodec,
      qualityPreset: s.videoQualityPreset,
      resolution: s.videoResolution,
      width: s.width,
      height: s.height,
      fps: s.videoFps,
      pixelFormat: s.videoPixelFormat || 'auto',
      crf: s.videoQualityPreset === 'custom' ? s.crf : undefined,
      bitrate: s.videoBitrateMode === 'custom' && s.videoBitrateCustom ? s.videoBitrateCustom : 'auto',
      hwAccel: s.isHwAccel
    };
  }

  if (s.isAudioOp || s.defaultAudioTrack) {
    operations.audio = {
      enabled: true,
      codec: s.audioCodec,
      qualityPreset: s.audioQualityPreset,
      bitrate: s.audioBitrate || 'auto',
      sampleRate: s.audioSampleRate,
      channels: s.audioChannels,
      volume: s.audioVolume,
      preserveMetadata: s.preserveAudioMeta,
      defaultTrack: s.defaultAudioTrack || undefined,
      singleDefaultTrackOnly: s.selectedFormat === 'mp4' && s.isBrowserCompat && !s.keepMultipleAudioMp4
    };
  }

  if (s.isTrim) {
    operations.trim = {
      enabled: true,
      start: s.trimStart,
      end: s.trimEnd
    };
  }

  if (s.isAudioOnly) {
    operations.audioOnly = { enabled: true };
  }

  return {
    filePath: selectedMedia.filePath,
    operations,
    audioTracks: s.checkedAudioTracks,
    muteAudio: s.muteAudio,
    subtitleConfig: {
      mode: s.isBurnSub ? 'burn' : 'keep',
      tracks: s.checkedSubTracks,
      burnIndex: s.subBurnIdx
    },
    hardwareAccel: s.isHwAccel,
    isLosslessCopy: s.isLossless
  };
}

// Execute All Operations
async function executeAllOperations() {
  if (isConversionRunning) {
    showToast('Please stop the current conversion before starting a new one.', 'error');
    return;
  }

  if (!selectedMedia || !selectedMedia.filePath) {
    showToast('Please select a media file from Phone Storage first', 'warning');
    switchPanel('panel-explorer');
    openExplorer(currentExplorerDir || '/sdcard');
    return;
  }

  const payload = gatherOperationsPayload();
  if (!payload) return;

  const ops = payload.operations || {};
  const hasSelectedOp = Boolean(
    ops.format?.enabled ||
    ops.video?.enabled ||
    ops.audio?.enabled ||
    ops.resize?.enabled ||
    ops.trim?.enabled ||
    ops.audioOnly?.enabled
  );

  if (!hasSelectedOp) {
    showToast('Please select at least one operation (Output Format, Video Settings, Audio Settings, Trim, or Extract Audio).', 'warning');
    return;
  }

  if (ops.audioOnly?.enabled && (payload.audioTracks || []).length === 0) {
    showToast('Select at least one audio track to extract.', 'warning');
    return;
  }

  if (ops.trim?.enabled) {
    const startSec = parseTimeToSeconds(ops.trim.start || '00:00:00');
    const endSec = ops.trim.end ? parseTimeToSeconds(ops.trim.end) : null;
    if (endSec !== null && endSec <= startSec) {
      showToast('Trim End time must be greater than Start time.', 'warning');
      return;
    }
  }

  try {
    showToast('Dispatching Multi-Operation FFmpeg job...', 'info');

    const debugBadge = document.getElementById('debugStatusBadge');
    if (debugBadge) debugBadge.textContent = 'Launching';

    payload.isRemoteUpload = isRemoteModeActive();
    payload.sessionId = getOrCreateSessionId();

    const res = await fetch('/api/process-direct', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload)
    });

    const data = await readApiPayload(res);
    if (!res.ok || !data.success) {
      if (res.status === 404 || (data && data.error && (data.error.includes('not found') || data.error.includes('No such file')))) {
        clearSelectedMedia();
        switchPanel('panel-explorer');
        showToast('The selected file no longer exists on storage. Please select a new file.', 'error');
        return;
      }
      throw new Error(data.error || 'Failed to start multi-operation processing');
    }

    isConversionRunning = true;
    currentJobId = data.jobId;

    const debugDisplay = document.getElementById('debugCommandDisplay');
    if (debugDisplay) debugDisplay.textContent = data.commandString || 'ffmpeg ...';
    if (debugBadge) debugBadge.textContent = 'Running';

    // Switch to active task panel & connect SSE
    switchPanel('panel-active-job');
    initActiveJobView(data);
    listenJobProgress(data.jobId);
    showToast(`Processing: ${data.name}`, 'info');
  } catch (err) {
    isConversionRunning = false;
    if (handleMissingFileError(err.message)) return;
    const debugBadge = document.getElementById('debugStatusBadge');
    if (debugBadge) debugBadge.textContent = 'Error';
    showToast(err.message, 'error');
  }
}

// Multi-Operation Form Event Listeners Setup
function setupMultiOpListeners() {
  // Audio Select All / Deselect All
  const btnAudioSelectAll = document.getElementById('btnAudioSelectAll');
  if (btnAudioSelectAll) {
    btnAudioSelectAll.addEventListener('click', () => {
      document.querySelectorAll('.audio-track-checkbox').forEach(chk => { chk.checked = true; });
      updateOperationsSummary();
    });
  }

  const btnAudioDeselectAll = document.getElementById('btnAudioDeselectAll');
  if (btnAudioDeselectAll) {
    btnAudioDeselectAll.addEventListener('click', () => {
      document.querySelectorAll('.audio-track-checkbox').forEach(chk => { chk.checked = false; });
      updateOperationsSummary();
    });
  }

  // Format Toggle
  const opCheckFormat = document.getElementById('opCheckFormat');
  const opFormatControls = document.getElementById('opFormatControls');
  if (opCheckFormat && opFormatControls) {
    opCheckFormat.addEventListener('change', () => {
      opFormatControls.style.display = opCheckFormat.checked ? 'block' : 'none';
      if (opCheckFormat.checked) {
        checkLosslessWarning();
      }
      updateOperationsSummary();
    });
  }

  const opFormatSelect = document.getElementById('opFormatSelect');
  if (opFormatSelect) {
    opFormatSelect.addEventListener('change', updateOperationsSummary);
  }

  // Lossless Mode Toggle
  const opCheckLossless = document.getElementById('opCheckLossless');
  if (opCheckLossless) {
    opCheckLossless.addEventListener('change', () => {
      if (opCheckLossless.checked) {
        checkLosslessWarning();
      }
      updateOperationsSummary();
    });
  }

  // Resize Toggle
  const opCheckResize = document.getElementById('opCheckResize');
  const opResizeControls = document.getElementById('opResizeControls');
  if (opCheckResize && opResizeControls) {
    opCheckResize.addEventListener('change', () => {
      opResizeControls.style.display = opCheckResize.checked ? 'block' : 'none';
      if (opCheckResize.checked) {
        checkLosslessWarning();
      }
      updateOperationsSummary();
    });
  }

  const opResizeWidth = document.getElementById('opResizeWidth');
  const opResizeHeight = document.getElementById('opResizeHeight');
  if (opResizeWidth) opResizeWidth.addEventListener('input', updateOperationsSummary);
  if (opResizeHeight) opResizeHeight.addEventListener('input', updateOperationsSummary);

  // Preset Buttons
  const btnPreset720 = document.getElementById('btnPreset720');
  if (btnPreset720) {
    btnPreset720.addEventListener('click', () => {
      if (opResizeWidth) opResizeWidth.value = 1280;
      if (opResizeHeight) opResizeHeight.value = 720;
      updateOperationsSummary();
    });
  }

  const btnPreset1080 = document.getElementById('btnPreset1080');
  if (btnPreset1080) {
    btnPreset1080.addEventListener('click', () => {
      if (opResizeWidth) opResizeWidth.value = 1920;
      if (opResizeHeight) opResizeHeight.value = 1080;
      updateOperationsSummary();
    });
  }

  const btnPreset480 = document.getElementById('btnPreset480');
  if (btnPreset480) {
    btnPreset480.addEventListener('click', () => {
      if (opResizeWidth) opResizeWidth.value = 854;
      if (opResizeHeight) opResizeHeight.value = 480;
      updateOperationsSummary();
    });
  }

  // Quick One-Click Media Presets
  function applyQuickMediaPreset({ formatOn, formatVal, resizeOn, width, height, crfVal, audioOnly }) {
    const chkFmt = document.getElementById('opCheckFormat');
    const selFmt = document.getElementById('opFormatSelect');
    const chkRes = document.getElementById('opCheckResize');
    const chkAud = document.getElementById('opCheckAudioOnly');
    const crfInput = document.getElementById('opCrf');
    const crfDisp = document.getElementById('opCrfDisplay');

    if (chkFmt) {
      chkFmt.checked = Boolean(formatOn);
      chkFmt.dispatchEvent(new Event('change'));
    }
    if (selFmt && formatVal) selFmt.value = formatVal;
    if (chkRes) {
      chkRes.checked = Boolean(resizeOn);
      chkRes.dispatchEvent(new Event('change'));
    }
    if (opResizeWidth && width) opResizeWidth.value = width;
    if (opResizeHeight && height) opResizeHeight.value = height;
    if (crfInput && crfVal) {
      crfInput.value = crfVal;
      if (crfDisp) crfDisp.textContent = crfVal;
    }
    if (chkAud) {
      chkAud.checked = Boolean(audioOnly);
      chkAud.dispatchEvent(new Event('change'));
    }
    updateOperationsSummary();
  }

  const btnQuickBrowserMp4 = document.getElementById('btnQuickPresetBrowserMp4');
  if (btnQuickBrowserMp4) {
    btnQuickBrowserMp4.addEventListener('click', () => {
      const opCheckBrowserCompat = document.getElementById('opCheckBrowserCompat');
      const opCheckLossless = document.getElementById('opCheckLossless');
      const opVideoCodec = document.getElementById('opVideoCodec');
      const opVideoPixelFormat = document.getElementById('opVideoPixelFormat');
      const opAudioCodec = document.getElementById('opAudioCodec');
      const opAudioChannels = document.getElementById('opAudioChannels');
      const opAudioSampleRate = document.getElementById('opAudioSampleRate');
      const opAudioBitrate = document.getElementById('opAudioBitrate');
      const opCheckAudio = document.getElementById('opCheckAudio');
      const opAudioControls = document.getElementById('opAudioControls');
      const opCheckKeepMultiAudioMp4 = document.getElementById('opCheckKeepMultiAudioMp4');
      if (opCheckBrowserCompat) opCheckBrowserCompat.checked = true;
      if (opCheckLossless) opCheckLossless.checked = false;
      if (opVideoCodec) opVideoCodec.value = 'h264';
      if (opVideoPixelFormat) opVideoPixelFormat.value = 'yuv420p';
      if (opAudioCodec) opAudioCodec.value = 'aac';
      if (opAudioChannels) opAudioChannels.value = 'stereo';
      if (opAudioSampleRate) opAudioSampleRate.value = '48000';
      if (opAudioBitrate) opAudioBitrate.value = '192k';
      if (opCheckKeepMultiAudioMp4) opCheckKeepMultiAudioMp4.checked = false;
      if (opCheckAudio) { opCheckAudio.checked = true; if (opAudioControls) opAudioControls.style.display = 'block'; }
      applyQuickMediaPreset({ formatOn: true, formatVal: 'mp4', resizeOn: false, audioOnly: false });
    });
  }

  // Independent Video Settings listeners
  const opCheckBrowserCompat = document.getElementById('opCheckBrowserCompat');
  if (opCheckBrowserCompat) opCheckBrowserCompat.addEventListener('change', updateOperationsSummary);

  ['opVideoCodec', 'opVideoQualityPreset', 'opVideoFps', 'opVideoBitrateMode', 'opVideoPixelFormat'].forEach(id => {
    const el = document.getElementById(id);
    if (el) el.addEventListener('change', updateOperationsSummary);
  });
  const opVideoBitrateCustom = document.getElementById('opVideoBitrateCustom');
  if (opVideoBitrateCustom) opVideoBitrateCustom.addEventListener('input', updateOperationsSummary);

  const opVideoResolution = document.getElementById('opVideoResolution');
  if (opVideoResolution) {
    opVideoResolution.addEventListener('change', () => {
      const resMap = {
        '360p': [640, 360], '480p': [854, 480], '720p': [1280, 720],
        '1080p': [1920, 1080], '1440p': [2560, 1440], '2160p': [3840, 2160]
      };
      if (resMap[opVideoResolution.value]) {
        if (opResizeWidth) opResizeWidth.value = resMap[opVideoResolution.value][0];
        if (opResizeHeight) opResizeHeight.value = resMap[opVideoResolution.value][1];
      } else if (opVideoResolution.value === 'original') {
        if (opResizeWidth) opResizeWidth.value = selectedMedia?.video?.width || '';
        if (opResizeHeight) opResizeHeight.value = selectedMedia?.video?.height || '';
      }
      updateOperationsSummary();
    });
  }

  // Independent Audio Settings listeners
  const opCheckAudio = document.getElementById('opCheckAudio');
  const opAudioControls = document.getElementById('opAudioControls');
  if (opCheckAudio && opAudioControls) {
    opCheckAudio.addEventListener('change', () => {
      opAudioControls.style.display = opCheckAudio.checked ? 'block' : 'none';
      updateOperationsSummary();
    });
  }
  ['opAudioCodec', 'opAudioQualityPreset', 'opAudioBitrate', 'opAudioSampleRate', 'opAudioChannels', 'opAudioVolume', 'opCheckPreserveAudioMeta', 'opDefaultAudioTrack', 'opCheckKeepMultiAudioMp4'].forEach(id => {
    const el = document.getElementById(id);
    if (el) el.addEventListener('change', updateOperationsSummary);
  });
  const opAudioBitrateCustom = document.getElementById('opAudioBitrateCustom');
  if (opAudioBitrateCustom) opAudioBitrateCustom.addEventListener('input', updateOperationsSummary);
  const opAudioVolumeCustom = document.getElementById('opAudioVolumeCustom');
  if (opAudioVolumeCustom) opAudioVolumeCustom.addEventListener('input', updateOperationsSummary);

  const btnQuickWhatsapp = document.getElementById('btnQuickPresetWhatsapp');
  if (btnQuickWhatsapp) {
    btnQuickWhatsapp.addEventListener('click', () => applyQuickMediaPreset({
      formatOn: true, formatVal: 'mp4', resizeOn: true, width: 1280, height: 720, crfVal: 28, audioOnly: false
    }));
  }
  const btnQuick1080 = document.getElementById('btnQuickPreset1080');
  if (btnQuick1080) {
    btnQuick1080.addEventListener('click', () => applyQuickMediaPreset({
      formatOn: true, formatVal: 'mp4', resizeOn: true, width: 1920, height: 1080, crfVal: 20, audioOnly: false
    }));
  }
  const btnQuickMp3 = document.getElementById('btnQuickPresetMp3');
  if (btnQuickMp3) {
    btnQuickMp3.addEventListener('click', () => applyQuickMediaPreset({
      formatOn: true, formatVal: 'mp3', resizeOn: false, audioOnly: true
    }));
  }
  const btnQuickGif = document.getElementById('btnQuickPresetGif');
  if (btnQuickGif) {
    btnQuickGif.addEventListener('click', () => applyQuickMediaPreset({
      formatOn: true, formatVal: 'gif', resizeOn: true, width: 640, height: 360, crfVal: 26, audioOnly: false
    }));
  }

  // CRF Slider
  const opCrf = document.getElementById('opCrf');
  const opCrfDisplay = document.getElementById('opCrfDisplay');
  if (opCrf) {
    opCrf.addEventListener('input', () => {
      if (opCrfDisplay) opCrfDisplay.textContent = opCrf.value;
      updateOperationsSummary();
    });
  }

  // Trim Toggle
  const opCheckTrim = document.getElementById('opCheckTrim');
  const opTrimControls = document.getElementById('opTrimControls');
  if (opCheckTrim && opTrimControls) {
    opCheckTrim.addEventListener('change', () => {
      opTrimControls.style.display = opCheckTrim.checked ? 'block' : 'none';
      if (opCheckTrim.checked) {
        checkLosslessWarning();
      }
      updateOperationsSummary();
    });
  }

  const opTrimStart = document.getElementById('opTrimStart');
  const opTrimEnd = document.getElementById('opTrimEnd');
  if (opTrimStart) opTrimStart.addEventListener('input', updateOperationsSummary);
  if (opTrimEnd) opTrimEnd.addEventListener('input', updateOperationsSummary);

  // Audio Only Toggle
  const opCheckAudioOnly = document.getElementById('opCheckAudioOnly');
  if (opCheckAudioOnly) {
    opCheckAudioOnly.addEventListener('change', () => {
      if (opCheckAudioOnly.checked) {
        checkLosslessWarning();
      }
      updateOperationsSummary();
    });
  }

  // Single "Execute All Operations" Button
  const btnExecuteAll = document.getElementById('btnExecuteAll');
  if (btnExecuteAll) {
    btnExecuteAll.addEventListener('click', executeAllOperations);
  }

  // Subtitle Select All / Deselect All
  const btnSubSelectAll = document.getElementById('btnSubSelectAll');
  if (btnSubSelectAll) {
    btnSubSelectAll.addEventListener('click', () => {
      document.querySelectorAll('.subtitle-track-checkbox').forEach(chk => { chk.checked = true; });
      updateOperationsSummary();
    });
  }

  const btnSubDeselectAll = document.getElementById('btnSubDeselectAll');
  if (btnSubDeselectAll) {
    btnSubDeselectAll.addEventListener('click', () => {
      document.querySelectorAll('.subtitle-track-checkbox').forEach(chk => { chk.checked = false; });
      updateOperationsSummary();
    });
  }

  // Subtitle Mode Radios (Keep soft subtitles vs Burn hard subtitles)
  const subModeRadios = document.querySelectorAll('input[name="subtitleMode"]');
  const subBurnOptions = document.getElementById('subBurnOptions');
  subModeRadios.forEach(radio => {
    radio.addEventListener('change', () => {
      const isBurn = document.getElementById('subModeBurn')?.checked;
      if (subBurnOptions) {
        subBurnOptions.style.display = isBurn ? 'block' : 'none';
      }
      if (isBurn) {
        const opCheckLossless = document.getElementById('opCheckLossless');
        if (opCheckLossless && opCheckLossless.checked) {
          opCheckLossless.checked = false;
          showToast('Lossless mode disabled: Burning subtitles requires video re-encoding.', 'warning');
        }
      }
      updateOperationsSummary();
    });
  });

  // Subtitle Burn Track Select
  const subBurnSelect = document.getElementById('subBurnSelect');
  if (subBurnSelect) {
    subBurnSelect.addEventListener('change', updateOperationsSummary);
  }

  // Hardware Acceleration Toggle
  const opCheckHwAccel = document.getElementById('opCheckHwAccel');
  const hwBitrateContainer = document.getElementById('hwBitrateContainer');
  if (opCheckHwAccel) {
    opCheckHwAccel.addEventListener('change', () => {
      if (hwBitrateContainer) {
        hwBitrateContainer.style.display = opCheckHwAccel.checked ? 'block' : 'none';
      }
      updateOperationsSummary();
    });
  }

  const opHwBitrate = document.getElementById('opHwBitrate');
  if (opHwBitrate) {
    opHwBitrate.addEventListener('change', updateOperationsSummary);
  }

  // Collapsible Debug Console Toggle
  const btnToggleDebugConsole = document.getElementById('btnToggleDebugConsole');
  const debugConsoleBody = document.getElementById('debugConsoleBody');
  const debugToggleArrow = document.getElementById('debugToggleArrow');
  if (btnToggleDebugConsole && debugConsoleBody) {
    btnToggleDebugConsole.addEventListener('click', (e) => {
      if (e.target && e.target.id === 'btnCopyDebugCmd') return;
      const isClosed = debugConsoleBody.style.display === 'none';
      debugConsoleBody.style.display = isClosed ? 'block' : 'none';
      if (debugToggleArrow) debugToggleArrow.textContent = isClosed ? '▲' : '▼';
    });
  }

  // Copy Debug Command Button
  const btnCopyDebugCmd = document.getElementById('btnCopyDebugCmd');
  if (btnCopyDebugCmd) {
    btnCopyDebugCmd.addEventListener('click', (e) => {
      e.stopPropagation();
      const debugDisplay = document.getElementById('debugCommandDisplay');
      if (debugDisplay && debugDisplay.textContent) {
        copyToClipboard(debugDisplay.textContent.trim()).then(() => {
          showToast('Raw FFmpeg command copied to clipboard!', 'success');
        }).catch(() => {
          showToast('Failed to copy command', 'warning');
        });
      }
    });
  }
}

// ======================== ADVANCED: CUSTOM FFMPEG COMMAND ========================
function updateCustomCmdState() {
  const customInput = document.getElementById('customCommandInput');
  const btnExec = document.getElementById('btnExecuteCustomCmd');
  const notice = document.getElementById('customCmdTargetNotice');
  const card = document.getElementById('customCmdCard');

  if (selectedMedia && selectedMedia.filePath) {
    if (customInput) {
      customInput.disabled = false;
      if (!customInput.value.trim()) {
        const outExt = selectedMedia.hasVideo !== false ? 'mp4' : 'mp3';
        customInput.value = `ffmpeg -i {input} -c:v copy -c:a copy output.${outExt}`;
      }
    }
    if (btnExec) btnExec.disabled = false;
    if (notice) {
      notice.textContent = `Target: ${selectedMedia.name}`;
      notice.style.color = 'var(--success)';
    }
    if (card) card.classList.add('active-target');
  } else {
    if (customInput) {
      customInput.disabled = true;
    }
    if (btnExec) btnExec.disabled = true;
    if (notice) {
      notice.textContent = 'No file selected';
      notice.style.color = 'var(--warning)';
    }
    if (card) card.classList.remove('active-target');
  }
}

async function executeCustomCommand() {
  if (isConversionRunning) {
    showToast('Please stop the current conversion before starting a new one.', 'error');
    return;
  }

  if (!selectedMedia || !selectedMedia.filePath) {
    showToast('Please select a media file from Phone Storage first', 'warning');
    switchPanel('panel-explorer');
    openExplorer(currentExplorerDir || '/sdcard');
    return;
  }

  const cmdInput = document.getElementById('customCommandInput');
  const rawCmd = cmdInput ? cmdInput.value.trim() : '';

  if (!rawCmd) {
    showToast('Please enter an FFmpeg/FFprobe command to execute', 'warning');
    if (cmdInput) cmdInput.focus();
    return;
  }

  const lowerCmd = rawCmd.toLowerCase();
  if (!lowerCmd.startsWith('ffmpeg') && !lowerCmd.startsWith('ffprobe')) {
    showToast('Only FFmpeg/FFprobe commands are allowed.', 'error');
    return;
  }

  const btnExec = document.getElementById('btnExecuteCustomCmd');

  try {
    showToast('Launching custom command...', 'info');
    if (btnExec) btnExec.disabled = true;

    const res = await fetch('/api/run-custom', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        command: rawCmd,
        filePath: selectedMedia.filePath,
        isRemoteUpload: isRemoteModeActive(),
        sessionId: getOrCreateSessionId()
      })
    });

    const data = await readApiPayload(res);
    if (btnExec) btnExec.disabled = false;

    if (!res.ok || !data.success) {
      if (res.status === 404 || (data && data.error && (data.error.includes('not found') || data.error.includes('No such file')))) {
        clearSelectedMedia();
        switchPanel('panel-explorer');
        showToast('The selected file no longer exists on storage. Please select a new file.', 'error');
        return;
      }
      throw new Error(data.error || 'Failed to start custom command');
    }

    isConversionRunning = true;
    currentJobId = data.jobId;

    // Update Debug Console with the exact command executed on Termux
    const debugDisplay = document.getElementById('debugCommandDisplay');
    if (debugDisplay) debugDisplay.textContent = data.commandString || rawCmd;
    const debugBadge = document.getElementById('debugStatusBadge');
    if (debugBadge) debugBadge.textContent = 'Running';

    // Switch to active task panel & connect SSE
    switchPanel('panel-active-job');
    initActiveJobView(data);
    listenJobProgress(data.jobId);
    showToast(`Processing custom command for: ${data.name || selectedMedia.name}`, 'info');
  } catch (err) {
    isConversionRunning = false;
    if (btnExec) btnExec.disabled = false;
    if (handleMissingFileError(err.message)) return;
    showToast(err.message, 'error');
  }
}

function setupCustomCommandListeners() {
  const btnToggle = document.getElementById('btnToggleCustomCmd');
  const body = document.getElementById('customCmdBody');
  const arrow = document.getElementById('customCmdToggleArrow');
  const btnExec = document.getElementById('btnExecuteCustomCmd');
  const cmdInput = document.getElementById('customCommandInput');

  if (btnToggle && body) {
    btnToggle.addEventListener('click', () => {
      const isClosed = body.style.display === 'none';
      body.style.display = isClosed ? 'block' : 'none';
      if (arrow) arrow.textContent = isClosed ? '▲' : '▼';
    });
  }

  if (btnExec) {
    btnExec.addEventListener('click', executeCustomCommand);
  }

  if (cmdInput) {
    cmdInput.addEventListener('keydown', (e) => {
      if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
        e.preventDefault();
        executeCustomCommand();
      }
    });
  }

  updateCustomCmdState();
}

// ======================== OPERATION EXECUTION ========================
window.executeOp = async function(operation) {
  if (!selectedMedia || !selectedMedia.path) {
    showToast('Please select a media file from the File Explorer first', 'warning');
    switchPanel('panel-explorer');
    openExplorer(currentExplorerDir || '/sdcard');
    return;
  }

  const options = gatherOperationOptions(operation);
  await launchDirectJob(operation, options, selectedMedia.path);
};

function gatherOperationOptions(operation) {
  const options = {};
  switch (operation) {
    case 'convert':
      options.format = document.getElementById('convertFormat')?.value || document.getElementById('opFormatSelect')?.value || 'mp4';
      options.videoMode = document.getElementById('convertVideoMode') ? document.getElementById('convertVideoMode').value : 'original';
      break;
    case 'change_audio':
      options.audioCodec = document.getElementById('changeAudioCodec')?.value || 'aac';
      options.audioBitrate = document.getElementById('changeAudioBitrate')?.value || '192k';
      options.volume = document.getElementById('changeAudioVolume') ? document.getElementById('changeAudioVolume').value : '1.0';
      break;
    case 'extract_audio':
      options.format = document.getElementById('audioFormat')?.value || document.getElementById('opFormatSelect')?.value || 'mp3';
      break;
    case 'compress':
      options.crf = document.getElementById('compressCrf')?.value || document.getElementById('opCrf')?.value || '23';
      options.preset = document.getElementById('compressPreset')?.value || 'fast';
      options.audioBitrate = document.getElementById('compressAudioBitrate')?.value || '128k';
      break;
    case 'trim':
      options.start = document.getElementById('trimStart')?.value || document.getElementById('opTrimStart')?.value || '00:00:00';
      options.end = document.getElementById('trimEnd')?.value || document.getElementById('opTrimEnd')?.value || '';
      options.mode = document.getElementById('trimMode')?.value || 'accurate';
      break;
    case 'resize':
      options.preset = document.getElementById('resizePreset')?.value || '720p';
      options.width = document.getElementById('resizeWidth')?.value || document.getElementById('opResizeWidth')?.value || '';
      options.height = document.getElementById('resizeHeight')?.value || document.getElementById('opResizeHeight')?.value || '';
      options.keepAspect = document.getElementById('resizeKeepAspect') ? document.getElementById('resizeKeepAspect').checked : true;
      break;
    case 'rotate':
      options.action = document.getElementById('rotateAction')?.value || 'cw90';
      break;
    case 'gif':
      options.fps = document.getElementById('gifFps')?.value || '15';
      options.width = document.getElementById('gifWidth')?.value || '480';
      options.start = document.getElementById('gifStart')?.value || '00:00:00';
      options.duration = document.getElementById('gifDuration')?.value || '5';
      break;
    case 'speed':
      options.speed = document.getElementById('videoSpeedRate')?.value || '2.0';
      break;
    case 'raw':
      options.rawCommand = document.getElementById('rawCommandInput')?.value || document.getElementById('customCommandInput')?.value || '';
      options.outputExt = document.getElementById('rawOutputExt')?.value || 'mp4';
      break;
  }
  return options;
}

async function launchDirectJob(operation, options, filePath) {
  if (isConversionRunning) {
    showToast('Please stop the current conversion before starting a new one.', 'error');
    return;
  }

  try {
    showToast(`Launching ${operation}...`, 'info');

    const res = await fetch('/api/process-direct', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        filePath,
        operation,
        options,
        isRemoteUpload: isRemoteModeActive(),
        sessionId: getOrCreateSessionId()
      })
    });

    const data = await readApiPayload(res);
    if (!res.ok || !data.success) {
      throw new Error(data.error || 'Failed to start direct processing');
    }

    isConversionRunning = true;
    currentJobId = data.jobId;
    switchPanel('panel-active-job');
    initActiveJobView(data);
    listenJobProgress(data.jobId);
    showToast(`Processing: ${data.name}`, 'info');
  } catch (err) {
    isConversionRunning = false;
    showToast(err.message, 'error');
  }
}

// Active Job Monitor View
function initActiveJobView(jobData) {
  noActiveJobState.style.display = 'none';
  activeJobMonitor.style.display = 'block';
  jobResultPreviewBox.style.display = 'none';
  if (activePulse) activePulse.style.display = 'inline-block';
  if (btnCancelJob) {
    btnCancelJob.style.display = 'inline-flex';
    btnCancelJob.disabled = false;
    btnCancelJob.innerHTML = '<svg viewBox="0 0 24 24" width="16" height="16" fill="currentColor"><rect x="6" y="6" width="12" height="12" rx="2" ry="2"></rect></svg><span>Stop Conversion</span>';
  }

  const job = jobData.activeJob || jobData;

  if (job.status === 'queued') {
    const queuePos = job.queuePosition || 1;
    activeJobTitle.textContent = `In Queue: ${job.filename || jobData.name || 'Task'}`;
    activeJobStatusPill.className = 'status-pill status-queued';
    activeJobStatusPill.textContent = `Queued (Position #${queuePos})`;
    activeJobCommand.textContent = `Waiting for active processes to finish... File position in queue: #${queuePos}`;
    updateProgressStats({
      progress: 0,
      currentTime: 'In Queue',
      totalDuration: `Position #${queuePos}`,
      speed: 'Waiting in line...',
      filename: job.filename || jobData.name || '-'
    });
  } else {
    activeJobTitle.textContent = `Processing: ${job.filename || jobData.name || 'Task'}`;
    activeJobStatusPill.className = 'status-pill status-processing';
    activeJobStatusPill.textContent = 'Processing';
    activeJobCommand.textContent = jobData.commandString || job.commandString || 'ffmpeg ...';

    updateProgressStats({
      progress: job.progress || 0,
      currentTime: job.currentTime || '00:00:00',
      totalDuration: job.totalDuration || '00:00:00',
      speed: job.speed || 'N/A',
      filename: job.filename || jobData.name || '-'
    });
  }

  if (btnViewActiveLogs) {
    btnViewActiveLogs.onclick = () => openLogModal(jobData.jobId || currentJobId, jobData.commandString || job.commandString);
  }
}

function listenJobProgress(jobId) {
  if (eventSource) {
    try { eventSource.close(); } catch (e) {}
    eventSource = null;
  }
  stopPollingFallback();

  const targetJobId = jobId || currentJobId;
  const sidParam = `sessionId=${encodeURIComponent(getOrCreateSessionId())}`;
  const sseUrl = targetJobId ? `/api/progress/${targetJobId}?${sidParam}` : `/api/progress?${sidParam}`;

  try {
    eventSource = new EventSource(sseUrl);

    eventSource.onopen = () => {
      console.log(`[SSE] Connected to ${sseUrl}`);
      stopPollingFallback();
    };

    eventSource.onmessage = (event) => {
      try {
        const data = JSON.parse(event.data);
        console.log('[SSE] Message received:', data.type, data);

        if (data.type === 'progress' || data.type === 'init') {
          const status = data.status || data.activeJob?.status || 'idle';
          if (status === 'queued') {
            const queuePos = data.queuePosition || data.activeJob?.queuePosition || 1;
            if (activeJobStatusPill) {
              activeJobStatusPill.className = 'status-pill status-queued';
              activeJobStatusPill.textContent = `Queued (Position #${queuePos})`;
            }
            if (activeJobTitle) {
              activeJobTitle.textContent = `In Queue: ${data.activeJob?.filename || selectedMedia?.name || 'Task'}`;
            }
            updateProgressStats({
              progress: 0,
              currentTime: 'In Queue',
              totalDuration: `Position #${queuePos}`,
              speed: 'Waiting in line...',
              filename: data.activeJob?.filename || selectedMedia?.name || '-'
            });
            return;
          } else if (status === 'processing') {
            if (activeJobStatusPill && activeJobStatusPill.textContent.includes('Queued')) {
              activeJobStatusPill.className = 'status-pill status-processing';
              activeJobStatusPill.textContent = 'Processing';
              if (activeJobTitle) {
                activeJobTitle.textContent = `Processing: ${data.activeJob?.filename || selectedMedia?.name || 'Task'}`;
              }
            }
          }

          const pct = data.progress !== undefined ? data.progress : (data.activeJob?.progress || 0);
          const curTime = data.currentTime || data.activeJob?.currentTime || '00:00:00';
          const totDur = data.totalDuration || data.activeJob?.totalDuration || '00:00:00';
          const spd = data.speed || data.activeJob?.speed || 'N/A';
          const etaFormatted = data.etaFormatted || data.activeJob?.etaFormatted || null;
          const filename = data.activeJob?.filename || selectedMedia?.name || '-';

          updateProgressStats({
            progress: pct,
            currentTime: curTime,
            totalDuration: totDur,
            speed: spd,
            etaFormatted,
            filename: filename
          });
        }

        if (data.type === 'status') {
          if (data.status === 'warning') {
            showToast(data.message || 'Warning', 'warning');
          } else if (data.status === 'completed') {
            stopPollingFallback();
            if (eventSource) { try { eventSource.close(); } catch (e) {} eventSource = null; }
            handleJobCompleted(data);
          } else if (data.status === 'failed') {
            stopPollingFallback();
            if (eventSource) { try { eventSource.close(); } catch (e) {} eventSource = null; }
            handleJobFailed(data);
          } else if (data.status === 'cancelled') {
            stopPollingFallback();
            if (eventSource) { try { eventSource.close(); } catch (e) {} eventSource = null; }
            handleJobCancelled(data);
          }
        }
      } catch (e) {
        console.error('[SSE] JSON error:', e);
      }
    };

    eventSource.onerror = (err) => {
      console.warn('[SSE] EventSource disconnected or error. Triggering fallback polling...', err);
      startPollingFallback();
    };
  } catch (err) {
    console.warn('[SSE] EventSource could not be initialized. Triggering fallback polling...', err);
    startPollingFallback();
  }
}

function handleJobCompleted(data) {
  isConversionRunning = false;
  currentJobId = null;
  stopPollingFallback();
  if (eventSource) {
    try { eventSource.close(); } catch (e) {}
    eventSource = null;
  }

  const debugBadge = document.getElementById('debugStatusBadge');
  if (debugBadge) debugBadge.textContent = 'Ready';

  if (btnCancelJob) btnCancelJob.style.display = 'none';
  activeJobStatusPill.className = 'status-pill status-completed';
  activeJobStatusPill.textContent = 'Completed';
  if (activePulse) activePulse.style.display = 'none';

  const file = data.outputFile || (data.activeJob && data.activeJob.outputFile);
  const curTime = data.currentTime || data.activeJob?.currentTime || '00:00:00';
  const totDur = data.totalDuration || data.activeJob?.totalDuration || curTime;
  const spd = data.speed || data.activeJob?.speed || 'N/A';

  updateProgressStats({
    progress: 100,
    currentTime: totDur,
    totalDuration: totDur,
    speed: spd,
    filename: file?.filename || '-'
  });

  jobResultPreviewBox.style.display = 'block';

  if (file && file.path) {
    resultMetaSize.textContent = `Size: ${file.sizeFormatted || ''}`;
    savedPathLocation.textContent = file.path;

    // HTML5 Browser Playback Preview + Stream Verification Diagnostics
    mediaPreviewContainer.innerHTML = '';
    const ext = file.path.split('.').pop().toLowerCase();
    const outFilename = file.filename || file.path.split('/').pop();
    const streamUrl = file.previewUrl || `/api/stream-file?path=${encodeURIComponent(file.path)}`;
    const verification = data.verification || file.verification || data.activeJob?.verification || null;
    const warnings = data.warnings || file.warnings || data.activeJob?.warnings || [];

    const streamMimeMap = {
      mp4: 'video/mp4', m4v: 'video/mp4', mov: 'video/quicktime', webm: 'video/webm',
      mkv: 'video/x-matroska', avi: 'video/x-msvideo', mp3: 'audio/mpeg',
      m4a: 'audio/mp4', aac: 'audio/aac', wav: 'audio/wav', ogg: 'audio/ogg',
      opus: 'audio/opus', flac: 'audio/flac'
    };

    if (['gif', 'png', 'jpg', 'jpeg', 'webp'].includes(ext)) {
      const img = document.createElement('img');
      img.src = streamUrl;
      img.alt = 'Processed output';
      mediaPreviewContainer.appendChild(img);
    } else if (['mp3', 'wav', 'aac', 'flac', 'ogg', 'm4a', 'opus'].includes(ext)) {
      const aud = document.createElement('audio');
      aud.controls = true;
      aud.preload = 'metadata';
      aud.className = 'preview-audio';
      const src = document.createElement('source');
      src.src = streamUrl;
      src.type = streamMimeMap[ext] || 'audio/mpeg';
      aud.appendChild(src);
      mediaPreviewContainer.appendChild(aud);
    } else {
      const vid = document.createElement('video');
      vid.controls = true;
      vid.playsInline = true;
      vid.preload = 'metadata';
      vid.className = 'preview-player';
      const src = document.createElement('source');
      src.src = streamUrl;
      src.type = streamMimeMap[ext] || 'video/mp4';
      vid.appendChild(src);
      vid.onerror = () => {
        const errNote = document.createElement('div');
        errNote.className = 'notice notice-warning spaced-top';
        errNote.textContent = `Browser preview may not support .${ext.toUpperCase()} natively — use "Download Result" or Browser Safe MP4 (H.264 + AAC).`;
        mediaPreviewContainer.appendChild(errNote);
      };
      mediaPreviewContainer.appendChild(vid);
    }

    if (verification) {
      const pillsDiv = document.createElement('div');
      pillsDiv.className = 'verification-pills';
      const chips = [];
      if (verification.hasVideo && verification.videoCodec) {
        chips.push(`🎬 Video: ${verification.videoCodec.toUpperCase()}${verification.pixelFormat ? ` (${verification.pixelFormat})` : ''}`);
      }
      if (verification.hasAudio && verification.audioCodec) {
        chips.push(`🔊 Audio: ${verification.audioCodec.toUpperCase()}${verification.channels ? ` ${verification.channels}ch` : ''}${verification.sampleRate ? ` ${verification.sampleRate}Hz` : ''}`);
      } else if (!verification.hasAudio) {
        chips.push('🔇 No Audio Stream');
      }
      chips.push(verification.browserPlayable ? '✅ Browser Playable' : '⚠️ Limited Browser Compatibility');
      chips.forEach(c => {
        const s = document.createElement('span');
        s.className = 'meta-pill-sm';
        s.textContent = c;
        pillsDiv.appendChild(s);
      });
      mediaPreviewContainer.appendChild(pillsDiv);
    }

    if (Array.isArray(warnings) && warnings.length > 0) {
      const warnDiv = document.createElement('div');
      warnDiv.className = 'summary-warnings';
      warnDiv.innerHTML = warnings.map(w => `<div>⚠️ ${escapeHtml(w)}</div>`).join('');
      mediaPreviewContainer.appendChild(warnDiv);
    }

    // "Use as New Input" handler
    btnUseAsInput.onclick = () => {
      selectMediaFile(file.path);
      switchPanel('panel-operations');
      showToast('Newly generated file selected as input!', 'success');
    };

    // Download / Save Button & Prominent Download Result Button
    const downloadEndpoint = file.downloadUrl || (file.isDirectPath ? `/api/download/${encodeURIComponent(outFilename)}?path=${encodeURIComponent(file.path)}` : `/api/download/${encodeURIComponent(outFilename)}`);

    if (btnProminentDownload) {
      btnProminentDownload.href = downloadEndpoint;
      btnProminentDownload.download = outFilename;
      btnProminentDownload.style.display = 'inline-flex';
    }

    if (btnDownloadOutput) {
      btnDownloadOutput.href = downloadEndpoint;
      btnDownloadOutput.download = outFilename;
      btnDownloadOutput.style.display = 'inline-flex';
    }

    // Start 30-minute countdown timer on mediaOutputTimer ONLY for Remote Upload (WAN) mode
    const isRemote = isMediaRemoteMode() || Boolean(file.isRemoteUpload);
    if (isRemote) {
      const outTimer = initMediaOutputTimer();
      const expiresAt = file.expiresAt || (Date.now() + 30 * 60 * 1000);
      outTimer.start(expiresAt, 'Output file will be deleted in');
    } else {
      if (mediaOutputCountdownTimer) {
        mediaOutputCountdownTimer.clear();
        mediaOutputCountdownTimer = null;
      }
      if (mediaOutputTimer) {
        mediaOutputTimer.style.display = 'none';
        mediaOutputTimer.innerHTML = '';
      }
      try {
        sessionStorage.removeItem('ffstudio_media_output_timer');
        localStorage.removeItem('ffstudio_media_output_timer');
      } catch (e) {}
    }

    showToast(`File saved successfully at ${file.path}`, 'success');
  }

  loadJobHistory();
}

function handleJobFailed(data) {
  isConversionRunning = false;
  currentJobId = null;
  stopPollingFallback();
  if (eventSource) {
    try { eventSource.close(); } catch (e) {}
    eventSource = null;
  }

  const debugBadge = document.getElementById('debugStatusBadge');
  if (debugBadge) debugBadge.textContent = 'Ready';

  if (btnCancelJob) btnCancelJob.style.display = 'none';
  activeJobStatusPill.className = 'status-pill status-failed';
  activeJobStatusPill.textContent = 'Failed';
  if (activePulse) activePulse.style.display = 'none';

  const errMsg = (data.error || '').toString().trim();
  const rawStderr = (data.stderr || '').toString().trim();
  const isDirectCopyFail = (rawStderr.includes('codec not currently supported in container') ||
                           rawStderr.includes('Could not find tag for codec') ||
                           rawStderr.includes('not supported by MP4'));

  const displayError = isDirectCopyFail
    ? `Direct copy failed: ${errMsg || 'Source codecs incompatible with target container. Please disable Smart Copy / re-encode.'}`
    : (errMsg || 'FFmpeg conversion failed. Check logs for details.');

  showToast(displayError, 'error');
  if (jobResultPreviewBox && mediaPreviewContainer) {
    jobResultPreviewBox.style.display = 'block';
    mediaPreviewContainer.innerHTML = `<div class="notice notice-warning">${escapeHtml(displayError)}</div>`;
  }

  loadJobHistory();
  openLogModal(data.jobId || currentJobId, activeJobCommand.textContent, data.stderr || displayError);
}

function handleJobCancelled(data) {
  isConversionRunning = false;
  currentJobId = null;
  stopPollingFallback();
  if (eventSource) {
    try { eventSource.close(); } catch (e) {}
    eventSource = null;
  }
  if (activePulse) activePulse.style.display = 'none';

  const debugBadge = document.getElementById('debugStatusBadge');
  if (debugBadge) debugBadge.textContent = 'Ready';

  if (btnCancelJob) {
    btnCancelJob.style.display = 'none';
    btnCancelJob.disabled = false;
    btnCancelJob.innerHTML = '<svg viewBox="0 0 24 24" width="16" height="16" fill="currentColor"><rect x="6" y="6" width="12" height="12" rx="2" ry="2"></rect></svg><span>Stop Conversion</span>';
  }

  updateProgressStats({
    progress: 0,
    currentTime: '00:00:00',
    totalDuration: '00:00:00',
    speed: '0.0x',
    filename: '-'
  });

  if (termuxLiveStatus) {
    termuxLiveStatus.textContent = 'Conversion cancelled by user';
  }

  activeJobStatusPill.className = 'status-pill status-cancelled';
  activeJobStatusPill.textContent = 'Cancelled';
  noActiveJobState.style.display = 'block';
  activeJobMonitor.style.display = 'none';
  jobResultPreviewBox.style.display = 'none';

  showToast('Conversion cancelled by user.', 'info');
  loadJobHistory();

  // Reset UI to operations or explorer
  if (selectedMedia && selectedMedia.path) {
    window.location.hash = '#operations';
  } else {
    window.location.hash = '#home';
  }
}

// ======================== HISTORY & LOGS ========================
async function loadJobHistory() {
  try {
    const sid = isRemoteModeActive() ? getOrCreateSessionId() : '';
    const url = '/api/jobs' + (sid ? `?sessionId=${encodeURIComponent(sid)}` : '');
    const headers = sid ? { 'X-Session-ID': sid } : {};
    const res = await fetch(url, { headers });
    const data = await readApiPayload(res);
    renderHistory(data.jobs || []);
  } catch (err) {
    console.error('History fetch error:', err);
  }
}

function renderHistory(jobs) {
  if (!historyContainer) return;

  if (jobs.length === 0) {
    historyContainer.innerHTML = `
      <div class="empty-state">
        <p>No processed jobs yet. Process a video from your phone storage to start logging.</p>
      </div>
    `;
    return;
  }

  historyContainer.innerHTML = '';
  jobs.forEach(job => {
    const card = document.createElement('div');
    card.className = 'history-card';

    const dateStr = new Date(job.createdAt).toLocaleTimeString();
    const isSuccess = job.status === 'completed';
    const statusClass = isSuccess ? 'status-completed' : (job.status === 'processing' ? 'status-processing' : (job.status === 'cancelled' ? 'status-cancelled' : 'status-failed'));

    let outputBadge = '';
    let downloadLink = '';
    if (job.outputFile && job.outputFile.path) {
      const baseName = job.outputFile.path.split('/').pop();
      outputBadge = `
        <span class="direct-path-badge" title="${escapeHtml(job.outputFile.path)}">
          Saved: ${escapeHtml(baseName)}
        </span>
      `;
      if (job.status === 'completed') {
        downloadLink = `
          <a href="/api/stream-file?path=${encodeURIComponent(job.outputFile.path)}&download=1" download="${escapeHtml(baseName)}" class="btn-secondary btn-sm" style="text-decoration:none; display:inline-flex; align-items:center; gap:4px;">
            <svg viewBox="0 0 24 24" width="12" height="12" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"></path>
              <polyline points="7 10 12 15 17 10"></polyline>
              <line x1="12" y1="15" x2="12" y2="3"></line>
            </svg>
            Download
          </a>
        `;
      }
    }

    card.innerHTML = `
      <div class="history-left">
        <span class="status-pill ${statusClass}">${job.status}</span>
        <div>
          <div class="history-title">${escapeHtml(job.name)}</div>
          <div class="history-time">Started: ${dateStr} • Duration: ${job.durationMs ? (job.durationMs / 1000).toFixed(1) + 's' : 'N/A'}</div>
        </div>
      </div>
      <div class="history-actions">
        ${outputBadge}
        ${downloadLink}
        <button class="btn-secondary btn-sm view-logs-btn" data-job-id="${escapeHtml(job.id)}" data-command="${escapeHtml(job.commandString || '')}">View Logs</button>
      </div>
    `;

    const logsBtn = card.querySelector('.view-logs-btn');
    if (logsBtn) {
      logsBtn.addEventListener('click', () => {
        window.openLogModal(logsBtn.dataset.jobId, logsBtn.dataset.command || '');
      });
    }

    historyContainer.appendChild(card);
  });
}

// Modal Handlers
window.openLogModal = async function(jobId, commandStr = '', defaultStderr = '') {
  modalCmdText.textContent = commandStr || 'ffmpeg ...';
  modalLogContent.textContent = defaultStderr || 'Fetching logs from Termux...';
  logModal.style.display = 'flex';

  if (jobId) {
    try {
      const sid = getOrCreateSessionId();
      const url = `/api/jobs/${jobId}/logs` + (sid ? `?sessionId=${encodeURIComponent(sid)}` : '');
      const headers = sid ? { 'X-Session-ID': sid } : {};
      const res = await fetch(url, { headers });
      const data = await readApiPayload(res);
      if (data.stderr || data.logs) {
        modalLogContent.textContent = data.stderr || data.logs || 'No log output captured.';
      }
    } catch (e) {}
  }
};

window.closeLogModal = function() {
  logModal.style.display = 'none';
};

window.copyLogModal = function() {
  const text = `${modalCmdText.textContent}\n\n=== LOGS ===\n${modalLogContent.textContent}`;
  copyToClipboard(text).then(() => {
    showToast('Logs copied to clipboard', 'success');
  }).catch(() => {
    showToast('Failed to copy to clipboard', 'warning');
  });
};

// Toast Notifications
function showToast(message, type = 'info') {
  if (!toastContainer) return;
  const toast = document.createElement('div');
  toast.className = `toast toast-${type}`;
  toast.textContent = message;

  toastContainer.appendChild(toast);

  setTimeout(() => {
    toast.style.opacity = '0';
    toast.style.transform = 'translateX(40px)';
    toast.style.transition = 'all 0.3s ease';
    setTimeout(() => toast.remove(), 300);
  }, 3500);
}

function escapeHtml(str) {
  if (str === null || str === undefined) return '';
  return String(str).replace(/&/g, '&amp;').replace(/'/g, '&#39;').replace(/"/g, '&quot;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}

// Immediate wake-up on tab refocus (prevents background throttling on mobile devices)
document.addEventListener('visibilitychange', () => {
  if (document.visibilityState === 'visible' && isConversionRunning) {
    if (typeof pollCurrentJob === 'function') {
      pollCurrentJob();
    }
  }
});
