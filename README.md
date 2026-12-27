# AyushServer SHTTPS — Android HTTP Server & FFmpeg Media Player

<p align="center">
  <img src="https://img.shields.io/badge/Version-v1.9.1--dev-blue?logo=android&logoColor=white" alt="Version">
  <img src="https://img.shields.io/badge/Engine-SHTTPS%20%3A5000-brightgreen" alt="SHTTPS">
  <img src="https://img.shields.io/badge/Media-FFmpeg%20%2B%20FFprobe-red?logo=ffmpeg&logoColor=white" alt="FFmpeg">
  <img src="https://img.shields.io/badge/Sync-GitHub%20Live%20UI-black?logo=github&logoColor=white" alt="GitHub Sync">
  <img src="https://img.shields.io/badge/License-MIT%20%2F%20LGPL--2.1-blue.svg" alt="License">
</p>

**AyushServer SHTTPS** is a lightweight, self-hosted Android HTTP file server and streaming media studio built around an embedded Java **SHTTPS** server (`:5000`) and native **FFmpeg / FFprobe** ARM64 binaries (~50 MB APK).

Turn any Android phone into a local file server, WebDAV host, static website server, SQLite browser, and universal MKV/HEVC/multi-audio browser video streamer — with **GitHub Live Sync** for instant Web Player and dynamic UI updates without rebuilding the APK.

---

## Key Features

### 1. Home — Port 5000 SHTTPS Control Center
- **Server Controls:** Start, Stop, and Restart foreground HTTP service (`SimpleServerService`).
- **Network & Sharing:** IPv4 interface selector (Localhost `127.0.0.1` or LAN/Hotspot), Copy URL, and built-in QR Code generator.
- **Quick Launch:** Open directly in the built-in **WebView** (with HTML5 fullscreen support) or your phone's external browser.
- **Storage Roots:** Pick any folder via Android Storage Access Framework (**Pick Folder (SAF)**), grant **`/sdcard`** All Files Access, or use App Private storage.
- **Server Settings & Security:**
  - Configurable port (default `5000`)
  - High-contrast **Green (ON) / Red (OFF)** toggles (dynamically themed via `app-ui/studio-ui.json`):
    - File Editing (Upload, Rename, Delete)
    - Directory Listing
    - Auto-open `index.html` (Static Site Hosting)
    - WebDAV Support
    - Built-in SQLite DB Browser
    - LAN / Wi-Fi Access & Auto-Start on launch/boot
  - Authentication Modes: `None`, `Web Login`, or `HTTP Basic Auth`.

### 2. SHTTPS Media Player (`/shttps-player`)
Stream almost any video or audio format (`MKV`, `MP4`, `MOV`, `AVI`, `WEBM`, `TS`, `FLAC`, `AC3`, `DTS`, etc.) in a mobile/desktop browser:
- **FFprobe Inspection:** Automatically detects video codec, FPS, duration, multiple audio tracks with language/channels, embedded text subtitles (`SRT`/`ASS`/`VTT`), external sibling subtitles, and excludes cover art (`-map 0:V:0?`).
- **Auto (Smart) Adaptive Playback:**
  1. **Direct Play (Native):** Zero FFmpeg CPU load when browser already supports container + codecs.
  2. **Smart Remux (`Video Copy + AAC 2.0`):** Copies compatible `H.264` video with zero re-encoding while transcoding multi-channel (`5.1`/`AC3`/`DTS`) or alternate audio tracks into `AAC Stereo` via an in-memory `pipe:1` fragmented MP4 stream (`0` temp disk storage).
  3. **Live `H.264` Transcode:** Transcodes `HEVC / H.265`, `10-bit`, or legacy codecs on the fly (`1080p`, `720p`, `480p`, `360p`), with automatic error fallback.
- **Polished Responsive UI:**
  - Mobile Portrait (unobstructed `16:9` stage + docked control panel), Mobile Landscape, Desktop, and Landscape Fullscreen (`100vw × 100dvh`).
  - Live **engine badge + byte-rate HUD** (`B/s`, `KB/s`, `MB/s`), playback speed (`0.5x–2x`), aspect ratio toggle (`Fit`/`Cover`/`Fill`), PiP, double-tap/tap control hiding, and app-switch black-screen auto-recovery.

