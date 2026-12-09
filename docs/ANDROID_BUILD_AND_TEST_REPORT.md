# AyushServer Standalone Android APK — Build, Checksums & Test Report

## 1. Deliverables Built

- **Android Studio Project**: `android/` (`com.ayushserver.studio`, `minSdk 26`, `targetSdk 35`, `arm64-v8a`)
- **Debug APK**: `android/dist/AyushServer-debug.apk` (7.5 MB, Ultra-Lite default flavor; Full flavor also supported)
- **Release APK**: `android/dist/AyushServer-release.apk` (6.1 MB, Ultra-Lite default flavor, APK Signature Scheme v2 verified)
- **Backend Update Bundle**: `android/dist/ayushserver_bundle.tgz` (10.10 MB / 10,587,184 bytes)
- **GitHub Actions Workflow**: `.github/workflows/android-apk.yml`

### SHA-256 Checksums (`android/dist/SHA256SUMS.txt`, v1.8.0-dev2 Pre-release)
```text
c6d30770f3730c1f46161d3e9cbf613b38557988817f2cdf006009f8d8b16a8b  AyushServer-debug.apk
44c9e79bd8cb8419d6539fa1ebf6ac3cf3dc649f2334a9316b1382c52aa84bc5  AyushServer-release.apk
20b74b1aab7b4e4dba0573de26455e548387fd28c40dc7e3ace3bfed1237b982  ayushserver_bundle.tgz
```

---

## 2. Build Instructions

### Option A: Build on Android/Termux ARM64
```bash
pkg install -y openjdk-17 gradle aapt2 apksigner patchelf
# Ensure Android SDK Platform 35 is in ~/android-sdk (android/local.properties)
bash android/scripts/build_apks.sh
```

### Option B: Build in Android Studio / Linux / macOS / CI
1. Open `android/` in Android Studio (AGP `8.7.3`, Gradle `8.11.1`, JDK `17`).
2. Run `python3 android/scripts/bundle_backend.py --repo-root . --output-dir android/app/src/main/assets`.
3. Run `./gradlew testDebugUnitTest assembleDebug assembleRelease` (or push to `feature/android-apk` to trigger `.github/workflows/android-apk.yml`).

---

## 3. Verified vs. Pending Interactive UI Checks

### Verified Directly on ARM64 Android 15 (`aarch64`, SDK 35)
1. **Isolated Native Runtime & ELF Linking (`env -i`, no Termux `PATH` or `LD_LIBRARY_PATH`)**:
   - `libayush_node.so` (`v24.22.3`), `node:sqlite` (`DatabaseSync`, WAL mode), `@img/sharp-wasm32` (`0.35.5`, Emscripten `6.0.10`, libvips `8.18.7`), `libayush_ffmpeg.so` (`9.1`), `libayush_ffprobe.so` (`9.1`), `libayush_qpdf.so` (`12.4.2`), `libayush_gs.so` (`10.08.0`), `libayush_pdftoppm.so` (`26.11.0`), `libayush_pdfinfo.so` (`26.11.0`).
2. **Android Standalone End-to-End Integration Suite** (`tests/integration/android-standalone-e2e.test.js`, **4/4 passed**):
   - Boots the extracted `ayushserver_bundle.tgz` inside `libayush_node.so` with `AYUSHSERVER_ANDROID_APP=1`.
   - Verifies `/`, `/media`, `/pdf`, `/image`, `/dashboard`, and `GET /api/system/capabilities` (11/11 engines ready, `android-bridge` wake-lock mode).
   - Verifies Admin registration, session cookies, SAF `/saf/...` browsing, Media Studio conversion, and wake-lock acquire/release callbacks over the authenticated local bridge.
   - Verifies Image Studio (`@img/sharp-wasm32` WebP conversion + resize), PDF Studio (`qpdf` + `gs` compression, `pdftoppm` rendering), and `/api/saf/export`.
   - Verifies SQLite persistence, `VACUUM INTO` backup, process restart, and restore.
3. **Full Backend Regression & Capability Suite** (`npm test`, **116/116 passed across 18 suites**):
   - Includes `tests/unit/android-capabilities.test.js` (4/4 passed) and all existing Termux unit & integration suites (Termux compatibility preserved).
4. **Android APK Compilation & Signing**:
   - `testDebugUnitTest`, `assembleDebug`, and `assembleRelease` all passed (`BUILD SUCCESSFUL`).
   - `apksigner verify` passed on both Debug and Release APKs; `assets/ayushserver_bundle.tgz` and all `lib/arm64-v8a/libayush_*.so` verified inside `AyushServer-release.apk`.

### Requires Interactive Device UI / ADB Installation (Cannot Be Automated from Sandboxed Termux Shell)
Because Termux runs as `untrusted_app` without `INSTALL_PACKAGES` / ADB shell access (`pm` returns `Failed transaction`), the following interactive Android OS flows could not be executed from Termux and must be verified on the phone after tapping the APK installer:
- Installing `AyushServer-release.apk` via Android Package Installer.
- Granting Android 13+ `POST_NOTIFICATIONS` permission, selecting SAF folders via `ACTION_OPEN_DOCUMENT_TREE`, and optionally granting All Files Access.
- Tapping **Start Server**, **Stop Server**, **Restart Server**, **Open Browser** (WebView file upload/download, SSE progress, cookies), **Server Logs**, **Settings**, and **Update Manager** (GitHub Release APK install prompt).
- Device reboot (`BootReceiver`) and live Cloudflare Tunnel Android app routing to `http://127.0.0.1:3000`.

---

## 4. Supported vs. Unsupported / Constrained Features

| Feature | Status in APK | Notes |
| --- | --- | --- |
| Embedded Node.js v24 + `node:sqlite` | Supported | Bundled as `libayush_node.so` (`arm64-v8a`) with WAL mode & migrations |
| Media Studio (FFmpeg + FFprobe) | Supported | Bundled as `libayush_ffmpeg.so` & `libayush_ffprobe.so` |
| PDF Studio (`qpdf`, `gs`, `pdftoppm`, `pdfinfo`, `pdf-lib`) | Supported | Bundled in `jniLibs/arm64-v8a/` with `GS_LIB` & `FONTCONFIG_FILE` |
| Image Studio (`sharp` + `@img/sharp-wasm32`) | Supported | Uses bundled Emscripten/libvips WASM engine |
| Wake Lock & Battery Telemetry | Supported | Native `PowerManager.PARTIAL_WAKE_LOCK` & `BatteryManager` via localhost bridge |
| Storage Access Framework (SAF) | Supported | Persistent folder picker + `/saf/...` browse, stage-in, and export |
| Direct `/sdcard` Access | Conditional | Requires Android 11+ All Files Access permission in Settings; SAF works without it |
| Cloudflare Tunnel Compatibility | Supported | Default bind `127.0.0.1:3000`; Cloudflare Free 100 MB tunnel upload limit still applies externally |
| Architectures other than `arm64-v8a` | Not Supported | Targeted `arm64-v8a` only (as specified) |
