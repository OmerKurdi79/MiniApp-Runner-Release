package com.example.torrent

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Isolated native plugin managing an embedded arm64-v8a TorrServer Go binary
 * packaged as `jniLibs/arm64-v8a/libtorrserver.so`.
 *
 * Provides localhost HTTP torrent streaming (http://127.0.0.1:8090) directly into
 * Inline/Fullscreen ExoPlayer with configurable RAM or Disk Cache in externalCacheDir
 * (so Android's "Clear Cache" safely reclaims transient torrent files), fast 50ms startup
 * readiness polling, per-MiniApp hash ownership tracking, and automatic idle shutdown
 * to protect battery & RAM when torrent MiniApps close.
 */
object TorrServerManager {
    private const val TAG = "TorrServerManager"
    private const val BINARY_NAME = "libtorrserver.so"
    private const val DEFAULT_PORT = 8090
    private const val DEFAULT_CONNECTIONS_LIMIT = 80
    private const val IDLE_SHUTDOWN_DELAY_MS = 120_000L // 2 minutes grace period after last client exits
    private const val OWNERSHIP_FILE = "torr_ownership.json"

    private val lock = Any()
    private val ownershipLock = Any()
    private val processRef = AtomicReference<Process?>(null)
    private val activeClients = ConcurrentHashMap.newKeySet<String>()
    private val idleHandler = Handler(Looper.getMainLooper())
    private val idleShutdownRunnable = Runnable {
        if (activeClients.isEmpty()) {
            Thread({
                synchronized(lock) {
                    if (activeClients.isEmpty() && isProcessRunningNow()) {
                        Log.i(TAG, "Auto-stopping idle TorrServer daemon after grace period")
                        stopInternalLocked()
                    }
                }
            }, "TorrServer-IdleStop").apply {
                isDaemon = true
                start()
            }
        }
    }

    @Volatile private var activePort: Int = DEFAULT_PORT
    @Volatile private var lastVersion: String = ""

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    private val fastProbeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(350, TimeUnit.MILLISECONDS)
            .readTimeout(450, TimeUnit.MILLISECONDS)
            .writeTimeout(350, TimeUnit.MILLISECONDS)
            .build()
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val MAGNET_BTIH_REGEX = Regex("xt=urn:btih:([A-Fa-f0-9]{40}|[A-Za-z2-7]{32})", RegexOption.IGNORE_CASE)
    private val HEX_HASH_REGEX = Regex("^[A-Fa-f0-9]{40}$")

    fun getBinaryFile(context: Context): File {
        return File(context.applicationInfo.nativeLibraryDir, BINARY_NAME)
    }

    fun getConfigDir(context: Context): File {
        return File(context.applicationContext.filesDir, "torrserver/config").apply { mkdirs() }
    }

    /**
     * Disposable disk cache directory under externalCacheDir so Android's system "Clear Cache"
     * safely reclaims torrent cache without forcing users to wipe all Runner User Data.
     */
    fun getDefaultCacheDir(context: Context): File {
        val base = context.applicationContext.externalCacheDir
            ?: context.applicationContext.cacheDir
        return File(base, "torrserver/cache").apply { mkdirs() }
    }

    /** Legacy location from earlier builds under getExternalFilesDir (still measured & cleaned). */
    private fun getLegacyCacheDir(context: Context): File? {
        val base = context.applicationContext.getExternalFilesDir(null) ?: return null
        val dir = File(base, "torrserver/cache")
        return if (dir.exists()) dir else null
    }

    fun isBinaryAvailable(context: Context): Boolean {
        val bin = getBinaryFile(context)
        return bin.exists() && bin.isFile && bin.length() > 100_000L
    }

    fun isProcessRunningNow(): Boolean {
        val proc = processRef.get() ?: return false
        return isProcessAlive(proc)
    }

    fun isServerResponding(port: Int = activePort): Boolean {
        val echo = queryEcho(port, fast = false)
        if (echo != null) {
            lastVersion = echo
            return true
        }
        return false
    }

    /**
     * Non-stalling localhost probe (<400ms max) safe to call from the JS bridge / ExoPlayer startup path.
     */
    fun isServerRespondingFast(port: Int = activePort): Boolean {
        val echo = queryEcho(port, fast = true)
        if (echo != null) {
            lastVersion = echo
            return true
        }
        return false
    }

    fun registerClient(clientKey: String) {
        if (clientKey.isBlank()) return
        activeClients.add(clientKey)
        cancelPendingIdleShutdown()
    }

    fun unregisterClient(clientKey: String, keepAlive: Boolean = false) {
        if (clientKey.isNotBlank()) {
            activeClients.remove(clientKey)
        }
        if (!keepAlive && activeClients.isEmpty() && isProcessRunningNow()) {
            scheduleIdleShutdown()
        }
    }

    private fun scheduleIdleShutdown() {
        idleHandler.removeCallbacks(idleShutdownRunnable)
        idleHandler.postDelayed(idleShutdownRunnable, IDLE_SHUTDOWN_DELAY_MS)
    }

    private fun cancelPendingIdleShutdown() {
        idleHandler.removeCallbacks(idleShutdownRunnable)
    }

    fun getBaseUrl(port: Int = activePort): String = "http://127.0.0.1:$port"

    fun buildStreamUrl(
        magnetOrHash: String,
        fileIndex: Int = 1,
        fileName: String? = null,
        port: Int = activePort,
        context: Context? = null,
        ownerStorageId: String? = null
    ): String {
        val cleanLink = magnetOrHash.trim()
        if (cleanLink.isEmpty()) return ""
        cancelPendingIdleShutdown()
        if (context != null && !ownerStorageId.isNullOrBlank()) {
            extractInfoHash(cleanLink)?.let { hash ->
                recordHashOwner(context, hash, ownerStorageId)
            }
        }
        val safeName = (fileName?.trim().takeIf { !it.isNullOrBlank() } ?: "video.mkv")
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        val encodedLink = URLEncoder.encode(cleanLink, "UTF-8")
        val encodedName = URLEncoder.encode(safeName, "UTF-8")
        val idx = fileIndex.coerceAtLeast(1)
        return "${getBaseUrl(port)}/stream/$encodedName?link=$encodedLink&index=$idx&play"
    }

    fun start(context: Context, optionsJson: String? = null, clientKey: String? = null): String {
        val opts = parseJsonObject(optionsJson)
        val port = opts?.optInt("port", DEFAULT_PORT)?.takeIf { it in 1024..65535 } ?: DEFAULT_PORT
        val cacheDir = resolveCacheDir(context, opts?.optString("savePath"))
        if (!clientKey.isNullOrBlank()) {
            activeClients.add(clientKey)
        }
        cancelPendingIdleShutdown()

        synchronized(lock) {
            val previousPort = activePort
            activePort = port

            // If already alive on this port (ours or external), apply requested settings and return immediately
            if (isServerRespondingFast(port)) {
                if (opts != null && hasSettingsOverrides(opts)) {
                    applySettingsInternal(context, port, opts, cacheDir)
                }
                return buildStartResultJson(ok = true, port = port, cacheDir = cacheDir, error = null)
            }

            // Clean up any stale process
            destroyProcessLocked()

            val bin = getBinaryFile(context)
            if (!bin.exists() || !bin.isFile) {
                activePort = previousPort
                if (!clientKey.isNullOrBlank()) activeClients.remove(clientKey)
                return buildStartResultJson(
                    ok = false,
                    port = port,
                    cacheDir = cacheDir,
                    error = "Embedded TorrServer binary (libtorrserver.so) is not bundled in this build. Use the full GitHub Release build for embedded torrent streaming."
                )
            }

            val configDir = getConfigDir(context)
            try {
                if (!bin.canExecute()) {
                    bin.setExecutable(true, false)
                }
                val pb = ProcessBuilder(
                    bin.absolutePath,
                    "-p", port.toString(),
                    "-d", configDir.absolutePath
                ).apply {
                    directory(configDir)
                    redirectErrorStream(true)
                }
                val proc = pb.start()
                processRef.set(proc)
                if (activeClients.isEmpty()) {
                    scheduleIdleShutdown()
                }
                startLogDrainThread(proc)

                // Progressive backoff localhost readiness polling (fast cold start, fewer wakeups)
                val deadline = System.currentTimeMillis() + 8_000L
                var ready = false
                var pollDelayMs = 50L
                while (System.currentTimeMillis() < deadline) {
                    if (isServerRespondingFast(port)) {
                        ready = true
                        break
                    }
                    if (!isProcessAlive(proc)) {
                        break
                    }
                    try {
                        Thread.sleep(pollDelayMs)
                        pollDelayMs = (pollDelayMs + 25L).coerceAtMost(200L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }

                if (!ready) {
                    destroyProcessLocked()
                    activePort = previousPort
                    if (!clientKey.isNullOrBlank()) activeClients.remove(clientKey)
                    return buildStartResultJson(
                        ok = false,
                        port = port,
                        cacheDir = cacheDir,
                        error = "TorrServer failed to start on port $port"
                    )
                }

                // Always keep default save path pointed at cacheDir when overrides requested
                if (opts != null && hasSettingsOverrides(opts)) {
                    applySettingsInternal(context, port, opts, cacheDir)
                } else {
                    ensureSavePathMigratedToCacheDir(context, port, cacheDir)
                }

                return buildStartResultJson(ok = true, port = port, cacheDir = cacheDir, error = null)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start TorrServer", e)
                destroyProcessLocked()
                return buildStartResultJson(
                    ok = false,
                    port = port,
                    cacheDir = cacheDir,
                    error = e.localizedMessage ?: "Failed to launch TorrServer"
                )
            }
        }
    }

    fun configure(context: Context, settingsJson: String?): String {
        val opts = parseJsonObject(settingsJson)
            ?: return JSONObject().apply {
                put("ok", false)
                put("error", "Invalid settings JSON")
            }.toString()

        val port = opts.optInt("port", activePort).takeIf { it in 1024..65535 } ?: activePort
        if (!isServerRespondingFast(port)) {
            return JSONObject().apply {
                put("ok", false)
                put("error", "TorrServer is not running on port $port")
            }.toString()
        }

        val cacheDir = resolveCacheDir(context, opts.optString("savePath"))
        val updated = applySettingsInternal(context, port, opts, cacheDir)
        return JSONObject().apply {
            put("ok", updated != null)
            put("port", port)
            put("cacheDir", cacheDir.absolutePath)
            if (updated != null) {
                put("sets", updated)
            } else {
                put("error", "Failed to apply TorrServer settings")
            }
        }.toString()
    }

    fun stop(): Boolean {
        cancelPendingIdleShutdown()
        synchronized(lock) {
            return stopInternalLocked()
        }
    }

    private fun stopInternalLocked(): Boolean {
        // Try polite HTTP /shutdown first so TorrServer flushes its DB cleanly
        runCatching {
            val req = Request.Builder()
                .url("${getBaseUrl(activePort)}/shutdown")
                .get()
                .build()
            fastProbeClient.newCall(req).execute().close()
        }
        val proc = processRef.get()
        if (proc != null) {
            try {
                proc.waitFor(1200L, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
            }
        }
        destroyProcessLocked()
        return true
    }

    /**
     * Returns total bytes and file count across current cacheDir + any legacy cacheDir + config DB.
     */
    fun getCacheStats(context: Context): Pair<Long, Int> {
        val (curBytes, curFiles) = measureDirectory(getDefaultCacheDir(context))
        val legacyDir = getLegacyCacheDir(context)
        val (legBytes, legFiles) = if (legacyDir != null && legacyDir.absolutePath != getDefaultCacheDir(context).absolutePath) {
            measureDirectory(legacyDir)
        } else {
            0L to 0
        }
        return (curBytes + legBytes) to (curFiles + legFiles)
    }

    fun getStatusJson(context: Context): String {
        val available = isBinaryAvailable(context)
        val running = isServerRespondingFast(activePort)
        val cacheDir = getDefaultCacheDir(context)
        val (bytes, files) = getCacheStats(context)
        return JSONObject().apply {
            put("available", available)
            put("running", running)
            put("port", activePort)
            put("url", getBaseUrl(activePort))
            put("version", lastVersion)
            put("cacheDir", cacheDir.absolutePath)
            put("cacheBytes", bytes)
            put("cacheFiles", files)
        }.toString()
    }

    fun clearCacheForOwner(context: Context, ownerStorageId: String): Int {
        if (ownerStorageId.isBlank()) return 0
        val ownedHashes = synchronized(ownershipLock) {
            val map = readOwnershipMapLocked(context)
            map.entries.filter { it.value == ownerStorageId }.map { it.key }
        }
        if (ownedHashes.isEmpty()) return 0

        var removed = 0
        val running = isServerRespondingFast(activePort)
        for (hash in ownedHashes) {
            if (running) {
                val body = JSONObject().apply {
                    put("action", "rem")
                    put("hash", hash)
                }.toString()
                if (postJson("${getBaseUrl(activePort)}/torrents", body) != null) {
                    removed++
                }
            }
            removeHashOwner(context, hash)
        }
        return removed
    }

    fun clearCacheAndStop(context: Context): Long {
        val (beforeBytes, _) = getCacheStats(context)
        stop()
        // Purge remaining disk cache files only after daemon shutdown to avoid corrupting live handles
        deleteChildrenRecursively(getDefaultCacheDir(context))
        getLegacyCacheDir(context)?.let { deleteChildrenRecursively(it) }
        synchronized(ownershipLock) {
            runCatching { File(getConfigDir(context), OWNERSHIP_FILE).delete() }
        }
        val (afterBytes, _) = getCacheStats(context)
        return (beforeBytes - afterBytes).coerceAtLeast(0L)
    }

    fun clearCache(context: Context, hashOrNull: String? = null): String {
        val hash = hashOrNull?.trim().orEmpty()
        val cacheDir = getDefaultCacheDir(context)
        val legacyDir = getLegacyCacheDir(context)

        return try {
            if (hash.isNotEmpty() && !hash.equals("all", ignoreCase = true)) {
                var removedViaApi = false
                if (isServerRespondingFast(activePort)) {
                    val body = JSONObject().apply {
                        put("action", "rem")
                        put("hash", hash)
                    }.toString()
                    removedViaApi = postJson("${getBaseUrl(activePort)}/torrents", body) != null
                }
                removeHashOwner(context, hash.lowercase(Locale.US))
                val (remainingBytes, remainingFiles) = getCacheStats(context)
                return JSONObject().apply {
                    put("ok", removedViaApi)
                    put("hash", hash)
                    put("remainingCacheBytes", remainingBytes)
                    put("remainingCacheFiles", remainingFiles)
                }.toString()
            }

            // Clear ALL torrents via API if running
            if (isServerRespondingFast(activePort)) {
                val listRaw = postJson("${getBaseUrl(activePort)}/torrents", """{"action":"list"}""")
                if (!listRaw.isNullOrBlank()) {
                    runCatching {
                        val arr = JSONArray(listRaw)
                        for (i in 0 until arr.length()) {
                            val itemHash = arr.optJSONObject(i)?.optString("hash", "").orEmpty()
                            if (itemHash.isNotBlank()) {
                                val remBody = JSONObject().apply {
                                    put("action", "rem")
                                    put("hash", itemHash)
                                }.toString()
                                postJson("${getBaseUrl(activePort)}/torrents", remBody)
                            }
                        }
                    }
                }
            }

            val (beforeBytes, _) = getCacheStats(context)
            deleteChildrenRecursively(cacheDir)
            if (legacyDir != null && legacyDir.absolutePath != cacheDir.absolutePath) {
                deleteChildrenRecursively(legacyDir)
            }
            synchronized(ownershipLock) {
                runCatching { File(getConfigDir(context), OWNERSHIP_FILE).delete() }
            }
            val (afterBytes, afterFiles) = getCacheStats(context)

            JSONObject().apply {
                put("ok", true)
                put("freedBytes", (beforeBytes - afterBytes).coerceAtLeast(0L))
                put("remainingCacheBytes", afterBytes)
                put("remainingCacheFiles", afterFiles)
            }.toString()
        } catch (e: Exception) {
            Log.w(TAG, "clearCache failed", e)
            JSONObject().apply {
                put("ok", false)
                put("error", e.localizedMessage ?: "Failed to clear cache")
            }.toString()
        }
    }

    private fun ensureSavePathMigratedToCacheDir(context: Context, port: Int, cacheDir: File) {
        val baseUrl = getBaseUrl(port)
        val currentRaw = postJson("$baseUrl/settings", """{"action":"get"}""") ?: return
        val sets = runCatching { JSONObject(currentRaw) }.getOrNull() ?: return
        var dirty = false
        val currentPath = sets.optString("TorrentsSavePath", "")
        val legacyPath = getLegacyCacheDir(context)?.absolutePath
        if (currentPath.isBlank() || (legacyPath != null && currentPath == legacyPath)) {
            sets.put("TorrentsSavePath", cacheDir.absolutePath)
            dirty = true
        }
        val currentConnLimit = sets.optInt("ConnectionsLimit", 0)
        if (currentConnLimit <= 25) {
            sets.put("ConnectionsLimit", DEFAULT_CONNECTIONS_LIMIT)
            dirty = true
        }
        if (dirty) {
            val payload = JSONObject().apply {
                put("action", "set")
                put("sets", sets)
            }.toString()
            postJson("$baseUrl/settings", payload)
        }
    }

    private fun applySettingsInternal(
        context: Context,
        port: Int,
        opts: JSONObject,
        cacheDir: File
    ): JSONObject? {
        val baseUrl = getBaseUrl(port)
        val currentRaw = postJson("$baseUrl/settings", """{"action":"get"}""") ?: return null
        val sets = runCatching { JSONObject(currentRaw) }.getOrNull() ?: return null

        if (opts.has("cacheSizeMb")) {
            val mb = opts.optLong("cacheSizeMb", 64L).coerceAtLeast(16L)
            sets.put("CacheSize", mb * 1024L * 1024L)
        } else if (opts.has("CacheSize")) {
            sets.put("CacheSize", opts.optLong("CacheSize"))
        }

        if (opts.has("useDisk") || opts.has("UseDisk")) {
            val useDisk = if (opts.has("useDisk")) opts.optBoolean("useDisk") else opts.optBoolean("UseDisk")
            sets.put("UseDisk", useDisk)
            if (useDisk) {
                sets.put("TorrentsSavePath", cacheDir.absolutePath)
            }
        }

        if (opts.has("savePath") || opts.has("TorrentsSavePath")) {
            sets.put("TorrentsSavePath", cacheDir.absolutePath)
        } else if (sets.optBoolean("UseDisk", false) && sets.optString("TorrentsSavePath", "").isBlank()) {
            sets.put("TorrentsSavePath", getDefaultCacheDir(context).absolutePath)
        }

        if (opts.has("removeCacheOnDrop") || opts.has("RemoveCacheOnDrop")) {
            val rem = if (opts.has("removeCacheOnDrop")) {
                opts.optBoolean("removeCacheOnDrop")
            } else {
                opts.optBoolean("RemoveCacheOnDrop")
            }
            sets.put("RemoveCacheOnDrop", rem)
        }

        if (opts.has("readerReadAHead") || opts.has("ReaderReadAHead")) {
            val pct = (if (opts.has("readerReadAHead")) opts.optInt("readerReadAHead", 95) else opts.optInt("ReaderReadAHead", 95))
                .coerceIn(5, 100)
            sets.put("ReaderReadAHead", pct)
        }

        if (opts.has("preloadCache") || opts.has("PreloadCache")) {
            val pct = (if (opts.has("preloadCache")) opts.optInt("preloadCache", 50) else opts.optInt("PreloadCache", 50))
                .coerceIn(0, 100)
            sets.put("PreloadCache", pct)
        }

        if (opts.has("connectionsLimit") || opts.has("ConnectionsLimit")) {
            val limit = (if (opts.has("connectionsLimit")) opts.optInt("connectionsLimit", DEFAULT_CONNECTIONS_LIMIT) else opts.optInt("ConnectionsLimit", DEFAULT_CONNECTIONS_LIMIT))
                .coerceIn(5, 250)
            sets.put("ConnectionsLimit", limit)
        } else if (sets.optInt("ConnectionsLimit", 0) <= 25) {
            sets.put("ConnectionsLimit", DEFAULT_CONNECTIONS_LIMIT)
        }

        val payload = JSONObject().apply {
            put("action", "set")
            put("sets", sets)
        }.toString()

        return if (postJson("$baseUrl/settings", payload) != null) sets else null
    }

    private fun hasSettingsOverrides(opts: JSONObject): Boolean {
        val keys = listOf(
            "cacheSizeMb", "CacheSize",
            "useDisk", "UseDisk",
            "removeCacheOnDrop", "RemoveCacheOnDrop",
            "readerReadAHead", "ReaderReadAHead",
            "preloadCache", "PreloadCache",
            "savePath", "TorrentsSavePath",
            "connectionsLimit", "ConnectionsLimit"
        )
        return keys.any { opts.has(it) }
    }

    private fun extractInfoHash(magnetOrHash: String): String? {
        val trimmed = magnetOrHash.trim()
        if (HEX_HASH_REGEX.matches(trimmed)) return trimmed.lowercase(Locale.US)
        val match = MAGNET_BTIH_REGEX.find(trimmed) ?: return null
        return match.groupValues.getOrNull(1)?.lowercase(Locale.US)
    }

    private fun recordHashOwner(context: Context, hash: String, storageId: String) {
        if (hash.isBlank() || storageId.isBlank()) return
        synchronized(ownershipLock) {
            val map = readOwnershipMapLocked(context)
            if (map[hash] != storageId) {
                map[hash] = storageId
                writeOwnershipMapLocked(context, map)
            }
        }
    }

    private fun removeHashOwner(context: Context, hash: String) {
        if (hash.isBlank()) return
        synchronized(ownershipLock) {
            val map = readOwnershipMapLocked(context)
            if (map.remove(hash) != null) {
                writeOwnershipMapLocked(context, map)
            }
        }
    }

    private fun readOwnershipMapLocked(context: Context): MutableMap<String, String> {
        val file = File(getConfigDir(context), OWNERSHIP_FILE)
        val out = LinkedHashMap<String, String>()
        if (!file.exists() || !file.canRead()) return out
        runCatching {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k, "")
                if (k.isNotBlank() && v.isNotBlank()) out[k] = v
            }
        }
        return out
    }

    private fun writeOwnershipMapLocked(context: Context, map: Map<String, String>) {
        runCatching {
            val obj = JSONObject()
            map.forEach { (k, v) -> obj.put(k, v) }
            File(getConfigDir(context), OWNERSHIP_FILE).writeText(obj.toString(), Charsets.UTF_8)
        }
    }

    private fun queryEcho(port: Int, fast: Boolean): String? {
        return try {
            val req = Request.Builder()
                .url("${getBaseUrl(port)}/echo")
                .get()
                .build()
            val client = if (fast) fastProbeClient else httpClient
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string()?.trim().orEmpty() else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun postJson(url: String, bodyJson: String): String? {
        return try {
            val req = Request.Builder()
                .url(url)
                .post(bodyJson.toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string().orEmpty() else null
            }
        } catch (e: Exception) {
            Log.w(TAG, "postJson failed for $url", e)
            null
        }
    }

    private fun resolveCacheDir(context: Context, rawPath: String?): File {
        val clean = rawPath?.trim().orEmpty()
        val dir = if (clean.isNotEmpty()) File(clean) else getDefaultCacheDir(context)
        dir.mkdirs()
        return dir
    }

    private fun buildStartResultJson(
        ok: Boolean,
        port: Int,
        cacheDir: File,
        error: String?
    ): String {
        return JSONObject().apply {
            put("ok", ok)
            put("running", ok)
            put("port", port)
            put("url", getBaseUrl(port))
            put("version", lastVersion)
            put("cacheDir", cacheDir.absolutePath)
            if (!error.isNullOrBlank()) {
                put("error", error)
            }
        }.toString()
    }

    private fun startLogDrainThread(proc: Process) {
        Thread({
            try {
                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isNotBlank()) {
                            Log.d(TAG, line)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }, "TorrServer-LogDrain").apply {
            isDaemon = true
            start()
        }
    }

    private fun destroyProcessLocked() {
        val existing = processRef.getAndSet(null) ?: return
        try {
            runCatching { existing.outputStream.close() }
            existing.destroy()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (!existing.waitFor(300L, TimeUnit.MILLISECONDS)) {
                    existing.destroyForcibly()
                }
            } else if (isProcessAlive(existing)) {
                existing.destroyForcibly()
            }
            runCatching { existing.inputStream.close() }
            runCatching { existing.errorStream.close() }
        } catch (_: Exception) {
        }
    }

    private fun isProcessAlive(proc: Process): Boolean {
        return try {
            proc.exitValue()
            false
        } catch (_: IllegalThreadStateException) {
            true
        }
    }

    private fun measureDirectory(dir: File): Pair<Long, Int> {
        if (!dir.exists()) return 0L to 0
        var bytes = 0L
        var count = 0
        dir.walkTopDown().forEach { f ->
            if (f.isFile) {
                bytes += f.length()
                count++
            }
        }
        return bytes to count
    }

    private fun deleteChildrenRecursively(dir: File) {
        if (!dir.exists() || !dir.isDirectory) return
        dir.listFiles()?.forEach { child ->
            runCatching { child.deleteRecursively() }
        }
    }

    private fun parseJsonObject(raw: String?): JSONObject? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return try { JSONObject(trimmed) } catch (_: Exception) { null }
    }
}
