<p align="center">
  <img src="docs/banner.jpg" alt="MiniApp Runner — Tiny HTML/JS apps. Native Android & Termux power." width="100%">
</p>

# MiniApp Runner (Android)

[![Latest Release](https://img.shields.io/github/v/release/OmerKurdi79/MiniApp-Runner-Release?label=release&color=34d399)](https://github.com/OmerKurdi79/MiniApp-Runner-Release/releases/latest)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-4f9cff)](LICENSE)
![Android 7.0+](https://img.shields.io/badge/Android-7.0%2B-3ddc84)
![ABI: arm64-v8a | armeabi-v7a](https://img.shields.io/badge/ABI-arm64--v8a%20%7C%20armeabi--v7a-64748b)

> **Build a native-powered Android app in 1 minute. Weigh ~100 KB. Edit it in 3 seconds.**

[**Download Latest APK**](https://github.com/OmerKurdi79/MiniApp-Runner-Release/releases/latest) · [**Example MiniApps**](examples/README.md) · [**Bridge API**](docs/BRIDGE_API.md) · [**AI Builder Skill**](skills/miniapp-builder/SKILL.md) · [**Plugin Template**](https://github.com/OmerKurdi79/MiniApp-Runner-Plugin-Template)

**MiniApp Runner** is an offline-first Android host engine that runs standalone HTML/CSS/JS apps ("MiniApps") from a folder on your device — backed by a deep native Android bridge (`window.Android` / `window.MiniApp`).

No Gradle builds. No 50 MB APKs. No app store gates. No ads. Tap a `.miniapp` / `.zip` package to import and run it immediately (no unzipping or HTML editing required), or point any AI coding agent at the included builder skills and documented bridge to build your own MiniApp without writing a single line of code. Pair any MiniApp with the **Persistent Termux Daemon Bridge** to turn desktop-grade CLI tools (`yt-dlp`, `aria2`, `ffmpeg`, `TorrServer`, local AI CLIs) into instant, native-feeling mobile apps — powered by Media3 ExoPlayer + FFmpeg audio, persistent offline range caching, floating overlays, DownloadManager, MediaStore, multi-tab browser sniffing, rich notifications, home screen widgets, per-MiniApp permissions, optional **Headless Plugin APKs** (great for Android TV or Termux-free setups), and Shizuku.

| [RAM Pill (Floating)](examples/ram-pill/) | [RAM Pill (Expanded)](examples/ram-pill/) | [MX Lite](examples/mx-lite/) | [Power Log](examples/power-log/) |
| :---: | :---: | :---: | :---: |
| <a href="examples/ram-pill/"><img src="examples/ram-pill/screenshots/03-compact-pill.jpg" alt="RAM Pill compact floating overlay" width="185"></a> | <a href="examples/ram-pill/"><img src="examples/ram-pill/screenshots/04-expanded-card.jpg" alt="RAM Pill expanded floating card" width="185"></a> | <a href="examples/mx-lite/"><img src="examples/mx-lite/screenshots/folders.jpg" alt="MX Lite local video and audio player" width="185"></a> | <a href="examples/power-log/"><img src="examples/power-log/screenshots/03-sleep.jpg" alt="Power Log sleep and battery drain tracker" width="185"></a> |

<details>
<summary><b>Inside the Runner UI (Settings &amp; Storage)</b></summary>
<br>

| Console Settings | Storage &amp; Backup |
| :---: | :---: |
| <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.jpg" alt="MiniApp Runner Console Settings" width="210"> | <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.jpg" alt="MiniApp Runner Storage and Backup" width="210"> |

</details>

---

## Why MiniApp Runner?

WeChat Mini Programs and Telegram Mini Apps proved that tiny "apps inside an app" are insanely fast — but both are locked inside a company's servers, rules, and sandbox.

**MiniApp Runner** flips the model into **personal, local-first software**:

| | Traditional APK | WeChat / Telegram Mini Apps | MiniApp Runner |
| :--- | :--- | :--- | :--- |
| **App size** | 10–100+ MB | Small, server-hosted | **~50–150 KB HTML/JS/CSS** |
| **Build / Edit cycle** | Compile + install | Deploy to remote server | **Edit file → reload in seconds** |
| **Works offline** | Yes | Usually no | **100% local & offline-first** |
| **Native power** | Full | Sandboxed / limited | **Fast Termux Daemon (CLI/PC tools), ExoPlayer, FFmpeg, Files, MediaStore, Notifications, Widgets, Shizuku & optional Plugins** |
| **Ownership** | App store rules | Platform rules | **100% yours, zero lock-in** |
| **Permissions & Control** | Per-APK OS prompts | Platform-controlled | **10 per-MiniApp toggles (incl. offline-only & Plugins) + readable code** |

---

## Architecture

```mermaid
flowchart LR
    AI["AI Agent or Editor\n(+ skills/miniapp-builder)"] -->|"Writes ~100KB\nindex.html"| Folder["/sdcard/Download/\nMiniApps/APPs/<app>/"]
    Folder --> Runner["MiniApp Runner\n(Kotlin + Compose + WebView)"]
    Runner <-->|"window.Android\nwindow.MiniApp"| Bridge["Native JS Bridge\n(Per-App Permissions)"]
    Bridge --> Daemon["Persistent Termux Daemon\n(127.0.0.1 • yt-dlp, ffmpeg, AI CLIs)"]
    Bridge --> Media["Media3 ExoPlayer\n+ FFmpeg + Offline Cache"]
    Bridge --> OS["Floating Overlays • Files\nMediaStore • Downloads\nWidgets • Notifications • Sniffer"]
    Bridge --> Shell["Optional Shizuku &\nHeadless Plugin APKs (TV / no-Termux)"]
```

---

## What's Inside This Repo

```text
MiniApp-Runner-Release/
├── app/                     # Android app source (Kotlin, Jetpack Compose, Material 3)
├── docs/
│   ├── BRIDGE_API.md        # Full JavaScript Bridge reference (window.Android / window.MiniApp)
│   └── termux_daemon.py     # Minimal one-time daemon script for the fast Termux bridge (~/.miniapp_runner_daemon.py)
├── examples/
│   ├── calculator/          # Clean offline calculator MiniApp (~60 KB)
│   ├── quick-notes/         # Clean offline notes MiniApp with folders & search (~155 KB)
│   ├── gallery/             # Pure-native local photo gallery & editor (~170 KB code)
│   ├── agy-pocket/          # Clean mobile UI for Antigravity CLI on Termux Daemon (~102 KB code)
│   ├── command-deck/        # Customizable Shizuku + Termux switch & action deck (~94 KB code)
│   ├── mx-lite/             # Local video & audio player powered by Media3 + FFmpeg (~279 KB code)
│   ├── power-log/           # Battery & screen-off drain tracker via Shizuku (~127 KB code)
│   └── ram-pill/            # Floating RAM & system monitor overlay (~59 KB code)
├── skills/
│   ├── miniapp-builder/         # Reusable SKILL.md + reference guides for AI coding agents
│   └── headless-plugin-builder/ # Zero-coding AI skill for packaging native engines as Plugin APKs
├── .github/workflows/       # Manual GitHub Actions APK build & release workflow
└── LICENSE                  # GPL-3.0
```

---

## Key Capabilities

- **Persistent Termux Daemon Bridge (Primary Power-User Engine)**: Connect any MiniApp to a lightweight, persistent local daemon inside Termux over IPv4 loopback (`127.0.0.1`) with one-time 256-bit token authentication and live JSON Lines streaming. Instead of building a separate APK or spawning a slow new Termux task for every command, install any desktop-grade CLI tool in seconds (`yt-dlp`, `aria2`, `ffmpeg`, `TorrServer`, Python scripts, local AI CLIs), put a ~100 KB HTML/CSS/JS UI on top, and stream live output, progress, and localhost URLs straight into ExoPlayer in milliseconds.
- **One-Tap `.miniapp` / `.zip` Import & Share**: Receive a single tiny package, tap to open it with MiniApp Runner, and it imports automatically — no unzipping or manual HTML/folder setup needed. Inspect files with the Export Preview sheet before sharing, and debug with the built-in DevTools Console.
- **Ready-Made AI Builder Skill (Zero Coding Required)**: Ships a fully documented JavaScript bridge ([`docs/BRIDGE_API.md`](docs/BRIDGE_API.md)) and a plug-and-play AI skill ([`skills/miniapp-builder/SKILL.md`](skills/miniapp-builder/SKILL.md)) so any AI coding agent can generate complete native-powered MiniApps for you — no need to write a single line of code.
- **Built for Web Games (HTML5 / Canvas / Three.js)**: Run browser games offline, fullscreen, and ad-free — with hardware-accelerated WebGL support, persistent local saves (`localStorage`) protected by Storage & Backup, zero tab clutter, and instant AI tweak-and-reload.
- **Instant Local Execution**: Supports direct folder-based MiniApps too — auto-discovered from `/sdcard/Download/MiniApps/APPs/<name>/index.html` with optional `miniapp.json` manifest and `icon.png`.
- **Native Video & Audio (Media3 ExoPlayer + NextLib FFmpeg)**: Fullscreen and inline/underlay player synced with your custom HTML/CSS UI, EAC3/AC3/DTS/TrueHD software decoding, subtitles, Audio DSP, and persistent offline range caching (`SimpleCache`).
- **Floating Overlays (Single-WebView)**: Detach any MiniApp into a draggable, edge-snapping `WindowManager` overlay (compact pill ↔ expandable card) without spinning up a second WebView. Manage `Display over other apps` directly in Runner Settings.
- **Android TV & 32-bit Support**: Ships a `LEANBACK_LAUNCHER` entry, TV banner (`320×180`), and `armeabi-v7a` split APK releases for older phones and 32-bit Android TV / Google TV boxes (touch-first UI with Android TV support).
- **CORS-Free Networking & Media Sniffer**: Native OkHttp `fetchAsync()` bypass, plus a multi-tab browser slot with adblock hosts and live media/cookie sniffing.
- **Real OS Integration**: Native `DownloadManager`, scoped `MediaStore` + thumbnails, filesystem APIs, rich/scheduled notifications, `MediaSession` lockscreen/Bluetooth controls, keep-alive foreground service, shortcuts, and opt-in home screen widgets.
- **Optional Headless Plugin APKs (For TV & Termux-Free Setups)**: While the **Termux Daemon Bridge** is the faster, more flexible primary path for phones, heavy engines like **TorrServer** can also be installed as optional, icon-free Plugin APKs (keeping the main Runner APK tiny with zero launcher clutter). Handy on Android TV boxes or when you don't want Termux. Manage per-MiniApp **Plugins** access, SHA-256 trust approval, live status, **Stop**, and **Uninstall** in **Settings → Headless Plugins**. Developers can wrap a Go, Rust, or C/C++ engine with [`skills/headless-plugin-builder/SKILL.md`](skills/headless-plugin-builder/SKILL.md) and the [**Plugin Template**](https://github.com/OmerKurdi79/MiniApp-Runner-Plugin-Template).
- **Per-MiniApp Permissions & Hardening**: Unified collapsible permission controls for `Files`, `Media`, `Clipboard`, `Camera`, `Microphone`, `Location`, `Network` (allowed by default; switch to deny anytime for strict offline-only mode), `Plugins`, `Termux`, and `Shizuku`, plus hardened `intent:` URI handling for links and widget shortcuts.
- **Storage & Backup Console**: Built-in cache inspector and scoped per-app storage management.

For every method signature and option, see [**docs/BRIDGE_API.md**](docs/BRIDGE_API.md).

---

## Quick Start

### 1. Install or Build the Runner
- **Prebuilt APK (Recommended):** Grab the latest signed release from [**Releases → Latest**](https://github.com/OmerKurdi79/MiniApp-Runner-Release/releases/latest):
  - `arm64-v8a` — most modern 64-bit phones & tablets
  - `armeabi-v7a` — older 32-bit phones & Android TV / Google TV boxes
- **Auto-updates via Obtainium:** Add `https://github.com/OmerKurdi79/MiniApp-Runner-Release` in [Obtainium](https://github.com/ImranR98/Obtainium) to track and update GitHub Releases automatically.
- **From source (Android Studio / Gradle):**
  ```bash
  ./gradlew assembleDebug
  ```
  *(Note: `debug` builds are universal across ABIs; default `release` builds target `arm64-v8a`. Pass `-PincludeArmv7=true` to generate split APKs for both `arm64-v8a` and `armeabi-v7a`. Optional heavy engines like **TorrServer** are installed separately as headless Plugin APKs from [`MiniApp-Runner-Plugin-Template`](https://github.com/OmerKurdi79/MiniApp-Runner-Plugin-Template/releases/latest).)*
- **GitHub Actions (for forks):** Configure `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` in repository secrets, then trigger **Actions → Build Android APK** manually (with optional `include_armv7` split-APK toggle).

### 2. Run an Example MiniApp
- **Fastest (Direct Import — No Unzipping):** Open [**examples/README.md**](examples/README.md), tap any 1-tap folder-ZIP download link, then open the downloaded `.zip` (or any `.miniapp` package) with **MiniApp Runner** — or pick it directly from the **Import** option inside MiniApp Runner. It extracts and places the MiniApp automatically, even if your file manager doesn't offer *"Open with → MiniApp Runner"*.
- **Optional (Manual Folder Drop):** If you prefer managing folders yourself, you can also copy any folder from `examples/` into `/sdcard/Download/MiniApps/APPs/<name>/` (you can skip each example's `README.md` and `screenshots/` folder):
```text
/sdcard/Download/MiniApps/APPs/calculator/index.html
/sdcard/Download/MiniApps/APPs/quick-notes/index.html
/sdcard/Download/MiniApps/APPs/gallery/              # Pure-native photo gallery & editor (see examples/gallery/README.md)
/sdcard/Download/MiniApps/APPs/agy-pocket/           # Requires Termux + agy CLI (see examples/agy-pocket/README.md)
/sdcard/Download/MiniApps/APPs/command-deck/         # Shizuku + Termux control deck (see examples/command-deck/README.md)
/sdcard/Download/MiniApps/APPs/mx-lite/              # Local video & audio player (see examples/mx-lite/README.md)
/sdcard/Download/MiniApps/APPs/power-log/            # Battery & screen-off tracker (see examples/power-log/README.md)
/sdcard/Download/MiniApps/APPs/ram-pill/             # Floating RAM & system monitor (see examples/ram-pill/README.md)
```
Open **MiniApp Runner** — imported or copied MiniApps appear immediately.

### 3. Optional: One-Time Termux Daemon Setup (Fast Loopback Bridge)
If you want MiniApps to talk directly to real CLI/PC tools inside Termux (`yt-dlp`, `aria2`, `ffmpeg`, `TorrServer`, local AI CLIs) at millisecond speed, set up the persistent daemon **once** inside Termux:

1. Install **Termux** (from F-Droid / GitHub) and grant MiniApp Runner the **Termux** permission when prompted.
2. Run this one-time setup inside Termux:
   ```bash
   pkg install python curl -y
   mkdir -p ~/.termux
   grep -q '^allow-external-apps' ~/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps = true' >> ~/.termux/termux.properties
   termux-reload-settings
   curl -fsSL https://raw.githubusercontent.com/OmerKurdi79/MiniApp-Runner-Release/main/docs/termux_daemon.py -o ~/.miniapp_runner_daemon.py
   ```
3. That's it! MiniApp Runner launches `~/.miniapp_runner_daemon.py` automatically on `127.0.0.1` with a fresh one-time token whenever you start it from **Settings → Termux Daemon Bridge** or from any MiniApp with `Termux` permission.

*(Tip: You can also keep Termux unrestricted in Android battery settings so the OS doesn't freeze it while idle. Don't want Termux on Android TV? Use optional **Headless Plugin APKs** instead.)*

### 4. Build Your Own MiniApp With an AI Agent (Zero Coding Required)
No need to write HTML, CSS, JavaScript — or Kotlin — yourself. Point your favorite AI coding agent (Claude Code, Gemini CLI, OpenCode, Codex, Cursor, etc.) at [`skills/miniapp-builder/SKILL.md`](skills/miniapp-builder/SKILL.md) (backed by [`docs/BRIDGE_API.md`](docs/BRIDGE_API.md)) and ask:

> *"Read `skills/miniapp-builder/SKILL.md` and build me a clean dark-mode habit tracker MiniApp with rich reminder notifications."*

Want a heavy **Go, Rust, or C/C++** engine without Termux? Point your AI agent at [`skills/headless-plugin-builder/SKILL.md`](skills/headless-plugin-builder/SKILL.md) and the [**Plugin Template**](https://github.com/OmerKurdi79/MiniApp-Runner-Plugin-Template) to wrap it into an icon-free Plugin APK with GitHub Actions — then design the entire UI as a tiny MiniApp.

In about a minute, you'll have a tailored, ad-free ~100 KB app running natively on your phone.

---

## Security & Trust Model

- **10 Per-MiniApp Permissions**: Independently control `Files`, `Media`, `Clipboard`, `Camera`, `Microphone`, `Location`, `Network` (offline-only toggle), `Plugins`, `Termux`, and `Shizuku` — sensitive bridges stay blocked on remote websites, and MiniApps are plain-text files you can inspect anytime.
- **Verified Headless Plugins**: Metadata is read without loading plugin code, binaries launch directly without a shell from `nativeLibraryDir`, and every plugin requires explicit **SHA-256 certificate approval** (auto-blocked if its signature ever changes).
- **One-Tap Control**: View live status, **Stop**, **Revoke**, or **Uninstall** plugins right inside **Settings → Headless Plugins**.

*Honest note:* No software is 100% bulletproof — MiniApp Runner is not a full security sandbox, so review unknown MiniApps and only approve plugins from sources you trust (or built yourself from source). Provided **as-is** with no warranty or liability.

---

## License

Released under the **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE).
You are free to use, study, modify, and share it, as long as derivative works stay open source under GPL-3.0 and preserve copyright attribution.

---

## Contributing / Forks

Bug reports, ideas, PRs, forks, and co-maintainers are all warmly welcome! This is an actively developed independent project maintained in the open — see [CONTRIBUTING.md](CONTRIBUTING.md) if you'd like to contribute a fix, docs improvement, or clean example MiniApp.
