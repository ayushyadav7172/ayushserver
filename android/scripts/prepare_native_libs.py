#!/usr/bin/env python3
"""
Packages Termux ARM64 Bionic binaries and their transitive shared libraries into
Android-APK-compatible jniLibs/arm64-v8a/ (unversioned lib*.so + RPATH=$ORIGIN)
plus runtime share assets (Ghostscript resources, Fontconfig, CA certs).
"""

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

TERMUX_PREFIX = Path("/data/data/com.termux/files/usr")
TERMUX_BIN = TERMUX_PREFIX / "bin"
TERMUX_LIB = TERMUX_PREFIX / "lib"

# Core Android NDK / Bionic system libraries provided by /system/lib64 in every Android app process.
SYSTEM_NDK_LIBS = {
    "libc.so",
    "libm.so",
    "libdl.so",
    "liblog.so",
    "libandroid.so",
    "libmediandk.so",
    "libvulkan.so",
    "libGLESv2.so",
    "libEGL.so",
    "libOpenSLES.so",
}

DEFAULT_EXECUTABLES = {
    "node": "libayush_node.so",
    "ffmpeg": "libayush_ffmpeg.so",
    "ffprobe": "libayush_ffprobe.so",
    "qpdf": "libayush_qpdf.so",
    "gs": "libayush_gs.so",
    "pdftoppm": "libayush_pdftoppm.so",
    "pdfinfo": "libayush_pdfinfo.so",
}


def load_executables(manifest_path: Path | None) -> dict[str, str]:
    if not manifest_path or not manifest_path.exists():
        return dict(DEFAULT_EXECUTABLES)
    data = json.loads(manifest_path.read_text(encoding="utf-8"))
    mapping: dict[str, str] = {}
    for tool in data.get("tools", []):
        if not tool.get("includeInFullApk", False):
            continue
        for binary in tool.get("binaries", []):
            name = str(binary.get("name", "")).strip()
            so_name = str(binary.get("bundledSo", "")).strip()
            if name and so_name:
                mapping[name] = so_name
    return mapping or dict(DEFAULT_EXECUTABLES)


def get_needed(elf_path: Path) -> list[str]:
    out = subprocess.check_output(
        ["readelf", "-d", str(elf_path)],
        stderr=subprocess.DEVNULL,
        text=True,
    )
    return re.findall(r"\(NEEDED\)\s+Shared library:\s+\[([^\]]+)\]", out)


def make_android_so_name(soname: str) -> str:
    if soname.endswith(".so"):
        return soname
    # Convert e.g. libavcodec.so.63 or libbz2.so.1.0 -> libavcodec_v63.so / libbz2_v1_0.so
    m = re.match(r"^(lib.+)\.so\.(.+)$", soname)
    if m:
        base, ver = m.group(1), m.group(2).replace(".", "_")
        return f"{base}_v{ver}.so"
    clean = soname.replace(".", "_")
    if not clean.startswith("lib"):
        clean = "lib" + clean
    return clean + ".so"


def patchelf_rewrite(elf_path: Path, rename_map: dict[str, str], new_soname: str | None = None):
    args = ["patchelf"]
    if new_soname:
        args += ["--set-soname", new_soname]
    args += ["--set-rpath", "$ORIGIN"]
    needed = get_needed(elf_path)
    for dep in needed:
        if dep in rename_map and rename_map[dep] != dep:
            args += ["--replace-needed", dep, rename_map[dep]]
    args.append(str(elf_path))
    subprocess.check_call(args)


