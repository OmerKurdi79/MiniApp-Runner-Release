package com.example.bridge

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale

/**
 * Complete native File Manager, StatFs storage volume stats, MediaScannerConnection sync,
 * and FileProvider Open/Share engine for MiniApps.
 */
object NativeFileManagerBridge {
    private const val TAG = "NativeFileManagerBridge"

    private val PROTECTED_PATHS = setOf(
        "/",
        "/sdcard",
        "/storage",
        "/storage/emulated",
        "/storage/emulated/0",
        "/data",
        "/system"
    )

    private val MEDIA_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif", "dng", "svg",
        "mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "ts", "flv", "wmv",
        "mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "wma", "amr", "mid", "midi"
    )

    fun resolveMimeType(file: File): String {
        if (file.isDirectory) return "inode/directory"
        val ext = file.extension.lowercase(Locale.US)
        if (ext.isEmpty()) return "application/octet-stream"
        return when (ext) {
            "html", "htm" -> "text/html"
            "js", "mjs", "cjs" -> "application/javascript"
            "css" -> "text/css"
            "json" -> "application/json"
            "svg" -> "image/svg+xml"
            "webp" -> "image/webp"
            "heic", "heif" -> "image/heic"
            "mkv" -> "video/x-matroska"
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "flac" -> "audio/flac"
            "opus" -> "audio/opus"
            "ogg" -> "audio/ogg"
            "wav" -> "audio/wav"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            "apk" -> "application/vnd.android.package-archive"
            "txt", "md", "log", "csv", "py", "kt", "java", "xml", "yaml", "yml", "sh" -> "text/plain"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }

    fun isMediaFile(file: File): Boolean {
        val ext = file.extension.lowercase(Locale.US)
        return ext in MEDIA_EXTENSIONS
    }

    fun isProtectedPath(file: File): Boolean {
        val canonical = try {
            file.canonicalPath.trimEnd('/').ifEmpty { "/" }
        } catch (_: Exception) {
            file.absolutePath.trimEnd('/').ifEmpty { "/" }
        }
        val extRoot = try {
            Environment.getExternalStorageDirectory().canonicalPath.trimEnd('/')
        } catch (_: Exception) {
            "/storage/emulated/0"
        }
        return canonical in PROTECTED_PATHS || canonical == extRoot
    }

    // =========================================================================
    // DIRECTORY LISTING, FILE INFO, AND STORAGE STATS
    // =========================================================================

    fun toEntryJson(file: File, includeChildCount: Boolean = false): JSONObject {
        val isDir = file.isDirectory
        val mime = resolveMimeType(file)
        return JSONObject().apply {
            put("name", file.name)
            put("path", file.absolutePath)
            put("isDirectory", isDir)
            put("size", if (isDir) 0L else file.length())
            put("lastModified", file.lastModified())
            put("mimeType", mime)
            put("extension", if (isDir) "" else file.extension.lowercase(Locale.US))
            put("isHidden", file.name.startsWith("."))
            put("canRead", file.canRead())
            put("canWrite", file.canWrite())
            if (includeChildCount) {
                put("childCount", if (isDir) (file.list()?.size ?: 0) else 0)
            }
        }
    }

    fun listDirectory(dir: File, optionsJson: String? = null): JSONObject {
        val out = JSONObject()
        try {
            val opts = if (!optionsJson.isNullOrBlank() && optionsJson.trim().startsWith("{")) {
                try { JSONObject(optionsJson) } catch (_: Exception) { JSONObject() }
            } else {
                JSONObject()
            }
            val showHidden = opts.optBoolean("showHidden", true)
            val sortBy = opts.optString("sortBy", "name").trim().lowercase(Locale.US)
            val sortOrder = opts.optString("sortOrder", "asc").trim().lowercase(Locale.US)
            val foldersFirst = opts.optBoolean("foldersFirst", true)
            val query = opts.optString("query", opts.optString("search", "")).trim().lowercase(Locale.US)
            val includeChildCount = opts.optBoolean("includeChildCount", false)
            val offset = opts.optInt("offset", 0).coerceAtLeast(0)
            val limit = opts.optInt("limit", 0).coerceAtLeast(0)

            out.put("path", dir.absolutePath)
            out.put("parentPath", dir.parent ?: "")
            out.put("exists", dir.exists())
            out.put("isDirectory", dir.isDirectory)

            if (!dir.exists() || !dir.isDirectory) {
                out.put("ok", false)
                out.put("totalCount", 0)
                out.put("entries", JSONArray())
                out.put("error", if (!dir.exists()) "Directory does not exist" else "Path is not a directory")
                return out
            }

            val rawChildren = dir.listFiles().orEmpty()
            val needsSize = sortBy == "size"
            val needsModified = sortBy == "date" || sortBy == "modified" || sortBy == "lastmodified"

            data class IndexedEntry(
                val file: File,
                val name: String,
                val lowerName: String,
                val isDir: Boolean,
                val ext: String,
                val size: Long,
                val lastModified: Long
            )

            val entries = ArrayList<IndexedEntry>(rawChildren.size)
            for (child in rawChildren) {
                val name = child.name
                if (!showHidden && name.startsWith(".")) continue
                val lowerName = name.lowercase(Locale.US)
                if (query.isNotEmpty() && !lowerName.contains(query)) continue
                val isDir = child.isDirectory
                val ext = if (isDir) "" else child.extension.lowercase(Locale.US)
                val size = if (needsSize && !isDir) child.length() else -1L
                val mod = if (needsModified) child.lastModified() else 0L
                entries.add(IndexedEntry(child, name, lowerName, isDir, ext, size, mod))
            }

            val baseComparator: Comparator<IndexedEntry> = when (sortBy) {
                "date", "modified", "lastmodified" -> compareBy<IndexedEntry> { it.lastModified }.thenBy { it.lowerName }
                "size" -> compareBy<IndexedEntry> { it.size }.thenBy { it.lowerName }
                "type", "ext", "extension" -> compareBy<IndexedEntry> { it.ext }.thenBy { it.lowerName }
                else -> compareBy { it.lowerName }
            }
            val orderedComparator = if (sortOrder == "desc") baseComparator.reversed() else baseComparator
            val finalComparator = if (foldersFirst) {
                compareByDescending<IndexedEntry> { it.isDir }.then(orderedComparator)
            } else {
                orderedComparator
            }

            entries.sortWith(finalComparator)
            val totalCount = entries.size
            val sliced = when {
                offset >= totalCount -> emptyList()
                limit > 0 -> entries.subList(offset, (offset.toLong() + limit.toLong()).coerceAtMost(totalCount.toLong()).toInt())
                offset > 0 -> entries.subList(offset, totalCount)
                else -> entries
            }

            val arr = JSONArray()
            for (item in sliced) {
                val child = item.file
                val isDir = item.isDir
                val finalSize = if (isDir) 0L else if (item.size >= 0L) item.size else child.length()
                val finalMod = if (needsModified) item.lastModified else child.lastModified()
                val mime = if (isDir) "inode/directory" else resolveMimeType(child)
                arr.put(
                    JSONObject().apply {
                        put("name", item.name)
                        put("path", child.absolutePath)
                        put("isDirectory", isDir)
                        put("size", finalSize)
                        put("lastModified", finalMod)
                        put("mimeType", mime)
                        put("extension", item.ext)
                        put("isHidden", item.name.startsWith("."))
                        put("canRead", child.canRead())
                        put("canWrite", child.canWrite())
                        if (includeChildCount) {
                            put("childCount", if (isDir) (child.list()?.size ?: 0) else 0)
                        }
                    }
                )
            }

            out.put("ok", true)
            out.put("totalCount", totalCount)
            out.put("count", arr.length())
            out.put("hasMore", if (limit > 0) (offset + arr.length()) < totalCount else false)
            out.put("entries", arr)
        } catch (e: Exception) {
            Log.e(TAG, "listDirectory error: ${dir.path}", e)
            out.put("ok", false)
            out.put("totalCount", 0)
            out.put("entries", JSONArray())
            out.put("error", e.message ?: "Failed listing directory")
        }
        return out
    }

    fun getFileInfo(file: File): JSONObject {
        return JSONObject().apply {
            put("ok", true)
            put("exists", file.exists())
            put("name", file.name)
            put("path", file.absolutePath)
            put("parentPath", file.parent ?: "")
            put("isDirectory", file.isDirectory)
            put("isFile", file.isFile)
            put("isHidden", file.name.startsWith("."))
            put("size", if (file.isFile) file.length() else 0L)
            put("lastModified", file.lastModified())
            put("mimeType", if (file.exists()) resolveMimeType(file) else "")
            put("extension", if (file.isDirectory) "" else file.extension.lowercase(Locale.US))
            put("canRead", file.canRead())
            put("canWrite", file.canWrite())
        }
    }

    fun getStorageStats(pathOverride: File? = null): JSONObject {
        val out = JSONObject()
        return try {
            val rawTarget = pathOverride?.takeIf { it.exists() }
                ?: Environment.getExternalStorageDirectory()
            val target = if (rawTarget.isFile) rawTarget.parentFile ?: rawTarget else rawTarget
            val stat = StatFs(target.absolutePath)
            val total = stat.totalBytes
            val free = stat.freeBytes
            val available = stat.availableBytes
            val used = (total - available).coerceAtLeast(0L)
            val usedPct = if (total > 0L) ((used.toDouble() / total.toDouble()) * 100.0) else 0.0

            out.put("ok", true)
            out.put("path", target.absolutePath)
            out.put("totalBytes", total)
            out.put("freeBytes", free)
            out.put("availableBytes", available)
            out.put("usedBytes", used)
            out.put("usedPercent", Math.round(usedPct * 100.0) / 100.0)
        } catch (e: Exception) {
            Log.w(TAG, "getStorageStats failed", e)
            out.put("ok", false)
            out.put("error", e.message ?: "Failed reading StatFs")
        }
    }

    // =========================================================================
    // NATIVE FILE MUTATION OPERATIONS + AUTOMATIC MEDIASTORE SYNC
    // =========================================================================

    fun mkdir(dir: File): JSONObject {
        return try {
            val existed = dir.exists() && dir.isDirectory
            val ok = existed || dir.mkdirs()
            JSONObject().apply {
                put("ok", ok)
                put("path", dir.absolutePath)
                put("created", !existed && ok)
                if (!ok) put("error", "Unable to create directory")
            }
        } catch (e: Exception) {
            JSONObject().apply {
                put("ok", false)
                put("path", dir.absolutePath)
                put("error", e.message ?: "mkdir failed")
            }
        }
    }

    fun deleteFile(context: Context, target: File, recursive: Boolean): JSONObject {
        val out = JSONObject().apply { put("path", target.absolutePath) }
        if (!target.exists()) {
            return out.put("ok", false).put("deletedCount", 0).put("error", "File does not exist")
        }
        if (isProtectedPath(target)) {
            return out.put("ok", false).put("deletedCount", 0).put("error", "Refusing to delete protected root path")
        }

        return try {
            val affectedPaths = ArrayList<String>()
            val deletedCount: Int
            val ok: Boolean
            if (target.isDirectory && recursive) {
                var walkedCount = 0
                try {
                    target.walkTopDown().forEach { f ->
                        walkedCount++
                        if (affectedPaths.size < 500 && f.isFile && isMediaFile(f)) {
                            affectedPaths.add(f.absolutePath)
                        }
                    }
                } catch (_: Exception) {}
                deletedCount = walkedCount
                ok = target.deleteRecursively()
            } else {
                if (target.isFile) {
                    affectedPaths.add(target.absolutePath)
                }
                ok = target.delete()
                deletedCount = if (ok) 1 else 0
            }

            if (ok && affectedPaths.isNotEmpty()) {
                scanMediaPaths(context, affectedPaths)
            }
            out.put("ok", ok)
            out.put("deletedCount", if (ok) deletedCount else 0)
            if (!ok) out.put("error", "Delete failed (directory may not be empty or permission denied)")
            out
        } catch (e: Exception) {
            Log.e(TAG, "deleteFile error: ${target.path}", e)
            out.put("ok", false).put("deletedCount", 0).put("error", e.message ?: "Delete failed")
        }
    }

    fun renameOrMoveFile(context: Context, src: File, dest: File): JSONObject {
        val out = JSONObject().apply {
            put("srcPath", src.absolutePath)
            put("destPath", dest.absolutePath)
        }
        if (!src.exists()) {
            return out.put("ok", false).put("error", "Source does not exist")
        }
        if (isProtectedPath(src)) {
            return out.put("ok", false).put("error", "Refusing to move protected root path")
        }

        return try {
            val srcCanonical = src.canonicalPath
            val destCanonical = dest.canonicalPath
            val finalDest = if (dest.exists() && dest.isDirectory && srcCanonical != destCanonical) {
                File(dest, src.name)
            } else {
                dest
            }
            out.put("destPath", finalDest.absolutePath)

            val finalDestCanonical = finalDest.canonicalPath
            if (srcCanonical == finalDestCanonical) {
                return out.put("ok", true)
            }
            if (src.isDirectory && finalDestCanonical.startsWith(srcCanonical.trimEnd(File.separatorChar) + File.separator)) {
                return out.put("ok", false).put("error", "Cannot move a directory into itself")
            }

            val oldPaths = collectScannablePaths(src)
            finalDest.parentFile?.mkdirs()

            var moved = src.renameTo(finalDest)
            if (!moved) {
                // Cross-filesystem fallback: copy then delete source
                val copyRes = copyRecursiveInternal(src, finalDest)
                if (copyRes.first) {
                    val cleaned = if (src.isDirectory) src.deleteRecursively() else src.delete()
                    moved = cleaned
                }
            }

            if (moved) {
                val newPaths = collectScannablePaths(finalDest)
                scanMediaPaths(context, oldPaths + newPaths)
            }
            out.put("ok", moved)
            if (!moved) out.put("error", "Move/rename failed")
            out
        } catch (e: Exception) {
            Log.e(TAG, "renameOrMoveFile error: ${src.path} -> ${dest.path}", e)
            out.put("ok", false).put("error", e.message ?: "Move/rename failed")
        }
    }

    fun copyFile(context: Context, src: File, dest: File): JSONObject {
        val out = JSONObject().apply {
            put("srcPath", src.absolutePath)
            put("destPath", dest.absolutePath)
        }
        if (!src.exists()) {
            return out.put("ok", false).put("bytesCopied", 0L).put("error", "Source does not exist")
        }

        return try {
            val srcCanonical = src.canonicalPath
            val finalDest = if (dest.exists() && dest.isDirectory && src.isFile) {
                File(dest, src.name)
            } else {
                dest
            }
            out.put("destPath", finalDest.absolutePath)

            val finalDestCanonical = finalDest.canonicalPath
            if (srcCanonical == finalDestCanonical) {
                return out.put("ok", false).put("bytesCopied", 0L).put("error", "Source and destination are identical")
            }
            if (src.isDirectory && finalDestCanonical.startsWith(srcCanonical.trimEnd(File.separatorChar) + File.separator)) {
                return out.put("ok", false).put("bytesCopied", 0L).put("error", "Cannot copy a directory into itself")
            }

            val (ok, bytesCopied) = copyRecursiveInternal(src, finalDest)
            if (ok) {
                val newPaths = collectScannablePaths(finalDest)
                scanMediaPaths(context, newPaths)
            }
            out.put("ok", ok)
            out.put("bytesCopied", bytesCopied)
            if (!ok) out.put("error", "Copy failed")
            out
        } catch (e: Exception) {
            Log.e(TAG, "copyFile error: ${src.path} -> ${dest.path}", e)
            out.put("ok", false).put("bytesCopied", 0L).put("error", e.message ?: "Copy failed")
        }
    }

    private fun copyRecursiveInternal(src: File, dst: File): Pair<Boolean, Long> {
        if (src.isFile) {
            dst.parentFile?.mkdirs()
            var copied = 0L
            FileInputStream(src).use { input ->
                FileOutputStream(dst).use { output ->
                    copied = input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            return true to copied
        }
        if (src.isDirectory) {
            if (!dst.exists() && !dst.mkdirs()) return false to 0L
            var totalBytes = 0L
            src.listFiles()?.forEach { child ->
                val (childOk, bytes) = copyRecursiveInternal(child, File(dst, child.name))
                if (!childOk) return false to totalBytes
                totalBytes += bytes
            }
            return true to totalBytes
        }
        return false to 0L
    }

    fun scanMediaPaths(context: Context, paths: Collection<String>) {
        val unique = paths.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (unique.isEmpty()) return
        try {
            MediaScannerConnection.scanFile(
                context.applicationContext,
                unique.toTypedArray(),
                null,
                null
            )
        } catch (e: Exception) {
            Log.w(TAG, "MediaScannerConnection.scanFile warning", e)
        }
    }

    private fun collectScannablePaths(target: File, maxEntries: Int = 500): List<String> {
        if (target.isFile) {
            return listOf(target.absolutePath)
        }
        val list = mutableListOf<String>()
        try {
            for (f in target.walkTopDown()) {
                if (list.size >= maxEntries) break
                if (f.isFile && isMediaFile(f)) {
                    list.add(f.absolutePath)
                }
            }
        } catch (_: Exception) {}
        return list
    }

    // =========================================================================
    // NATIVE FILE OPEN & SHARE VIA FILEPROVIDER (NO FileUriExposedException)
    // =========================================================================

    fun fileProviderAuthority(context: Context): String {
        return "${context.packageName}.fileprovider"
    }

    fun resolveContentUri(context: Context, fileOrUriPath: String, fileResolver: (String) -> File): Pair<Uri, String>? {
        val trimmed = fileOrUriPath.trim()
        if (trimmed.isBlank()) return null

        if (trimmed.startsWith("content://", ignoreCase = true)) {
            val uri = Uri.parse(trimmed)
            val mime = context.contentResolver.getType(uri) ?: "*/*"
            return uri to mime
        }

        val file = fileResolver(trimmed)
        if (!file.exists() || !file.isFile) return null
        val contentUri = FileProvider.getUriForFile(context, fileProviderAuthority(context), file)
        return contentUri to resolveMimeType(file)
    }

    fun buildOpenFileIntent(
        context: Context,
        fileOrUriPath: String,
        mimeTypeOverride: String? = null,
        packageName: String? = null,
        fileResolver: (String) -> File
    ): Intent? {
        val resolved = resolveContentUri(context, fileOrUriPath, fileResolver) ?: return null
        val (uri, detectedMime) = resolved
        val mime = mimeTypeOverride?.trim()?.takeIf { it.isNotEmpty() } ?: detectedMime
        val targetPackage = packageName?.trim()?.takeIf { it.isNotEmpty() }
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            clipData = ClipData.newRawUri(uri.lastPathSegment ?: "file", uri)
            if (targetPackage != null) {
                setPackage(targetPackage)
            }
        }
    }

    fun buildShareFileIntent(
        context: Context,
        fileOrUriPath: String,
        mimeTypeOverride: String? = null,
        chooserTitle: String? = null,
        fileResolver: (String) -> File
    ): Intent? {
        val resolved = resolveContentUri(context, fileOrUriPath, fileResolver) ?: return null
        val (uri, detectedMime) = resolved
        val mime = mimeTypeOverride?.trim()?.takeIf { it.isNotEmpty() } ?: detectedMime
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri(uri.lastPathSegment ?: "file", uri)
        }
        return Intent.createChooser(sendIntent, chooserTitle?.takeIf { it.isNotBlank() } ?: "Share File").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun buildShareMultipleFilesIntent(
        context: Context,
        paths: List<String>,
        mimeTypeOverride: String? = null,
        chooserTitle: String? = null,
        fileResolver: (String) -> File
    ): Intent? {
        val uris = ArrayList<Uri>()
        val validPaths = ArrayList<String>()
        val detectedMimes = mutableSetOf<String>()
        for (p in paths) {
            val resolved = resolveContentUri(context, p, fileResolver) ?: continue
            uris.add(resolved.first)
            validPaths.add(p)
            detectedMimes.add(resolved.second)
        }
        if (uris.isEmpty()) return null
        if (uris.size == 1) {
            return buildShareFileIntent(context, validPaths.first(), mimeTypeOverride, chooserTitle, fileResolver)
        }

        val mime = mimeTypeOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: commonMimeType(detectedMimes)

        val clip = ClipData.newRawUri("files", uris[0]).apply {
            for (i in 1 until uris.size) {
                addItem(ClipData.Item(uris[i]))
            }
        }
        val sendIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = mime
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = clip
        }
        return Intent.createChooser(sendIntent, chooserTitle?.takeIf { it.isNotBlank() } ?: "Share Files").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun commonMimeType(mimes: Set<String>): String {
        if (mimes.isEmpty()) return "*/*"
        if (mimes.size == 1) return mimes.first()
        val prefixes = mimes.map { it.substringBefore('/') }.toSet()
        return if (prefixes.size == 1) "${prefixes.first()}/*" else "*/*"
    }
}
