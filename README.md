# AyushServer — Termux Media, Image & PDF Processing Studio

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android%20Termux-blue?logo=android&logoColor=white" alt="Platform">
  <img src="https://img.shields.io/badge/Node.js-v20%2B-green?logo=node.js&logoColor=white" alt="Node.js">
  <img src="https://img.shields.io/badge/FFmpeg-Ready-red?logo=ffmpeg&logoColor=white" alt="FFmpeg">
  <img src="https://img.shields.io/badge/Database-SQLite%20WAL-lightgrey?logo=sqlite&logoColor=white" alt="SQLite">
  <img src="https://img.shields.io/badge/Tests-95%20Passed-brightgreen?logo=checkmarx&logoColor=white" alt="Tests">
  <img src="https://img.shields.io/badge/License-MIT-blue.svg" alt="License">
</p>

**AyushServer** turns any Android phone (using **Termux**) into a fast, private, self-hosted web studio for **Video/Audio editing, Image processing, and PDF tools** — with zero cloud dependency and full offline support.

Think of it like having your own personal server running right inside your phone: open a browser on your phone, laptop, or tablet, and convert videos, compress PDFs, edit images, or monitor system health in real time.

---

## 📑 Table of Contents

1. [What This Project Does (Studios & Features)](#-1-what-this-project-does-studios--features)
2. [How Login & Security Work (Admin vs Guest)](#-2-how-login--security-work-admin-vs-guest)
3. [Quick Setup in Termux (1-Command Install)](#-3-quick-setup-in-termux-1-command-install)
4. [Daily Commands & Shortcuts](#-4-daily-commands--shortcuts)
5. [How to Open & Share Online (Local, Wi-Fi & Cloudflare)](#-5-how-to-open--share-online-local-wi-fi--cloudflare)
6. [How to Add More Port Cards to the Home Page in the Future](#-6-how-to-add-more-port-cards-to-the-home-page-in-the-future)
7. [Updating & Running Manually](#-7-updating--running-manually)
8. [Project Architecture & File Structure](#-8-project-architecture--file-structure)
9. [API Reference & Testing](#-9-api-reference--testing)
10. [Security, Battery & Real-World Limits](#-10-security-battery--real-world-limits)
11. [License & Credits](#-11-license--credits)

---

## 🎯 1. What This Project Does (Studios & Features)

Once you sign in, the **Home Launchpad** (`/`) gives you quick access to 4 built-in studios plus an optional local app link:

### 🎬 Media Studio (`/media`)
Powered by **FFmpeg** for fast video & audio processing:
- **Format Conversion:** Convert MP4, WebM, MKV, AVI, MOV, and GIF (supports ultra-fast lossless stream copy `-c:v copy`).
- **Audio Tools:** Extract audio to MP3, AAC, FLAC, WAV, or OGG, or replace audio tracks without re-encoding video.
- **Video Compression:** Reduce file size using CRF (18–35) and speed presets (`ultrafast` to `slow`).
- **Trim, Scale, Rotate & Mirror:** Cut exact timestamps, resize to 1080p/720p/480p/360p, rotate 90°/180°, or flip.
- **High-Quality GIF Maker:** Two-pass `palettegen` + `paletteuse` pipeline.
- **Live Progress (SSE):** Real-time percentage, FPS, speed (`3.4x`), and ETA updates.

### 🖼️ Image Studio (`/image`)
Powered by **Sharp** (`libvips`):
- **Convert Formats:** WebP, AVIF, PNG, JPEG, TIFF.
- **Optimize & Resize:** Compress images with quality sliders, crop, resize, rotate, and flip.
- **Filters & Metadata:** Grayscale, blur, sharpen, negate, brightness, and EXIF/dimension inspection.

### 📄 PDF Studio (`/pdf`)
Powered by **qpdf**, **Poppler**, and **Ghostscript**:
- **Merge & Split:** Combine multiple PDFs or extract specific page ranges.
- **Compress PDFs:** Reduce PDF file size (`screen`, `ebook`, `printer` quality presets).
- **Security & Layout:** Lock/encrypt PDFs with passwords, rotate pages (90°, 180°, 270°), and extract text/images.

### 📊 Live Dashboard (`/dashboard`) — *Admin Only*
- Monitor RAM, CPU/process health, disk space, active FFmpeg queue, and full job logs.
- Adjust worker concurrency (1–10), run manual cleanup, or create/restore SQLite database backups.

### 🌐 Simple HTTP Server Card (`Port 5000`)
On the Home Page, the **Simple HTTP Server** card connects to Android's `com.phlox.simpleserver` app on port `5000` with live status checking (`🟢 Port 5000 • Online` / `⚪ Port 5000 • Inactive`):
- **On Localhost / Wi-Fi / Hotspot:** Automatically opens `http://<your-ip>:5000`.
- **On a Custom Cloudflare Domain (e.g., `https://ayushserver.dpdns.org`):** Automatically switches to **`https://app.<your-domain>`** (`https://app.ayushserver.dpdns.org`) and checks port `5000` safely through `/api/simpleserver-status`.

---

## 🔐 2. How Login & Security Work (Admin vs Guest)

AyushServer protects your personal phone storage (`/sdcard`) while still letting friends or guests use the conversion tools safely.

### First-Time Admin Setup
- When you open `/login` for the very first time, it asks you to **Create Admin Account**.
- After creating the Admin account once, the registration page is **permanently locked** (`HTTP 403`).

### Admin vs Guest Permissions

| Feature | 🛡️ Admin User | 👤 Guest User |
| :--- | :---: | :---: |
| **Browse Phone Storage (`/sdcard`, `DCIM`, `Download`)** | ✅ Full Access | ❌ Locked (`403`) |
| **Direct-Path Processing (No duplicate upload copy)** | ✅ Yes | ❌ Upload Sandbox Only |
| **Upload & Convert Media / Images / PDFs** | ✅ Yes | ✅ Yes |
| **Live System Dashboard (`/dashboard`)** | ✅ Full Access | ❌ Locked (`403`) |
| **Database Backup & Manual Cleanup** | ✅ Full Access | ❌ Locked (`403`) |
| **Auto-Logout Timer** | ⏱️ 1 Hour idle | ⏱️ 1 Hour idle |

### Forgot Admin Password? (Terminal Reset Only)
For security, there is **no web "Forgot Password" link**. Reset it directly in Termux:
```bash
npm run reset-admin
```
Quick CLI flags:
```bash
node scripts/reset-admin.js --password <newPassword>
node scripts/reset-admin.js --username <newUsername> --password <newPassword>
node scripts/reset-admin.js --reset    # Re-opens initial web setup
node scripts/reset-admin.js --status   # Check current admin status
```

---

## 🚀 3. Quick Setup in Termux (1-Command Install)

### Prerequisites
Install **[Termux](https://termux.dev)** on your Android phone (F-Droid / GitHub release recommended).

### ⚡ 1-Command Automatic Setup (Recommended)
Open Termux and paste this single line — it works for both **fresh installs** and **recovering after Termux reset**:

```bash
pkg update -y && pkg install -y git && termux-setup-storage && git clone https://github.com/ayushyadav7172/ayushserver.git ~/ayushserver && cd ~/ayushserver && bash setup.sh && source ~/.bashrc
```

> [!IMPORTANT]
> When Android asks for storage permission (`termux-setup-storage`), tap **Allow** so AyushServer can read and save files in `/sdcard`.

**What `setup.sh` does automatically:**
1. Installs any missing Termux packages (`nodejs`, `ffmpeg`, `qpdf`, `poppler`, `cloudflared`).
2. Runs `npm install` to set up all Node.js libraries.
3. Registers global shortcut commands (`studio`, `cstart`, `cstop`, `update ayushserver`) so you can run them from **any directory** in Termux.

### Manual Step-by-Step Setup (Optional)
```bash
pkg update && pkg upgrade -y
pkg install nodejs git ffmpeg qpdf ghostscript poppler cloudflared -y
termux-setup-storage

git clone https://github.com/ayushyadav7172/ayushserver.git ~/ayushserver
cd ~/ayushserver
npm install
chmod +x setup.sh start.sh update.sh scripts/*.sh
./setup.sh
source ~/.bashrc
```

---

## 🎮 4. Daily Commands & Shortcuts

After running `setup.sh`, you can use these commands from anywhere in Termux:

| Command | What It Does |
| :--- | :--- |
| `studio` | 🚀 Starts AyushServer on port `3000` (auto-cleans old port conflicts!) |
| `studio status` | ℹ️ Checks if AyushServer is running and shows local URLs |
| `studio restart` | 🔄 Cleanly stops and restarts AyushServer |
| `studio stop` | 🛑 Stops AyushServer gracefully |
| `cloudstart` *(or `cstart`)* | 🌐 Starts temporary Cloudflare Quick Tunnels for ports `3000` & `5000` |
| `cstart 3000 5000 8080` | 🌐 Starts temporary Quick Tunnels for any custom list of ports |
| `cloudstop` *(or `cstop`)* | 🛑 Stops all active Cloudflare Quick Tunnels |
| `cstop 5000` | 🛑 Stops Quick Tunnel only for port `5000` |
| `update ayushserver` | 🔄 Pulls latest updates from GitHub, updates packages & refreshes shortcuts |

---

## 🌐 5. How to Open & Share Online (Local, Wi-Fi & Cloudflare)

### A. On Your Phone & Local Wi-Fi / Hotspot
Start the server with `studio`, then open:

| Page | URL (Same Phone) | URL (Other Device on Same Wi-Fi / Hotspot) |
| :--- | :--- | :--- |
| **Home Launchpad** | `http://localhost:3000/` | `http://<PHONE-IP>:3000/` |
| **Media Studio** | `http://localhost:3000/media` | `http://<PHONE-IP>:3000/media` |
| **Image Studio** | `http://localhost:3000/image` | `http://<PHONE-IP>:3000/image` |
| **PDF Studio** | `http://localhost:3000/pdf` | `http://<PHONE-IP>:3000/pdf` |
| **Admin Dashboard** | `http://localhost:3000/dashboard` | `http://<PHONE-IP>:3000/dashboard` |

*(Your phone's exact Wi-Fi / Hotspot / Mobile IP is printed automatically in Termux when `studio` starts.)*

---

### B. Temporary Public Links (`cstart` / `cstop`)
Want to share your server over the internet for quick testing without any account or domain?

```bash
# Start temporary links for default ports (3000 & 5000)
cstart

# Or specify custom ports anytime
cstart 3000 5000 8080

# Stop all temporary tunnels
cstop
```
- Generates temporary `https://*.trycloudflare.com` links.
- Valid as long as Termux stays open and connected (new link generated on each restart).

---

### C. Permanent Custom Domain with Multiple Ports (`cloudflared-android` APK)
If you own a domain on Cloudflare and want a **permanent URL** (for example `https://yourdomain.com`) that runs reliably in the background via the Android **`cloudflared-android`** app:

#### Step 1: Create Tunnel & Routes in Cloudflare Zero Trust
1. Open [Cloudflare Zero Trust](https://one.dash.cloudflare.com/) → **Networks** → **Connectors** → **Cloudflare Tunnel** → **Create a tunnel** (`Cloudflared`).
2. Copy the **Tunnel Token** (`eyJhIjoi...`) and paste it into the **`cloudflared-android`** app on your phone, then tap **Connect**.
3. Under **Published application routes**, add your localhost ports (one route per port):

| Route | Subdomain | Domain | Service Type | Service URL | Result |
| :--- | :---: | :--- | :---: | :--- | :--- |
| **Port 3000 (AyushServer)** | *(blank)* | `yourdomain.com` | `HTTP` | `http://127.0.0.1:3000` | `https://yourdomain.com` |
| **Port 5000 (Simple Server)** | `app` | `yourdomain.com` | `HTTP` | `http://127.0.0.1:5000` | `https://app.yourdomain.com` |

> [!TIP]
> **Two Important Rules for Android/Termux:**
> 1. Always use **`http://127.0.0.1:<port>`** (not `localhost:<port>`) as the Service URL in Cloudflare Dashboard.
> 2. Keep subdomains **1 level deep** (e.g., `app.yourdomain.com`). Double subdomains like `a.b.yourdomain.com` are not covered by Cloudflare's Free SSL certificate.

#### Step 2: Allow Your Custom Domain for CORS (`.env`)
Create `~/ayushserver/.env` (this file is gitignored and never pushed to GitHub) so login, uploads, and API calls work on your custom domain:

```bash
cat << 'EOF' > ~/ayushserver/.env
ALLOWED_TUNNEL_HOSTS="yourdomain.com,trycloudflare.com"
# Optional overrides for the Home Page Port 5000 card:
# SIMPLE_SERVER_SUBDOMAIN="app"
# SIMPLE_SERVER_URL="https://app.yourdomain.com"
EOF

studio restart
```

#### Step 3: Install as a Mobile App (PWA)
Open your server URL in Chrome on Android and tap **"Install App"** / **"Add to Home Screen"** — AyushServer includes `manifest.json` and `sw.js` to behave like a native full-screen app!

---

## 🧩 6. How to Add More Port Cards to the Home Page in the Future

Want to add another local app/port (e.g. port `8080` or `4000`) as a new card on the Home Page (`public/home.html`) with live status checking and automatic Cloudflare subdomain switching?

Simply copy and fill out this 4-line request template:

```text
Home page par ek naya card add karo:
- Naam: [App ka naam, jaise: Notes App / File Manager]
- Port: [Local port, jaise: 8080]
- Subdomain: [Cloudflare subdomain, jaise: notes (notes.yourdomain.com)]
- Access: [Guest aur Admin dono ko dikhe / Sirf Admin ko]
```

And remember to add the matching route (`notes.yourdomain.com` → `http://127.0.0.1:8080`) in your Cloudflare Tunnel's **Published application routes**!

---

## 🔄 7. Updating & Running Manually

### 1-Click Update from GitHub
```bash
update ayushserver
```
*(Or inside `~/ayushserver`: `./update.sh`)* — pulls `origin/main`, updates `npm` dependencies, checks SQLite DB integrity, and refreshes shortcuts without deleting your admin account or backups.

### Manual Run Modes
```bash
npm start      # Production mode (node server.js)
npm run dev    # Development mode with nodemon hot-reload
```

---

## 🏗️ 8. Project Architecture & File Structure

```text
ayushserver/
├── server.js                    # Express server, RBAC auth, Media/Image APIs, SSE progress
├── pdf-routes.js                # PDF processing router (qpdf, poppler, ghostscript, pdf-lib)
├── wake-lock.js                 # On-demand Termux CPU wake-lock manager
├── package.json                 # Dependencies and npm scripts
├── setup.sh                     # Automated Termux package installer & global shortcut setup
├── start.sh                     # Server launcher (auto-loads .env, resolves EADDRINUSE conflicts)
├── update.sh                    # 1-click GitHub updater
├── database/
│   ├── database.js              # SQLite manager (WAL mode, auth sessions, prepared statements)
│   └── migrations/
│       ├── 001_initial_schema.js# Jobs, logs, analytics, backups schema
│       └── 002_auth_schema.js   # Users and auth_sessions schema
├── services/
│   ├── analytics-service.js     # Live dashboard metrics & system warnings
│   ├── backup-manager.js        # Atomic SQLite backups with SHA-256 verification
│   ├── cleanup-manager.js       # Auto-cleanup of expired uploads/processed files (30m default)
│   ├── health-monitor.js        # Memory, disk, FFmpeg & DB readiness probes
│   ├── job-manager.js           # Job history, ETA & interruption recovery
│   └── queue-manager.js         # FFmpeg concurrency queue (default: 1 active, 50 max queued)
├── scripts/
│   ├── cloudstart.sh            # Multi-port Cloudflare Quick Tunnel launcher (cstart)
│   ├── cloudstop.sh             # Cloudflare Quick Tunnel stopper (cstop)
│   └── reset-admin.js           # Terminal CLI tool for admin password recovery
├── public/                      # Self-contained dark/light frontend (zero external CDNs)
│   ├── home.html                # Studio launchpad + dynamic Simple HTTP Server (:5000) card
│   ├── login.html / login.js    # Initial admin setup, sign-in & guest portal
│   ├── auth.js                  # Client-side session & guest UI guard
│   ├── media.html / app.js      # Media Studio UI & SSE client
│   ├── image.html / image.js    # Image Studio UI
│   ├── pdf.html / pdf.js        # PDF Studio UI
│   ├── dashboard.html / .js     # Admin monitoring dashboard
│   └── manifest.json / sw.js    # PWA manifest & network-first service worker
├── docs/
│   ├── openapi.yaml             # OpenAPI 3.1 REST API specification
│   ├── API.md                   # Endpoint documentation
│   ├── BACKUP_RESTORE.md        # Backup & recovery notes
│   └── SECURITY_REPORT.md       # Security audit report
└── tests/
    ├── unit/                    # Unit tests (auth, CORS, queue, DB, PDF, security)
    └── integration/             # End-to-end API, job lifecycle & 3GB upload streaming tests
```

---

## 🧪 9. API Reference & Testing

### Key API Endpoints
Full REST specification is in [`docs/openapi.yaml`](docs/openapi.yaml) and [`docs/API.md`](docs/API.md).
- **Auth:** `GET /api/auth/status`, `POST /api/auth/register-admin`, `POST /api/auth/login`, `POST /api/auth/guest`, `POST /api/auth/logout`
- **Health & Status:** `GET /api/health`, `GET /api/health/live`, `GET /api/health/ready`, `GET /api/simpleserver-status`
- **Queue & Analytics:** `GET /api/queue/status`, `POST /api/queue/concurrency`, `GET /api/analytics/stats`
- **Storage & Jobs:** `GET /api/browse`, `POST /api/process-direct`, `POST /api/cancel-job`

### Running Tests
Built with Node's native test runner (`node:test`):
```bash
npm test           # Run all 95 unit & integration tests (15 suites)
npm run test:all   # Run all unit + integration suites
npm run test:3gb   # Verify 3GB large-file streaming pipeline
```

---

## 🔒 10. Security, Battery & Real-World Limits

- **Zero Secrets in Git:** `.env`, `tunnel.token`, `database/*.db*`, `backups/*.db*`, and `logs/` are excluded in `.gitignore`.
- **Password & Path Protection:** Passwords use `crypto.scryptSync` with 16-byte random salts. File browsing is strictly confined to `/sdcard`, `/storage`, and Termux `$HOME` (system paths like `/etc` are rejected with `403`).
- **Cloudflare Free Plan Limits:**
  - **Bandwidth & Requests:** Unmetered for normal web/personal use on Named Tunnels (Quick Tunnels allow up to 200 concurrent requests).
  - **Single File Upload Limit:** Cloudflare Free Plan caps single HTTP uploads at **100 MB** (`413 Payload Too Large`). For files larger than 100 MB, use your local Wi-Fi / Hotspot URL (`http://<PHONE-IP>:3000`).
  - **India Routing Note:** Some Indian ISPs (Jio/Airtel) may route Cloudflare Free traffic through Singapore (`SIN`) or Mumbai/Chennai (`BOM`/`MAA`) automatically via Anycast.
- **Phone Battery & Background Stability:**
  - `WakeLockManager` (`wake-lock.js`) acquires CPU wake-lock **only while heavy FFmpeg/Image/PDF tasks are running** and releases it immediately afterward.
  - Adding extra routes in Cloudflare Dashboard uses **zero extra battery** — only keep unused local server apps (like Port 5000) turned off when not needed.
  - Set Termux battery optimization to **Unrestricted** in Android settings to prevent background kills.

---

## 📄 11. License & Credits

Licensed under the **[MIT License](LICENSE)**.

Built with open-source tools: **[FFmpeg](https://ffmpeg.org/)** • **[Sharp](https://sharp.pixelplumbing.com/)** • **[PDF-lib](https://pdf-lib.js.org/)** • **[QPDF](https://qpdf.sourceforge.io/)** • **[Poppler](https://poppler.freedesktop.org/)** • **[Cloudflared](https://developers.cloudflare.com/cloudflare-one/connections/connect-networks/)** • **[Termux](https://termux.dev/)**
