#!/usr/bin/env python3
"""
Bundles AyushServer production backend files (excluding devDependencies, tests,
runtime uploads/processed/logs, and local SQLite DBs) into a compressed .tar.gz
asset for the Android APK, along with a SHA-256 manifest.
"""

import argparse
import hashlib
import json
import os
import subprocess
import tarfile
from pathlib import Path

INCLUDE_FILES = [
    "server.js",
    "pdf-routes.js",
    "wake-lock.js",
    "package.json",
    "package-lock.json",
]

INCLUDE_DIRS = [
    "app-ui",
    "public",
    "services",
    "utils",
    "docs",
    "database",
    "node_modules",
]

# Never bake local user data, DBs, or dev-only tools into the APK
EXCLUDE_PATTERNS = (
    "/database/ayushserver.db",
    "/nodemon",
    "/.bin/nodemon",
)


def should_exclude(rel_posix: str) -> bool:
    if rel_posix.endswith((".db", ".db-wal", ".db-shm", ".log", ".tmp")):
        return True
    if rel_posix.startswith("database/") and os.path.basename(rel_posix).startswith("ayushserver.db"):
        return True
    for pat in EXCLUDE_PATTERNS:
        if pat in ("/" + rel_posix):
            return True
    # Exclude top-level devDependency nodemon and its exclusive transitive dirs if isolated
    if rel_posix == "node_modules/nodemon" or rel_posix.startswith("node_modules/nodemon/"):
        return True
    return False


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--repo-root", required=True)
    parser.add_argument("--output-dir", required=True)
    args = parser.parse_args()

    repo_root = Path(args.repo_root).resolve()
    output_dir = Path(args.output_dir).resolve()
    output_dir.mkdir(parents=True, exist_ok=True)

    pkg = json.loads((repo_root / "package.json").read_text(encoding="utf-8"))
    version = pkg.get("version", "1.0.0")

    bundle_path = output_dir / "ayushserver_bundle.tgz"
    legacy_gz = output_dir / "ayushserver_bundle.tar.gz"
    if legacy_gz.exists():
        legacy_gz.unlink()
    file_count = 0

    with tarfile.open(bundle_path, "w:gz", compresslevel=6) as tar:
        for rel_file in INCLUDE_FILES:
            src = repo_root / rel_file
            if src.exists():
                tar.add(src, arcname=rel_file, recursive=False)
                file_count += 1

        for rel_dir in INCLUDE_DIRS:
            base = repo_root / rel_dir
            if not base.exists():
                continue
            for root, dirs, files in os.walk(base):
                # Prune excluded directories in-place
                dirs[:] = [
                    d for d in sorted(dirs)
                    if not should_exclude((Path(root) / d).relative_to(repo_root).as_posix())
                ]
                for fname in sorted(files):
                    full = Path(root) / fname
                    rel_posix = full.relative_to(repo_root).as_posix()
                    if should_exclude(rel_posix):
                        continue
                    tar.add(full, arcname=rel_posix, recursive=False)
                    file_count += 1

    git_commit = ""
    try:
        git_commit = subprocess.check_output(
            ["git", "rev-parse", "HEAD"], cwd=str(repo_root), text=True, stderr=subprocess.DEVNULL
        ).strip()
    except Exception:
        pass

    sha256 = hashlib.sha256(bundle_path.read_bytes()).hexdigest()
    manifest = {
        "name": pkg.get("name", "ayushserver"),
        "version": version,
        "gitCommit": git_commit,
        "bundleFile": bundle_path.name,
        "fileCount": file_count,
        "sizeBytes": bundle_path.stat().st_size,
        "sha256": sha256,
    }
    (output_dir / "bundle_manifest.json").write_text(
        json.dumps(manifest, indent=2) + "\n", encoding="utf-8"
    )
    print(f"[✓] Bundled {file_count} files -> {bundle_path} ({bundle_path.stat().st_size / 1024 / 1024:.2f} MB, sha256={sha256[:12]}...)")


if __name__ == "__main__":
    main()
