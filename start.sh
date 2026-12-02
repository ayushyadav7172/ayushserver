#!/data/data/com.termux/files/usr/bin/bash
# ========================================================
# Termux Utility Studio - Launcher Script
# ========================================================

set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

# Load .env if present (ALLOWED_TUNNEL_HOSTS, PORT, ADMIN_TOKEN, etc.)
if [ -f "$SCRIPT_DIR/.env" ]; then
    set -a
    # shellcheck disable=SC1091
    source "$SCRIPT_DIR/.env"
    set +a
fi

PORT="${PORT:-3000}"

# Function to check if server port is in use
is_port_in_use() {
    if command -v node >/dev/null 2>&1; then
        node -e "
        const net = require('net');
        const s = net.createServer();
        s.once('error', (err) => { process.exit(err.code === 'EADDRINUSE' ? 1 : 0); });
        s.once('listening', () => { s.close(); process.exit(0); });
        s.listen($PORT);
        " 2>/dev/null
        [ $? -ne 0 ]
    else
        return 1
    fi
}

# Function to stop running studio instances
stop_studio() {
    local pids
    pids=$(pgrep -f "node.*server\.js" || true)
    if [ -n "$pids" ]; then
        echo "[*] Stopping Termux Utility Studio (PID: $pids)..."
        kill -15 $pids 2>/dev/null || true
        for _ in 1 2 3 4; do
            if ! kill -0 $pids 2>/dev/null; then
                break
            fi
            sleep 0.5
        done
        # Force kill if still lingering
        if kill -0 $pids 2>/dev/null; then
            kill -9 $pids 2>/dev/null || true
            sleep 0.5
        fi
        echo "[✓] Studio stopped."
    else
        echo "[-] No running Studio process found."
    fi
}

# Function to check studio status
status_studio() {
    local pids
    pids=$(pgrep -f "node.*server\.js" || true)
    if [ -n "$pids" ]; then
        echo "==================================================="
        echo "  [✓] Termux Utility Studio is RUNNING (PID: $pids)"
        echo "==================================================="
        echo "  Web URLs:"
        echo "    Home:     http://localhost:$PORT"
        echo "    Media:    http://localhost:$PORT/media"
        echo "    PDF:      http://localhost:$PORT/pdf"
        echo "==================================================="
    else
        echo "[-] Termux Utility Studio is NOT running."
    fi
}

# Handle command-line arguments (stop, restart, status)
case "${1:-}" in
    stop)
        stop_studio
        exit 0
        ;;
    status)
        status_studio
        exit 0
        ;;
    restart)
        echo "[*] Restarting Termux Utility Studio..."
        stop_studio
        sleep 1
        ;;
    start|"")
        # Proceed with normal startup
        ;;
    *)
        echo "Usage: studio [start|stop|restart|status]"
        exit 1
        ;;
esac

echo "==================================================="
echo "  Starting Termux Utility Studio..."
echo "==================================================="

# Check and auto-clean any previously running instance to prevent EADDRINUSE
OLD_PIDS=$(pgrep -f "node.*server\.js" || true)
if [ -n "$OLD_PIDS" ]; then
    echo "[!] Found previously running Studio instance (PID: $OLD_PIDS)."
    echo "[*] Automatically stopping old process to prevent port conflict..."
    stop_studio
    sleep 1
fi

# Double check if port is still occupied (e.g. socket closing delay or other process)
if is_port_in_use; then
    echo "[!] Port $PORT is busy. Waiting for port to be released..."
    for _ in 1 2 3 4; do
        sleep 0.5
        if ! is_port_in_use; then
            break
        fi
    done
    if is_port_in_use; then
        echo "[*] Port still busy. Cleaning up stale node processes..."
        pkill -9 -f "node.*server\.js" 2>/dev/null || true
        sleep 1
    fi
fi

# Check Node.js
if ! command -v node >/dev/null 2>&1; then
    echo "[-] Node.js is not installed. Installing nodejs..."
    pkg update -y && pkg install -y nodejs
fi

# Check FFmpeg
if ! command -v ffmpeg >/dev/null 2>&1; then
    echo "[-] FFmpeg is not installed. Installing ffmpeg..."
    pkg install -y ffmpeg
fi

# Install dependencies if missing
if [ ! -d "node_modules" ]; then
    echo "[+] Installing npm dependencies..."
    npm install
fi

# Check PDF tooling
for tool in qpdf pdftoppm; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        echo "[!] $tool not found. PDF tools need: pkg install qpdf poppler"
    fi
done
if ! command -v gs >/dev/null 2>&1; then
    echo "[!] Ghostscript not found. PDF compression will use qpdf only. Optional: pkg install ghostscript"
fi

# Find local IP address for easy mobile, hotspot (ap0), cellular (ccmni/rmnet), or LAN access
LOCAL_IP=$(ip -4 addr show wlan0 2>/dev/null | grep -oP '(?<=inet\s)\d+(\.\d+){3}' || true)
if [ -z "$LOCAL_IP" ]; then
    LOCAL_IP=$(ip -4 addr show ap0 2>/dev/null | grep -oP '(?<=inet\s)\d+(\.\d+){3}' || true)
fi
if [ -z "$LOCAL_IP" ]; then
    LOCAL_IP=$(ip -4 addr show 2>/dev/null | grep -v '127.0.0.1' | grep -oP '(?<=inet\s)\d+(\.\d+){3}' | head -n 1 || echo "")
fi

echo ""
echo "[✓] Environment ready."
echo "[+] Opening Utility Studio at:"
echo "    Home:     http://localhost:$PORT"
echo "    Media:    http://localhost:$PORT/media"
echo "    PDF:      http://localhost:$PORT/pdf"
if [ -n "$LOCAL_IP" ]; then
    echo "    Network:  http://${LOCAL_IP}:$PORT"
fi
echo ""
echo "Commands: studio stop | studio restart | studio status"
echo "Press Ctrl+C to stop the server."
echo "==================================================="

exec node server.js
