# Example MiniApps

Every folder here is a standalone MiniApp you can import straight into **MiniApp Runner** — no manual unzipping required.

> **Android TV Note:** These examples are currently built primarily for phones and may not be fully optimized for TV / D-pad remotes yet. There is no dedicated TV-optimized example at the moment.

---

## Easiest Way to Install From a Phone (Direct Import)

1. Tap any **Download** link below (powered by `download-directory.github.io`) to grab that single example as a `.zip`.
2. Open the downloaded `.zip` (or any `.miniapp` package) and choose **Open with → MiniApp Runner** — or pick it directly from the **Import** option inside MiniApp Runner. Runner safely unwraps the folder and imports it into your library automatically — **no unzipping needed!**

| MiniApp | What It Does | Code Size | Requires | Direct ZIP |
| :--- | :--- | :---: | :--- | :--- |
| [**ram-pill**](ram-pill/) | Floating RAM, battery, CPU, temp, net, ping & FPS overlay | ~59 KB | Nothing for RAM/battery (Shizuku optional) | [Download](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/ram-pill) |
| [**power-log**](power-log/) | Battery & screen-off drain tracker | ~127 KB | Shizuku | [Download](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/power-log) |
| [**mx-lite**](mx-lite/) | Local video & audio player (Media3 + FFmpeg) | ~279 KB | Nothing | [Download](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/mx-lite) |
| [**gallery**](gallery/) | Local photo gallery & editor (Draw + Crop, pure native) | ~170 KB | Nothing | [Download](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/gallery) |
| [**command-deck**](command-deck/) | Custom Shizuku + Termux switch & action deck | ~94 KB | Shizuku / Termux | [Download](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/command-deck) |
| [**calculator**](calculator/) | Clean offline calculator | ~60 KB | Nothing | [Download](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/calculator) |
| [**quick-notes**](quick-notes/) | Offline notes with folders & search | ~155 KB | Nothing | [Download](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/quick-notes) |
| [**agy-pocket**](agy-pocket/) | Mobile UI for Antigravity CLI on Termux Daemon | ~102 KB | Termux Daemon + `agy` CLI | [Download](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/agy-pocket) |

> **Tip:** Each example folder includes a `README.md` and `screenshots/` for GitHub — keeping them won't hurt anything, and you can delete or skip them anytime (you can also filter files before sharing with the built-in **Export Preview** sheet).

---

## Optional: Manual Folder Install

If you prefer managing folders yourself (for example, after downloading **Code → Download ZIP** for all examples at once), unzip the folder and place it under `/sdcard/Download/MiniApps/APPs/`:

```text
/sdcard/Download/MiniApps/APPs/
└── <app-name>/
    ├── index.html       (required)
    ├── style.css        (if included)
    ├── app.js           (if included)
    ├── miniapp.json     (optional, if included)
    └── icon.png         (optional, if included)
```

Open **MiniApp Runner** afterward — the app detects new folders automatically.
