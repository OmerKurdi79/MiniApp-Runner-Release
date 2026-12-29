# MiniApp Runner (Android)

[![Latest Release](https://img.shields.io/github/v/release/OmerKurdi79/MiniApp-Runner-Release?label=release&color=34d399)](https://github.com/OmerKurdi79/MiniApp-Runner-Release/releases/latest)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-4f9cff)](LICENSE)
![Android 7.0+](https://img.shields.io/badge/Android-7.0%2B-3ddc84)
![ABI: arm64-v8a | armeabi-v7a](https://img.shields.io/badge/ABI-arm64--v8a%20%7C%20armeabi--v7a-64748b)

> **Build a native-powered Android app in 1 minute. Weigh ~100 KB. Edit it in 3 seconds.**

[**Download Latest APK**](https://github.com/OmerKurdi79/MiniApp-Runner-Release/releases/latest) · [**Example MiniApps**](examples/README.md) · [**Bridge API**](docs/BRIDGE_API.md) · [**AI Builder Skill**](skills/miniapp-builder/SKILL.md)

**MiniApp Runner** is an offline-first Android host engine that runs standalone HTML/CSS/JS apps ("MiniApps") from a folder on your device — backed by a deep native Android bridge (`window.Android` / `window.MiniApp`).

No Gradle builds. No 50 MB APKs. No app store gates. No ads. Tap a `.miniapp` / `.zip` package to import and run it immediately (no unzipping or HTML editing required), or point any AI coding agent at the included builder skill and documented bridge to create your own without writing a single line of code — powered by Media3 ExoPlayer + FFmpeg audio, persistent offline range caching, embedded TorrServer streaming, floating overlays, DownloadManager, MediaStore, multi-tab browser sniffing, rich notifications, home screen widgets, per-MiniApp permissions, Termux, and Shizuku.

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
| **Native power** | Full | Sandboxed / limited | **ExoPlayer, FFmpeg, Files, MediaStore, Notifications, Widgets, Termux, Shizuku** |
| **Ownership** | App store rules | Platform rules | **100% yours, zero lock-in** |
| **Permissions & Control** | Per-APK OS prompts | Platform-controlled | **9 per-MiniApp toggles (incl. offline-only) + readable code** |

---

## Architecture

```mermaid
flowchart LR
    AI["AI Agent or Editor\n(+ skills/miniapp-builder)"] -->|"Writes ~100KB\nindex.html"| Folder["/sdcard/Download/\nMiniApps/APPs/<app>/"]
    Folder --> Runner["MiniApp Runner\n(Kotlin + Compose + WebView)"]
    Runner <-->|"window.Android\nwindow.MiniApp"| Bridge["Native JS Bridge\n(Per-App Permissions)"]
    Bridge --> Media["Media3 ExoPlayer\n+ FFmpeg + Offline Cache"]
    Bridge --> Tor["Embedded TorrServer\n(arm64-v8a / armv7)"]
    Bridge --> OS["Floating Overlays • Files\nMediaStore • Downloads\nWidgets • Notifications • Sniffer"]
    Bridge --> Shell["Optional Termux\n& Shizuku CLI"]
```

---

## What's Inside This Repo

```text
MiniApp-Runner-Release/
├── app/                     # Android app source (Kotlin, Jetpack Compose, Material 3)
├── docs/
│   └── BRIDGE_API.md        # Full JavaScript Bridge reference (window.Android / window.MiniApp)
├── examples/
│   ├── calculator/          # Clean offline calculator MiniApp (~60 KB)
│   ├── quick-notes/         # Clean offline notes MiniApp with folders & search (~155 KB)
│   ├── gallery/             # Pure-native local photo gallery & editor (~170 KB code)
│   ├── agy-pocket/          # Power-user mobile UI for Antigravity CLI in Termux (~282 KB code)
│   ├── command-deck/        # Customizable Shizuku + Termux switch & action deck (~94 KB code)
│   ├── mx-lite/             # Local video & audio player powered by Media3 + FFmpeg (~279 KB code)
│   ├── power-log/           # Battery & screen-off drain tracker via Shizuku (~127 KB code)
│   └── ram-pill/            # Floating RAM & system monitor overlay (~59 KB code)
├── skills/
│   └── miniapp-builder/     # Reusable SKILL.md + reference guides for AI coding agents
├── .github/workflows/       # Manual GitHub Actions APK build & release workflow
└── LICENSE                  # GPL-3.0
```

---

## Key Capabilities

- **One-Tap `.miniapp` / `.zip` Import & Share**: Receive a single tiny package, tap to open it with MiniApp Runner, and it imports automatically — no unzipping or manual HTML/folder setup needed. Inspect files with the Export Preview sheet before sharing, and debug with the built-in DevTools Console.
- **Ready-Made AI Builder Skill (Zero Coding Required)**: Ships a fully documented JavaScript bridge ([`docs/BRIDGE_API.md`](docs/BRIDGE_API.md)) and a plug-and-play AI skill ([`skills/miniapp-builder/SKILL.md`](skills/miniapp-builder/SKILL.md)) so any AI coding agent can generate complete native-powered MiniApps for you — no need to write a single line of code.
- **Built for Web Games (HTML5 / Canvas / Three.js)**: Run browser games offline, fullscreen, and ad-free — with hardware-accelerated WebGL support, persistent local saves (`localStorage`) protected by Storage & Backup, zero tab clutter, and instant AI tweak-and-reload.
- **Instant Local Execution**: Supports direct folder-based MiniApps too — auto-discovered from `/sdcard/Download/MiniApps/APPs/<name>/index.html` with optional `miniapp.json` manifest and `icon.png`.
- **Native Video & Audio (Media3 ExoPlayer + NextLib FFmpeg)**: Fullscreen and inline/underlay player synced with your custom HTML/CSS UI, EAC3/AC3/DTS/TrueHD software decoding, subtitles, Audio DSP, and persistent offline range caching (`SimpleCache`).
- **Floating Overlays (Single-WebView)**: Detach any MiniApp into a draggable, edge-snapping `WindowManager` overlay (compact pill ↔ expandable card) without spinning up a second WebView. Manage `Display over other apps` directly in Runner Settings.
- **Native RAM & Battery APIs**: Read live memory (`getMemoryInfo()`) and sticky battery stats (`getBatteryInfo()`) directly from Android with zero root or Shizuku required.
- **Embedded TorrServer (arm64-v8a & armeabi-v7a)**: Optional Termux-free torrent streaming (`"torrServer": true` in `miniapp.json`) bundled in both release APKs.
- **Android TV & 32-bit Support**: Ships a `LEANBACK_LAUNCHER` entry, TV banner (`320×180`), and `armeabi-v7a` split APK releases for older phones and 32-bit Android TV / Google TV boxes (touch-first UI with Android TV support).
- **CORS-Free Networking & Media Sniffer**: Native OkHttp `fetchAsync()` bypass, plus a multi-tab browser slot with adblock hosts and live media/cookie sniffing.
- **Real OS Integration**: Native `DownloadManager`, scoped `MediaStore` + thumbnails, filesystem APIs, rich/scheduled notifications, `MediaSession` lockscreen/Bluetooth controls, keep-alive foreground service, shortcuts, and opt-in home screen widgets.
- **Power-User Hooks (Optional, Per-MiniApp Gated)**: Opt-in `Termux` and `Shizuku` bridges for CLI tools (`ffmpeg`, `yt-dlp`, local AI CLIs) and privileged Android commands — never granted unless you allow them for that MiniApp.
- **Per-MiniApp Permissions & Hardening**: Unified collapsible permission controls for `Files`, `Media`, `Clipboard`, `Camera`, `Microphone`, `Location`, `Network` (allowed by default; switch to deny anytime for strict offline-only mode), `Termux`, and `Shizuku`, plus hardened `intent:` URI handling for links and widget shortcuts.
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
  *(Note: `debug` builds are universal across ABIs; default `release` builds target `arm64-v8a` and expect `app/src/main/jniLibs/arm64-v8a/libtorrserver.so` if you want embedded TorrServer. Pass `-PincludeArmv7=true` to generate split APKs for both `arm64-v8a` and `armeabi-v7a` — see [`.github/workflows/build.yml`](.github/workflows/build.yml) for the exact CI fetch step.)*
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

### 3. Build Your Own With an AI Agent (Zero Coding Required)
No need to write HTML, CSS, or JavaScript yourself. Point your favorite AI coding agent (Claude Code, Gemini CLI, OpenCode, Codex, Cursor, etc.) at [`skills/miniapp-builder/SKILL.md`](skills/miniapp-builder/SKILL.md) (backed by the complete [`docs/BRIDGE_API.md`](docs/BRIDGE_API.md) reference) and ask:

> *"Read `skills/miniapp-builder/SKILL.md` and build me a clean dark-mode habit tracker MiniApp with rich reminder notifications."*

In about a minute, you'll have a tailored, ad-free ~100 KB app running natively on your phone.

---

## Security & Trust Model

MiniApp Runner gives you **per-MiniApp permissions** across 9 groups (`Files`, `Media`, `Clipboard`, `Camera`, `Microphone`, `Location`, `Network` offline-only mode, `Termux`, and `Shizuku`), blocks sensitive bridges from remote origins, and runs plain-text HTML/JS files you can inspect anytime.

While these controls are a big step forward, no software is 100% bulletproof — MiniApp Runner is **not** a full security sandbox, and you should still review MiniApps from sources you don't know before granting sensitive permissions. It is provided **as-is** with no warranty or liability.

---

## License

Released under the **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE).
You are free to use, study, modify, and share it, as long as derivative works stay open source under GPL-3.0 and preserve copyright attribution.

---

## Contributing / Forks

Bug reports, ideas, PRs, forks, and co-maintainers are all warmly welcome! This is an actively developed independent project maintained in the open — see [CONTRIBUTING.md](CONTRIBUTING.md) if you'd like to contribute a fix, docs improvement, or clean example MiniApp.
