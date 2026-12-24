#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ANDROID_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd "$ANDROID_DIR/.." && pwd)"
DIST_DIR="$ANDROID_DIR/dist"

mkdir -p "$DIST_DIR"

FLAVOR="${1:-ultralite}"
echo "[1/4] Bundling AyushServer production backend..."
python3 "$SCRIPT_DIR/bundle_backend.py" \
  --repo-root "$REPO_ROOT" \
  --output-dir "$ANDROID_DIR/app/src/main/assets"
mkdir -p "$ANDROID_DIR/app/src/main/assets/app-ui" "$ANDROID_DIR/app/src/ultralite/assets/app-ui"
cp "$REPO_ROOT/app-ui/studio-ui.json" "$ANDROID_DIR/app/src/main/assets/app-ui/studio-ui.json"
cp "$REPO_ROOT/app-ui/tools-manifest.json" "$ANDROID_DIR/app/src/main/assets/app-ui/tools-manifest.json"
cp "$REPO_ROOT/app-ui/studio-ui.json" "$ANDROID_DIR/app/src/ultralite/assets/app-ui/studio-ui.json"
cp "$REPO_ROOT/app-ui/tools-manifest.json" "$ANDROID_DIR/app/src/ultralite/assets/app-ui/tools-manifest.json"
cp "$ANDROID_DIR/app/src/main/assets/bundle_manifest.json" "$ANDROID_DIR/app/src/ultralite/assets/bundle_manifest.json"

NEED_NATIVE_PACK=0
if [ "$FLAVOR" = "full" ] && [ -d "/data/data/com.termux/files/usr/bin" ]; then
  MISSING_FULL_SO="$(python3 - << 'PY' "$REPO_ROOT/app-ui/tools-manifest.json" "$ANDROID_DIR/app/src/main/jniLibs/arm64-v8a"
import json, pathlib, sys
manifest = json.loads(pathlib.Path(sys.argv[1]).read_text(encoding="utf-8"))
jni_dir = pathlib.Path(sys.argv[2])
for tool in manifest.get("tools", []):
    if not tool.get("includeInFullApk", False):
        continue
    for b in tool.get("binaries", []):
        so = str(b.get("bundledSo", "")).strip()
        if so and not (jni_dir / so).is_file():
            print(so)
            raise SystemExit(0)
PY
)"
  if [ "${FORCE_NATIVE_REBUILD:-0}" = "1" ] || [ -n "$MISSING_FULL_SO" ] || [ ! -f "$ANDROID_DIR/app/src/main/jniLibs/arm64-v8a/libayush_node.so" ] || [ "$REPO_ROOT/app-ui/tools-manifest.json" -nt "$ANDROID_DIR/app/src/main/jniLibs/arm64-v8a/libayush_node.so" ]; then
    NEED_NATIVE_PACK=1
  fi
fi

if [ "$NEED_NATIVE_PACK" = "1" ]; then
  echo "[1b/4] Packaging Termux ARM64 native tools from app-ui/tools-manifest.json..."
  python3 "$SCRIPT_DIR/prepare_native_libs.py" \
    --manifest "$REPO_ROOT/app-ui/tools-manifest.json" \
    --jnilibs-dir "$ANDROID_DIR/app/src/main/jniLibs/arm64-v8a" \
    --assets-share-dir "$ANDROID_DIR/app/src/main/assets/native_share"
fi

# Generate local release signing keystore if missing (not committed to git)
if [ ! -f "$ANDROID_DIR/keystore.properties" ] && [ ! -f "$ANDROID_DIR/release-keystore.jks" ]; then
  echo "[2/4] Generating local release signing keystore..."
  KEYTOOL_BIN="${JAVA_HOME:-/data/data/com.termux/files/usr/lib/jvm/java-17-openjdk}/bin/keytool"
  if ! command -v "$KEYTOOL_BIN" >/dev/null 2>&1; then
    KEYTOOL_BIN="keytool"
  fi
  "$KEYTOOL_BIN" -genkeypair -v \
    -keystore "$ANDROID_DIR/release-keystore.jks" \
    -alias ayushserver \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass ayushserver-local -keypass ayushserver-local \
    -dname "CN=AyushServer Studio, O=AyushServer, C=IN" >/dev/null 2>&1

  cat > "$ANDROID_DIR/keystore.properties" << 'EOF'
storeFile=release-keystore.jks
storePassword=ayushserver-local
keyAlias=ayushserver
keyPassword=ayushserver-local
EOF
fi

cd "$ANDROID_DIR"

GRADLE_ARGS=(--no-daemon)
if [ "$(uname -m)" = "aarch64" ] && [ -x "/data/data/com.termux/files/usr/bin/aapt2" ]; then
  GRADLE_ARGS+=("-Pandroid.aapt2FromMavenOverride=/data/data/com.termux/files/usr/bin/aapt2")
fi

if [ -d "/data/data/com.termux/files/usr/lib/jvm/java-17-openjdk" ]; then
  export JAVA_HOME="/data/data/com.termux/files/usr/lib/jvm/java-17-openjdk"
fi

GRADLE_CMD="gradle"
if [ -x "./gradlew" ]; then
  GRADLE_CMD="./gradlew"
fi

CAP_FLAVOR="$(tr '[:lower:]' '[:upper:]' <<< "${FLAVOR:0:1}")${FLAVOR:1}"
echo "[3/4] Running Kotlin unit tests & building ${FLAVOR} Debug + Release APKs..."
"$GRADLE_CMD" "${GRADLE_ARGS[@]}" "test${CAP_FLAVOR}DebugUnitTest" "assemble${CAP_FLAVOR}Debug" "assemble${CAP_FLAVOR}Release"

cp "$ANDROID_DIR/app/build/outputs/apk/${FLAVOR}/debug/app-${FLAVOR}-debug.apk" "$DIST_DIR/AyushServer-debug.apk"
cp "$ANDROID_DIR/app/build/outputs/apk/${FLAVOR}/release/app-${FLAVOR}-release.apk" "$DIST_DIR/AyushServer-release.apk"
cp "$ANDROID_DIR/app/src/main/assets/ayushserver_bundle.tgz" "$DIST_DIR/ayushserver_bundle.tgz"

echo "[4/4] Generating SHA-256 checksums..."
(
  cd "$DIST_DIR"
  rm -f ayushserver_bundle.tar.gz
  sha256sum AyushServer-debug.apk AyushServer-release.apk ayushserver_bundle.tgz > SHA256SUMS.txt
  cat SHA256SUMS.txt
)

echo "[✓] Build complete! Artifacts in $DIST_DIR"
