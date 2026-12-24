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

## Usage

1. Enable **Display over other apps** in **MiniApp Runner Settings**.
2. Copy the `ram-pill` folder into your MiniApps directory and open **RAM Pill**.
3. Tap **Launch Floating Pill**, drag it anywhere on screen, or tap it to expand/collapse.
