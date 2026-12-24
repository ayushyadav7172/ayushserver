'use strict';

const { execFile } = require('child_process');
const { promisify } = require('util');
const fs = require('fs');
const path = require('path');
const { resolveToolExecutable } = require('./nativeTools');

const execFileAsync = promisify(execFile);

const AUDIO_CONTAINERS = new Set(['mp3', 'aac', 'm4a', 'flac', 'wav', 'opus', 'ogg']);
const VIDEO_CONTAINERS = new Set(['mp4', 'mkv', 'webm', 'mov', 'avi', 'm4v', 'ts', '3gp', 'gif']);
const TEXT_SUBTITLE_CODECS = new Set(['subrip', 'srt', 'ass', 'ssa', 'webvtt', 'mov_text', 'text', 'utf8']);

function isTextSubtitleCodec(codec) {
  return TEXT_SUBTITLE_CODECS.has(String(codec || '').trim().toLowerCase());
}

// Logical codecs mapped to ordered candidate FFmpeg encoders
const VIDEO_ENCODER_CANDIDATES = {
  h264: { sw: ['libx264'], hw: ['h264_mediacodec', 'h264_v4l2m2m', 'h264_vulkan'] },
  h265: { sw: ['libx265'], hw: ['hevc_mediacodec', 'hevc_v4l2m2m', 'hevc_vulkan'] },
  vp9: { sw: ['libvpx-vp9'], hw: ['vp9_mediacodec'] },
  av1: { sw: ['libsvtav1', 'libaom-av1', 'librav1e'], hw: ['av1_mediacodec', 'av1_vulkan'] },
  mpeg4: { sw: ['mpeg4'], hw: [] }
};

const AUDIO_ENCODER_CANDIDATES = {
  aac: ['aac'],
  mp3: ['libmp3lame', 'mp3'],
  opus: ['libopus', 'opus'],
  vorbis: ['libvorbis', 'vorbis'],
  flac: ['flac'],
  ac3: ['ac3', 'ac3_fixed'],
  eac3: ['eac3'],
  pcm: ['pcm_s16le']
};

const CONTAINER_RULES = {
  mp4: {
    videoCodecs: new Set(['h264', 'h265', 'hevc', 'av1', 'mpeg4']),
    browserVideoCodecs: new Set(['h264']),
    audioCodecs: new Set(['aac', 'mp3', 'ac3', 'eac3', 'alac', 'opus']),
    browserAudioCodecs: new Set(['aac', 'mp3']),
    defaultVideo: 'h264',
    defaultAudio: 'aac'
  },
  mov: {
    videoCodecs: new Set(['h264', 'h265', 'hevc', 'mpeg4', 'prores']),
    browserVideoCodecs: new Set(['h264']),
    audioCodecs: new Set(['aac', 'mp3', 'alac', 'pcm_s16le', 'pcm_s24le', 'ac3']),
    browserAudioCodecs: new Set(['aac', 'mp3']),
    defaultVideo: 'h264',
    defaultAudio: 'aac'
  },
  m4v: {
    videoCodecs: new Set(['h264', 'mpeg4']),
    browserVideoCodecs: new Set(['h264']),
    audioCodecs: new Set(['aac', 'ac3']),
    browserAudioCodecs: new Set(['aac']),
    defaultVideo: 'h264',
    defaultAudio: 'aac'
  },
  mkv: {
    videoCodecs: new Set(['h264', 'h265', 'hevc', 'vp9', 'vp8', 'av1', 'mpeg4']),
    browserVideoCodecs: new Set(['h264', 'vp9', 'av1']),
    audioCodecs: new Set(['aac', 'mp3', 'opus', 'vorbis', 'flac', 'ac3', 'eac3', 'dts', 'dca', 'truehd', 'pcm_s16le', 'pcm_s24le']),
    browserAudioCodecs: new Set(['aac', 'mp3', 'opus', 'vorbis', 'flac']),
    defaultVideo: 'h264',
    defaultAudio: 'aac'
  },
  webm: {
    videoCodecs: new Set(['vp9', 'vp8', 'av1']),
    browserVideoCodecs: new Set(['vp9', 'vp8', 'av1']),
    audioCodecs: new Set(['opus', 'vorbis']),
    browserAudioCodecs: new Set(['opus', 'vorbis']),
    defaultVideo: 'vp9',
    defaultAudio: 'opus'
  },
  avi: {
    videoCodecs: new Set(['mpeg4', 'h264', 'mjpeg']),
    browserVideoCodecs: new Set(),
    audioCodecs: new Set(['mp3', 'ac3', 'pcm_s16le', 'aac']),
    browserAudioCodecs: new Set(),
    defaultVideo: 'mpeg4',
    defaultAudio: 'mp3'
  },
  ts: {
    videoCodecs: new Set(['h264', 'h265', 'hevc', 'mpeg2video']),
    browserVideoCodecs: new Set(['h264']),
    audioCodecs: new Set(['aac', 'mp3', 'ac3', 'eac3']),
    browserAudioCodecs: new Set(['aac', 'mp3']),
    defaultVideo: 'h264',
    defaultAudio: 'aac'
  },
  '3gp': {
    videoCodecs: new Set(['h264', 'mpeg4', 'h263']),
    browserVideoCodecs: new Set(['h264']),
    audioCodecs: new Set(['aac', 'amr_nb', 'amr_wb']),
    browserAudioCodecs: new Set(['aac']),
    defaultVideo: 'h264',
    defaultAudio: 'aac'
  },
  mp3: { audioCodecs: new Set(['mp3']), defaultAudio: 'mp3' },
  aac: { audioCodecs: new Set(['aac']), defaultAudio: 'aac' },
  m4a: { audioCodecs: new Set(['aac', 'alac']), defaultAudio: 'aac' },
  flac: { audioCodecs: new Set(['flac']), defaultAudio: 'flac' },
  wav: { audioCodecs: new Set(['pcm', 'pcm_s16le', 'pcm_s24le']), defaultAudio: 'pcm' },
  opus: { audioCodecs: new Set(['opus']), defaultAudio: 'opus' },
  ogg: { audioCodecs: new Set(['vorbis', 'opus', 'flac']), defaultAudio: 'vorbis' }
};

