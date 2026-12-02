#!/data/data/com.termux/files/usr/bin/bash
# ========================================================
# Cloudflare Multi-Port Quick Tunnel Launcher
# Usage:
#   cloudstart                  # Starts default ports (3000 & 5000)
#   cloudstart 3000 5000 8080   # Starts custom / future ports
#   cstart                      # Shortcut alias
# ========================================================

set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
LOG_DIR="$APP_DIR/logs"
mkdir -p "$LOG_DIR"

# Load .env if present (so server.js inherits ALLOWED_TUNNEL_HOSTS, PORT, etc.)
if [ -f "$APP_DIR/.env" ]; then
    set -a
    # shellcheck disable=SC1091
    source "$APP_DIR/.env"
    set +a
fi

GREEN="\033[1;32m"
CYAN="\033[1;36m"
YELLOW="\033[1;33m"
RED="\033[1;31m"
BOLD="\033[1m"
RESET="\033[0m"

# 1. Determine ports to tunnel
if [ $# -gt 0 ]; then
    PORTS=("$@")
elif [ -n "$TUNNEL_PORTS" ]; then
    read -ra PORTS <<< "$TUNNEL_PORTS"
else
    PORTS=(3000 5000)
fi

echo -e "${CYAN}====================================================${RESET}"
echo -e "${BOLD}     CLOUDFLARE MULTI-PORT QUICK TUNNEL             ${RESET}"
echo -e "${CYAN}====================================================${RESET}"
echo -e "Target Ports: ${BOLD}${PORTS[*]}${RESET}\n"

# 2. Check cloudflared installed
if ! command -v cloudflared >/dev/null 2>&1; then
    echo -e "${RED}[-] cloudflared is not installed.${RESET}"
    echo -e "${YELLOW}[*] Installing cloudflared via pkg...${RESET}"
    pkg update -y && pkg install -y cloudflared
fi

# 3. If port 3000 is included, check if AyushServer is running
for p in "${PORTS[@]}"; do
    if [ "$p" = "3000" ]; then
        if curl -s --connect-timeout 1 http://127.0.0.1:3000 > /dev/null 2>&1; then
            echo -e "${GREEN}[✓] Port 3000 (AyushServer) active hai.${RESET}"
        else
            echo -e "${YELLOW}[*] Port 3000 (AyushServer) start ho raha hai...${RESET}"
            (cd "$APP_DIR" && nohup node server.js >> "$LOG_DIR/server.log" 2>&1 &)
            sleep 2
        fi
    else
        if curl -s --connect-timeout 1 "http://127.0.0.1:$p" > /dev/null 2>&1; then
            echo -e "${GREEN}[✓] Port $p service active hai.${RESET}"
        else
            echo -e "${YELLOW}[i] Port $p service abhi offline hai (tunnel link create kiya ja raha hai).${RESET}"
        fi
    fi
done

# 4. Stop existing quick tunnels to avoid conflicts (keeps named tunnels running)
pkill -f "cloudflared tunnel --url http://127.0.0.1:" > /dev/null 2>&1 || true
sleep 1

# 5. Start quick tunnels for each port in parallel
echo -e "\n${BOLD}[*] Cloudflare Tunnels start ho rahe hain...${RESET}"

METRICS_BASE=20240
declare -A LOG_FILES
declare -A URL_MAP

idx=0
for p in "${PORTS[@]}"; do
    m_port=$((METRICS_BASE + idx))
    log_file="$LOG_DIR/cf_${p}.log"
    LOG_FILES["$p"]="$log_file"
    URL_MAP["$p"]=""
    > "$log_file"

    nohup cloudflared tunnel --url "http://127.0.0.1:$p" --metrics "localhost:$m_port" </dev/null > "$log_file" 2>&1 &
    disown
    idx=$((idx + 1))
done

# 6. Wait and fetch live URLs from logs
echo -ne "${CYAN}[*] Links generate ho rahe hain${RESET}"
all_found=false

for i in {1..20}; do
    sleep 1
    echo -ne "${CYAN}.${RESET}"
    all_found=true
    for p in "${PORTS[@]}"; do
        if [ -z "${URL_MAP[$p]}" ]; then
            u=$(grep -oE "https://[a-zA-Z0-9.-]+\.trycloudflare\.com" "${LOG_FILES[$p]}" 2>/dev/null | tail -n 1 || true)
            if [ -n "$u" ]; then
                URL_MAP["$p"]="$u"
            else
                all_found=false
            fi
        fi
    done
    if [ "$all_found" = true ]; then
        break
    fi
done
echo ""

# 7. Display Results
echo -e "\n${CYAN}====================================================${RESET}"
echo -e "${GREEN}${BOLD}           TEMPORARY PUBLIC LINKS READY!            ${RESET}"
echo -e "${CYAN}====================================================${RESET}"

has_429=false

for p in "${PORTS[@]}"; do
    echo -e "${BOLD}🌐 Port $p Live URL:${RESET}"
    if [ -n "${URL_MAP[$p]}" ]; then
        echo -e "   👉 ${GREEN}${BOLD}${URL_MAP[$p]}${RESET}"
    else
        log="${LOG_FILES[$p]}"
        if grep -q "status 429" "$log" 2>/dev/null; then
            echo -e "   ❌ ${RED}Cloudflare rate limit hit (HTTP 429)${RESET}"
            has_429=true
        else
            echo -e "   ❌ ${RED}Link nahi mil paya. Log check karein: cat $log${RESET}"
        fi
    fi
    echo ""
done

if [ "$has_429" = true ]; then
    echo -e "${YELLOW}[TIP] Agar Cloudflare rate limit aaye to phone ka Airplane mode 5 second ke liye ON/OFF karke dobara 'cstart' chalayein!${RESET}\n"
fi

echo -e "${CYAN}====================================================${RESET}"
echo -e "Tunnels band karne ke liye: ${YELLOW}cloudstop${RESET} ya ${YELLOW}cstop${RESET}"
echo -e "Kisi specific port ko tunnel karna ho: ${CYAN}cstart <port1> <port2> ...${RESET}"
echo -e "${CYAN}====================================================${RESET}"
