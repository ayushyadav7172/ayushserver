## AyushServer 2.0.1-dev3 — Stable

- Choose Folder requests Android's local-only file picker. Google Drive folder selections are explicitly rejected even if a device still lists Drive.
- Previous Google Drive roots are migrated to a dedicated local share; older Drive URI permission grants are revoked. Existing local roots and local grants remain unchanged.
- Internal storage, SD cards, USB storage, and other local file providers remain available subject to Android provider support.
- No changes to the existing WebUI, media player, network configuration, or existing local file operations.
- Version code 50; original package and release signing certificate preserved for in-place updates.
- Android APK build remains manual-only.

### Verification
- Full ARM64 debug/release compilation and unit tests passed ([run](https://github.com/ayushyadav7172/ayushserver/actions/runs/53008148096)).
- Security and CI checks passed.
- APK signing v2/v3 verified; publisher also verifies package, version, and exact APK checksum.

The OS controls which providers are displayed; visibility may vary by device. Actual folder picker UI on a physical phone has not been tested. Google Drive selections are blocked by the app.

Download **AyushServer-release.apk** below.