def copy_native_share(assets_share_dir: Path):
    if assets_share_dir.exists():
        shutil.rmtree(assets_share_dir)
    assets_share_dir.mkdir(parents=True, exist_ok=True)

    # 1. Ghostscript runtime resources
    gs_src = TERMUX_PREFIX / "share" / "ghostscript"
    if gs_src.exists():
        gs_dst = assets_share_dir / "ghostscript"
        shutil.copytree(gs_src, gs_dst, symlinks=False)

    # 2. CA certificates for Node.js / curl / poppler
    cert_candidates = [
        TERMUX_PREFIX / "etc" / "tls" / "cert.pem",
        Path("/etc/ssl/certs/ca-certificates.crt"),
    ]
    ssl_dir = assets_share_dir / "ssl"
    ssl_dir.mkdir(parents=True, exist_ok=True)
    for cert in cert_candidates:
        if cert.exists():
            shutil.copy2(cert, ssl_dir / "cacert.pem")
            break
    openssl_cnf = TERMUX_PREFIX / "etc" / "tls" / "openssl.cnf"
    if openssl_cnf.exists():
        shutil.copy2(openssl_cnf, ssl_dir / "openssl.cnf")

    # 3. Android Fontconfig configuration pointing to system fonts
    fc_dir = assets_share_dir / "fontconfig"
    fc_dir.mkdir(parents=True, exist_ok=True)
    (fc_dir / "fonts.conf").write_text(
        """<?xml version="1.0"?>
<!DOCTYPE fontconfig SYSTEM "urn:fontconfig:fonts.dtd">
<fontconfig>
  <dir>/system/fonts</dir>
  <dir>/system/font</dir>
  <dir>/product/fonts</dir>
  <cachedir prefix="xdg">fontconfig</cachedir>
</fontconfig>
""",
        encoding="utf-8",
    )


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--jnilibs-dir", required=True, help="Output arm64-v8a jniLibs directory")
    parser.add_argument("--assets-share-dir", required=True, help="Output assets/native_share directory")
    parser.add_argument(
        "--manifest",
        default=str(Path(__file__).resolve().parents[2] / "app-ui" / "tools-manifest.json"),
        help="Path to dynamic app-ui/tools-manifest.json",
    )
    args = parser.parse_args()

    jnilibs_dir = Path(args.jnilibs_dir)
    assets_share_dir = Path(args.assets_share_dir)
    executables = load_executables(Path(args.manifest))

    for req_cmd in ("readelf", "patchelf"):
        if not shutil.which(req_cmd):
            raise RuntimeError(
                f"Required build tool '{req_cmd}' not found in PATH. Install it via Termux: pkg install -y {req_cmd}"
            )

    if jnilibs_dir.exists():
        shutil.rmtree(jnilibs_dir)
    jnilibs_dir.mkdir(parents=True, exist_ok=True)

    # 1. Collect full transitive dependency graph from TERMUX_LIB
    lib_sources: dict[str, Path] = {}
    rename_map: dict[str, str] = {}
    queue: list[Path] = []

    for tool, out_name in executables.items():
        src = TERMUX_BIN / tool
        if not src.exists():
            raise FileNotFoundError(f"Missing required Termux binary: {src}")
        queue.append(src.resolve())

    visited_paths: set[Path] = set()
    while queue:
        cur = queue.pop(0)
        if cur in visited_paths:
            continue
        visited_paths.add(cur)
        for dep in get_needed(cur):
            if dep in SYSTEM_NDK_LIBS:
                continue
            cand = TERMUX_LIB / dep
            if not cand.exists():
                print(f"[WARN] Non-system lib not found in {TERMUX_LIB}: {dep}", file=sys.stderr)
                continue
            real_cand = cand.resolve()
            if dep not in lib_sources:
                lib_sources[dep] = real_cand
                rename_map[dep] = make_android_so_name(dep)
            if real_cand not in visited_paths:
                queue.append(real_cand)

    # 2. Copy and patch shared libraries
    print(f"[*] Packaging {len(lib_sources)} shared libraries into {jnilibs_dir}...")
    copied_targets: set[str] = set()
    for needed_name, src_path in sorted(lib_sources.items()):
        target_name = rename_map[needed_name]
        dst_path = jnilibs_dir / target_name
        if target_name not in copied_targets:
            shutil.copy2(src_path, dst_path)
            os.chmod(dst_path, 0o755)
            patchelf_rewrite(dst_path, rename_map, new_soname=target_name)
            copied_targets.add(target_name)

    # 3. Copy and patch main executables as libayush_<tool>.so
    for tool, out_name in executables.items():
        src = (TERMUX_BIN / tool).resolve()
        dst = jnilibs_dir / out_name
        shutil.copy2(src, dst)
        os.chmod(dst, 0o755)
        patchelf_rewrite(dst, rename_map, new_soname=None)
        print(f"[✓] Packaged executable: {tool} -> {out_name} ({dst.stat().st_size / 1024 / 1024:.2f} MB)")

    # 4. Copy runtime share assets
    copy_native_share(assets_share_dir)
    total_bytes = sum(f.stat().st_size for f in jnilibs_dir.iterdir() if f.is_file())
    print(f"[✓] Done! {len(list(jnilibs_dir.iterdir()))} files in {jnilibs_dir} ({total_bytes / 1024 / 1024:.2f} MB uncompressed)")


if __name__ == "__main__":
    main()
