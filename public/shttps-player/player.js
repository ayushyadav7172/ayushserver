(function () {
  const MEDIA_VIDEO_EXTS = new Set([
    "mp4", "m4v", "mkv", "avi", "mov", "webm", "flv", "wmv", "ts", "m2ts",
    "mts", "3gp", "mpg", "mpeg", "vob", "ogv", "divx", "rmvb"
  ]);
  const MEDIA_AUDIO_EXTS = new Set([
    "mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "wma", "ac3", "dts", "alac", "mka"
  ]);

  const SVG_ICONS = {
    play: '<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M8 5.14v14l11-7-11-7z"/></svg>',
    pause: '<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M6 5h4v14H6V5zm8 0h4v14h-4V5z"/></svg>',
    prev: '<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M6 6h2v12H6V6zm3.5 6l8.5 6V6l-8.5 6z"/></svg>',
    next: '<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M16 6h2v12h-2V6zM6 18l8.5-6L6 6v12z"/></svg>',
    volHigh: '<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M3 9v6h4l5 5V4L7 9H3zm13.5 3c0-1.77-1.02-3.29-2.5-4.03v8.05c1.48-.73 2.5-2.25 2.5-4.02zM14 3.23v2.06c2.89.86 5 3.54 5 6.71s-2.11 5.85-5 6.71v2.06c4.01-.91 7-4.49 7-8.77s-2.99-7.86-7-8.77z"/></svg>',
    volMute: '<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M16.5 12c0-1.77-1.02-3.29-2.5-4.03v2.21l2.45 2.45c.03-.2.05-.41.05-.63zm2.5 0c0 .94-.2 1.82-.54 2.64l1.51 1.51C20.63 14.91 21 13.5 21 12c0-4.28-2.99-7.86-7-8.77v2.06c2.89.86 5 3.54 5 6.71zM4.27 3L3 4.27 7.73 9H3v6h4l5 5v-6.73l4.25 4.25c-.67.52-1.42.93-2.25 1.18v2.06c1.38-.31 2.63-.95 3.69-1.81L19.73 21 21 19.73l-9-9L4.27 3zM12 4L9.91 6.09 12 8.18V4z"/></svg>',
    fsEnter: '<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M7 14H5v5h5v-2H7v-3zm-2-4h2V7h3V5H5v5zm12 7h-3v2h5v-5h-2v3zM14 5v2h3v3h2V5h-5z"/></svg>',
    fsExit: '<svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M5 16h3v3h2v-5H5v2zm3-8H5v2h5V5H8v3zm6 11h2v-3h3v-2h-5v5zm2-11V5h-2v5h5V8h-3z"/></svg>'
  };

  const params = new URLSearchParams(window.location.search);
  let mediaPath = params.get("path") || "";
  if (mediaPath && !mediaPath.startsWith("/")) mediaPath = "/" + mediaPath;

  const videoEl = document.getElementById("video-el");
  const stageEl = document.getElementById("player-stage");
  const viewportEl = document.getElementById("video-viewport");
  const bottomDockEl = document.getElementById("bottom-dock");
  const mediaTitleEl = document.getElementById("media-title");
  const fsTitleEl = document.getElementById("fs-title");
  const mediaBadgesEl = document.getElementById("media-badges");
  const btnBack = document.getElementById("btn-back");
  const btnRefresh = document.getElementById("btn-refresh");
  const btnRaw = document.getElementById("btn-raw");
  const btnDownload = document.getElementById("btn-download");
  const btnErrorDownload = document.getElementById("btn-error-download");
  const btnRetryTranscode = document.getElementById("btn-retry-transcode");
  const btnTryDirect = document.getElementById("btn-try-direct");

  const audioArtworkEl = document.getElementById("audio-artwork");
  const audioArtworkTitleEl = document.getElementById("audio-artwork-title");
  const audioArtworkMetaEl = document.getElementById("audio-artwork-meta");
  const subtitleOverlayEl = document.getElementById("subtitle-overlay");
  const gestureIndicatorEl = document.getElementById("gesture-indicator");
  const bufferingSpinnerEl = document.getElementById("buffering-spinner");
  const bufferingLabelEl = document.getElementById("buffering-label");
  const netSpeedHudEl = document.getElementById("net-speed-hud");
  const errorOverlayEl = document.getElementById("error-overlay");
  const errorMessageEl = document.getElementById("error-message");

  const btnPlay = document.getElementById("btn-play");
  const btnPlayBig = document.getElementById("btn-play-big");
  const btnPrev = document.getElementById("btn-prev");
  const btnNext = document.getElementById("btn-next");
  const btnRew = document.getElementById("btn-rew");
  const btnFwd = document.getElementById("btn-fwd");
  const btnMute = document.getElementById("btn-mute");
  const volSlider = document.getElementById("vol-slider");
  const btnFit = document.getElementById("btn-fit");
  const btnPip = document.getElementById("btn-pip");
  const btnFs = document.getElementById("btn-fs");
  const btnFsExit = document.getElementById("btn-fs-exit");

  const selectAudio = document.getElementById("select-audio");
  const selectSub = document.getElementById("select-sub");
  const selectQuality = document.getElementById("select-quality");
  const selectSpeed = document.getElementById("select-speed");
  const modeChipEl = document.getElementById("stream-mode-chip");

  const seekTrack = document.getElementById("seek-track");
  const seekBuffer = document.getElementById("seek-buffer");
  const seekFill = document.getElementById("seek-fill");
  const seekThumb = document.getElementById("seek-thumb");
  const seekTooltip = document.getElementById("seek-tooltip");
  const timeCurrentEl = document.getElementById("time-current");
  const timeDurationEl = document.getElementById("time-duration");

  const infoSummaryEl = document.getElementById("info-summary");
  const runtimeModeNoteEl = document.getElementById("runtime-mode-note");
  const infoWarningEl = document.getElementById("info-warning");
  const btnStats = document.getElementById("btn-stats");
  const statsPanelEl = document.getElementById("stats-panel");
  const statsRowsEl = document.getElementById("stats-rows");
  const btnStatsCopy = document.getElementById("btn-stats-copy");
  const btnStatsClose = document.getElementById("btn-stats-close");

  btnPrev.innerHTML = SVG_ICONS.prev;
  btnNext.innerHTML = SVG_ICONS.next;
  btnPlay.innerHTML = SVG_ICONS.play;
  btnPlayBig.innerHTML = SVG_ICONS.play;
  btnMute.innerHTML = SVG_ICONS.volHigh;
  btnFs.innerHTML = SVG_ICONS.fsEnter;

  const streamSessionId = "sp_" + Math.random().toString(36).slice(2, 10) + "_" + Date.now();
  let probeData = null;
  let folderItems = [];
  let currentFolderIndex = -1;

  let isFfmpegMode = false;
  let streamOffsetSec = 0;
  let knownDurationSec = 0;
  let selectedAudioIndex = 0;
  let selectedQuality = selectQuality ? (selectQuality.value = "direct") : "direct";
  let autoForcedTier = null;
  let hardwareFailed = false;
  let forcedConversion = false;
  let subtitleRequest = null;
  let lastSubtitle = "";
  let mutedByTrack = false;
  let currentStrategy = {
    ffmpeg: false,
    modeKey: "direct",
    shortTag: "Direct",
    modeLabel: "Detecting...",
    processWhere: "Inspecting stream..."
  };
  let lastAnnouncedMode = "";
  let lastSwitchNote = "";
  let modeFlashTimer = null;
  let parsedSubCues = [];
  let controlsTimer = null;
  let gestureTimer = null;
  let isDraggingSeek = false;
  let fitModeIdx = 0;
  const fitModes = ["contain", "cover", "fill"];

  let lastTouchMs = 0;
  let lastSpeedSampleMs = Date.now();
  let lastDecodedByteTotal = 0;
  let lastBufferedTotalSec = 0;
  let smoothedBps = 0;
  const seenResourceBytes = new Map();

  let wasBackgrounded = false;
  let hiddenAtMs = 0;
  let resumeTimeSec = 0;
  let resumeWasPlaying = false;
  let bgRecoveryTimer = null;
  let stallWatchTimer = null;

  function formatTime(sec) {
    if (!isFinite(sec) || sec < 0) sec = 0;
    const total = Math.floor(sec);
    const h = Math.floor(total / 3600);
    const m = Math.floor((total % 3600) / 60);
    const s = total % 60;
    if (h > 0) {
      return h + ":" + String(m).padStart(2, "0") + ":" + String(s).padStart(2, "0");
    }
    return m + ":" + String(s).padStart(2, "0");
  }

  function formatBytes(bytes) {
    if (!bytes || bytes <= 0) return "";
    if (bytes < 1024) return bytes + " B";
    if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + " KB";
    if (bytes < 1024 * 1024 * 1024) return (bytes / (1024 * 1024)).toFixed(2) + " MB";
    return (bytes / (1024 * 1024 * 1024)).toFixed(2) + " GB";
  }

  function formatByteRate(bps) {
    if (!Number.isFinite(bps) || bps <= 0) return "0 B/s";
    if (bps < 1024) return Math.round(bps) + " B/s";
    if (bps < 1024 * 1024) return (bps / 1024).toFixed(bps < 100 * 1024 ? 1 : 0) + " KB/s";
    if (bps < 1024 * 1024 * 1024) return (bps / (1024 * 1024)).toFixed(bps < 10 * 1024 * 1024 ? 2 : 1) + " MB/s";
    return (bps / (1024 * 1024 * 1024)).toFixed(2) + " GB/s";
  }

  function getTotalBufferedSec() {
    if (!videoEl.buffered) return 0;
    let total = 0;
    for (let i = 0; i < videoEl.buffered.length; i++) {
      total += Math.max(0, videoEl.buffered.end(i) - videoEl.buffered.start(i));
    }
    return total;
  }

  function getEstimatedBytesPerSec() {
    if (!isFfmpegMode || selectedQuality === "remux") {
      if (probeData && probeData.sizeBytes > 0 && knownDurationSec > 0) {
        return probeData.sizeBytes / knownDurationSec;
      }
    }
    if (probeData && !probeData.video) return 24 * 1024;
    switch (selectedQuality) {
      case "1080p": return 550 * 1024;
      case "720p": return 300 * 1024;
      case "480p": return 155 * 1024;
      case "360p": return 90 * 1024;
      default:
        if (probeData && probeData.sizeBytes > 0 && knownDurationSec > 0) {
          return probeData.sizeBytes / knownDurationSec;
        }
        return 320 * 1024;
    }
  }

  function renderSpeedHud(bps) {
    if (!netSpeedHudEl) return;
    const tag = currentStrategy && currentStrategy.shortTag ? currentStrategy.shortTag : "Auto";
    netSpeedHudEl.textContent = tag + " \u2022 \u2193 " + formatByteRate(bps);
  }

  function resetSpeedTracker() {
    lastSpeedSampleMs = Date.now();
    lastDecodedByteTotal =
      (Number(videoEl.webkitVideoDecodedByteCount) || 0) +
      (Number(videoEl.webkitAudioDecodedByteCount) || 0);
    lastBufferedTotalSec = getTotalBufferedSec();
    smoothedBps = 0;
    renderSpeedHud(0);
  }

  function sampleTransferSpeed() {
    if (document.hidden || videoEl.paused || videoEl.ended) return;
    if (!netSpeedHudEl) return;
    const now = Date.now();
    const dtSec = Math.max(0.25, (now - lastSpeedSampleMs) / 1000);
    lastSpeedSampleMs = now;

    let resDeltaBytes = 0;
    if (typeof performance !== "undefined" && typeof performance.getEntriesByType === "function") {
      const entries = performance.getEntriesByType("resource");
      for (let i = 0; i < entries.length; i++) {
        const entry = entries[i];
        const name = entry.name || "";
        if (!name.includes("/api/shttps-media/stream") && !name.includes("/api/file/download")) continue;
        const size = Number(entry.transferSize) || Number(entry.encodedBodySize) || 0;
        if (size <= 0) continue;
        const key = name + "@" + Math.round(entry.startTime || 0);
        const prevSize = seenResourceBytes.get(key) || 0;
        if (size > prevSize) {
          resDeltaBytes += size - prevSize;
          seenResourceBytes.set(key, size);
        }
      }
    }

    const curDecoded =
      (Number(videoEl.webkitVideoDecodedByteCount) || 0) +
      (Number(videoEl.webkitAudioDecodedByteCount) || 0);
    const decDeltaBytes = curDecoded >= lastDecodedByteTotal ? (curDecoded - lastDecodedByteTotal) : 0;
    lastDecodedByteTotal = curDecoded;

    const curBufTotal = getTotalBufferedSec();
    const bufDeltaSec = curBufTotal >= lastBufferedTotalSec ? (curBufTotal - lastBufferedTotalSec) : 0;
    lastBufferedTotalSec = curBufTotal;

    const bufDeltaBytes = bufDeltaSec > 0.01 ? bufDeltaSec * getEstimatedBytesPerSec() : 0;
    const isActivelyReceiving = resDeltaBytes > 0 || bufDeltaBytes > 0 || (!videoEl.paused && !videoEl.ended && decDeltaBytes > 0);
    const rawDeltaBytes = isActivelyReceiving ? Math.max(resDeltaBytes, bufDeltaBytes, decDeltaBytes) : 0;
    const instBps = rawDeltaBytes / dtSec;

    smoothedBps = instBps > 0 ? (smoothedBps > 0 ? smoothedBps * 0.35 + instBps * 0.65 : instBps) : smoothedBps * 0.25;
    if (smoothedBps < 64) smoothedBps = 0;
    renderSpeedHud(smoothedBps);
    if (statsPanelEl && !statsPanelEl.classList.contains("hidden")) {
      renderStatsForNerds();
    }
  }

  function getBufferAheadSec() {
    if (!videoEl.buffered || videoEl.buffered.length === 0) return 0;
    const t = Number.isFinite(videoEl.currentTime) ? videoEl.currentTime : 0;
    for (let i = 0; i < videoEl.buffered.length; i++) {
      const start = videoEl.buffered.start(i);
      const end = videoEl.buffered.end(i);
      if (t >= start - 0.1 && t <= end) {
        return Math.max(0, end - t);
      }
    }
    return Math.max(0, videoEl.buffered.end(videoEl.buffered.length - 1) - t);
  }

  function getStatsRowsData() {
    const fileName = (probeData && probeData.fileName) || (mediaPath ? mediaPath.split("/").pop() : "Unknown");
    const vpRect = viewportEl.getBoundingClientRect();
    const dpr = window.devicePixelRatio || 1;
    const vpStr = Math.round(vpRect.width) + "x" + Math.round(vpRect.height) + " * " + dpr.toFixed(2);

    let dropped = 0;
    let totalFrames = 0;
    if (typeof videoEl.getVideoPlaybackQuality === "function") {
      const q = videoEl.getVideoPlaybackQuality();
      dropped = q ? (q.droppedVideoFrames || 0) : 0;
      totalFrames = q ? (q.totalVideoFrames || 0) : 0;
    } else {
      dropped = Number(videoEl.webkitDroppedFrameCount) || 0;
      totalFrames = Number(videoEl.webkitDecodedFrameCount) || 0;
    }
    const framesStr = dropped + " dropped of " + totalFrames;

    const curW = videoEl.videoWidth || 0;
    const curH = videoEl.videoHeight || 0;
    const srcVideo = probeData && probeData.video ? probeData.video : null;
    const fpsStr = srcVideo && srcVideo.fps ? "@" + srcVideo.fps : "";
    const curResStr = (curW > 0 && curH > 0) ? (curW + "x" + curH + fpsStr) : (srcVideo ? "Pending..." : "Audio Only");
    const optResStr = srcVideo && srcVideo.width > 0 ? (srcVideo.width + "x" + srcVideo.height + fpsStr) : curResStr;

    const volPct = Math.round((videoEl.muted ? 0 : videoEl.volume) * 100);
    const speedRate = Number(videoEl.playbackRate || 1).toFixed(2).replace(/\.00$/, "") + "x";
    const volStr = volPct + "% / 100%" + (videoEl.muted ? " (Muted)" : "") + " • " + speedRate;

    let videoCodecStr = "None";
    if (srcVideo) {
      const bitStr = srcVideo.is10Bit ? "10-bit" : "8-bit";
      const fmtPart = [srcVideo.pixFmt, bitStr].filter(Boolean).join(", ");
      const baseCodec = srcVideo.codec + (fmtPart ? " (" + fmtPart + ")" : "");
      videoCodecStr = (currentStrategy.modeKey === "transcode") ? (baseCodec + " -> h264") : baseCodec;
    }
    const audioTracks = (probeData && probeData.audioTracks) ? probeData.audioTracks : [];
    const activeAudio = audioTracks.find(t => t.audioIndex === selectedAudioIndex) || audioTracks[0];
    let audioCodecStr = selectedAudioIndex < 0 ? "Muted / Off" : "Unknown";
    if (selectedAudioIndex >= 0 && activeAudio) {
      const chStr = activeAudio.channelLayout || (activeAudio.channels ? activeAudio.channels + "ch" : "");
      const hzStr = activeAudio.sampleRate ? activeAudio.sampleRate + "Hz" : "";
      const srcAudio = activeAudio.codec + (chStr || hzStr ? " (" + [chStr, hzStr].filter(Boolean).join(", ") + ")" : "");
      audioCodecStr = isFfmpegMode ? (srcAudio + " -> aac (stereo)") : srcAudio;
    }

    const containerStr = (probeData && probeData.format ? probeData.format : "-") +
      (probeData && probeData.sizeBytes ? " • " + formatBytes(probeData.sizeBytes) : "");
    const modeStr = currentStrategy.modeLabel + " (" + currentStrategy.processWhere + ")";

    const netConn = navigator.connection || navigator.mozConnection || navigator.webkitConnection;
    const netHint = netConn && netConn.effectiveType ? " (" + netConn.effectiveType + (netConn.downlink ? ", ~" + netConn.downlink + " Mbps" : "") + ")" : "";
    const connSpeedStr = formatByteRate(smoothedBps) + netHint;

    const totalDecoded = (Number(videoEl.webkitVideoDecodedByteCount) || 0) + (Number(videoEl.webkitAudioDecodedByteCount) || 0);
    const netStates = ["EMPTY", "IDLE", "LOADING", "NO_SOURCE"];
    const netActivityStr = (totalDecoded > 0 ? formatBytes(totalDecoded) + " decoded" : formatByteRate(smoothedBps)) +
      " • " + (netStates[videoEl.networkState] || "UNKNOWN");

    const bufAhead = getBufferAheadSec();
    const readyStates = ["HAVE_NOTHING", "HAVE_METADATA", "HAVE_CURRENT_DATA", "HAVE_FUTURE_DATA", "HAVE_ENOUGH_DATA"];
    const readyLabel = readyStates[videoEl.readyState] || String(videoEl.readyState);
    const posStr = formatTime(getEffectiveCurrentTime()) + " / " + formatTime(getTotalDuration()) +
      " (Offset " + streamOffsetSec.toFixed(1) + "s)";
    const subLabel = selectSub && selectSub.selectedIndex >= 0 && selectSub.options[selectSub.selectedIndex]
      ? selectSub.options[selectSub.selectedIndex].textContent : "Off";

    return [
      { key: "File / ID", val: fileName + " • " + streamSessionId },
      { key: "Viewport / Frames", val: vpStr + " / " + framesStr },
      { key: "Current / Optimal", val: curResStr + " / " + optResStr },
      { key: "Volume / Speed", val: volStr },
      { key: "Codecs", val: videoCodecStr + " / " + audioCodecStr },
      { key: "Container / Size", val: containerStr },
      { key: "Stream Engine", val: modeStr },
      { key: "Connection Speed", val: connSpeedStr },
      { key: "Network Activity", val: netActivityStr },
      { key: "Buffer Health", val: bufAhead.toFixed(2) + " s", bufferSec: bufAhead },
      { key: "Position / State", val: posStr + " • " + readyLabel },
      { key: "Subtitles / Debug", val: subLabel + " • q=" + selectedQuality + " mode=" + currentStrategy.modeKey }
    ];
  }

  function renderStatsForNerds() {
    if (!statsRowsEl) return;
    const rows = getStatsRowsData();
    statsRowsEl.innerHTML = "";
    for (let i = 0; i < rows.length; i++) {
      const r = rows[i];
      const rowEl = document.createElement("div");
      rowEl.className = "stats-row";

      const kEl = document.createElement("div");
      kEl.className = "stats-key";
      kEl.textContent = r.key;
      rowEl.appendChild(kEl);

      const vEl = document.createElement("div");
      vEl.className = "stats-val";
      if (typeof r.bufferSec === "number") {
        const wrap = document.createElement("div");
        wrap.className = "stats-buf-wrap";
        const bar = document.createElement("div");
        bar.className = "stats-buf-bar";
        const fill = document.createElement("div");
        fill.className = "stats-buf-fill";
        const pct = Math.min(100, Math.max(0, (r.bufferSec / 30) * 100));
        fill.style.width = pct.toFixed(1) + "%";
        bar.appendChild(fill);
        const txt = document.createElement("span");
        txt.textContent = r.val;
        wrap.appendChild(bar);
        wrap.appendChild(txt);
        vEl.appendChild(wrap);
      } else {
        vEl.textContent = r.val;
      }
      rowEl.appendChild(vEl);
      statsRowsEl.appendChild(rowEl);
    }
  }

  function setStatsOpen(open) {
    if (!statsPanelEl || !btnStats) return;
    statsPanelEl.classList.toggle("hidden", !open);
    btnStats.classList.toggle("active", open);
    btnStats.setAttribute("aria-pressed", open ? "true" : "false");
    if (open) {
      renderStatsForNerds();
    }
  }

  function getParentFolder(p) {
    const idx = p.lastIndexOf("/");
    if (idx <= 0) return "/";
    return p.slice(0, idx + 1);
  }

  function encodePathSegments(p) {
    return p.split("/").map(encodeURIComponent).join("/");
  }

  function syncOverlayMetrics() {
    if (!bottomDockEl || !stageEl) return;
    const dockStyle = window.getComputedStyle(bottomDockEl);
    if (dockStyle.position === "absolute") {
      const h = Math.ceil(bottomDockEl.getBoundingClientRect().height || bottomDockEl.offsetHeight || 92);
      stageEl.style.setProperty("--overlay-bottom-h", h + "px");
    } else {
      stageEl.style.setProperty("--overlay-bottom-h", "0px");
    }
    if (statsPanelEl && !statsPanelEl.classList.contains("hidden")) {
      renderStatsForNerds();
    }
  }

  // Browser-local progress only; no background network polling or uploaded history.
  const RESUME_STORE = "ayushserver.resume.v1";
  let resumeIdentity = "";
  let resumeLastSave = 0;
  let resumeCompleted = false;
  function readResumeStore() {
    try {
      const rows = JSON.parse(localStorage.getItem(RESUME_STORE) || "{}");
      return rows && typeof rows === "object" && !Array.isArray(rows) ? rows : {};
    } catch (_) { return {}; }
  }
  function writeResumeStore(rows) {
    try {
      const cutoff = Date.now() - 90 * 24 * 60 * 60 * 1000;
      const kept = Object.entries(rows).filter(([k,v]) => /^[a-f0-9]{64}$/.test(k) &&
        v && Number.isFinite(v.at) && v.at > cutoff && Number.isFinite(v.seconds))
        .sort((a,b) => b[1].at - a[1].at).slice(0,100);
      localStorage.setItem(RESUME_STORE, JSON.stringify(Object.fromEntries(kept)));
    } catch (_) {}
  }
  function restoreResume(data) {
    resumeIdentity = typeof data.mediaIdentity === "string" && /^[a-f0-9]{64}$/.test(data.mediaIdentity) ? data.mediaIdentity : "";
    const entry = resumeIdentity && readResumeStore()[resumeIdentity];
    const dur = Number(data.duration) || 0;
    return entry && Number.isFinite(entry.seconds) && Number.isFinite(entry.at) &&
      Date.now()-entry.at < 90*24*60*60*1000 && entry.seconds >= 5 &&
      dur > 0 && entry.seconds < dur-8 ? entry.seconds : 0;
  }
  function saveResume(force) {
    if (!resumeIdentity || resumeCompleted || videoEl.error || videoEl.readyState < 1 || videoEl.seeking) return;
    const now = Date.now();
    if (!force && now-resumeLastSave < 5000) return;
    const seconds = getEffectiveCurrentTime();
    const duration = getTotalDuration();
    if (!Number.isFinite(seconds) || duration <= 0 || seconds < 5) return;
    resumeLastSave=now;
    const rows=readResumeStore();
    if (seconds >= duration-8) delete rows[resumeIdentity];
    else rows[resumeIdentity]={seconds,at:now};
    writeResumeStore(rows);
  }
  function finishResume() {
    resumeCompleted=true;
    if (!resumeIdentity) return;
    const rows=readResumeStore();
    delete rows[resumeIdentity];
    writeResumeStore(rows);
  }

  function getEffectiveCurrentTime() {
    const vTime = Number.isFinite(videoEl.currentTime) ? videoEl.currentTime : 0;
    return Math.max(0, (isFfmpegMode ? streamOffsetSec : 0) + vTime);
  }

  function getTotalDuration() {
    if (knownDurationSec > 0) return knownDurationSec;
    if (Number.isFinite(videoEl.duration) && videoEl.duration > 0) {
      return (isFfmpegMode ? streamOffsetSec : 0) + videoEl.duration;
    }
    return 0;
  }

  function showControlsTemporary() {
    stageEl.classList.remove("controls-hidden");
    clearTimeout(controlsTimer);
    if (!videoEl.paused) {
      controlsTimer = setTimeout(() => {
        stageEl.classList.add("controls-hidden");
      }, 4500);
    }
  }

  function hideControlsNow() {
    clearTimeout(controlsTimer);
    stageEl.classList.add("controls-hidden");
  }

  function showGestureToast(msg) {
    gestureIndicatorEl.textContent = msg;
    gestureIndicatorEl.classList.remove("hidden");
    clearTimeout(gestureTimer);
    gestureTimer = setTimeout(() => {
      gestureIndicatorEl.classList.add("hidden");
    }, 950);
  }

  function setBuffering(active, label) {
    if (active) {
      bufferingLabelEl.textContent = label || "Buffering...";
      bufferingSpinnerEl.classList.remove("hidden");
    } else {
      bufferingSpinnerEl.classList.add("hidden");
    }
  }

  function hideError() {
    errorOverlayEl.classList.add("hidden");
  }

  function showError(msg) {
    setBuffering(false);
    errorMessageEl.textContent = msg || "Playback error";
    errorOverlayEl.classList.remove("hidden");
  }

  function updatePlayButtons() {
    const paused = videoEl.paused;
    btnPlay.innerHTML = paused ? SVG_ICONS.play : SVG_ICONS.pause;
    btnPlayBig.innerHTML = paused ? SVG_ICONS.play : SVG_ICONS.pause;
    if (paused) {
      stageEl.classList.remove("controls-hidden");
      clearTimeout(controlsTimer);
    } else {
      showControlsTemporary();
    }
  }

  function updateMuteUi() {
    btnMute.innerHTML = (videoEl.muted || videoEl.volume === 0) ? SVG_ICONS.volMute : SVG_ICONS.volHigh;
  }

  function updateSeekUi() {
    const dur = getTotalDuration();
    const cur = getEffectiveCurrentTime();
    timeCurrentEl.textContent = formatTime(cur);
    timeDurationEl.textContent = formatTime(dur);
    if (!isDraggingSeek && dur > 0) {
      const pct = Math.min(100, Math.max(0, (cur / dur) * 100));
      seekFill.style.width = pct + "%";
      seekThumb.style.left = pct + "%";
      if (videoEl.buffered && videoEl.buffered.length > 0) {
        const bufEnd = (isFfmpegMode ? streamOffsetSec : 0) + videoEl.buffered.end(videoEl.buffered.length - 1);
        seekBuffer.style.width = Math.min(100, Math.max(pct, (bufEnd / dur) * 100)) + "%";
      } else {
        seekBuffer.style.width = "0%";
      }
    }
  }

  function renderSubtitlesAt(sec) {
    if (document.hidden) return;
    // Binary search prefix end times to include overlapping cues even after a seek.
    let lo = 0, hi = parsedSubCues.length;
    while (lo < hi) {
      const mid = (lo + hi) >>> 1;
      if (parsedSubCues[mid].maxEnd <= sec) lo = mid + 1;
      else hi = mid;
    }
    const active = [];
    for (let i = lo; i < parsedSubCues.length && parsedSubCues[i].start <= sec; i++) {
      if (parsedSubCues[i].end > sec) active.push(parsedSubCues[i].text);
    }
    const text = active.join("\n");
    if (lastSubtitle === text) return;
    lastSubtitle = text;
    subtitleOverlayEl.textContent = "";
    subtitleOverlayEl.classList.toggle("hidden", !text);
    if (text) {
      const span = document.createElement("span");
      span.className = "subtitle-cue";
      span.textContent = text;
      subtitleOverlayEl.appendChild(span);
    }
  }

  function parseVttTimestamp(str) {
    const clean = str.trim().replace(",", ".");
    const parts = clean.split(":");
    if (parts.length === 3) {
      return Number(parts[0]) * 3600 + Number(parts[1]) * 60 + Number(parts[2]);
    }
    if (parts.length === 2) {
      return Number(parts[0]) * 60 + Number(parts[1]);
    }
    return Number(clean) || 0;
  }

  function parseVttText(vtt) {
    const cues = [];
    const normalized = vtt.replace(/\r\n/g, "\n").replace(/\r/g, "\n");
    const blocks = normalized.split(/\n\n+/);
    for (let b = 0; b < blocks.length; b++) {
      const lines = blocks[b].split("\n").map(l => l.trimEnd()).filter(Boolean);
      if (!lines.length) continue;
      let arrowIdx = lines.findIndex(l => l.includes("-->"));
      if (arrowIdx < 0) continue;
      const times = lines[arrowIdx].split("-->");
      if (times.length < 2) continue;
      const start = parseVttTimestamp(times[0]);
      const end = parseVttTimestamp(times[1].trim().split(/\s+/)[0]);
      const rawText = lines.slice(arrowIdx + 1).join("\n").replace(/<[^>]+>/g, "");
      if (rawText.trim() && isFinite(start) && isFinite(end)) {
        cues.push({ start, end, text: rawText.trim() });
      }
    }
    cues.sort((a,b) => a.start - b.start);
    let endMax = 0;
    for (const cue of cues) cue.maxEnd = endMax = Math.max(endMax, cue.end);
    return cues;
  }

  async function loadSelectedSubtitle() {
    if (subtitleRequest) subtitleRequest.abort();
    const controller = subtitleRequest = new AbortController();
    const val = selectSub.value;
    parsedSubCues = [];
    renderSubtitlesAt(getEffectiveCurrentTime());
    if (!val || val === "off") return;

    try {
      let url;
      if (val.startsWith("ext:")) {
        const extPath = val.slice(4);
        url = "/api/shttps-media/subtitle?extPath=" + encodeURIComponent(extPath);
      } else {
        url = "/api/shttps-media/subtitle?path=" + encodeURIComponent(mediaPath) + "&sub=" + encodeURIComponent(val);
      }
      const res = await fetch(url, {signal:controller.signal});
      if (!res.ok) throw new Error("HTTP " + res.status);
      const text = await res.text();
      if (controller.signal.aborted) return;
      parsedSubCues = parseVttText(text);
      renderSubtitlesAt(getEffectiveCurrentTime());
      showGestureToast("Subtitles ready (" + parsedSubCues.length + " lines)");
    } catch (_e) {
      if (!controller.signal.aborted) showGestureToast("Subtitle unavailable");
    }
  }

  function nativeCandidate(data) {
    if (data.canDirectPlay) return true;
    const v = data.video;
    if (!v) return false;
    const audio = (data.audioTracks || []).find(t => t.isDefault) || (data.audioTracks || [])[0];
    if (audio && (audio.channels > 2 || !["aac","mp3","opus","vorbis","flac"].includes(audio.codec))) return false;
    const types = {
      h264: v.is10Bit ? [] : ['video/mp4; codecs="avc1.42E01E"'],
      hevc: ['video/mp4; codecs="hvc1.1.6.L93.B0"', 'video/mp4; codecs="hev1.1.6.L93.B0"'],
      vp8: ['video/webm; codecs="vp8"'],
      vp9: ['video/webm; codecs="vp9"'],
      av1: ['video/mp4; codecs="av01.0.08M.08"', 'video/webm; codecs="av01.0.08M.08"']
    };
    // A codec hint does not guarantee container support. The error handler advances once per tier.
    return (types[v.codec] || []).some(type => !!videoEl.canPlayType(type));
  }

  function decideStreamStrategy() {
    const q = selectedQuality;
    const data = probeData;
    const direct = { ffmpeg:false, modeKey:"direct", shortTag:"Direct",
      modeLabel:"Direct Raw", processWhere:"Original file • browser decoding" };
    if (q === "direct" || !data || !data.toolsAvailable) return direct;

    const tracks = data.audioTracks || [];
    const defaultIdx = Math.max(0, tracks.findIndex(t => t.isDefault));
    const alt = selectedAudioIndex >= 0 && selectedAudioIndex !== defaultIdx;
    const saver = q === "saver";
    const auto = q === "auto";
    const height = data.video && data.video.height;
    const size = parseInt(q,10);
    const sameSize = size && height && height <= size && data.canRemuxVideoCopy;
    const smart = auto || saver || sameSize;
    if (!forcedConversion && !autoForcedTier && smart && !alt && (nativeCandidate(data) || saver)) {
      return {...direct, shortTag:saver ? "Saver:Raw" : "Direct", modeLabel:saver ? "Battery Saver • Direct" : "Direct Raw"};
    }
    if (!forcedConversion && autoForcedTier !== "convert" && (smart || q === "remux") && data.canRemuxVideoCopy) {
      return {ffmpeg:true,modeKey:"remux",quality:"remux",shortTag:"Remux",
        modeLabel:"Original video • Remux",processWhere:"Video copy • AAC audio"};
    }
    if (saver || q === "remux") return {...direct, blocked:alt || q === "remux"};
    if (!data.video && tracks.length) {
      return {ffmpeg:true,modeKey:"audio",quality:"auto",shortTag:"AAC",modeLabel:"Audio conversion",processWhere:"AAC stereo"};
    }
    const quality = size ? q : "720p";
    const hw = !hardwareFailed && (data.hardwareTiers || []).includes(quality);
    const tag = (hw ? "MediaCodec" : "CPU") + " ≤ " + quality;
    return {ffmpeg:true,modeKey:"transcode",quality,hw,shortTag:tag,modeLabel:"H.264 • " + tag,
      processWhere:hw ? "Android MediaCodec requested" : "Software video encoding"};
  }

  function updateRuntimeModeUi(strategy) {
    currentStrategy = strategy;
    modeChipEl.textContent = strategy.modeLabel;
    renderSpeedHud(smoothedBps);

    if (lastAnnouncedMode && lastAnnouncedMode !== strategy.modeLabel) {
      lastSwitchNote = lastAnnouncedMode + " \u2192 " + strategy.modeLabel;
      showGestureToast("Mode: " + strategy.modeLabel);
      modeChipEl.classList.add("mode-changed");
      clearTimeout(modeFlashTimer);
      modeFlashTimer = setTimeout(() => {
        modeChipEl.classList.remove("mode-changed");
      }, 2200);
    }
    lastAnnouncedMode = strategy.modeLabel;

    if (runtimeModeNoteEl) {
      runtimeModeNoteEl.textContent =
        "Active: " + strategy.modeLabel +
        "  \u2022  Process: " + strategy.processWhere +
        (lastSwitchNote ? ("  \u2022  Last Switch: " + lastSwitchNote) : "");
    }
  }

  function startPlaybackAt(startSec, autoplay) {
    hideError();
    const strategy = decideStreamStrategy();
    if (strategy.blocked) {
      videoEl.pause();
      videoEl.removeAttribute("src");
      videoEl.removeAttribute("data-src");
      videoEl.load();
      showError("Video copy is unavailable for this selection. Choose Direct Raw for the original or Auto to allow conversion.");
      return;
    }
    isFfmpegMode = strategy.ffmpeg;
    updateRuntimeModeUi(strategy);
    seenResourceBytes.clear();
    resetSpeedTracker();

    const effQuality = strategy.quality;
    const rate = parseFloat(selectSpeed.value) || 1;
    const prevPaused = videoEl.paused;

    if (!isFfmpegMode) {
      streamOffsetSec = 0;
      const targetUrl = (probeData && probeData.rawUrl) || ("/api/file/download?path=" + encodeURIComponent(mediaPath));
      if (videoEl.error || videoEl.getAttribute("data-src") !== targetUrl) {
        setBuffering(true, "Loading media...");
        videoEl.setAttribute("data-src", targetUrl);
        videoEl.src = targetUrl;
      }
      if (startSec > 0) {
        if (videoEl.readyState >= 1) {
          videoEl.currentTime = startSec;
        } else {
          videoEl.addEventListener("loadedmetadata", function onMeta() {
            videoEl.removeEventListener("loadedmetadata", onMeta);
            videoEl.currentTime = startSec;
          });
        }
      }
    } else {
      const clampedStart = Math.max(0, startSec || 0);
      streamOffsetSec = clampedStart;
      const streamUrl =
        "/api/shttps-media/stream?path=" + encodeURIComponent(mediaPath) +
        "&audio=" + encodeURIComponent(String(selectedAudioIndex)) +
        "&start=" + clampedStart.toFixed(2) +
        "&quality=" + encodeURIComponent(effQuality) +
        (strategy.hw ? "&hw=1" : "") +
        (strategy.modeKey === "remux" ? "&copyOnly=1" : "") +
        "&sid=" + encodeURIComponent(streamSessionId) +
        "&_t=" + Date.now();
      setBuffering(true, clampedStart > 0 ? ("Seeking to " + formatTime(clampedStart) + "...") : "Starting FFmpeg stream...");
      videoEl.setAttribute("data-src", streamUrl);
      videoEl.src = streamUrl;
    }

    videoEl.playbackRate = rate;
    if (autoplay || !prevPaused) {
      const p = videoEl.play();
      if (p && typeof p.catch === "function") {
        p.catch(() => {});
      }
    }
    updateSeekUi();
    syncOverlayMetrics();
  }

  function seekTo(targetSec) {
    const dur = getTotalDuration();
    const clamped = dur > 0 ? Math.min(Math.max(0, targetSec), Math.max(0, dur - 0.5)) : Math.max(0, targetSec);

    if (!isFfmpegMode) {
      videoEl.currentTime = clamped;
      updateSeekUi();
      renderSubtitlesAt(clamped);
      return;
    }

    if (videoEl.buffered && videoEl.buffered.length > 0) {
      const relTarget = clamped - streamOffsetSec;
      const bufStart = videoEl.buffered.start(0);
      const bufEnd = videoEl.buffered.end(videoEl.buffered.length - 1);
      if (relTarget >= bufStart && relTarget <= bufEnd - 0.2) {
        videoEl.currentTime = relTarget;
        updateSeekUi();
        renderSubtitlesAt(clamped);
        return;
      }
    }

    startPlaybackAt(clamped, true);
  }

  function populateTracks(data) {
    const aTracks = data.audioTracks || [];
    const sTracks = data.subtitleTracks || [];
    const extSubs = data.externalSubtitles || [];

    selectAudio.innerHTML = "";
    if (!aTracks.length) {
      const opt = document.createElement("option");
      opt.value = "-1";
      opt.textContent = "Audio: None";
      selectAudio.appendChild(opt);
      selectedAudioIndex = -1;
    } else {
      let defIdx = aTracks.findIndex(t => t.isDefault);
      if (defIdx < 0) defIdx = 0;
      selectedAudioIndex = defIdx;

      aTracks.forEach((t, idx) => {
        const opt = document.createElement("option");
        opt.value = String(t.audioIndex);
        const lang = (t.language || "und").toUpperCase();
        const ch = t.channels === 6 ? "5.1" : (t.channels === 2 ? "2.0" : (t.channels + "ch"));
        const titlePart = t.title ? (" · " + t.title) : "";
        opt.textContent = "Audio #" + (idx + 1) + ": " + lang + titlePart + " (" + (t.codec || "").toUpperCase() + " " + ch + ")";
        if (idx === defIdx) opt.selected = true;
        selectAudio.appendChild(opt);
      });

      const muteOpt = document.createElement("option");
      muteOpt.value = "-1";
      muteOpt.textContent = "Mute Audio Track";
      selectAudio.appendChild(muteOpt);
    }

    selectSub.innerHTML = "";
    const offOpt = document.createElement("option");
    offOpt.value = "off";
    offOpt.textContent = "Subtitles: Off";
    selectSub.appendChild(offOpt);

    sTracks.forEach((s, idx) => {
      const opt = document.createElement("option");
      const lang = (s.language || "und").toUpperCase();
      const titlePart = s.title ? (" · " + s.title) : "";
      if (s.isTextBased) {
        opt.value = String(s.subIndex);
        opt.textContent = "Sub #" + (idx + 1) + ": " + lang + titlePart + " (" + s.codec.toUpperCase() + ")";
      } else {
        opt.value = "bitmap_unsupported";
        opt.disabled = true;
        opt.textContent = "Sub #" + (idx + 1) + ": " + lang + " (" + s.codec.toUpperCase() + " bitmap)";
      }
      selectSub.appendChild(opt);
    });

    extSubs.forEach(es => {
      const opt = document.createElement("option");
      opt.value = "ext:" + es.extPath;
      opt.textContent = "Ext Sub: " + es.name + " (" + es.codec + ")";
      selectSub.appendChild(opt);
    });
  }

  function renderProbeInfo(data) {
    const title = data.fileName || mediaPath.split("/").pop() || "Media";
    mediaTitleEl.textContent = title;
    fsTitleEl.textContent = title;
    btnRaw.href = data.rawUrl || ("/api/file/download?path=" + encodeURIComponent(mediaPath));
    btnDownload.href = data.downloadUrl || ("/api/file/download?path=" + encodeURIComponent(mediaPath) + "&download=true");
    btnErrorDownload.href = btnDownload.href;

    const badges = [];
    if (data.format) badges.push(data.format.toUpperCase());
    if (data.sizeBytes) badges.push(formatBytes(data.sizeBytes));
    if (data.video && data.video.width) {
      badges.push(data.video.width + "x" + data.video.height + (data.video.fps ? " @ " + data.video.fps + "fps" : ""));
      badges.push((data.video.codec || "").toUpperCase());
    } else {
      badges.push("Audio Only");
    }
    const aCount = (data.audioTracks || []).length;
    const sCount = (data.subtitleTracks || []).length + (data.externalSubtitles || []).length;
    badges.push(aCount + " Audio • " + sCount + " Sub");

    mediaBadgesEl.innerHTML = "";
    badges.forEach(b => {
      const s = document.createElement("span");
      s.className = "badge-pill";
      s.textContent = b;
      mediaBadgesEl.appendChild(s);
    });

    const isAudioOnly = !data.video;
    if (isAudioOnly) {
      audioArtworkEl.classList.remove("hidden");
      audioArtworkTitleEl.textContent = data.fileName || "Audio";
      const a0 = (data.audioTracks || [])[0];
      audioArtworkMetaEl.textContent = a0
        ? ((a0.codec || "").toUpperCase() + " • " + (a0.sampleRate || "") + "Hz • " + a0.channels + "ch")
        : "Audio Stream";
    } else {
      audioArtworkEl.classList.add("hidden");
    }

    const vDesc = data.video
      ? ((data.video.codec || "").toUpperCase() + " (" + data.video.width + "x" + data.video.height + (data.video.pixFmt ? ", " + data.video.pixFmt : "") + ")")
      : "None (Audio-only)";
    const aDesc = (data.audioTracks || []).length
      ? data.audioTracks.map((t, i) => "#" + (i + 1) + " " + (t.language || "und").toUpperCase() + " " + (t.codec || "").toUpperCase() + " (" + t.channels + "ch)").join(" | ")
      : "None";
    infoSummaryEl.textContent =
      "Duration: " + formatTime(data.duration || 0) +
      "  •  Video: " + vDesc +
      "  •  Audio Tracks: " + aDesc;

    if (data.warning || data.probeError) {
      infoWarningEl.textContent = data.warning || data.probeError;
      infoWarningEl.classList.remove("hidden");
    } else {
      infoWarningEl.classList.add("hidden");
    }
    syncOverlayMetrics();
  }

  async function loadSiblingNavList() {
    const folder = getParentFolder(mediaPath);
    try {
      const query = new URLSearchParams({ path: folder, sort: "default", "sort-reversed": "false", search: "" });
      const res = await fetch("/api/file/list?" + query.toString());
      if (!res.ok) throw new Error("List failed");
      const list = await res.json();
      folderItems = (list || []).filter(item => {
        if (item.directory) return false;
        const ext = (item.name || "").split(".").pop().toLowerCase();
        return MEDIA_VIDEO_EXTS.has(ext) || MEDIA_AUDIO_EXTS.has(ext);
      }).map(item => {
        const full = folder + (item.relativePath || "") + item.name;
        return { name: item.name, path: full };
      });

      currentFolderIndex = folderItems.findIndex(x => x.path === mediaPath);
      btnPrev.disabled = currentFolderIndex <= 0;
      btnNext.disabled = currentFolderIndex < 0 || currentFolderIndex >= folderItems.length - 1;
    } catch (_e) {
      btnPrev.disabled = true;
      btnNext.disabled = true;
    }
  }

  function isFullscreenActive() {
    return Boolean(
      document.fullscreenElement ||
      document.webkitFullscreenElement ||
      stageEl.classList.contains("is-fullscreen")
    );
  }

  async function enterLandscapeFullscreen() {
    const nativeFs = Boolean(document.fullscreenElement || document.webkitFullscreenElement);
    try {
      if (nativeFs || stageEl.classList.contains("is-fullscreen")) {
        stageEl.classList.remove("is-fullscreen");
        if (document.exitFullscreen && document.fullscreenElement) {
          await document.exitFullscreen();
        } else if (document.webkitExitFullscreen && document.webkitFullscreenElement) {
          document.webkitExitFullscreen();
        }
        try {
          if (screen.orientation && screen.orientation.unlock) {
            screen.orientation.unlock();
          }
        } catch (_e) {}
        handleFullscreenChange();
        return;
      }

      if (stageEl.requestFullscreen) {
        await stageEl.requestFullscreen();
      } else if (stageEl.webkitRequestFullscreen) {
        stageEl.webkitRequestFullscreen();
      } else {
        stageEl.classList.add("is-fullscreen");
      }

      try {
        if (screen.orientation && screen.orientation.lock) {
          await screen.orientation.lock("landscape");
        }
      } catch (_e) {}
      handleFullscreenChange();
    } catch (_e) {
      stageEl.classList.toggle("is-fullscreen");
      handleFullscreenChange();
    }
  }

  function handleFullscreenChange() {
    const fsActive = Boolean(document.fullscreenElement || document.webkitFullscreenElement);
    if (fsActive) {
      stageEl.classList.add("is-fullscreen");
    } else if (!document.fullscreenElement && !document.webkitFullscreenElement) {
      stageEl.classList.remove("is-fullscreen");
      try {
        if (screen.orientation && screen.orientation.unlock) {
          screen.orientation.unlock();
        }
      } catch (_e) {}
    }
    const active = isFullscreenActive();
    btnFs.innerHTML = active ? SVG_ICONS.fsExit : SVG_ICONS.fsEnter;
    btnFs.title = active ? "Exit Fullscreen" : "Landscape Fullscreen";
    requestAnimationFrame(syncOverlayMetrics);
  }

  async function init() {
    syncOverlayMetrics();
    if (!mediaPath) {
      mediaTitleEl.textContent = "No file specified";
      fsTitleEl.textContent = "No file specified";
      showError("Open a video or audio file from the SHTTPS file browser.");
      return;
    }

    btnRaw.href = "/api/file/download?path=" + encodeURIComponent(mediaPath);
    btnDownload.href = btnErrorDownload.href = btnRaw.href + "&download=true";
    const fallbackName = mediaPath.split("/").pop() || "Media";
    mediaTitleEl.textContent = fallbackName;
    fsTitleEl.textContent = fallbackName;

    btnBack.addEventListener("click", () => {
      const parent = getParentFolder(mediaPath);
      window.location.href = encodePathSegments(parent);
    });

    try {
      const res = await fetch("/api/shttps-media/probe?path=" + encodeURIComponent(mediaPath));
      if (!res.ok) throw new Error("Probe HTTP " + res.status);
      probeData = await res.json();
      knownDurationSec = probeData.duration || 0;
      renderProbeInfo(probeData);
      populateTracks(probeData);
      const resumeAt = restoreResume(probeData);
      startPlaybackAt(resumeAt, true);
      if (resumeAt > 0) showGestureToast("Resumed at " + formatTime(resumeAt));
    } catch (e) {
      mediaTitleEl.textContent = fallbackName;
      fsTitleEl.textContent = fallbackName;
      infoSummaryEl.textContent = "Could not probe metadata (" + e.message + "). Trying fallback direct playback.";
      selectQuality.value = "direct";
      selectedQuality = "direct";
      startPlaybackAt(0, true);
    }

    loadSiblingNavList();
  }

  function togglePlay() {
    if (videoEl.paused) {
      videoEl.play().catch(() => {});
    } else {
      videoEl.pause();
    }
  }

  btnPlay.addEventListener("click", togglePlay);
  btnPlayBig.addEventListener("click", togglePlay);
  btnRew.addEventListener("click", () => {
    const cur = getEffectiveCurrentTime();
    seekTo(cur - 10);
    showGestureToast("-10s");
  });
  btnFwd.addEventListener("click", () => {
    const cur = getEffectiveCurrentTime();
    seekTo(cur + 10);
    showGestureToast("+10s");
  });

  btnPrev.addEventListener("click", () => {
    if (currentFolderIndex > 0) {
      window.location.href = "/shttps-static-public/player/index.html?path=" + encodeURIComponent(folderItems[currentFolderIndex - 1].path);
    }
  });
  btnNext.addEventListener("click", () => {
    if (currentFolderIndex >= 0 && currentFolderIndex < folderItems.length - 1) {
      window.location.href = "/shttps-static-public/player/index.html?path=" + encodeURIComponent(folderItems[currentFolderIndex + 1].path);
    }
  });

  btnMute.addEventListener("click", () => {
    videoEl.muted = !videoEl.muted;
    updateMuteUi();
  });

  volSlider.addEventListener("input", () => {
    videoEl.volume = parseFloat(volSlider.value);
    videoEl.muted = videoEl.volume === 0;
    updateMuteUi();
  });

  selectAudio.addEventListener("change", () => {
    const next = parseInt(selectAudio.value, 10);
    const defaultIdx = Math.max(0, ((probeData && probeData.audioTracks) || []).findIndex(t => t.isDefault));
    if (next < 0 && !isFfmpegMode) {
      mutedByTrack = true;
      videoEl.muted = true;
      selectedAudioIndex = -1;
      updateMuteUi();
      return;
    }
    if (mutedByTrack) { videoEl.muted = false; mutedByTrack = false; updateMuteUi(); }
    if (selectedQuality === "direct" && next !== defaultIdx) {
      selectAudio.value = String(defaultIdx);
      selectedAudioIndex = defaultIdx;
      showGestureToast("Choose Auto for alternate audio. Raw keeps the original file.");
      return;
    }
    selectedAudioIndex = next;
    autoForcedTier = null;
    const cur = getEffectiveCurrentTime();
    showGestureToast("Switching audio track...");
    startPlaybackAt(cur, true);
  });

  selectSub.addEventListener("change", () => {
    loadSelectedSubtitle();
  });

  selectQuality.addEventListener("change", () => {
    selectedQuality = selectQuality.value;
    forcedConversion = false;
    if (selectedQuality === "direct" && probeData && (probeData.audioTracks || []).length) {
      if (mutedByTrack) { mutedByTrack = false; videoEl.muted = false; updateMuteUi(); }
      selectedAudioIndex = Math.max(0,probeData.audioTracks.findIndex(t => t.isDefault));
      selectAudio.value = String(selectedAudioIndex);
    }
    autoForcedTier = null;
    const cur = getEffectiveCurrentTime();
    startPlaybackAt(cur, true);
  });

  selectSpeed.addEventListener("change", () => {
    const r = parseFloat(selectSpeed.value) || 1;
    videoEl.playbackRate = r;
    showGestureToast(r + "x Speed");
  });

  btnFit.addEventListener("click", () => {
    fitModeIdx = (fitModeIdx + 1) % fitModes.length;
    const mode = fitModes[fitModeIdx];
    videoEl.style.objectFit = mode;
    btnFit.textContent = mode.charAt(0).toUpperCase() + mode.slice(1);
    showGestureToast("Aspect: " + btnFit.textContent);
  });

  if (btnStats) {
    btnStats.addEventListener("click", () => {
      const willOpen = statsPanelEl.classList.contains("hidden");
      setStatsOpen(willOpen);
      showGestureToast(willOpen ? "Stats for Nerds: ON" : "Stats for Nerds: OFF");
    });
  }

  if (btnStatsClose) {
    btnStatsClose.addEventListener("click", () => setStatsOpen(false));
  }

  if (btnStatsCopy) {
    btnStatsCopy.addEventListener("click", async () => {
      const text = getStatsRowsData().map(r => r.key + ": " + r.val).join("\n");
      try {
        if (navigator.clipboard && window.isSecureContext) {
          await navigator.clipboard.writeText(text);
        } else {
          const ta = document.createElement("textarea");
          ta.value = text;
          ta.style.position = "fixed";
          ta.style.left = "-9999px";
          ta.style.opacity = "0";
          const host = document.fullscreenElement || document.body;
          host.appendChild(ta);
          ta.focus({ preventScroll: true });
          ta.select();
          document.execCommand("copy");
          host.removeChild(ta);
        }
        showGestureToast("Stats copied");
      } catch (_e) {
        showGestureToast("Copy failed");
      }
    });
  }

  if (btnRefresh) {
    btnRefresh.addEventListener("click", () => {
      if (!mediaPath) return;
      const wasErrorVisible = !errorOverlayEl.classList.contains("hidden");
      hideError();
      resetSpeedTracker();
      showGestureToast("Refreshing...");
      videoEl.removeAttribute("data-src");
      if (!probeData) {
        init();
        return;
      }
      const resumeAt = getEffectiveCurrentTime();
      const shouldPlay = !videoEl.paused || wasErrorVisible;
      startPlaybackAt(resumeAt, shouldPlay);
    });
  }

  btnPip.addEventListener("click", async () => {
    try {
      if (document.pictureInPictureElement) {
        await document.exitPictureInPicture();
      } else if (document.pictureInPictureEnabled && videoEl.requestPictureInPicture) {
        await videoEl.requestPictureInPicture();
      }
    } catch (_e) {
      showGestureToast("PiP unavailable");
    }
  });

  btnFs.addEventListener("click", enterLandscapeFullscreen);
  btnFsExit.addEventListener("click", enterLandscapeFullscreen);
  document.addEventListener("fullscreenchange", handleFullscreenChange);
  document.addEventListener("webkitfullscreenchange", handleFullscreenChange);

  btnRetryTranscode.addEventListener("click", () => {
    forcedConversion = true;
    autoForcedTier = null;
    selectedQuality = "720p";
    selectQuality.value = "720p";
    startPlaybackAt(getEffectiveCurrentTime(), true);
  });

  btnTryDirect.addEventListener("click", () => {
    videoEl.removeAttribute("data-src");
    selectQuality.value = "direct";
    selectQuality.dispatchEvent(new Event("change"));
  });

  function computeSeekTimeFromPointer(clientX) {
    const rect = seekTrack.getBoundingClientRect();
    const ratio = rect.width > 0 ? Math.min(1, Math.max(0, (clientX - rect.left) / rect.width)) : 0;
    return ratio * getTotalDuration();
  }

  seekTrack.addEventListener("pointerdown", (e) => {
    if (!getTotalDuration()) return;
    isDraggingSeek = true;
    seekTrack.setPointerCapture(e.pointerId);
    const t = computeSeekTimeFromPointer(e.clientX);
    const pct = (t / getTotalDuration()) * 100;
    seekFill.style.width = pct + "%";
    seekThumb.style.left = pct + "%";
    seekTooltip.style.left = pct + "%";
    seekTooltip.textContent = formatTime(t);
    seekTooltip.classList.remove("hidden");
  });

  seekTrack.addEventListener("pointermove", (e) => {
    if (!isDraggingSeek || !getTotalDuration()) return;
    const t = computeSeekTimeFromPointer(e.clientX);
    const pct = (t / getTotalDuration()) * 100;
    seekFill.style.width = pct + "%";
    seekThumb.style.left = pct + "%";
    seekTooltip.style.left = pct + "%";
    seekTooltip.textContent = formatTime(t);
  });

  function finishSeek(e) {
    if (!isDraggingSeek) return;
    isDraggingSeek = false;
    seekTooltip.classList.add("hidden");
    const t = computeSeekTimeFromPointer(e.clientX);
    seekTo(t);
  }
  seekTrack.addEventListener("pointerup", finishSeek);
  seekTrack.addEventListener("pointercancel", () => {
    isDraggingSeek = false;
    seekTooltip.classList.add("hidden");
  });

  // Tap & Double-Tap handling inside video viewport (no tap-and-hold 2x speed)
  let singleTapTimer = null;
  let lastTapTime = 0;
  let lastTapX = 0;
  let controlsVisibleAtFirstTap = false;

  stageEl.addEventListener("pointerdown", (e) => {
    if (e.pointerType !== "mouse") {
      lastTouchMs = Date.now();
    }
  });

  viewportEl.addEventListener("pointerup", (e) => {
    if (e.target.closest(".center-controls, .fs-topbar, .error-overlay, .stats-panel")) {
      return;
    }
    if (e.pointerType !== "mouse") {
      lastTouchMs = Date.now();
    }

    const now = Date.now();
    const rect = viewportEl.getBoundingClientRect();
    const relX = e.clientX - rect.left;
    const isDoubleTap = now - lastTapTime < 280 && Math.abs(e.clientX - lastTapX) < 120;

    if (isDoubleTap) {
      clearTimeout(singleTapTimer);
      singleTapTimer = null;
      lastTapTime = 0;

      // Double-tapping while controls are visible, or in the center, hides all player buttons cleanly.
      // Double-tapping left/right edges while buttons are hidden still performs quiet -10s/+10s seek.
      if (controlsVisibleAtFirstTap || (relX >= rect.width * 0.28 && relX <= rect.width * 0.72)) {
        hideControlsNow();
      } else if (relX < rect.width * 0.28) {
        seekTo(getEffectiveCurrentTime() - 10);
        showGestureToast("-10s");
      } else {
        seekTo(getEffectiveCurrentTime() + 10);
        showGestureToast("+10s");
      }
      return;
    }

    lastTapTime = now;
    lastTapX = e.clientX;
    controlsVisibleAtFirstTap = !stageEl.classList.contains("controls-hidden");

    clearTimeout(singleTapTimer);
    singleTapTimer = setTimeout(() => {
      singleTapTimer = null;
      if (stageEl.classList.contains("controls-hidden")) {
        showControlsTemporary();
      } else {
        hideControlsNow();
      }
    }, 230);
  });

  stageEl.addEventListener("mousemove", () => {
    if (Date.now() - lastTouchMs < 750) return;
    showControlsTemporary();
  });
  bottomDockEl.addEventListener("pointerdown", showControlsTemporary);

  function forceCompositorRepaint() {
    videoEl.style.opacity = "0.999";
    requestAnimationFrame(() => {
      videoEl.style.opacity = "";
    });
  }

  function snapshotPlaybackForBackground() {
    if (!mediaPath) return;
    wasBackgrounded = true;
    hiddenAtMs = Date.now();
    resumeTimeSec = getEffectiveCurrentTime();
    resumeWasPlaying = !videoEl.paused && !videoEl.ended;
  }

  function recoverFromBackground() {
    if (!wasBackgrounded || !mediaPath) return;

    wasBackgrounded = false;

    clearTimeout(bgRecoveryTimer);
    clearTimeout(stallWatchTimer);

    handleFullscreenChange();
    forceCompositorRepaint();

    bgRecoveryTimer = setTimeout(() => {
      if (!mediaPath || document.visibilityState === "hidden") return;

      const targetSec = getEffectiveCurrentTime() || resumeTimeSec;
      const hasVideo = probeData ? Boolean(probeData.video) : true;
      const surfaceLost =
        Boolean(videoEl.error) ||
        videoEl.networkState === 3 ||
        videoEl.readyState < 2 ||
        (hasVideo && videoEl.videoWidth === 0);

      if (surfaceLost && resumeWasPlaying) {
        if (!isFfmpegMode) videoEl.removeAttribute("data-src");
        startPlaybackAt(targetSec, resumeWasPlaying);
        return;
      }

      renderSubtitlesAt(targetSec);
      if (!resumeWasPlaying) return;

      if (videoEl.paused) {
        videoEl.play().catch(() => {});

      }

      if (resumeWasPlaying) {
        const timeBefore = videoEl.currentTime;
        stallWatchTimer = setTimeout(() => {
          if (
            document.visibilityState === "visible" &&
            !videoEl.paused &&
            Math.abs(videoEl.currentTime - timeBefore) < 0.05 &&
            videoEl.readyState < 3
          ) {
            startPlaybackAt(targetSec, true);
          }
        }, 1500);
      }
    }, 160);
  }

  document.addEventListener("visibilitychange", () => {
    if (document.visibilityState === "hidden") {
      snapshotPlaybackForBackground();
    } else if (document.visibilityState === "visible") {
      recoverFromBackground();
    }
  });
  window.addEventListener("pagehide", snapshotPlaybackForBackground);
  window.addEventListener("pageshow", () => {
    if (wasBackgrounded) recoverFromBackground();
  });
  window.addEventListener("focus", () => {
    if (wasBackgrounded && document.visibilityState === "visible") {
      recoverFromBackground();
    }
  });

  setInterval(sampleTransferSpeed, 1000);

  window.addEventListener("resize", () => requestAnimationFrame(syncOverlayMetrics));
  window.addEventListener("orientationchange", () => setTimeout(syncOverlayMetrics, 120));
  if (typeof ResizeObserver === "function") {
    const ro = new ResizeObserver(() => syncOverlayMetrics());
    ro.observe(bottomDockEl);
  }

  stageEl.addEventListener("keydown", (e) => {
    if (e.code === "Space" || e.key === "k") {
      e.preventDefault();
      togglePlay();
    } else if (e.code === "ArrowLeft") {
      e.preventDefault();
      seekTo(getEffectiveCurrentTime() - 10);
      showGestureToast("-10s");
    } else if (e.code === "ArrowRight") {
      e.preventDefault();
      seekTo(getEffectiveCurrentTime() + 10);
      showGestureToast("+10s");
    } else if (e.key === "f" || e.key === "F") {
      e.preventDefault();
      enterLandscapeFullscreen();
    } else if (e.key === "Escape" && stageEl.classList.contains("is-fullscreen") && !document.fullscreenElement) {
      enterLandscapeFullscreen();
    } else if (e.key === "m" || e.key === "M") {
      e.preventDefault();
      btnMute.click();
    } else if (e.key === "i" || e.key === "I") {
      e.preventDefault();
      if (btnStats) btnStats.click();
    }
  });

  videoEl.addEventListener("play", () => { if (videoEl.currentTime < 2) resumeCompleted=false; updatePlayButtons(); });
  videoEl.addEventListener("pause", () => { updatePlayButtons(); saveResume(true); });
  videoEl.addEventListener("waiting", () => setBuffering(true, "Buffering stream..."));
  videoEl.addEventListener("playing", () => setBuffering(false));
  videoEl.addEventListener("canplay", () => setBuffering(false));
  videoEl.addEventListener("loadedmetadata", () => {
    updateSeekUi();
    syncOverlayMetrics();
  });
  videoEl.addEventListener("loadeddata", () => {
    forceCompositorRepaint();
    setBuffering(false);
  });
  videoEl.addEventListener("seeked", () => {
    forceCompositorRepaint();
    setBuffering(false);
  });
  videoEl.addEventListener("timeupdate", () => {
    updateSeekUi();
    renderSubtitlesAt(getEffectiveCurrentTime());
    saveResume(false);
  });
  videoEl.addEventListener("ended", () => {
    finishResume();
    updatePlayButtons();
    if (currentFolderIndex >= 0 && currentFolderIndex < folderItems.length - 1) {
      btnNext.click();
    }
  });
  videoEl.addEventListener("error", () => {
    const code = videoEl.error ? videoEl.error.code : 0;
    if (code === 1) return;
    const resume = getEffectiveCurrentTime();
    if (currentStrategy.hw && !hardwareFailed) {
      hardwareFailed = true;
      startPlaybackAt(resume, true);
      return;
    }
    if (selectedQuality !== "direct" && probeData && probeData.toolsAvailable && !forcedConversion) {
      if (!isFfmpegMode && probeData.canRemuxVideoCopy && !autoForcedTier) {
        autoForcedTier = "remux";
        startPlaybackAt(resume, true);
        return;
      }
      if (selectedQuality !== "saver" && selectedQuality !== "remux" &&
          ["direct","remux"].includes(currentStrategy.modeKey) && autoForcedTier !== "convert") {
        autoForcedTier = "convert";
        startPlaybackAt(resume, true);
        return;
      }
    }
    showError("Browser video error (code " + code + "). Try Force Transcode or Play Direct Raw.");
  });

  window.addEventListener("pagehide", () => saveResume(true));
  window.addEventListener("beforeunload", () => {
    saveResume(true);
    try {
      videoEl.pause();
      videoEl.removeAttribute("src");
      videoEl.load();
    } catch (_e) {}
  });

  init();
})();
