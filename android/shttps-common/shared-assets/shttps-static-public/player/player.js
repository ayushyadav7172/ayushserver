(function () {
  const MEDIA_VIDEO_EXTS = new Set([
    "mp4", "m4v", "mkv", "avi", "mov", "webm", "flv", "wmv", "ts", "m2ts",
    "mts", "3gp", "mpg", "mpeg", "vob", "ogv", "divx", "rmvb"
  ]);
  const MEDIA_AUDIO_EXTS = new Set([
    "mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "wma", "ac3", "dts", "alac", "mka"
  ]);

  const params = new URLSearchParams(window.location.search);
  let mediaPath = params.get("path") || "";
  if (mediaPath && !mediaPath.startsWith("/")) mediaPath = "/" + mediaPath;

  const videoEl = document.getElementById("video-el");
  const stageEl = document.getElementById("player-stage");
  const mediaTitleEl = document.getElementById("media-title");
  const mediaBadgesEl = document.getElementById("media-badges");
  const btnBack = document.getElementById("btn-back");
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
  const infoWarningEl = document.getElementById("info-warning");
  const playlistItemsEl = document.getElementById("playlist-items");
  const playlistCountEl = document.getElementById("playlist-count");

  const streamSessionId = "sp_" + Math.random().toString(36).slice(2, 10) + "_" + Date.now();
  let probeData = null;
  let folderItems = [];
  let currentFolderIndex = -1;

  let isFfmpegMode = false;
  let streamOffsetSec = 0;
  let knownDurationSec = 0;
  let selectedAudioIndex = 0;
  let selectedQuality = "auto";
  let parsedSubCues = [];
  let controlsTimer = null;
  let gestureTimer = null;
  let isDraggingSeek = false;
  let fitModeIdx = 0;
  const fitModes = ["contain", "cover", "fill"];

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

  function getParentFolder(p) {
    const idx = p.lastIndexOf("/");
    if (idx <= 0) return "/";
    return p.slice(0, idx + 1);
  }

  function encodePathSegments(p) {
    return p.split("/").map(encodeURIComponent).join("/");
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
      }, 3200);
    }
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
    btnPlay.innerHTML = paused ? "&#9654;" : "&#10074;&#10074;";
    btnPlayBig.innerHTML = paused ? "&#9654;" : "&#10074;&#10074;";
    if (paused) {
      stageEl.classList.remove("controls-hidden");
      clearTimeout(controlsTimer);
    } else {
      showControlsTemporary();
    }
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
    if (!parsedSubCues.length) {
      subtitleOverlayEl.classList.add("hidden");
      subtitleOverlayEl.innerHTML = "";
      return;
    }
    const active = [];
    for (let i = 0; i < parsedSubCues.length; i++) {
      const c = parsedSubCues[i];
      if (sec >= c.start && sec <= c.end) {
        active.push(c.text);
      }
    }
    if (!active.length) {
      subtitleOverlayEl.classList.add("hidden");
      subtitleOverlayEl.innerHTML = "";
    } else {
      subtitleOverlayEl.innerHTML = "";
      const span = document.createElement("span");
      span.className = "subtitle-cue";
      span.textContent = active.join("\n");
      subtitleOverlayEl.appendChild(span);
      subtitleOverlayEl.classList.remove("hidden");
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
    return cues;
  }

  async function loadSelectedSubtitle() {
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
      const res = await fetch(url);
      if (!res.ok) throw new Error("HTTP " + res.status);
      const text = await res.text();
      parsedSubCues = parseVttText(text);
      renderSubtitlesAt(getEffectiveCurrentTime());
      showGestureToast("Subtitles ready (" + parsedSubCues.length + " lines)");
    } catch (e) {
      showGestureToast("Subtitle unavailable");
    }
  }

  function decideStreamStrategy() {
    if (!probeData) {
      return { ffmpeg: true, modeLabel: "FFmpeg Stream" };
    }
    const q = selectedQuality;
    const audioTracks = probeData.audioTracks || [];
    const defaultIdx = Math.max(0, audioTracks.findIndex(t => t.isDefault));
    const wantsAltAudio = audioTracks.length > 1 && selectedAudioIndex !== defaultIdx && selectedAudioIndex >= 0;
    const wantsMute = selectedAudioIndex < 0 && audioTracks.length > 0;

    if (q === "direct") {
      return { ffmpeg: false, modeLabel: "Direct Play" };
    }
    if (q === "auto" && probeData.canDirectPlay && !wantsAltAudio && !wantsMute) {
      return { ffmpeg: false, modeLabel: "Direct Play (Native)" };
    }
    if (!probeData.toolsAvailable) {
      return { ffmpeg: false, modeLabel: "Direct Raw (No FFmpeg)" };
    }
    if ((q === "auto" || q === "remux") && probeData.canRemuxVideoCopy) {
      return { ffmpeg: true, modeLabel: "Smart Remux (H.264 Copy + AAC)" };
    }
    return {
      ffmpeg: true,
      modeLabel: q === "auto" ? "Live H.264 + AAC Transcode" : "Transcode " + q.toUpperCase()
    };
  }

  function startPlaybackAt(startSec, autoplay) {
    hideError();
    const strategy = decideStreamStrategy();
    isFfmpegMode = strategy.ffmpeg;
    modeChipEl.textContent = strategy.modeLabel;

    const rate = parseFloat(selectSpeed.value) || 1;
    const prevPaused = videoEl.paused;

    if (!isFfmpegMode) {
      streamOffsetSec = 0;
      const targetUrl = probeData ? probeData.rawUrl : ("/api/file/download?path=" + encodeURIComponent(mediaPath));
      if (videoEl.getAttribute("data-src") !== targetUrl) {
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
        "&quality=" + encodeURIComponent(selectedQuality) +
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
    mediaTitleEl.textContent = data.fileName || mediaPath.split("/").pop() || "Media";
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
  }

  async function loadFolderPlaylist() {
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
      playlistCountEl.textContent = String(folderItems.length);
      btnPrev.disabled = currentFolderIndex <= 0;
      btnNext.disabled = currentFolderIndex < 0 || currentFolderIndex >= folderItems.length - 1;

      playlistItemsEl.innerHTML = "";
      if (!folderItems.length) {
        playlistItemsEl.innerHTML = '<div class="playlist-empty">No other media files in this folder.</div>';
        return;
      }
      folderItems.forEach((item, idx) => {
        const a = document.createElement("a");
        a.className = "playlist-item" + (idx === currentFolderIndex ? " active" : "");
        a.href = "/shttps-static-public/player/index.html?path=" + encodeURIComponent(item.path);
        const icon = document.createElement("span");
        icon.textContent = idx === currentFolderIndex ? "▶" : "•";
        const nameSpan = document.createElement("span");
        nameSpan.className = "playlist-item-name";
        nameSpan.textContent = item.name;
        a.appendChild(icon);
        a.appendChild(nameSpan);
        playlistItemsEl.appendChild(a);
      });
    } catch (_e) {
      playlistItemsEl.innerHTML = '<div class="playlist-empty">Could not load folder playlist.</div>';
    }
  }

  async function init() {
    if (!mediaPath) {
      mediaTitleEl.textContent = "No file specified";
      showError("Open a video or audio file from the SHTTPS file browser.");
      return;
    }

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
      startPlaybackAt(0, true);
    } catch (e) {
      mediaTitleEl.textContent = mediaPath.split("/").pop();
      infoSummaryEl.textContent = "Could not probe metadata (" + e.message + "). Trying fallback direct playback.";
      selectQuality.value = "direct";
      selectedQuality = "direct";
      startPlaybackAt(0, true);
    }

    loadFolderPlaylist();
  }

  // Event bindings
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
    btnMute.innerHTML = videoEl.muted ? "&#128263;" : "&#128266;";
  });

  volSlider.addEventListener("input", () => {
    videoEl.volume = parseFloat(volSlider.value);
    videoEl.muted = videoEl.volume === 0;
    btnMute.innerHTML = videoEl.muted ? "&#128263;" : "&#128266;";
  });

  selectAudio.addEventListener("change", () => {
    selectedAudioIndex = parseInt(selectAudio.value, 10);
    const cur = getEffectiveCurrentTime();
    showGestureToast("Switching audio track...");
    startPlaybackAt(cur, true);
  });

  selectSub.addEventListener("change", () => {
    loadSelectedSubtitle();
  });

  selectQuality.addEventListener("change", () => {
    selectedQuality = selectQuality.value;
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

  btnFs.addEventListener("click", async () => {
    try {
      if (document.fullscreenElement) {
        await document.exitFullscreen();
      } else if (stageEl.requestFullscreen) {
        await stageEl.requestFullscreen();
      } else if (videoEl.webkitEnterFullscreen) {
        videoEl.webkitEnterFullscreen();
      }
    } catch (_e) {
    }
  });

  btnRetryTranscode.addEventListener("click", () => {
    selectedQuality = "720p";
    selectQuality.value = "720p";
    startPlaybackAt(getEffectiveCurrentTime(), true);
  });

  btnTryDirect.addEventListener("click", () => {
    selectedQuality = "direct";
    selectQuality.value = "direct";
    startPlaybackAt(getEffectiveCurrentTime(), true);
  });

  // Seek bar interaction (mouse + touch)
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

  // Stage double-tap seek & hold-for-2x
  let lastTapTime = 0;
  let lastTapX = 0;
  let holdTimer = null;
  let holdSpeedActive = false;

  stageEl.addEventListener("pointerdown", (e) => {
    if (e.target.closest(".bottom-controls") || e.target.closest(".center-controls") || e.target.closest(".error-overlay")) {
      return;
    }
    showControlsTemporary();
    holdSpeedActive = false;
    clearTimeout(holdTimer);
    holdTimer = setTimeout(() => {
      holdSpeedActive = true;
      videoEl.playbackRate = 2.0;
      showGestureToast("2x Speed >>");
    }, 450);
  });

  stageEl.addEventListener("pointerup", (e) => {
    clearTimeout(holdTimer);
    if (holdSpeedActive) {
      holdSpeedActive = false;
      videoEl.playbackRate = parseFloat(selectSpeed.value) || 1;
      return;
    }
    if (e.target.closest(".bottom-controls") || e.target.closest(".center-controls") || e.target.closest(".error-overlay")) {
      return;
    }
    const now = Date.now();
    const rect = stageEl.getBoundingClientRect();
    const relX = e.clientX - rect.left;
    if (now - lastTapTime < 280 && Math.abs(e.clientX - lastTapX) < 120) {
      lastTapTime = 0;
      if (relX < rect.width * 0.4) {
        seekTo(getEffectiveCurrentTime() - 10);
        showGestureToast("-10s");
      } else if (relX > rect.width * 0.6) {
        seekTo(getEffectiveCurrentTime() + 10);
        showGestureToast("+10s");
      } else {
        togglePlay();
      }
    } else {
      lastTapTime = now;
      lastTapX = e.clientX;
      stageEl.classList.toggle("controls-hidden");
      if (!stageEl.classList.contains("controls-hidden")) {
        showControlsTemporary();
      }
    }
  });

  stageEl.addEventListener("mousemove", showControlsTemporary);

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
      btnFs.click();
    } else if (e.key === "m" || e.key === "M") {
      e.preventDefault();
      btnMute.click();
    }
  });

  videoEl.addEventListener("play", updatePlayButtons);
  videoEl.addEventListener("pause", updatePlayButtons);
  videoEl.addEventListener("waiting", () => setBuffering(true, "Buffering stream..."));
  videoEl.addEventListener("playing", () => setBuffering(false));
  videoEl.addEventListener("canplay", () => setBuffering(false));
  videoEl.addEventListener("loadedmetadata", updateSeekUi);
  videoEl.addEventListener("timeupdate", () => {
    updateSeekUi();
    renderSubtitlesAt(getEffectiveCurrentTime());
  });
  videoEl.addEventListener("ended", () => {
    updatePlayButtons();
    if (currentFolderIndex >= 0 && currentFolderIndex < folderItems.length - 1) {
      btnNext.click();
    }
  });
  videoEl.addEventListener("error", () => {
    const code = videoEl.error ? videoEl.error.code : 0;
    if (isFfmpegMode && selectedQuality === "auto" && (!probeData || !probeData.canRemuxVideoCopy)) {
      selectedQuality = "720p";
      selectQuality.value = "720p";
      startPlaybackAt(getEffectiveCurrentTime(), true);
      return;
    }
    showError("Browser video error (code " + code + "). Try Force Transcode or Play Direct Raw.");
  });

  window.addEventListener("beforeunload", () => {
    try {
      videoEl.pause();
      videoEl.removeAttribute("src");
      videoEl.load();
    } catch (_e) {
    }
  });

  init();
})();
