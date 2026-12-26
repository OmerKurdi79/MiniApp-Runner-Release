package com.example.runner

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import com.example.manifest.MiniAppManifestConfig
import com.example.storage.MiniAppStorageManager
import java.io.File
import java.util.Locale

/**
 * Pure virtual-origin mapping, MIME resolution, and ES module detection helpers
 * extracted from [com.example.WebAppActivity].
 */
object VirtualOriginHelper {
    const val VIRTUAL_HOST = "miniapp.local"
    const val VIRTUAL_ORIGIN = "https://$VIRTUAL_HOST"
    const val YOUTUBE_EMBED_HOST = "appassets.androidplatform.net"
    const val YOUTUBE_EMBED_ORIGIN = "https://$YOUTUBE_EMBED_HOST"
    const val YOUTUBE_EMBED_PATH = "/__embed__/youtube"

    private val ES_MODULE_SCRIPT_PATTERN = Regex(
        "<script\\b[^>]*\\btype\\s*=\\s*[\"']?module[\"']?",
        setOf(RegexOption.IGNORE_CASE)
    )

    data class VirtualOriginMapping(
        val rootDir: File,
        val folderName: String,
        val virtualUrl: String
    )

    fun resolveMimeTypeForFile(fileName: String): String {
        val dotIdx = fileName.lastIndexOf('.')
        if (dotIdx < 0 || dotIdx == fileName.length - 1) return "application/octet-stream"
        return when (val ext = fileName.substring(dotIdx + 1).lowercase(Locale.US)) {
            "html", "htm" -> "text/html"
            "js", "mjs", "cjs" -> "application/javascript"
            "css" -> "text/css"
            "json", "map", "webmanifest" -> "application/json"
            "wasm" -> "application/wasm"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "ico" -> "image/x-icon"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "ttf" -> "font/ttf"
            "otf" -> "font/otf"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "ogg" -> "audio/ogg"
            "m4a" -> "audio/mp4"
            "mp4" -> "video/mp4"
            "webm" -> "video/webm"
            "txt", "md" -> "text/plain"
            "xml" -> "application/xml"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }

    fun resolveCharsetForMime(mimeType: String): String? {
        return when {
            mimeType.startsWith("text/") -> "UTF-8"
            mimeType == "application/javascript" -> "UTF-8"
            mimeType == "application/json" -> "UTF-8"
            mimeType == "application/xml" -> "UTF-8"
            mimeType == "image/svg+xml" -> "UTF-8"
            else -> null
        }
    }

    fun buildVirtualOriginMapping(
        context: Context,
        realAppUrl: String,
        displayTitle: String? = null
    ): VirtualOriginMapping? {
        val trimmed = realAppUrl.trim()
        if (!trimmed.startsWith("file://", ignoreCase = true)) return null

        val beforeHash = trimmed.substringBefore("#")
        val fragment = if (trimmed.contains("#")) "#" + trimmed.substringAfter("#") else ""
        val beforeQuery = beforeHash.substringBefore("?")
        val query = if (beforeHash.contains("?")) "?" + beforeHash.substringAfter("?") else ""

        val decodedPath = Uri.decode(beforeQuery.removePrefix("file://")).trim()
        if (decodedPath.isBlank()) return null

        val entryFile = try {
            File(decodedPath).canonicalFile
        } catch (_: Exception) {
            File(decodedPath).absoluteFile
        }
        if (!entryFile.exists() || !entryFile.isFile || !entryFile.canRead()) return null

        val identity = MiniAppStorageManager.resolveIdentity(context, trimmed, displayTitle)
        val candidateRoot = if (identity.isFolderApp && identity.appRootPath.isNotBlank()) {
            try {
                File(identity.appRootPath).canonicalFile
            } catch (_: Exception) {
                File(identity.appRootPath).absoluteFile
            }
        } else {
            entryFile.parentFile ?: return null
        }

        val rootDir = if (candidateRoot.exists() && candidateRoot.isDirectory) {
            candidateRoot
        } else {
            entryFile.parentFile ?: return null
        }

        val rootPrefix = rootDir.path.trimEnd(File.separatorChar) + File.separator
        val relPath = if (entryFile.path.startsWith(rootPrefix)) {
            entryFile.path.removePrefix(rootPrefix).replace(File.separatorChar, '/')
        } else {
            entryFile.name
        }

        val folderName = rootDir.name.ifBlank { "app" }
        val encodedSegments = (listOf(folderName) + relPath.split('/').filter { it.isNotEmpty() })
            .joinToString("/") { Uri.encode(it) }
        val virtualUrl = "$VIRTUAL_ORIGIN/$encodedSegments$query$fragment"
        return VirtualOriginMapping(rootDir = rootDir, folderName = folderName, virtualUrl = virtualUrl)
    }

    fun resolveVirtualUriToLocalFile(
        uri: Uri,
        rootDir: File?,
        folderName: String
    ): File? {
        if (rootDir == null) return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (!uri.host.equals(VIRTUAL_HOST, ignoreCase = true)) return null

        val encodedPath = uri.encodedPath ?: return null
        val rawSegments = encodedPath.split('/').filter { it.isNotEmpty() }
        if (rawSegments.isEmpty()) return null

        val decodedSegments = rawSegments.map { Uri.decode(it) }
        if (decodedSegments.any { it == ".." || it.contains('\u0000') || it.contains('/') || it.contains('\\') }) {
            return null
        }

        val rootCanonical = try {
            rootDir.canonicalFile
        } catch (_: Exception) {
            rootDir.absoluteFile
        }
        val rootPrefix = rootCanonical.path.trimEnd(File.separatorChar) + File.separator

        fun resolveInsideRoot(segments: List<String>): File? {
            if (segments.isEmpty()) return null
            val rel = segments.joinToString(File.separator)
            val candidate = try {
                File(rootCanonical, rel).canonicalFile
            } catch (_: Exception) {
                return null
            }
            if (candidate.path != rootCanonical.path && !candidate.path.startsWith(rootPrefix)) {
                return null
            }
            if (candidate.isDirectory) {
                val indexCandidate = File(candidate, "index.html")
                if (indexCandidate.exists() && indexCandidate.isFile) return indexCandidate
            }
            return candidate
        }

        // Primary mapping: https://miniapp.local/<folderName>/<relativePath>
        if (decodedSegments.first() == folderName) {
            val relSegments = decodedSegments.drop(1)
            if (relSegments.isEmpty()) {
                val indexFile = File(rootCanonical, "index.html")
                if (indexFile.exists() && indexFile.isFile) return indexFile
            } else {
                val primary = resolveInsideRoot(relSegments)
                if (primary != null && primary.exists() && primary.isFile) {
                    return primary
                }
            }
        }

        // Secondary mapping for root-relative module imports (e.g. "/assets/main.js") inside the MiniApp folder
        val direct = resolveInsideRoot(decodedSegments)
        if (direct != null && direct.exists() && direct.isFile) {
            return direct
        }
        return null
    }

    fun shouldUseVirtualOrigin(
        realAppUrl: String,
        manifest: MiniAppManifestConfig?
    ): Boolean {
        if (manifest?.virtualOrigin != null) {
            return manifest.virtualOrigin
        }
        val trimmed = realAppUrl.trim()
        if (!trimmed.startsWith("file://", ignoreCase = true)) return false
        val decodedPath = Uri.decode(
            trimmed.removePrefix("file://").substringBefore("?").substringBefore("#")
        ).trim()
        if (decodedPath.isBlank()) return false
        val entryFile = File(decodedPath)
        if (!entryFile.exists() || !entryFile.isFile || !entryFile.canRead() || entryFile.length() > 15L * 1024L * 1024L) {
            return false
        }
        return try {
            // Stream-scan in 16 KB chunks with 256-char overlap to avoid allocating huge HTML strings on launch
            entryFile.bufferedReader(Charsets.UTF_8).use { reader ->
                val chunk = CharArray(16 * 1024)
                var tail = ""
                while (true) {
                    val n = reader.read(chunk)
                    if (n <= 0) break
                    val window = if (tail.isEmpty()) String(chunk, 0, n) else tail + String(chunk, 0, n)
                    if (ES_MODULE_SCRIPT_PATTERN.containsMatchIn(window)) {
                        return true
                    }
                    tail = if (window.length > 256) window.substring(window.length - 256) else window
                }
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun toRealAppUrl(
        url: String?,
        fallbackAppPath: String,
        mapping: VirtualOriginMapping?
    ): String {
        if (url.isNullOrBlank()) return fallbackAppPath
        val uri = try {
            Uri.parse(url)
        } catch (_: Exception) {
            return url
        }
        if (uri.scheme.equals("https", ignoreCase = true) && uri.host.equals(VIRTUAL_HOST, ignoreCase = true)) {
            val localFile = resolveVirtualUriToLocalFile(uri, mapping?.rootDir, mapping?.folderName.orEmpty())
            if (localFile != null) {
                val query = uri.encodedQuery?.let { "?$it" }.orEmpty()
                val fragment = uri.encodedFragment?.let { "#$it" }.orEmpty()
                return "file://${localFile.absolutePath}$query$fragment"
            }
            return fallbackAppPath
        }
        return url
    }
}
