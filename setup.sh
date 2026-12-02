#!/data/data/com.termux/files/usr/bin/bash
# ========================================================
# AyushServer - Environment & Shortcut Setup
# ========================================================
set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

echo "🚀 Setting up AyushServer shortcuts and environment..."

chmod +x start.sh setup.sh update.sh scripts/*.sh 2>/dev/null || true

# Check & install missing Termux dependencies in one pass
MISSING_PKGS=()
command -v node >/dev/null 2>&1 || MISSING_PKGS+=(nodejs)
command -v ffmpeg >/dev/null 2>&1 || MISSING_PKGS+=(ffmpeg)
command -v qpdf >/dev/null 2>&1 || MISSING_PKGS+=(qpdf)
command -v pdftoppm >/dev/null 2>&1 || MISSING_PKGS+=(poppler)
command -v cloudflared >/dev/null 2>&1 || MISSING_PKGS+=(cloudflared)

if [ ${#MISSING_PKGS[@]} -gt 0 ]; then
    echo "[-] Installing missing Termux packages: ${MISSING_PKGS[*]}..."
    pkg update -y && pkg install -y "${MISSING_PKGS[@]}"
fi

# Install Node.js dependencies if missing (fresh clone / recovery)
if [ ! -d "node_modules" ] && command -v npm >/dev/null 2>&1; then
    echo "[+] Installing npm dependencies..."
    npm install --no-audit --no-fund
fi

# 1. Install global binaries in Termux $PREFIX/bin (works from any directory)
if [ -d "$PREFIX/bin" ] && [ -w "$PREFIX/bin" ]; then
    # Global 'studio' command
    cat << EOF > "$PREFIX/bin/studio"
#!/data/data/com.termux/files/usr/bin/bash
exec bash "$SCRIPT_DIR/start.sh" "\$@"
EOF
    chmod +x "$PREFIX/bin/studio"

    # Global 'cloudstart' command
    cat << EOF > "$PREFIX/bin/cloudstart"
#!/data/data/com.termux/files/usr/bin/bash
exec bash "$SCRIPT_DIR/scripts/cloudstart.sh" "\$@"
EOF
    chmod +x "$PREFIX/bin/cloudstart"

    # Global 'cloudstop' command
    cat << EOF > "$PREFIX/bin/cloudstop"
#!/data/data/com.termux/files/usr/bin/bash
exec bash "$SCRIPT_DIR/scripts/cloudstop.sh" "\$@"
EOF
    chmod +x "$PREFIX/bin/cloudstop"

    # Fast aliases 'cstart' and 'cstop'
    ln -sf "$PREFIX/bin/cloudstart" "$PREFIX/bin/cstart"
    ln -sf "$PREFIX/bin/cloudstop" "$PREFIX/bin/cstop"

    # Global 'namestart' & 'namestop' commands (Cloudflare Named Tunnel)
    cat << EOF > "$PREFIX/bin/namestart"
#!/data/data/com.termux/files/usr/bin/bash
exec bash "$SCRIPT_DIR/scripts/namestart.sh" "\$@"
EOF
    chmod +x "$PREFIX/bin/namestart"

    cat << EOF > "$PREFIX/bin/namestop"
#!/data/data/com.termux/files/usr/bin/bash
exec bash "$SCRIPT_DIR/scripts/namestop.sh" "\$@"
EOF
    chmod +x "$PREFIX/bin/namestop"

    # Fast aliases 'nstart' and 'nstop'
    ln -sf "$PREFIX/bin/namestart" "$PREFIX/bin/nstart"
    ln -sf "$PREFIX/bin/namestop" "$PREFIX/bin/nstop"

    # Global 'update-ayushserver' command
    cat << EOF > "$PREFIX/bin/update-ayushserver"
#!/data/data/com.termux/files/usr/bin/bash
exec bash "$SCRIPT_DIR/update.sh" "\$@"
EOF
    chmod +x "$PREFIX/bin/update-ayushserver"

    # Global 'update' command (supports 'update ayushserver')
    cat << 'EOF' > "$PREFIX/bin/update"
#!/data/data/com.termux/files/usr/bin/bash
TARGET_DIR="${AYUSHSERVER_DIR:-$HOME/ayushserver}"
if [ "$1" = "ayushserver" ] || [ -z "$1" ]; then
    if [ -f "$TARGET_DIR/update.sh" ]; then
        exec bash "$TARGET_DIR/update.sh"
    elif [ -f "./update.sh" ]; then
        exec bash "./update.sh"
    else
        echo "❌ AyushServer directory not found at $TARGET_DIR"
        exit 1
    fi
else
    exec pkg update "$@"
fi
EOF
    chmod +x "$PREFIX/bin/update"
fi

# 2. Configure ~/.bashrc for interactive shells
BASHRC="$HOME/.bashrc"
touch "$BASHRC"

# Clean old entries
if [ -f "$BASHRC" ]; then
    sed -i '/# --- AyushServer Shortcuts ---/,/# --- End AyushServer Shortcuts ---/d' "$BASHRC" || true
fi

cat << EOF >> "$BASHRC"
# --- AyushServer Shortcuts ---
studio() {
    (cd "$SCRIPT_DIR" && bash ./start.sh "\$@")
}
alias cstart='cloudstart'
alias cstop='cloudstop'
alias nstart='namestart'
alias nstop='namestop'
alias update-ayushserver='cd "$SCRIPT_DIR" && ./update.sh'

update() {
    if [ "\$1" = "ayushserver" ] || [ -z "\$1" ]; then
        (cd "$SCRIPT_DIR" && ./update.sh)
    else
        command pkg update "\$@"
    fi
}
# --- End AyushServer Shortcuts ---
EOF

echo ""
echo "========================================================"
echo "  ✅ Setup complete!"
echo "  🚀 App chalu karne ke liye:      'studio'"
echo "  🌐 Quick Tunnel Link ke liye:    'cloudstart' (ya 'cstart')"
echo "  🛑 Quick Tunnel band karein:     'cloudstop' (ya 'cstop')"
echo "  🏠 Custom Domain Named Tunnel:   'namestart' (ya 'nstart')"
echo "  🛑 Named Tunnel band karein:     'namestop' (ya 'nstop')"
echo "  🔄 Latest update lene ke liye:   'update ayushserver'"
echo "========================================================"