const VIDEO_QUALITY_PRESETS = {
  low: { crfDelta: 5, x264Crf: 28, x265Crf: 30, vp9Crf: 36, av1Crf: 38, preset: 'veryfast', bitrate: '800k' },
  medium: { crfDelta: 0, x264Crf: 23, x265Crf: 25, vp9Crf: 31, av1Crf: 32, preset: 'fast', bitrate: '2000k' },
  high: { crfDelta: -4, x264Crf: 19, x265Crf: 21, vp9Crf: 24, av1Crf: 26, preset: 'medium', bitrate: '4500k' },
  very_high: { crfDelta: -7, x264Crf: 16, x265Crf: 18, vp9Crf: 18, av1Crf: 20, preset: 'slow', bitrate: '8000k' }
};

const AUDIO_QUALITY_BITRATES = {
  low: 96,
  medium: 128,
  high: 192,
  very_high: 256,
  lossless: 320
};

let cachedEncoderInfo = null;
let inflightEncoderProbe = null;

function resetEncoderCache() {
  cachedEncoderInfo = null;
  inflightEncoderProbe = null;
}

function normalizeCodecAlias(raw) {
  const c = String(raw || '').trim().toLowerCase();
  if (!c) return '';
  if (c === 'libx264' || c === 'avc' || c === 'avc1' || c === 'h264_mediacodec') return 'h264';
  if (c === 'libx265' || c === 'hevc' || c === 'hvc1' || c === 'hev1' || c === 'hevc_mediacodec') return 'h265';
  if (c === 'libvpx-vp9' || c === 'vp9_mediacodec' || c === 'vp09') return 'vp9';
  if (c === 'libaom-av1' || c === 'libsvtav1' || c === 'librav1e' || c === 'av1_mediacodec' || c === 'av01') return 'av1';
  if (c === 'mp4a' || c === 'aac_low') return 'aac';
  if (c === 'libmp3lame' || c === 'mp3float') return 'mp3';
  if (c === 'libopus') return 'opus';
  if (c === 'libvorbis') return 'vorbis';
  if (c === 'dca') return 'dts';
  if (c.startsWith('pcm_')) return 'pcm_s16le';
  return c;
}

function getEncoderNamesFromOutput(stdout) {
  const set = new Set();
  for (const line of String(stdout || '').split(/\r?\n/)) {
    const m = line.match(/^\s*[VAS\.][F\.][S\.][X\.][B\.][D\.]\s+([^\s]+)/);
    if (m && m[1]) {
      set.add(m[1].trim());
    }
  }
  return set;
}

function buildCapabilitySummary(encoderSet) {
  const has = (name) => !encoderSet || encoderSet.has(name);

  const pickVideoEncoder = (logicalCodec, preferHw = false) => {
    const spec = VIDEO_ENCODER_CANDIDATES[logicalCodec];
    if (!spec) return null;
    if (preferHw) {
      for (const enc of spec.hw) {
        if (has(enc)) return enc;
      }
    }
    for (const enc of spec.sw) {
      if (has(enc)) return enc;
    }
    return null;
  };

  const pickAudioEncoder = (logicalCodec) => {
    const list = AUDIO_ENCODER_CANDIDATES[logicalCodec];
    if (!list) return null;
    for (const enc of list) {
      if (has(enc)) return enc;
    }
    return null;
  };

  return {
    probed: Boolean(encoderSet),
    rawCount: encoderSet ? encoderSet.size : 0,
    video: {
      h264: { available: Boolean(pickVideoEncoder('h264')), encoder: pickVideoEncoder('h264'), hwEncoder: pickVideoEncoder('h264', true) !== pickVideoEncoder('h264') ? pickVideoEncoder('h264', true) : null },
      h265: { available: Boolean(pickVideoEncoder('h265')), encoder: pickVideoEncoder('h265'), hwEncoder: pickVideoEncoder('h265', true) !== pickVideoEncoder('h265') ? pickVideoEncoder('h265', true) : null },
      vp9: { available: Boolean(pickVideoEncoder('vp9')), encoder: pickVideoEncoder('vp9'), hwEncoder: null },
      av1: { available: Boolean(pickVideoEncoder('av1')), encoder: pickVideoEncoder('av1'), hwEncoder: pickVideoEncoder('av1', true) !== pickVideoEncoder('av1') ? pickVideoEncoder('av1', true) : null },
      mpeg4: { available: Boolean(pickVideoEncoder('mpeg4')), encoder: pickVideoEncoder('mpeg4'), hwEncoder: null }
    },
    audio: {
      aac: { available: Boolean(pickAudioEncoder('aac')), encoder: pickAudioEncoder('aac') },
      mp3: { available: Boolean(pickAudioEncoder('mp3')), encoder: pickAudioEncoder('mp3') },
      opus: { available: Boolean(pickAudioEncoder('opus')), encoder: pickAudioEncoder('opus') },
      vorbis: { available: Boolean(pickAudioEncoder('vorbis')), encoder: pickAudioEncoder('vorbis') },
      flac: { available: Boolean(pickAudioEncoder('flac')), encoder: pickAudioEncoder('flac') },
      ac3: { available: Boolean(pickAudioEncoder('ac3')), encoder: pickAudioEncoder('ac3') },
      eac3: { available: Boolean(pickAudioEncoder('eac3')), encoder: pickAudioEncoder('eac3') },
      pcm: { available: Boolean(pickAudioEncoder('pcm')), encoder: pickAudioEncoder('pcm') }
    },
    encoders: encoderSet ? Array.from(encoderSet) : []
  };
}

async function detectFfmpegEncoders({ ffmpegPath = null, forceRefresh = false } = {}) {
  if (cachedEncoderInfo && !forceRefresh) {
    return cachedEncoderInfo;
  }
  if (inflightEncoderProbe && !forceRefresh) {
    return inflightEncoderProbe;
  }

  inflightEncoderProbe = (async () => {
    const exe = ffmpegPath || resolveToolExecutable('ffmpeg');
    try {
      const { stdout } = await execFileAsync(exe, ['-hide_banner', '-encoders'], {
        timeout: 6000,
        maxBuffer: 4 * 1024 * 1024
      });
      const set = getEncoderNamesFromOutput(stdout);
      cachedEncoderInfo = buildCapabilitySummary(set);
      return cachedEncoderInfo;
    } catch (_) {
      const fallback = buildCapabilitySummary(null);
      return fallback;
    } finally {
      inflightEncoderProbe = null;
    }
  })();

  return inflightEncoderProbe;
}

