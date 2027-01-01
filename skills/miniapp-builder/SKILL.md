---
name: miniapp-builder
description: Build and maintain standalone mobile-first MiniApps for MiniApp Runner (Android) using its native bridge — Media3 ExoPlayer fullscreen/inline video with NextLib FFmpeg audio, persistent offline range cache, headless Plugin APKs (e.g. TorrServer torrent streaming), DownloadManager, MediaStore, browser sniffer, silent Termux/Shizuku execution, rich notifications, widgets, and zero-API local Antigravity AI inference. Make sure to read this skill whenever creating, debugging, or upgrading any MiniApp under /sdcard/Download/MiniApps/.
---

# MiniApp Builder Skill

Workflow and architecture standards to design, build, and maintain fast HTML/JS/CSS MiniApps running inside **MiniApp Runner** on Android.

- **Source of Truth**: Check [`docs/BRIDGE_API.md`](../../docs/BRIDGE_API.md) whenever the Runner APK updates, and reconcile new/renamed bridge APIs in this skill.
- **Tech Stack**: Kotlin + Jetpack Compose Material 3 (AMOLED), Media3 `1.8.0` + NextLib Media3 FFmpeg extensions (`1.8.0-0.9.0` for EAC3/AC3/DTS/TrueHD), optional **Headless Plugin APKs** (starting with `YouROK/TorrServer`, `arm64-v8a` / `armeabi-v7a`, managed via **Settings → Headless Plugins** with SHA-256 trust approval), Shizuku `13.1.5`, AndroidX Media `1.7.0`.
- **Heavy Native Workloads (Termux vs Headless Plugin APK)**: Default to **Termux** when the user already has it or for rapid scripts/Python/Node/CLI tools. Suggest a **Headless Plugin APK** (see `headless-plugin-builder` skill) whenever a standalone Go/Rust/C++ engine needs to work without Termux (especially for everyday users and Android TV).

---

## Modular Reference Guides (Read Only What You Need)

Keep context fast: load only the specific reference file(s) required for the feature you are building or debugging:

| Feature Area | Reference File (read on demand) |
| :--- | :--- |
| **Video/Audio Player & Offline Cache** (`inlinePlayerStartEx`, `slotElement`/`uiElement`, Audio DSP, Subtitles, `SimpleCache` pre-buffer, VBR hole overlap, offline seek/recovery) | `references/exoplayer-inline-and-offline-cache.md` |
| **Torrents / TorrServer Plugin APK** (`"torrServer": true`, `/torrents` API, `plugin_approval_required` / `plugin_not_installed` handling, `preloadCache`, `✓ Cached` vs `stalled`) | `references/torrent-torrserver.md` |
| **Files, MediaStore & Downloads** (`readFile`, `listDirectoryAsync`, `queryMediaAsync`, 4-arg `getThumbnailUrl`, `getMediaStreamUrl`, `downloadFileEx`) | `references/files-mediastore-downloads.md` |
| **Browser Slot, Sniffer, Fetch & YouTube** (`fetch()` vs `fetchAsync()`, multi-tab sniffer + cookies, `getYouTubeEmbedUrlEx` to avoid Error 153) | `references/browser-sniffer-youtube.md` |
| **Notifications, Media-Pill Controls, Overlays, Metrics & Widgets** (`showRichNotification`, `scheduleNotification`, `navigator.mediaSession`, `showOverlay`, `getMemoryInfo`/`getBatteryInfo`, volume/brightness gestures, share sheet, headless actions, opt-in widgets) | `references/notifications-media-session-widgets.md` |
| **Termux, Shizuku, Local AI & Storage** (`termuxDaemon*` loopback socket, `runTermuxAsync`, `runShizukuAsync`, local `agy` worker, `localStorage` vs `IndexedDB` vs `Data/` sizing & backups) | `references/termux-shizuku-ai-storage.md` |

---

## 1. UI & Visual Craft (Mandatory — Always Pair With `ui-craft`)

