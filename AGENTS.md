# AyushServer Project Rules & Architecture Guide

This repository contains the **AyushServer** Node.js/Express backend, WebUI (`public/`), Dynamic UI & Tool schemas (`app-ui/`), and the Native Android Studio app (`android/`).

## 1. Dynamic Native Tools (`app-ui/tools-manifest.json`)
- **DEFAULT RULE FOR NEW TOOLS:** Whenever adding any new native tool to `app-ui/tools-manifest.json`, ALWAYS set `"includeInFullApk": false` (`USER TOOL`) **unless the user explicitly asks** to set `"includeInFullApk": true`.
- **Verification before pushing a tool to `tools-manifest.json`:**
  - Verify package name, dependency closure size, and exact binary path (`usrRelPath`) against the Termux APT `Packages.gz` index (`https://packages-cf.termux.dev/apt/termux-main/dists/stable/main/binary-aarch64/Packages.gz`).
  - Ensure `smokeArg` (e.g. `"--version"`, `"-v"`) returns exit code `0` cleanly (used by `TermuxAptUpdater.smokeTestStagedTools`), or leave `smokeArg` as `""` if no zero-exit flag exists.
- **How `SYSTEM TOOL` vs `USER TOOL` works automatically:**
  - **`SYSTEM TOOL`:** Any tool whose `bundledSo` (`libayush_<name>.so`) is present inside the APK's `nativeLibraryDir`. Built-in to the APK (read-only); users can update it via Termux APT into `filesDir/usr/` or **`Revert APT`** back to the APK version in `NativeToolsActivity`.
  - **`USER TOOL`:** Any tool NOT bundled in the APK's `nativeLibraryDir`. Installed into `filesDir/usr/` via Update Manager / `NativeToolsActivity`, exports `PATH` + optional `envVar` (`AYUSHSERVER_BIN_*`) in `NodeForegroundService`, tracks installed files/dependencies in `.apt_metadata.json`, supports complete **`Delete`** (including unused dependency pruning), and is **automatically deleted from `filesDir/usr/`** when removed from `app-ui/tools-manifest.json` + synced via **Sync UI / Sync Now** (`TermuxAptUpdater.pruneRemovedToolsAfterSync`).
  - **Promoting/Demoting in future APKs:** Setting `"includeInFullApk": true` and running `bash android/scripts/build_apks.sh full` packs the binary and `.so` deps into `jniLibs/arm64-v8a/` so fresh APK installs get it as a **`SYSTEM TOOL`**. Setting `"includeInFullApk": false` and rebuilding excludes it from `jniLibs` so it becomes a **`USER TOOL`**.

## 2. Dynamic UI & Schema Conventions (`app-ui/studio-ui.json`)
- Prefer implementing UI, labels, shortcuts, presets, and tool options via `app-ui/studio-ui.json`, `app-ui/tools-manifest.json`, and `public/` so users receive updates immediately via GitHub Sync without rebuilding the APK.
- Keep `home.blocks.size == 6` and `dashboard.blocks.size == 6` in `app-ui/studio-ui.json` (`StudioUiSchemaTest` enforces both).
- Maintain high contrast in both Warm Cream Light (`res/values/colors.xml`) and Pure Black Dark (`res/values-night/colors.xml`) themes; use compact inline heading action buttons (`DynamicActionExecutor.createCompactActionButton` + `ActionButtonPhase`: Red `IDLE` -> Bright Blue/Green `"Working..."` -> Red `IDLE`).

## 3. Android Build, Signing & Git Hygiene (Termux ARM64)
- **Target Model:** `targetSdk 28` (`android/app/build.gradle.kts`) is intentional so Termux-updated binaries inside `filesDir/usr/bin` execute directly on Android (Termux W^X model).
- **Termux Prerequisites:** `openjdk-17`, `aapt2`, `python`, `patchelf`, `binutils` (`readelf`), and Android SDK.
- **Release Signing Keys:** Never commit keystores or passwords. On a fresh Termux install, copy `keystore.properties` and `release-keystore.jks` from `/sdcard/Download/AyushServer-Keystore-Backup/` into `android/` before building release APKs.
- **Commands:**
  - Backend & API tests: `npm test`
  - Android unit tests only: `cd android && JAVA_HOME=/data/data/com.termux/files/usr/lib/jvm/java-17-openjdk ./gradlew --no-daemon -Pandroid.aapt2FromMavenOverride=/data/data/com.termux/files/usr/bin/aapt2 testFullDebugUnitTest`
  - **DEFAULT APK FLAVOR:** ALWAYS build the **`full` APK** flavor (`bash android/scripts/build_apks.sh full`, which is also the default when running `bash android/scripts/build_apks.sh` without arguments) unless the user explicitly asks for `ultralite`.
  - UltraLite APK (no bundled native binaries, only if explicitly requested): `bash android/scripts/build_apks.sh ultralite`
  - Always copy built release APKs to `/sdcard/Download/AyushServer-<version>-<flavor>-release.apk`.
- **Save User Mobile Data on GitHub Push:**
  - After building locally, APKs live in `android/dist/` and `/sdcard/Download/`. Restore regenerated `android/app/src/main/assets/ayushserver_bundle.tgz`, `bundle_manifest.json`, `android/app/src/main/assets/native_share`, and `android/app/src/main/jniLibs/` back to git `HEAD` before committing so `git push` only transfers small source/UI/manifest diffs.
  - **Do NOT upload APK binaries to GitHub Releases unless the user explicitly asks to push the APK.**
