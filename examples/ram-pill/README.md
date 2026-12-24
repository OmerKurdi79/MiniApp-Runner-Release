# RAM Pill

A lightweight floating system monitor MiniApp for **MiniApp Runner** showcasing the **Single-WebView Floating Overlay** API alongside native `getMemoryInfo()` / `getBatteryInfo()` and optional Shizuku telemetry.

## Features

- **Single-WebView Floating Overlay:** Floats on top of other apps as a compact capsule pill or expanded card without launching a second browser engine.
- **Customizable Compact Pill:** Pick exactly which stats show in the mini pill (`RAM %`, `RAM GB`, `Temp`, `FPS`, `CPU`, `Therm`, `Net`, `Ping`, `Batt`) — auto-sizes cleanly to fit.
- **Customizable Expanded Card:** Toggle individual tiles (`CPU`, `Therm`, `Net`, `Free`, `Temp`, `Batt`, `FPS`, `Ping`, `Clusters`). Disabled metrics are skipped during polling to save battery.
- **Native + Optional Shizuku:** Reads RAM, battery level, and battery temperature directly via MiniApp Runner's built-in bridge (`Native` mode, works without Shizuku). Enable Shizuku for `CPU`, `Therm`, `Net`, `Ping`, and `FPS`.
- **Blur-Free Dark UI:** Pure `#000000` AMOLED styling with zero heavy blur filters so it stays ultra-light over games and apps.

## Screenshots

| Console | Settings | Compact Pill | Expanded Card |
| :---: | :---: | :---: | :---: |
| ![Console](screenshots/01-console.jpg) | ![Settings](screenshots/02-settings.jpg) | ![Compact Pill](screenshots/03-compact-pill.jpg) | ![Expanded Card](screenshots/04-expanded-card.jpg) |

## How to Install

1. **Download this folder:**
   - **1-tap folder ZIP:** [Download `ram-pill`](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/ram-pill) (or use **Code → Download ZIP** on the repo page).
2. **Copy these files into a subfolder on your phone:**
   ```text
   /sdcard/Download/MiniApps/APPs/ram-pill/
     ├── index.html
     ├── style.css
     ├── app.js
     ├── miniapp.json
     └── icon.png
   ```
   *(You can skip or delete `README.md` and `screenshots/` — they're just for GitHub.)*
3. Open **MiniApp Runner → Settings** and allow **Display over other apps**.
4. Open **RAM Pill** and tap **Launch Floating Pill** — drag it anywhere on screen, or tap it to expand/collapse.

> **Tip:** To match a minimal text-only look, turn off extra items under **Compact Pill Items** (keep only `RAM GB` or `RAM %`), and feel free to remove the pill background/border in `style.css`.