Before writing or refactoring any MiniApp UI, aim for clean, high-craft mobile design:
- **Icons-Only Liquid Glass Floating Capsule**: Default multi-view bottom docks to a centered `width: fit-content` translucent capsule (`border-radius: 999px`, icons only—zero labels) pinned near bottom (`bottom: 10px–12px`) with **no `viewport-fit=cover` or `env(safe-area-inset-bottom)`** (MiniApp Runner already frames the WebView cleanly).
- **Smart Scroll-Reveal Chrome**: Hide top bar and floating bottom dock together on downward scroll (`>= 18px`), revealing smoothly on upward scroll or near top (`<= 16px`).
- **Blink-Free Motion**: Never put `opacity: 0` or `fadeIn` animations on tab switches or `innerHTML` re-renders, and never animate opacity/backdrop-filter across an active `#videoSlot`.
- **Android WebView, Narrow Phone & TV Safety**: Put `overflow-x: clip` on `.app-shell` only (never `overflow-x: hidden` on both `html` and `body`); add `touch-action: pan-x pan-y` on horizontal rails; wrap or split action rows cleanly (`flex-wrap: wrap`) so buttons never clip on `360px` viewports. If targeting Android TV, also provide clear `:focus-visible` outlines and avoid hover-only/auto-hiding critical controls.

---

## 2. Architecture, Filesystem & Startup Standards

- **Project Location**: Place every MiniApp inside `/sdcard/Download/MiniApps/APPs/<app_name>/index.html` (check existing Runner directory casing; `MiniApp.getAppDir()` always resolves the live folder).
- **Heavy Data Separation (`Data/`)**: Never put large datasets, media, audio packs, catalog caches, or backups inside the app code folder. Always resolve the heavy-data folder dynamically via `bridge.getDataDir()`.
- **No Hardcoded Paths**: Always use `bridge.getAppDir()` and `bridge.getDataDir()`. External backups live outside `MiniApps/` in `/sdcard/Download/MiniApps-Backups/`.
- **Mandatory App Icon (`icon.png`)**: Every new MiniApp needs a tailored `icon.png` in its app folder (generated via `image-generator` matching its dark theme—never skip for new apps).
- **Zero-Block Instant Startup & Local Assets**: Never block `<head>` with external CDN `<script src="https://...">`, `<link>`, or `@import url("https://...")`. Cache static libraries/fonts locally via relative paths, defer optional external scripts, render cached `localStorage` / `Data/` UI immediately on boot, and sync network fetches asynchronously in the background.
- **Classic 3-File Structure by Default (`index.html` + `style.css` + `app.js`)**: Always split MiniApps into separate `index.html`, `style.css`, and `app.js` files using classic `<link rel="stylesheet" href="style.css">` and `<script src="app.js"></script>` (never `<script type="module">` unless `virtualOrigin: true` is needed). Keeping markup, styles, and logic separated prevents cross-block editing errors (e.g., stray CSS braces), speeds up targeted reads/edits, and saves tokens while preserving full `file://` compatibility.
- **Optional App Manifest (`miniapp.json`)**:
  ```json
  {
    "keepAlive": false,
    "fullscreen": false,
    "landscape": false,
    "autoPip": false,
    "virtualOrigin": false,
    "disableToolbar": false,
    "torrServer": false,
    "version": "1.0.0",
    "repo": "owner/repo",
    "tagPrefix": "my-app-v",
    "asset": "my-app.miniapp"
  }
  ```
  - Set `"disableToolbar": true` to completely suppress the Runner toolbar popup and exit directly on Back at the root screen (including on fullscreen exit, resume, and TV Menu key).
  - Set `"torrServer": true` (or options object) to pre-warm TorrServer in parallel on app launch.
  - Set `"version"` + `"repo"` (plus optional `"tagPrefix"` / `"asset"` for multi-app repos) to enable serverless GitHub Releases updates and **Share Diff** inside **Manage Data & Folder**. Local apps without `"repo"` incur zero UI or network overhead.
  - Apps using `<script type="module">` (or `"virtualOrigin": true`) automatically serve over `https://miniapp.local/<folder>/`; classic apps stay on `file://` for direct `file:///sdcard/...` asset compatibility.
