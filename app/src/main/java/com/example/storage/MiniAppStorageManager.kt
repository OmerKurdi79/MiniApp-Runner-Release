package com.example.storage

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import com.example.model.MiniAppItem
import com.example.scanner.DirectoryScanner
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.regex.Pattern

/**
 * Manages per-MiniApp isolated storage (localStorage + IndexedDB namespace tracking),
 * accurate byte measurement across app folders and WebView engine data, safe data clearing,
 * and safe mini-app folder deletion.
 */
object MiniAppStorageManager {
    private const val TAG = "MiniAppStorageManager"
    private const val DATA_ROOT_DIR_NAME = "miniapp_data"
    private const val LOCAL_STORAGE_FILE = "local_storage.json"
    private const val META_FILE = "meta.json"
    private const val PREFS_NAME = "miniapp_runner_prefs"
    private const val KEY_SELECTED_DIR = "selected_dir"

    private const val META_TOUCH_THROTTLE_MS = 15_000L
    private const val LOCAL_STORAGE_DEBOUNCE_MS = 1_500L
    private const val LOCAL_STORAGE_MAX_DELAY_MS = 5_000L

    private data class LocalStorageCacheEntry(
        val filePath: String,
        val lastModified: Long,
        val length: Long,
        val rawJson: String?,
        val data: Map<String, String>,
        val dirty: Boolean = false
    )

    private data class MetaTouchState(
        val filePath: String,
        val displayName: String,
        val folderName: String,
        val appRootPath: String,
        val isFolderApp: Boolean,
        val touchedAtMs: Long
    )

    private class PendingLocalStorageWrite(
        val context: Context,
        val identity: AppStorageIdentity,
        var version: Long,
        val firstDirtyMs: Long,
        var scheduledTask: ScheduledFuture<*>? = null,
        var updateMeta: Boolean = true,
        var metaForce: Boolean = false
    )