function getCachedFfmpegEncoders() {
  return cachedEncoderInfo || buildCapabilitySummary(null);
}

function isAudioCodecCompatibleWithContainer(codec, container, { browserCompatible = true } = {}) {
  const c = normalizeCodecAlias(codec);
  const fmt = String(container || 'mp4').trim().toLowerCase();
  const rules = CONTAINER_RULES[fmt];
  if (!rules) return false;
  if (!c) return false;

  if (browserCompatible && rules.browserAudioCodecs) {
    return rules.browserAudioCodecs.has(c);
  }
  return rules.audioCodecs.has(c);
}

function isVideoCodecCompatibleWithContainer(codec, container, { browserCompatible = true } = {}) {
  const c = normalizeCodecAlias(codec);
  const fmt = String(container || 'mp4').trim().toLowerCase();
  const rules = CONTAINER_RULES[fmt];
  if (!rules) return false;
  if (!c) return false;

  if (browserCompatible && rules.browserVideoCodecs && rules.browserVideoCodecs.size > 0) {
    return rules.browserVideoCodecs.has(c);
  }
  return rules.videoCodecs ? rules.videoCodecs.has(c) : false;
}

function parseKbpsNumber(rawBitrate) {
  if (rawBitrate === undefined || rawBitrate === null || rawBitrate === '' || rawBitrate === 'auto') {
    return null;
  }
  const str = String(rawBitrate).trim().toLowerCase();
  if (!str) return null;
  const m = str.match(/^(\d+(?:\.\d+)?)\s*([km])?(?:bps)?$/);
  if (!m) return null;
  const val = parseFloat(m[1]);
  if (!Number.isFinite(val) || val <= 0) return null;
  if (m[2] === 'm') return Math.round(val * 1000);
  return Math.round(val);
}

function normalizeResolution(videoOpts = {}, resizeOpts = {}) {
  const res = String(videoOpts.resolution || resizeOpts.preset || '').trim().toLowerCase();
  const map = {
    '360p': { width: 640, height: 360 },
    '480p': { width: 854, height: 480 },
    '720p': { width: 1280, height: 720 },
    '1080p': { width: 1920, height: 1080 },
    '1440p': { width: 2560, height: 1440 },
    '2160p': { width: 3840, height: 2160 },
    '4k': { width: 3840, height: 2160 }
  };

  if (res && res !== 'original' && res !== 'custom' && map[res]) {
    return map[res];
  }

  const rawW = parseInt(videoOpts.width !== undefined ? videoOpts.width : resizeOpts.width, 10);
  const rawH = parseInt(videoOpts.height !== undefined ? videoOpts.height : resizeOpts.height, 10);
  const toEven = (v) => (Number.isFinite(v) && v > 0 ? Math.max(2, v % 2 === 0 ? v : v - 1) : null);
  const width = toEven(rawW);
  const height = toEven(rawH);
  if (width || height) return { width, height };
  return null;
}

/**
 * Resolves independent Video + Audio + Subtitle encoding plan with container and browser
 * compatibility guards. Pure deterministic function for backend & UI summary previews.
 */
function parseVolumeMultiplier(rawVolume) {
  if (rawVolume === undefined || rawVolume === null || rawVolume === '' || rawVolume === 'original') {
    return null;
  }
  const str = String(rawVolume).trim();
  if (!str) return null;
  const isPercent = str.endsWith('%');
  const num = parseFloat(isPercent ? str.slice(0, -1) : str);
  if (!Number.isFinite(num) || num <= 0) return null;
  const mult = (isPercent || num > 10) ? (num / 100.0) : num;
  if (Math.abs(mult - 1.0) <= 0.01) return null;
  return Math.round(Math.min(4.0, Math.max(0.1, mult)) * 100) / 100;
}

function orderSelectedAudioStreams(streams, defaultAudioTrack, preferredLanguage) {
  if (!Array.isArray(streams) || streams.length <= 1) return streams;
  const def = defaultAudioTrack ? String(defaultAudioTrack).trim() : '';
  const prefLang = preferredLanguage ? String(preferredLanguage).trim().toLowerCase() : '';
  return [...streams].sort((a, b) => {
    const aDef = def && (a.index === def || String(a.streamIndex) === def);
    const bDef = def && (b.index === def || String(b.streamIndex) === def);
    if (aDef !== bDef) return aDef ? -1 : 1;
    const aPref = prefLang && String(a.language || '').toLowerCase() === prefLang;
    const bPref = prefLang && String(b.language || '').toLowerCase() === prefLang;
    if (aPref !== bPref) return aPref ? -1 : 1;
    return 0;
  });
}

