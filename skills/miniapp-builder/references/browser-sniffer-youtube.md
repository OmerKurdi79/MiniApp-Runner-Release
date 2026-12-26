# Multi-Tab Browser Slot, Media Sniffer, Fetch & YouTube Embeds

Reference for embedded browsing, stream capture, CORS-free HTTP requests, and Error-153-free YouTube embeds inside **MiniApp Runner**.

## Contents
- [1. Network Fetch Hierarchy (Lightest -> Heaviest)](#1-network-fetch-hierarchy-lightest---heaviest)
- [2. Multi-Tab Browser Slot & Media Sniffer](#2-multi-tab-browser-slot--media-sniffer)
- [3. Inline YouTube `<iframe>` Embeds (Zero Error 153)](#3-inline-youtube-iframe-embeds-zero-error-153)

---

## 1. Network Fetch Hierarchy (Lightest -> Heaviest)

Always pick the lightest transport that succeeds for the target endpoint:

1. **Standard `fetch()` (Default First)**: Runs inside Chromium's C++ network stack with zero JS<->Java serialization overhead. Use for CORS-enabled HTTPS JSON APIs and Stremio/addon calls where CORS passes.
2. **`bridge.fetchAsync(url, options)` (OkHttp CORS / Header Bypass)**: Runs native OkHttp inside the Runner process—bypassing CORS blocks, clear-text `http://` restrictions (e.g., local TorrServer or HTTP streams), custom `User-Agent`/`Referer`/`Cookie` needs, and WebView origins. Resolves `{ ok, status, statusText, url, headers, text, truncated?, error? }` (16 MB body cap; `timeoutMs` clamped `500–120000 ms`; wrap with `Promise.race` timeout + `typeof === "string"` guard on older bridges).
   ```javascript
   const res = await bridge.fetchAsync("https://api.example.com/data", {
     method: "POST",
     headers: { "Content-Type": "application/json", "User-Agent": "CustomAgent" },
     body: JSON.stringify({ q: "test" }),
     timeoutMs: 15000
   });
   const obj = typeof res === "string" ? JSON.parse(res) : res;
   if (obj?.ok) console.log(JSON.parse(obj.text));
   ```
3. **Termux `curl` (Last Resort)**: Wakes Termux + bash—reserve strictly for specialized CLI cookies/proxies/binary flows OkHttp cannot handle.

---

## 2. Multi-Tab Browser Slot & Media Sniffer

Use an embedded native browser viewport for login gates, Cloudflare verification, or capturing dynamic video/audio streams instead of hand-rolling fragile fetch scrapers:

- **Viewport & Tabs**:
  - `browserSetViewport(topDp, bottomDp, visible)` — shows/positions native browser overlay cleanly inside your MiniApp chrome
  - `browserCreateTab(url?, optionsJson?)` -> `tabId`
  - `browserNavigate(url, headersJson?, tabId?)`
  - `browserSwitchTab(tabId)` / `browserCloseTab(tabId)` / `browserCloseAllTabs()` / `browserGetTabs()`
  - `browserGoBack(tabId?)` / `browserGoForward(tabId?)` / `browserReloadOrStop(tabId?)`
  - `browserSetUserAgent(uaString?, tabId?)` / `browserSetTextZoom(percent)`
  - `browserFindInPage(query)` / `browserFindNext(forward)` / `browserClearFind()`
  - `browserClearSiteData()` / `browserClearCache()` / `browserClearCookies()`
- **Automation, Ad/Popup Blocker & Stream Sniffer**:
  - `browserSetSnifferEnabled(true)` — captures `.m3u8`, `.mpd`, `.mp4`, `.mkv`, subtitle/file requests
  - `browserSetAdBlockEnabled(enabled)` / `browserSetPopupBlockEnabled(enabled)` — native O(1) host/subdomain ad & popunder blocker (`adblock_hosts.txt`)
  - `browserSetAdBlockConfigEx(configObj)` / `browserSetAdBlockFilterFilesEx(paths)` / `browserUpdateAdBlockListsAsync(urls)` — custom filter rules & async list updates
  - `browserSetUserscripts(scriptsJson)` — inject custom page scripts
  - `browserEvalJsAsync(code, tabId?)` — inspect DOM/variables in active tab
  - `JSON.parse(MiniApp.getSniffedMedia())` / `MiniApp.clearSniffedMedia()`
  - `MiniApp.getCookies(url)` — always pass captured `Cookie` + `Referer` headers into `playVideoOptions()`, `inlinePlayerStartEx()`, or `downloadFileEx()`!
- **Window Events**:
  - `miniapp_sniffed_media` / `window.onSniffedMedia(item)` (`window.LAST_SNIFFED_MEDIA`)
  - `miniapp_popup_blocked` / `window.onPopupBlocked(info)` (`window.LAST_POPUP_BLOCKED`)
  - `miniapp_download_requested` / `window.onDownloadRequested(item)` (`window.LAST_DOWNLOAD_REQUEST`)
  - `miniapp_browser_state` / `window.onBrowserStateChanged(state)` (`window.BROWSER_STATE`)

---

## 3. Inline YouTube `<iframe>` Embeds (Zero Error 153)

Never load `https://www.youtube.com/embed/...` directly from a `file://` MiniApp WebView—YouTube blocks missing/file referrers with **Error 153**.

Always resolve through the Runner-hosted HTTPS wrapper (`https://appassets.androidplatform.net/__embed__/youtube?v=...`) which supplies valid `Referrer-Policy` headers so trailers play inline without launching a full browser tab:

```javascript
const embedUrl = MiniApp.getYouTubeEmbedUrlEx(videoIdOrUrl, {
  autoplay: 1,
  mute: 0,
  start: 0,
  controls: 1,
  loop: 0,
  playsinline: 1,
  nocookie: true
});
iframeEl.src = embedUrl;
```
Also available as string-JSON form `MiniApp.getYouTubeEmbedUrl(idOrUrl, optionsJson)`. When closing a modal that owns an iframe or browser fallback, reset `iframeEl.src = "about:blank"` and call `browserCloseAllTabs()` / `browserSetViewport(0, 0, false)`.
