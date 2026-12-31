## AyushServer 2.0.1-dev4 — Stable

All requested improvements are included. Existing folder access restrictions, player layout and original quality Direct Raw remain unchanged.

- **Smart cache**: bounded 2 MiB restart-safe metadata cache, up to 64 entries, key tied to file identity/size/modified date. Existing subtitle cache remains memory-bounded; cache clearance is available. No full video caching or extra background downloads. FFprobe work is capped at two concurrent jobs.
- **Resume playback**: automatically resumes videos in the same browser when supported by media metadata. Browser-local history, up to 100 files, with expiry and completion cleanup.
- **Connected devices**: native Settings screen, IP-based recent HTTP clients, active responses, bytes submitted to the socket, approximate outgoing speed and recent path. No persistent client log or background refresh.
- **Battery protection** (opt-in): configurable low-battery threshold while unplugged and battery temperature limit; optional checks every 30 seconds.
- **Download resume**: exact single-byte-range response with 206, 416 when unsatisfiable, Last-Modified/If-Range validation and direct positioning for local files.
- **Backup and restore**: portable JSON for non-sensitive app/server settings via local file picker; validates format/ranges before applying. Passwords, authentication, shared roots, access grants, LAN and editing permissions stay device-local.
- **Auto-stop** (opt-in): configurable 0–1440 minutes; timer starts from server start or reconfiguration. Stops active transfers if the limit is reached.
- **Sync rollback**: one full previous runtime snapshot (UI, player, WebUI) and pending-sync startup recovery. Existing UI history remains. Installed native tools and user files are not included in runtime rollback.

Open **Settings → Server tools** or **Connected devices**. Protection and auto-stop default to off. Builds remain manually triggered.

### Verification
- Full ARM64 APK compilation and Android unit tests passed ([build](https://github.com/ayushyadav7172/ayushserver/actions/runs/53012021458)).
- Browser resume regression checks passed and both bundled and synced player files match.
- CI and security checks passed.
- APK signatures v2/v3 verified with the same release certificate; original package and versionCode 51 verified.
- Android emulator UI smoke assertions passed (native Server tools, battery protection, timer, connected devices): [run](https://github.com/ayushyadav7172/ayushserver/actions/runs/53012232261).

Physical-device battery behavior, long-running transfer and actual power/RAM measurements require testing on the user's phone. Download resumption also depends on the client supporting HTTP ranges. A prior full runtime snapshot becomes available after the next successful GitHub Sync that changes runtime files.

Download **AyushServer-release.apk** below.
