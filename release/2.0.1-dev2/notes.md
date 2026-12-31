## AyushServer 2.0.1-dev2 — Stable

- Direct Raw remains the default, serving the original video bytes and quality without transcoding.
- Battery Saver avoids video re-encoding. Auto mode uses browser codec hints and bounds fallback resolution to 720p without upscaling.
- Compatible video can be copied instead of re-encoded; H.264 MediaCodec encoding is attempted where supported, with a software fallback limited to two threads.
- FFmpeg concurrency is limited to two active streams. Metadata and subtitle capture have time/size bounds; subtitle caching, seeking and background processing use less work.
- Sync remains available for WebUI changes. Android APK builds remain manually triggered.
- Version code 49, package com.ayushserver.studio, signed with the existing release certificate. Install over dev1 without uninstalling.

### Verification
- Full ARM64 build and Kotlin unit tests passed ([run](https://github.com/ayushyadav7172/ayushserver/actions/runs/52957677440)).
- Android emulator UltraLite UI smoke test passed ([run](https://github.com/ayushyadav7172/ayushserver/actions/runs/52957677503)).
- Local player checks: 43 mode, 2 hardware fallback, 5 subtitle overlap/seek, 5 URL checks passed.
- Desktop FFmpeg synthetic H.264, HEVC, VP9 and AV1 conversion/decode checks passed.
- APK signature v2/v3 verified and certificate matched dev1.

Actual power consumption, long-play memory usage and device-specific MediaCodec support need real Android device testing. A browser or device may still require transcoding for unsupported codecs.

Download **AyushServer-release.apk** below.
