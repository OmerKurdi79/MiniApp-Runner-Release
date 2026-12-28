# AGY Pocket (Antigravity CLI Mobile UI)

> **A full mobile interface for Antigravity CLI (`agy`) in Termux — built in ~280 KB of code (`index.html` + `worker.py` + `acp_daemon.py`), powered by [MiniApp Runner](../../README.md).**

No Gradle builds. No 50 MB APK compiles. Edit `index.html` and reload in 2 seconds.

---

## Screenshots

| Live Reasoning, Tool Trace & Tokens | Model, Effort & Fast ACP Daemon | Resume Termux Chats (`/resume`) |
| :---: | :---: | :---: |
| <img src="screenshots/trace.jpg" width="260" alt="Live reasoning, tool trace, and token telemetry" /> | <img src="screenshots/settings.jpg" width="260" alt="Model selection, thinking effort, ACP daemon, and slash commands" /> | <img src="screenshots/resume.jpg" width="260" alt="Termux AGY conversation browser and resume sheet" /> |

---

## Features

- **Ultra-Lightweight (~280 KB code):** `index.html` (~172 KB), `worker.py` (~60 KB), and `acp_daemon.py` (~47 KB).
- **Two Execution Engines:**
  - **Standard Mode:** Spawns `agy -p ... --output-format stream-json` directly per turn.
  - **Fast Daemon Mode (ACP):** Persistent multi-slot `agy acp` HTTP bridge (`127.0.0.1:18923`) supporting **up to 3 parallel chats** + automatic request queueing.
- **Built for Long-Running Agent Tasks:** No premature 5-minute/15-minute client timeouts — polls live process health via Termux and supports `termux-wake-lock` for multi-hour runs.
- **Rich Slash Commands:**
  - `/resume` — Browse, search, pin, rename, and resume your saved Termux AGY conversations.
  - `/btw` — Ask a quick side question in the same chat (or without interrupting an active run).
  - `/model` — Switch model family & thinking effort (`low`, `medium`, `high`, `xhigh`).
  - `/usage` & `/context` — Inspect 5-hour/weekly quota and per-turn token breakdown (input, output, thinking, cache read).
  - `/shot` — Attach your latest phone screenshot in one tap.
  - `/export` — Copy & save the active conversation as Markdown.
  - `/thoughts`, `/compact`, `/update`, `/off`

---

## Prerequisites

Unlike the offline examples (`calculator`, `quick-notes`), **AGY Pocket** is a power-user MiniApp that drives your local Termux environment:

1. **[MiniApp Runner](../../releases)** installed on your Android device (with Storage / All Files permission granted).
2. **Termux** installed (F-Droid / GitHub build recommended) with:
   - Python 3: `pkg install python`
   - Antigravity CLI (`agy`) installed & authenticated (`agy login`)
   - External app execution enabled in `~/.termux/termux.properties`:
     ```properties
     allow-external-apps=true
     ```
     *(Run `termux-reload-settings` afterwards.)*
   - *(Optional, recommended for background tasks)* **Termux:API** app + `pkg install termux-api` so `termux-wake-lock` keeps the CPU awake during long runs.
   - *(Optional, for instant Power Off cleanup)* **Shizuku** — when Shizuku is running and granted to MiniApp Runner, tapping **Power Off** (`/off`) runs `am force-stop com.termux` to stop the daemon, clear the stuck Termux background service/notification, and close all Termux sessions immediately. Without Shizuku, Power Off falls back to the normal `/shutdown` request (leaving other Termux sessions untouched).

---

## Install (30 Seconds)

1. Copy `index.html`, `worker.py`, `acp_daemon.py`, and `icon.png` from this folder into:
   ```text
   /sdcard/Download/MiniApps/APPs/agy-pocket/
   ```
2. Open **MiniApp Runner** — **AGY Pocket** appears automatically on the home screen.
3. Open **Settings** inside AGY Pocket to set your working folder (defaults to `/sdcard/Download`) and choose **Standard** or **Fast Daemon (ACP)**.
