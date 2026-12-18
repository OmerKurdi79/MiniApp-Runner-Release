# Notifications, Honor Magic Capsule, Headless Actions & Widgets

Reference for rich/scheduled notifications, `MediaSession` lockscreen/Magic Capsule integration, orientation/volume/brightness utilities, share targets, keep-alive lifecycle, and opt-in home screen widgets.

## Contents
- [1. Clipboard, Rich Notifications & AlarmManager Schedules](#1-clipboard-rich-notifications--alarmmanager-schedules)
- [2. Honor Magic Capsule (`MediaSession`), No-PiP Rule & Fullscreen/Gestures](#2-honor-magic-capsule-mediasession-no-pip-rule--fullscreengestures)
- [3. Share Sheet Capture, Keep-Alive & Self-Close](#3-share-sheet-capture-keep-alive--self-close)
- [4. Silent Headless Action Runner (`IS_HEADLESS` / `miniapp_action`)](#4-silent-headless-action-runner-is_headless--miniapp_action)
- [5. Dedicated Full-Bleed Widget Engine (Opt-In Only)](#5-dedicated-full-bleed-widget-engine-opt-in-only)

---

## 1. Clipboard, Rich Notifications & AlarmManager Schedules

Standard Web APIs are bridged straight into Android so they work on `file://`:
- **Clipboard**: `await navigator.clipboard.writeText(str)` / `await navigator.clipboard.readText()` (or `copyToClipboard` / `getClipboardText`).
- **Simple / Progress Native Notifications**: `new Notification(title, options)`, `showNotification(id?, title, msg)`, `showProgressNotification(id, title, msg, cur, max)`, `dismissNotification(...)`, `dismissAllNotifications()`.
- **Rich Custom-Canvas Notifications**: `bridge.showRichNotification(JSON.stringify(cfg))` / `bridge.showRichNotificationFromCanvas(canvasOrSelector, opts)`:
  - Options: `canvas` / `canvasData` (`900x160` collapsed banner), `expandedCanvasData` (`900x400` expanded card), `imagePath`, `subText`, `silent`, `ongoing`, `onlyAlertOnce`, `accentColor`, `tag`, `data`, and up to 3 `actions: [{ id, label, replyPlaceholder?, mode?: "headless"|"open"|"silent"|"termux"|"shizuku", dismissOnAction?, data? }]`.
  - Include `replyPlaceholder` to enable Android inline **Quick Reply** (`e.detail.replyText`).
  - `mode: "silent"` dispatches `miniapp_action` straight to an already-live WebView main thread without surfacing the Activity or starting a headless instance. Add a ~350 ms dedupe guard if listening to both `window.onMiniAppAction` and `addEventListener("miniapp_action")`.
- **Scheduled & Recurring Alerts (`AlarmManager` — Fires Even When Closed & Survives Reboots)**:
  ```javascript
  bridge.scheduleNotification(JSON.stringify({
    id: 2026,
    title: "Reminder Ready",
    body: "Fires via Android AlarmManager even if MiniApp is closed!",
    delayMs: 60000,            // or triggerAtMs: Date.now() + 60000
    repeatIntervalMs: 3600000, // optional recurring interval (ms)
    tag: "daily_check",
    actions: [{ id: "sync", label: "Run Check", mode: "headless" }]
  }));
  // bridge.cancelScheduledNotification(2026);
  // JSON.parse(bridge.getScheduledNotifications());
  ```

---

## 2. Honor Magic Capsule (`MediaSession`), No-PiP Rule & Fullscreen/Gestures

- **Always Use Honor Magic Capsule for Media Players (Never PiP)**:
  Wire standard HTML5 `navigator.mediaSession` (`metadata`, `playbackState`, and `play`/`pause`/`previoustrack`/`nexttrack`/`seekbackward`/`seekforward`/`seekto` handlers). MiniApp Runner runs a `mediaPlayback` foreground service (`MiniAppMediaService`) bridging `navigator.mediaSession` to native `MediaSessionCompat`, `MediaStyle` notifications, Bluetooth controls, lockscreen controls, and Honor Magic Capsule!
  - Keep `"autoPip": false` in `miniapp.json` and do **not** call `bridge.enterPiP()` or `bridge.setAutoPiP(true)` unless the user explicitly asks for Picture-in-Picture.
  - Debounce `navigator.mediaSession` metadata/action updates (~140 ms) on rapid track startup, and do **not** fire `showRichNotification` alongside `navigator.mediaSession` for media playback controls (avoids duplicate notifications).
- **Non-Player Fullscreen & Orientation**: `bridge.setFullscreen(true|false)` (`bridge.isFullscreen()`), `bridge.setOrientation("landscape" | "reverse_landscape" | "portrait" | "auto" | "sensor")`. *(Inside inline video players, use `inlinePlayerSetFullscreen` instead.)*
- **Native Volume & Brightness Gestures (Zero Shizuku)**:
  - `bridge.getSystemVolume()` / `bridge.setSystemVolume(0.0..1.0)` (`AudioManager.STREAM_MUSIC`)
  - `bridge.getScreenBrightness()` / `bridge.setScreenBrightness(0.0..1.0)` (pass `-1` on exit to restore Android system auto-brightness; Runner also auto-resets `-1` when stopping inline player).

---

## 3. Share Sheet Capture, Keep-Alive & Self-Close

- **Android `ACTION_SEND` Capture**:
  - `window.SHARED_TEXT` (injected before load) and URL param `sharedText`
  - Helpers: `bridge.getSharedText()`, `bridge.getSharedSubject()`, `bridge.getSharedPayload()`, `bridge.clearSharedText()`
  - Live event:
    ```javascript
    window.addEventListener("miniapp_shared_text", (e) => {
      const incoming = e.detail?.text;
      if (incoming) handleIncomingUrl(incoming);
    });
    ```
- **Opt-In Keep Alive (Live Recents Cards)**: `bridge.setKeepAlive(true)` / `bridge.isKeepAliveEnabled()` starts the foreground keep-alive service so JS timers/network tasks keep running in Recents.
- **Self-Close Current Card**:
  ```javascript
  if (bridge?.closeApp) bridge.closeApp();
  else window.close();
  ```

---

## 4. Silent Headless Action Runner (`IS_HEADLESS` / `miniapp_action`)

When a notification button, Quick Reply, or widget hotspot uses `mode: "headless"`, Runner boots the MiniApp off-screen sharing the exact same `localStorage`, `IndexedDB`, and bridge:

```javascript
let lastActionAt = 0;
function handleAction(action) {
  if (!action?.actionId) return;
  const now = Date.now();
  if (now - lastActionAt < 350) return; // dedupe callback + CustomEvent
  lastActionAt = now;
  try {
    // Update state, repaint widget or notification card...
  } finally {
    if (window.IS_HEADLESS && bridge?.finishHeadlessAction) bridge.finishHeadlessAction();
  }
}
window.onMiniAppAction = handleAction;
window.addEventListener("miniapp_action", (e) => handleAction(e.detail));
if (window.PENDING_ACTION) handleAction(window.PENDING_ACTION);
```
Helpers: `bridge.isHeadless()`, `bridge.getPendingAction()`, `bridge.clearPendingAction()`, `bridge.finishHeadlessAction()`.

---

## 5. Dedicated Full-Bleed Widget Engine (Opt-In Only)

- **Strict Rule**: **NEVER** build, add, or wire up a home screen widget (`widget.json`, `<canvas data-widget="true">`, `updateWidgetCanvas`, or `pinWidget`) unless the user **explicitly asks for a widget**.

When requested, widgets render 100% full-bleed per MiniApp (zero wrapper margins/padding):
1. **HTML5 Dynamic Canvas (Recommended)**:
   ```html
   <canvas id="widgetCanvas" data-widget="true" width="800" height="380" style="display:none;"></canvas>
   ```
   ```javascript
   bridge?.updateWidgetCanvas?.(canvas.toDataURL("image/png"), "app_folder_name");
   // Or bridge.captureCanvasToWidget("#widgetCanvas", "app_folder_name");
   ```
2. **File/Broadcast (`canvas.png`)**: Save image into `<app_folder>/canvas.png`, reference `"canvasPath"` in `widget.json`, and broadcast `com.omerkurdi.miniapprunner.UPDATE_WIDGET`.
3. **`widget.json` Minimal / `drawWidget` JSON Elements**: `{ title, line1, line2, status, statusColor, bgColor, targetApp, buttonText, termuxCommand }` or declarative `bridge.drawWidget(elementsJsonArray)`.
- **Pinning & Hotspots**: `bridge.pinWidget("app_folder_name", isCompact?)` (`""` for current app). Interactive multi-button widgets pass percentage hitboxes (`hotspots: [{ id, label, x, y, w, h, mode: "headless" }]`) to `bridge.updateWidget(JSON.stringify({ title, canvasData, fullBleed: true, hotspots }))`. Also `bridge.createShortcut(name?, appPath?, iconPath?)`.
