# Power Log

A lightweight, offline AMOLED battery & sleep tracker MiniApp powered by **Shizuku** inside **MiniApp Runner** — built as a single `index.html` file with zero root, zero internet, and no APK compiling.

## Screenshots

| Overview | Charging | Sleep |
| :---: | :---: | :---: |
| ![Overview](screenshots/01-overview.jpg) | ![Charging](screenshots/02-charging.jpg) | ![Sleep](screenshots/03-sleep.jpg) |

## Features
- **Smooth Interactive Graph** (`6h / 12h / 24h / 48h`) with drag-to-scrub readout and a bottom charging / screen-on / sleep activity strip
- **Charging & Unplugged Sessions** with exact time to `80%` / `100%` and how long the phone stayed plugged in at peak
- **Sleep / Screen-Off Gaps** from `dumpsys usagestats` paired with battery % before & after and last app before sleep
- **Live Battery Summary** (%, temperature, voltage, today & yesterday charge totals)
- **Languages:** English (default) & Sorani Kurdish (RTL)
- Uses MiniApp Runner's native `runShizukuFilteredAsync` streaming filter on `v1.0.74+` with an automatic shell `grep` fallback for older builds

## Requirements
- [MiniApp Runner](https://github.com/OmerKurdi79/MiniApp-Runner-Release)
- Shizuku running and granted inside MiniApp Runner
