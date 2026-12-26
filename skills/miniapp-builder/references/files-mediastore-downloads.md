# Native File I/O, MediaStore & DownloadManager

Reference for Pure Native file operations, device media discovery/thumbnails, and background downloads inside **MiniApp Runner**—zero Termux/Shizuku shell overhead required.

## Contents
- [1. Direct Native File I/O & File Manager](#1-direct-native-file-io--file-manager)
- [2. Native MediaStore & Cached Thumbnails](#2-native-mediastore--cached-thumbnails)
- [3. Native Android DownloadManager (`downloadFile` / `downloadFileEx`)](#3-native-android-downloadmanager-downloadfile--downloadfileex)

---

## 1. Direct Native File I/O & File Manager

Bypasses WebView CORS and `file://` restrictions. Relative paths (`"response.json"`, `"cache/data.json"`, `"."`) automatically resolve relative to the current MiniApp's folder; absolute `/...` paths are also supported. Async ops run on `Dispatchers.IO` and trigger `MediaScannerConnection` automatically.

```javascript
const bridge = window.Android || window.MiniApp;

// Dynamic app & heavy-data directories (never hardcode /sdcard/Download/MiniApps/...)
const appDir = bridge.getAppDir();   // current MiniApp folder
const dataDir = bridge.getDataDir(); // matching Data/<app_name>/ folder (auto-created)

// Sync text & binary (Base64) file helpers (text read capped at 16 MB; Base64 capped at ~32 MB)
bridge.writeFile("request.json", JSON.stringify(payload, null, 2));
const jsonStr = bridge.readFile("response.json");
const okBin = bridge.writeFileBase64("/sdcard/Pictures/edited.jpg", dataUrlOrBase64); // strips data:...;base64, prefix, creates parent dirs, triggers MediaScanner
const b64Str = bridge.readFileBase64("/sdcard/Pictures/edited.jpg"); // single-line NO_WRAP, 32 MB cap (returns "" if missing/too large)
const exists = bridge.fileExists("/sdcard/Download/movie.srt");

// Async Native File Manager (use typeof === "object" guard across bridge versions)
const listing = await bridge.listDirectoryAsync("/sdcard/Download", { showHidden: false });
const stats = await bridge.getStorageStatsAsync();
const info = await bridge.getFileInfoAsync("/sdcard/Download/file.mp4");
await bridge.mkdirAsync(`${dataDir}/subtitles`);
await bridge.renameFileAsync("/sdcard/Download/a.txt", "b.txt");
await bridge.moveFileAsync("/sdcard/Download/b.txt", "/sdcard/Download/MyFolder/b.txt");
await bridge.copyFileAsync("/sdcard/Download/MyFolder/b.txt", "/sdcard/Download/c.txt");
await bridge.deleteFileAsync("/sdcard/Download/c.txt", false);
await bridge.deleteRecursiveAsync(`${dataDir}/tmp`);

// Open or share local files natively via FileProvider (content:// URIs, zero Shizuku needed)
bridge.openFile("/sdcard/Download/video.mp4"); // optional 2nd arg: mimeType, 3rd arg: optionsJson { packageName?, showChooser?, chooserTitle? }
bridge.openFile("/sdcard/Download/doc.pdf", "application/pdf", JSON.stringify({ packageName: "com.flyersoft.moonreaderp", showChooser: false }));
bridge.openExternalUrl("https://example.com", JSON.stringify({ packageName: "com.android.chrome", showChooser: false })); // blocks raw file:// URLs
bridge.shareFile("/sdcard/Download/photo.jpg", "image/jpeg", "Share Photo");
bridge.shareFiles(JSON.stringify(["/sdcard/a.jpg", "/sdcard/b.jpg"]));

// Local WebView HTTP stream URL (supports HTTP 206 Range seeking, falls back to file://)
const playableUrl = bridge.getMediaStreamUrl(`${dataDir}/audio/episode1.mp3`);
```

*(Note: Never use `ls`, `find`, `rm`, `mv`, `cp`, or `am start` via Termux/Shizuku when these native bridge methods apply.)*

---

## 2. Native MediaStore & Cached Thumbnails

Runs in ~15–40 ms using Android `MediaStore` and streams memory/disk-cached thumbnails via `https://miniapp.local/__thumb__`—never shell out to `find /sdcard/` for gallery, photo, video, or audio pickers.

```javascript
// Query MediaStore: type = "images" | "videos" | "audio" | "all" (or singular "image" | "video")
const res = await bridge.queryMediaAsync({ type: "images", limit: 120, offset: 0 });
const folders = await bridge.getMediaFoldersAsync("images");

// Fast change detection on visibilitychange / focus (eliminates manual Scan buttons)
const version = await bridge.getMediaStoreVersionAsync("images");

// Cached thumbnail URL — ALWAYS pass all 4 args: (pathOrUri, sizePx, "image"|"video"|"audio", dateModifiedMs)
const thumbSrc = item.thumbnailUrl
  || bridge.getThumbnailUrl(item.path, 320, "image", Number(item.dateModified) || 0);

// Optional maintenance:
bridge.clearThumbnailCache();
bridge.scanMediaFile("/sdcard/Download/saved.mp4"); // index newly downloaded/exported media
```

---

## 3. Native Android DownloadManager (`downloadFile` / `downloadFileEx`)

Saves directly into Android `Downloads` with live system progress notifications and automatic WebView cookie attachment when no explicit `Cookie` header is provided. Never use `<a download>` blob tricks or Termux `curl` when downloading user files.

```javascript
const dl = MiniApp.downloadFileEx(url, "video.mkv", {
  Referer: "https://example.com/",
  "User-Agent": "Mozilla/5.0"
});
// Raw JSON method also exists on window.Android: downloadFile(url, fileName, headersJson)

if (dl.ok) {
  const st = MiniApp.getDownloadStatusObj(dl.downloadId);
  // st.status: "pending" | "running" | "paused" | "successful" | "failed"
  // st.progress (0-100), st.bytesDownloaded, st.totalBytes, st.localUri, st.title, st.reason
}
MiniApp.cancelDownload(dl.downloadId);
```

Pair with `MiniApp.scanMediaFile(path)` if exporting directly via file writes into public folders so gallery apps see new items immediately.
