# MX Lite (Local Video & Audio Player)

A fast, sleek, offline-first local media player built as a single ~273 KB HTML MiniApp inside [MiniApp Runner](../../README.md) — powered by the native **Media3 ExoPlayer + NextLib FFmpeg** bridge (`inlinePlayerStartEx`), **MediaStore** folder scanning, and **MediaSession** lockscreen controls.

---

## Screenshots

| Folder Library & Mini Player | Video Grid & Resume Progress | Fullscreen Native Player |
| :---: | :---: | :---: |
| <img src="screenshots/folders.jpg" width="240" alt="MX Lite folder library with thumbnail stacks and mini player" /> | <img src="screenshots/videos.jpg" width="240" alt="MX Lite video grid with duration, format badges, and resume progress" /> | <img src="screenshots/player.jpg" width="420" alt="MX Lite fullscreen ExoPlayer with speed, audio, subtitles, loop, A-B repeat, and sleep timer" /> |

---

## Key Features

- **Native Media3 + FFmpeg Playback**: Smooth playback for `.mkv`, `.mp4`, `.avi`, `.ts`, `.webm`, `.mp3`, `.flac`, and more — including software decoding for EAC3 / AC3 / DTS / TrueHD audio tracks.
- **Smart Folder & File Browser**: Scoped `MediaStore` discovery with multi-thumbnail folder stacks, sorting (`A-Z`, `Newest`, `Largest`, `In Progress`), file badges (`MKV`, `SRT`), and inline resume progress bars.
- **Custom Fullscreen Overlay**: Landscape player UI synced cleanly with the native ExoPlayer underlay — featuring:
  - Playback speed (`1x`, custom rates), lockscreen/touch lock, and live end-time clock
  - Audio track switcher & **HD** audio boost toggle
  - External & embedded subtitles (`.srt`, `.vtt`, `.ass`) with hot-swap switching and optional online subtitle lookup
  - **Loop**, **A-B** repeat, **Sleep** timer, PiP, and aspect-ratio controls
- **Mini-Player & Lockscreen Controls**: Resume right where you left off from the floating bottom mini-player or system `MediaSession` controls.
- **Zero Ads & Fully Offline**: Your local media stays on your device.

---

## Prerequisites

1. **[MiniApp Runner](../../releases)** (`v1.0.2` or newer recommended — includes inline player stability & media state sync improvements).

---

## Install (10 Seconds)

Copy `index.html`, `icon.png`, and `miniapp.json` from this folder into:

```text
/sdcard/Download/MiniApps/APPs/mx-lite/
```

Open **MiniApp Runner** — **MX Lite** shows up immediately and scans your device videos and audio.
