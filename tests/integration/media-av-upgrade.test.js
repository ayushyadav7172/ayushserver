'use strict';

const { test, describe, before, after } = require('node:test');
const assert = require('node:assert/strict');
const http = require('http');
const path = require('path');
const fs = require('fs');
const { execFileSync } = require('child_process');
const {
  app,
  databaseManager,
  queueManager,
  cleanupManager,
  backupManager,
  buildDynamicFfmpegArgs,
  detectFfmpegEncoders,
  resolveMediaConversionPlan,
  verifyConvertedOutput
} = require('../../server');
const {
  isAudioCodecCompatibleWithContainer,
  isVideoCodecCompatibleWithContainer
} = require('../../utils/ffmpegMediaHelper');
const { resolveToolExecutable } = require('../../utils/nativeTools');

function runFfprobe(filePath) {
  const ffprobe = resolveToolExecutable('ffprobe');
  const out = execFileSync(ffprobe, [
    '-v', 'quiet',
    '-print_format', 'json',
    '-show_format',
    '-show_streams',
    filePath
  ], { encoding: 'utf8', timeout: 15000 });
  return JSON.parse(out);
}

describe('Media Studio A/V Upgrade: Independent Video/Audio Controls & Compatibility', () => {
  let server;
  let baseUrl;
  const fixtureDir = path.join(__dirname, '..', '..', 'uploads', `av_test_${Date.now()}`);

  const fixtures = {};
  const generatedOutputs = [];

  before(async () => {
    fs.mkdirSync(fixtureDir, { recursive: true });
    const ffmpeg = resolveToolExecutable('ffmpeg');

    // 1. MKV with H.264 + AC3 audio
    fixtures.mkvH264Ac3 = path.join(fixtureDir, 'src_h264_ac3.mkv');
    execFileSync(ffmpeg, [
      '-f', 'lavfi', '-i', 'testsrc=duration=1.5:size=320x240:rate=24',
      '-f', 'lavfi', '-i', 'sine=frequency=440:duration=1.5',
      '-c:v', 'libx264', '-pix_fmt', 'yuv420p',
      '-c:a', 'ac3', '-b:a', '192k',
      '-y', fixtures.mkvH264Ac3
    ], { stdio: 'ignore' });

    // 2. MKV with HEVC + DTS (dca) audio
    fixtures.mkvHevcDts = path.join(fixtureDir, 'src_hevc_dts.mkv');
    execFileSync(ffmpeg, [
      '-f', 'lavfi', '-i', 'testsrc=duration=1.5:size=320x240:rate=24',
      '-f', 'lavfi', '-i', 'sine=frequency=660:duration=1.5',
      '-c:v', 'libx265', '-preset', 'ultrafast',
      '-c:a', 'dca', '-strict', '-2', '-ac', '2',
      '-y', fixtures.mkvHevcDts
    ], { stdio: 'ignore' });

    // 3. MP4 with H.264 + AAC
    fixtures.mp4Aac = path.join(fixtureDir, 'src_h264_aac.mp4');
    execFileSync(ffmpeg, [
      '-f', 'lavfi', '-i', 'testsrc=duration=1.5:size=320x240:rate=30',
      '-f', 'lavfi', '-i', 'sine=frequency=523:duration=1.5',
      '-c:v', 'libx264', '-pix_fmt', 'yuv420p',
      '-c:a', 'aac', '-profile:a', 'aac_low', '-b:a', '128k',
      '-movflags', '+faststart',
      '-y', fixtures.mp4Aac
    ], { stdio: 'ignore' });

    // 4. MKV with Multi-Audio (Track 1: eng AAC, Track 2: jpn AC3)
    fixtures.mkvMultiAudio = path.join(fixtureDir, 'src_multi_audio.mkv');
    execFileSync(ffmpeg, [
      '-f', 'lavfi', '-i', 'testsrc=duration=1.5:size=320x240:rate=24',
      '-f', 'lavfi', '-i', 'sine=frequency=440:duration=1.5',
      '-f', 'lavfi', '-i', 'sine=frequency=880:duration=1.5',
      '-map', '0:v', '-map', '1:a', '-map', '2:a',
      '-c:v', 'libx264', '-pix_fmt', 'yuv420p',
      '-c:a:0', 'aac', '-metadata:s:a:0', 'language=eng',
      '-c:a:1', 'ac3', '-metadata:s:a:1', 'language=jpn',
      '-y', fixtures.mkvMultiAudio
    ], { stdio: 'ignore' });

    // 5. Video without audio
    fixtures.mp4NoAudio = path.join(fixtureDir, 'src_no_audio.mp4');
    execFileSync(ffmpeg, [
      '-f', 'lavfi', '-i', 'testsrc=duration=1.5:size=320x240:rate=24',
      '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-an',
      '-y', fixtures.mp4NoAudio
    ], { stdio: 'ignore' });

    // 6. Audio-only MP3
    fixtures.audioMp3 = path.join(fixtureDir, 'src_audio.mp3');
    execFileSync(ffmpeg, [
      '-f', 'lavfi', '-i', 'sine=frequency=440:duration=2.0',
      '-c:a', 'libmp3lame', '-b:a', '192k',
      '-y', fixtures.audioMp3
    ], { stdio: 'ignore' });

    // 7. MKV with H.264 + AAC 5.1
    fixtures.mkvAac51 = path.join(fixtureDir, 'src_aac51.mkv');
    execFileSync(ffmpeg, [
      '-f', 'lavfi', '-i', 'testsrc=duration=1.5:size=320x240:rate=24',
      '-f', 'lavfi', '-i', 'sine=frequency=440:duration=1.5',
      '-filter_complex', '[1:a]pan=5.1|FL=c0|FR=c0|FC=c0|LFE=0.5*c0|BL=c0|BR=c0[a51]',
      '-map', '0:v', '-map', '[a51]',
      '-c:v', 'libx264', '-pix_fmt', 'yuv420p',
      '-c:a', 'aac', '-b:a', '256k',
      '-y', fixtures.mkvAac51
    ], { stdio: 'ignore' });

    // 8. MKV with H.264 + AC3 5.1 & multiple SRT subtitle tracks
    fixtures.mkvAc351Subs = path.join(fixtureDir, 'src_ac351_subs.mkv');
    const sub1 = path.join(fixtureDir, 'sub1.srt');
    const sub2 = path.join(fixtureDir, 'sub2.srt');
    fs.writeFileSync(sub1, '1\n00:00:00,000 --> 00:00:01,200\nEnglish subtitle line\n');
    fs.writeFileSync(sub2, '1\n00:00:00,000 --> 00:00:01,200\nHindi subtitle line\n');
    execFileSync(ffmpeg, [
      '-f', 'lavfi', '-i', 'testsrc=duration=1.5:size=320x240:rate=24',
      '-f', 'lavfi', '-i', 'sine=frequency=440:duration=1.5',
      '-i', sub1,
      '-i', sub2,
      '-filter_complex', '[1:a]pan=5.1|FL=c0|FR=c0|FC=c0|LFE=0.5*c0|BL=c0|BR=c0[a51]',
      '-map', '0:v', '-map', '[a51]', '-map', '2:s', '-map', '3:s',
      '-c:v', 'libx264', '-pix_fmt', 'yuv420p',
      '-c:a', 'ac3', '-b:a', '384k',
      '-c:s', 'subrip',
      '-metadata:s:s:0', 'language=eng',
      '-metadata:s:s:1', 'language=hin',
      '-y', fixtures.mkvAc351Subs
    ], { stdio: 'ignore' });

    // 9. MKV with HEVC + DTS 5.1
    fixtures.mkvHevcDts51 = path.join(fixtureDir, 'src_hevc_dts51.mkv');
    execFileSync(ffmpeg, [
      '-f', 'lavfi', '-i', 'testsrc=duration=1.5:size=320x240:rate=24',
      '-f', 'lavfi', '-i', 'sine=frequency=520:duration=1.5',
      '-filter_complex', '[1:a]pan=5.1|FL=c0|FR=c0|FC=c0|LFE=0.5*c0|BL=c0|BR=c0[a51]',
      '-map', '0:v', '-map', '[a51]',
      '-c:v', 'libx265', '-preset', 'ultrafast',
      '-c:a', 'dca', '-strict', '-2',
      '-y', fixtures.mkvHevcDts51
    ], { stdio: 'ignore' });

    // 10. MP4 with 1 H.264 video + 5.1 AAC + 2nd audio + PNG attached cover art (reproduces #0:v? bug!)
    fixtures.mp4WithCoverArt = path.join(fixtureDir, 'src_cover_art_51.mp4');
    const coverPng = path.join(fixtureDir, 'cover.png');
    execFileSync(ffmpeg, [
      '-f', 'lavfi', '-i', 'color=c=blue:s=160x160:d=0.1',
      '-frames:v', '1',
      '-y', coverPng
    ], { stdio: 'ignore' });
    execFileSync(ffmpeg, [
      '-f', 'lavfi', '-i', 'testsrc=duration=1.5:size=320x240:rate=24',
      '-f', 'lavfi', '-i', 'sine=frequency=440:duration=1.5',
      '-f', 'lavfi', '-i', 'sine=frequency=880:duration=1.5',
      '-i', coverPng,
      '-filter_complex', '[1:a]pan=5.1|FL=c0|FR=c0|FC=c0|LFE=0.5*c0|BL=c0|BR=c0[a51]',
      '-map', '0:v', '-map', '[a51]', '-map', '2:a', '-map', '3:v',
      '-c:v:0', 'libx264', '-pix_fmt', 'yuv420p',
      '-c:v:1', 'copy', '-disposition:v:1', 'attached_pic',
      '-c:a:0', 'aac', '-b:a:0', '256k', '-metadata:s:a:0', 'language=eng', '-metadata:s:a:0', 'handler_name=Main Surround',
      '-c:a:1', 'aac', '-b:a:1', '128k', '-metadata:s:a:1', 'language=jpn', '-metadata:s:a:1', 'handler_name=Alt Stereo',
      '-y', fixtures.mp4WithCoverArt
    ], { stdio: 'ignore' });

    // 11. MKV with 1 H.264 video + 2 audio tracks + 3 SRT subtitle tracks
    fixtures.mkvMultiAudio3Subs = path.join(fixtureDir, 'src_1v_2a_3s.mkv');
    const sub3 = path.join(fixtureDir, 'sub3.srt');
    fs.writeFileSync(sub3, '1\n00:00:00,000 --> 00:00:01,200\nSpanish subtitle line\n');
    execFileSync(ffmpeg, [
      '-f', 'lavfi', '-i', 'testsrc=duration=1.5:size=320x240:rate=24',
      '-f', 'lavfi', '-i', 'sine=frequency=440:duration=1.5',
      '-f', 'lavfi', '-i', 'sine=frequency=660:duration=1.5',
      '-i', sub1, '-i', sub2, '-i', sub3,
      '-map', '0:v', '-map', '1:a', '-map', '2:a', '-map', '3:s', '-map', '4:s', '-map', '5:s',
      '-c:v', 'libx264', '-pix_fmt', 'yuv420p',
      '-c:a', 'aac',
      '-c:s', 'subrip',
      '-metadata:s:a:0', 'language=eng', '-metadata:s:a:1', 'language=hin',
      '-metadata:s:s:0', 'language=eng', '-metadata:s:s:1', 'language=hin', '-metadata:s:s:2', 'language=spa',
      '-y', fixtures.mkvMultiAudio3Subs
    ], { stdio: 'ignore' });

    server = http.createServer(app);
    await new Promise((resolve) => {
      server.listen(0, '127.0.0.1', () => {
        baseUrl = `http://127.0.0.1:${server.address().port}`;
        resolve();
      });
    });
  });

  after(async () => {
    if (cleanupManager && typeof cleanupManager.stopScheduler === 'function') cleanupManager.stopScheduler();
    if (backupManager && typeof backupManager.stopScheduler === 'function') backupManager.stopScheduler();
    if (queueManager && typeof queueManager.shutdown === 'function') queueManager.shutdown();

    for (const p of generatedOutputs) {
      if (p && fs.existsSync(p)) {
        try { fs.unlinkSync(p); } catch (_) {}
      }
    }
    if (fs.existsSync(fixtureDir)) {
      try { fs.rmSync(fixtureDir, { recursive: true, force: true }); } catch (_) {}
    }

    if (server) {
      if (typeof server.closeAllConnections === 'function') {
        server.closeAllConnections();
      }
      await new Promise((r) => server.close(r));
    }
  });

  async function apiGet(route) {
    const res = await fetch(`${baseUrl}${route}`, { headers: { 'Connection': 'close' } });
    const data = await res.json().catch(() => null);
    return { status: res.status, data, res };
  }

  async function apiPost(route, body) {
    const res = await fetch(`${baseUrl}${route}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Connection': 'close' },
      body: JSON.stringify(body)
    });
    const data = await res.json().catch(() => null);
    return { status: res.status, data };
  }

  async function runDirectAndAwaitCompletion(body) {
    const post = await apiPost('/api/process-direct', body);
    assert.equal(post.status, 200, `process-direct failed: ${JSON.stringify(post.data)}`);
    assert.equal(post.data.success, true);
    const jobId = post.data.jobId;
    if (post.data.outputPath) generatedOutputs.push(post.data.outputPath);

    let job = null;
    for (let i = 0; i < 120; i++) {
      await new Promise((r) => setTimeout(r, 200));
      const polled = await apiGet('/api/current-job');
      job = databaseManager.getJob(jobId);
      if (job && (job.status === 'completed' || job.status === 'failed' || job.status === 'cancelled')) {
        break;
      }
      if (polled.data?.activeJob?.jobId === jobId && polled.data.activeJob.status === 'completed') {
        job = polled.data.activeJob;
        break;
      }
    }

    assert.ok(job, `Job ${jobId} did not exist`);
    assert.equal(job.status, 'completed', `Job ${jobId} finished with status=${job.status}, error=${job.error}`);
    return { post: post.data, job };
  }

  test('Unit: Container & browser compatibility matrix and dynamic encoder detection', async () => {
    const caps = await detectFfmpegEncoders();
    assert.equal(caps.probed, true);
    assert.equal(caps.video.h264.available, true);
    assert.equal(caps.audio.aac.available, true);

    assert.equal(isAudioCodecCompatibleWithContainer('aac', 'mp4', { browserCompatible: true }), true);
    assert.equal(isAudioCodecCompatibleWithContainer('mp3', 'mp4', { browserCompatible: true }), true);
    assert.equal(isAudioCodecCompatibleWithContainer('ac3', 'mp4', { browserCompatible: true }), false);
    assert.equal(isAudioCodecCompatibleWithContainer('dts', 'mp4', { browserCompatible: true }), false);
    assert.equal(isVideoCodecCompatibleWithContainer('h264', 'mp4', { browserCompatible: true }), true);
    assert.equal(isVideoCodecCompatibleWithContainer('hevc', 'mp4', { browserCompatible: true }), false);

    // Build plan checks for MKV AC3 -> MP4 even if lossless was requested
    const plan = resolveMediaConversionPlan({
      inputPath: '/sdcard/movie.mkv',
      targetFormat: 'mp4',
      operations: { format: { format: 'mp4' } },
      mediaInfo: {
        hasVideo: true,
        hasAudio: true,
        video: { codec: 'h264', width: 1280, height: 720 },
        audioStreams: [{ index: '0:1', streamIndex: 1, codec: 'ac3', channels: 2 }]
      },
      isLosslessCopy: true,
      capabilities: caps
    });
    assert.equal(plan.videoPlan.action, 'copy');
    assert.equal(plan.audioPlan.action, 'transcode');
    assert.equal(plan.audioPlan.codec, 'aac');
    assert.equal(plan.audioPlan.profile, 'aac_low');
    assert.equal(plan.audioPlan.compatibilityAutoTranscoded, true);
    assert.ok(plan.warnings.some((w) => /AC3/i.test(w)));

    const args = buildDynamicFfmpegArgs({
      inputPath: '/sdcard/movie.mkv',
      operations: {
        format: { format: 'mp4' },
        video: { enabled: true, codec: 'h264', fps: '30', crf: 21 },
        audio: { enabled: true, codec: 'aac', bitrate: '160k', sampleRate: '48000', channels: 'stereo', volume: '1.25' }
      },
      mediaInfo: {
        hasVideo: true,
        hasAudio: true,
        video: { codec: 'h264', width: 1280, height: 720 },
        audioStreams: [{ index: '0:1', streamIndex: 1, codec: 'ac3', channels: 2 }]
      },
      outputPath: '/sdcard/movie_out.mp4',
      capabilities: caps
    });
    assert.ok(args.includes('libx264'));
    assert.ok(args.includes('yuv420p'));
    assert.ok(args.includes('+faststart'));
    assert.ok(args.includes('aac_low'));
    assert.ok(args.includes('160k'));
    assert.ok(args.includes('48000'));
    assert.ok(args.some((a) => a.includes('volume=1.25')));
    assert.ok(args.some((a) => a.includes('alimiter=limit=0.98')));
  });

  test('API: GET /api/ffmpeg/capabilities reports available encoders & container rules', async () => {
    const { status, data } = await apiGet('/api/ffmpeg/capabilities');
    assert.equal(status, 200);
    assert.equal(data.success, true);
    assert.equal(data.encoders.video.h264.available, true);
    assert.equal(data.encoders.audio.aac.available, true);
    assert.ok(data.containers.mp4.browserAudioCodecs.includes('aac'));
    assert.ok(!data.containers.mp4.browserAudioCodecs.includes('ac3'));
  });

  test('Scenario 1: MKV (H.264 + AC3) -> MP4 auto-transcodes AC3 to browser-safe AAC-LC with faststart', async () => {
    const { post } = await runDirectAndAwaitCompletion({
      filePath: fixtures.mkvH264Ac3,
      operations: {
        format: { enabled: true, format: 'mp4' },
        isLosslessCopy: true
      }
    });

    assert.ok(post.warnings.some((w) => /AC3/i.test(w)));
    const probe = runFfprobe(post.outputPath);
    const v = probe.streams.find((s) => s.codec_type === 'video');
    const a = probe.streams.find((s) => s.codec_type === 'audio');
    assert.equal(v.codec_name, 'h264');
    assert.equal(v.pix_fmt, 'yuv420p');
    assert.equal(a.codec_name, 'aac');
    assert.equal(a.profile, 'LC');

    const verified = await verifyConvertedOutput(post.outputPath, { targetFormat: 'mp4' });
    assert.equal(verified.valid, true);
    assert.equal(verified.browserPlayable, true);
  });

  test('Scenario 2: MKV (HEVC + DTS) -> browser-compatible MP4 converts both video (H.264 yuv420p) and audio (AAC)', async () => {
    const { post } = await runDirectAndAwaitCompletion({
      filePath: fixtures.mkvHevcDts,
      operations: {
        format: { enabled: true, format: 'mp4' },
        output: { browserCompatible: true, faststart: true },
        isLosslessCopy: true
      }
    });

    const probe = runFfprobe(post.outputPath);
    const v = probe.streams.find((s) => s.codec_type === 'video');
    const a = probe.streams.find((s) => s.codec_type === 'audio');
    assert.equal(v.codec_name, 'h264');
    assert.equal(v.pix_fmt, 'yuv420p');
    assert.equal(a.codec_name, 'aac');

    const verified = await verifyConvertedOutput(post.outputPath, { targetFormat: 'mp4' });
    assert.equal(verified.browserPlayable, true);
  });

  test('Scenario 3: MP4 (AAC) -> MP4 smart copy and range streaming MIME headers', async () => {
    const { post } = await runDirectAndAwaitCompletion({
      filePath: fixtures.mp4Aac,
      operations: {
        format: { enabled: true, format: 'mp4' },
        isLosslessCopy: true
      }
    });

    const probe = runFfprobe(post.outputPath);
    assert.equal(probe.streams.find((s) => s.codec_type === 'video').codec_name, 'h264');
    assert.equal(probe.streams.find((s) => s.codec_type === 'audio').codec_name, 'aac');

    // Verify HTTP 206 range request + Content-Type video/mp4 (even when requested end exceeds file size)
    const rangeRes = await fetch(`${baseUrl}/api/stream-file?path=${encodeURIComponent(post.outputPath)}`, {
      headers: { 'Range': 'bytes=0-99999999', 'Connection': 'close' }
    });
    assert.equal(rangeRes.status, 206);
    assert.equal(rangeRes.headers.get('content-type'), 'video/mp4');
    assert.equal(rangeRes.headers.get('accept-ranges'), 'bytes');
    const buf = await rangeRes.arrayBuffer();
    assert.ok(buf.byteLength > 0);
  });

  test('Scenario 4: Multi-audio video preserves tracks & language metadata or isolates chosen track', async () => {
    // 4a: Keep all tracks -> both streams preserved, AC3 auto-transcoded to AAC, languages kept
    const { post: allPost } = await runDirectAndAwaitCompletion({
      filePath: fixtures.mkvMultiAudio,
      operations: {
        format: { enabled: true, format: 'mp4' }
      }
    });
    const probeAll = runFfprobe(allPost.outputPath);
    const allAud = probeAll.streams.filter((s) => s.codec_type === 'audio');
    assert.equal(allAud.length, 2);
    assert.equal(allAud[0].codec_name, 'aac');
    assert.equal(allAud[1].codec_name, 'aac');
    assert.equal(allAud[0].tags?.language, 'eng');
    assert.equal(allAud[1].tags?.language, 'jpn');

    // 4b: Select only Japanese track ('0:2')
    const { post: singlePost } = await runDirectAndAwaitCompletion({
      filePath: fixtures.mkvMultiAudio,
      operations: {
        format: { enabled: true, format: 'mp4' }
      },
      audioTracks: ['0:2']
    });
    const probeSingle = runFfprobe(singlePost.outputPath);
    const singleAud = probeSingle.streams.filter((s) => s.codec_type === 'audio');
    assert.equal(singleAud.length, 1);
    assert.equal(singleAud[0].codec_name, 'aac');
    assert.equal(singleAud[0].tags?.language, 'jpn');
  });

  test('Scenario 5: Video without audio handles missing audio cleanly and emits clear warning', async () => {
    const { post } = await runDirectAndAwaitCompletion({
      filePath: fixtures.mp4NoAudio,
      operations: {
        format: { enabled: true, format: 'mp4' },
        video: { enabled: true, codec: 'h264', crf: 24 }
      }
    });
    assert.ok(post.warnings.some((w) => /no audio stream/i.test(w)));
    const probe = runFfprobe(post.outputPath);
    assert.equal(probe.streams.some((s) => s.codec_type === 'video'), true);
    assert.equal(probe.streams.some((s) => s.codec_type === 'audio'), false);
  });

  test('Scenario 6: Audio-only MP3 to AAC/M4A & Opus conversions', async () => {
    const { post: m4aPost } = await runDirectAndAwaitCompletion({
      filePath: fixtures.audioMp3,
      operations: {
        format: { enabled: true, format: 'm4a' },
        audioOnly: { enabled: true },
        audio: { enabled: true, codec: 'aac', bitrate: '192k', sampleRate: '48000', channels: 'stereo' }
      }
    });
    const probeM4a = runFfprobe(m4aPost.outputPath);
    assert.equal(probeM4a.streams.some((s) => s.codec_type === 'video'), false);
    const m4aAud = probeM4a.streams.find((s) => s.codec_type === 'audio');
    assert.equal(m4aAud.codec_name, 'aac');
    assert.equal(m4aAud.sample_rate, '48000');

    const { post: opusPost } = await runDirectAndAwaitCompletion({
      filePath: fixtures.audioMp3,
      operations: {
        format: { enabled: true, format: 'opus' },
        audioOnly: { enabled: true },
        audio: { enabled: true, codec: 'opus', bitrate: '128k' }
      }
    });
    const probeOpus = runFfprobe(opusPost.outputPath);
    assert.equal(probeOpus.streams.find((s) => s.codec_type === 'audio').codec_name, 'opus');
    const opusStreamRes = await fetch(`${baseUrl}/api/stream-file?path=${encodeURIComponent(opusPost.outputPath)}`, {
      headers: { 'Connection': 'close' }
    });
    assert.equal(opusStreamRes.headers.get('content-type'), 'audio/opus');
  });

  test('Scenarios 7 & 9: Changing audio bitrate/channels/sample rate independently leaves video unchanged', async () => {
    // Low bitrate Mono 22050Hz with lossless video copy on MP4
    const { post: lowAud } = await runDirectAndAwaitCompletion({
      filePath: fixtures.mp4Aac,
      operations: {
        format: { enabled: true, format: 'mp4' },
        video: { enabled: true, codec: 'copy' },
        audio: { enabled: true, codec: 'aac', bitrate: '64k', sampleRate: '22050', channels: 'mono' },
        isLosslessCopy: true
      }
    });
    const pLow = runFfprobe(lowAud.outputPath);
    const aLow = pLow.streams.find((s) => s.codec_type === 'audio');
    const vLow = pLow.streams.find((s) => s.codec_type === 'video');
    assert.equal(vLow.codec_name, 'h264');
    assert.equal(aLow.channels, 1);
    assert.equal(aLow.sample_rate, '22050');

    // High bitrate Stereo 48000Hz with exact same video copy
    const { post: highAud } = await runDirectAndAwaitCompletion({
      filePath: fixtures.mp4Aac,
      operations: {
        format: { enabled: true, format: 'mp4' },
        video: { enabled: true, codec: 'copy' },
        audio: { enabled: true, codec: 'aac', bitrate: '256k', sampleRate: '48000', channels: 'stereo' },
        isLosslessCopy: true
      }
    });
    const pHigh = runFfprobe(highAud.outputPath);
    const aHigh = pHigh.streams.find((s) => s.codec_type === 'audio');
    const vHigh = pHigh.streams.find((s) => s.codec_type === 'video');
    assert.equal(vHigh.codec_name, 'h264');
    assert.equal(aHigh.channels, 2);
    assert.equal(aHigh.sample_rate, '48000');
    assert.ok(parseInt(aHigh.bit_rate, 10) > parseInt(aLow.bit_rate, 10), `Expected high bitrate (${aHigh.bit_rate}) > low (${aLow.bit_rate})`);
  });

  test('Scenario 8: Changing video quality/resolution/FPS while audio settings remain identical', async () => {
    const fixedAudio = { enabled: true, codec: 'aac', bitrate: '128k', sampleRate: '44100', channels: 'stereo' };
    const { post: resSmall } = await runDirectAndAwaitCompletion({
      filePath: fixtures.mkvH264Ac3,
      operations: {
        format: { enabled: true, format: 'mp4' },
        video: { enabled: true, codec: 'h264', qualityPreset: 'low', resolution: '360p', fps: '24' },
        audio: fixedAudio
      }
    });
    const pSmall = runFfprobe(resSmall.outputPath);
    const vSmall = pSmall.streams.find((s) => s.codec_type === 'video');
    const aSmall = pSmall.streams.find((s) => s.codec_type === 'audio');
    assert.equal(vSmall.height, 360);
    assert.equal(aSmall.codec_name, 'aac');
    assert.equal(aSmall.sample_rate, '44100');
    assert.equal(aSmall.channels, 2);

    const { post: resLarge } = await runDirectAndAwaitCompletion({
      filePath: fixtures.mkvH264Ac3,
      operations: {
        format: { enabled: true, format: 'mp4' },
        video: { enabled: true, codec: 'h264', qualityPreset: 'very_high', resolution: '720p', fps: '30' },
        audio: fixedAudio
      }
    });
    const pLarge = runFfprobe(resLarge.outputPath);
    const vLarge = pLarge.streams.find((s) => s.codec_type === 'video');
    const aLarge = pLarge.streams.find((s) => s.codec_type === 'audio');

    assert.equal(vLarge.height, 720);
    assert.equal(aLarge.codec_name, 'aac');
    assert.equal(aLarge.sample_rate, '44100');
    assert.equal(aLarge.channels, 2);
  });

  test('Scenario 10: 5.1 AAC, AC3 5.1, and HEVC+DTS 5.1 downmix to Stereo AAC-LC 48kHz in Browser Safe MP4', async () => {
    for (const srcPath of [fixtures.mkvAac51, fixtures.mkvAc351Subs, fixtures.mkvHevcDts51]) {
      const { post } = await runDirectAndAwaitCompletion({
        filePath: srcPath,
        operations: {
          format: { enabled: true, format: 'mp4' },
          output: { browserCompatible: true, faststart: true },
          isLosslessCopy: true
        }
      });
      const probe = runFfprobe(post.outputPath);
      const v = probe.streams.find((s) => s.codec_type === 'video');
      const a = probe.streams.find((s) => s.codec_type === 'audio');
      assert.equal(v.codec_name, 'h264');
      assert.equal(v.pix_fmt, 'yuv420p');
      assert.equal(a.codec_name, 'aac');
      assert.equal(a.profile, 'LC');
      assert.equal(a.channels, 2);
      assert.equal(a.sample_rate, '48000');
      assert.ok(post.warnings.some((w) => /downmix/i.test(w)));
    }
  });

  test('Scenario 11: Multi-Audio Browser Safe MP4 selects single default/chosen track vs MKV preserves all', async () => {
    // Browser Safe MP4 singleDefaultTrackOnly with chosen alternative track 0:2 (jpn)
    const { post: safeMp4 } = await runDirectAndAwaitCompletion({
      filePath: fixtures.mkvMultiAudio,
      operations: {
        format: { enabled: true, format: 'mp4' },
        output: { browserCompatible: true, singleDefaultAudioOnly: true },
        audio: { enabled: true, codec: 'aac', bitrate: '192k', sampleRate: '48000', channels: 'stereo', defaultTrack: '0:2', singleDefaultTrackOnly: true }
      },
      audioTracks: ['0:1', '0:2']
    });
    const pSafe = runFfprobe(safeMp4.outputPath);
    const aSafe = pSafe.streams.filter((s) => s.codec_type === 'audio');
    assert.equal(aSafe.length, 1);
    assert.equal(aSafe[0].tags?.language, 'jpn');
    assert.ok(safeMp4.warnings.some((w) => /primary audio track/i.test(w)));

    // MKV preserves both selected tracks + language metadata
    const { post: mkvOut } = await runDirectAndAwaitCompletion({
      filePath: fixtures.mkvMultiAudio,
      operations: {
        format: { enabled: true, format: 'mkv' },
        audio: { enabled: true, codec: 'aac', bitrate: '192k' }
      },
      audioTracks: ['0:1', '0:2']
    });
    const pMkv = runFfprobe(mkvOut.outputPath);
    const aMkv = pMkv.streams.filter((s) => s.codec_type === 'audio');
    assert.equal(aMkv.length, 2);
    assert.equal(aMkv[0].tags?.language, 'eng');
    assert.equal(aMkv[1].tags?.language, 'jpn');
  });

  test('Scenario 12: Multi-subtitle SRT preservation (mov_text in MP4) & Volume adjustment with limiter', async () => {
    const { post } = await runDirectAndAwaitCompletion({
      filePath: fixtures.mkvAc351Subs,
      operations: {
        format: { enabled: true, format: 'mp4' },
        output: { browserCompatible: true },
        audio: { enabled: true, codec: 'aac', bitrate: '192k', sampleRate: '48000', channels: 'stereo', volume: '1.5' }
      },
      subtitleConfig: {
        mode: 'keep',
        tracks: ['0:2', '0:3']
      }
    });
    assert.ok(post.commandString.includes('alimiter=limit=0.98'));
    const probe = runFfprobe(post.outputPath);
    const subs = probe.streams.filter((s) => s.codec_type === 'subtitle');
    assert.equal(subs.length, 2);
    assert.equal(subs[0].codec_name, 'mov_text');
    assert.equal(subs[0].tags?.language, 'eng');
    assert.equal(subs[1].tags?.language, 'hin');

    // Verify expectAudio validation flags missing audio strictly as valid=false
    const noAudioFailCheck = await verifyConvertedOutput(fixtures.mp4NoAudio, { expectVideo: true, expectAudio: true, targetFormat: 'mp4' });
    assert.equal(noAudioFailCheck.valid, false);
    assert.ok(noAudioFailCheck.errors.some((e) => /missing expected audio/i.test(e)));
  });

  test('Scenario 13: Attached PNG cover picture excluded via -map 0:V:0? (never re-encoded into 2nd video)', async () => {
    const analyze = await apiGet(`/api/analyze-media?path=${encodeURIComponent(fixtures.mp4WithCoverArt)}`);
    assert.equal(analyze.status, 200);
    assert.equal(analyze.data.videoStreamCount, 1);
    assert.equal(analyze.data.attachedPictureCount, 1);
    assert.equal(analyze.data.audioStreamCount, 2);
    assert.equal(analyze.data.audioStreams[0].title, 'Main Surround');

    const { post } = await runDirectAndAwaitCompletion({
      filePath: fixtures.mp4WithCoverArt,
      operations: {
        format: { enabled: true, format: 'mp4' },
        video: { enabled: true, codec: 'h264', resolution: '360p', crf: 24 },
        output: { browserCompatible: true, singleDefaultAudioOnly: true },
        audio: { enabled: true, codec: 'aac', bitrate: '192k', sampleRate: '48000', channels: 'stereo', singleDefaultTrackOnly: true }
      }
    });
    assert.ok(post.commandString.includes('0:V:0?'), `Expected uppercase V mapping, got: ${post.commandString}`);
    assert.ok(!post.commandString.includes('0:v?'));
    assert.ok(post.warnings.some((w) => /attached picture|cover-art/i.test(w)));

    const probe = runFfprobe(post.outputPath);
    const vStreams = probe.streams.filter((s) => s.codec_type === 'video' && !(s.disposition && s.disposition.attached_pic));
    const aStreams = probe.streams.filter((s) => s.codec_type === 'audio');
    assert.equal(vStreams.length, 1);
    assert.equal(vStreams[0].codec_name, 'h264');
    assert.equal(vStreams[0].pix_fmt, 'yuv420p');
    assert.equal(aStreams.length, 1);
    assert.equal(aStreams[0].codec_name, 'aac');
    assert.equal(aStreams[0].channels, 2);
  });

  test('Scenario 14: MKV (1 video, 2 audio, 3 subtitles) to MKV preserves all streams vs Remove Subtitles', async () => {
    const analyze = await apiGet(`/api/analyze-media?path=${encodeURIComponent(fixtures.mkvMultiAudio3Subs)}`);
    assert.equal(analyze.status, 200);
    assert.equal(analyze.data.videoStreamCount, 1);
    assert.equal(analyze.data.audioStreamCount, 2);
    assert.equal(analyze.data.subtitleStreamCount, 3);

    const { post: mkvFull } = await runDirectAndAwaitCompletion({
      filePath: fixtures.mkvMultiAudio3Subs,
      operations: {
        format: { enabled: true, format: 'mkv' },
        audio: { enabled: true, codec: 'aac', bitrate: '192k' }
      },
      audioTracks: ['0:1', '0:2'],
      subtitleConfig: { mode: 'keep', tracks: ['0:3', '0:4', '0:5'] }
    });
    const pFull = runFfprobe(mkvFull.outputPath);
    assert.equal(pFull.streams.filter((s) => s.codec_type === 'audio').length, 2);
    assert.equal(pFull.streams.filter((s) => s.codec_type === 'subtitle').length, 3);

    // Removing subtitles emits zero subtitle streams cleanly
    const { post: noSubs } = await runDirectAndAwaitCompletion({
      filePath: fixtures.mkvMultiAudio3Subs,
      operations: {
        format: { enabled: true, format: 'mp4' }
      },
      subtitleConfig: { mode: 'keep', tracks: [] }
    });
    const pNoSubs = runFfprobe(noSubs.outputPath);
    assert.equal(pNoSubs.streams.filter((s) => s.codec_type === 'subtitle').length, 0);
  });

  test('Scenario 15: Invalid/unsupported combinations return clear errors without misleading success', async () => {
    const badTrackRes = await apiPost('/api/process-direct', {
      filePath: fixtures.mkvMultiAudio,
      operations: { format: { enabled: true, format: 'mp4' } },
      audioTracks: ['0:99']
    });
    assert.equal(badTrackRes.status, 400);

    const noAudioExtract = await apiPost('/api/process-direct', {
      filePath: fixtures.mp4NoAudio,
      operations: { format: { enabled: true, format: 'mp3' }, audioOnly: { enabled: true } }
    });
    assert.equal(noAudioExtract.status, 400);

    const badTrim = await apiPost('/api/process-direct', {
      filePath: fixtures.mp4Aac,
      operations: { trim: { enabled: true, start: '00:00:05', end: '00:00:01' } }
    });
    assert.equal(badTrim.status, 400);
  });
});
