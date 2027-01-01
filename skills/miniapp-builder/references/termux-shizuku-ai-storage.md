# Silent Termux, Shizuku, Zero-API Local AI & Isolated Storage

Reference for CLI automation (when native bridge APIs don't cover a CLI tool), ADB-level Shizuku actions, free local `agy` AI workers, and per-app isolated storage/backup hygiene.

## Contents
- [1. Silent Background Termux Execution (`runTermux` / `runTermuxAsync`)](#1-silent-background-termux-execution-runtermux--runtermuxasync)
- [2. Elevated Shizuku Shell & Device Diagnostics](#2-elevated-shizuku-shell--device-diagnostics)
- [3. Zero-API Local AI Engine (`agy` Bridge)](#3-zero-api-local-ai-engine-agy-bridge)
- [4. Termux Notifications & Media Scanning Standards](#4-termux-notifications--media-scanning-standards)
- [5. Isolated Per-App Storage & External Backups](#5-isolated-per-app-storage--external-backups)

---

## 1. Silent Background Termux Execution (`runTermux` / `runTermuxAsync`)

Reserve Termux strictly for CLI tools Android cannot run natively (`agy`, `yt-dlp`, `ffmpeg`/`ffprobe`, Python scripts). `TermuxResultReceiver` routes results per `commandId` so concurrent MiniApps never collide.

- **Single Bash String Rule**: Always pass commands as a **single full bash string** (never split argument arrays unless explicitly using `runTermuxAsync(cmd, args)` / `runTermuxAdvanced`), and prepend Termux environment exports when invoking Python/CLI tools from WebView:
  ```javascript
  const env = "export PATH=/data/data/com.termux/files/usr/bin:/data/data/com.termux/files/home/.gemini/antigravity-cli/bin:$PATH PREFIX=/data/data/com.termux/files/usr HOME=/data/data/com.termux/files/home TERMUX_VERSION=0.118.0;";
  const res = await bridge.runTermuxAsync(`${env} yt-dlp --version`);
  // Resolves { success, exitCode, stdout, stderr, commandId }
  ```
- Reserve marker-file IPC (`echo "__DONE__"` + `bridge.readFile()`) only for multi-MB outputs or detached long-running background jobs.

## 1B. Persistent Loopback Termux Daemon Bridge (`termuxDaemon*`)

For rapid repeated commands, live progress streaming (`yt-dlp`, `aria2`, `ffmpeg` processing), or concurrent jobs, prefer the **persistent loopback daemon bridge** (`~4.8 ms` steady-state RTT vs spawning a new `RunCommandService` task per command).

- **Reference Daemon**: Users install [`docs/termux_daemon.py`](../../../docs/termux_daemon.py) once at `~/.miniapp_runner_daemon.py` inside Termux (with `pkg install python` and `allow-external-apps = true`).
- **Architecture**: Binds strictly to IPv4 `127.0.0.1` on an ephemeral port (`0`), authenticates with a fresh CSPRNG 256-bit hex session token (constant-time `MessageDigest.isEqual`, never exposed to JS/logs/UI), and exchanges newline-delimited JSON (`\n`, 256 KB max line). *(Note: Abstract Unix Domain Sockets are blocked cross-app by SELinux on Android 16.)*
- **Permission**: Gated by local origin + the existing `TERMUX` per-MiniApp permission (no extra toggle needed).
- **Bridge API (`window.Android`)**:
  - `termuxDaemonStatus()` → JSON `{ ok?, running, connected, host: "127.0.0.1", port, lastError, activeJobs, connectionCount, lastSeq, lastActivityMs, keepAliveActive }` *(never includes token)*
  - `termuxDaemonStart()` → starts loopback listener & silently launches `~/.miniapp_runner_daemon.py --port <port> --token <token>` via `TermuxBridge.executeSilent`
  - `termuxDaemonStop()` → closes daemon connection & listener
  - `termuxDaemonSend(jsonString)` → sends a single-line JSON command (e.g. `exec`, `ping`, `cancel`) and returns `{ ok, error? }`; internal `{"type":"ping","ts":...,"activeJobs":...}` keep-alive heartbeats refresh `MiniAppKeepAliveService` (auto-released after ~45s idle) without spamming WebView listeners
  - Event: `window.addEventListener("termux_daemon_event", (e) => { /* e.detail */ })`
- **Recommended Pattern (Auto-Start + Graceful Fallback)**:
  ```javascript
  const st = JSON.parse(bridge.termuxDaemonStatus?.() || "{}");
  if (!st.connected && typeof bridge.termuxDaemonStart === "function") {
    bridge.termuxDaemonStart(); // silent, one launch per session
  }
  // Route exec through termuxDaemonSend when connected; fall back to runTermuxAsync otherwise.
  ```
- **Idle Freeze Tip**: On strict OEM battery managers, Termux's notification **Acquire wakelock** button prevents idle freezes (keeping RTT at `~5 ms`); tapping **Stop** in Runner or **Exit** in Termux cleanly shuts down the daemon with `0%` background drain.

---

## 2. Elevated Shizuku Shell & Device Diagnostics

Use Shizuku strictly for privileged Android system/ADB operations (`pm`, `settings`, `dumpsys`). For simple RAM and battery metrics, use zero-Shizuku `bridge.getMemoryInfo()` / `bridge.getBatteryInfo()` first.
```javascript
if (bridge.isShizukuAvailable() && !bridge.isShizukuPermissionGranted()) {
  bridge.requestShizukuPermission("onShizukuPerm");
}
const output = await bridge.runShizukuAsync("pm list packages -3", 30000);

// Stream-filter huge dumpsys output in Kotlin (avoids shell grep & OOM):
const log = await bridge.runShizukuFilteredAsync("dumpsys batterystats --history", "screen|wake_lock", 2000, 90000);

// Full diagnostics snapshot:
const info = JSON.parse(bridge.getDeviceInfo());
// { termuxInstalled, termuxPermissionGranted, termuxReady, shizukuAvailable, shizukuPermissionGranted, ... }
```
- **Runtime Bounds**: Runner closes process `stdin` immediately on spawn (no interactive stdin prompts), caps single lines at `256 KB` against OOM, clamps timeouts to `1s–300s`, and isolates readers on daemon threads so timeouts always return cleanly.

---

## 3. Zero-API Local AI Engine (`agy` Bridge)

Execute free on-device AI inference through the logged-in local Antigravity CLI (`agy`) without external API keys:

1. Frontend writes `request.json` via `bridge.writeFile()`.
2. Fire companion Python script with `bridge.runTermux(cmd)` **without `await`** so the UI stays fluid.
3. Frontend polls `bridge.readFile("response.json")` every `1000ms` with a live second counter (`Curating... (3s)`).
4. Python backend (`worker.py`):
```python
#!/usr/bin/env python3
import os, json, subprocess, re

APP_DIR = os.path.dirname(os.path.abspath(__file__))
REQ_FILE = os.path.join(APP_DIR, "request.json")
RES_FILE = os.path.join(APP_DIR, "response.json")

def main():
    with open(REQ_FILE, "r", encoding="utf-8") as f:
        req = json.load(f)
    prompt = req.get("prompt", "")
    system_prompt = f"Analyze and respond strictly in valid JSON: {prompt}"
    proc = subprocess.run(
        ["agy", "-p", system_prompt, "--effort", "low"],
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, timeout=50
    )
    raw = proc.stdout.strip()
    match = re.search(r"(\{.*\}|\[.*\])", raw, re.DOTALL)
    data = json.loads(match.group(0)) if match else {"error": "Invalid output"}
    if "requestId" in req and isinstance(data, dict):
        data["requestId"] = req["requestId"]
    with open(RES_FILE, "w", encoding="utf-8") as f:
        json.dump(data, f, indent=2, ensure_ascii=False)

if __name__ == "__main__":
    main()
```

Frontend polling loop:
```javascript
async function runLocalAI(promptText) {
  const reqId = Date.now();
  bridge.writeFile("request.json", JSON.stringify({ prompt: promptText, requestId: reqId }));
  const env = "export PATH=/data/data/com.termux/files/usr/bin:/data/data/com.termux/files/home/.gemini/antigravity-cli/bin:$PATH PREFIX=/data/data/com.termux/files/usr HOME=/data/data/com.termux/files/home TERMUX_VERSION=0.118.0;";
  bridge.runTermux(`${env} python3 "${bridge.getAppDir()}/worker.py"`);

  for (let sec = 1; sec <= 60; sec++) {
    updateTimer(`Thinking... (${sec}s)`);
    await new Promise(r => setTimeout(r, 1000));
    const content = bridge.readFile("response.json");
    if (content && content.length > 5) {
      try {
        const result = JSON.parse(content);
        if (result.requestId === reqId) { renderResults(result); break; }
      } catch {}
    }
  }
}
```

---

## 4. Termux Notifications & Media Scanning Standards

- Prefer native `new Notification(title, { body })` for normal app alerts.
- Reserve `termux-notification --ongoing --id <id> --priority high` strictly for long-running background CLI scripts where the WebView may close.
- Chain completion/error cleanups with `;` instead of `&&` so alerts always fire even on non-zero warnings:
  `cmd ; termux-media-scan /sdcard/Download/ && termux-notification -t "Done" --id job_1 || termux-notification -t "Failed" --id job_1`
- Run `termux-media-scan /sdcard/Download/` immediately after CLI writes so gallery/players index new files right away.

---

## 5. Isolated Per-App Storage & External Backups

MiniApp Runner isolates `localStorage` and `IndexedDB` per MiniApp, tracks **Saved Data** separately from **App Folder** size, shows every key in **Inspect Saved Keys**, and packages `.zip` Backup/Restore cleanly (backups live outside `MiniApps/` at `/sdcard/Download/MiniApps-Backups/`):

- **Use `localStorage` Strictly for Compact State (<1–2 MB)**: Runner persists `localStorage` to `local_storage.json` and rewrites the file on every `setItem()`. Never store images, base64 blobs, full episode synopses, or multi-MB caches there—keep compact metadata only (e.g. truncated descriptions, essential IDs/posters) and use **IndexedDB** for medium structured datasets (<10–20 MB). Never call internal `__storage*` / `__idb*` bridge hooks directly.
- **Store Large Media/Datasets in `Data/` (`bridge.getDataDir()`)**: Download or write heavy assets (audio packs, large catalog JSON caches like `${bridge.getDataDir()}/cat_cache.json`, offline subtitles, downloads) into `bridge.getDataDir()` (optionally with a `.nomedia` file). Play audio/video cleanly via `bridge.getMediaStreamUrl(path)`.
- **Human-Readable Keys**: Name `localStorage` keys clearly (`settings`, `library`, `continue_watching`)—Runner already isolates keys per app.
- **Automatic Cleanup**: Deleting a MiniApp from the launcher automatically cleans up its `Data/<folder>`, scoped KV & IndexedDB (`file:///` + `https://miniapp.local/`), owned ExoPlayer offline caches, and owned TorrServer hashes. Runner also automatically excludes `__pycache__/`, `.git/`, `*.pyc`, `*.pyo`, `*.log`, and `*.pid` from folder size calculations and ZIP backups.