- **Back Navigation (`history.pushState`)**: Runner handles `webView.goBack()` before revealing a hidden toolbar or exiting the app. For multi-view/folder/lightbox MiniApps, push state with `history.pushState(...)` and handle `popstate` so Android Back steps up cleanly instead of closing the app.

---

## 3. Native Bridge Rules (`window.Android` / `window.MiniApp`)

Safely obtain the bridge:
```javascript
const bridge = window.Android || window.MiniApp || null;
```
Prefer built-in `*Async` Promise wrappers over string callbacks (and keep a `typeof res === "string" ? JSON.parse(res) : res` guard for older bridge builds).

- **Pure Native Mode by Default (`allowShellFallback: false`)**:
  - **Files**: Use `listDirectoryAsync`, `mkdirAsync`, `renameFileAsync`, `moveFileAsync`, `copyFileAsync`, `deleteFileAsync`, `openFile`, `shareFile`—never Termux/Shizuku shell file ops.
  - **Media & Thumbs**: Use `queryMediaAsync`, `getMediaFoldersAsync`, `getMediaStoreVersionAsync`, and 4-arg `getThumbnailUrl`—never `find /sdcard/`.
  - **Installed Apps** *(requires `Installed Apps` permission)*: Use `getInstalledAppsAsync(options?)`, `getAppIconUrl(pkg, sizePx?)`, `openApp(pkg)`, and `openAppSettings(pkg)`—never `pm list packages` shell calls.
  - **Playback**: Always use `inlinePlayerStartEx()` / `playVideoOptions()`—never HTML5 `<video>`. Always pair `navigator.mediaSession` for lockscreen/media-pill controls and keep `"autoPip": false` unless explicitly asked.
  - **Downloads**: Use `downloadFileEx()` (DownloadManager)—never Termux `curl`.
  - **Sniffing/Scraping**: Use `browserCreateTab` + `browserSetSnifferEnabled(true)` + `getCookies()` before hand-rolling scrapers.
  - **Network Fetch**: Prefer `fetch()` first -> `bridge.fetchAsync()` (OkHttp CORS/HTTP bypass) -> Termux `curl` last.
  - **No Silent Shell Fallbacks**: Surface missing native permissions or native errors via toast instead of silently spawning Termux/Shizuku. Keep Termux/Shizuku fallbacks OFF unless an opt-in Settings toggle exists, reserving Termux strictly for CLI tools (`agy`, `yt-dlp`, `ffmpeg`) and Shizuku for `pm`/`settings`/`dumpsys`.

---

## 4. Compact Storage Rule

- **Keep `localStorage` Small (<1–2 MB)**: MiniApp Runner persists `localStorage` to `local_storage.json` and rewrites it on every `setItem()`. Store only slim metadata/preferences there (e.g., trim long descriptions, cap list lengths, omit heavy episode lists if unnecessary), use **IndexedDB** for medium data (<10–20 MB), and write large caches/media to `bridge.getDataDir()`.
- **Widgets Are Strictly Opt-In**: NEVER add home screen widgets (`widget.json`, `data-widget="true"`, `pinWidget`) unless the user explicitly asks for one.

---

## 5. Proactive MiniApp Runner Update Alerts (Mandatory)

Whenever building, debugging, or editing a MiniApp, if you hit a limitation in the current **MiniApp Runner** bridge/WebView where a small native Kotlin update would be noticeably faster, cleaner, or eliminate a Termux/Shizuku workaround (for example, adding a missing `@JavascriptInterface` like `writeBase64File` for fast binary saves, improving a MediaStore/ExoPlayer API, etc.):
- **Always tell the user explicitly** in your reply before finishing: briefly state **what's missing**, **why a native Runner update would help** (speed/reliability/no Shizuku-Termux dependency), and **ask for their final decision** on whether to keep the MiniApp workaround or upgrade `MiniApp-Runner` as well.
- Never silently pile up fragile shell/JS workarounds without flagging the native upgrade opportunity.