    private val appLocks = ConcurrentHashMap<String, Any>()
    private val localStorageCache = ConcurrentHashMap<String, LocalStorageCacheEntry>()
    private val metaTouchCache = ConcurrentHashMap<String, MetaTouchState>()
    private val pendingWrites = ConcurrentHashMap<String, PendingLocalStorageWrite>()
    private val writeVersions = ConcurrentHashMap<String, AtomicLong>()
    private val diskWriterExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "MiniAppStorageWriter").apply { isDaemon = true }
    }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private val HEAD_OPEN_PATTERN = Pattern.compile("<head(\\s[^>]*)?>", Pattern.CASE_INSENSITIVE)
    private val HTML_OPEN_PATTERN = Pattern.compile("<html(\\s[^>]*)?>", Pattern.CASE_INSENSITIVE)
    private val DOCTYPE_PATTERN = Pattern.compile("<!doctype[^>]*>", Pattern.CASE_INSENSITIVE)
    private val TITLE_TAG_PATTERN = Pattern.compile("<title(\\s[^>]*)?>.*?</title>", Pattern.CASE_INSENSITIVE or Pattern.DOTALL)
    private val ILLEGAL_FILENAME_CHARS = Regex("[/\\\\:*?\"<>|\\u0000\\r\\n]")
    private val STORAGE_ID_INVALID_REGEX = Regex("[^a-zA-Z0-9_-]")
    private val SLUG_INVALID_REGEX = Regex("[^a-z0-9_-]")
    private val MULTI_UNDERSCORE_REGEX = Regex("_+")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val TITLE_CONTROL_REGEX = Regex("[\\r\\n\\t]+")
    private val MULTI_SPACE_REGEX = Regex(" {2,}")
    private val HEX_CHARS = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')

    private fun lockFor(storageId: String): Any = appLocks.computeIfAbsent(storageId) { Any() }

    private fun invalidateCachesLocked(storageId: String) {
        cancelPendingFlushLocked(storageId)
        localStorageCache.remove(storageId)
        metaTouchCache.remove(storageId)
    }

    private fun cancelPendingFlushLocked(storageId: String) {
        pendingWrites.remove(storageId)?.let { pending ->
            pending.scheduledTask?.cancel(false)
            pending.scheduledTask = null
        }
    }

    private fun nextWriteVersion(storageId: String): Long {
        return writeVersions.computeIfAbsent(storageId) { AtomicLong(0L) }.incrementAndGet()
    }

    private fun serializeDataMap(data: Map<String, String>): String {
        val obj = JSONObject()
        for ((k, v) in data) {
            obj.put(k, v)
        }
        return obj.toString()
    }

    private fun scheduleDebouncedFlushLocked(
        appContext: Context,
        identity: AppStorageIdentity,
        version: Long,
        updateMeta: Boolean = true,
        metaForce: Boolean = false
    ) {
        val sid = identity.storageId
        val now = System.currentTimeMillis()
        val existing = pendingWrites[sid]
        val pending = if (existing != null) {
            existing.scheduledTask?.cancel(false)
            existing.version = version
            existing.updateMeta = existing.updateMeta || updateMeta
            existing.metaForce = existing.metaForce || metaForce
            existing
        } else {
            PendingLocalStorageWrite(
                context = appContext,
                identity = identity,
                version = version,
                firstDirtyMs = now,
                updateMeta = updateMeta,
                metaForce = metaForce
            ).also { pendingWrites[sid] = it }
        }

        val elapsed = (now - pending.firstDirtyMs).coerceAtLeast(0L)
        val remainingMax = (LOCAL_STORAGE_MAX_DELAY_MS - elapsed).coerceAtLeast(0L)
        val delayMs = minOf(LOCAL_STORAGE_DEBOUNCE_MS, remainingMax)

        pending.scheduledTask = runCatching {
            diskWriterExecutor.schedule(
                { flushStorage(sid) },
                delayMs,
                TimeUnit.MILLISECONDS
            )
        }.getOrNull()
    }

    /**
     * Immediately flushes any pending debounced `local_storage.json` write for [storageId].
     */
    fun flushStorage(storageId: String) {
        synchronized(lockFor(storageId)) {
            val pending = pendingWrites.remove(storageId) ?: return
            pending.scheduledTask?.cancel(false)
            pending.scheduledTask = null

            val entry = localStorageCache[storageId] ?: return
            if (!entry.dirty) return

            try {
                val dir = getAppDataDir(pending.context, storageId)
                if (!dir.exists()) dir.mkdirs()
                val file = getLocalStorageFile(pending.context, storageId)
                val serialized = entry.rawJson ?: serializeDataMap(entry.data)
                atomicWriteText(file, serialized)
                localStorageCache[storageId] = LocalStorageCacheEntry(
                    filePath = file.absolutePath,
                    lastModified = file.lastModified(),
                    length = file.length(),
                    rawJson = serialized,
                    data = entry.data,
                    dirty = false
                )
                if (pending.updateMeta) {
                    touchMetaLocked(pending.context, pending.identity, force = pending.metaForce)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed flushing debounced local_storage.json for $storageId", e)
            }
        }
    }

    /**
     * Synchronously flushes all pending debounced `local_storage.json` writes across all MiniApps.
     */
    fun flushAllPending() {
        val ids = pendingWrites.keys.toList()
        for (sid in ids) {
            flushStorage(sid)
        }
    }

    /**
     * Asynchronously flushes all pending debounced writes off the main thread.
     */
    fun flushAllPendingAsync() {
        if (pendingWrites.isEmpty()) return
        runCatching {
            diskWriterExecutor.execute { flushAllPending() }
        }
    }

    fun getDataRootDir(context: Context): File {
        val dir = File(context.filesDir, DATA_ROOT_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getAppDataDir(context: Context, storageId: String): File {
        val safeId = sanitizeStorageId(storageId)
        return File(getDataRootDir(context), safeId)
    }

    fun getLocalStorageFile(context: Context, storageId: String): File {
        return File(getAppDataDir(context, storageId), LOCAL_STORAGE_FILE)
    }

    fun getMetaFile(context: Context, storageId: String): File {
        return File(getAppDataDir(context, storageId), META_FILE)
    }

    fun sanitizeStorageId(raw: String): String {
        return raw.replace(STORAGE_ID_INVALID_REGEX, "_").take(64).ifBlank { "default_app" }
    }

    private fun getSavedRootDirPath(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_SELECTED_DIR, DirectoryScanner.DEFAULT_DIR.absolutePath)
            ?: DirectoryScanner.DEFAULT_DIR.absolutePath
    }

    /**
     * Deterministically resolves any file:// URL, local path, or HTTP URL to a stable per-app storage identity.
     * All pages inside the same mini-app folder resolve to the exact same storageId.
     */
    fun resolveIdentity(
        context: Context,
        appPathOrUrl: String,
        displayTitle: String? = null,
        rootDirOverride: String? = null
    ): AppStorageIdentity {
        val trimmed = appPathOrUrl.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            val uri = Uri.parse(trimmed)
            val host = uri.host ?: "web"
            val port = if (uri.port != -1) ":${uri.port}" else ""
            val originKey = "${uri.scheme}://$host$port"
            val safeName = sanitizeSlug(host)
            val hash = shortSha256(originKey)
            return AppStorageIdentity(
                storageId = "${safeName}_$hash",
                displayName = displayTitle?.ifBlank { host } ?: host,
                folderName = host,
                appRootPath = originKey,
                isFolderApp = false
            )
        }

        val cleanPath = Uri.decode(
            trimmed.removePrefix("file://").substringBefore("?").substringBefore("#")
        )
        val targetFile = try {
            File(cleanPath).canonicalFile
        } catch (_: Exception) {
            File(cleanPath).absoluteFile
        }

        val rootDirPath = rootDirOverride ?: getSavedRootDirPath(context)
        val rootDir = resolveEffectiveAppsRoot(rootDirPath)

        val rootPrefix = rootDir.path.trimEnd(File.separatorChar) + File.separator

        val (appRootFile, isFolderApp, folderName) = if (targetFile.path.startsWith(rootPrefix)) {
            // Walk up to direct child of rootDir so multi-page apps share storage!
            var cursor: File = targetFile
            while (cursor.parentFile != null && cursor.parentFile != rootDir) {
                cursor = cursor.parentFile!!
            }
            val folder = cursor.isDirectory || !cursor.name.endsWith(".html", ignoreCase = true)
            val name = if (folder) cursor.name else cursor.nameWithoutExtension
            Triple(cursor, folder, if (folder) cursor.name else rootDir.name)
        } else {
            val isFolder = targetFile.isDirectory || targetFile.name.equals("index.html", ignoreCase = true)
            val rootFile = if (targetFile.isFile && targetFile.name.equals("index.html", ignoreCase = true)) {
                targetFile.parentFile ?: targetFile
            } else {
                targetFile
            }
            val name = if (rootFile.isDirectory) rootFile.name else rootFile.nameWithoutExtension
            Triple(rootFile, isFolder, name)
        }

        val slugSource = if (isFolderApp) appRootFile.name else appRootFile.nameWithoutExtension
        val slug = sanitizeSlug(slugSource)
        val hash = shortSha256(appRootFile.path)
        val storageId = "${slug}_$hash"

        return AppStorageIdentity(
            storageId = storageId,
            displayName = displayTitle?.ifBlank { slugSource } ?: slugSource,
            folderName = folderName,
            appRootPath = appRootFile.path,
            isFolderApp = isFolderApp
        )
    }

    /**
     * Resolves identity directly from a known root directory and entry file (no Context needed, used in DirectoryScanner).
     */
    fun resolveIdentityForLocalFile(
        entryFile: File,
        rootDir: File,
        displayTitle: String
    ): AppStorageIdentity {
        val canonicalEntry = try { entryFile.canonicalFile } catch (_: Exception) { entryFile.absoluteFile }
        val canonicalRoot = try { rootDir.canonicalFile } catch (_: Exception) { rootDir.absoluteFile }
        val rootPrefix = canonicalRoot.path.trimEnd(File.separatorChar) + File.separator

        val (appRootFile, isFolderApp, folderName) = if (canonicalEntry.path.startsWith(rootPrefix)) {
            var cursor = canonicalEntry
            while (cursor.parentFile != null && cursor.parentFile != canonicalRoot) {
                cursor = cursor.parentFile!!
            }
            val isFolder = cursor.isDirectory
            Triple(cursor, isFolder, if (isFolder) cursor.name else canonicalRoot.name)
        } else {
            val isFolder = canonicalEntry.isDirectory || canonicalEntry.name.equals("index.html", ignoreCase = true)
            val rootFile = if (canonicalEntry.isFile && canonicalEntry.name.equals("index.html", ignoreCase = true)) {
                canonicalEntry.parentFile ?: canonicalEntry
            } else {
                canonicalEntry
            }
            Triple(rootFile, isFolder, if (isFolder) rootFile.name else canonicalRoot.name)
        }

        val slugSource = if (isFolderApp) appRootFile.name else appRootFile.nameWithoutExtension
        val slug = sanitizeSlug(slugSource)
        val hash = shortSha256(appRootFile.path)
        return AppStorageIdentity(
            storageId = "${slug}_$hash",
            displayName = displayTitle,
            folderName = folderName,
            appRootPath = appRootFile.path,
            isFolderApp = isFolderApp
        )
    }

    // =========================================================================
    // ISOLATED LOCALSTORAGE OPERATIONS (ATOMIC & THREAD-SAFE)
    // =========================================================================

    private fun loadCacheEntryLocked(context: Context, storageId: String): LocalStorageCacheEntry? {
        val cached = localStorageCache[storageId]
        // Always serve dirty in-memory state immediately so readers see unflushed writes.
        if (cached != null && cached.dirty) {
            return cached
        }
        val file = getLocalStorageFile(context, storageId)
        if (!file.exists() || !file.canRead()) {
            localStorageCache.remove(storageId)
            return null
        }
        val path = file.absolutePath
        val mod = file.lastModified()
        val len = file.length()
        if (cached != null && cached.filePath == path && cached.lastModified == mod && cached.length == len) {
            return cached
        }
        return try {
            val raw = file.readText(Charsets.UTF_8).trim()
            val validJson = if (raw.startsWith("{")) raw else "{}"
            val parsedMap = LinkedHashMap<String, String>()
            val obj = JSONObject(validJson)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                parsedMap[k] = obj.optString(k, "")
            }
            val fresh = LocalStorageCacheEntry(
                filePath = path,
                lastModified = mod,
                length = len,
                rawJson = validJson,
                data = parsedMap
            )
            localStorageCache[storageId] = fresh
            fresh
        } catch (e: Exception) {
            Log.w(TAG, "Failed reading local_storage.json for $storageId", e)
            localStorageCache.remove(storageId)
            null
        }
    }

    private fun saveCacheEntryLocked(
        storageId: String,
        file: File,
        rawJson: String,
        dataSnapshot: Map<String, String>,
        dirty: Boolean = false
    ) {
        localStorageCache[storageId] = LocalStorageCacheEntry(
            filePath = file.absolutePath,
            lastModified = file.lastModified(),
            length = file.length(),
            rawJson = rawJson,
            data = LinkedHashMap(dataSnapshot),
            dirty = dirty
        )
    }

    fun loadLocalStorageJson(context: Context, storageId: String): String {
        synchronized(lockFor(storageId)) {
            val entry = loadCacheEntryLocked(context, storageId) ?: return "{}"
            val cachedJson = entry.rawJson
            if (cachedJson != null) return cachedJson
            val serialized = serializeDataMap(entry.data)
            localStorageCache[storageId] = entry.copy(rawJson = serialized)
            return serialized
        }
    }

    fun readLocalStorageMap(context: Context, storageId: String): LinkedHashMap<String, String> {
        synchronized(lockFor(storageId)) {
            val entry = loadCacheEntryLocked(context, storageId)
            return if (entry != null) LinkedHashMap(entry.data) else LinkedHashMap()
        }
    }

    fun writeLocalStorageMap(context: Context, identity: AppStorageIdentity, data: Map<String, String>) {
        synchronized(lockFor(identity.storageId)) {
            cancelPendingFlushLocked(identity.storageId)
            nextWriteVersion(identity.storageId)
            val dir = getAppDataDir(context, identity.storageId)
            if (!dir.exists()) dir.mkdirs()

            val serialized = serializeDataMap(data)
            val file = getLocalStorageFile(context, identity.storageId)
            atomicWriteText(file, serialized)
            saveCacheEntryLocked(identity.storageId, file, serialized, data, dirty = false)
            touchMetaLocked(context, identity, force = true)
        }
    }

    fun setItem(context: Context, identity: AppStorageIdentity, key: String, value: String) {
        val sid = identity.storageId
        synchronized(lockFor(sid)) {
            val existingEntry = loadCacheEntryLocked(context, sid)
            val file = getLocalStorageFile(context, sid)
            if (existingEntry != null && existingEntry.data[key] == value && (existingEntry.dirty || file.exists())) {
                if (!existingEntry.dirty) {
                    scheduleDebouncedFlushLocked(context.applicationContext, identity, nextWriteVersion(sid), updateMeta = true)
                }
                return
            }
            val updatedMap = if (existingEntry != null) LinkedHashMap(existingEntry.data) else LinkedHashMap()
            updatedMap[key] = value
            localStorageCache[sid] = LocalStorageCacheEntry(
                filePath = file.absolutePath,
                lastModified = existingEntry?.lastModified ?: 0L,
                length = existingEntry?.length ?: 0L,
                rawJson = null,
                data = updatedMap,
                dirty = true
            )
            scheduleDebouncedFlushLocked(
                appContext = context.applicationContext,
                identity = identity,
                version = nextWriteVersion(sid),
                updateMeta = true,
                metaForce = false
            )
        }
    }

    fun removeItem(context: Context, storageId: String, key: String): Boolean {
        synchronized(lockFor(storageId)) {
            val existingEntry = loadCacheEntryLocked(context, storageId) ?: return false
            if (!existingEntry.data.containsKey(key)) return false

            val updatedMap = LinkedHashMap(existingEntry.data)
            updatedMap.remove(key)
            val file = getLocalStorageFile(context, storageId)
            localStorageCache[storageId] = LocalStorageCacheEntry(
                filePath = file.absolutePath,
                lastModified = existingEntry.lastModified,
                length = existingEntry.length,
                rawJson = null,
                data = updatedMap,
                dirty = true
            )

            val existingPending = pendingWrites[storageId]
            val identity = existingPending?.identity ?: run {
                val meta = readMetaLocked(context, storageId)
                AppStorageIdentity(
                    storageId = storageId,
                    displayName = meta.optString("title", ""),
                    folderName = meta.optString("folderName", ""),
                    appRootPath = meta.optString("appRootPath", ""),
                    isFolderApp = meta.optBoolean("isFolderApp", false)
                )
            }
            scheduleDebouncedFlushLocked(
                appContext = context.applicationContext,
                identity = identity,
                version = nextWriteVersion(storageId),
                updateMeta = true,
                metaForce = false
            )
            return true
        }
    }

    fun getItem(context: Context, storageId: String, key: String): String? {
        synchronized(lockFor(storageId)) {
            return loadCacheEntryLocked(context, storageId)?.data?.get(key)
        }
    }

    fun getStorageKeys(context: Context, storageId: String): List<StorageKeyEntry> {
        val map = readLocalStorageMap(context, storageId)
        return map.entries.map { (k, v) ->
            val byteSize = k.toByteArray(Charsets.UTF_8).size.toLong() + v.toByteArray(Charsets.UTF_8).size.toLong()
            val preview = v.replace("\n", " ").replace("\r", "").take(140)
            StorageKeyEntry(
                key = k,
                valuePreview = preview,
                sizeBytes = byteSize
            )
        }.sortedByDescending { it.sizeBytes }
    }

    // =========================================================================
    // INDEXEDDB REGISTRY & SIZE TRACKING
    // =========================================================================

    fun registerIdb(context: Context, identity: AppStorageIdentity, rawName: String, scopedName: String) {
        synchronized(lockFor(identity.storageId)) {
            val dir = getAppDataDir(context, identity.storageId)
            if (!dir.exists()) dir.mkdirs()

            val meta = readMetaLocked(context, identity.storageId)
            populateIdentityMeta(meta, identity)
            val idbMap = meta.optJSONObject("idbDatabases") ?: JSONObject()
            val existing = idbMap.optJSONObject(rawName) ?: JSONObject()
            existing.put("scopedName", scopedName)
            if (!existing.has("sizeBytes")) existing.put("sizeBytes", 0L)
            idbMap.put(rawName, existing)
            meta.put("idbDatabases", idbMap)
            meta.put("lastUpdatedAt", System.currentTimeMillis())
            atomicWriteText(getMetaFile(context, identity.storageId), meta.toString(2))
        }
    }

    fun unregisterIdb(context: Context, storageId: String, rawName: String) {
        synchronized(lockFor(storageId)) {
            val metaFile = getMetaFile(context, storageId)
            if (!metaFile.exists()) return
            val meta = readMetaLocked(context, storageId)
            val idbMap = meta.optJSONObject("idbDatabases") ?: return
            idbMap.remove(rawName)
            meta.put("idbDatabases", idbMap)
            meta.put("lastUpdatedAt", System.currentTimeMillis())
            atomicWriteText(metaFile, meta.toString(2))
        }
    }

    fun reportIdbSize(context: Context, identity: AppStorageIdentity, rawName: String, sizeBytes: Long) {
        synchronized(lockFor(identity.storageId)) {
            val dir = getAppDataDir(context, identity.storageId)
            if (!dir.exists()) dir.mkdirs()
            val meta = readMetaLocked(context, identity.storageId)
            populateIdentityMeta(meta, identity)
            val idbMap = meta.optJSONObject("idbDatabases") ?: JSONObject()
            val entry = idbMap.optJSONObject(rawName) ?: JSONObject().apply {
                put("scopedName", "__ma_${identity.storageId}__$rawName")
            }
            entry.put("sizeBytes", sizeBytes.coerceAtLeast(0L))
            idbMap.put(rawName, entry)
            meta.put("idbDatabases", idbMap)
            meta.put("lastUpdatedAt", System.currentTimeMillis())
            atomicWriteText(getMetaFile(context, identity.storageId), meta.toString(2))
        }
    }

    fun getPendingIdbDeletes(context: Context, storageId: String): List<String> {
        synchronized(lockFor(storageId)) {
            val meta = readMetaLocked(context, storageId)
            val arr = meta.optJSONArray("pendingIdbDeletes") ?: return emptyList()
            val list = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val s = arr.optString(i)
                if (s.isNotBlank()) list.add(s)
            }
            return list
        }
    }

    fun ackPendingIdbDeletes(context: Context, storageId: String) {
        synchronized(lockFor(storageId)) {
            val metaFile = getMetaFile(context, storageId)
            if (!metaFile.exists()) return
            val meta = readMetaLocked(context, storageId)
            meta.put("pendingIdbDeletes", JSONArray())
            atomicWriteText(metaFile, meta.toString(2))
        }
    }

    fun isLegacyAdoptionAllowed(context: Context, storageId: String): Boolean {
        synchronized(lockFor(storageId)) {
            val meta = readMetaLocked(context, storageId)
            return meta.optBoolean("allowLegacyAdoption", true)
        }
    }

    // =========================================================================
    // CLEAR SPECIFIC MINI-APP DATA (LOCALSTORAGE + INDEXEDDB)
    // =========================================================================

    fun clearAppData(context: Context, storageId: String, appTitle: String = "", folderName: String = ""): Boolean {
        val scopedIdbsToDelete = mutableListOf<String>()
        synchronized(lockFor(storageId)) {
            val dir = getAppDataDir(context, storageId)
            if (!dir.exists()) dir.mkdirs()

            val meta = readMetaLocked(context, storageId)
            val idbMap = meta.optJSONObject("idbDatabases")
            if (idbMap != null) {
                val keys = idbMap.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val scoped = idbMap.optJSONObject(k)?.optString("scopedName").orEmpty()
                    if (scoped.isNotBlank()) scopedIdbsToDelete.add(scoped)
                }
            }
            // Also keep any existing pending deletes
            val existingPending = meta.optJSONArray("pendingIdbDeletes")
            if (existingPending != null) {
                for (i in 0 until existingPending.length()) {
                    val s = existingPending.optString(i)
                    if (s.isNotBlank() && !scopedIdbsToDelete.contains(s)) {
                        scopedIdbsToDelete.add(s)
                    }
                }
            }

            // Clear localStorage file completely
            val lsFile = getLocalStorageFile(context, storageId)
            if (lsFile.exists()) lsFile.delete()
            invalidateCachesLocked(storageId)

            // Disable legacy adoption so this app stays 100% wiped and doesn't pull old shared file:// keys back
            if (appTitle.isNotBlank()) meta.put("title", appTitle)
            if (folderName.isNotBlank()) meta.put("folderName", folderName)
            meta.put("allowLegacyAdoption", false)
            meta.put("idbDatabases", JSONObject())
            meta.put("pendingIdbDeletes", JSONArray(scopedIdbsToDelete))
            meta.put("lastUpdatedAt", System.currentTimeMillis())
            atomicWriteText(getMetaFile(context, storageId), meta.toString(2))
        }

        if (scopedIdbsToDelete.isNotEmpty()) {
            deleteScopedIdbsViaHiddenWebView(context, scopedIdbsToDelete) {
                ackPendingIdbDeletes(context, storageId)
            }
        }
        return true
    }

    /**
     * Permanently removes orphaned app storage directory + triggers IndexedDB cleanup.
     */
    fun deleteOrphanedStorage(context: Context, storageId: String): Boolean {
        val scopedIdbsToDelete = mutableListOf<String>()
        synchronized(lockFor(storageId)) {
            val meta = readMetaLocked(context, storageId)
            val idbMap = meta.optJSONObject("idbDatabases")
            if (idbMap != null) {
                val keys = idbMap.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val scoped = idbMap.optJSONObject(k)?.optString("scopedName").orEmpty()
                    if (scoped.isNotBlank()) scopedIdbsToDelete.add(scoped)
                }
            }
            val dir = getAppDataDir(context, storageId)
            if (dir.exists()) {
                dir.deleteRecursively()
            }
            invalidateCachesLocked(storageId)
        }
        if (scopedIdbsToDelete.isNotEmpty()) {
            deleteScopedIdbsViaHiddenWebView(context, scopedIdbsToDelete, null)
        }
        return true
    }

    /**
     * Runs a lightweight headless WebView on the `file://` origin to delete Chromium IndexedDB
     * databases belonging strictly to the cleared mini-app.
     */
    private fun deleteScopedIdbsViaHiddenWebView(
        context: Context,
        scopedDbNames: List<String>,
        onDone: (() -> Unit)?
    ) {
        if (scopedDbNames.isEmpty()) return
        val origins = listOf("file:///", "https://miniapp.local/")
        mainHandler.post {
            try {
                val namesJson = JSONArray(scopedDbNames).toString()
                val html = """
                    <!doctype html><html><head><script>
                    (function(){
                      var names = $namesJson;
                      if (window.indexedDB) {
                        for (var i = 0; i < names.length; i++) {
                          try { window.indexedDB.deleteDatabase(names[i]); } catch(e) {}
                        }
                      }
                    })();
                    </script></head><body></body></html>
                """.trimIndent()
                val webViews = mutableListOf<WebView>()
                for (origin in origins) {
                    runCatching {
                        val wv = WebView(context.applicationContext)
                        wv.settings.javaScriptEnabled = true
                        wv.settings.domStorageEnabled = true
                        wv.loadDataWithBaseURL(origin, html, "text/html", "UTF-8", null)
                        webViews.add(wv)
                    }
                }
                mainHandler.postDelayed({
                    for (wv in webViews) {
                        try {
                            wv.stopLoading()
                            wv.destroy()
                        } catch (_: Exception) {}
                    }
                    onDone?.invoke()
                }, 1300L)
            } catch (e: Exception) {
                Log.w(TAG, "Offscreen IndexedDB delete skipped (will run on next app launch)", e)
            }
        }
    }

    // =========================================================================
    // SAFE MINI-APP FOLDER / FILE DELETION
    // =========================================================================

    private fun canonicalOrAbsolute(file: File): File = try {
        file.canonicalFile
    } catch (_: Exception) {
        file.absoluteFile
    }

    private fun resolveEffectiveAppsRoot(rootDirPath: String): File {
        val rawRoot = canonicalOrAbsolute(File(rootDirPath))
        return canonicalOrAbsolute(DirectoryScanner.resolveEffectiveAppsDir(rawRoot))
    }

    private fun moveEntryOnDisk(source: File, dest: File): String? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                Files.move(source.toPath(), dest.toPath())
                null
            } catch (e: IOException) {
                e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            } catch (e: SecurityException) {
                e.message?.takeIf { it.isNotBlank() } ?: "SecurityException"
            } catch (e: Exception) {
                e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            }
        } else {
            try {
                if (source.renameTo(dest)) null else "renameTo returned false"
            } catch (e: SecurityException) {
                e.message?.takeIf { it.isNotBlank() } ?: "SecurityException"
            }
        }
    }

    fun resolveDeletableTarget(item: MiniAppItem, rootDirPath: String): File? {
        return try {
            val rootDir = resolveEffectiveAppsRoot(rootDirPath)
            val entryFile = canonicalOrAbsolute(File(item.id))
            val rootPrefix = rootDir.path.trimEnd(File.separatorChar) + File.separator

            if (!entryFile.path.startsWith(rootPrefix)) {
                return null
            }

            val target = if (entryFile.parentFile == rootDir) {
                // Standalone .html file in root directory -> delete ONLY this file, NEVER rootDir!
                entryFile
            } else {
                // Folder-based mini-app -> walk up to direct child directory of rootDir
                var cursor = entryFile
                while (cursor.parentFile != null && cursor.parentFile != rootDir) {
                    cursor = cursor.parentFile!!
                }
                cursor
            }

            if (target == rootDir || !target.path.startsWith(rootPrefix)) {
                null
            } else {
                target
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed resolving deletable target for ${item.title}", e)
            null
        }
    }

    fun deleteMiniAppFromDisk(
        context: Context,
        item: MiniAppItem,
        rootDirPath: String,
        alsoClearSavedData: Boolean
    ): Pair<Boolean, String> {
        val target = resolveDeletableTarget(item, rootDirPath)
            ?: return Pair(false, "Cannot safely resolve folder for '${item.title}'")

        if (!target.exists()) {
            if (alsoClearSavedData && item.storageId.isNotBlank()) {
                deleteOrphanedStorage(context, item.storageId)
            }
            return Pair(true, "'${item.title}' was already removed from storage")
        }

        val deleted = try {
            if (target.isDirectory) target.deleteRecursively() else target.delete()
        } catch (e: Exception) {
            Log.e(TAG, "Failed deleting ${target.path}", e)
            false
        }

        if (!deleted) {
            return Pair(false, "Permission denied or file busy while deleting '${target.name}'")
        }

        if (alsoClearSavedData) {
            if (item.storageId.isNotBlank()) {
                deleteOrphanedStorage(context, item.storageId)
                runCatching {
                    com.example.player.VideoOfflineCacheManager.deleteCacheByOwner(context, item.storageId)
                }
                runCatching {
                    com.example.torrent.TorrServerManager.clearCacheForOwner(context, item.storageId)
                }
            }
            if (item.isFolderApp && item.folderName.isNotBlank()) {
                deleteOrphanedHeavyDataDir(rootDirPath, item.folderName)
            }
        } else if (item.storageId.isNotBlank()) {
            flushStorage(item.storageId)
        }

        val kind = if (item.isFolderApp) "folder '${target.name}'" else "file '${target.name}'"
        val suffix = if (alsoClearSavedData) " & all app data/caches" else " (saved data kept)"
        return Pair(true, "Deleted $kind$suffix")
    }

    fun deleteOrphanedHeavyDataDir(rootDirPath: String, folderName: String): Boolean {
        val cleanName = folderName.trim()
        if (cleanName.isBlank() || cleanName == "." || cleanName == ".." || cleanName.contains('/') || cleanName.contains('\\')) {
            return false
        }
        return try {
            val heavyRoot = com.example.scanner.DirectoryScanner.resolveDataRootDir(File(rootDirPath)).canonicalFile
            val target = File(heavyRoot, cleanName).canonicalFile
            val prefix = heavyRoot.path.trimEnd(File.separatorChar) + File.separator
            if (!target.path.startsWith(prefix) || target == heavyRoot || !target.exists()) {
                false
            } else {
                target.deleteRecursively()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed deleting heavy Data dir $cleanName", e)
            false
        }
    }

    // =========================================================================
    // SOURCE-LEVEL MINI-APP RENAME (HTML <title> + FOLDER/FILE + DATA MIGRATION)
    // =========================================================================

    fun suggestSourceName(title: String, isFolderApp: Boolean, originalSourceName: String = ""): String {
        val cleaned = title.trim()
            .replace(ILLEGAL_FILENAME_CHARS, "")
            .replace(WHITESPACE_REGEX, "_")
            .replace(MULTI_UNDERSCORE_REGEX, "_")
            .trim('.', '_', ' ')
            .take(64)
            .ifBlank { "miniapp" }

        return if (isFolderApp) {
            cleaned
        } else {
            val ext = if (originalSourceName.endsWith(".htm", ignoreCase = true) && !originalSourceName.endsWith(".html", ignoreCase = true)) {
                ".htm"
            } else {
                ".html"
            }
            if (cleaned.endsWith(".html", ignoreCase = true) || cleaned.endsWith(".htm", ignoreCase = true)) {
                cleaned
            } else {
                "$cleaned$ext"
            }
        }
    }

    fun updateHtmlTitle(html: String, newTitle: String): String {
        val escaped = escapeHtmlTitle(newTitle)
        val replacementTag = "<title>$escaped</title>"
        val titleMatcher = TITLE_TAG_PATTERN.matcher(html)
        if (titleMatcher.find()) {
            return titleMatcher.replaceFirst(java.util.regex.Matcher.quoteReplacement(replacementTag))
        }
        val headMatcher = HEAD_OPEN_PATTERN.matcher(html)
        if (headMatcher.find()) {
            val idx = headMatcher.end()
            return html.substring(0, idx) + "\n  " + replacementTag + html.substring(idx)
        }
        val htmlMatcher = HTML_OPEN_PATTERN.matcher(html)
        if (htmlMatcher.find()) {
            val idx = htmlMatcher.end()
            return html.substring(0, idx) + "\n<head>$replacementTag</head>" + html.substring(idx)
        }
        return "$replacementTag\n$html"
    }

    private fun escapeHtmlTitle(raw: String): String {
        return raw
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
    }

    fun renameMiniAppOnDisk(
        context: Context,
        item: MiniAppItem,
        rootDirPath: String,
        newTitleRaw: String,
        newSourceNameRaw: String? = null
    ): RenameMiniAppResult {
        val cleanTitle = newTitleRaw.trim().replace(TITLE_CONTROL_REGEX, " ").replace(MULTI_SPACE_REGEX, " ")
        if (cleanTitle.isBlank()) {
            return RenameMiniAppResult(false, "App name cannot be empty")
        }

        val target = resolveDeletableTarget(item, rootDirPath)
            ?: return RenameMiniAppResult(false, "Cannot safely resolve source for '${item.title}'")
        if (!target.exists()) {
            return RenameMiniAppResult(false, "Source no longer exists on disk")
        }

        val rootDir = resolveEffectiveAppsRoot(rootDirPath)
        val entryFile = canonicalOrAbsolute(File(item.id))
        if (!entryFile.exists() || !entryFile.isFile) {
            return RenameMiniAppResult(false, "Entry HTML file not found")
        }

        val oldOrderKey = target.name
        val oldStorageId = item.storageId.ifBlank {
            resolveIdentityForLocalFile(entryFile, rootDir, item.title).storageId
        }
        val relativeEntryPath = if (item.isFolderApp && target.isDirectory) {
            try {
                entryFile.relativeTo(target).path
            } catch (_: Exception) {
                entryFile.name
            }
        } else {
            ""
        }

        // Validate optional source folder/file rename
        var desiredName = target.name
        if (newSourceNameRaw != null) {
            var candidate = newSourceNameRaw.trim()
            if (candidate.isBlank()) {
                return RenameMiniAppResult(false, "Source name cannot be empty")
            }
            if (candidate.startsWith(".") || candidate.contains("..") || ILLEGAL_FILENAME_CHARS.containsMatchIn(candidate)) {
                return RenameMiniAppResult(false, "Source name contains invalid characters")
            }
            if (!item.isFolderApp) {
                val hasHtmlExt = candidate.endsWith(".html", ignoreCase = true) || candidate.endsWith(".htm", ignoreCase = true)
                if (!hasHtmlExt) {
                    val origExt = if (target.name.endsWith(".htm", ignoreCase = true) && !target.name.endsWith(".html", ignoreCase = true)) {
                        ".htm"
                    } else {
                        ".html"
                    }
                    candidate += origExt
                }
            }
            desiredName = candidate
        }

        val wantsDiskRename = desiredName != target.name
        var finalTarget = target

        if (wantsDiskRename) {
            val parentDir = canonicalOrAbsolute(target.parentFile ?: rootDir)
            val parentPrefix = parentDir.path.trimEnd(File.separatorChar) + File.separator
            val rootPrefix = rootDir.path.trimEnd(File.separatorChar) + File.separator
            val destFile = File(parentDir, desiredName)
            val destCanonical = canonicalOrAbsolute(destFile)
            if (!destCanonical.path.startsWith(parentPrefix) ||
                !destCanonical.path.startsWith(rootPrefix) ||
                destCanonical.parentFile != parentDir
            ) {
                return RenameMiniAppResult(false, "Invalid destination path for '$desiredName'")
            }

            val isCaseOnlyRename = target.name.equals(desiredName, ignoreCase = true)

            if (!isCaseOnlyRename && destFile.exists()) {
                return RenameMiniAppResult(false, "'$desiredName' already exists in this folder")
            }

            val moveError = if (isCaseOnlyRename) {
                val tempSibling = File(parentDir, ".rename_tmp_${System.nanoTime()}_${target.name}")
                val step1Err = moveEntryOnDisk(target, tempSibling)
                if (step1Err != null) {
                    step1Err
                } else {
                    val step2Err = moveEntryOnDisk(tempSibling, destCanonical)
                    if (step2Err != null) {
                        moveEntryOnDisk(tempSibling, target)
                        step2Err
                    } else {
                        null
                    }
                }
            } else {
                moveEntryOnDisk(target, destCanonical)
            }

            if (moveError != null) {
                Log.e(TAG, "Error renaming ${target.path} -> ${destCanonical.path}: $moveError")
                return RenameMiniAppResult(
                    false,
                    "Storage denied renaming '${target.name}' to '$desiredName': $moveError"
                )
            }
            finalTarget = destCanonical
        }

        val finalEntryFile = if (item.isFolderApp && relativeEntryPath.isNotBlank()) {
            File(finalTarget, relativeEntryPath)
        } else {
            finalTarget
        }

        // 1. Update HTML <title> inside the source entry HTML file
        try {
            if (finalEntryFile.exists() && finalEntryFile.isFile && finalEntryFile.length() <= 20L * 1024L * 1024L) {
                val originalHtml = finalEntryFile.readText(Charsets.UTF_8)
                val updatedHtml = updateHtmlTitle(originalHtml, cleanTitle)
                if (updatedHtml != originalHtml) {
                    finalEntryFile.writeText(updatedHtml, Charsets.UTF_8)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed updating <title> in ${finalEntryFile.path}", e)
            return RenameMiniAppResult(false, "Renamed file, but failed updating HTML <title>: ${e.message}")
        }

        // 2. Also update manifest.json / widget.json title metadata if present inside folder app
        if (item.isFolderApp && finalTarget.isDirectory) {
            updateOptionalJsonTitle(File(finalTarget, "manifest.json"), cleanTitle, listOf("name", "short_name"), onlyIfMatches = null)
            updateOptionalJsonTitle(File(finalTarget, "widget.json"), cleanTitle, listOf("title"), onlyIfMatches = item.title)
        }

        // 3. Migrate isolated app storage directory so saved localStorage / metadata follows the rename
        val newIdentity = resolveIdentityForLocalFile(finalEntryFile, rootDir, cleanTitle)
        val newStorageId = newIdentity.storageId
        migrateAppStorageOnRename(context, oldStorageId, newIdentity)

        val detail = if (wantsDiskRename) {
            "Renamed to '$cleanTitle' (${finalTarget.name})"
        } else {
            "Updated source <title> to '$cleanTitle'"
        }

        return RenameMiniAppResult(
            success = true,
            message = detail,
            oldStorageId = oldStorageId,
            newStorageId = newStorageId,
            oldOrderKey = oldOrderKey,
            newOrderKey = finalTarget.name,
            newAppRootPath = finalTarget.absolutePath,
            newEntryFilePath = finalEntryFile.absolutePath,
            updatedTitle = cleanTitle
        )
    }

    private fun updateOptionalJsonTitle(
        jsonFile: File,
        newTitle: String,
        keysToUpdate: List<String>,
        onlyIfMatches: String?
    ) {
        if (!jsonFile.exists() || !jsonFile.isFile || !jsonFile.canWrite()) return
        try {
            val raw = jsonFile.readText(Charsets.UTF_8)
            val obj = JSONObject(raw)
            var changed = false
            for (key in keysToUpdate) {
                if (obj.has(key)) {
                    val existing = obj.optString(key, "")
                    if (onlyIfMatches == null || existing.equals(onlyIfMatches, ignoreCase = true)) {
                        obj.put(key, newTitle)
                        changed = true
                    }
                }
            }
            if (changed) {
                jsonFile.writeText(obj.toString(2), Charsets.UTF_8)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Skipping optional JSON title update for ${jsonFile.name}: ${e.message}")
        }
    }

    private fun migrateAppStorageOnRename(
        context: Context,
        oldStorageId: String,
        newIdentity: AppStorageIdentity
    ) {
        val newStorageId = newIdentity.storageId
        if (oldStorageId.isBlank() || newStorageId.isBlank()) return

        if (oldStorageId == newStorageId) {
            flushStorage(newStorageId)
            synchronized(lockFor(newStorageId)) {
                val dir = getAppDataDir(context, newStorageId)
                if (dir.exists()) {
                    touchMetaLocked(context, newIdentity)
                }
            }
            return
        }

        flushStorage(oldStorageId)
        flushStorage(newStorageId)

        val firstId = if (oldStorageId < newStorageId) oldStorageId else newStorageId
        val secondId = if (oldStorageId < newStorageId) newStorageId else oldStorageId

        synchronized(lockFor(firstId)) {
            synchronized(lockFor(secondId)) {
                val oldDir = getAppDataDir(context, oldStorageId)
                val newDir = getAppDataDir(context, newStorageId)
                if (!oldDir.exists()) return

                try {
                    if (!newDir.exists()) {
                        if (!oldDir.renameTo(newDir)) {
                            oldDir.copyRecursively(newDir, overwrite = true)
                            oldDir.deleteRecursively()
                        }
                    } else {
                        val oldLs = File(oldDir, LOCAL_STORAGE_FILE)
                        val newLs = File(newDir, LOCAL_STORAGE_FILE)
                        if (oldLs.exists() && !newLs.exists()) {
                            oldLs.copyTo(newLs, overwrite = true)
                        }
                        oldDir.deleteRecursively()
                    }
                    invalidateCachesLocked(oldStorageId)
                    invalidateCachesLocked(newStorageId)
                    touchMetaLocked(context, newIdentity, force = true)
                } catch (e: Exception) {
                    Log.w(TAG, "Storage migration warning $oldStorageId -> $newStorageId", e)
                }
            }
        }
    }

    // =========================================================================
    // STORAGE OVERVIEW & METRICS COMPUTATION
    // =========================================================================

    private val TRANSIENT_DIR_NAMES = setOf("__pycache__", ".git")
    private val TRANSIENT_FILE_EXTENSIONS = setOf(".pyc", ".pyo", ".log", ".pid")

    fun isTransientRuntimeDirectory(dir: File): Boolean {
        val name = dir.name.lowercase(Locale.US)
        return name in TRANSIENT_DIR_NAMES
    }

    fun isTransientRuntimeFile(file: File): Boolean {
        val name = file.name.lowercase(Locale.US)
        return TRANSIENT_FILE_EXTENSIONS.any { ext -> name.endsWith(ext) }
    }

    fun computeFolderStats(fileOrDir: File, excludeTransient: Boolean = true): Pair<Long, Int> {
        if (!fileOrDir.exists()) return Pair(0L, 0)
        if (fileOrDir.isFile) {
            if (excludeTransient && isTransientRuntimeFile(fileOrDir)) return Pair(0L, 0)
            return Pair(fileOrDir.length(), 1)
        }
        var bytes = 0L
        var count = 0
        try {
            val walker = if (excludeTransient) {
                fileOrDir.walkTopDown().onEnter { dir ->
                    dir == fileOrDir || !isTransientRuntimeDirectory(dir)
                }
            } else {
                fileOrDir.walkTopDown()
            }
            walker.forEach { f ->
                if (f.isFile && (!excludeTransient || !isTransientRuntimeFile(f))) {
                    bytes += f.length()
                    count++
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error walking folder ${fileOrDir.path}", e)
        }
        return Pair(bytes, count)
    }

    fun computeStorageOverview(
        context: Context,
        apps: List<MiniAppItem>,
        rootDirPath: String,
        includeWebViewCache: Boolean = true,
        cachedWebViewBytes: Long = 0L,
        cachedLegacyBytes: Long = 0L
    ): StorageOverview {
        flushAllPending()
        val perAppMap = LinkedHashMap<String, MiniAppStorageUsage>()
        val knownStorageIds = HashSet<String>()
        val knownFolderNames = HashSet<String>()

        var totalSavedBytes = 0L
        var totalFoldersBytes = 0L
        var totalHeavyBytes = 0L
        val heavyDataRoot = com.example.scanner.DirectoryScanner.resolveDataRootDir(File(rootDirPath))

        for (app in apps) {
            val storageId = app.storageId.ifBlank {
                resolveIdentity(context, app.path, app.title, rootDirPath).storageId
            }
            knownStorageIds.add(storageId)
            if (app.isFolderApp && app.folderName.isNotBlank()) {
                knownFolderNames.add(app.folderName)
            }

            val baseUsage = getUsageForApp(context, app, storageId)
            val heavyDir = if (app.isFolderApp && app.folderName.isNotBlank()) File(heavyDataRoot, app.folderName) else null
            val heavyBytes = if (heavyDir != null && heavyDir.exists() && heavyDir.isDirectory) {
                computeFolderStats(heavyDir, excludeTransient = false).first
            } else 0L
            val usage = baseUsage.copy(heavyDataBytes = heavyBytes)
            perAppMap[storageId] = usage
            totalSavedBytes += usage.totalSavedDataBytes
            totalFoldersBytes += usage.folderTotalBytes
            totalHeavyBytes += heavyBytes
        }

        // Detect orphaned heavy Data/<folder> directories whose MiniApp was deleted
        val orphanedHeavyDirs = mutableListOf<OrphanedHeavyDataDir>()
        var totalOrphanedHeavyBytes = 0L
        if (heavyDataRoot.exists() && heavyDataRoot.isDirectory) {
            heavyDataRoot.listFiles()?.forEach { subDir ->
                if (!subDir.isDirectory) return@forEach
                if (knownFolderNames.contains(subDir.name)) return@forEach
                val (bytes, files) = computeFolderStats(subDir, excludeTransient = false)
                if (bytes > 0L || files > 0) {
                    orphanedHeavyDirs.add(
                        OrphanedHeavyDataDir(
                            folderName = subDir.name,
                            path = subDir.absolutePath,
                            sizeBytes = bytes,
                            fileCount = files
                        )
                    )
                    totalOrphanedHeavyBytes += bytes
                }
            }
        }

        // Detect orphaned data directories (saved data whose mini-app folder was deleted)
        val orphanedList = mutableListOf<OrphanedAppStorage>()
        var totalOrphanedBytes = 0L
        val dataRoot = getDataRootDir(context)
        dataRoot.listFiles()?.forEach { subDir ->
            if (!subDir.isDirectory) return@forEach
            val sid = subDir.name
            if (knownStorageIds.contains(sid)) return@forEach

            val (lsBytes, lsCount, idbInfos, meta) = inspectAppDataDir(context, sid)
            val idbBytes = idbInfos.sumOf { it.sizeBytes }
            val total = lsBytes + idbBytes
            if (total > 0L || lsCount > 0 || idbInfos.isNotEmpty()) {
                orphanedList.add(
                    OrphanedAppStorage(
                        storageId = sid,
                        lastKnownTitle = meta.optString("title", sid).ifBlank { sid },
                        lastKnownFolderName = meta.optString("folderName", sid),
                        localStorageBytes = lsBytes,
                        localStorageKeyCount = lsCount,
                        idbBytes = idbBytes,
                        lastUpdatedAt = meta.optLong("lastUpdatedAt", subDir.lastModified())
                    )
                )
                totalOrphanedBytes += total
            }
        }

        val rawCachedVideos = runCatching {
            com.example.player.VideoOfflineCacheManager.listCachedVideoEntries(context)
        }.getOrDefault(emptyList())
        val cachedVideos = rawCachedVideos.map { v ->
            CachedVideoItemInfo(
                cacheKey = v.cacheKey,
                title = v.title,
                cachedBytes = v.cachedBytes,
                totalBytes = v.totalBytes,
                durationMs = v.durationMs,
                cachedDurationMs = v.cachedDurationMs,
                ownerStorageId = v.ownerStorageId,
                ownerTitle = v.ownerTitle,
                updatedAtMs = v.updatedAtMs
            )
        }
        val videoOfflineCacheBytes = runCatching {
            com.example.player.VideoOfflineCacheManager.getTotalCacheBytes(context)
        }.getOrDefault(0L)
        val (torrBytes, torrFiles) = runCatching {
            com.example.torrent.TorrServerManager.getCacheStats(context)
        }.getOrDefault(0L to 0)
        val torrRunning = runCatching {
            com.example.torrent.TorrServerManager.isProcessRunningNow()
        }.getOrDefault(false)

        val webViewCacheBytes = if (includeWebViewCache) computeWebViewCacheBytes(context) else cachedWebViewBytes
        val legacyWebViewStorageBytes = if (includeWebViewCache) computeLegacyWebViewStorageBytes(context) else cachedLegacyBytes

        return StorageOverview(
            perAppUsage = perAppMap,
            orphanedApps = orphanedList.sortedByDescending { it.totalSavedDataBytes },
            orphanedHeavyDirs = orphanedHeavyDirs.sortedByDescending { it.sizeBytes },
            totalSavedDataBytes = totalSavedBytes,
            totalOrphanedDataBytes = totalOrphanedBytes,
            totalOrphanedHeavyBytes = totalOrphanedHeavyBytes,
            totalAppFoldersBytes = totalFoldersBytes,
            totalHeavyDataBytes = totalHeavyBytes,
            videoOfflineCacheBytes = videoOfflineCacheBytes,
            cachedVideos = cachedVideos,
            torrServerCacheBytes = torrBytes,
            torrServerCacheFiles = torrFiles,
            isTorrServerRunning = torrRunning,
            webViewCacheBytes = webViewCacheBytes,
            legacyWebViewStorageBytes = legacyWebViewStorageBytes,
            lastScannedAt = System.currentTimeMillis()
        )
    }

    fun getUsageForApp(context: Context, app: MiniAppItem, storageId: String = app.storageId): MiniAppStorageUsage {
        val (lsBytes, lsCount, idbInfos, meta) = inspectAppDataDir(context, storageId)
        val idbBytes = idbInfos.sumOf { it.sizeBytes }
        return MiniAppStorageUsage(
            storageId = storageId,
            appTitle = app.title,
            folderName = app.folderName,
            appRootPath = app.appRootPath,
            isFolderApp = app.isFolderApp,
            localStorageBytes = lsBytes,
            localStorageKeyCount = lsCount,
            idbBytes = idbBytes,
            idbDatabases = idbInfos,
            folderTotalBytes = app.folderTotalBytes,
            fileCount = app.fileCount,
            lastUpdatedAt = meta.optLong("lastUpdatedAt", 0L)
        )
    }

    private data class RawDataInspection(
        val localStorageBytes: Long,
        val localStorageKeyCount: Int,
        val idbDatabases: List<IdbDatabaseInfo>,
        val meta: JSONObject
    )

    private fun inspectAppDataDir(context: Context, storageId: String): RawDataInspection {
        synchronized(lockFor(storageId)) {
            val lsMap = readLocalStorageMap(context, storageId)
            var lsBytes = 0L
            for ((k, v) in lsMap) {
                lsBytes += k.toByteArray(Charsets.UTF_8).size.toLong() + v.toByteArray(Charsets.UTF_8).size.toLong()
            }

            val meta = readMetaLocked(context, storageId)
            val idbList = mutableListOf<IdbDatabaseInfo>()
            val idbObj = meta.optJSONObject("idbDatabases")
            if (idbObj != null) {
                val keys = idbObj.keys()
                while (keys.hasNext()) {
                    val name = keys.next()
                    val entry = idbObj.optJSONObject(name) ?: continue
                    idbList.add(
                        IdbDatabaseInfo(
                            name = name,
                            scopedName = entry.optString("scopedName", ""),
                            sizeBytes = entry.optLong("sizeBytes", 0L)
                        )
                    )
                }
            }
            return RawDataInspection(
                localStorageBytes = lsBytes,
                localStorageKeyCount = lsMap.size,
                idbDatabases = idbList.sortedByDescending { it.sizeBytes },
                meta = meta
            )
        }
    }

    fun computeWebViewCacheBytes(context: Context): Long {
        var total = 0L
        total += computeFolderStats(context.cacheDir, excludeTransient = false).first
        val dataDir = File(context.applicationInfo.dataDir)
        val webViewDefault = File(dataDir, "app_webview/Default")
        total += computeFolderStats(File(webViewDefault, "Cache"), excludeTransient = false).first
        total += computeFolderStats(File(webViewDefault, "Code Cache"), excludeTransient = false).first
        total += computeFolderStats(File(webViewDefault, "GPUCache"), excludeTransient = false).first
        total += computeFolderStats(File(dataDir, "app_webview/ShaderCache"), excludeTransient = false).first
        return total
    }

    fun computeLegacyWebViewStorageBytes(context: Context): Long {
        val dataDir = File(context.applicationInfo.dataDir)
        val webViewDefault = File(dataDir, "app_webview/Default")
        var total = 0L
        total += computeFolderStats(File(webViewDefault, "Local Storage"), excludeTransient = false).first
        total += computeFolderStats(File(webViewDefault, "IndexedDB"), excludeTransient = false).first
        total += computeFolderStats(File(webViewDefault, "databases"), excludeTransient = false).first
        total += computeFolderStats(File(webViewDefault, "Session Storage"), excludeTransient = false).first
        val cookies = File(webViewDefault, "Cookies")
        if (cookies.exists() && cookies.isFile) total += cookies.length()
        return total
    }

    fun clearWebViewCache(context: Context) {
        try {
            context.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
        } catch (e: Exception) {
            Log.w(TAG, "Error clearing cacheDir", e)
        }
        try {
            val dataDir = File(context.applicationInfo.dataDir)
            val webViewDefault = File(dataDir, "app_webview/Default")
            File(webViewDefault, "Cache").deleteRecursively()
            File(webViewDefault, "Code Cache").deleteRecursively()
            File(webViewDefault, "GPUCache").deleteRecursively()
        } catch (e: Exception) {
            Log.w(TAG, "Error clearing WebView cache folders", e)
        }
        mainHandler.post {
            try {
                val wv = WebView(context.applicationContext)
                wv.clearCache(true)
                wv.destroy()
            } catch (e: Exception) {
                Log.w(TAG, "WebView.clearCache warning", e)
            }
        }
    }

    fun clearLegacyWebViewStorage(context: Context) {
        mainHandler.post {
            try {
                WebStorage.getInstance().deleteAllData()
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
            } catch (e: Exception) {
                Log.w(TAG, "Error clearing WebStorage/Cookies", e)
            }
        }
        // Also clear recorded IDB sizes across metadata since Chromium IndexedDB was wiped
        val dataRoot = getDataRootDir(context)
        dataRoot.listFiles()?.forEach { subDir ->
            if (!subDir.isDirectory) return@forEach
            val sid = subDir.name
            synchronized(lockFor(sid)) {
                val metaFile = getMetaFile(context, sid)
                if (metaFile.exists()) {
                    val meta = readMetaLocked(context, sid)
                    meta.put("idbDatabases", JSONObject())
                    meta.put("pendingIdbDeletes", JSONArray())
                    atomicWriteText(metaFile, meta.toString(2))
                }
            }
        }
    }

    // =========================================================================
    // HTML INJECTION & JS PER-APP STORAGE VIRTUALIZATION SHIM
    // =========================================================================

    fun injectStorageShimIntoHtml(html: String, shimScript: String): String {
        val scriptTag = "<script data-miniapp-storage=\"1\">\n$shimScript\n</script>"
        val headMatcher = HEAD_OPEN_PATTERN.matcher(html)
        if (headMatcher.find()) {
            val idx = headMatcher.end()
            return html.substring(0, idx) + "\n" + scriptTag + "\n" + html.substring(idx)
        }
        val htmlMatcher = HTML_OPEN_PATTERN.matcher(html)
        if (htmlMatcher.find()) {
            val idx = htmlMatcher.end()
            return html.substring(0, idx) + "\n<head>" + scriptTag + "</head>\n" + html.substring(idx)
        }
        val doctypeMatcher = DOCTYPE_PATTERN.matcher(html)
        if (doctypeMatcher.find()) {
            val idx = doctypeMatcher.end()
            return html.substring(0, idx) + "\n" + scriptTag + "\n" + html.substring(idx)
        }
        return "$scriptTag\n$html"
    }

    fun buildStorageShimScript(context: Context, identity: AppStorageIdentity): String {
        val allowLegacy = isLegacyAdoptionAllowed(context, identity.storageId)
        val pendingDeletes = getPendingIdbDeletes(context, identity.storageId)
        val appIdJson = JSONObject.quote(identity.storageId)
        val pendingDeletesJson = JSONArray(pendingDeletes).toString()

        return """
            (function() {
              if (window.__MINIAPP_STORAGE_ACTIVE__) return;
              if (!window.Android || typeof window.Android.__storageLoadAll !== 'function') return;
              window.__MINIAPP_STORAGE_ACTIVE__ = true;
              window.__MINIAPP_STORAGE_ID__ = $appIdJson;

              var APP_ID = $appIdJson;
              var ALLOW_LEGACY = $allowLegacy;
              var PENDING_IDB_DELETES = $pendingDeletesJson;

              var nativeLS = null;
              try { nativeLS = window.localStorage; } catch(e) {}

              var store = Object.create(null);
              try {
                var raw = window.Android.__storageLoadAll(APP_ID);
                if (raw) {
                  var parsed = JSON.parse(raw);
                  if (parsed && typeof parsed === 'object') {
                    var initKeys = Object.keys(parsed);
                    for (var i = 0; i < initKeys.length; i++) {
                      store[initKeys[i]] = String(parsed[initKeys[i]]);
                    }
                  }
                }
              } catch(e) {}

              function getKeys() { return Object.keys(store); }

              function adoptLegacyIfPresent(k) {
                if (!ALLOW_LEGACY || !nativeLS) return undefined;
                try {
                  var lv = nativeLS.getItem(k);
                  if (lv !== null && lv !== undefined) {
                    var strVal = String(lv);
                    store[k] = strVal;
                    try { window.Android.__storageSet(APP_ID, k, strVal); } catch(e) {}
                    return strVal;
                  }
                } catch(e) {}
                return undefined;
              }

              var storageTarget = {
                getItem: function(key) {
                  var k = String(key);
                  if (Object.prototype.hasOwnProperty.call(store, k)) return store[k];
                  var adopted = adoptLegacyIfPresent(k);
                  return adopted !== undefined ? adopted : null;
                },
                setItem: function(key, value) {
                  var k = String(key);
                  var v = String(value);
                  store[k] = v;
                  try { window.Android.__storageSet(APP_ID, k, v); } catch(e) {}
                },
                removeItem: function(key) {
                  var k = String(key);
                  delete store[k];
                  try { window.Android.__storageRemove(APP_ID, k); } catch(e) {}
                },
                clear: function() {
                  var ks = getKeys();
                  for (var i = 0; i < ks.length; i++) delete store[ks[i]];
                  ALLOW_LEGACY = false;
                  try { window.Android.__storageClear(APP_ID); } catch(e) {}
                },
                key: function(index) {
                  var ks = getKeys();
                  return (index >= 0 && index < ks.length) ? ks[index] : null;
                }
              };

              Object.defineProperty(storageTarget, 'length', {
                get: function() { return getKeys().length; },
                enumerable: false,
                configurable: true
              });

              var scopedLocalStorage = new Proxy(storageTarget, {
                get: function(target, prop) {
                  if (prop === 'length') return getKeys().length;
                  if (prop in target) {
                    var val = target[prop];
                    return typeof val === 'function' ? val.bind(target) : val;
                  }
                  if (typeof prop === 'symbol') return undefined;
                  var k = String(prop);
                  if (Object.prototype.hasOwnProperty.call(store, k)) return store[k];
                  return adoptLegacyIfPresent(k);
                },
                set: function(target, prop, value) {
                  if (typeof prop === 'symbol') return true;
                  var k = String(prop);
                  var v = String(value);
                  store[k] = v;
                  try { window.Android.__storageSet(APP_ID, k, v); } catch(e) {}
                  return true;
                },
                deleteProperty: function(target, prop) {
                  if (typeof prop === 'symbol') return true;
                  var k = String(prop);
                  delete store[k];
                  try { window.Android.__storageRemove(APP_ID, k); } catch(e) {}
                  return true;
                },
                has: function(target, prop) {
                  if (prop in target) return true;
                  return typeof prop === 'string' && Object.prototype.hasOwnProperty.call(store, prop);
                },
                ownKeys: function() { return getKeys(); },
                getOwnPropertyDescriptor: function(target, prop) {
                  if (typeof prop === 'string' && Object.prototype.hasOwnProperty.call(store, prop)) {
                    return { enumerable: true, configurable: true, writable: true, value: store[prop] };
                  }
                  return undefined;
                }
              });

              try {
                Object.defineProperty(window, 'localStorage', {
                  get: function() { return scopedLocalStorage; },
                  configurable: true
                });
              } catch(e) {}

              try {
                var idb = window.indexedDB;
                if (idb) {
                  var idbPrefix = '__ma_' + APP_ID + '__';
                  var origOpen = idb.open.bind(idb);
                  var origDelete = idb.deleteDatabase.bind(idb);
                  var origDatabases = typeof idb.databases === 'function' ? idb.databases.bind(idb) : null;
                  var measureTimers = Object.create(null);

                  if (Array.isArray(PENDING_IDB_DELETES) && PENDING_IDB_DELETES.length > 0) {
                    for (var d = 0; d < PENDING_IDB_DELETES.length; d++) {
                      try { origDelete(PENDING_IDB_DELETES[d]); } catch(e) {}
                    }
                    try { window.Android.__idbAckDeletes(APP_ID); } catch(e) {}
                  }

                  function scheduleMeasure(db, rawName) {
                    try {
                      if (measureTimers[rawName]) clearTimeout(measureTimers[rawName]);
                      measureTimers[rawName] = setTimeout(function() { measureDb(db, rawName); }, 3500);
                    } catch(e) {}
                  }

                  function estimateRecordBytes(val) {
                    if (val === null || val === undefined) return 4;
                    if (typeof val === 'string') return val.length * 2;
                    if (typeof val === 'number' || typeof val === 'boolean') return 8;
                    if (typeof Blob !== 'undefined' && val instanceof Blob) return val.size || 0;
                    if (typeof ArrayBuffer !== 'undefined' && val instanceof ArrayBuffer) return val.byteLength || 0;
                    if (ArrayBuffer.isView && ArrayBuffer.isView(val)) return val.byteLength || 0;
                    try { return JSON.stringify(val).length * 2; } catch(e) { return 128; }
                  }

                  function measureDb(db, rawName) {
                    try {
                      if (!db || !db.objectStoreNames || db.objectStoreNames.length === 0) {
                        window.Android.__idbReportSize(APP_ID, rawName, 0);
                        return;
                      }
                      var storeNames = Array.prototype.slice.call(db.objectStoreNames);
                      var tx = db.transaction(storeNames, 'readonly');
                      var totalBytes = 0;
                      storeNames.forEach(function(sn) {
                        var os = tx.objectStore(sn);
                        var cntReq = os.count();
                        cntReq.onsuccess = function() {
                          var count = cntReq.result || 0;
                          if (count <= 0) return;
                          // Sample via cursor up to 60 records to avoid UI freezes/OOM on huge stores
                          var maxSample = count <= 150 ? count : 60;
                          var sampled = 0;
                          var sampleBytes = 0;
                          var curReq = os.openCursor();
                          curReq.onsuccess = function(ev) {
                            var cursor = ev.target.result;
                            if (cursor && sampled < maxSample) {
                              sampleBytes += estimateRecordBytes(cursor.value);
                              sampled++;
                              cursor.continue();
                            } else if (sampled > 0) {
                              totalBytes += Math.round((sampleBytes / sampled) * count);
                            }
                          };
                        };
                      });
                      tx.oncomplete = function() {
                        try { window.Android.__idbReportSize(APP_ID, rawName, totalBytes); } catch(e) {}
                      };
                    } catch(e) {}
                  }

                  idb.open = function(name, version) {
                    var rawName = String(name);
                    var scopedName = rawName.indexOf(idbPrefix) === 0 ? rawName : (idbPrefix + rawName);
                    try { window.Android.__idbRegister(APP_ID, rawName, scopedName); } catch(e) {}
                    var req = (arguments.length >= 2) ? origOpen(scopedName, version) : origOpen(scopedName);
                    try {
                      req.addEventListener('success', function() {
                        var db = req.result;
                        if (db && typeof db.transaction === 'function' && !db.__maWrapped) {
                          db.__maWrapped = true;
                          var origTx = db.transaction.bind(db);
                          db.transaction = function() {
                            var tx = origTx.apply(db, arguments);
                            var mode = arguments.length >= 2 ? arguments[1] : 'readonly';
                            if (mode === 'readwrite') {
                              try {
                                tx.addEventListener('complete', function() { scheduleMeasure(db, rawName); });
                              } catch(e) {}
                            }
                            return tx;
                          };
                        }
                      });
                    } catch(e) {}
                    return req;
                  };

                  idb.deleteDatabase = function(name) {
                    var rawName = String(name);
                    var scopedName = rawName.indexOf(idbPrefix) === 0 ? rawName : (idbPrefix + rawName);
                    try { window.Android.__idbUnregister(APP_ID, rawName); } catch(e) {}
                    return origDelete(scopedName);
                  };

                  if (origDatabases) {
                    idb.databases = function() {
                      return origDatabases().then(function(list) {
                        return list
                          .filter(function(info) { return info && info.name && info.name.indexOf(idbPrefix) === 0; })
                          .map(function(info) { return { name: info.name.slice(idbPrefix.length), version: info.version }; });
                      });
                    };
                  }
                }
              } catch(e) {}
            })();
        """.trimIndent()
    }

    // =========================================================================
    // INTERNAL HELPERS
    // =========================================================================

    private fun readMetaLocked(context: Context, storageId: String): JSONObject {
        val file = getMetaFile(context, storageId)
        if (!file.exists() || !file.canRead()) return JSONObject()
        return try {
            JSONObject(file.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun touchMetaLocked(context: Context, identity: AppStorageIdentity, force: Boolean = true) {
        val metaFile = getMetaFile(context, identity.storageId)
        val now = System.currentTimeMillis()
        if (!force && metaFile.exists()) {
            val prev = metaTouchCache[identity.storageId]
            if (prev != null &&
                prev.filePath == metaFile.absolutePath &&
                prev.displayName == identity.displayName &&
                prev.folderName == identity.folderName &&
                prev.appRootPath == identity.appRootPath &&
                prev.isFolderApp == identity.isFolderApp &&
                (now - prev.touchedAtMs) < META_TOUCH_THROTTLE_MS
            ) {
                return
            }
        }
        val meta = readMetaLocked(context, identity.storageId)
        populateIdentityMeta(meta, identity)
        meta.put("lastUpdatedAt", now)
        atomicWriteText(metaFile, meta.toString(2))
        metaTouchCache[identity.storageId] = MetaTouchState(
            filePath = metaFile.absolutePath,
            displayName = identity.displayName,
            folderName = identity.folderName,
            appRootPath = identity.appRootPath,
            isFolderApp = identity.isFolderApp,
            touchedAtMs = now
        )
    }

    private fun populateIdentityMeta(meta: JSONObject, identity: AppStorageIdentity) {
        if (identity.displayName.isNotBlank()) meta.put("title", identity.displayName)
        if (identity.folderName.isNotBlank()) meta.put("folderName", identity.folderName)
        if (identity.appRootPath.isNotBlank()) meta.put("appRootPath", identity.appRootPath)
        meta.put("isFolderApp", identity.isFolderApp)
        if (!meta.has("allowLegacyAdoption")) meta.put("allowLegacyAdoption", true)
    }

    private fun atomicWriteText(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun sanitizeSlug(raw: String): String {
        return raw.lowercase(Locale.US)
            .replace(SLUG_INVALID_REGEX, "_")
            .replace(MULTI_UNDERSCORE_REGEX, "_")
            .trim('_')
            .take(28)
            .ifBlank { "app" }
    }

    private fun shortSha256(input: String): String {
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            val digest = md.digest(input.toByteArray(Charsets.UTF_8))
            val chars = CharArray(8)
            for (i in 0 until 4) {
                val b = digest[i].toInt() and 0xFF
                chars[i * 2] = HEX_CHARS[b ushr 4]
                chars[i * 2 + 1] = HEX_CHARS[b and 0x0F]
            }
            String(chars)
        } catch (_: Exception) {
            Integer.toHexString(input.hashCode())
        }
    }
}
