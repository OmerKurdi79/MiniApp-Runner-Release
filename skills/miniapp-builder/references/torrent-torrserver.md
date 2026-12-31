# TorrServer via Headless Plugin APK (Termux-Free Torrent Streaming)

Reference for streaming magnets and torrent hashes inside **MiniApp Runner** using an optional `torrserver` **Headless Plugin APK** (unbundled from the main Runner APK since `v1.1.0`, loaded via `com.omerkurdi.miniapprunner.PLUGIN` at `http://127.0.0.1:8090`).

> **Permission Gate (`v1.1.1+`):** All `torrServer*` calls require the per-MiniApp **`Plugins`** permission (`BridgePermissionGroup.PLUGINS` / `"plugins"`) **in addition to** Runner-level SHA-256 certificate pinning in **Settings → Headless Plugins**.

## Contents
- [1. Manifest Pre-Warm & Core Bridge APIs](#1-manifest-pre-warm--core-bridge-apis)
- [2. Adding Torrents, Selecting Video Files & Streaming](#2-adding-torrents-selecting-video-files--streaming)
- [3. Battle-Tested TorrServer Reliability Rules](#3-battle-tested-torrserver-reliability-rules)

---

## 1. Manifest Pre-Warm & Core Bridge APIs

Enable parallel startup pre-warming on `Dispatchers.IO` in `miniapp.json`:
```json
{
  "keepAlive": false,
  "torrServer": true
}
```
*(Or pass an options object: `{ "enabled": true, "cacheSizeMb": 512, "useDisk": true, "removeCacheOnDrop": false }`.)*

Disk cache lives in Android's Cache directory (`externalCacheDir/torrserver/cache`, tracked per MiniApp hash ownership, reclaimable via Android Clear Cache or Runner Storage Console, and auto-stops after 2 minutes idle when all client MiniApps close). Note that TorrServer's piece cache is separate from ExoPlayer's `SimpleCache` offline range cache.

| Method | Purpose |
| :--- | :--- |
| `MiniApp.isTorrServerAvailable()` | Check if a `torrserver` Headless Plugin APK with a valid `libtorrserver.so` binary is installed |
| `MiniApp.torrServerStartAsync(opts)` | Start or reuse TorrServer, waits for `/echo`, returns `{ ok, running, port, url, version, cacheDir }` |
| `MiniApp.torrServerConfigureAsync(opts)` | Update `BTSets` live: `{ cacheSizeMb, useDisk, removeCacheOnDrop, readerReadAHead, preloadCache, savePath, connectionsLimit }` |
| `MiniApp.torrServerStatusAsync()` | Returns `{ available, running, port, url, version, cacheDir, cacheBytes, cacheFiles }` |
| `MiniApp.torrServerGetBaseUrl()` | Returns base URL (default `"http://127.0.0.1:8090"`) |
| `MiniApp.torrServerGetStreamUrl(hashOrMagnet, fileId, fileName)` | Builds `http://127.0.0.1:8090/stream/<name>?link=...&index=<fileId>&play` (**note:** `file_stats[].id` is **1-based**) |
| `MiniApp.torrServerClearCacheAsync(hashOrEmpty)` | Deletes one torrent hash or `""` to wipe all TorrServer cache |
| `MiniApp.torrServerStop()` | Stops TorrServer process (keeps disk files if `removeCacheOnDrop: false`) |

---

## 2. Adding Torrents, Selecting Video Files & Streaming

Use `MiniApp.fetchAsync()` (OkHttp, bypasses WebView CORS) against `${srv.url}/torrents`:

```javascript
if (!MiniApp.isTorrServerAvailable()) { /* show friendly message */ }

const srv = await MiniApp.torrServerStartAsync({
  cacheSizeMb: 512,
  useDisk: true,
  removeCacheOnDrop: false,
  readerReadAHead: 95,
  preloadCache: 8,         // keep initial preload capped (~2-20 MB)! See rule #1 below
  connectionsLimit: 80
});

// Add magnet and inspect file_stats:
const add = await MiniApp.fetchAsync(`${srv.url}/torrents`, {
  method: "POST",
  headers: { "Content-Type": "application/json" },
  body: JSON.stringify({ action: "add", link: magnetUri, save_to_db: true })
});
const info = JSON.parse(add.text || add.body || "{}");

// For multi-file series torrents, inspect info.file_stats and match episode SxxExx or largest video!
// IMPORTANT: TorrServer file_stats[].id is 1-based; Stremio stream.fileIdx is usually 0-based (id = fileIdx + 1).
const streamUrl = MiniApp.torrServerGetStreamUrl(info.hash, fileId, fileName);

// Poll live torrent telemetry:
const statRes = await MiniApp.fetchAsync(`${srv.url}/torrents`, {
  method: "POST",
  headers: { "Content-Type": "application/json" },
  body: JSON.stringify({ action: "get", hash: info.hash })
});
// Key fields: active_peers, total_peers, connected_seeders, download_speed, preloaded_bytes, file_stats, torrent_size
```

---

## 3. Battle-Tested TorrServer Reliability Rules

1. **NEVER Let `preloadCache` Scale Up Into Hundreds of MB**:
   - In TorrServer `BTSets`, `preloadCache` is a **percentage of `cacheSizeMb`** waited for before `/stream/...` answers!
   - If the user sets `cacheSizeMb: 4096` (4 GB) or `8192` (8 GB) and you leave `preloadCache: 50`, TorrServer tries to pre-download **2–4 GB** before serving byte 0—causing ExoPlayer / OkHttp to hit read timeout on cold start!
   - **Rule**: Keep initial preload capped around **~24 MB total**, e.g.:
     ```javascript
     const cacheSizeMb = Number(settings.torrCacheMb) || 512;
     const preloadCache = Math.max(2, Math.min(20, Math.round(2400 / cacheSizeMb)));
     ```
     Pair with `readerReadAHead: 95`, `useDisk: true`, `removeCacheOnDrop: false`, and `connectionsLimit: 80`.

2. **Never Confuse Cached Playback with `"0 peers · stalled"`**:
   - When ExoPlayer already has >= 10s–180s buffered on disk (`SimpleCache` / ExoPlayer buffer), ExoPlayer stops reading from TorrServer's HTTP socket, so TorrServer idles down (`download_speed === 0` and `active_peers === 0`).
   - Do **not** blindly show `stalled` when `dlSpeed === 0 && activePeers === 0`! Track `bufferedMs` over ~2s: if `isPlaying && aheadMs >= 10_000` and ExoPlayer's `bufferedMs` keeps advancing (`>= 4000ms` gain while idle), mark `playingFromCache = true` and show **`✓ Cached (Xm)`** (clear `playingFromCache` if `aheadMs < 8000` so true stalls below 8s still surface).

3. **Implement Non-Destructive Sleep (`action: "drop"`) + Manual `[⏸ Sleep]` / `[▶ Wake]`**:
   - Calling `torrServerStop()` kills the local HTTP daemon—breaking subsequent uncached seeks and slow to restart.
   - Instead, **Sleep** by canceling active `inlinePlayerCancelBuffer()` and dropping the torrent from active swarm (`POST /torrents` `{ action: "drop", hash }`). Because `removeCacheOnDrop: false`, TorrServer disk pieces stay intact while battery/network radio go completely idle!
   - **Wake** by ensuring `torrServerStartAsync()` and re-posting `{ action: "add", link: magnet, save_to_db: true }`.
   - Always render an explicit `[⏸ Sleep]` / `[▶ Wake]` pill button in the player HUD so the user can pause/resume P2P connections anytime, AND wake automatically before the cached buffer runs dry (`aheadMs <= 12s` if playing from cache, or `<= 2–4m` otherwise).
   - Guard against wake->sleep thrashing: never re-trigger `sleepTorrServer()` on the tick right after waking to pre-buffer further ahead!

4. **Offer Direct Torrent Bypass & Full-File Download Fallback**:
   - During aggressive error recovery (`retryCount >= 3` while **online**), switch `cacheEnabled: false` (Direct Torrent Stream mode) so any `SimpleCache` lock conflict on a torrent HTTP stream resolves cleanly.
   - Expose a **Direct Torrent Stream** setting toggle and a **"Download Full File to Phone"** shortcut (`downloadFileEx` using the active local stream URL so Android DownloadManager benefits from already-cached TorrServer pieces).

5. **Always Reuse Offline Cached Torrents Without Requiring Network**:
   - When the user clicks a movie/episode offline (`!navigator.onLine`) and you have `torrentHash` + deterministic `torrServerGetStreamUrl(hash, fileId, fileName)` (deterministic URL -> deterministic `cacheKey = MiniApp.videoCacheResolveKey(url)`), skip `torrServerStartAsync()` / peer waiting and hand `{ url: "", cacheKey, offlineOnly: true, startPositionMs }` straight to `inlinePlayerStartEx()`.
