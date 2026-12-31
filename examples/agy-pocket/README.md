# AGY Pocket (Antigravity CLI Mobile UI)

> **A clean, ultra-lightweight mobile UI for Antigravity CLI (`agy`) built natively on MiniApp Runner's Persistent Termux Daemon Bridge — ~102 KB of code (`index.html` + `style.css` + `app.js` + `miniapp.json`).**

No Gradle builds. No legacy double-daemon bloat. No saved chats or secrets included.

---

## Features

- **Tiny 3-File Rebuild (~102 KB code):** Clean separation in `index.html`, `style.css`, and `app.js` (plus `miniapp.json` and `icon.png`).
- **Native Termux Daemon Bridge (`v1.1.1+`):** Connects directly through MiniApp Runner's `127.0.0.1` loopback daemon (`termuxDaemon*`) with one-time token authentication and live streaming events.
- **Mobile-First Chat Controls:** Model selector, thinking/reasoning trace, tool-call trace, working folder selector (defaults to `/sdcard/Download`), and Termux chat resume.
- **Clean Example Package:** Ships with **zero** personal chats, caches, attachments, or tokens.

---

## Prerequisites

1. **[MiniApp Runner v1.1.1+](../../releases)** installed on your Android device (with `Termux` permission granted to this MiniApp).
2. **Termux** with Python 3 (`pkg install python`), `allow-external-apps = true` in `~/.termux/termux.properties`, and **Antigravity CLI (`agy`)** authenticated.
3. **Termux Daemon Bridge Script:** Start from [`docs/termux_daemon.py`](../../docs/termux_daemon.py) placed at `~/.miniapp_runner_daemon.py`. *(Note: `docs/termux_daemon.py` ships the minimal `ping`/`exec`/`cancel` bridge — for full `agy acp` session streaming inside AGY Pocket, point your AI agent at this folder + `docs/termux_daemon.py` to add the `agy_*` handlers to your local daemon.)*

---

## Install

1. Copy `index.html`, `style.css`, `app.js`, `miniapp.json`, and `icon.png` from this folder into:
   ```text
   /sdcard/Download/MiniApps/APPs/agy-pocket/
   ```
2. Open **MiniApp Runner** — **AGY Pocket** appears automatically on the home screen.
