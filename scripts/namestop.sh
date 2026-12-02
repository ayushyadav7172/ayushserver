#!/data/data/com.termux/files/usr/bin/bash
# ========================================================
# Cloudflare Named Tunnel Stopper
# Usage:
#   namestop    # Stops only Named Tunnel (keeps Quick Tunnels active)
#   nstop       # Shortcut alias
# ========================================================

GREEN="\033[1;32m"
YELLOW="\033[1;33m"
CYAN="\033[1;36m"
BOLD="\033[1m"
RESET="\033[0m"

echo -e "${CYAN}====================================================${RESET}"
echo -e "${BOLD}       STOPPING CLOUDFLARE NAMED TUNNEL             ${RESET}"
echo -e "${CYAN}====================================================${RESET}"

if pkill -f "cloudflared tunnel.* run" > /dev/null 2>&1; then
    echo -e "${GREEN}[✓] Cloudflare Named Tunnel band ho gaya!${RESET}"
else
    echo -e "${YELLOW}[-] Koi active Named Tunnel nahi mila.${RESET}"
fi

echo -e "${CYAN}====================================================${RESET}"
