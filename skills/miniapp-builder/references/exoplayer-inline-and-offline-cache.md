# Inline / Fullscreen ExoPlayer & Persistent Offline Range Cache

Reference for video/audio playback inside **MiniApp Runner** using Media3 `1.8.0` + NextLib FFmpeg extensions (`1.8.0-0.9.0` for EAC3/AC3/DTS/TrueHD/FLAC/Vorbis/Opus).

## Contents
- [1. Fullscreen Player (`playVideo` / `playVideoOptions`)](#1-fullscreen-player-playvideo--playvideooptions)
- [2. Inline / Underlay Player (`inlinePlayerStartEx` + Auto-UI Isolation)](#2-inline--underlay-player-inlineplayerstartex--auto-ui-isolation)
- [3. First-Try Zero-Bug Player Checklist](#3-first-try-zero-bug-player-checklist)
- [4. Events, Tracks, Subtitles & Native Audio DSP](#4-events-tracks-subtitles--native-audio-dsp)
- [5. Persistent Offline Range Cache (`SimpleCache`)](#5-persistent-offline-range-cache-simplecache)
- [6. Battle-Tested Pre-Buffer, Offline Seek & Recovery Rules](#6-battle-tested-pre-buffer-offline-seek--recovery-rules)

---

## 1. Fullscreen Player (`playVideo` / `playVideoOptions`)

Always prefer native Media3 playback over HTML5 `<video>`—HTML5 `<video>` lacks MKV containers, custom HTTP headers, external `.srt`/`.ass` tracks, and FFmpeg AC3/EAC3/DTS decoding.

```javascript
MiniApp.playVideo(url);
MiniApp.playVideo(url, "My Movie", "https://x/en.srt");
MiniApp.playVideoOptions(url, {
  title: "Episode 1",
  subtitleUrl: "/sdcard/Download/ep1.srt",
  subtitleLanguage: "en",
  headers: {
    Referer: "https://site.example.com/",
    "User-Agent": "Mozilla/5.0",
    Cookie: MiniApp.getCookies("https://site.example.com/")
  },
  startPositionMs: 120000, // or startPositionSec
  landscape: true
});
```

---

## 2. Inline / Underlay Player (`inlinePlayerStartEx` + Auto-UI Isolation)

Renders a `TextureView`-backed Media3 `PlayerView` (`useController = false`) **behind** the WebView so your HTML/CSS draws custom seekbars, HUDs, gestures, and sheets over hardware-decoded video.

- **Auto-UI Isolation (`uiElement` & `keepElements`)**: Pass `uiElement: "#my-player-ui"` to `inlinePlayerStartEx()` or `inlinePlayerSetFullscreen(true, ...)` and the Runner automatically hides sibling page UI, clears ancestor transforms/backgrounds, pins your player overlay `fixed` (`100vw × 100vh`) transparent + GPU-composited, enters Android immersive fullscreen (preserving pre-existing Runner fullscreen), hides the status-bar spacer, and locks orientation (`landscape` | `portrait` | `auto`). Android Back and `requestFullscreen()` sync cleanly. Put modals inside `uiElement`, OR pass `keepElements: ["#toast"]` (or `data-miniapp-exo-keep="1"`).
- **Auto-Bounds Tracking (`slotElement`)**: Pass `slotElement: "#video-slot"` in embedded mode so the Runner keeps `PlayerView` aligned via `ResizeObserver` + zero-relayout translation + `clipBounds`. **Never hand-roll manual fullscreen transparency hacks or `requestFullscreen()` loops.**

```javascript
// Start embedded (or direct fullscreen with landscape: false for portrait)
MiniApp.inlinePlayerStartEx(streamUrl, {
  title: "Movie Title",
  headers,                     // optional HTTP headers map
  subtitleUrl,                 // optional external sub
  subtitleLanguage,
  startPositionMs: 0,
  autoPlay: true,
  loop: false,
  speed: 1.0,
  volume: 1.0,
  muted: false,
  resizeMode: "fit",           // fit | zoom | fill | fixed_width | fixed_height
  slotElement: "#video-slot",
  uiElement: "#my-player-ui",
  keepElements: ["#toast"],
  cacheKey,                    // optional deterministic key (videoCacheResolveKey(url))
  cacheEnabled: true,          // set false to bypass SimpleCache on tricky online streams
  offlineOnly: false,          // set true for pure disk playback (or pass "" as URL + cacheKey)
  fullscreen: true,
  landscape: true              // or orientation: "portrait" | "landscape" | "auto"
});

// Toggle fullscreen / orientation cleanly:
MiniApp.inlinePlayerSetFullscreen(true, "landscape");  // or "portrait"
MiniApp.inlinePlayerSetFullscreen(false, "auto");      // back to embedded slot
MiniApp.inlinePlayerStopEx();                          // tears down isolation + restores orientation/brightness + stops player

// Direct transport controls:
MiniApp.inlinePlayerPlay();
MiniApp.inlinePlayerPause();
MiniApp.inlinePlayerSeek(60000);
MiniApp.inlinePlayerSetSpeed(1.5);                     // 0.25 .. 4.0
MiniApp.inlinePlayerSetVolume(0.6);                    // 0.0 .. 1.0
MiniApp.inlinePlayerSetMuted(true);
MiniApp.inlinePlayerSetResizeMode("fill");
MiniApp.inlinePlayerSetSubtitle("https://x/ar.srt");   // hot-swap, "" removes
MiniApp.inlinePlayerStop();
```

---

## 3. First-Try Zero-Bug Player Checklist

- **Hide Siblings in Embedded Mode (No Sticky Stage)**: Never make `#video-slot` container `position: sticky` over a scrolling list—transparent windows let scrolling items bleed through. In embedded overlay mode, `slotElement` only clears ancestors; explicitly hide siblings (e.g., `body.player-open .app-shell, body.player-open .bottom-dock { visibility: hidden; pointer-events: none; }`).
- **Blink-Free HUD Motion**: Never animate `opacity: 0` or `backdrop-filter` across `#videoSlot` on HUD toggles/renders so underlay video never flashes black.
- **Smooth Vertical Scroll Next to Horizontal Rails**: Put `overflow-x: clip` on `.app-shell` only (never `overflow-x: hidden` on both `html` and `body`), and `touch-action: pan-x pan-y` on horizontal rails.
- **Both Fullscreen Orientations + Seekbars**: Wire both portrait and landscape fullscreen buttons and ensure player sheets (Subtitles, Audio, DSP, Cache) live *inside* `uiElement` so UI isolation never hides them.
- **Single Subtitle Layer**: When rendering custom styled HTML subtitles (for Arabic/Kurdish styling/delay), turn off ExoPlayer's native subtitle layer (`inlinePlayerSelectTrack("subtitle", -1, -1)` + `inlinePlayerSetSubtitle("")`) so subtitles never double-render, and clear custom cues before enabling an embedded MKV track.
- **Auto Brightness Reset**: Runner auto-resets `setScreenBrightness(-1)` on `inlinePlayerStop()` / `inlinePlayerStopEx()` / exit if changed during playback; still call `setScreenBrightness(-1)` explicitly when hiding/minimizing the stage.

---

## 4. Events, Tracks, Subtitles & Native Audio DSP

- **Events** (`window.addEventListener("miniapp_inline_player", e => ...)` or `window.onInlinePlayerEvent`; snapshot in `window.INLINE_PLAYER_STATE`):
  `e.detail.type`: `started | buffering | ready | playing | paused | timeupdate (every 300ms) | ended | tracks | videoSize | speed | volume | resize | prebuffer | offline_buffer_end | error | stopped`.
  Fullscreen changes also emit `miniapp_inline_fullscreen` (`e.detail.fullscreen`).
- **State & Tracks**:
  - `inlinePlayerGetTracksObj()` -> `{ audio: [...], subtitles: [...] }` (`id, groupIndex, trackIndex, label, language, selected`)
  - `inlinePlayerSelectTrack("subtitle" | "audio", groupIndex, trackIndex)` (`-1, -1` resets audio to Auto / disables subtitles)
  - `inlinePlayerGetStateObj()` -> `{ active, isPlaying, state, positionMs, durationMs, bufferedPositionMs, speed, volume, muted, videoWidth, videoHeight, resizeMode, cacheKey, offlineMode, cachedBytes }`
- **Universal Native PCM Audio DSP** (runs inside ExoPlayer `InlineAudioDspProcessor`—Web Audio `AudioContext` cannot capture native ExoPlayer audio):
  ```javascript
  MiniApp.inlinePlayerSetAudioPreset("stable"); // off | voice | cinema | night | bass | stable
  MiniApp.inlinePlayerSetAudioDsp(JSON.stringify({
    enabled: true,
    loudnessDb: 3.5,
    autoLeveler: true,
    targetRmsDb: -18,
    maxBoostDb: 12,
    maxCutDb: 12,
    gateThresholdDb: -48,
    compressor: true,
    compressorThresholdDb: -20,
    compressorRatio: 2.8,
    // bands[] also supports type: 'peaking' | 'lowshelf' | 'highshelf' | 'highpass'
    bands: [
      { freqHz: 140, gainDb: -5.5, q: 0.707, type: "lowshelf" },
      { freqHz: 2200, gainDb: 5.5, q: 0.9, type: "peaking" }
    ]
  }));
  ```

---

## 5. Persistent Offline Range Cache (`SimpleCache`)

Uses Media3 `SimpleCache` (`NoOpCacheEvictor`) tagged per MiniApp—buffered data is **never auto-evicted** and persists across restarts & Wi-Fi off until explicitly deleted by the user (or MiniApp uninstall).

```javascript
// Resolve deterministic cacheKey for any URL:
const cacheKey = MiniApp.videoCacheResolveKey(streamUrl);

// Pre-buffer a window from current position or specific startMs/startMinute:
const bufRes = await MiniApp.inlinePlayerBufferRangeAsync({
  startMs: 30 * 60 * 1000,   // or startMinute / startSec
  durationMinutes: 20,       // or durationMs / durationSec / minutes / sizeMb
  totalDurationMs: durationMs,
  title: "Movie Title"
});
MiniApp.inlinePlayerCancelBuffer(); // keeps already-cached bytes on disk

// Play offline even with Wi-Fi OFF / TorrServer stopped:
MiniApp.inlinePlayerStartEx("", {
  cacheKey,
  offlineOnly: true,
  startPositionMs: 30 * 60 * 1000,
  uiElement: "#my-player-ui",
  fullscreen: true
});

// Cache management (user actions only):
const list = await MiniApp.videoCacheListAsync();      // { ok, count, totalCachedBytes, totalCachedMb, items }
const info = await MiniApp.videoCacheInfoAsync(key);   // { cachedBytes, cachedMb, canPlayOffline, url, title, durationMs, ranges: [{ startMs, endMs }] }
await MiniApp.videoCacheDeleteAsync(key);
await MiniApp.videoCacheClearAllAsync();
```

---

## 6. Battle-Tested Pre-Buffer, Offline Seek & Recovery Rules

Lessons from real-device MKV/torrent streaming and offline testing:

1. **Read Real `ranges`—Don't Trust Linear `bytesPerMs` Math Alone**:
   - `videoCacheInfoAsync(cacheKey)` returns exact merged `ranges: [{ startMs, endMs }]` written by `inlinePlayerBufferRangeAsync()` (note: live streaming writes bytes into `SimpleCache` and updates `cachedBytes`, even when `ranges` hasn't logged a pre-buffer job yet).
   - Poll `videoCacheInfoAsync()` periodically (throttled ~1.5s), merge ranges within `<= 5000ms` of each other, and bridge across ExoPlayer's active `bufferedMs` (`bridgeHorizonMs = Math.max(posMs + 5000, bufferedMs + 45_000)`).
   - While `prebufferActive` is true, keep `diskBufferedUntilMs` monotonic (`Math.max(prev, next)`) so progress readouts never bounce (`14m -> 1m -> 14m`).

2. **Overlap Sequential Pre-Buffer Windows (Prevent 4–5s VBR Holes)**:
   - Media3 `SimpleCache` stores `2 MB` fragments (~4–5s of 1080p MKV), and time->byte estimation on VBR MKVs can slightly under-estimate or leave a 1-fragment boundary hole between sequential requests.
   - When calling `inlinePlayerBufferRangeAsync`, overlap `startMs` backward into the cached tail (e.g. `safeStartMs = Math.max(isPlaying ? posMs + 10_000 : posMs, bufferedUntilMs - 90_000)`) and compute `reqMinutes` to cover the full target horizon—`SimpleCache` skips already-cached bytes cleanly while `CacheWriter` patches any missing 2 MB seams!
   - Do **not** auto-fire background `inlinePlayerBufferRangeAsync` concurrently with initial online startup if not needed; run explicit/manual pre-buffering cleanly ahead of the live playhead (`posMs + 10_000`) so it doesn't contend with live decoding.

3. **Keep Offline Seeking & Gesture Dragging Unclamped + Re-Prepare on `ended` / Error**:
   - **Never snap or clamp** the user's seekbar, `±10s` buttons, or double-tap gestures in JS to an estimated offline bound—users know what parts they buffered and can drag straight past a missing hole.
   - Put UI preview on `input` (`input` -> update bar/time text only) and commit the seek on `change` (`isSeeking` flag resets on `change`/`pointerup`/`pointercancel`).
   - Once ExoPlayer hits `offline_buffer_end`, `ended`, or an offline `error` (where `upstream = null`), **`inlinePlayerSeek()` alone cannot revive playback**! You must re-prepare with `inlinePlayerStartEx(url, { cacheKey, offlineOnly: true, startPositionMs: targetMs, autoPlay: true, ... })` (`restartInlinePlayerAt` helper).
   - Keep `seekFreezeUntil` active through `buffering` -> `playing` (capping to ~`+600ms` on `ready` and clearing on `playing`) so stale `positionMs = 0` events emitted during re-prepare don't jump the seekbar back before ExoPlayer finishes seeking.
   - When resuming offline in `startPlayback`, check `videoCacheInfoAsync(cacheKey)` first and pass `startPositionMs` + `offlineOnly: true` directly into `inlinePlayerStartEx` (never start at `0` and seek on `ready` when offline).

4. **Auto-Skip Small Missing VBR Seams Offline**:
   - In `offline_buffer_end` or mid-movie offline `ended` (`posMs < durationMs - 20_000`), query `syncExactDiskCacheRanges(true)`. If a cached range exists ahead (or `cachedBytes > 0` ahead of `posMs`), automatically step past the 5s–25s missing fragment via `restartInlinePlayerAt` (`offlineGapRetries` capped at 2; reset gap retries & error retries only after `playing` sustains >4s, and never inside `restartInlinePlayerAt` when invoked from error recovery).

5. **Online Recoveries vs Offline Boundaries**:
   - When `error` fires while **online**, retry up to 3–4 times with backoff, optionally setting `forceNoCache: true` (`cacheEnabled: false`) from attempt 3 onward to bypass any corrupted `SimpleCache` lock/span. **Never** set `cacheEnabled: false` when `!navigator.onLine`, and handle offline errors via a single gap-skip attempt before stopping cleanly at the offline boundary.
   - Remember MKV `Cues` index behavior: if the Runner skips downloading the MKV tail during torrent pre-buffering to speed up start time, MKVs whose `Cues` index lives strictly at EOF won't support arbitrary random seeks offline unless the tail/full file was touched online (provide an optional full-file `downloadFileEx` button inside the Cache Ahead sheet for 100% offline reliability).
