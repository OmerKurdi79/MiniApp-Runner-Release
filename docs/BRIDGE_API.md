> **⚠️ MANDATORY AI RULE: Whenever you add, modify, or remove any Bridge method, Activity, or core feature in this project, you MUST immediately update this README.md to reflect the changes before finishing your response. Any new `@JavascriptInterface` method that accesses files, shell/elevated execution, media library, clipboard reads, or sensitive device data must be routed through `BridgeSecurityPolicy` / `BridgePermissionManager` (or explicitly documented as non-sensitive).**

# MiniApp Runner (Android)

An offline-first Android host engine and runner for standalone HTML/JS/CSS MiniApps (`file://` or `http(s)://`), providing an unrestricted WebView runtime, native Media3 ExoPlayer, Android DownloadManager, Termux/Shizuku shell execution, scoped persistent storage, MediaStore & filesystem APIs, home screen widgets/shortcuts, rich notifications, keep-alive/media services, and a multi-tab sniffer browser slot.

---

## Architecture Overview

### Core Design Principles
- **Host Shell (`MainActivity` + `MainViewModel`)**: Scans local MiniApp directories (HTML files or subfolders containing `index.html`), manages app ordering/renaming, storage/backup controls, settings, and Android Share Sheet routing (`ACTION_SEND`).
- **MiniApp Runtime (`WebAppActivity` + `runner/`)**: Runs each MiniApp in an unrestricted hardware-accelerated WebView with PiP support, delegating virtual-origin mapping, local HTTP/range responses, WebView clients, window chrome, launch/PiP parsing, and toolbar/dialog UI helpers to `runner/`. Injects `NativeJsBridge` under both `window.Android` and `window.MiniApp` plus shared JS polyfills/Promise helpers from `MiniAppWebScripts`.
- **Headless Background Runtime (`HeadlessMiniAppRunner`)**: Executes MiniApp JavaScript silently in the background (e.g., from notification action buttons, inline quick replies, or widget hotspot taps) using the exact same `NativeJsBridge` and `MiniAppWebScripts` API surface.
- **Isolated Native Plugins**: Heavy or specialized native features live in self-contained packages (`player/`, `download/`, `sniffer/`, `media/`, `keepalive/`, `widget/`, `storage/`, `util/`) and are wired into `NativeJsBridge.kt` via thin 1–5 line delegators. **AI agents working on unrelated features should rely on this `README.md` rather than reading isolated plugin internals.**

### Android Components (Activities, Services, Receivers, Providers)
| Component | Type | Purpose |
| :--- | :--- | :--- |
| `.MainActivity` | Activity (`LAUNCHER`, `LEANBACK_LAUNCHER`, `ACTION_SEND`, `ACTION_VIEW`) | Main launcher console, MiniApp library, reorder/storage/settings UI, Share Sheet router, `.miniapp`/`.zip` package importer, Android TV launcher entry |
| `.WebAppActivity` | Activity (`VIEW`, PiP enabled) | Foreground MiniApp WebView host container & browser sniffer slot |
| `.player.ExoPlayerActivity` | Activity (PiP enabled) | Isolated fullscreen Media3 ExoPlayer video player |
| `.media.MiniAppMediaService` | Foreground Service (`mediaPlayback`) | Native `MediaSessionCompat` lockscreen & media notification controls |
| `.keepalive.MiniAppKeepAliveService` | Foreground Service (`specialUse`) | Opt-in keep-alive service so backgrounded MiniApps & active floating overlays keep running timers/fetches |
| `.bridge.TermuxResultReceiver` | BroadcastReceiver | Receives stdout/stderr/exitCode callbacks from Termux `RUN_COMMAND` |
| `.bridge.HeadlessActionReceiver` | BroadcastReceiver | Launches headless JS action execution for notification/widget interactions |
| `.util.NotificationActionReceiver` | BroadcastReceiver | Handles dynamic notification buttons & inline quick-reply payloads |
| `.util.ScheduledNotificationReceiver` | BroadcastReceiver | Fires AlarmManager-scheduled and recurring notifications |
| `.util.BootRestoreReceiver` | BroadcastReceiver | Restores scheduled notifications after reboot/package replace/time change |
| `.storage.AutoBackupReceiver` | BroadcastReceiver | Triggers scheduled MiniApp data auto-backups |
| `.update.MiniAppUpdateReceiver` | BroadcastReceiver | Runs optional check-only GitHub Releases update checks for tracked MiniApps |
| `.widget.MiniAppWidgetProvider` | AppWidgetProvider | Full-bleed resizable 4x2 script/canvas Home Screen widget |
| `.widget.MiniAppStripWidgetProvider` | AppWidgetProvider | Single-row resizable 4x1 strip script/canvas Home Screen widget |
| `.widget.MiniAppCompactWidgetProvider` | AppWidgetProvider | Compact 1x1 / 2x2 script/canvas Home Screen widget |
| `androidx.core.content.FileProvider` | Provider | Generates `content://` URIs for `openFile` and `shareFile(s)` |
| `rikka.shizuku.ShizukuProvider` | Provider | Shizuku binder provider for elevated shell execution |

---

## Folder Structure

```text
app/src/main/java/com/example/
├── MainActivity.kt                  # Launcher UI, navigation modes (Apps / Reorder / Storage), Share Sheet router
├── MainViewModel.kt                 # StateFlow state for scanned apps, ordering, renaming, storage & settings
├── WebAppActivity.kt                # Foreground MiniApp WebView host, PiP, MediaSession, and Sniffer browser host
│
├── runner/                          # Extracted WebAppActivity runtime helpers
│   ├── VirtualOriginHelper.kt       # Virtual-origin mapping, MIME resolution, traversal guards & ES module detection
│   ├── LocalWebResponseBuilder.kt   # Local file responses (HTML shim injection, HTTP 200/206/416 byte ranges) & YouTube embed wrapper
│   ├── RunnerChromeHelper.kt        # Window system bars, display cutout mode & brightness helpers
│   ├── RunnerLaunchHelper.kt        # Launch target intent parsing & PiP aspect-ratio/params helpers
│   ├── RunnerUiHelpers.kt           # Runner top toolbar, nav buttons, crash recovery view & rename/pin dialog
│   ├── RunnerWebClients.kt          # WebChromeClient and WebViewClient builders
│   ├── DevToolsConsoleBuffer.kt     # Bounded in-memory JS console log buffer (when DevTools Console is enabled)
│   └── DevToolsConsoleOverlay.kt    # Minimal floating log viewer, filter, copy/clear & Reload overlay
│
├── bridge/                          # WebView <-> Android JS Bridge & Headless Runner
│   ├── NativeJsBridge.kt            # @JavascriptInterface registry exposed as window.Android & window.MiniApp
│   ├── BridgeSecurityPolicy.kt      # Origin guard & 9 capability groups (Files, Media, Clipboard, Camera, Mic, Location, Network, Termux, Shizuku)
│   ├── BridgePermissionManager.kt   # Per-MiniApp permission decisions & global trust-local toggle
│   ├── MiniAppWebScripts.kt         # Injected JS polyfills (Clipboard, Notification, MediaSession) & Promise wrappers
│   ├── HeadlessMiniAppRunner.kt     # Silent background WebView runner for notification/widget actions
│   ├── LiveMiniAppHostRegistry.kt   # Registry of active foreground WebAppActivity instances
│   ├── NativeFileManagerBridge.kt   # Isolated native filesystem ops (list, stat, mkdir, copy, move, rename, delete)
│   ├── NativeMediaStoreBridge.kt    # Isolated Android MediaStore queries, folder index, thumbnails & stream URLs
│   ├── TermuxBridge.kt              # Silent Termux RUN_COMMAND intent launcher
│   ├── TermuxDaemonBridge.kt        # Persistent IPv4 127.0.0.1 loopback JSON Lines daemon bridge (256-bit token auth)
│   ├── TermuxResultReceiver.kt      # BroadcastReceiver routing Termux command output back to JS callbacks
│   └── ShizukuBridge.kt             # Shizuku availability, permission, and elevated command executor
│
├── player/                          # Isolated Native Video Player Plugin (Media3 ExoPlayer)
│   ├── ExoPlayerActivity.kt         # Fullscreen Compose + Media3 ExoPlayer (HLS/DASH/MKV/MP4, headers, subtitles, PiP)
│   ├── InlineExoPlayerController.kt # Inline/underlay Media3 ExoPlayer (TextureView) behind transparent MiniApp WebView
│   ├── InlineAudioDspProcessor.kt   # Universal Media3 PCM audio DSP (RBJ biquad EQ, Stable Volume AGC, peak compressor, soft-knee limiter)
│   ├── VideoOfflineCacheManager.kt  # Persistent Media3 SimpleCache (NoOpCacheEvictor) + targeted minute/MB pre-buffer engine
│   └── VideoPlayerRequest.kt        # Playback request model, JSON/Intent parser, MIME & URI normalizer
│
├── download/                        # Isolated Native Download Plugin (Android DownloadManager)
│   └── NativeDownloadHelper.kt      # Enqueue system background downloads (with headers/cookies), query status, cancel
│
├── plugin/                          # Headless Plugin APK Discovery & SHA-256 Trust Pinning
│   └── PluginManager.kt             # Discovers com.omerkurdi.miniapprunner.PLUGIN APKs, verifies signing cert SHA-256, launches nativeLibraryDir binaries via ProcessBuilder
│
├── torrent/                         # Isolated TorrServer Lifecycle Manager (via Headless Plugin APK)
│   └── TorrServerManager.kt         # Resolves approved torrserver Plugin APK (or already-running external server), manages RAM/Disk cache, idle auto-shutdown & offline cleanup
│
├── overlay/                         # Lightweight Single-WebView Floating Overlay Plugin
│   └── FloatingOverlayManager.kt    # WindowManager overlay host (resize, drag, edge-snap, focus toggle, restore/hide)
│
├── sniffer/                         # Multi-Tab Headless/Overlay Browser, Media Sniffer & Native Ad/Popup Blocker
│   ├── SnifferBrowserController.kt  # Multi-tab WebView slot controller, navigation, userscripts, JS eval, ad/popup blocking
│   ├── BrowserAdBlockEngine.kt      # Fast O(1) HashSet host/subdomain ad, popunder & popup blocker (assets/adblock_hosts.txt)
│   ├── MediaSnifferEngine.kt        # Intercepts & probes media streams/files via OkHttp HEAD/Range + cookies
│   └── SniffedMediaItem.kt          # Data model for captured media URLs & metadata
│
├── storage/                         # Scoped App Storage & Automated Backups
│   ├── MiniAppStorageManager.kt     # Per-MiniApp isolated KV storage (debounced atomic writes), IDB registry, disk usage accounting
│   ├── MiniAppStorageModels.kt      # Storage identity & stats models
│   ├── MiniAppBackupManager.kt      # Export/import MiniApp storage, backups & single-app .miniapp share packaging
│   ├── MiniAppZipImportRules.kt     # Pure Zip Slip, path traversal & package validation rules
│   ├── MiniAppZipImporter.kt        # Safe .miniapp/.zip package importer triggered via ACTION_VIEW / UI
│   └── AutoBackupScheduler.kt       # Alarm-based automatic backup scheduler & receiver
│
├── media/
│   └── MiniAppMediaService.kt       # MediaSessionCompat foreground service for lockscreen/media controls
│
├── keepalive/
│   └── MiniAppKeepAliveService.kt   # Opt-in foreground service to prevent OS suspension of active MiniApps
│
├── manifest/
│   └── MiniAppManifest.kt           # Optional miniapp.json parser & per-app manifest config model
│
├── update/                          # Optional Serverless GitHub Releases Updater
│   ├── MiniAppUpdateRules.kt        # Pure owner/repo validation, version compare, release matcher & bounded diff generator
│   ├── MiniAppUpdater.kt            # Deduplicated ETag/304 GitHub Releases checker, staging, safety checks & Share Diff
│   └── MiniAppUpdateScheduler.kt    # Opt-in check-only AlarmManager scheduler (Off default, 6h/Daily/Weekly) & receiver
│
├── widget/
│   ├── MiniAppWidgetProvider.kt     # Full (4x2), strip (4x1) & compact (2x2) AppWidgetProviders, hotspots, live overlays & pinning
│   └── WidgetCanvasEngine.kt        # Full-bleed aspect-safe canvas bitmaps, native live tokens & declarative JSON layers
│
├── util/
│   ├── NotificationEngine.kt        # Basic, progress, rich canvas/image/action, and scheduled notifications
│   ├── NotificationReceivers.kt     # Action/Reply, Scheduled, BootRestore, and HeadlessAction receivers
│   ├── LaunchDisplayConfig.kt       # Granular MiniApp launch bar visibility (toolbar/status/nav; Back reveals hidden toolbar)
│   ├── TvSupport.kt                 # Android TV detection, safe Settings fallback, D-pad focus rings & escape helper
│   ├── DeviceAuthHelper.kt          # Headless platform BiometricPrompt / KeyguardManager lock gate (no custom UI)
│   ├── NativeTtsHelper.kt           # Thin lazy-initialized wrapper around Android TextToSpeech
│   ├── TorchHelper.kt               # Thin CameraManager.setTorchMode helper with cleanup
│   ├── WallpaperHelper.kt           # Thin WallpaperManager.setStream helper (home/lock/both)
│   ├── DeviceSensorHelper.kt        # Lightweight throttled SensorManager helper with DisplayManager remapping
│   └── ShortcutHelper.kt            # Pinned Home Screen shortcut creator with custom icons & deep links
│
├── scanner/
│   └── DirectoryScanner.kt          # Scans root MiniApp directory (default: Download/MiniApps/APPs) for .html files and folder-based apps
│
├── model/
│   └── MiniAppItem.kt               # Scanned MiniApp metadata model
│
└── ui/                              # Jetpack Compose Material 3 Launcher UI
    ├── CraftComponents.kt           # Shared AMOLED craft UI primitives
    ├── MiniAppCards.kt              # MiniApp list/grid cards & reorder controls
    ├── MiniAppIconLoader.kt         # Loads favicons/local icons for MiniApp cards
    ├── RenameMiniAppDialog.kt       # Dialog for updating HTML <title> & renaming source file/folder
    ├── SettingsSheet.kt             # Root directory, granular launch bar visibility & runner settings sheet
    ├── ShareAndPinComponents.kt     # Share Sheet target picker & shortcut/widget pinning UI
    ├── StorageManagerSheet.kt       # Per-app storage inspection, backup, and clear controls
    └── theme/                       # Color.kt, Theme.kt, Type.kt (AMOLED dark theme)
```

