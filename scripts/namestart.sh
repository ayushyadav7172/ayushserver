#!/data/data/com.termux/files/usr/bin/bash
# ========================================================
# Cloudflare Named Tunnel Launcher (Custom Domain)
# Usage:
#   namestart           # Start named tunnel (auto-setup on first run)
#   namestart setup     # Reconfigure tunnel token & custom domain
#   namestart status    # Check named tunnel status
#   namestart logs      # View named tunnel logs
#   nstart              # Shortcut alias
# ========================================================

set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
LOG_DIR="$APP_DIR/logs"
TOKEN_FILE="$APP_DIR/tunnel.token"
ENV_FILE="$APP_DIR/.env"
LOG_FILE="$LOG_DIR/named-tunnel.log"
CF_CONFIG="$HOME/.cloudflared/config.yml"
METRICS_ADDR="localhost:20250"

mkdir -p "$LOG_DIR"

GREEN="\033[1;32m"
CYAN="\033[1;36m"
YELLOW="\033[1;33m"
RED="\033[1;31m"
BOLD="\033[1m"
RESET="\033[0m"

# Load .env if present
load_env() {
    if [ -f "$ENV_FILE" ]; then
        set -a
        # shellcheck disable=SC1090
        source "$ENV_FILE"
        set +a
    fi
}

# Upsert a key=value pair inside .env safely
upsert_env() {
    local key="$1"
    local val="$2"
    touch "$ENV_FILE"
    chmod 600 "$ENV_FILE"
    if grep -qE "^${key}=" "$ENV_FILE" 2>/dev/null; then
        grep -vE "^${key}=" "$ENV_FILE" > "${ENV_FILE}.tmp" || true
        mv "${ENV_FILE}.tmp" "$ENV_FILE"
    fi
    printf '%s="%s"\n' "$key" "$val" >> "$ENV_FILE"
}

# Extract clean token even if full cloudflared command was pasted
clean_token() {
    local raw="$1"
    raw="$(echo "$raw" | tr -d '\r\n' | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')"
    if [[ "$raw" == *"--token"* ]]; then
        raw="$(echo "$raw" | sed -E 's/.*--token[[:space:]]+([^[:space:]]+).*/\1/')"
    elif [[ "$raw" == *"service install"* ]]; then
        raw="$(echo "$raw" | sed -E 's/.*service[[:space:]]+install[[:space:]]+([^[:space:]]+).*/\1/')"
    fi
    echo "$raw"
}

# Normalize domain input (strip protocol and trailing path)
clean_domain() {
    local d="$1"
    d="$(echo "$d" | tr -d '\r\n' | sed -E 's#^https?://##i; s#/.*$##; s/^[[:space:]]*//; s/[[:space:]]*$//')"
    echo "$d"
}

run_interactive_setup() {
    echo -e "${CYAN}====================================================${RESET}"
    echo -e "${BOLD}   CLOUDFLARE NAMED TUNNEL - FIRST-TIME SETUP       ${RESET}"
    echo -e "${CYAN}====================================================${RESET}"
    echo -e "1. Cloudflare Dashboard -> ${BOLD}Zero Trust${RESET} -> ${BOLD}Networks${RESET} -> ${BOLD}Tunnels${RESET}"
    echo -e "2. Tunnel banayein (e.g. 'ayushserver') aur ${BOLD}Public Hostname${RESET} add karein:"
    echo -e "   (Type: ${CYAN}HTTP${RESET}, URL: ${CYAN}127.0.0.1:3000${RESET})"
    echo -e "3. Wahan diya gaya ${BOLD}Tunnel Token${RESET} (ya poori command) neeche paste karein.\n"

    local raw_token=""
    while [ -z "$raw_token" ]; do
        read -r -p "🔑 Cloudflare Tunnel Token paste karein: " raw_token
        raw_token="$(clean_token "$raw_token")"
        if [ -z "$raw_token" ]; then
            echo -e "${RED}[!] Token empty hai. Kripya valid token paste karein.${RESET}"
        fi
    done

    printf '%s\n' "$raw_token" > "$TOKEN_FILE"
    chmod 600 "$TOKEN_FILE"
    echo -e "${GREEN}[✓] Token securely saved to tunnel.token (gitignored).${RESET}"

    echo ""
    read -r -p "🌐 Apna Custom Domain likhein (e.g. studio.example.com) [Optional]: " raw_domain
    local domain
    domain="$(clean_domain "$raw_domain")"
    if [ -n "$domain" ]; then
        upsert_env "NAMED_TUNNEL_DOMAIN" "$domain"
        upsert_env "ALLOWED_TUNNEL_HOSTS" "${domain},trycloudflare.com"
        echo -e "${GREEN}[✓] Domain '$domain' CORS allowlist me save ho gaya (.env).${RESET}"
        ENV_UPDATED=true
    else
        echo -e "${YELLOW}[i] Domain skip kiya gaya. Agar API CORS issue aaye to .env me ALLOWED_TUNNEL_HOSTS set karein.${RESET}"
    fi
    echo ""
}

