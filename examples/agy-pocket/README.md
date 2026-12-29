# AGY Pocket (Antigravity CLI Mobile UI)

> **A full mobile interface for Antigravity CLI (`agy`) in Termux — built in ~305 KB of code (`index.html` + `worker.py` + `acp_daemon.py` + `miniapp.json`), powered by [MiniApp Runner](../../README.md).**

No Gradle builds. No 50 MB APK compiles. Edit `index.html` and reload in 2 seconds.

---

## Screenshots

| Live Reasoning, Tool Trace & Tokens | Model, Effort & Clean Settings | Resume Termux Chats (`/resume`) |
| :---: | :---: | :---: |
| <img src="screenshots/trace.jpg" width="260" alt="Live reasoning, tool trace, and token telemetry" /> | <img src="screenshots/settings.jpg" width="260" alt="Model selection, thinking effort, alerts, and working folder" /> | <img src="screenshots/resume.jpg" width="260" alt="Termux AGY conversation browser and resume sheet" /> |

---

## Features

- **Ultra-Lightweight (~305 KB code):** `index.html` (~174 KB), `worker.py` (~69 KB), and `acp_daemon.py` (~63 KB).
- **Single Persistent Fast Daemon (ACP):** Runs a self-healing `agy acp` HTTP bridge (`127.0.0.1:18923`) silently in the background with **up to 6 parallel slots** (extra slots sleep automatically when idle), non-blocking `termux-wake-lock`, `SIGHUP` protection, and zero idle polling.
- **Full Termux Chat Restore & Clean Pocket-Only Delete:** Restores complete multi-turn history straight from Termux's live `transcript.jsonl` (with `transcript_full.jsonl` and FTS fallbacks). Deleting a chat from Pocket wipes every Pocket-side copy, cache, pin, and response file while keeping your session safe in Termux so you can bring it back anytime.
- **Dynamic `/` Commands & Skills:** Automatically discovers every live slash command and installed skill pushed by `agy acp` (`available_commands_update`), caches them locally, and passes any custom `/command` straight through.
- **Built-In Pocket Commands:**
  - `/resume` — Browse, search, pin, rename, and restore your saved Termux AGY conversations.
  - `/btw` — Ask a quick side question in the same chat (or without interrupting an active run).
  - `/model` — Open minimal Settings (Model, Thinking effort, Alerts, Working Folder).
  - `/usage` & `/context` — Inspect 5-hour/weekly quota and per-turn token breakdown (input, output, thinking, cache read).
  - `/shot` — Attach your latest phone screenshot in one tap.
  - `/export` — Copy & save the active conversation as Markdown.
  - `/thoughts`, `/compact`, `/update`, `/off`
- **Battery-Friendly Background Alerts:** Ships with `"keepAlive": false` in `miniapp.json` and supports non-blocking `termux-notification` alerts directly from the daemon when **Alerts → Termux** is enabled.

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
   - *(Optional, recommended for background tasks & alerts)* **Termux:API** app + `pkg install termux-api` for `termux-wake-lock` and direct background reply notifications.
   - *(Optional, for instant Power Off cleanup)* **Shizuku** — when Shizuku is running and granted to MiniApp Runner, tapping **Stop / Power Off** (`/off`) runs `am force-stop com.termux` to stop the daemon, wake lock, and all Termux sessions immediately. Without Shizuku, Power Off falls back to the normal `/shutdown` request.

---

## Install (30 Seconds)

1. Copy `index.html`, `worker.py`, `acp_daemon.py`, `miniapp.json`, and `icon.png` from this folder into:
   ```text
   /sdcard/Download/MiniApps/APPs/agy-pocket/
   ```
2. Open **MiniApp Runner** — **AGY Pocket** appears automatically on the home screen.
3. Open **Settings** inside AGY Pocket to pick your model, thinking level, alert mode (`Runner` / `Termux` / `Off`), and working folder (defaults to `/sdcard/Download`).