function resolveMediaConversionPlan({
  inputPath = '',
  targetFormat = 'mp4',
  operations = {},
  audioTracks = [],
  subtitleConfig = {},
  mediaInfo = {},
  isLosslessCopy = false,
  muteAudio = false,
  capabilities = null
} = {}) {
  const caps = capabilities || getCachedFfmpegEncoders();
  const rawFmt = String(targetFormat || '').trim().toLowerCase();
  const fmt = rawFmt || (path.extname(inputPath).replace('.', '').toLowerCase() || 'mp4');
  const containerRules = CONTAINER_RULES[fmt] || CONTAINER_RULES.mp4;

  const isAudioOnly = Boolean(
    operations.audioOnly === true ||
    (operations.audioOnly && operations.audioOnly.enabled) ||
    AUDIO_CONTAINERS.has(fmt)
  );

  const browserCompatible = operations.output?.browserCompatible !== undefined
    ? Boolean(operations.output.browserCompatible)
    : (fmt === 'mp4' || fmt === 'webm' || fmt === 'mov');

  const faststart = operations.output?.faststart !== undefined
    ? Boolean(operations.output.faststart)
    : (fmt === 'mp4' || fmt === 'm4a' || fmt === 'mov');

  const preserveMetadata = operations.output?.preserveMetadata !== false && operations.audio?.preserveMetadata !== false;

  const videoOpts = operations.video || {};
  const audioOpts = operations.audio || {};
  const resizeOpts = operations.resize || {};
  const trimOpts = operations.trim || {};

  const warnings = [];
  const srcVideoCodec = normalizeCodecAlias(mediaInfo.video?.codec);
  const hasVideo = mediaInfo.hasVideo === false ? false : (mediaInfo.video === null ? false : true);
  const attachedCount = mediaInfo.attachedPictureCount ||
    (Array.isArray(mediaInfo.attachedPictures) ? mediaInfo.attachedPictures.length : 0);

  if (attachedCount > 0 && !isAudioOnly) {
    warnings.push(`Detected ${attachedCount} attached picture / cover-art stream(s); excluding from video stream via -map 0:V:0?.`);
  }

  const allAudioStreams = Array.isArray(mediaInfo.audioStreams) ? mediaInfo.audioStreams : [];
  const hasSourceAudio = mediaInfo.hasAudio === false
    ? false
    : (allAudioStreams.length > 0 ? true : mediaInfo.hasAudio !== false);

  // Pick & order selected source audio streams (respecting preferred language / default track)
  let selectedStreams = allAudioStreams;
  if (Array.isArray(audioTracks) && audioTracks.length > 0 && allAudioStreams.length > 0) {
    selectedStreams = allAudioStreams.filter((s) =>
      audioTracks.includes(s.index) ||
      audioTracks.includes(String(s.streamIndex)) ||
      (s.language && audioTracks.includes(s.language))
    );
    if (selectedStreams.length === 0) selectedStreams = allAudioStreams;
  }
  selectedStreams = orderSelectedAudioStreams(
    selectedStreams,
    audioOpts.defaultTrack || operations.defaultAudioTrack,
    audioOpts.preferredLanguage || operations.preferredAudioLanguage
  );

  let mappedTrackIndices = selectedStreams.map((s) => s.index).filter(Boolean);
  if (fmt === 'mp4' && browserCompatible && !isAudioOnly && mappedTrackIndices.length > 1) {
    if (audioOpts.singleDefaultTrackOnly === true || operations.output?.singleDefaultAudioOnly === true) {
      const kept = mappedTrackIndices[0];
      const totalSel = mappedTrackIndices.length;
      mappedTrackIndices = [kept];
      selectedStreams = selectedStreams.slice(0, 1);
      warnings.push(`Browser Safe MP4 selected only the primary audio track (${kept}) out of ${totalSel} tracks for reliable browser playback.`);
    } else {
      warnings.push(`MP4 contains ${mappedTrackIndices.length} audio tracks; some browsers only play the first/default audio track.`);
    }
  }

  // -------------------- VIDEO PLAN --------------------
  const subMode = (subtitleConfig && subtitleConfig.mode) ? subtitleConfig.mode : 'keep';
  const hasSubSelection = Boolean(subtitleConfig && ((typeof subtitleConfig.burnIndex === 'number') || (Array.isArray(subtitleConfig.tracks) && subtitleConfig.tracks.length > 0)));
  const isBurnSubtitles = !isAudioOnly && subMode === 'burn' && hasSubSelection;

  const dimensions = !isAudioOnly && (
    (resizeOpts && resizeOpts.enabled !== false && (resizeOpts.width != null || resizeOpts.height != null || resizeOpts.preset)) ||
    (videoOpts.resolution && videoOpts.resolution !== 'original')
  ) ? normalizeResolution(videoOpts, resizeOpts) : null;

  const targetFps = (!isAudioOnly && videoOpts.fps && videoOpts.fps !== 'original')
    ? parseInt(videoOpts.fps, 10)
    : null;

  const hasVideoFilters = Boolean(dimensions || isBurnSubtitles || (targetFps && targetFps > 0));
  const isTrimEnabled = Boolean(trimOpts && (trimOpts.enabled !== false) && (trimOpts.start || trimOpts.end));
  const isHwAccel = Boolean(operations.hardwareAccel || operations.fastMode || operations.hwAccel || videoOpts.hwAccel);

  let requestedVideoCodec = normalizeCodecAlias(videoOpts.codec || '');
  const wantsVideoCopy = Boolean(
    !isAudioOnly &&
    !isBurnSubtitles &&
    !hasVideoFilters &&
    !requestedVideoCodec.match(/^(h264|h265|vp9|av1|mpeg4)$/) &&
    (requestedVideoCodec === 'copy' || isLosslessCopy || operations.isLosslessCopy || operations.lossless || operations.videoMode === 'original' || operations.videoMode === 'copy')
  );

  let resolvedVideoCodec = 'h264';
  let videoAction = 'transcode';
  let videoEncoder = 'libx264';

  if (isAudioOnly || !hasVideo || fmt === 'gif') {
    videoAction = isAudioOnly ? 'none' : (fmt === 'gif' ? 'gif' : 'none');
    resolvedVideoCodec = fmt === 'gif' ? 'gif' : 'none';
    videoEncoder = null;
  } else if (wantsVideoCopy && !hasVideoFilters) {
    const canCopyVideo = !srcVideoCodec || isVideoCodecCompatibleWithContainer(srcVideoCodec, fmt, { browserCompatible });
    if (canCopyVideo) {
      videoAction = 'copy';
      resolvedVideoCodec = srcVideoCodec || 'copy';
      videoEncoder = 'copy';
    } else {
      videoAction = 'transcode';
      resolvedVideoCodec = containerRules.defaultVideo || 'h264';
      warnings.push(`Source video codec (${srcVideoCodec.toUpperCase()}) is not optimal for ${fmt.toUpperCase()} playback; re-encoding to ${resolvedVideoCodec.toUpperCase()}.`);
    }
  } else {
    if (!requestedVideoCodec || requestedVideoCodec === 'auto' || requestedVideoCodec === 'copy') {
      resolvedVideoCodec = containerRules.defaultVideo || 'h264';
      if (hasVideoFilters && wantsVideoCopy) {
        warnings.push('Video filters/resize enabled: video stream will be re-encoded instead of stream-copied.');
      }
    } else {
      resolvedVideoCodec = requestedVideoCodec;
    }

    // Container guard for video
    if (containerRules.videoCodecs && !containerRules.videoCodecs.has(resolvedVideoCodec)) {
      const fallback = containerRules.defaultVideo || 'h264';
      warnings.push(`Video codec ${resolvedVideoCodec.toUpperCase()} is incompatible with ${fmt.toUpperCase()}; using ${fallback.toUpperCase()}.`);
      resolvedVideoCodec = fallback;
    } else if (browserCompatible && fmt === 'mp4' && (resolvedVideoCodec === 'h265' || resolvedVideoCodec === 'av1')) {
      warnings.push(`${resolvedVideoCodec.toUpperCase()} in MP4 has limited support on some browsers compared to H.264.`);
    }

    const capEntry = caps.video[resolvedVideoCodec];
    if (capEntry && capEntry.available) {
      videoEncoder = (isHwAccel && capEntry.hwEncoder) ? capEntry.hwEncoder : capEntry.encoder;
    } else if (caps.probed) {
      const fallback = containerRules.defaultVideo || 'h264';
      warnings.push(`Encoder for ${resolvedVideoCodec.toUpperCase()} is not available in this FFmpeg build; falling back to ${fallback.toUpperCase()}.`);
      resolvedVideoCodec = fallback;
      videoEncoder = caps.video[fallback]?.encoder || 'libx264';
    } else {
      videoEncoder = VIDEO_ENCODER_CANDIDATES[resolvedVideoCodec]?.sw?.[0] || 'libx264';
    }
  }

  // Video quality / CRF / preset / bitrate
  const vQualityKey = String(videoOpts.qualityPreset || 'custom').toLowerCase();
  const vPresetInfo = VIDEO_QUALITY_PRESETS[vQualityKey] || VIDEO_QUALITY_PRESETS.medium;

  let crfValue = null;
  if (videoOpts.crf !== undefined && videoOpts.crf !== null && videoOpts.crf !== '') {
    crfValue = String(videoOpts.crf);
  } else if (resizeOpts && resizeOpts.crf !== undefined && resizeOpts.crf !== null && resizeOpts.crf !== '') {
    crfValue = String(resizeOpts.crf);
  } else if (vQualityKey !== 'custom') {
    if (resolvedVideoCodec === 'h265') crfValue = String(vPresetInfo.x265Crf);
    else if (resolvedVideoCodec === 'vp9') crfValue = String(vPresetInfo.vp9Crf);
    else if (resolvedVideoCodec === 'av1') crfValue = String(vPresetInfo.av1Crf);
    else crfValue = String(vPresetInfo.x264Crf);
  } else {
    crfValue = '23';
  }

  const videoBitrateKbps = parseKbpsNumber(videoOpts.bitrate || (isHwAccel ? (operations.bitrate || resizeOpts.hwBitrate || '2000k') : null));
  const videoPreset = videoOpts.preset || (vQualityKey !== 'custom' ? vPresetInfo.preset : 'fast');
  const pixelFormat = (videoOpts.pixelFormat === 'original')
    ? null
    : (videoAction === 'transcode' && (resolvedVideoCodec === 'h264' || resolvedVideoCodec === 'h265' || fmt === 'mp4' || fmt === 'mov')
      ? (videoOpts.pixelFormat || 'yuv420p')
      : null);

  // -------------------- AUDIO PLAN --------------------
  const isAudioDisabled = Boolean(muteAudio || audioOpts.mode === 'mute' || audioOpts.codec === 'none' || audioOpts.codec === 'mute');
  let requestedAudioCodec = normalizeCodecAlias(audioOpts.codec || (audioOpts.mode === 'copy' ? 'copy' : ''));
  if (!requestedAudioCodec) {
    requestedAudioCodec = isLosslessCopy ? 'copy' : 'auto';
  }

  let audioAction = 'transcode';
  let resolvedAudioCodec = containerRules.defaultAudio || 'aac';
  let audioEncoder = 'aac';
  let compatibilityAutoTranscoded = false;

  if (fmt === 'gif') {
    audioAction = 'none';
    resolvedAudioCodec = 'none';
    audioEncoder = null;
  } else if (isAudioDisabled) {
    audioAction = 'mute';
    resolvedAudioCodec = 'none';
    audioEncoder = null;
  } else if (hasSourceAudio === false) {
    audioAction = 'no_source';
    resolvedAudioCodec = 'none';
    audioEncoder = null;
    if (!isAudioOnly) {
      warnings.push('Input file contains no audio stream; output will be encoded without audio.');
    }
  } else if (requestedAudioCodec === 'copy') {
    // Check EVERY selected source audio stream for container + browser compatibility!
    const sourceCodecs = selectedStreams.map((s) => normalizeCodecAlias(s.codec)).filter(Boolean);
    const incompatibleCodecs = sourceCodecs.filter(
      (c) => !isAudioCodecCompatibleWithContainer(c, fmt, { browserCompatible })
    );

    if (incompatibleCodecs.length > 0) {
      compatibilityAutoTranscoded = true;
      audioAction = 'transcode';
      resolvedAudioCodec = containerRules.defaultAudio || 'aac';
      warnings.push(
        `Source audio (${incompatibleCodecs.map((c) => c.toUpperCase()).join(', ')}) is incompatible with ${fmt.toUpperCase()}${browserCompatible ? ' browser playback' : ''}; automatically transcoding audio to ${resolvedAudioCodec.toUpperCase()}.`
      );
    } else if (isAudioOnly && AUDIO_CONTAINERS.has(fmt) && sourceCodecs.length === 0) {
      audioAction = 'transcode';
      resolvedAudioCodec = containerRules.defaultAudio || 'mp3';
    } else {
      audioAction = 'copy';
      resolvedAudioCodec = sourceCodecs[0] || 'copy';
      audioEncoder = 'copy';
    }
  } else if (requestedAudioCodec === 'auto') {
    // Smart auto: keep AAC-LC/MP3 when doing lossless MP4 video copy and source audio is already browser-safe,
    // otherwise transcode to container default (AAC for MP4/MKV/MOV, Opus for WebM, MP3 for AVI/MP3).
    const sourceCodecs = selectedStreams.map((s) => normalizeCodecAlias(s.codec)).filter(Boolean);
    const allCompatible = sourceCodecs.length > 0 && sourceCodecs.every((c) => isAudioCodecCompatibleWithContainer(c, fmt, { browserCompatible }));

    if (videoAction === 'copy' && !isAudioOnly && allCompatible && !audioOpts.bitrate && (!audioOpts.sampleRate || audioOpts.sampleRate === 'original') && (!audioOpts.channels || audioOpts.channels === 'original') && (!audioOpts.volume || Number(audioOpts.volume) === 1)) {
      audioAction = 'copy';
      resolvedAudioCodec = sourceCodecs[0];
      audioEncoder = 'copy';
    } else {
      audioAction = 'transcode';
      resolvedAudioCodec = containerRules.defaultAudio || 'aac';
      const incompatibleCodecs = sourceCodecs.filter((c) => !isAudioCodecCompatibleWithContainer(c, fmt, { browserCompatible }));
      if (incompatibleCodecs.length > 0) {
        compatibilityAutoTranscoded = true;
        warnings.push(
          `Detected incompatible audio (${incompatibleCodecs.map((c) => c.toUpperCase()).join(', ')}); auto-converting audio to ${resolvedAudioCodec.toUpperCase()} for full compatibility.`
        );
      }
    }
  } else {
    // Explicit target audio codec
    resolvedAudioCodec = requestedAudioCodec === 'pcm_s16le' ? 'pcm' : requestedAudioCodec;
    const checkAlias = resolvedAudioCodec === 'pcm' ? 'pcm_s16le' : resolvedAudioCodec;
    if (containerRules.audioCodecs && !containerRules.audioCodecs.has(checkAlias)) {
      const fallback = containerRules.defaultAudio || 'aac';
      warnings.push(`Audio codec ${resolvedAudioCodec.toUpperCase()} is not supported by ${fmt.toUpperCase()}; using ${fallback.toUpperCase()}.`);
      resolvedAudioCodec = fallback;
    } else if (browserCompatible && (fmt === 'mp4' || fmt === 'mov') && !isAudioCodecCompatibleWithContainer(checkAlias, fmt, { browserCompatible: true })) {
      warnings.push(`Audio codec ${resolvedAudioCodec.toUpperCase()} inside ${fmt.toUpperCase()} may play without sound in web browsers (AAC/MP3 recommended).`);
    }
  }

  if (audioAction === 'transcode') {
    const capAudio = caps.audio[resolvedAudioCodec];
    if (capAudio && capAudio.available) {
      audioEncoder = capAudio.encoder;
    } else if (caps.probed) {
      const fallback = containerRules.defaultAudio || 'aac';
      warnings.push(`Audio encoder for ${resolvedAudioCodec.toUpperCase()} is unavailable; falling back to ${fallback.toUpperCase()}.`);
      resolvedAudioCodec = fallback;
      audioEncoder = caps.audio[fallback]?.encoder || 'aac';
    } else {
      audioEncoder = AUDIO_ENCODER_CANDIDATES[resolvedAudioCodec]?.[0] || 'aac';
    }
  }

  // Audio bitrate / preset / sample rate / channels / volume
  const aQualityKey = String(audioOpts.qualityPreset || 'high').toLowerCase();
  const explicitBitrateKbps = parseKbpsNumber(audioOpts.bitrate);
  let audioBitrateKbps = explicitBitrateKbps || AUDIO_QUALITY_BITRATES[aQualityKey] || 192;

  if (resolvedAudioCodec === 'flac' || resolvedAudioCodec === 'pcm' || audioAction !== 'transcode') {
    audioBitrateKbps = null;
  } else if (aQualityKey === 'lossless' && resolvedAudioCodec !== 'flac' && resolvedAudioCodec !== 'pcm') {
    warnings.push(`Lossless preset only produces true lossless audio with FLAC/WAV; using high-bitrate (320 kbps) for ${resolvedAudioCodec.toUpperCase()}.`);
    audioBitrateKbps = explicitBitrateKbps || 320;
  }

  let sampleRate = (audioOpts.sampleRate && audioOpts.sampleRate !== 'original')
    ? parseInt(audioOpts.sampleRate, 10)
    : null;
  if (sampleRate && (!Number.isFinite(sampleRate) || sampleRate < 8000 || sampleRate > 192000)) {
    sampleRate = null;
  }
  if (audioAction === 'transcode' && resolvedAudioCodec === 'opus' && sampleRate && ![8000, 12000, 16000, 24000, 48000].includes(sampleRate)) {
    warnings.push(`Opus only supports 8/12/16/24/48 kHz sample rates; adjusting ${sampleRate} Hz to 48000 Hz.`);
    sampleRate = 48000;
  }

  let channels = null;
  const rawCh = String(audioOpts.channels || 'original').trim().toLowerCase();
  if (rawCh === 'mono' || rawCh === '1') channels = 1;
  else if (rawCh === 'stereo' || rawCh === '2') channels = 2;
  else if (rawCh === '5.1' || rawCh === '6') channels = 6;

  // Detect 5.1 / multichannel source audio and auto-downmix to Stereo for Browser MP4/MOV
  const maxSourceChannels = selectedStreams.reduce((mx, s) => {
    const ch = parseInt(s.channels || 0, 10) || (/5\.1|7\.1|quad/i.test(String(s.channelLayout || '')) ? 6 : 0);
    return Math.max(mx, ch);
  }, 0);
  let downmixedToStereo = false;

  if (!isAudioOnly && browserCompatible && (fmt === 'mp4' || fmt === 'mov') && audioAction !== 'mute' && audioAction !== 'no_source') {
    if (channels === null && maxSourceChannels > 2) {
      channels = 2;
      downmixedToStereo = true;
      if (audioAction === 'copy') {
        audioAction = 'transcode';
        resolvedAudioCodec = 'aac';
        audioEncoder = caps.audio.aac?.encoder || 'aac';
      }
      if (!sampleRate) sampleRate = 48000;
      if (!audioBitrateKbps) audioBitrateKbps = 192;
      warnings.push(`Multichannel (${maxSourceChannels}ch) source audio detected; auto-downmixing to Stereo (2ch) AAC-LC 48kHz for browser playback.`);
    } else if (channels === 6) {
      warnings.push('5.1 surround audio in MP4 may play without sound or quiet dialogue on some web browsers; Stereo (2.0) is recommended.');
    }
  }

  if (audioAction === 'transcode' && resolvedAudioCodec === 'mp3' && channels === 6) {
    warnings.push('MP3 only supports up to Stereo (2 channels); downmixing 5.1 to Stereo.');
    channels = 2;
  }

  const volumeGain = parseVolumeMultiplier(audioOpts.volume);
  const audioFilter = volumeGain != null
    ? (volumeGain > 1.0 ? `volume=${volumeGain}:precision=float,alimiter=limit=0.98` : `volume=${volumeGain}`)
    : null;

  if (audioAction === 'copy' && (sampleRate || channels || volumeGain != null)) {
    audioAction = 'transcode';
    if (resolvedAudioCodec === 'copy' || !resolvedAudioCodec) {
      resolvedAudioCodec = containerRules.defaultAudio || 'aac';
    }
    audioEncoder = caps.audio[resolvedAudioCodec]?.encoder || AUDIO_ENCODER_CANDIDATES[resolvedAudioCodec]?.[0] || 'aac';
    if (!audioBitrateKbps && resolvedAudioCodec !== 'flac' && resolvedAudioCodec !== 'pcm') {
      audioBitrateKbps = 192;
    }
    warnings.push(`Audio sample rate/channel/volume changes require re-encoding audio to ${resolvedAudioCodec.toUpperCase()}.`);
  }

  // -------------------- SUBTITLE PLAN --------------------
  const allSubStreams = Array.isArray(mediaInfo.subtitleStreams) ? mediaInfo.subtitleStreams : [];
  const requestedSubTracks = (!isAudioOnly && !isBurnSubtitles && subtitleConfig && Array.isArray(subtitleConfig.tracks))
    ? subtitleConfig.tracks.map((t) => String(t || '').trim()).filter(Boolean)
    : [];
  const mappedSubTracks = [];
  const skippedSubTracks = [];
  let subtitleCodec = null;

  if (requestedSubTracks.length > 0) {
    if (['webm', 'avi', 'gif'].includes(fmt)) {
      warnings.push(`${fmt.toUpperCase()} does not reliably support soft subtitle tracks; skipped ${requestedSubTracks.length} subtitle track(s).`);
      skippedSubTracks.push(...requestedSubTracks);
    } else if (fmt === 'mp4' || fmt === 'mov' || fmt === 'm4v') {
      subtitleCodec = 'mov_text';
      for (const reqSub of requestedSubTracks) {
        const subMeta = allSubStreams.find((s) =>
          s.index === reqSub || String(s.streamIndex) === reqSub || (s.language && s.language.toLowerCase() === reqSub.toLowerCase())
        );
        if (subMeta && subMeta.codec && !isTextSubtitleCodec(subMeta.codec)) {
          skippedSubTracks.push(reqSub);
          warnings.push(`Skipped bitmap subtitle track ${reqSub} (${subMeta.codec.toUpperCase()}): MP4 mov_text only supports text subtitles; use MKV or burn-in instead.`);
        } else {
          mappedSubTracks.push(reqSub);
        }
      }
    } else {
      subtitleCodec = 'copy';
      mappedSubTracks.push(...requestedSubTracks);
    }
  }

  return {
    targetFormat: fmt,
    isAudioOnly,
    hasVideo,
    hasSourceAudio,
    attachedPictureCount: attachedCount,
    browserCompatible,
    faststart,
    preserveMetadata,
    isTrimEnabled,
    isBurnSubtitles,
    hasVideoFilters,
    videoPlan: {
      action: videoAction,
      codec: resolvedVideoCodec,
      encoder: videoEncoder,
      crf: crfValue,
      preset: videoPreset,
      bitrateKbps: videoBitrateKbps,
      pixelFormat,
      dimensions,
      fps: (targetFps && Number.isFinite(targetFps) && targetFps > 0) ? targetFps : null,
      hwAccel: isHwAccel
    },
    audioPlan: {
      action: audioAction,
      codec: resolvedAudioCodec,
      encoder: audioEncoder,
      profile: (audioAction === 'transcode' && resolvedAudioCodec === 'aac') ? 'aac_low' : null,
      bitrateKbps: audioBitrateKbps,
      qualityPreset: aQualityKey,
      sampleRate,
      channels,
      volumeGain,
      audioFilter,
      downmixedToStereo,
      mappedTrackIndices,
      compatibilityAutoTranscoded
    },
    subtitlePlan: {
      mode: isBurnSubtitles ? 'burn' : 'keep',
      mappedTracks: mappedSubTracks,
      skippedTracks: skippedSubTracks,
      codec: mappedSubTracks.length > 0 ? subtitleCodec : null
    },
    warnings
  };
}

