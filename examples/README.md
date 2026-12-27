# Example MiniApps

Every folder here is a standalone MiniApp you can drop straight onto your phone and run inside **MiniApp Runner**.

> **Android TV Note:** These examples are currently built primarily for phones and may not be fully optimized for TV / D-pad remotes yet. There is no dedicated TV-optimized example at the moment.

---

## How to Install Any Example

Put the example's files inside **its own subfolder** under `/sdcard/Download/MiniApps/APPs/`:

```text
/sdcard/Download/MiniApps/APPs/
└── <app-name>/
    ├── index.html       (required)
    ├── style.css        (if included)
    ├── app.js           (if included)
    ├── miniapp.json     (optional, if included)
    └── icon.png         (optional, if included)
```

> **Tip:** You can delete or skip each example's `README.md` and `screenshots/` folder — they're only here for GitHub (keeping them won't break anything either).

---

## Easiest Ways to Download From a Phone

1. **Single example folder (no Git needed):**
   Tap a direct folder-ZIP link below (powered by `download-directory.github.io`), unzip the folder, and move it into `/sdcard/Download/MiniApps/APPs/`:

| MiniApp | What It Does | Requires | Direct Folder ZIP |
| :--- | :--- | :--- | :--- |
| [**ram-pill**](ram-pill/) | Floating RAM, battery, CPU, temp, net, ping & FPS overlay | Nothing for RAM/battery (Shizuku optional) | [Download](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/ram-pill) |
| [**power-log**](power-log/) | Battery & screen-off drain tracker | Shizuku | [Download](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/power-log) |
| [**mx-lite**](mx-lite/) | Local video & audio player (Media3 + FFmpeg) | Nothing | [Download](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/mx-lite) |
| [**gallery**](gallery/) | Local photo gallery & editor (Draw + Crop, pure native) | Nothing | [Download](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/gallery) |
| [**command-deck**](command-deck/) | Custom Shizuku + Termux switch & action deck | Shizuku / Termux | [Download](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/command-deck) |
| [**calculator**](calculator/) | Clean offline calculator | Nothing | [Download](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/calculator) |
| [**quick-notes**](quick-notes/) | Offline notes with folders & search | Nothing | [Download](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/quick-notes) |
| [**agy-pocket**](agy-pocket/) | Mobile UI for Antigravity CLI in Termux | Termux + `agy` CLI | [Download](https://download-directory.github.io/?url=https://github.com/OmerKurdi79/MiniApp-Runner-Release/tree/main/examples/agy-pocket) |

2. **All examples at once:**
   Open the [main repository page](https://github.com/OmerKurdi79/MiniApp-Runner-Release), tap **Code → Download ZIP**, unzip it, and copy any folder from `examples/` into `/sdcard/Download/MiniApps/APPs/`.

Open **MiniApp Runner** afterward — the app detects new folders automatically.
