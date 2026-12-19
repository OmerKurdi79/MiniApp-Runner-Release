# Command Deck (Shizuku + Termux Control Panel)

A clean, customizable Android control panel for **Shizuku** and **Termux** built as a single ~78 KB HTML MiniApp inside [MiniApp Runner](../../README.md).

Create your own **ON/OFF switches** or **one-tap actions** backed by `runShizukuAsync` or `runTermuxAsync`, with live status checks, a quick runner console, and execution history — no APK rebuilds required.

---

## Screenshots

| Deck View & Ready Switches | Custom Switch / Action Builder | Console & Execution History |
| :---: | :---: | :---: |
| <img src="screenshots/deck.jpg" width="260" alt="Command Deck switches and ready indicators" /> | <img src="screenshots/builder.jpg" width="260" alt="Add custom Shizuku or Termux switch or action" /> | <img src="screenshots/history.jpg" width="260" alt="Quick runner and command execution history" /> |

---

## Included Presets

- **Charging Flip (180°)** — Rotate screen upside down or pick `0° / 90° / 180° / 270° / Auto`, with Force All / Ignore Lock helpers and ADB copy button.
- **Stay Awake on Charge** *(Shizuku switch)* — Keep screen awake while plugged in (`settings put global stay_on_while_plugged_in`).
- **Auto-Rotate** *(Shizuku switch)* — Toggle accelerometer rotation cleanly.
- **0.5x Snappy Animations** *(Shizuku switch)* — Switch window/transition/animator scales between `0.5x` and `1x`.
- **Force Dark Mode** *(Shizuku switch)* — Toggle `cmd uimode night yes/no`.
- **Termux Quick Check** *(Termux action)* — Sample Termux command printing date, kernel version, and free storage.

Tap **+** at the top right to add your own Shizuku, Termux, or ADB-reference switches and actions anytime.

---

## Prerequisites

1. **[MiniApp Runner](../../releases)** (`v1.0.1` or newer recommended — includes the Shizuku timeout fix and Termux `errCode` fix).
2. **Shizuku** running and granted permission when prompted (for Shizuku switches/commands).
3. **Termux** (optional, for Termux actions) with `allow-external-apps=true` in `~/.termux/termux.properties` (run `termux-reload-settings` afterwards).

---

## Install (10 Seconds)

Copy `index.html`, `icon.png`, and `miniapp.json` from this folder into:

```text
/sdcard/Download/MiniApps/APPs/command-deck/
```

Open **MiniApp Runner** — **Command Deck** shows up immediately.