# Parse live ingress routes (hostname|service) dynamically from cloudflared log / config
get_live_routes() {
    node -e '
    const fs = require("fs");
    const logFile = process.argv[1];
    const cfConfig = process.argv[2];
    const fallbackDomain = process.argv[3];
    const routes = [];

    if (logFile && fs.existsSync(logFile)) {
      try {
        const lines = fs.readFileSync(logFile, "utf8").split("\n")
          .filter(l => l.includes("Updated to new configuration config="));
        if (lines.length > 0) {
          const last = lines[lines.length - 1];
          const m = last.match(/config="((?:[^"\\]|\\.)*)"/);
          if (m) {
            const cfg = JSON.parse(JSON.parse("\"" + m[1] + "\""));
            for (const r of (cfg.ingress || [])) {
              if (r && r.hostname) {
                routes.push(`${r.hostname}|${r.service || ""}`);
              }
            }
          }
        }
      } catch (_) {}
    }

    if (routes.length === 0 && cfConfig && fs.existsSync(cfConfig)) {
      try {
        const yml = fs.readFileSync(cfConfig, "utf8");
        const blocks = yml.split(/^\s*-\s+/m);
        for (const b of blocks) {
          const h = b.match(/hostname:\s*([^\s#]+)/);
          const s = b.match(/service:\s*([^\s#]+)/);
          if (h && h[1]) routes.push(`${h[1]}|${s ? s[1] : ""}`);
        }
      } catch (_) {}
    }

    if (routes.length === 0 && fallbackDomain) {
      routes.push(`${fallbackDomain}|`);
    }

    for (const r of routes) console.log(r);
    ' "$LOG_FILE" "$CF_CONFIG" "${NAMED_TUNNEL_DOMAIN:-}" 2>/dev/null || true
}

# Print live routes cleanly
print_live_routes() {
    local routes="$1"
    if [ -n "$routes" ]; then
        echo -e "${BOLD}🌐 Live Public URLs:${RESET}"
        while IFS='|' read -r host svc; do
            [ -z "$host" ] && continue
            if [ -n "$svc" ]; then
                echo -e "   👉 ${GREEN}${BOLD}https://${host}${RESET}  →  ${CYAN}${svc}${RESET}"
            else
                echo -e "   👉 ${GREEN}${BOLD}https://${host}${RESET}"
            fi
        done <<< "$routes"
    else
        echo -e "${GREEN}[✓] Tunnel Cloudflare edge se successfully connect ho gaya!${RESET}"
        echo -e "    Apne Cloudflare Dashboard me set kiya gaya domain open karein."
    fi
}

# Sync .env dynamically with live Cloudflare routes so CORS stays updated automatically
sync_env_with_routes() {
    local routes="$1"
    [ -z "$routes" ] && return 0

    local primary_host=""
    local host_list=()
    while IFS='|' read -r host svc; do
        [ -z "$host" ] && continue
        if [ -z "$primary_host" ]; then
            primary_host="$host"
        fi
        host_list+=("$host")
    done <<< "$routes"

    [ ${#host_list[@]} -eq 0 ] && return 0

    local prev_allowed="${ALLOWED_TUNNEL_HOSTS:-}"
    local prev_domain="${NAMED_TUNNEL_DOMAIN:-}"

    # Build deduplicated ALLOWED_TUNNEL_HOSTS (live hosts + trycloudflare.com)
    local merged
    merged=$(node -e '
      const live = process.argv[1].split(",").filter(Boolean);
      const set = new Set(live.map(s => s.trim().toLowerCase()));
      set.add("trycloudflare.com");
      console.log(Array.from(set).join(","));
    ' "$(IFS=,; echo "${host_list[*]}")")

    if [ "$prev_domain" != "$primary_host" ] || [ "$prev_allowed" != "$merged" ]; then
        upsert_env "NAMED_TUNNEL_DOMAIN" "$primary_host"
        upsert_env "ALLOWED_TUNNEL_HOSTS" "$merged"
        load_env
        if [ "$prev_allowed" != "$merged" ]; then
            ROUTE_ENV_UPDATED=true
        fi
    fi
}

show_status() {
    load_env
    local pids
    pids=$(pgrep -f "cloudflared tunnel.* run" || true)
    echo -e "${CYAN}====================================================${RESET}"
    echo -e "${BOLD}         CLOUDFLARE NAMED TUNNEL STATUS             ${RESET}"
    echo -e "${CYAN}====================================================${RESET}"
    if [ -n "$pids" ]; then
        echo -e "${GREEN}[✓] Named Tunnel RUNNING (PID: $pids)${RESET}"
        local routes
        routes="$(get_live_routes)"
        if [ -n "$routes" ]; then
            while IFS='|' read -r host svc; do
                [ -z "$host" ] && continue
                if [ -n "$svc" ]; then
                    echo -e "    Live URL: ${GREEN}https://${host}${RESET} → ${CYAN}${svc}${RESET}"
                else
                    echo -e "    Live URL: ${GREEN}https://${host}${RESET}"
                fi
            done <<< "$routes"
        fi
        if [ -f "$LOG_FILE" ]; then
            local conn_count
            conn_count=$(grep -c "Registered tunnel connection" "$LOG_FILE" 2>/dev/null || echo "0")
            echo -e "    Active Connections: $conn_count"
        fi
    else
        echo -e "${YELLOW}[-] Named Tunnel NOT running.${RESET}"
    fi
    echo -e "${CYAN}====================================================${RESET}"
}

load_env
ENV_UPDATED=false

case "${1:-start}" in
    status)
        show_status
        exit 0
        ;;
    logs)
        if [ -f "$LOG_FILE" ]; then
            tail -n 40 "$LOG_FILE"
        else
            echo -e "${YELLOW}[-] Koi named-tunnel log abhi nahi bana hai.${RESET}"
        fi
        exit 0
        ;;
    setup)
        run_interactive_setup
        load_env
        ;;
    start)
        ;;
    *)
        echo "Usage: namestart [start|setup|status|logs]"
        exit 1
        ;;
esac

echo -e "${CYAN}====================================================${RESET}"
echo -e "${BOLD}       CLOUDFLARE NAMED TUNNEL LAUNCHER             ${RESET}"
echo -e "${CYAN}====================================================${RESET}"

# 1. Check cloudflared installed
if ! command -v cloudflared >/dev/null 2>&1; then
    echo -e "${RED}[-] cloudflared is not installed.${RESET}"
    echo -e "${YELLOW}[*] Installing cloudflared via pkg...${RESET}"
    pkg update -y && pkg install -y cloudflared
fi

# 2. Resolve token or CLI config.yml
TOKEN=""
USE_CONFIG=false

if [ -f "$TOKEN_FILE" ]; then
    TOKEN="$(clean_token "$(cat "$TOKEN_FILE")")"
elif [ -n "${CLOUDFLARE_TUNNEL_TOKEN:-}" ]; then
    TOKEN="$(clean_token "$CLOUDFLARE_TUNNEL_TOKEN")"
elif [ -f "$CF_CONFIG" ]; then
    USE_CONFIG=true
fi

if [ -z "$TOKEN" ] && [ "$USE_CONFIG" = false ]; then
    echo -e "${YELLOW}[!] Koi Named Tunnel token ya config.yml nahi mila.${RESET}"
    echo -e "${YELLOW}[*] First-time setup shuru ho raha hai...${RESET}\n"
    run_interactive_setup
    load_env
    if [ -f "$TOKEN_FILE" ]; then
        TOKEN="$(clean_token "$(cat "$TOKEN_FILE")")"
    fi
fi

# 3. Ensure AyushServer (Port 3000) is running with latest .env
PORT="${PORT:-3000}"
if curl -s --connect-timeout 1 "http://127.0.0.1:${PORT}" > /dev/null 2>&1; then
    if [ "$ENV_UPDATED" = true ]; then
        echo -e "${YELLOW}[*] Naya domain .env apply karne ke liye AyushServer restart ho raha hai...${RESET}"
        old_server_pids=$(pgrep -f "node.*server\.js" || true)
        if [ -n "$old_server_pids" ]; then
            kill -15 $old_server_pids 2>/dev/null || true
            sleep 1
        fi
        (cd "$APP_DIR" && nohup node server.js >> "$LOG_DIR/server.log" 2>&1 &)
        sleep 2
        echo -e "${GREEN}[✓] Port $PORT (AyushServer) updated env ke sath active hai.${RESET}"
    else
        echo -e "${GREEN}[✓] Port $PORT (AyushServer) active hai.${RESET}"
    fi
else
    echo -e "${YELLOW}[*] Port $PORT (AyushServer) start ho raha hai...${RESET}"
    (cd "$APP_DIR" && nohup node server.js >> "$LOG_DIR/server.log" 2>&1 &)
    sleep 2
    echo -e "${GREEN}[✓] Port $PORT (AyushServer) started.${RESET}"
fi

# 4. Stop only existing Named Tunnel (keeps Quick Tunnels untouched!)
pkill -f "cloudflared tunnel.* run" > /dev/null 2>&1 || true
sleep 1
> "$LOG_FILE"

# 5. Launch Named Tunnel in background
echo -e "${BOLD}[*] Cloudflare Named Tunnel start ho raha hai...${RESET}"
if [ -n "$TOKEN" ]; then
    nohup cloudflared tunnel --metrics "$METRICS_ADDR" run --token "$TOKEN" </dev/null > "$LOG_FILE" 2>&1 &
else
    nohup cloudflared tunnel --metrics "$METRICS_ADDR" run </dev/null > "$LOG_FILE" 2>&1 &
fi
disown

# 6. Wait for tunnel registration confirmation & dynamic route config
echo -ne "${CYAN}[*] Cloudflare edge se connect ho raha hai${RESET}"
connected=false
failed=false
config_wait=0

for i in {1..20}; do
    sleep 1
    echo -ne "${CYAN}.${RESET}"
    if grep -q "Registered tunnel connection" "$LOG_FILE" 2>/dev/null; then
        connected=true
        if grep -q "Updated to new configuration config=" "$LOG_FILE" 2>/dev/null || [ "$USE_CONFIG" = true ]; then
            break
        fi
        config_wait=$((config_wait + 1))
        if [ "$config_wait" -ge 4 ]; then
            break
        fi
    fi
    if grep -qiE "unauthorized|invalid tunnel token|ERR.*failed to" "$LOG_FILE" 2>/dev/null; then
        failed=true
        break
    fi
done
echo ""

echo -e "\n${CYAN}====================================================${RESET}"
if [ "$connected" = true ]; then
    ROUTE_ENV_UPDATED=false
    LIVE_ROUTES="$(get_live_routes)"
    sync_env_with_routes "$LIVE_ROUTES"

    # Restart AyushServer only if dynamic route sync changed ALLOWED_TUNNEL_HOSTS
    if [ "$ROUTE_ENV_UPDATED" = true ]; then
        old_server_pids=$(pgrep -f "node.*server\.js" || true)
        if [ -n "$old_server_pids" ]; then
            kill -15 $old_server_pids 2>/dev/null || true
            sleep 1
            (cd "$APP_DIR" && nohup node server.js >> "$LOG_DIR/server.log" 2>&1 &)
            sleep 1
        fi
    fi

    echo -e "${GREEN}${BOLD}       CLOUDFLARE NAMED TUNNEL LIVE HAI!            ${RESET}"
    echo -e "${CYAN}====================================================${RESET}"
    print_live_routes "$LIVE_ROUTES"
elif [ "$failed" = true ]; then
    echo -e "${RED}[!] Tunnel start karne me error aaya (Invalid token ya network issue).${RESET}"
    echo -e "    Log dekhein: ${YELLOW}cat $LOG_FILE${RESET}"
    echo -e "    Token dubara set karne ke liye: ${CYAN}nstart setup${RESET}"
else
    echo -e "${YELLOW}[i] Tunnel background me connect ho raha hai.${RESET}"
    echo -e "    Status check karne ke liye: ${CYAN}nstart status${RESET}"
    echo -e "    Logs dekhne ke liye:        ${CYAN}nstart logs${RESET}"
fi

echo -e "${CYAN}====================================================${RESET}"
echo -e "Band karne ke liye: ${YELLOW}namestop${RESET} ya ${YELLOW}nstop${RESET}"
echo -e "Quick Tunnel (alag se): ${CYAN}cstart${RESET} / ${CYAN}cstop${RESET}"
echo -e "${CYAN}====================================================${RESET}"