### 3. Logs & Settings Tabs
- **Logs Tab:** Live SHTTPS HTTP request and FFmpeg streaming logs with one-tap **Copy** and **Clear**.
- **Settings Tab:**
  - **FFmpeg Tools:** Check version status and update/revert `FFmpeg + FFprobe` via the Termux APT repository (`NativeToolsActivity`).
  - **App Updates:** Check GitHub Releases for new APKs with SHA-256 verification (`UpdateManagerActivity`).
  - **App Theme:** Switch between `System Default`, `AMOLED Black`, and `Light` themes (`AppSettingsActivity`).
  - **GitHub Live Sync (`Sync Now`):** Pull latest `public/shttps-player/*`, `public/shttps-webui/*`, and `app-ui/*` changes from GitHub `main` without reinstalling the APK (`ProjectCodeUpdater`).
  - **Storage Permission:** Manage `/sdcard` All Files Access directly.

---

## Project Structure

```text
ayushserver/
├── app-ui/
│   ├── studio-ui.json                  # Dynamic UI schema (tabs, buttons, switchOnColor/OffColor)
│   └── tools-manifest.json             # Managed native binaries manifest (FFmpeg + FFprobe)
├── public/
│   ├── shttps-player/                  # Syncable Web Media Player (HTML/CSS/JS)
│   │   ├── index.html
│   │   ├── player.css
│   │   └── player.js
│   └── shttps-webui/                   # Syncable SHTTPS Server WebUI (File Browser, Auth, Status, Editor, DB)
└── android/
    ├── app/
    │   ├── build.gradle.kts            # App config (versionName 1.9.1-dev, arm64-v8a)
    │   └── src/
    │       ├── main/java/com/ayushserver/studio/
    │       │   ├── AyushServerApp.kt   # SHTTPS init & upgrade migration cleanup
    │       │   ├── MainActivity.kt     # 3-tab host (Home / Logs / Settings) & GitHub Sync
    │       │   ├── StudioHomeController.kt      # Port 5000 SHTTPS full controls
    │       │   ├── StudioDashboardController.kt # Settings, FFmpeg status & Sync card
    │       │   ├── SimpleServerService.kt       # Embedded SHTTPS foreground service
    │       │   ├── ShttpsMediaRouter.kt         # FFprobe/FFmpeg streaming & asset override router
    │       │   ├── ProjectCodeUpdater.kt        # Live GitHub Sync (app-ui & shttps-player)
    │       │   └── ...
    │       └── test/                   # Kotlin JUnit unit tests
    ├── shttps-common/                  # Embedded SHTTPS shared core & bundled player assets
    ├── shttps-android-common/          # Android SAF / storage / DB adapters for SHTTPS
    ├── shttps-server-lib/              # Lightweight Java HTTP server library
    └── scripts/
        ├── build_apks.sh               # Syncs assets, runs unit tests & builds Debug/Release APKs
        └── prepare_native_libs.py      # Packages Termux ARM64 FFmpeg/FFprobe & deps into jniLibs
```

---

## Download & Install

Pre-built ARM64 APKs (`v1.9.0+`) are published on [GitHub Releases](https://github.com/ayushyadav7172/ayushserver/releases).

## Building From Source (Termux / Linux ARM64)

```bash
git clone https://github.com/ayushyadav7172/ayushserver.git
cd ayushserver
bash android/scripts/build_apks.sh full
```

Output artifacts in `android/dist/`:
- `AyushServer-release.apk`
- `AyushServer-debug.apk`
- `SHA256SUMS.txt`

Run unit tests manually:

```bash
cd android
./gradlew --no-daemon testFullDebugUnitTest
```

---

## Dynamic UI & Live Sync Guide

Without building a new APK, tapping **Settings → Sync Now** updates:
1. **`public/shttps-player/*`** — Immediately refreshes browser player layout, controls, HUD, and playback behavior on the next page open.
2. **`app-ui/studio-ui.json`** — Updates app title/subtitle, announcements, tab labels/visibility, dynamic Settings buttons, and Home ON/OFF switch colors (`theme.switchOnColor`, `theme.switchOffColor`).
3. **`app-ui/tools-manifest.json`** — Manages Termux APT tool packages and prunes removed tools.

---

## License

- AyushServer Studio wrapper, scripts & Web UI: **MIT License** ([LICENSE](LICENSE))
- Embedded Simple HTTP Server (`shttps-*`) modules: **LGPL-2.1** ([android/SHTTPS_LGPL2.1_LICENSE.txt](android/SHTTPS_LGPL2.1_LICENSE.txt))