---

## JavaScript Bridge Reference (`window.Android` / `window.MiniApp`)

Both `window.Android` and `window.MiniApp` point to the same native bridge (`window.MiniApp = window.Android`).  
Whenever a method accepts a `callbackName`, the native side invokes `window[callbackName](parsedResult)` and also fires a `CustomEvent('miniapp_output', { detail: { callback, result } })`.

### Built-in Automatic Polyfills & Globals
Injected automatically by `MiniAppWebScripts`:
- `window.IS_HEADLESS` (`boolean`): `true` when running inside `HeadlessMiniAppRunner`.
- `navigator.clipboard.writeText(text)` / `navigator.clipboard.readText()`: Bridged directly to Android `ClipboardManager` (works on `file://`).
- `new Notification(title, options)`: Bridged to Android notifications (supports rich options: `id`, `body`, `tag`, `subText`, `style`, `canvas`, `canvasData`, `expandedCanvasData`, `imagePath`, `largeIcon`, `hideAutoLargeIcon`, `decorated`, `chronometerTargetMs`, `chronometerCountDown`, `progress`, `progressMax`, `progressIndeterminate`, `groupKey`, `timeoutMs`, `lowPriority`, `silent`, `ongoing`, `autoCancel`, `onlyAlertOnce`, `accentColor`, `actions`, `data`).
- `navigator.mediaSession`: Bridged to Android `MediaSessionCompat` foreground service (`MiniAppMediaService`).
- Auto-widget sync on page load: `<script id="widget-config" type="application/json">` or `<canvas data-widget="true">`.

### Optional `miniapp.json` Manifest (Folder-Based MiniApps)
Place an optional `miniapp.json` next to `index.html` to configure native launch behavior before WebView finishes loading:
```json
{
  "keepAlive": false,
  "fullscreen": false,
  "landscape": false,
  "autoPip": false,
  "virtualOrigin": false,
  "disableToolbar": false,
  "requireAuth": false,
  "keepScreenOn": false,
  "torrServer": true,
  "version": "1.0.0",
  "repo": "owner/repo",
  "tagPrefix": "my-app-v",
  "asset": "my-app.miniapp"
}
```
- `"disableToolbar"`: Set to `true` to keep the Runner toolbar popup completely hidden and exit directly on Back at the root screen (including on fullscreen exit, resume, and TV Menu key).
- `"requireAuth"`: Set to `true` to gate launch behind Android's built-in biometric / device lock prompt (`USE_BIOMETRIC`, no custom Runner UI).
- `"keepScreenOn"`: Set to `true` to apply `FLAG_KEEP_SCREEN_ON` for the active `WebAppActivity`.
- `"torrServer"`: Set to `true` (or an options object `{ "enabled": true, "cacheSizeMb": 512, "useDisk": true, "removeCacheOnDrop": false }`) to **pre-warm the installed TorrServer Headless Plugin APK in parallel on `Dispatchers.IO`** as soon as the MiniApp launches, cutting startup latency dramatically.
- `"virtualOrigin"`: Serves local MiniApp assets via `https://miniapp.local/` instead of `file:///` (with `Referrer-Policy: strict-origin-when-cross-origin`).
- `"version"`, `"repo"`, `"tagPrefix"`, `"asset"` *(optional, serverless GitHub Releases updates)*: When a valid `"repo": "owner/repo"` is present, **Manage Data & Folder** exposes **Check for Update**, **Share Diff** (exports a bounded `.diff.txt` with active permissions for optional AI/manual review before applying), and in-place **Update** preserving `storageId`, `localStorage`, `IndexedDB`, and permissions. Supports both single-app and multi-app repos via one unified rule (`tagPrefix` + `asset` optional). Local MiniApps without `repo` trigger zero UI or network overhead. Optional check-only auto-check in **Settings → MiniApp Updates** defaults to **Off** (`6h` / `Daily` / `Weekly`).

---

### 1. Native Video Player (Media3 ExoPlayer + NextLib FFmpeg)
Plays MP4, MKV, WebM, HLS (`.m3u8`), DASH (`.mpd`), local device files (`/sdcard/...`, `file://`, `content://`), and localhost streams (`http://127.0.0.1:...`) in an isolated fullscreen player with hardware acceleration, **NextLib FFmpeg software audio fallback** (`NextRenderersFactory` with `EXTENSION_RENDERER_MODE_ON` & decoder fallback for EAC3, AC3, DTS, TrueHD, FLAC, Vorbis, Opus), custom HTTP headers, external subtitles (`.srt`, `.vtt`, `.ass`, `.ttml`), audio/subtitle track selection, speed (`0.5x–2.0x`), aspect ratio (`Fit`/`Zoom`/`Fill`), rotation, double-tap ±10s seek, and PiP.

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `playVideo(url)` | `url: string` | `boolean` | Opens fullscreen ExoPlayer for `url`. |
| `playVideo(url, titleOrOptionsJson)` | `url: string`, `titleOrOptionsJson?: string` | `boolean` | Second arg can be a plain title string OR a JSON string `{ title, subtitleUrl, subtitleLanguage, headers, startPositionMs, startPositionSec, landscape }`. |
| `playVideo(url, title, subtitleUrl)` | `url`, `title?`, `subtitleUrl?` | `boolean` | Plays video with title and external subtitle URL/path. |
| `playVideo(url, title, subtitleUrl, headersJson)` | `url`, `title?`, `subtitleUrl?`, `headersJson?` | `boolean` | Plays video with title, subtitle, and JSON map of HTTP headers. |
| `playVideoOptions(url, options)` *(JS helper)* | `url: string`, `options?: object` | `boolean` | Convenience wrapper accepting a plain JS object (auto-stringified). |

```js
// Simple playback with subtitle
MiniApp.playVideo("https://example.com/movie.m3u8", "My Movie", "https://example.com/en.srt");

// Full options with custom headers (e.g. from sniffer or TorrServer)
MiniApp.playVideoOptions("https://cdn.example.com/stream.m3u8", {
  title: "Episode 1",
  subtitleUrl: "/sdcard/Download/ep1.srt",
  headers: {
    "Referer": "https://site.example.com/",
    "User-Agent": "Mozilla/5.0",
    "Cookie": MiniApp.getCookies("https://site.example.com/")
  },
  startPositionMs: 120000,
  landscape: true
});
```

---

### 1B. Inline / Underlay Video Player (Custom HTML/CSS UI + Auto-UI Isolation + Offline Range Cache)
Renders a `TextureView`-backed Media3 `PlayerView` (`useController = false`) directly **behind** the MiniApp `WebView` inside `WebAppActivity` without launching a separate Activity. Uses `NextRenderersFactory` (`EXTENSION_RENDERER_MODE_ON` + decoder fallback) so EAC3, AC3, DTS, and TrueHD audio tracks decode smoothly via FFmpeg whenever hardware decoders lack support.