/**
 * Verifies a converted output media file using FFprobe/analyzeMedia.
 */
async function verifyConvertedOutput(outputPath, {
  analyzeMediaFn = null,
  expectVideo = true,
  expectAudio = true,
  expectedVideoCodec = null,
  expectedAudioCodec = null,
  expectedChannels = null,
  expectedSampleRate = null,
  expectedAudioTracksCount = null,
  expectedSubtitleTracksCount = null,
  targetFormat = null
} = {}) {
  if (!outputPath || !fs.existsSync(outputPath)) {
    return { valid: false, errors: ['Converted output file does not exist.'], warnings: [] };
  }

  let fileSize = 0;
  try {
    fileSize = fs.statSync(outputPath).size;
  } catch (_) {}
  if (fileSize <= 0) {
    return { valid: false, size: 0, errors: ['Converted output file is empty (0 bytes).'], warnings: [] };
  }

  const fmt = (targetFormat || path.extname(outputPath).replace('.', '')).toLowerCase();
  if (fmt === 'gif') {
    return { valid: true, size: fileSize, hasVideo: true, hasAudio: false, browserPlayable: true, warnings: [], errors: [] };
  }

  let meta = null;
  if (typeof analyzeMediaFn === 'function') {
    meta = await analyzeMediaFn(outputPath).catch(() => null);
  }
  if (!meta) {
    const ffprobe = resolveToolExecutable('ffprobe');
    try {
      const { stdout } = await execFileAsync(ffprobe, [
        '-v', 'quiet',
        '-print_format', 'json',
        '-show_format',
        '-show_streams',
        outputPath
      ], { timeout: 10000 });
      const parsed = JSON.parse(stdout);
      const streams = parsed.streams || [];
      const realVideoStreams = streams.filter((s) => s.codec_type === 'video' && !(s.disposition && s.disposition.attached_pic));
      const attachedPicStreams = streams.filter((s) => s.codec_type === 'video' && Boolean(s.disposition && s.disposition.attached_pic));
      const vStream = realVideoStreams[0] || null;
      const aStreams = streams.filter((s) => s.codec_type === 'audio');
      const sStreams = streams.filter((s) => s.codec_type === 'subtitle');
      meta = {
        duration: parseFloat(parsed.format?.duration || 0),
        hasVideo: Boolean(vStream),
        hasAudio: aStreams.length > 0,
        videoStreamCount: realVideoStreams.length,
        attachedPictureCount: attachedPicStreams.length,
        video: vStream ? {
          codec: vStream.codec_name,
          pixFmt: vStream.pix_fmt,
          width: vStream.width,
          height: vStream.height
        } : null,
        audioStreams: aStreams.map((a) => ({
          codec: a.codec_name,
          channels: a.channels,
          channelLayout: a.channel_layout || null,
          sampleRate: parseInt(a.sample_rate || 0, 10) || null,
          language: a.tags?.language || 'und'
        })),
        subtitleStreams: sStreams.map((sub) => ({
          codec: sub.codec_name,
          language: sub.tags?.language || 'und'
        }))
      };
    } catch (err) {
      return {
        valid: false,
        size: fileSize,
        errors: [`Post-conversion FFprobe verification failed: ${err.message}`],
        warnings: []
      };
    }
  }

  const warnings = [];
  const errors = [];
  const hasVideo = Boolean(meta.video || meta.hasVideo);
  const videoStreamCount = typeof meta.videoStreamCount === 'number' ? meta.videoStreamCount : (hasVideo ? 1 : 0);
  const audioStreams = Array.isArray(meta.audioStreams) ? meta.audioStreams : [];
  const subtitleStreams = Array.isArray(meta.subtitleStreams) ? meta.subtitleStreams : [];
  const hasAudio = audioStreams.length > 0 || Boolean(meta.hasAudio);
  const videoCodec = normalizeCodecAlias(meta.video?.codec);
  const primaryAudioCodec = normalizeCodecAlias(audioStreams[0]?.codec || meta.audio?.codec);
  const actualChannels = audioStreams[0]?.channels || null;
  const actualSampleRate = audioStreams[0]?.sampleRateHz || (typeof audioStreams[0]?.sampleRate === 'number' ? audioStreams[0].sampleRate : parseInt(audioStreams[0]?.sampleRate || 0, 10) || null);

  if (expectVideo && !hasVideo) {
    errors.push('Output file is missing expected video stream.');
  }
  if (videoStreamCount > 1) {
    warnings.push(`Output contains ${videoStreamCount} video streams (unexpected extra video stream).`);
  }
  if (expectAudio && !hasAudio) {
    errors.push('Output file is missing expected audio stream.');
  }
  if (!meta.duration || meta.duration <= 0) {
    warnings.push('Output media duration could not be verified as > 0 seconds.');
  }

  const expVid = expectedVideoCodec && expectedVideoCodec !== 'copy' && expectedVideoCodec !== 'none' ? normalizeCodecAlias(expectedVideoCodec) : null;
  if (hasVideo && expVid && videoCodec !== expVid) {
    warnings.push(`Expected video codec ${expVid.toUpperCase()}, found ${String(videoCodec || 'unknown').toUpperCase()}.`);
  }

  const expAud = expectedAudioCodec && expectedAudioCodec !== 'copy' && expectedAudioCodec !== 'none' ? normalizeCodecAlias(expectedAudioCodec) : null;
  if (hasAudio && expAud && primaryAudioCodec !== expAud) {
    warnings.push(`Expected audio codec ${expAud.toUpperCase()}, found ${String(primaryAudioCodec || 'unknown').toUpperCase()}.`);
  }
  if (hasAudio && expectedChannels && actualChannels && actualChannels !== expectedChannels) {
    warnings.push(`Expected ${expectedChannels} audio channel(s), found ${actualChannels}.`);
  }
  if (hasAudio && expectedSampleRate && actualSampleRate && actualSampleRate !== expectedSampleRate) {
    warnings.push(`Expected ${expectedSampleRate} Hz audio sample rate, found ${actualSampleRate} Hz.`);
  }
  if (expectedAudioTracksCount && audioStreams.length < expectedAudioTracksCount) {
    warnings.push(`Expected ${expectedAudioTracksCount} audio track(s), verified ${audioStreams.length}.`);
  }
  if (expectedSubtitleTracksCount && subtitleStreams.length < expectedSubtitleTracksCount) {
    warnings.push(`Expected ${expectedSubtitleTracksCount} subtitle track(s), verified ${subtitleStreams.length}.`);
  }

  const browserVideoOk = !hasVideo || isVideoCodecCompatibleWithContainer(videoCodec, fmt, { browserCompatible: true });
  const browserAudioOk = !hasAudio || isAudioCodecCompatibleWithContainer(primaryAudioCodec, fmt, { browserCompatible: true });
  const pixFmt = meta.video?.pixFmt || null;
  if (hasVideo && (fmt === 'mp4' || fmt === 'mov') && pixFmt && !['yuv420p', 'yuvj420p', 'nv12'].includes(pixFmt)) {
    warnings.push(`Pixel format ${pixFmt} in ${fmt.toUpperCase()} may not render in all web browsers (yuv420p recommended).`);
  }
  if (hasAudio && !browserAudioOk && (fmt === 'mp4' || fmt === 'mov' || fmt === 'webm')) {
    warnings.push(`Output audio codec (${String(primaryAudioCodec || '').toUpperCase()}) may not play with sound in web browsers.`);
  }

  return {
    valid: errors.length === 0,
    size: fileSize,
    hasVideo,
    videoStreamCount,
    hasAudio,
    videoCodec: videoCodec || null,
    pixelFormat: pixFmt,
    audioCodec: primaryAudioCodec || null,
    audioTracksCount: audioStreams.length,
    subtitleTracksCount: subtitleStreams.length,
    channels: actualChannels,
    channelLayout: audioStreams[0]?.channelLayout || null,
    sampleRate: actualSampleRate,
    duration: meta.duration || 0,
    browserPlayable: browserVideoOk && browserAudioOk,
    warnings,
    errors
  };
}

module.exports = {
  AUDIO_CONTAINERS,
  VIDEO_CONTAINERS,
  CONTAINER_RULES,
  TEXT_SUBTITLE_CODECS,
  VIDEO_QUALITY_PRESETS,
  AUDIO_QUALITY_BITRATES,
  isTextSubtitleCodec,
  parseVolumeMultiplier,
  resetEncoderCache,
  detectFfmpegEncoders,
  getCachedFfmpegEncoders,
  normalizeCodecAlias,
  isAudioCodecCompatibleWithContainer,
  isVideoCodecCompatibleWithContainer,
  resolveMediaConversionPlan,
  verifyConvertedOutput
};
