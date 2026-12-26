package com.example.scanner

import android.os.Environment
import android.util.Log
import com.example.model.MiniAppItem
import com.example.storage.MiniAppStorageManager
import com.example.util.ShortcutHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.regex.Pattern

object DirectoryScanner {
    private const val TAG = "DirectoryScanner"
    private val TITLE_PATTERN = Pattern.compile("<title>(.*?)</title>", Pattern.CASE_INSENSITIVE or Pattern.DOTALL)
    private val WHITESPACE_REGEX = Regex("\\s+")

    private val RESERVED_ROOT_DIRS = setOf("data", "backups", "widgets", "apps")

    val BASE_DIR: File
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "MiniApps")

    val DEFAULT_DIR: File
        get() = File(BASE_DIR, "APPs")

    fun resolveEffectiveAppsDir(directory: File): File {
        if (directory.name.equals("MiniApps", ignoreCase = true)) {
            val appsSub = File(directory, "APPs")
            if (appsSub.exists() && appsSub.isDirectory) return appsSub
            val legacyAppsSub = File(directory, "Apps")
            if (legacyAppsSub.exists() && legacyAppsSub.isDirectory) return legacyAppsSub
        }
        return directory
    }

    fun resolveDataRootDir(directory: File): File {
        val parent = if (directory.name.equals("Apps", ignoreCase = true)) directory.parentFile else directory
        return File(parent ?: BASE_DIR, "Data")
    }

    private fun computeShallowFolderStats(dir: File): Pair<Long, Int> {
        var bytes = 0L
        var count = 0
        try {
            val children = dir.listFiles() ?: return Pair(0L, 0)
            for (child in children) {
                if (child.name.startsWith(".")) continue
                if (child.isFile && !MiniAppStorageManager.isTransientRuntimeFile(child)) {
                    bytes += child.length()
                    count++
                }
            }
        } catch (_: Exception) {}
        return Pair(bytes, count)
    }

    suspend fun scanLocalDirectory(directory: File): List<MiniAppItem> = withContext(Dispatchers.IO) {
        val items = mutableListOf<MiniAppItem>()
        if (!directory.exists() || !directory.isDirectory) {
            return@withContext items
        }

        val scanDir = resolveEffectiveAppsDir(directory)
        try {
            val files = scanDir.listFiles() ?: return@withContext items
            for (file in files) {
                if (file.name.startsWith(".")) continue
                if (file.isDirectory && file.name.lowercase() in RESERVED_ROOT_DIRS) continue

                if (file.isDirectory) {
                    val indexFile = File(file, "index.html")
                    if (indexFile.exists() && indexFile.isFile) {
                        val title = extractTitleFromFile(indexFile) ?: formatName(file.name)
                        val iconFile = ShortcutHelper.findDefaultIconFile(indexFile.absolutePath)
                        val (folderBytes, folderFileCount) = computeShallowFolderStats(file)
                        val identity = MiniAppStorageManager.resolveIdentityForLocalFile(indexFile, scanDir, title)
                        items.add(
                            MiniAppItem(
                                id = indexFile.absolutePath,
                                title = title,
                                path = "file://${indexFile.absolutePath}",
                                folderName = file.name,
                                isSample = false,
                                sizeBytes = indexFile.length(),
                                lastModified = maxOf(file.lastModified(), indexFile.lastModified()),
                                description = "Folder: ${file.name}",
                                iconPath = iconFile?.absolutePath,
                                storageId = identity.storageId,
                                folderTotalBytes = folderBytes,
                                fileCount = folderFileCount,
                                isFolderApp = true,
                                appRootPath = file.absolutePath
                            )
                        )
                    } else {
                        val htmlFiles = file.listFiles { _, name -> name.endsWith(".html", ignoreCase = true) }
                        if (!htmlFiles.isNullOrEmpty()) {
                            val target = htmlFiles.sortedBy { it.name.lowercase() }.first()
                            val title = extractTitleFromFile(target) ?: formatName(target.nameWithoutExtension)
                            val iconFile = ShortcutHelper.findDefaultIconFile(target.absolutePath)
                            val (folderBytes, folderFileCount) = computeShallowFolderStats(file)
                            val identity = MiniAppStorageManager.resolveIdentityForLocalFile(target, scanDir, title)
                            items.add(
                                MiniAppItem(
                                    id = target.absolutePath,
                                    title = title,
                                    path = "file://${target.absolutePath}",
                                    folderName = file.name,
                                    isSample = false,
                                    sizeBytes = target.length(),
                                    lastModified = maxOf(file.lastModified(), target.lastModified()),
                                    description = "Folder: ${file.name} / ${target.name}",
                                    iconPath = iconFile?.absolutePath,
                                    storageId = identity.storageId,
                                    folderTotalBytes = folderBytes,
                                    fileCount = folderFileCount,
                                    isFolderApp = true,
                                    appRootPath = file.absolutePath
                                )
                            )
                        }
                    }
                } else if (file.isFile && file.name.endsWith(".html", ignoreCase = true)) {
                    val title = extractTitleFromFile(file) ?: formatName(file.nameWithoutExtension)
                    val iconFile = ShortcutHelper.findDefaultIconFile(file.absolutePath)
                    val identity = MiniAppStorageManager.resolveIdentityForLocalFile(file, scanDir, title)
                    items.add(
                        MiniAppItem(
                            id = file.absolutePath,
                            title = title,
                            path = "file://${file.absolutePath}",
                            folderName = scanDir.name,
                            isSample = false,
                            sizeBytes = file.length(),
                            lastModified = file.lastModified(),
                            description = "File: ${file.name}",
                            iconPath = iconFile?.absolutePath,
                            storageId = identity.storageId,
                            folderTotalBytes = file.length(),
                            fileCount = 1,
                            isFolderApp = false,
                            appRootPath = file.absolutePath
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error scanning directory $directory", e)
        }
        items
    }

    suspend fun deleteDemoSamplesFromDirectory(targetDir: File): Boolean = withContext(Dispatchers.IO) {
        // Preserved as a safe no-op so user MiniApps named calculator, notes, etc. are never auto-deleted.
        targetDir.exists() && targetDir.isDirectory
    }

    private data class CachedTitleEntry(val lastModified: Long, val sizeBytes: Long, val title: String?)
    private val titleCache = java.util.concurrent.ConcurrentHashMap<String, CachedTitleEntry>()

    private fun extractTitleFromFile(file: File): String? {
        val key = file.absolutePath
        val mod = file.lastModified()
        val len = file.length()
        val cached = titleCache[key]
        if (cached != null && cached.lastModified == mod && cached.sizeBytes == len) {
            return cached.title
        }
        val parsed = try {
            file.inputStream().use { extractTitleFromStream(it) }
        } catch (e: Exception) {
            null
        }
        titleCache[key] = CachedTitleEntry(mod, len, parsed)
        return parsed
    }

    private fun extractTitleFromStream(inputStream: InputStream): String? {
        return try {
            val buffer = ByteArray(4096)
            val bytesRead = inputStream.read(buffer)
            if (bytesRead <= 0) return null
            val content = String(buffer, 0, bytesRead, Charsets.UTF_8)
            val matcher = TITLE_PATTERN.matcher(content)
            if (matcher.find()) {
                matcher.group(1)
                    ?.trim()
                    ?.replace(WHITESPACE_REGEX, " ")
                    ?.replace("&amp;", "&")
                    ?.replace("&lt;", "<")
                    ?.replace("&gt;", ">")
                    ?.replace("&quot;", "\"")
                    ?.replace("&#39;", "'")
                    ?.replace("&#x27;", "'")
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun formatName(raw: String): String {
        return raw.replace("_", " ").replace("-", " ")
            .split(" ")
            .filter { it.isNotEmpty() }
            .joinToString(" ") { it.replaceFirstChar { char -> char.uppercase() } }
    }
}
