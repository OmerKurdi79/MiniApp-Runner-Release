package com.example.sniffer

import android.content.Context
import android.util.Log
import android.webkit.WebView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight, O(1) HashSet-based Native Ad, Popunder & Popup Blocker for the embedded browser.
 *
 * Design goals:
 * - Zero per-request Regexes on normal traffic; pure string slicing + HashSet dot-walking
 *   (rotating popunder path regex only runs after a 2-char O(1) prefix check).
 * - Zero main-thread disk I/O; bundled `assets/adblock_hosts.txt` + cached external filter lists
 *   in `filesDir/adblock_lists/` load lazily on `Dispatchers.IO`.
 * - Smart popup detection (1DM+-style): allows real user-tapped `<a target="_blank">` links to
 *   clean domains while blocking script-hijacked `window.open` / invisible overlay popups.
 * - Never breaks direct media streams/files (.m3u8, .mpd, .mp4, .mkv, .webm, .ts, .aac, .mp3, .srt, .vtt).
 * - Supports 1-tap per-site bypass (`allowlistHosts`, `popupAllowlistHosts`), runtime custom
 *   block/allow hosts & URL patterns, local filter files, and downloadable remote filter lists.
 */
class BrowserAdBlockEngine(
    private val bundledHostsOverride: Set<String>? = null
) {
    private sealed class PatternRule {
        data class Substring(val needleLower: String) : PatternRule()
        data class RegexRule(val regex: Regex) : PatternRule()
    }

    @Volatile var adBlockEnabled: Boolean = true
    @Volatile var popupBlockEnabled: Boolean = true
    @Volatile var strictAllPopups: Boolean = false

    @Volatile var allowlistHosts: Set<String> = emptySet()
        private set
    @Volatile var popupAllowlistHosts: Set<String> = emptySet()
        private set
    @Volatile var customBlockHosts: Set<String> = emptySet()
        private set
    @Volatile var customAllowHosts: Set<String> = emptySet()
        private set
    @Volatile var extraFilterHosts: Set<String> = emptySet()
        private set
    @Volatile private var customBlockPatterns: List<PatternRule> = emptyList()
    @Volatile private var customBlockPatternStrings: List<String> = emptyList()

    private fun effectiveBaseBlockHosts(): Set<String> {
        return bundledHostsOverride ?: sharedCombinedHosts
    }

    fun getActiveHostCount(): Int {
        return effectiveBaseBlockHosts().size + extraFilterHosts.size + customBlockHosts.size
    }

    /**
     * Replaces runtime extra host set (e.g., parsed from external local filter files on Dispatchers.IO).
     */
    fun setExtraFilterHosts(hosts: Set<String>) {
        extraFilterHosts = if (hosts.isEmpty()) emptySet() else HashSet(hosts)
    }

    /**
     * Parses local filter files off the main thread on [Dispatchers.IO] and merges them into
     * an immutable O(1) HashSet for this engine.
     */
    fun loadFilterFilesAsync(
        context: Context,
        scope: CoroutineScope,
        pathsJson: String?,
        onLoaded: ((Int) -> Unit)? = null
    ): Boolean {
        val rawPaths = parseStringJsonArray(pathsJson) ?: return false
        val appCtx = context.applicationContext
        scope.launch(Dispatchers.IO) {
            val loaded = loadFilterFilesSync(appCtx, rawPaths)
            setExtraFilterHosts(loaded)
            onLoaded?.invoke(getActiveHostCount())
        }
        return true
    }

    /**
     * Checks whether [host] (or any of its parent domains) is blocked by custom, extra-file,
     * cached-list, or bundled rules, respecting [customAllowHosts].
     */
    fun shouldBlockHost(host: String?): Boolean {
        val normalized = normalizeHost(host) ?: return false
        if (matchesNormalizedHostSet(normalized, customAllowHosts)) return false
        if (matchesNormalizedHostSet(normalized, customBlockHosts)) return true
        if (matchesNormalizedHostSet(normalized, extraFilterHosts)) return true
        return matchesNormalizedHostSet(normalized, effectiveBaseBlockHosts())
    }

    fun isPageAllowlistedForAds(pageUrl: String?): Boolean {
        val host = extractHost(pageUrl) ?: return false
        return matchesNormalizedHostSet(host, allowlistHosts)
    }

    fun isPageAllowlistedForPopups(pageUrl: String?): Boolean {
        val host = extractHost(pageUrl) ?: return false
        return matchesNormalizedHostSet(host, allowlistHosts) ||
            matchesNormalizedHostSet(host, popupAllowlistHosts)
    }

    /**
     * Fast subresource / popunder URL path & pattern matcher for rotating anti-adblock loaders
     * (e.g., `/r<hex>/<zone>` ProfitOn/AdMaven loaders, `/api/rt`, and user-supplied patterns).
     * Never matches direct media streams/files.
     */
    fun shouldBlockUrlPattern(
        url: String?,
        isForMainFrame: Boolean = false
    ): Boolean {
        if (url.isNullOrBlank()) return false
        if (!isHttpOrHttps(url)) return false
        if (isDirectMediaUrl(url)) return false

        val path = extractPath(url)
        if (path != null) {
            // Fast 2-char O(1) guard before running rotating hex/zone regex (^/r[0-9a-f]{10,}/\d+$)
            if (path.length >= 14 && path[0] == '/' && (path[1] == 'r' || path[1] == 'R')) {
                if (ROTATING_POPUNDER_PATH_REGEX.matches(path)) {
                    return true
                }
            }
            // Block rotating popunder config/beacon endpoints like /api/rt on subresource requests
            if (!isForMainFrame && path.endsWith("/api/rt", ignoreCase = true)) {
                return true
            }
        }

        val patterns = customBlockPatterns
        if (patterns.isNotEmpty() && !isForMainFrame) {
            val lowerUrl = url.lowercase(Locale.US)
            for (rule in patterns) {
                when (rule) {
                    is PatternRule.Substring -> if (lowerUrl.contains(rule.needleLower)) return true
                    is PatternRule.RegexRule -> if (rule.regex.containsMatchIn(url)) return true
                }
            }
        }
        return false
    }

    /**
     * Decides whether a WebView network request in `shouldInterceptRequest` should be blocked.
     */
    fun shouldBlock(
        requestUrl: String?,
        pageUrl: String? = null,
        isForMainFrame: Boolean = false
    ): Boolean {
        if (!adBlockEnabled) return false
        if (requestUrl.isNullOrBlank()) return false
        if (!isHttpOrHttps(requestUrl)) return false
        if (isPageAllowlistedForAds(pageUrl)) return false
        if (isDirectMediaUrl(requestUrl)) return false

        val reqHost = extractHost(requestUrl) ?: return false
        if (matchesNormalizedHostSet(reqHost, customAllowHosts)) return false

        if (isForMainFrame) {
            if (matchesNormalizedHostSet(reqHost, customBlockHosts)) return true
            // Only block bundled/list ad domains on main-frame when redirected cross-site
            // from an active page, so direct user navigation is never unexpectedly blocked.
            val pageHost = extractHost(pageUrl)
            if (pageHost != null && !isSameSiteOrSubdomain(reqHost, pageHost)) {
                if (matchesNormalizedHostSet(reqHost, extraFilterHosts)) return true
                if (matchesNormalizedHostSet(reqHost, effectiveBaseBlockHosts())) return true
            }
            return false
        }

        if (matchesNormalizedHostSet(reqHost, customBlockHosts)) return true
        if (matchesNormalizedHostSet(reqHost, extraFilterHosts)) return true
        if (matchesNormalizedHostSet(reqHost, effectiveBaseBlockHosts())) return true
        return shouldBlockUrlPattern(requestUrl, isForMainFrame = false)
    }

    /**
     * Decides whether a top-level navigation / redirect in `shouldOverrideUrlLoading`
     * should be cancelled as an ad/popunder redirect.
     */
    fun shouldBlockNavigationRedirect(
        targetUrl: String?,
        pageUrl: String? = null
    ): Boolean {
        if (!adBlockEnabled) return false
        if (targetUrl.isNullOrBlank()) return false
        if (!isHttpOrHttps(targetUrl)) return false
        if (isPageAllowlistedForAds(pageUrl)) return false
        if (isDirectMediaUrl(targetUrl)) return false

        val targetHost = extractHost(targetUrl) ?: return false
        if (shouldBlockHost(targetHost)) return true
        return shouldBlockUrlPattern(targetUrl, isForMainFrame = true)
    }

    /**
     * Backwards-compatible overload: treats unknown hit-test as a non-anchor popup.
     */
    fun shouldBlockPopup(
        pageUrl: String?,
        isUserGesture: Boolean
    ): Boolean {
        return shouldBlockPopup(
            pageUrl = pageUrl,
            isUserGesture = isUserGesture,
            hitTestType = WebView.HitTestResult.UNKNOWN_TYPE,
            hitUrl = null
        )
    }

    /**
     * Smart 1DM+-style popup decision for `WebChromeClient.onCreateWindow`:
     * Allows opening a new tab ONLY IF:
     *  - `popupBlockEnabled == false`, OR page is allowlisted, OR
     *  - `isUserGesture == true` AND `strictAllPopups == false` AND user tapped a real link
     *    (`SRC_ANCHOR_TYPE` or `SRC_IMAGE_ANCHOR_TYPE`) pointing to a clean `http(s)` URL
     *    that does not match ad/popunder host or pattern rules.
     */
    fun shouldBlockPopup(
        pageUrl: String?,
        isUserGesture: Boolean,
        hitTestType: Int,
        hitUrl: String?
    ): Boolean {
        if (!popupBlockEnabled) return false
        if (isPageAllowlistedForPopups(pageUrl)) return false
        if (!isUserGesture) return true
        if (strictAllPopups) return true

        val isAnchorTap = hitTestType == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
            hitTestType == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
        if (!isAnchorTap) return true

        val cleanHit = hitUrl?.trim().orEmpty()
        if (cleanHit.isEmpty() || !isHttpOrHttps(cleanHit)) return true

        val hitHost = extractHost(cleanHit) ?: return true
        if (shouldBlockHost(hitHost)) return true
        if (shouldBlockUrlPattern(cleanHit, isForMainFrame = true)) return true

        return false
    }

    /**
     * Updates runtime blocker configuration from a MiniApp JSON object:
     * `{ "adBlockEnabled": true, "popupBlockEnabled": true, "strictAllPopups": false,
     *    "allowlistHosts": [...], "popupAllowlistHosts": [...],
     *    "customBlockHosts": [...], "customAllowHosts": [...],
     *    "customBlockPatterns": [...] }`
     *
     * Omitted keys keep their existing values.
     */
    fun updateConfig(configJson: String?): Boolean {
        val trimmed = configJson?.trim().orEmpty()
        if (trimmed.isEmpty()) return true
        return try {
            val obj = JSONObject(trimmed)
            if (obj.has("adBlockEnabled")) {
                adBlockEnabled = obj.optBoolean("adBlockEnabled", adBlockEnabled)
            }
            if (obj.has("popupBlockEnabled")) {
                popupBlockEnabled = obj.optBoolean("popupBlockEnabled", popupBlockEnabled)
            }
            if (obj.has("strictAllPopups")) {
                strictAllPopups = obj.optBoolean("strictAllPopups", strictAllPopups)
            }
            if (obj.has("allowlistHosts")) {
                allowlistHosts = parseHostJsonArray(obj.optJSONArray("allowlistHosts"))
            }
            if (obj.has("popupAllowlistHosts")) {
                popupAllowlistHosts = parseHostJsonArray(obj.optJSONArray("popupAllowlistHosts"))
            }
            if (obj.has("customBlockHosts")) {
                customBlockHosts = parseHostJsonArray(obj.optJSONArray("customBlockHosts"))
            }
            if (obj.has("customAllowHosts")) {
                customAllowHosts = parseHostJsonArray(obj.optJSONArray("customAllowHosts"))
            }
            if (obj.has("customBlockPatterns")) {
                val rawList = parseRawStringList(obj.optJSONArray("customBlockPatterns"))
                customBlockPatternStrings = rawList
                customBlockPatterns = compilePatternRules(rawList)
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed parsing adblock config JSON", e)
            false
        }
    }

    fun toConfigJson(): JSONObject {
        return JSONObject().apply {
            put("adBlockEnabled", adBlockEnabled)
            put("popupBlockEnabled", popupBlockEnabled)
            put("strictAllPopups", strictAllPopups)
            put("bundledHostCount", effectiveBaseBlockHosts().size)
            put("extraFilterHostCount", extraFilterHosts.size)
            put("activeHostCount", getActiveHostCount())
            put("allowlistHosts", JSONArray(allowlistHosts.toList()))
            put("popupAllowlistHosts", JSONArray(popupAllowlistHosts.toList()))
            put("customBlockHosts", JSONArray(customBlockHosts.toList()))
            put("customAllowHosts", JSONArray(customAllowHosts.toList()))
            put("customBlockPatterns", JSONArray(customBlockPatternStrings))
        }
    }

    companion object {
        private const val TAG = "BrowserAdBlockEngine"
        const val BUNDLED_HOSTS_ASSET = "adblock_hosts.txt"
        const val CACHED_LISTS_DIR_NAME = "adblock_lists"
        private const val MAX_REMOTE_LIST_BYTES = 25L * 1024L * 1024L // 25 MB safety cap per list

        private val ROTATING_POPUNDER_PATH_REGEX = Regex("^/r[0-9a-f]{10,}/\\d+$", RegexOption.IGNORE_CASE)

        private val loadStarted = AtomicBoolean(false)
        private val sharedLock = Any()

        @Volatile
        private var sharedBundledHosts: Set<String> = emptySet()

        @Volatile
        private var sharedCachedListHosts: Set<String> = emptySet()

        @Volatile
        private var sharedCombinedHosts: Set<String> = emptySet()

        private val filterDownloadClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .build()
        }

        private val DIRECT_MEDIA_EXTENSIONS: Set<String> = hashSetOf(
            "m3u8", "mpd", "mp4", "mkv", "webm", "ts", "aac", "mp3", "srt", "vtt",
            "m4s", "m4a", "flac", "ogg", "opus", "ass", "ssa"
        )

        fun getCachedListsDir(context: Context): File {
            return File(context.applicationContext.filesDir, CACHED_LISTS_DIR_NAME).apply { mkdirs() }
        }

        /**
         * Lazily loads `assets/adblock_hosts.txt` AND any persisted external filter lists in
         * `filesDir/adblock_lists/` once per process on [Dispatchers.IO].
         * Never throws or crashes if the asset file is missing.
         */
        fun ensureBundledHostsLoadedAsync(context: Context, scope: CoroutineScope) {
            if (!loadStarted.compareAndSet(false, true)) return
            val appCtx = context.applicationContext
            scope.launch(Dispatchers.IO) {
                loadBundledHostsSync(appCtx)
                reloadPersistedFilterListsSync(appCtx)
            }
        }

        /**
         * Synchronous loader for background threads and unit tests. Never crashes if asset is missing.
         */
        fun loadBundledHostsSync(context: Context): Set<String> {
            return try {
                val parsed = context.assets.open(BUNDLED_HOSTS_ASSET).use { stream ->
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                        parseHostList(reader.lineSequence())
                    }
                }
                synchronized(sharedLock) {
                    sharedBundledHosts = parsed
                    rebuildSharedCombinedLocked()
                }
                loadStarted.set(true)
                Log.d(TAG, "Loaded ${parsed.size} bundled adblock hosts")
                parsed
            } catch (e: Exception) {
                Log.w(TAG, "Bundled $BUNDLED_HOSTS_ASSET unavailable: ${e.message}")
                sharedBundledHosts
            }
        }

        /**
         * Reads all persisted `.txt` filter lists from `filesDir/adblock_lists/` and merges them
         * into the shared immutable O(1) lookup set.
         */
        fun reloadPersistedFilterListsSync(context: Context): Set<String> {
            val dir = File(context.applicationContext.filesDir, CACHED_LISTS_DIR_NAME)
            if (!dir.exists() || !dir.isDirectory) {
                synchronized(sharedLock) {
                    sharedCachedListHosts = emptySet()
                    rebuildSharedCombinedLocked()
                }
                return emptySet()
            }
            val merged = HashSet<String>(4096)
            val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".txt") && f.length() > 0L }
                ?: emptyArray()
            for (file in files) {
                parseHostFileInto(file, merged)
            }
            synchronized(sharedLock) {
                sharedCachedListHosts = merged
                rebuildSharedCombinedLocked()
            }
            Log.d(TAG, "Loaded ${merged.size} hosts from ${files.size} persisted filter lists")
            return merged
        }

        /**
         * Loads one or more local filter files (absolute paths or paths relative to
         * `filesDir/adblock_cache` / `filesDir/adblock_lists`) into an immutable HashSet.
         */
        fun loadFilterFilesSync(context: Context, paths: List<String>): Set<String> {
            if (paths.isEmpty()) return emptySet()
            val appCtx = context.applicationContext
            val cacheDir = File(appCtx.filesDir, "adblock_cache")
            val listsDir = File(appCtx.filesDir, CACHED_LISTS_DIR_NAME)
            val merged = HashSet<String>(1024)
            for (rawPath in paths) {
                val trimmed = rawPath.trim()
                if (trimmed.isEmpty()) continue
                val candidate = resolveLocalFilterFile(trimmed, cacheDir, listsDir)
                if (candidate != null && candidate.exists() && candidate.isFile && candidate.canRead()) {
                    parseHostFileInto(candidate, merged)
                }
            }
            return merged
        }

        /**
         * Downloads standard hosts/adblock filter list URLs (StevenBlack, HaGeZi, OISD, Peter Lowe,
         * AdGuard DNS, etc.) via OkHttp on a background thread, saves them under
         * `filesDir/adblock_lists/`, parses & activates them immediately, and returns a JSON summary:
         * `{ ok, hostCount, filesUpdated, failedUrls }`.
         */
        fun updateRemoteFilterListsSync(context: Context, urlsJson: String?): JSONObject {
            val urls = parseStringJsonArray(urlsJson)?.filter { isHttpOrHttps(it) }.orEmpty()
            if (urls.isEmpty()) {
                return JSONObject().apply {
                    put("ok", false)
                    put("hostCount", sharedCombinedHosts.size)
                    put("filesUpdated", 0)
                    put("error", "No valid http(s) filter list URLs provided")
                }
            }

            val listsDir = getCachedListsDir(context)
            var updatedCount = 0
            val failedUrls = JSONArray()

            for (url in urls) {
                val safeName = "list_${sha256Short(url)}.txt"
                val destFile = File(listsDir, safeName)
                val tmpFile = File(listsDir, "$safeName.tmp")
                val ok = downloadFilterListToFile(url, tmpFile, destFile)
                if (ok) {
                    updatedCount++
                } else {
                    runCatching { tmpFile.delete() }
                    failedUrls.put(url)
                }
            }

            if (sharedBundledHosts.isEmpty()) {
                loadBundledHostsSync(context)
            }
            reloadPersistedFilterListsSync(context)

            return JSONObject().apply {
                put("ok", updatedCount > 0)
                put("hostCount", sharedCombinedHosts.size)
                put("filesUpdated", updatedCount)
                if (failedUrls.length() > 0) {
                    put("failedUrls", failedUrls)
                }
            }
        }

        private fun downloadFilterListToFile(url: String, tmpFile: File, destFile: File): Boolean {
            return try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "MiniAppRunner-AdBlock/1.0")
                    .get()
                    .build()
                filterDownloadClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return false
                    val body = resp.body ?: return false
                    val buf = ByteArray(16 * 1024)
                    var written = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(tmpFile).use { output ->
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                written += read
                                if (written > MAX_REMOTE_LIST_BYTES) {
                                    throw IllegalStateException("Filter list exceeds ${MAX_REMOTE_LIST_BYTES / (1024 * 1024)} MB cap")
                                }
                                output.write(buf, 0, read)
                            }
                            output.flush()
                        }
                    }
                    if (written <= 0L) return false
                    if (destFile.exists()) {
                        destFile.delete()
                    }
                    tmpFile.renameTo(destFile)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed downloading filter list $url: ${e.message}")
                false
            }
        }

        private fun resolveLocalFilterFile(rawPath: String, cacheDir: File, listsDir: File): File? {
            if (rawPath.startsWith("file://", ignoreCase = true)) {
                return File(rawPath.removePrefix("file://"))
            }
            if (rawPath.startsWith("/")) {
                return File(rawPath)
            }
            val inCache = File(cacheDir, rawPath)
            if (inCache.exists()) return inCache
            val inLists = File(listsDir, rawPath)
            if (inLists.exists()) return inLists
            return null
        }

        private fun parseHostFileInto(file: File, target: MutableSet<String>) {
            try {
                BufferedReader(InputStreamReader(FileInputStream(file), Charsets.UTF_8), 16 * 1024).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        val host = parseHostLine(line)
                        if (host != null) {
                            target.add(host)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed reading filter file ${file.name}: ${e.message}")
            }
        }

        private fun rebuildSharedCombinedLocked() {
            if (sharedCachedListHosts.isEmpty()) {
                sharedCombinedHosts = sharedBundledHosts
            } else if (sharedBundledHosts.isEmpty()) {
                sharedCombinedHosts = sharedCachedListHosts
            } else {
                val merged = HashSet<String>(sharedBundledHosts.size + sharedCachedListHosts.size)
                merged.addAll(sharedBundledHosts)
                merged.addAll(sharedCachedListHosts)
                sharedCombinedHosts = merged
            }
        }

        fun getBundledHostCount(): Int = sharedBundledHosts.size

        fun getSharedCombinedHostCount(): Int = sharedCombinedHosts.size

        /**
         * Parses a hosts/adblock text list into an immutable HashSet of normalized lowercase hosts.
         */
        fun parseHostList(lines: Sequence<String>): Set<String> {
            val out = HashSet<String>(512)
            for (rawLine in lines) {
                val host = parseHostLine(rawLine)
                if (host != null) {
                    out.add(host)
                }
            }
            return out
        }

        /**
         * Parses a single line from hosts / Adblock-domain syntax:
         * - Ignores blank lines, `#` / `!` / `;` comments, `@@` exceptions, cosmetic rules (`##`).
         * - Strips `0.0.0.0`, `127.0.0.1`, `::1`, `::` prefixes.
         * - Strips leading `||` and trailing `^` / `$options`.
         */
        fun parseHostLine(rawLine: String): String? {
            var line = rawLine.trim()
            if (line.isEmpty()) return null
            val first = line[0]
            if (first == '#' || first == '!' || first == ';') return null
            if (line.startsWith("@@")) return null
            if (line.contains("##") || line.contains("#@#")) return null

            // Strip inline comments
            val hashIdx = line.indexOf('#')
            if (hashIdx >= 0) {
                line = line.substring(0, hashIdx).trim()
                if (line.isEmpty()) return null
            }

            // Strip hosts-file IP prefix (e.g., "0.0.0.0 ads.example.com" or "127.0.0.1\tads.example.com")
            if (line.startsWith("0.0.0.0") || line.startsWith("127.0.0.1") || line.startsWith("::1") || line.startsWith("::")) {
                var wsIdx = -1
                for (i in line.indices) {
                    val c = line[i]
                    if (c == ' ' || c == '\t') {
                        wsIdx = i
                        break
                    }
                }
                if (wsIdx > 0) {
                    line = line.substring(wsIdx + 1).trim()
                    if (line.isEmpty()) return null
                }
            }

            // Strip Adblock Plus domain anchor "||"
            if (line.startsWith("||")) {
                line = line.substring(2)
            }

            // Strip "$..." option suffix if present
            val dollarIdx = line.indexOf('$')
            if (dollarIdx >= 0) {
                line = line.substring(0, dollarIdx)
            }

            // Strip trailing "^" separator
            if (line.endsWith("^")) {
                line = line.substring(0, line.length - 1)
            }

            // Ignore path/wildcard patterns (host-only O(1) lookup)
            if (line.contains('/') || line.contains('*') || line.contains(' ') || line.contains('\t')) {
                return null
            }

            return normalizeHost(line)
        }

        /**
         * Fast O(1) HashSet lookup with dot-walking over parent domains.
         * Example: `sub.ads.example.com` checks `sub.ads.example.com`, `ads.example.com`, `example.com`.
         */
        fun matchesHostSet(rawHost: String?, set: Set<String>): Boolean {
            if (rawHost.isNullOrBlank() || set.isEmpty()) return false
            val host = normalizeHost(rawHost) ?: return false
            return matchesNormalizedHostSet(host, set)
        }

        private fun matchesNormalizedHostSet(host: String, set: Set<String>): Boolean {
            if (set.isEmpty()) return false
            if (host in set) return true
            var dotIdx = host.indexOf('.')
            while (dotIdx >= 0 && dotIdx < host.length - 1) {
                val nextStart = dotIdx + 1
                // Ensure the remaining suffix still contains at least one dot (never match bare TLD like "com")
                val nextDot = host.indexOf('.', nextStart)
                if (nextDot < 0) break
                val parent = host.substring(nextStart)
                if (parent in set) return true
                dotIdx = nextDot
            }
            return false
        }

        /**
         * Normalizes either a bare host (`Ads.Example.COM`) or full URL (`https://Ads.Example.COM/p`)
         * into a lowercase canonical hostname without port or trailing dot.
         */
        fun normalizeHost(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            val candidate = if (trimmed.contains("://")) {
                extractHost(trimmed) ?: return null
            } else {
                var end = trimmed.length
                for (i in trimmed.indices) {
                    val c = trimmed[i]
                    if (c == '/' || c == '?' || c == '#' || c == ':') {
                        end = i
                        break
                    }
                }
                trimmed.substring(0, end)
            }

            var start = 0
            var end = candidate.length
            while (start < end && candidate[start] == '.') start++
            while (end > start && candidate[end - 1] == '.') end--
            if (end <= start) return null

            val host = candidate.substring(start, end).lowercase(Locale.US)
            if (host.indexOf('.') <= 0) return null
            if (host == "0.0.0.0" || host == "127.0.0.1" || host == "localhost.localdomain") return null
            return host
        }

        /**
         * Fast allocation-light host extractor for URLs (zero Regexes, no Uri.parse overhead).
         */
        fun extractHost(url: String?): String? {
            if (url.isNullOrBlank()) return null
            val trimmed = url.trim()
            val schemeIdx = trimmed.indexOf("://")
            val authorityStart = if (schemeIdx >= 0) schemeIdx + 3 else 0
            if (authorityStart >= trimmed.length) return null

            var authorityEnd = trimmed.length
            for (i in authorityStart until trimmed.length) {
                val c = trimmed[i]
                if (c == '/' || c == '?' || c == '#') {
                    authorityEnd = i
                    break
                }
            }
            if (authorityEnd <= authorityStart) return null

            var hostStart = authorityStart
            for (i in authorityStart until authorityEnd) {
                if (trimmed[i] == '@') {
                    hostStart = i + 1
                }
            }
            if (hostStart >= authorityEnd) return null

            if (trimmed[hostStart] == '[') {
                val closeBracket = trimmed.indexOf(']', hostStart)
                if (closeBracket in (hostStart + 1) until authorityEnd) {
                    return trimmed.substring(hostStart + 1, closeBracket).lowercase(Locale.US)
                }
                return null
            }

            var hostEnd = authorityEnd
            for (i in hostStart until authorityEnd) {
                if (trimmed[i] == ':') {
                    hostEnd = i
                    break
                }
            }

            while (hostStart < hostEnd && trimmed[hostStart] == '.') hostStart++
            while (hostEnd > hostStart && trimmed[hostEnd - 1] == '.') hostEnd--
            if (hostEnd <= hostStart) return null

            val host = trimmed.substring(hostStart, hostEnd).lowercase(Locale.US)
            if (host.indexOf('.') <= 0 && host != "localhost") return null
            return host
        }

        /**
         * Fast path extractor (without query string or fragment) using pure index scanning.
         */
        fun extractPath(url: String?): String? {
            if (url.isNullOrBlank()) return null
            val trimmed = url.trim()
            val schemeIdx = trimmed.indexOf("://")
            val searchFrom = if (schemeIdx >= 0) schemeIdx + 3 else 0
            if (searchFrom >= trimmed.length) return null
            val slashIdx = trimmed.indexOf('/', searchFrom)
            if (slashIdx < 0) return "/"
            var end = trimmed.length
            for (i in slashIdx until trimmed.length) {
                val c = trimmed[i]
                if (c == '?' || c == '#') {
                    end = i
                    break
                }
            }
            return trimmed.substring(slashIdx, end)
        }

        /**
         * Returns true if [url] points directly to a media stream, media container, or subtitle file
         * so ad-blocking never breaks media sniffing or playback.
         */
        fun isDirectMediaUrl(url: String?): Boolean {
            if (url.isNullOrBlank()) return false
            var end = url.length
            for (i in url.indices) {
                val c = url[i]
                if (c == '?' || c == '#') {
                    end = i
                    break
                }
            }
            val lastSlash = url.lastIndexOf('/', end - 1)
            val dotIdx = url.lastIndexOf('.', end - 1)
            if (dotIdx <= lastSlash || dotIdx >= end - 1) return false
            val extLen = end - (dotIdx + 1)
            if (extLen !in 2..5) return false
            val ext = url.substring(dotIdx + 1, end).lowercase(Locale.US)
            return ext in DIRECT_MEDIA_EXTENSIONS
        }

        private fun isHttpOrHttps(url: String): Boolean {
            return url.regionMatches(0, "http://", 0, 7, ignoreCase = true) ||
                url.regionMatches(0, "https://", 0, 8, ignoreCase = true)
        }

        private fun isSameSiteOrSubdomain(a: String, b: String): Boolean {
            if (a == b) return true
            if (a.endsWith(".$b") || b.endsWith(".$a")) return true
            return false
        }

        private fun parseHostJsonArray(arr: JSONArray?): Set<String> {
            if (arr == null || arr.length() == 0) return emptySet()
            val out = HashSet<String>(arr.length())
            for (i in 0 until arr.length()) {
                val raw = arr.optString(i, "")
                val host = normalizeHost(raw)
                if (host != null) {
                    out.add(host)
                }
            }
            return out
        }

        private fun parseRawStringList(arr: JSONArray?): List<String> {
            if (arr == null || arr.length() == 0) return emptyList()
            val out = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotEmpty()) out.add(s)
            }
            return out
        }

        private fun parseStringJsonArray(json: String?): List<String>? {
            val trimmed = json?.trim().orEmpty()
            if (trimmed.isEmpty()) return emptyList()
            return try {
                val arr = JSONArray(trimmed)
                parseRawStringList(arr)
            } catch (_: Exception) {
                null
            }
        }

        private fun compilePatternRules(patterns: List<String>): List<PatternRule> {
            if (patterns.isEmpty()) return emptyList()
            val out = ArrayList<PatternRule>(patterns.size)
            for (raw in patterns) {
                if (raw.length > 2 && raw.startsWith("/") && raw.endsWith("/")) {
                    val expr = raw.substring(1, raw.length - 1)
                    runCatching { Regex(expr, RegexOption.IGNORE_CASE) }
                        .onSuccess { out.add(PatternRule.RegexRule(it)) }
                } else {
                    out.add(PatternRule.Substring(raw.lowercase(Locale.US)))
                }
            }
            return out
        }

        private fun sha256Short(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.take(12).joinToString("") { String.format(Locale.US, "%02x", it) }
        }
    }
}
