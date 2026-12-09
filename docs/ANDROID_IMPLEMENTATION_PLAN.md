# AyushServer Standalone Android APK — Repository Audit & Implementation Plan

## Phase 1: Repository Audit & Compatibility Report

### 1.1 Existing Codebase Inventory (`ayushserver`, branch `main` @ `3c68a04`)
- **Runtime**: Node.js `v24.22.3` (`aarch64` Android/Termux), Express `4.21.2`, CommonJS.
- **Core Backend**:
  - `server.js` (6,566 lines): Express app, dual-stack listener (`::` / `0.0.0.0`, port `3000`), path safety (`ALLOWED_ROOTS`, `canonicalizeTarget`), CORS/tunnel origin validation, PBKDF2/scrypt auth & cookie sessions (`ayush_auth_token`), guest quotas & rate limiting (`utils/guestLimits.js`, `utils/loginRateLimit.js`), Media Studio (FFmpeg/FFprobe), Image Studio (`sharp`), SSE progress streams, file explorer (`/api/browse`), upload (`multer` / `express-fileupload`), download, ZIP export (`utils/zipBuilder.js`), health/analytics/system endpoints.
  - `pdf-routes.js` (1,872 lines): Isolated `/api/pdf/*` router using `pdf-lib`, `qpdf`, `gs` (Ghostscript), `pdftoppm` (Poppler).
  - `database/database.js` & `database/migrations/` (`001_initial_schema.js`, `002_auth_schema.js`): Built-in `node:sqlite` (`DatabaseSync`), WAL mode, prepared statements, tables `jobs`, `job_logs`, `settings`, `analytics_events`, `backups_metadata`, `users`, `auth_sessions`.
  - `services/`: `job-manager.js`, `queue-manager.js`, `cleanup-manager.js`, `backup-manager.js` (`VACUUM INTO`), `health-monitor.js` (`termux-battery-status`), `analytics-service.js`.
  - `wake-lock.js`: Reference-counted `WakeLockManager` calling `termux-wake-lock` / `termux-wake-unlock`.
  - `public/`: Complete web UI (`home.html`, `media.html`, `pdf.html`, `image.html`, `dashboard.html`, `login.html`, `manifest.json`, `sw.js`, plus JS/CSS).
  - `tests/`: 17 test suites (112 passing tests under `npm test` on baseline `main`).

### 1.2 Native Dependencies & Compatibility Findings
1. **Node.js `node:sqlite` (`DatabaseSync`)**:
   - `nodejs-mobile` (standard upstream v18) **does NOT include `node:sqlite`** (added in Node.js 22.5+).
   - **Solution**: Bundle an actual **Node.js v24.22.3 ARM64 Bionic ELF binary** (`libayush_node.so`) with its required Bionic shared libraries (`libicudata`, `libicuuc`, `libicui18n`, `libcrypto`, `libssl`, `libsqlite3`, `libcares`, `libz`, `libc++_shared`).
2. **Android 10+ W^X / SELinux Restrictions (Target Device: Android 15 / API 35, `arm64-v8a`, 4KB page size)**:
   - Writable app data directories (`/data/data/<pkg>/files`) are non-executable (`noexec` via SELinux `app_data_file`).
   - Termux binaries currently have `RUNPATH=/data/data/com.termux/files/usr/lib` and versioned `DT_NEEDED` names (e.g., `libz.so.1`, `libavcodec.so.63`, `libgs.so.10`, `libicudata.so.79`). Android's `jniLibs/arm64-v8a/` packager ignores files that do not match `lib*.so`.
   - **Solution**: Package executables (`libayush_node.so`, `libayush_ffmpeg.so`, `libayush_ffprobe.so`, `libayush_qpdf.so`, `libayush_gs.so`, `libayush_pdftoppm.so`, `libayush_pdfinfo.so`) and all non-system `.so` dependencies (132 unique binaries/libs, ~202.5 MB uncompressed, ~80 MB compressed in APK) in `app/src/main/jniLibs/arm64-v8a/` with `extractNativeLibs="true"` and `useLegacyPackaging = true`. Rewrite versioned SONAMEs/`DT_NEEDED` to unversioned `lib*_X.so` and `RUNPATH=$ORIGIN` using `patchelf`, while excluding Android system NDK libs (`libc.so`, `libm.so`, `libdl.so`, `liblog.so`, `libandroid.so`, `libmediandk.so`, `libvulkan.so`).
