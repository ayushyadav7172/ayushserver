#!/data/data/com.termux/files/usr/bin/bash
# ========================================================
# Cloudflare Quick Tunnel Stopper
# Usage:
#   cloudstop          # Stops all active tunnels
#   cloudstop 5000     # Stops tunnel for specific port
#   cstop              # Shortcut alias
# ========================================================

GREEN="\033[1;32m"
YELLOW="\033[1;33m"
CYAN="\033[1;36m"
BOLD="\033[1m"
RESET="\033[0m"

echo -e "${CYAN}====================================================${RESET}"
echo -e "${BOLD}         STOPPING CLOUDFLARE TUNNELS                ${RESET}"
echo -e "${CYAN}====================================================${RESET}"

if [ $# -gt 0 ]; then
    PORT="$1"
    if pkill -f "cloudflared tunnel --url http://127.0.0.1:$PORT" > /dev/null 2>&1; then
        echo -e "${GREEN}[✓] Port $PORT ka Quick Tunnel band ho gaya!${RESET}"
    else
        echo -e "${YELLOW}[-] Port $PORT ke liye koi active Quick Tunnel nahi mila.${RESET}"
    fi
else
    if pkill -f "cloudflared tunnel --url http://127.0.0.1:" > /dev/null 2>&1; then
        echo -e "${GREEN}[✓] Sabhi Cloudflare Quick Tunnels band ho gaye!${RESET}"
    else
        echo -e "${YELLOW}[-] Koi Cloudflare Quick Tunnel active nahi tha.${RESET}"
    fi
fi

echo -e "${CYAN}====================================================${RESET}"
