## AyushServer 2.0.1-dev5 (Stable)

- Dedicated full-screen Settings pages for Server tools, Connected devices, Battery protection, Auto-stop timer, Backup, Restore, Sync rollback, Media cache, and UI history and recovery.
- GitHub change preview is also a full-screen page. Back navigation and inline feedback replace the previous gray dialogs.
- AMOLED/dark and light-aware page surfaces and readable button colors.
- Connected HTTP clients show network hostname when available, otherwise a clearly labeled browser-reported device model/type or Unknown device; IP, active requests, outgoing bytes/s, last seen and path. No MAC collection or LAN scanning. The list does not include other hotspot/Wi-Fi clients that have not used the server.
- Bounded background name lookup only for private clients; refresh only while the list is visible.
- Existing WebUI, media player, RAW playback and file features preserved.

### Verification
- Full ARM64 debug and release build, Kotlin unit tests and WebUI player resume tests passed: https://github.com/ayushyadav7172/ayushserver/actions/runs/53015470945
- Android emulator (API 33, ultralite test variant) navigation smoke test passed, covering the new screens and return navigation: https://github.com/ayushyadav7172/ayushserver/actions/runs/53015470960
- APK signed offline using the existing release certificate; package com.ayushserver.studio, versionCode 52. Install over the earlier release without uninstalling.
- Real-device hotspot hostname availability and physical-phone theme appearance are not independently verified. OS backup/restore file pickers still appear when selecting files.

APK build and UI smoke workflows remain manual-only for routine pushes.