**Zero-Pain Custom UI & Fullscreen Architecture:**
- **Auto-UI Isolation (`uiElement` & `keepElements`)**: Pass `uiElement: '#my-player-ui'` (selector or DOM Element) to `inlinePlayerStartEx()` or `inlinePlayerSetFullscreen(true, ...)` and the runner automatically hides all sibling page UI, clears ancestor transforms/backgrounds, pins your custom player overlay `fixed` (`100vw × 100vh`) with transparent background + GPU compositing layer (`isolation: isolate; transform: translateZ(0)`), enters true edge-to-edge Android immersive fullscreen extending underneath any selfie camera / display cutout (`ALWAYS` on API 30+, `SHORT_EDGES` on API 28–29) with zero status-bar spacer or side cutout pillar bars (preserving pre-existing Runner fullscreen via `isFullscreen()`), and locks orientation (`landscape` / `portrait` / `auto`)—eliminating leaked page text, landscape cutout pillar bars, and black-screen-with-sound bugs (native `requestFullscreen()` and Android Back button are synced cleanly with fullscreen isolation). Keep player modals inside `uiElement`, OR pass `keepElements: ['#my-toast', '#my-modal']` (or add `data-miniapp-exo-keep="1"` to any overlay element) to preserve external toasts/sheets while in fullscreen. Restores `LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT` and normal system-bar framing upon exiting fullscreen.
- **Smooth Embedded Bounds (`slotElement`)**: Pass `slotElement: '#video-box'` in embedded mode and the runner makes only the slot ancestry transparent, tracks the slot via `ResizeObserver` + scroll/resize listeners, and positions `PlayerView` using zero-relayout `translationX/Y` with stage-edge `clipBounds` so scrolling never causes flicker or layout thrashing. Avoid `position: sticky` on `slotElement` over scrolling lists (place the video header outside the scrolling container or use a fixed-top layout).
- **Auto-Restore Screen Brightness**: If a MiniApp adjusts window brightness via `setScreenBrightness(0.0..1.0)` while the inline player is active, stopping the inline player (`inlinePlayerStop()` / `inlinePlayerStopEx()`) or closing the MiniApp automatically restores brightness to system auto (`-1`).
- **Universal Media3 PCM Audio DSP**: `inlinePlayerSetAudioPreset` and `inlinePlayerSetAudioDsp` run directly inside ExoPlayer's `DefaultAudioSink` (`InlineAudioDspProcessor` with hardware audio offload disabled) using RBJ biquad EQ filters (including `highpass`), an optional adaptive **Stable Volume** bidirectional RMS Auto-Leveler (AGC with silence gate and ~16 ms look-ahead peak limiter), peak dynamic range compression, and a soft-knee limiter—delivering consistent, crisp audio across all Android devices.
- **Resilient Progressive & Torrent Streaming**: Both inline and fullscreen ExoPlayers use **Ready-Then-Seek** (preparing progressive MKV/HTTP streams from `0` and seeking to `startPositionMs` once `STATE_READY` fires), `75s` read / `20s` connect timeouts, deep `DefaultLoadControl` buffers (`30s–90s`), 8 loadable retries (`1.5s–4s` backoff), and up to **3 automatic native error recoveries** (with automatic fallback to non-cached HTTP if a cache span fails) before surfacing an error.
- **Persistent Offline Cache + Targeted Minute/MB Pre-Buffering**: Uses Media3 `SimpleCache` (`NoOpCacheEvictor` + `FLAG_IGNORE_CACHE_ON_ERROR`) tagged per MiniApp (`ownerStorageId`/`ownerTitle`) so buffered bytes are **never auto-deleted** until manually cleared (or when the owning MiniApp is deleted from the Runner). Call `inlinePlayerBufferRangeAsync({ startMinute: 30, durationMinutes: 20 })` to buffer an exact window (+ container header/tail index, skipping EOF tail fetches on localhost/TorrServer so live playback is never starved) and stop cleanly. When Wi-Fi is OFF (or TorrServer isn't running), `inlinePlayerStartEx()` automatically switches to pure disk-cache playback (`offlineMode: true`)—or pass `offlineOnly: true` / start directly by `cacheKey` with an empty URL.

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `inlinePlayerStart(url)` | `url: string` | `boolean` | Starts fullscreen underlay ExoPlayer and makes WebView transparent. |
| `inlinePlayerStart(url, optionsJson)` | `url: string`, `optionsJson?: string` | `boolean` | Starts underlay player with JSON options: `{ title, headers, subtitleUrl, subtitleLanguage, startPositionMs, startPositionSec, autoPlay, loop, speed, volume, muted, resizeMode, fullscreen, x, y, width, height, subtitleBottomPadding, cacheKey, cacheEnabled, offlineOnly }`. |
| `inlinePlayerStartEx(url, options)` *(JS helper)* | `url: string`, `options?: object` | `boolean` | Recommended starter accepting `{ uiElement, keepElements, slotElement, fullscreen, landscape, orientation, ...nativeOptions }`. Automatically handles UI isolation, transparency, `ResizeObserver` bounds tracking, native fullscreen, and rotation. |
| `inlinePlayerSetFullscreen(enabled, orientationOrOptions?)` *(JS helper)* | `enabled: boolean`, `'landscape'\|'portrait'\|'auto' \| { orientation?, landscape?, uiElement?, keepElements?, slotElement? }` | `boolean` | Cleanly toggles between isolated fullscreen + native rotation (defaults to `'landscape'`) and embedded `slotElement` mode (`'auto'` rotation). Dispatches `miniapp_inline_fullscreen`. |
| `inlinePlayerStopEx()` *(JS helper)* | — | `boolean` | Tears down UI isolation CSS/observers, restores fullscreen & `'auto'` orientation, restores screen brightness if adjusted during playback, and stops ExoPlayer. |
| `inlinePlayerPlay()` | — | `boolean` | Starts or resumes playback (restarts from 0 if ended). |
| `inlinePlayerPause()` | — | `boolean` | Pauses playback. |
| `inlinePlayerSeek(ms)` | `ms: number` | `boolean` | Seeks to timestamp in milliseconds. |
| `inlinePlayerSetSpeed(speed)` | `speed: number` | `boolean` | Sets playback speed (`0.25` to `4.0`). |
| `inlinePlayerSetVolume(volume)` | `volume: number` | `boolean` | Sets audio volume (`0.0` to `1.0`). |
| `inlinePlayerSetMuted(muted)` | `muted: boolean` | `boolean` | Mutes or unmutes audio while remembering previous volume. |
| `inlinePlayerSetResizeMode(mode)` | `mode: 'fit'\|'zoom'\|'fill'\|'fixed_width'\|'fixed_height'` | `boolean` | Changes video aspect ratio / crop mode. |
| `inlinePlayerSetBounds(x, y, width, height)` | CSS px / dp numbers | `boolean` | Positions & resizes the underlay `PlayerView` via smooth translation + stage clipping. Pass `0, 0, 0, 0` for fullscreen. |
| `inlinePlayerSyncElement(elOrSelector)` *(JS helper)* | `Element \| string` | `boolean` | Reads `getBoundingClientRect()` of a DOM element and aligns the underlay video behind it. |
| `inlinePlayerSetSubtitle(subtitleUrl, language?)` | `subtitleUrl?`, `language?` | `boolean` | Idempotent subtitle switcher: clearing (`""`/`null`) or re-enabling the same URL toggles `TRACK_TYPE_TEXT` without stalling/re-preparing; a new URL hot-swaps mid-playback while preserving position. |
| `inlinePlayerGetTracks()` / `inlinePlayerGetTracksObj()` | — | `string` (JSON) / `object` | Returns `{ audio: [...], subtitles: [...] }` with `{ id, groupIndex, trackIndex, label, language, selected }`. |
| `inlinePlayerSelectTrack(trackType, groupIndex, trackIndex)` | `trackType: 'audio'\|'subtitle'`, `groupIndex`, `trackIndex` | `boolean` | Selects an audio/subtitle track. Pass `-1, -1` to disable subtitles or reset audio to Auto. |
| `inlinePlayerGetState()` / `inlinePlayerGetStateObj()` | — | `string` (JSON) / `object` | Instant state snapshot (`sessionId`, `active`, `isPlaying`, `state`, `positionMs`, `durationMs`, `bufferedPositionMs`, `speed`, `volume`, `muted`, `videoWidth`, `videoHeight`, `resizeMode`, `cacheKey`, `offlineMode`, `cachedBytes`). |
| `inlinePlayerBufferRange(optionsJson, callbackName?)` / `inlinePlayerBufferRangeAsync(options)` | `{ startMs?, startSec?, startMinute?, durationMinutes?, minutes?, durationSec?, durationMs?, sizeMb?, url?, cacheKey?, title?, totalDurationMs?, totalBytes?, headers? }` | `Promise<object>` | Pre-buffers an exact minute/MB window starting from `startMs` (defaults to current playback position) + 2 MB header/tail index into persistent disk cache, then stops cleanly. Emits live `prebuffer` events. |
| `inlinePlayerCancelBuffer()` | — | `boolean` | Cancels an active `inlinePlayerBufferRange` job while keeping already-buffered bytes on disk. |
| `inlinePlayerSetAudioPreset(preset)` | `'off'\|'voice'\|'cinema'\|'night'\|'bass'\|'stable'` | `boolean` | Applies universal Media3 PCM DSP preset (biquad EQ + optional compressor or bidirectional RMS Auto-Leveler `"stable"` / `"stable_volume"` / `"leveler"` / `"agc"` + soft-knee limiter) directly in ExoPlayer's audio pipeline. |
| `inlinePlayerSetAudioDsp(configJson)` | `{ enabled?, loudnessMb?, loudnessDb?, compressor?, autoLeveler?, targetRmsDb?, maxBoostDb?, maxCutDb?, gateThresholdDb?, bandGainsMb?, bands?: [{freqHz, gainMb\|gainDb, q?, type?: 'peaking'\|'lowshelf'\|'highshelf'\|'highpass'}] }` | `boolean` | Applies custom MiniApp-defined parametric biquad EQ bands (including `highpass`), loudness gain, peak compressor, and optional bidirectional RMS Auto-Leveler (AGC) directly in ExoPlayer's PCM pipeline. |
| `inlinePlayerStop()` | — | `boolean` | Stops and releases ExoPlayer, restores brightness if adjusted during playback, hides underlay, and restores opaque black WebView background (also auto-cleans UI isolation). |
| `videoCacheResolveKey(url)` | `url: string` | `string` | Computes deterministic cache key for any HTTP/TorrServer stream URL. |
| `videoCacheList(callbackName?)` / `videoCacheListAsync()` | — | `Promise<object>` | Lists all persistent offline cached videos (`{ ok, count, totalCachedBytes, totalCachedMb, items: [...] }`). |
| `videoCacheInfo(cacheKey, callbackName?)` / `videoCacheInfoAsync(cacheKey)` | `cacheKey: string` | `Promise<object>` | Returns cached bytes, MB, `canPlayOffline`, `url`, `title`, `durationMs`, and merged `ranges: [{ startMs, endMs }]`. |
| `videoCacheDelete(cacheKey, callbackName?)` / `videoCacheDeleteAsync(cacheKey)` | `cacheKey: string` | `Promise<object>` | Permanently deletes one video's offline cache from disk (`{ ok, cacheKey, freedBytes, freedMb }`). |
| `videoCacheClearAll(callbackName?)` / `videoCacheClearAllAsync()` | — | `Promise<object>` | Clears all persistent offline video caches (`{ ok, removedCount, freedBytes, freedMb }`). |

**Inline Player Events (dispatched every 300ms while foreground & playing/buffering; paused in background/screen-off & when idle, with native `MediaSessionCompat` `PlaybackStateCompat` synced directly from ExoPlayer):**
- Listen via `window.addEventListener('miniapp_inline_player', (e) => { ... })` or define `window.onInlinePlayerEvent = (detail) => { ... }` (latest snapshot also stored in `window.INLINE_PLAYER_STATE`, tagged with monotonic `sessionId` to guard rapid `stopEx()`/`startEx()` switches).
- `detail.type`: `'started' | 'buffering' | 'ready' | 'playing' | 'paused' | 'timeupdate' | 'ended' | 'tracks' | 'videoSize' | 'speed' | 'volume' | 'resize' | 'prebuffer' | 'offline_buffer_end' | 'error' | 'stopped'`.
- Fullscreen toggle event: `window.addEventListener('miniapp_inline_fullscreen', (e) => { /* e.detail.fullscreen */ })`.

```js
// 1. Listen for playback, tracks, pre-buffer progress & offline end-of-buffer events:
window.addEventListener("miniapp_inline_player", (e) => {
  const s = e.detail;
  if (s.type === "timeupdate") updateMyCustomSeekbar(s.positionMs, s.durationMs);
  else if (s.type === "tracks") renderMyCustomSubtitleMenu(s.tracks.subtitles, s.tracks.audio);
  else if (s.type === "prebuffer") updateBufferProgress(s.prebuffer.progress, s.prebuffer.cachedMinutes);
  else if (s.type === "offline_buffer_end") showToast("Reached end of offline buffered segment");
});

// 2. Start embedded in #video-slot with custom #player-ui ready for 1-tap fullscreen:
MiniApp.inlinePlayerStartEx(streamUrl, {
  title: "Movie Title",
  slotElement: "#video-slot",
  uiElement: "#my-custom-player-ui",
  resizeMode: "fit"
});

// 3. Toggle isolated Landscape Fullscreen (zero leaked page elements, zero black screen):
MiniApp.inlinePlayerSetFullscreen(true, "landscape");
MiniApp.inlinePlayerSetFullscreen(false, "auto");

// 4. Seek to Minute 30 and buffer exactly 20 minutes to disk (stops automatically, playable with Wi-Fi OFF!):
MiniApp.inlinePlayerSeek(30 * 60 * 1000);
const bufRes = await MiniApp.inlinePlayerBufferRangeAsync({
  startMinute: 30,
  durationMinutes: 20
});
// Later with Wi-Fi OFF (even if TorrServer is stopped), play straight from disk cache:
MiniApp.inlinePlayerStartEx("", {
  cacheKey: bufRes.cacheKey,
  offlineOnly: true,
  startPositionMs: 30 * 60 * 1000,
  uiElement: "#my-custom-player-ui",
  fullscreen: true,
  landscape: true
});

// 5. Inspect & delete offline cache ONLY when the user taps Delete:
const cached = await MiniApp.videoCacheListAsync();
await MiniApp.videoCacheDeleteAsync(bufRes.cacheKey);
MiniApp.inlinePlayerStopEx();
```

---

### 1C. TorrServer via Headless Plugin APK (Termux-Free Torrent Streaming & Offline Disk Cache)
As of **v1.1.0**, `libtorrserver.so` is unbundled from the main Runner APK and loaded from an external **Headless Plugin APK** (no Termux required) discovered via `com.omerkurdi.miniapprunner.PLUGIN` and pinned by signing certificate SHA-256 in **Settings → Headless Plugins**. Users can install the starter plugin from [`MiniApp-Runner-Plugin-Template`](https://github.com/OmerKurdi79/MiniApp-Runner-Plugin-Template/releases) or build their own `arm64-v8a` / `armeabi-v7a` plugin with GitHub Actions. Runs locally on `http://127.0.0.1:8090` with a faster `80`-peer default connection limit (`connectionsLimit`, bounded `5..250`) and streams directly into `inlinePlayerStartEx()` or `playVideoOptions()`. Supports persistent **Disk Cache** (`useDisk: true`, `removeCacheOnDrop: false`) stored in Android's Cache directory (`externalCacheDir/torrserver/cache`, so Android "Clear Cache" and the Runner Storage Console can reclaim it safely without wiping MiniApp user data), **parallel pre-warming** via `"torrServer": true` in `miniapp.json`, **per-MiniApp hash ownership tracking** (auto-cleaned on MiniApp deletion), and **2-minute idle auto-shutdown** after all client MiniApps close. Also detects an already-running external TorrServer on `127.0.0.1:<port>` (`source: "external"`).

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `isTorrServerAvailable()` | — | `boolean` | Checks if a `torrserver` Headless Plugin APK with a valid `libtorrserver.so` binary is installed. |
| `torrServerGetBaseUrl()` | — | `string` | Returns active base URL (default `"http://127.0.0.1:8090"`). |
| `torrServerGetStreamUrl(magnetOrHash, fileIndex, fileName?)` | `string`, `number`, `string?` | `string` | Builds a direct HTTP stream URL (`.../stream/<name>?link=...&index=...&play`) ready for ExoPlayer. |
| `torrServerStart(optionsJson?, callbackName?)` / `torrServerStartAsync(options?)` | `{ port?, cacheSizeMb?, useDisk?, removeCacheOnDrop?, readerReadAHead?, preloadCache?, savePath?, connectionsLimit? }` | `Promise<object>` | Starts the approved `torrserver` Plugin APK (or reuses a running instance), waits for `/echo`, applies buffer/disk settings, and resolves to `{ ok, running, port, url, version, source, pluginPackage?, pluginCertSha256?, binaryPath?, trustStatus?, cacheDir, error?, errorCode? }`. Common `errorCode` values: `plugin_not_installed`, `plugin_binary_missing`, `plugin_approval_required`, `plugin_signature_changed`, `start_timeout`, `launch_failed`. |
| `torrServerConfigure(settingsJson, callbackName?)` / `torrServerConfigureAsync(settings)` | settings object | `Promise<object>` | Dynamically updates TorrServer `BTSets` (`cacheSizeMb`, `useDisk`, `removeCacheOnDrop`, `readerReadAHead`, `preloadCache`, `savePath`, `connectionsLimit`). |
| `torrServerStatus(callbackName?)` / `torrServerStatusAsync()` | — | `Promise<object>` | Returns `{ available, running, port, url, version, source, pluginPackage?, pluginCertSha256?, binaryPath?, trustStatus?, errorCode?, cacheDir, cacheBytes, cacheFiles }`. All `torrServer*` calls are gated by the per-MiniApp **`Plugins`** permission (`BridgePermissionGroup.PLUGINS` / `"plugins"`) in addition to Runner-level SHA-256 certificate pinning. |
| `torrServerClearCache(hash?, callbackName?)` / `torrServerClearCacheAsync(hash?)` | optional torrent `hash` (omit or `""` to clear all) | `Promise<object>` | Removes one torrent or wipes all torrents & persistent disk cache files (`{ ok, freedBytes, remainingCacheBytes, remainingCacheFiles }`). |
| `torrServerStop()` | — | `boolean` | Gracefully shuts down the running TorrServer plugin process (preserves disk cache if `removeCacheOnDrop: false`). |

```js
// 1. Start TorrServer Headless Plugin with persistent offline Disk Cache (e.g., 512 MB buffer, never auto-deleted)
const srv = await MiniApp.torrServerStartAsync({
  cacheSizeMb: 512,
  useDisk: true,
  removeCacheOnDrop: false,
  readerReadAHead: 95,
  preloadCache: 50
});
if (!srv.ok) {
  // Handle missing or unapproved plugin cleanly (srv.errorCode: "plugin_not_installed" | "plugin_approval_required" | ...)
  console.warn(srv.errorCode, srv.error);
}

// 2. Add magnet via TorrServer HTTP API (using CORS-free fetchAsync) to inspect files & hash
const addRes = await MiniApp.fetchAsync(srv.url + "/torrents", {
  method: "POST",
  headers: { "Content-Type": "application/json" },
  body: JSON.stringify({ action: "add", link: magnetUri, save_to_db: true })
});
const info = JSON.parse(addRes.text);

// 3. Stream directly into Inline ExoPlayer (with NextLib FFmpeg audio support)
const streamUrl = MiniApp.torrServerGetStreamUrl(info.hash, 1, "movie.mkv");
MiniApp.inlinePlayerStartEx(streamUrl, { resizeMode: "fit" });

// 4. Delete cached torrent data only when user chooses to free space
await MiniApp.torrServerClearCacheAsync(info.hash); // or pass "" to clear all
```

---

### 2. Native Android DownloadManager
Enqueues background system downloads saved to Android `Downloads` with live system notification progress. Automatically attaches WebView cookies for the URL if no `Cookie` header is explicitly provided.

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `downloadFile(url)` | `url: string` | `string` (JSON) | Starts background download with auto-detected filename. Returns `{ ok, downloadId, fileName, directory, error? }`. |
| `downloadFile(url, fileName)` | `url`, `fileName?` | `string` (JSON) | Starts download with custom filename. |
| `downloadFile(url, fileName, headersJson)` | `url`, `fileName?`, `headersJson?` | `string` (JSON) | Starts download with custom HTTP headers JSON string. |
| `downloadFileEx(url, fileName, headers)` *(JS helper)* | `url`, `fileName?`, `headers?: object\|string` | `object` | Same as `downloadFile`, accepts a JS headers object and returns a parsed JS object. |
| `getDownloadStatus(downloadId)` | `downloadId: number` | `string` (JSON) | Queries DownloadManager status (`pending`/`running`/`paused`/`successful`/`failed`, `progress`, `bytesDownloaded`, `totalBytes`, `localUri`, `title`, `reason`). |
| `getDownloadStatusObj(downloadId)` *(JS helper)* | `downloadId: number` | `object` | Parsed JS object version of `getDownloadStatus`. |
| `cancelDownload(downloadId)` | `downloadId: number` | `boolean` | Cancels and removes the download from Android DownloadManager. |
| `startResumableDownload(url, fileName?, headersJson?)` | `url`, `fileName?`, `headersJson?` | `string` (JSON) | Opt-in headless HTTP `Range`/`If-Range` download saved via `MediaStore` to `Downloads` with notification Pause/Resume/Cancel controls (`DownloadManager` remains default). |
| `pauseDownload(id)` / `resumeDownload(id)` / `cancelResumableDownload(id)` | `id: string` | `boolean` | Pauses, resumes, or cancels a resumable download by ID. |
| `getResumableDownloadStatus(id)` / `listResumableDownloads()` | `id?` | `string` (JSON) | Reads status or lists resumable downloads (`pending`/`downloading`/`paused`/`completed`/`failed`/`cancelled`, `downloadedBytes`, `totalBytes`, `progress`, `localUri`). |

```js
const dl = MiniApp.downloadFileEx("https://example.com/video.mp4", "video.mp4", {
  Referer: "https://example.com/"
});
if (dl.ok) {
  const status = MiniApp.getDownloadStatusObj(dl.downloadId);
  console.log(status.status, status.progress + "%");
}
```

---

### 3. CORS-Free HTTP Fetch (OkHttp)

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `fetchNative(url, optionsJson, callbackName)` | `url`, `optionsJson?`, `callbackName?` | `void` | Callback-based OkHttp request bypassing CORS. Options: `{ method, headers, body, timeoutMs }`. |
| `fetchAsync(url, options)` *(JS helper)* | `url: string`, `options?: object` | `Promise<object>` | Promise wrapper resolving to `{ ok, status, statusText, url, headers, text, truncated?, error? }` (16 MB body cap). |

```js
const res = await MiniApp.fetchAsync("https://api.example.com/data", {
  method: "POST",
  headers: { "Content-Type": "application/json", "User-Agent": "CustomAgent" },
  body: JSON.stringify({ q: "test" }),
  timeoutMs: 15000
});
if (res.ok) console.log(JSON.parse(res.text));
```

---

### 4. Termux & Shizuku Shell Execution

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `isTermuxInstalled()` | — | `boolean` | Checks if `com.termux` is installed. |
| `isTermuxPermissionGranted()` | — | `boolean` | Checks `com.termux.permission.RUN_COMMAND`. |
| `isTermuxReady()` | — | `boolean` | Returns `true` if Termux is installed and permitted. |
| `runTermux(command)` | `command: string` | `string` | Runs a silent Termux command (fire-and-forget or returns execution token). |
| `runTermux(command, secondArg)` | `command`, `argsOrCallback?` | `string` | Second arg can be args or callback name. |
| `runTermux(command, argsJsonOrString, callbackName)` | `command`, `args?`, `callbackName?` | `string` | Runs command with args (JSON array or string) and dispatches result JSON to `callbackName`. |
| `runTermuxAdvanced(executable, argsJson, workDir, background, callbackName)` | 5 args | `string` | Runs explicit executable with working directory and callback. |
| `runTermuxAsync(cmd, args)` *(JS helper)* | `cmd: string`, `args?: string\|string[]` | `Promise<object>` | Always resolves to a parsed object `{ success, commandId, exitCode, errCode, stdout, stderr, error? }` (`dispatchToJs` parses JSON automatically). |
| `termuxDaemonStatus()` | — | `string` (JSON) | Returns `{ running, connected, host: "127.0.0.1", port, lastError, activeJobs, connectionCount, lastSeq, lastActivityMs, keepAliveActive }` (never exposes session token). Requires `TERMUX` permission + local origin. |
| `termuxDaemonStart()` | — | `string` (JSON) | Binds ephemeral IPv4 `127.0.0.1:0` with a fresh CSPRNG 256-bit hex session token (constant-time fail-closed auth; reuses the active listener across temporary disconnects so a live daemon can reconnect), silently launches `~/.miniapp_runner_daemon.py` via `TermuxBridge.executeSilent` (args redacted in logs), and returns status JSON. |
| `termuxDaemonStop()` | — | `string` (JSON) | Closes active daemon connection and loopback listener, releases foreground keep-alive priority, and returns status JSON. |
| `termuxDaemonSend(jsonString)` | `jsonString: string` | `string` (JSON) | Sends a single-line JSON command (max 256 KB) to the authenticated Termux daemon; incoming daemon lines dispatch to JS as `CustomEvent('termux_daemon_event', { detail })`. Internal `{"type":"ping","ts":...,"activeJobs":...}` keep-alive heartbeats refresh `MiniAppKeepAliveService` (auto-released after ~45 s idle or via `"Stop All"`) without spamming WebView listeners. |
| `isShizukuAvailable()` | — | `boolean` | Checks if Shizuku binder is active. |
| `isShizukuPermissionGranted()` | — | `boolean` | Checks Shizuku permission state. |
| `requestShizukuPermission(callbackName)` | `callbackName?: string` | `void` | Prompts user for Shizuku permission; returns `{ granted, requestCode }`. |
| `runShizuku(command, callbackName)` | `command`, `callbackName?` | `void` | Executes elevated shell command via Shizuku (default 60s timeout). |
| `runShizuku(command, timeoutMs, callbackName)` | `command`, `timeoutMs: number`, `callbackName?` | `void` | Same as above with configurable timeout (clamped to `1s–300s`). |
| `runShizukuAsync(cmd, timeoutMs)` *(JS helper)* | `cmd: string`, `timeoutMs?: number` | `Promise<object>` | Always resolves to `{ success, exitCode, stdout, stderr, timedOut, truncated, durationMs, error? }` (`dispatchToJs` parses JSON automatically). |
| `runShizukuFiltered(command, regex, tailLines, timeoutMs, callbackName)` | 5 args | `void` | Streams stdout line-by-line in Kotlin (Java regex substring match; empty `regex` keeps all lines) into a bounded tail ring buffer (max 20,000 lines / 2 MB) without shell `grep`. |
| `runShizukuFilteredAsync(cmd, regex, tailLines, timeoutMs)` *(JS helper)* | `cmd`, `regex?: string\|RegExp`, `tailLines?: number`, `timeoutMs?: number` | `Promise<object>` | Resolves to `{ success, exitCode, stdout, stderr, timedOut, truncated, durationMs, matchedLines, totalLines, error? }`. Defaults: `tailLines = 5000`, `timeoutMs = 60000`. |

```js
const out = await MiniApp.runTermuxAsync("yt-dlp", ["--version"]);
const sh = await MiniApp.runShizukuAsync("pm list packages -3", 30000);
const log = await MiniApp.runShizukuFilteredAsync("dumpsys batterystats --history", "screen|wake_lock", 2000, 90000);
```

---

### 5. Scoped Persistent Storage & Paths

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `getAppDir()` / `getDataDir()` | — | `string` | Returns current MiniApp folder path / private data directory path. |
| `storageGet(key)` | `key: string` | `string` | Reads scoped persistent value for this MiniApp. |
| `storageSet(key, value)` | `key`, `value` | `boolean` | Writes scoped persistent key-value pair. |
| `storageRemove(key)` | `key: string` | `boolean` | Removes a single key. |
| `storageClear()` | — | `boolean` | Clears all scoped storage keys for this MiniApp. |
| `storageGetAll()` | — | `string` (JSON) | Returns all key-value pairs as a JSON object string. |
| `getAppStorageInfo()` | — | `string` (JSON) | Returns storage footprint & metadata for current MiniApp. |

*(Internal sync hooks `__storageLoadAll`, `__storageSet`, `__storageRemove`, `__storageClear`, `__idbRegister`, `__idbUnregister`, `__idbReportSize`, `__idbAckDeletes` are managed automatically by the storage shim.)*

**Runner Storage Console & Automatic Cleanup:**
- Deleting a MiniApp from the launcher automatically cleans up its `Data/<folder>` directory, scoped KV & IndexedDB (`file:///` + `https://miniapp.local/`), owned ExoPlayer offline video caches, and owned TorrServer torrent hashes.
- The in-app **Storage Console** displays per-app storage, **Offline Video Cache** (expandable per-video delete + Clear All), **TorrServer Cache** (live `RUNNING`/`IDLE` status, Clear Cache, Stop & Wipe), and **Orphaned `Data/` Folders** with 1-tap cleanup.

---

### 6. Native Filesystem & External File Intents

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `readFile(filePath)` | `filePath: string` | `string` | Reads UTF-8 file text. |
| `writeFile(filePath, content)` | `filePath`, `content` | `boolean` | Writes UTF-8 content to file (creates parent dirs). |
| `readFileBase64(filePath)` | `filePath: string` | `string` | Reads binary file bytes as single-line Base64 (`NO_WRAP`, 32 MB safety cap; returns `""` if missing/too large). |
| `writeFileBase64(filePath, base64Data)` | `filePath`, `base64Data` | `boolean` | Decodes Base64 (accepts optional `data:...;base64,` prefix) and writes raw bytes directly (creates parent dirs & triggers MediaScanner for media files). |
| `fileExists(filePath)` | `filePath: string` | `boolean` | Checks if path exists. |
| `listFiles(dirPath)` | `dirPath: string` | `string` (JSON) | Lists file names in directory. |
| `listDirectory(dirPath, optionsJson?)` | `dirPath`, `optionsJson?` | `string` (JSON) | Detailed directory listing with metadata/sorting/filtering. |
| `getFileInfo(filePath)` | `filePath: string` | `string` (JSON) | Returns file size, timestamps, type, permissions. |
| `getStorageStats(path?)` | `path?: string` | `string` (JSON) | Disk total/free/available space stats. |
| `mkdir(dirPath)` | `dirPath: string` | `boolean` | Creates directory recursively. |
| `deleteFile(filePath)` / `deleteRecursive(filePath)` | `filePath: string` | `boolean` | Deletes a file or recursively deletes a folder. |
| `renameFile(srcPath, destPathOrNewName)` | `srcPath`, `dest` | `boolean` | Renames file/folder. |
| `moveFile(srcPath, destPath)` / `copyFile(srcPath, destPath)` | `srcPath`, `destPath` | `boolean` | Moves or copies file/folder. |
| `scanMediaFile(filePath)` | `filePath: string` | `boolean` | Triggers Android MediaScanner so file appears in gallery/MediaStore. |
| `openFile(filePath, mimeType?, optionsJson?)` | `filePath`, `mimeType?`, `optionsJson?` | `boolean` | Opens local file in an external Android app via `FileProvider`. Optional `optionsJson`: `{ packageName?, showChooser?, chooserTitle? }` (falls back to chooser if target package cannot handle the file). |
| `shareFile(filePath, mimeType?, title?)` | `filePath`, `mimeType?`, `title?` | `boolean` | Opens Android Share Sheet for a single local file. |
| `shareFiles(pathsJson, mimeType?, title?)` | `pathsJson` (JSON array), `mimeType?`, `title?` | `boolean` | Shares multiple local files via `ACTION_SEND_MULTIPLE`. |
| `fileOpNative(opName, argsJson, callbackName)` | `opName`, `argsJson?`, `callbackName?` | `void` | Offloads filesystem operations to `Dispatchers.IO`. |

**Async Promise Helpers (`MiniAppWebScripts`):**
- `listDirectoryAsync(dirPath, options)`
- `getStorageStatsAsync(path)`
- `getFileInfoAsync(path)`
- `mkdirAsync(dirPath)`
- `deleteFileAsync(path, recursive)`
- `deleteRecursiveAsync(path)`
- `renameFileAsync(srcPath, destPathOrName)`
- `moveFileAsync(srcPath, destPath)`
- `copyFileAsync(srcPath, destPath)`

---

### 7. Native MediaStore & Thumbnails

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `queryMedia(optionsJson?)` / `queryMedia(type, limit, offset)` | options JSON or `(type, limit, offset)` | `string` (JSON) | Queries device images/videos/audio from Android MediaStore. |
| `queryMediaNative(optionsJson, callbackName)` / `queryMediaAsync(optionsOrType, limit?, offset?)` | options/type | `Promise<object>` | Async MediaStore query. |
| `getMediaFolders(type?)` / `getMediaFoldersNative(type?, callbackName)` / `getMediaFoldersAsync(type?)` | `type?: 'all'\|'image'\|'video'\|'audio'` | `string` / `void` / `Promise` | Lists media buckets/folders with item counts. |
| `getMediaStoreVersion(type?)` / `getMediaStoreVersionNative(type?, callbackName)` / `getMediaStoreVersionAsync(type?)` | `type?` | `string` / `void` / `Promise` | Returns change-detection version fingerprint for caching. |
| `getThumbnailUrl(pathOrUri, size?, mediaType?, dateModifiedMs?)` | `pathOrUri`, `size?`, `mediaType?`, `dateModifiedMs?` | `string` | Local WebView-loadable thumbnail URL. |
| `getMediaStreamUrl(pathOrUri)` | `pathOrUri: string` | `string` | Local WebView-streamable URL for device media. |
| `getThumbnailBase64(pathOrUri, size?)` | `pathOrUri`, `size?` | `string` | Synchronous base64 thumbnail. |
| `getThumbnailNative(pathOrUri, size, mediaType, callbackName)` / `getThumbnailAsync(pathOrUri, size?, mediaType?)` | `pathOrUri`, `size?`, `mediaType?` | `Promise<object>` | Async thumbnail generator. |
| `clearThumbnailCache()` | — | `boolean` | Clears cached thumbnails on disk. |
| `getInstalledApps(optionsJson?, callbackName)` / `getInstalledAppsAsync(options?)` | `{ includeSystem?: boolean, includeDisabled?: boolean, iconSize?: number }` | `void` / `Promise<Array>` | *(Requires `Installed Apps` permission; `QUERY_ALL_PACKAGES`)* Off-main-thread `PackageManager` listing returning `{ packageName, label, isSystem, enabled, versionName, apkSizeBytes, lastUpdateTime, iconUrl }`. `apkSizeBytes` reads `sourceDir` + `splitSourceDirs` only. |
| `getAppIconUrl(packageName, sizePx?)` | `string`, `32..256` (default `128`) | `string` | *(Requires `Installed Apps` permission)* Zero-copy cached PNG icon URL (`https://miniapp.local/__appicon__?pkg=...&size=...&m=...`) backed by in-memory LRU + bounded disk cache. Returns HTTP `404` if missing. |
| `openApp(packageName)` / `openAppSettings(packageName)` | `packageName: string` | `boolean` | *(Requires `Installed Apps` permission)* Launches an installed app or its Android App Info settings screen using standard Intents (adds `FLAG_ACTIVITY_NEW_TASK` on non-Activity contexts). |

---

### 8. Notifications, MediaSession, KeepAlive & Headless Actions

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `showNotification(title, message)` / `showNotification(id, title, message)` | `id?`, `title`, `message` | `boolean` | Shows standard Android notification. |
| `showProgressNotification(id, title, message, currentProgress, maxProgress)` | 5 args | `boolean` | Shows/updates progress bar notification. |
| `showRichNotification(configJson)` | `configJson: string` | `boolean` | Rich notification with custom canvas/image (`decorated: false` for edge-to-edge cards, up to `1024×512`), live OS `chronometerTargetMs`/`chronometerCountDown`, `progress`/`progressMax`/`progressIndeterminate`, `groupKey`, `timeoutMs`, `lowPriority`, `hideAutoLargeIcon`, accent color, actions, inline quick reply, ongoing/silent flags. |
| `showRichNotificationFromCanvas(canvasOrSelector, options)` *(JS helper)* | element/selector, options | `boolean` | Converts `<canvas>` to PNG and calls `showRichNotification`. |
| `scheduleNotification(configJson)` | `configJson: string` | `boolean` | Schedules future or recurring notification (or `mode: "headless"` + `triggerActionId` background refresh with `goAsync()`) via `AlarmManager` (persists across reboots). |
| `cancelScheduledNotification(id)` | `id: number` | `boolean` | Cancels a scheduled notification by ID. |
| `getScheduledNotifications()` | — | `string` (JSON) | Lists all active scheduled notifications. |
| `scheduleAlarm(configJson)` / `cancelAlarm(id)` | `configJson` / `id: number` | `boolean` | Schedules/cancels a lockscreen-wake alarm via `setAlarmClock()` + `setFullScreenIntent` directly to the MiniApp's `WebAppActivity` (no hardcoded alarm UI). Supports `audioPath` (headless `AlarmRingService` on `USAGE_ALARM`), `loop`, `vibrate`, `maxDurationMs`, `fullScreen`, `wakeScreen`. |
| `stopActiveAlarm()` / `isAlarmRinging()` | — | `boolean` | Stops or checks headless `AlarmRingService` `USAGE_ALARM` playback. |
| `canUseFullScreenIntent()` / `openFullScreenIntentSettings()` | — | `boolean` | Checks/opens Android 14+ full-screen intent permission settings. |
| `canScheduleExactAlarms()` / `openExactAlarmSettings()` | — | `boolean` | Checks/opens Android 12+ exact alarm permission settings. |
| `dismissNotification(id)` / `dismissNotification(tag, id)` / `dismissAllNotifications()` | `tag?`, `id?` | `boolean` | Dismisses one or all notifications. |
| `updateMediaSession(configJson)` / `clearMediaSession()` | `configJson` | `boolean` | Updates or stops native lockscreen `MediaSessionCompat` controls. |
| `setKeepAlive(enabled)` / `isKeepAliveEnabled()` | `enabled: boolean` | `boolean` | Toggles foreground keep-alive service for backgrounded MiniApps. |
| `isHeadless()` | — | `boolean` | Returns `true` if running in `HeadlessMiniAppRunner`. |
| `getPendingAction()` / `clearPendingAction()` | — | `string` / `void` | Reads/clears pending notification button, reply, or widget hotspot payload. |
| `finishHeadlessAction()` | — | `void` | Signals headless runner that background JS task is finished. |

---

### 9. Home Screen Widgets & Shortcuts

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `createShortcut(name?, appPath?, iconPath?)` | optional strings | `boolean` | Pins a Home Screen shortcut launching this (or target) MiniApp with optional custom icon. |
| `updateWidget(jsonOrText)` / `updateWidget(title, line1, line2, imagePath, targetApp)` | config JSON, base64 canvas, draw array, or 5 strings | `boolean` | Updates Home Screen widget(s). JSON supports `slot` (`"wide"`/`"strip"`/`"compact"`), `widgetId`, atomic `canvasData` + `stripCanvasData` + `compactCanvasData`, up to 12 `hotspots` (per slot, including `mode: "intent"` / `"url"` with `intent`/`url` URI launched directly via hardened `PendingIntent.getActivity`), zero-battery OS `liveOverlays` (`TextClock`/`Chronometer` with auto-fit & `tnum`, LTR-locked to drawn card bounds), `cornerRadiusDp`, `canvasScaleMode` (`auto`/`fit`/`cover`/`fill`), `refreshIntervalMs`, `refreshActionId`, `refreshOnResize`, and `nativeOnlyRefresh` (`{{battery}}`, `{{ramPct}}`, `{{volumePct}}`, `{{time}}`, etc.). |
| `renderWidgetCanvas(base64OrPathOrJson)` / `updateWidgetCanvas(base64OrPathOrJson, targetApp?)` | dataURL/path/JSON, `targetApp?` | `boolean` | Paints an HTML5 `<canvas>` PNG directly onto the full-bleed widget. |
| `updateWidgetCanvasForSlot(base64OrPath, targetApp?, slot?)` | dataURL/path, `targetApp?`, `"default"\|"strip"\|"compact"\|"widget_<id>"` | `boolean` | Updates a specific widget slot (`canvas.png`, `canvas_strip.png`, `canvas_compact.png`, or per-widget-ID PNG). |
| `captureCanvasToWidget(canvasOrSelector, targetApp?)` *(JS helper)* | element/selector, `targetApp?` | `boolean` | Captures `<canvas>` and calls `updateWidgetCanvas`. |
| `drawWidget(elementsJsonArray)` | JSON array string | `boolean` | Declarative JSON canvas painter (`rect`, `dial`, `chart`, `progressBar`, `text`, `badge`, `image`, `line`) with native `{{token}}` resolution. |
| `getWidgetConfig()` / `hasWidget()` | — | `string` / `boolean` | Reads current widget JSON config or checks if `widget.json` exists. |
| `getPinnedWidgets()` | — | `string` (JSON) | Lists pinned widgets for the current MiniApp with `widgetId`, `slot` (`"wide"`/`"strip"`/`"compact"`), `widthDp`/`heightDp`, `maxWidthDp`/`maxHeightDp`, and `actualSizes`. |
| `setWidgetAutoRefresh(intervalMs)` | `intervalMs: number` (`0` disables, min `60000`) | `boolean` | Schedules battery-safe inexact `AlarmManager` refreshes (skipped when screen is off, auto-cancelled when 0 pinned widgets remain, pure-Kotlin fast path for `nativeOnlyRefresh` / `{{token}}` configs). |
| `pinWidget(configJsonOrAppName?, isCompact?)` | optional config/app, `isCompact?: boolean` | `boolean` | Prompts launcher to pin wide (4x2) or compact (1x1/2x2) widget. |
| `pinWidgetSlot(configJsonOrAppName?, slot?)` | optional config/app, `"wide"\|"strip"\|"compact"` | `boolean` | Prompts launcher to pin a specific widget form factor (4x2 card, 4x1 single-row strip, or 2x2 square). |

#### Quick Guide: Custom Widgets & Live Notifications

Build interactive home screen widgets and live notifications using plain HTML/JS/CSS — no Gradle or APK rebuild needed.

**1. Interactive Multi-Slot Widget (Zero Idle WebView)**
```javascript
const bridge = window.Android || window.MiniApp;

// Push crisp PNGs for 4x2 ("wide"), 4x1 ("strip"), and 2x2 ("compact") atomically
bridge.updateWidget(JSON.stringify({
  title: "My Widget",
  fullBleed: true,
  cornerRadiusDp: 24,
  canvasScaleMode: "auto", // fits centered when aspect differs >6% (no stretch/crop)
  canvasData: wideCanvas.toDataURL("image/png"),       // e.g. 1080x506
  stripCanvasData: stripCanvas.toDataURL("image/png"), // e.g. 1200x302
  compactCanvasData: cubeCanvas.toDataURL("image/png"),// e.g. 640x640
  stripHotspots: [
    { id: "dec", label: "−", unit: "percent", x: 0, y: 0, w: 30, h: 100, mode: "headless" },
    { id: "inc", label: "+", unit: "percent", x: 70, y: 0, w: 30, h: 100, mode: "headless" }
  ],
  // Optional zero-battery OS-ticking clock/countdown overlays (up to 2 TextClock + 1 Chronometer)
  stripLiveOverlays: [
    { type: "clock", x: 35, y: 20, w: 30, h: 30, color: "#FFFFFF", sizeSp: 20, format24: "HH:mm" }
  ]
}));

// Pin a specific form factor: "wide" (4x2), "strip" (4x1), or "compact" (2x2)
bridge.pinWidgetSlot("", "strip");
```

**2. Silent Headless Button Handler (One-Shot Guard)**
```javascript
let headlessDone = false;
function onAction(action) {
  if (!action?.actionId) return;
  if (window.IS_HEADLESS) {
    if (headlessDone) return;
    headlessDone = true;
    try {
      // Update state & call bridge.updateWidget(...)
    } finally {
      bridge?.finishHeadlessAction?.();
    }
  }
}
window.onMiniAppAction = onAction;
window.addEventListener("miniapp_action", (e) => onAction(e.detail));
```

**3. Live Notification & Scheduled Alarm**
```javascript
bridge.showRichNotification(JSON.stringify({
  id: 9001, tag: "focus",
  title: "Focus Session",
  body: "Live countdown runs natively at 0% WebView CPU",
  silent: true, ongoing: true, onlyAlertOnce: true,
  chronometerTargetMs: Date.now() + 15 * 60 * 1000,
  chronometerCountDown: true,
  // Optional: progress / progressMax, decorated: false (full-bleed card), canvasData / expandedCanvasData
  actions: [
    { id: "note", label: "Reply", replyPlaceholder: "Add a note…", mode: "headless" },
    { id: "stop", label: "Stop", mode: "headless", dismissOnAction: true }
  ]
}));

// Fires even when closed & survives reboots (use mode: "headless" + triggerActionId for silent refreshes)
bridge.scheduleNotification(JSON.stringify({
  id: 9002, delayMs: 60000, title: "Reminder", body: "Alarm fired!"
}));
```

**Practical Tips**
- Flat matte high-contrast colors, bold typography, and thick strokes stay sharpest when rendered as PNG bitmaps (avoid tiny text or soft glow halos).
- Use `y: 0, h: 100` full-height button columns for maximum tap reliability across launchers.
- Use `bridge.getPinnedWidgets()` to inspect active widget slots/sizes and `bridge.setWidgetAutoRefresh(intervalMs)` (min `60000`, `0` disables) for screen-on-only refreshes.
- In `IS_HEADLESS` mode, guard against duplicate `onMiniAppAction` + `miniapp_action` calls with a one-shot boolean so slow software canvas renders never trigger the same action twice.

---

### 10. Multi-Tab Browser Slot & Media Sniffer

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `browserSetViewport(topDp, bottomDp, visible)` | `number`, `number`, `boolean` | `boolean` | Positions/toggles the native multi-tab browser viewport overlay. |
| `browserCreateTab(url?, optionsJson?)` | `url?`, `optionsJson?` | `string` | Creates a browser tab and returns its `tabId`. |
| `browserSwitchTab(tabId)` / `browserCloseTab(tabId)` / `browserCloseAllTabs()` | `tabId` | `boolean` | Switches or closes browser tabs. |
| `browserGetTabs()` | — | `string` (JSON) | Returns JSON list of open tabs and states. |
| `browserNavigate(url, headersJson?, tabId?)` | `url`, `headersJson?`, `tabId?` | `boolean` | Navigates tab to URL with optional headers. |
| `browserGoBack(tabId?)` / `browserGoForward(tabId?)` / `browserReloadOrStop(tabId?)` | `tabId?` | `boolean` | Standard tab navigation controls. |
| `browserSetUserAgent(uaString?, tabId?)` / `browserSetTextZoom(percent)` | `ua?`, `tabId?` / `percent` | `boolean` | Customizes tab User-Agent or text zoom. |
| `browserFindInPage(query)` / `browserFindNext(forward)` / `browserClearFind()` | `query` / `forward` | `boolean` | In-page text search controls. |
| `browserClearSiteData()` / `browserClearCache()` / `browserClearCookies()` | — | `boolean` | Clears browser site storage, cache, or cookies. |
| `browserSetSnifferEnabled(enabled)` | `enabled: boolean` | `boolean` | Enables/disables media request sniffing. |
| `browserSetAdBlockEnabled(enabled)` | `enabled: boolean` | `boolean` | Enables/disables native O(1) domain, rotating popunder path (`/r<hex>/<zone>`, `/api/rt`), and redirect blocking (direct media streams are never blocked). |
| `browserSetPopupBlockEnabled(enabled)` | `enabled: boolean` | `boolean` | Enables/disables smart 1DM+-style popup blocking (allows real user-tapped clean `<a target="_blank">` links with a 4s bounce-back guard; blocks script/overlay hijacks). |
| `browserSetAdBlockConfig(configJson)` / `browserSetAdBlockConfigEx(config)` | `{ adBlockEnabled?, popupBlockEnabled?, strictAllPopups?, allowlistHosts?, popupAllowlistHosts?, customBlockHosts?, customAllowHosts?, customBlockPatterns? }` | `boolean` | Updates runtime ad/popup blocker settings, 1-tap per-site allowlists, and custom block/allow domains or URL patterns. |
| `browserSetAdBlockFilterFiles(pathsJson)` / `browserSetAdBlockFilterFilesEx(paths)` | JSON array or string[] of local file paths | `boolean` | Loads extra hosts/Adblock (`\|\|domain^`) filter files asynchronously on `Dispatchers.IO` into the O(1) HashSet. |
| `browserUpdateAdBlockLists(urlsJson, callbackName)` / `browserUpdateAdBlockListsAsync(urls, callbackName?)` | JSON array or string[] of filter list URLs (StevenBlack, HaGeZi, OISD, AdGuard DNS, etc.) | `Promise<{ ok, hostCount, filesUpdated, failedUrls? }>` | Downloads & persists remote hosts/Adblock lists in `filesDir/adblock_lists/`, auto-loaded on future launches. |
| `browserSetUserscripts(scriptsJson)` | `scriptsJson?: string` | `boolean` | Injects custom userscripts into browser tabs. |
| `browserEvalJs(code, tabId?, callbackName?)` / `browserEvalJsAsync(code, tabId?)` | `code`, `tabId?` | `void` / `Promise` | Evaluates JS inside a browser tab and returns result. |
| `getSniffedMedia()` / `clearSniffedMedia()` | — | `string` (JSON) / `boolean` | Reads or clears captured video/audio/file stream URLs. |
| `getCookies(url)` | `url: string` | `string` | Reads Android `CookieManager` cookie header string for `url`. |

**Browser & Sniffer Window Events:**
- `miniapp_sniffed_media` / `window.onSniffedMedia(item)` (`window.LAST_SNIFFED_MEDIA`)
- `miniapp_download_requested` / `window.onDownloadRequested(item)` (`window.LAST_DOWNLOAD_REQUEST`)
- `miniapp_browser_state` / `window.onBrowserStateChanged(state)` (`window.BROWSER_STATE` — includes `adBlockEnabled`, `popupBlockEnabled`, `strictAllPopups`, `adBlockHostCount`, `blockedAdsCount`, `blockedPopupsCount`, `totalBlockedAdsCount`, `siteAllowlisted`, `popupAllowlisted`, and per-tab `blockedAdsCount`)
- `miniapp_popup_blocked` / `window.onPopupBlocked(info)` (`window.LAST_POPUP_BLOCKED` — `{ tabId, pageUrl, targetUrl, isUserGesture, reason: 'popup'|'redirect'|'popup_bounce', blockedPopupsCount, blockedAdsCount }`)

---

### 11. System, PiP, Share Sheet & UI Utilities

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `showToast(message)` | `message: string` | `void` | Shows native Android Toast. |
| `vibrate(durationMs)` | `durationMs: number` | `void` | Triggers haptic vibration. |
| `shareText(text, title?)` | `text`, `title?` | `void` | Opens Android Share Sheet for plain text. |
| `openExternalUrl(url, optionsJson?)` | `url: string`, `optionsJson?` | `boolean` | Launches external app/browser for `url` or hardened `intent:` URI via `ExternalIntentHelper` (blocks `file://`, `javascript:`, `data:`, `blob:`; clears `component`/`selector`/`clipData` and URI grant flags; keeps `CATEGORY_BROWSABLE` except narrow AlarmClock and `android.settings.*` actions with no data). Optional `optionsJson`: `{ packageName?, showChooser?, chooserTitle? }`. |
| `copyToClipboard(text)` / `writeClipboard(text)` | `text: string` | `boolean` | Writes text to system clipboard. |
| `getClipboardText()` / `readClipboard()` | — | `string` | Reads current system clipboard text. |
| `getSharedText()` / `getSharedSubject()` / `getSharedPayload()` / `clearSharedText()` | — | `string` / `void` | Reads or clears text shared into this MiniApp from Android Share Sheet. |
| `getDeviceInfo()` | — | `string` (JSON) | Returns device model, Android SDK, screen metrics, etc. |
| `getMemoryInfo()` | — | `string` (JSON) | Returns native RAM metrics from `ActivityManager.MemoryInfo` (no Shizuku needed): `{ totalBytes, availBytes, usedBytes, pct, lowMemory }`. |
| `getBatteryInfo()` | — | `string` (JSON) | Returns sticky `ACTION_BATTERY_CHANGED` data (no Shizuku or persistent receiver): `{ level, tempC, voltageMv, charging, plug }` (`plug`: `"ac"\|"usb"\|"wireless"\|"dock"\|"none"`). |
| `isFullscreen()` | — | `boolean` | Returns `true` if `WebAppActivity` is currently in immersive fullscreen. |
| `setFullscreen(enabled)` | `enabled: boolean` | `boolean` | Toggles native Android immersive fullscreen (hides system bars, status-bar spacer, and side cutout padding with `ALWAYS`/`SHORT_EDGES` cutout mode for edge-to-edge video; restores `DEFAULT` cutout mode & safe-area framing on exit). |
| `setOrientation(mode)` | `'landscape'\|'reverse_landscape'\|'portrait'\|'auto'\|'sensor'` | `boolean` | Locks or unlocks screen orientation natively without requiring phone auto-rotate. |
| `getSystemVolume()` / `setSystemVolume(level)` | `level: 0.0..1.0` | `number` / `boolean` | Reads or sets Android media stream volume natively (`AudioManager.STREAM_MUSIC`, no Shizuku needed). |
| `getScreenBrightness()` / `setScreenBrightness(level)` | `level: 0.0..1.0` (or `-1` for auto) | `number` / `boolean` | Reads or sets per-window screen brightness without altering global system Auto-Brightness (auto-resets to `-1` when inline player stops if adjusted during playback). |
| `setKeepScreenOn(enabled)` | `enabled: boolean` | `boolean` | Toggles `FLAG_KEEP_SCREEN_ON` on the active `WebAppActivity` window (also supports `miniapp.json` `"keepScreenOn": true`). |
| `isDeviceAuthAvailable()` / `authenticateDevice(title?, subtitle?, callbackName?)` | optional `title`, `subtitle`, `callbackName` | `boolean` / `void` | Checks/launches Android's built-in `BiometricPrompt` or `KeyguardManager` lock prompt (`USE_BIOMETRIC`, no custom UI); callback receives `{ ok, authenticated, method, error? }`. Also supports `miniapp.json` `"requireAuth": true`. |
| `isTtsAvailable()` / `speak(text, lang?, rate?)` / `stopSpeaking()` | `text`, optional `lang` (BCP-47), `rate` (`0.25..3.0`) | `boolean` | Thin wrapper around Android `TextToSpeech` (requires no extra permissions/dependencies; queries `TTS_SERVICE`, cleaned up on destroy). |
| `hasTorch()` / `setTorch(enabled)` | `enabled: boolean` | `boolean` | Toggles device camera flashlight via `CameraManager.setTorchMode` (no `CAMERA` permission required on API 24+; optional `camera.flash` feature; auto-restored on destroy if turned on by app). |
| `setWallpaper(filePath, target?)` | `filePath`, optional `'home'\|'lock'\|'both'` | `boolean` | Sets home/lock/both wallpaper via `WallpaperManager` (`SET_WALLPAPER` normal permission; supports `file://`, raw/relative paths, and `content://`). |
| `startSensor(type, callbackName)` / `stopSensor(type)` / `stopAllSensors()` | `type`: `'accelerometer'\|'gyroscope'\|'light'\|'proximity'\|'magnetometer'\|'orientation'` | `boolean` | Lightweight throttled (~20 Hz) `SensorManager` listener with `DisplayManager` rotation remapping for `orientation`; auto-stopped on `onPause`/`onDestroy`. |
| `getYouTubeEmbedUrl(videoIdOrUrl, optionsJson?)` / `getYouTubeEmbedUrlEx(videoIdOrUrl, options?)` | YouTube ID or URL, `{ autoplay?, mute?, start?, controls?, loop?, playsinline?, nocookie? }` | `string` | Returns a clean Runner-hosted HTTPS wrapper URL (`https://appassets.androidplatform.net/__embed__/youtube?v=...`) with a valid `Referrer-Policy` header so YouTube `<iframe>` embeds play inside `file://` MiniApps without Error 153 or `browserCreateTab`. |
| `enterPiP()` / `enterPiP(aspectW, aspectH)` | optional aspect ratio | `boolean` | Enters Picture-in-Picture mode on `WebAppActivity`. |
| `setAutoPiP(enabled)` / `isInPiP()` | `enabled: boolean` | `void` / `boolean` | Toggles auto-PiP on home navigation / checks PiP state. |
| `closeApp()` | — | `void` | Closes the current MiniApp activity. |

---

### 12. Floating Overlay (Single-WebView WindowManager)

Reuses the MiniApp's existing `WebView` inside a lightweight `WindowManager` window (zero extra WebView process, zero overhead when unused). Uses `MiniAppKeepAliveService` while active and safely trims Runner's in-memory icon/thumbnail caches on entry.

| Method | Parameters | Returns | Description |
| :--- | :--- | :--- | :--- |
| `hasOverlayPermission()` | — | `boolean` | Checks whether `SYSTEM_ALERT_WINDOW` ("Display over other apps") is granted. |
| `requestOverlayPermission()` | — | `void` | Opens system "Display over other apps" settings screen (users can also manage this in Runner Settings). |
| `showOverlay(configJson?)` | optional JSON `{ widthDp, heightDp, x, y, draggable, snapToEdge, transparent, touchable, focusable }` | `boolean` | Detaches and floats the active MiniApp `WebView` over other apps (defaults: `180×48 dp`, draggable, snap-to-edge, transparent, `focusable: false`). |
| `resizeOverlay(widthDp, heightDp)` | `widthDp`, `heightDp` | `void` | Resizes the floating overlay window (e.g., compact pill ↔ expanded card). |
| `setOverlayPosition(x, y)` | `x`, `y` | `void` | Moves the floating overlay window to `(x, y)` in pixels. |
| `setOverlayDraggable(enabled)` | `enabled: boolean` | `void` | Enables or disables touch drag movement. |
| `setOverlayFocusable(focusable)` | `focusable: boolean` | `void` | Toggles window keyboard/Back focusability (`false` by default). |
| `restoreFromOverlay()` | — | `void` | Returns to the full MiniApp Activity reusing the same `WebView`. |
| `hideOverlay()` | — | `void` | Closes the floating overlay window and reattaches the `WebView` to the Activity. |
| `isOverlayActive()` | — | `boolean` | Returns `true` if the MiniApp is currently floating as an overlay. |

**Overlay Events**:
- `miniapp-overlay-mode` (`CustomEvent`, `detail: { active: true | false }`)
- `window.onOverlayModeChange({ active: true | false })`

---

### 13. Security, `.miniapp` Packaging & Developer Console
- **Origin Guard & Per-MiniApp Permissions (`BridgeSecurityPolicy` / `BridgePermissionManager`)**: Remote/non-local origins are always blocked from sensitive bridge methods (including `getCookies` and WebView camera/mic/location prompts). Local MiniApps are gated behind explicit per-app decisions (keyed by stable `storageId`, collapsed by default in Manage Data → Permissions) for nine capability groups: **Files**, **Media Library** (also enforced non-prompting on `/__thumb__` & `/__media__`), **Clipboard** (reads only; writes stay allowed), **Camera**, **Microphone**, **Location**, **Network** (default allowed when unset; set to Deny for offline-only mode while keeping `https://miniapp.local` & `file://` working), **Termux**, and **Shizuku** (with an optional Settings toggle for *Trust Local MiniApps by Default*, `false` by default).
- **`.miniapp` / `.zip` Import (`MiniAppZipImporter` / `MiniAppZipImportRules`)**: Handles `ACTION_VIEW` intents for `.miniapp` and `.zip` packages with Zip Slip, path traversal, and size safeguards.
- **Export / Share as `.miniapp` (`MiniAppBackupManager`)**: One-tap packaging from a MiniApp's menu/sheet, sharing app files only by default via `FileProvider` + `ACTION_SEND` (excluding private user storage/cookies/tokens unless explicitly opted in).
- **Lightweight Developer Console (`DevToolsConsoleBuffer` / `DevToolsConsoleOverlay`)**: Opt-in Settings toggle (`OFF` by default). When enabled, captures `onConsoleMessage` output into a bounded in-memory buffer with a minimal floating overlay to view/filter errors, copy/clear logs, and tap Reload.

---

## Build & Dependency Notes
- **Tech Stack**: Kotlin, Jetpack Compose (Material 3 AMOLED dark theme), AndroidX WebKit, OkHttp 4, Jetpack Media3 ExoPlayer (`1.8.0` — core, HLS, DASH, OkHttp DataSource, UI), NextLib Media3 FFmpeg Extensions (`io.github.anilbeesetti:nextlib-media3ext:1.8.0-0.9.0` via Maven Central for EAC3/AC3/DTS/TrueHD software decoding), Embedded TorrServer (`YouROK/TorrServer` `arm64-v8a` and optional `armeabi-v7a` fetched in GitHub Actions as `libtorrserver.so`), Shizuku API (`13.1.5`), AndroidX Media (`1.7.0`).
- **ABI & Packaging Support**: Daily pushes to `main` keep `release` builds filtered strictly to `arm64-v8a` (`ndk.abiFilters += "arm64-v8a"`). Passing `-PincludeArmv7=true` (used on version tags `v*` or manual `workflow_dispatch` with `include_armv7=true`) enables `splits.abi` for `arm64-v8a` and `armeabi-v7a` (`isUniversalApk = false`) to produce two lightweight APKs for phones and 32-bit Android TV devices.
- **Android TV Support**: Declares `touchscreen` and `leanback` features as `required="false"`, registers `LEANBACK_LAUNCHER` on `MainActivity`, ships `@drawable/tv_banner` (`320×180`), and applies TV-only elevated dark contrast, overscan-safe horizontal padding (`40.dp`), 16:9 multi-column card grid, focus scale (`1.04f`) + smooth scroll-into-view, last-launched card focus restore on return, `MENU`/long-press OK quick actions sheet, D-pad focus rings/text-input escape, and safe Settings fallbacks via `TvSupport.kt` with zero mobile layout changes.
- **Versioning**: Managed centrally in `gradle/libs.versions.toml` and `app/build.gradle.kts`.