3. **Runtime Assets & Environment Overrides**:
   - Ghostscript requires `GS_LIB` pointing to extracted `Resource/lib/iccprofiles` assets.
   - Fontconfig requires `FONTCONFIG_FILE` pointing to an Android-compatible `fonts.conf` referencing `/system/fonts`.
   - TLS requires `SSL_CERT_FILE` pointing to bundled `cacert.pem`.
   - `TMPDIR` and `HOME` must point to app-private writable directories (`cacheDir`/`filesDir`), NOT `/data/data/com.termux/...` or `/data/local/tmp`.
4. **Image Studio (`sharp` + `@img/sharp-wasm32`)**:
   - `package.json` already depends on `"sharp": "^0.35.5"` and `"@img/sharp-wasm32": "^0.35.5"` (libvips 8.18.7 compiled to Emscripten WASM). Will be verified directly under the isolated `libayush_node.so` runtime.
5. **Storage Access Framework (SAF) & `/sdcard` Access**:
   - Standard Android apps do not have unrestricted `/sdcard` access without user-granted SAF folder trees (`ACTION_OPEN_DOCUMENT_TREE`) or optional Android 11+ `MANAGE_EXTERNAL_STORAGE`.
   - **Solution**: Implement a Kotlin SAF Storage Bridge + `/saf/<treeId>/...` virtual root in Node.js `/api/browse`, staging inputs into app-private `uploads/` and exporting outputs back to SAF folders, while preserving `/sdcard` support when permitted.
6. **Wake Lock & Battery Telemetry**:
   - Replace `termux-wake-lock` / `termux-wake-unlock` and `termux-battery-status` with an authenticated localhost Kotlin Control Bridge (`127.0.0.1:<ephemeral>`, `PowerManager.PARTIAL_WAKE_LOCK`, `BatteryManager`) when running in APK mode, keeping Termux fallback intact.
7. **Foreground Service (Android 14/15 API 34/35)**:
   - Use `foregroundServiceType="specialUse"` with `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` and `POST_NOTIFICATIONS` runtime permission so long-running media/PDF jobs are not killed or subject to `dataSync`'s 6-hour limit.
8. **Cloudflare Tunnel & Upload Limits**:
   - Default APK bind host is `127.0.0.1:3000` (with optional `0.0.0.0` LAN toggle), directly compatible with the Cloudflare Tunnel Android app exposing `localhost:3000`. Cloudflare Free's 100 MB proxy limit still applies to external tunnel uploads; local uploads remain unrestricted up to configured server limits.

---

## Phased Implementation Plan

- **Phase 1**: Repository audit & compatibility report (this document) + `feature/android-apk` branch.
- **Phase 2**: Install APK/ELF tooling (`openjdk-17`, `gradle`, `aapt2`, `apksigner`, `patchelf`), create `android/` Gradle Kotlin project (`com.ayushserver.studio`), configure `AndroidManifest.xml`, `build.gradle.kts`, and verify local APK build pipeline.
- **Phase 3 & 4**: Refactor backend path/tool/env resolution (`utils/nativeTools.js`, `server.js`, `pdf-routes.js`, `database/database.js`, `services/backup-manager.js`, `services/cleanup-manager.js`) while preserving 100% Termux compatibility and `node:sqlite` WAL/migrations.
- **Phase 5, 6, 7**: Package & `patchelf`-relink `node` v24, `ffmpeg`, `ffprobe`, `qpdf`, `gs`, `pdftoppm`, `pdfinfo`, runtime `native_share` assets, and test every binary + `node:sqlite` + `@img/sharp-wasm32` in an isolated non-Termux environment.
- **Phase 8**: Implement Kotlin `AndroidBridgeServer` (WakeLock, Battery, SAF browse/stage/export) and integrate `wake-lock.js`, `health-monitor.js`, and SAF browsing into `server.js` / `pdf-routes.js`.
- **Phase 9**: Build native Android UI (`MainActivity`, `WebViewActivity`, `LogsFragment`/`Activity`, `SettingsActivity`, `UpdateManagerActivity`, `NodeForegroundService`) + centralized `GET /api/system/capabilities` and graceful frontend degradation.
- **Phase 10**: Implement in-app Update Manager (GitHub Releases API check, SHA-256 verification, pre-update DB backup, APK PackageInstaller flow + backend bundle update with rollback).
- **Phase 11 & 12**: Build Debug & Release APKs, generate SHA-256 checksums, run automated tests + real-device verification, document test report & supported/unsupported matrix, and push `feature/android-apk` to GitHub.
