package com.example.storage

import java.io.File
import java.util.Locale

/**
 * Pure, framework-free validation, path-normalization, unwrapping, and collision-safe
 * naming helpers for importing `.zip` / `.miniapp` archives as MiniApps.
 */
object MiniAppZipImportRules {
    const val MAX_ENTRIES = 2_000
    const val MAX_TOTAL_EXTRACTED_BYTES = 250L * 1024L * 1024L
    const val MAX_SINGLE_ENTRY_BYTES = 100L * 1024L * 1024L
    const val MAX_FOLDER_NAME_LENGTH = 64

    private val ILLEGAL_NAME_CHARS = Regex("[/\\\\:*?\"<>|\\u0000\\r\\n\\t]")
    private val MULTI_SPACE_OR_UNDERSCORE = Regex("[\\s_]+")
    private val WINDOWS_DRIVE_PREFIX = Regex("^[A-Za-z]:")

    /**
     * Normalizes a raw ZIP entry name and returns null if it is unsafe or junk metadata
     * (absolute paths, drive letters, `..` traversal, null bytes, or macOS `__MACOSX`/`.DS_Store`).
     */
    fun normalizeZipEntryPath(rawName: String?): String? {
        if (rawName.isNullOrBlank()) return null
        if (rawName.indexOf('\u0000') >= 0) return null

        // Convert Windows separators first so backslash traversal is caught everywhere
        var cleaned = rawName.replace('\\', '/').trim()
        if (cleaned.startsWith("/") || WINDOWS_DRIVE_PREFIX.containsMatchIn(cleaned)) {
            return null
        }

        while (cleaned.startsWith("./")) {
            cleaned = cleaned.removePrefix("./")
        }
        if (cleaned.isEmpty() || cleaned == ".") return null

        val isDir = cleaned.endsWith("/")
        val segments = cleaned.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null

        val normalizedSegments = mutableListOf<String>()
        for (segment in segments) {
            when (segment) {
                "." -> continue
                ".." -> return null
                else -> normalizedSegments.add(segment)
            }
        }
        if (normalizedSegments.isEmpty()) return null

        if (isIgnoredMetadataEntry(normalizedSegments)) return null

        val joined = normalizedSegments.joinToString("/")
        return if (isDir) "$joined/" else joined
    }

    fun isIgnoredMetadataEntry(segments: List<String>): Boolean {
        val first = segments.firstOrNull() ?: return true
        if (first == "__MACOSX") return true
        val last = segments.lastOrNull() ?: return true
        if (last.equals(".DS_Store", ignoreCase = true) || last.startsWith("._")) return true
        return false
    }

    /**
     * Verifies [candidateFile] stays strictly inside [targetRootDir] using canonical paths
     * with a trailing separator boundary check (blocking prefix confusion like `/tmp/app2`).
     */
    fun isSafeChildPath(targetRootDir: File, candidateFile: File): Boolean {
        return try {
            val rootCanonical = targetRootDir.canonicalPath
            val rootPrefix = rootCanonical.trimEnd(File.separatorChar) + File.separator
            val candidateCanonical = candidateFile.canonicalPath
            candidateCanonical.startsWith(rootPrefix)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * If every non-metadata file entry lives inside the exact same single top-level folder
     * (e.g. `my_app/index.html`, `my_app/js/main.js`), returns `"my_app"` so it can be unwrapped.
     * Returns null if files already sit at root or span multiple top-level folders.
     */
    fun detectSingleTopLevelFolder(normalizedEntryPaths: List<String>): String? {
        val fileEntries = normalizedEntryPaths
            .map { it.trim('/') }
            .filter { it.isNotEmpty() }
        if (fileEntries.isEmpty()) return null

        var commonTopFolder: String? = null
        var sawFileAtRoot = false

        for (entry in normalizedEntryPaths) {
            val isDir = entry.endsWith("/")
            val trimmed = entry.trim('/')
            if (trimmed.isEmpty()) continue
            val slashIdx = trimmed.indexOf('/')
            if (slashIdx < 0) {
                if (!isDir) {
                    sawFileAtRoot = true
                    break
                } else {
                    if (commonTopFolder == null) {
                        commonTopFolder = trimmed
                    } else if (commonTopFolder != trimmed) {
                        return null
                    }
                }
            } else {
                val top = trimmed.substring(0, slashIdx)
                if (commonTopFolder == null) {
                    commonTopFolder = top
                } else if (commonTopFolder != top) {
                    return null
                }
            }
        }

        return if (sawFileAtRoot) null else commonTopFolder
    }

    /**
     * Returns true if `index.html` exists at the resolved root after optional top-level unwrapping.
     */
    fun hasRootIndexHtml(normalizedEntryPaths: List<String>, unwrapFolder: String?): Boolean {
        val prefix = unwrapFolder?.let { "${it.trim('/')}/" }.orEmpty()
        return normalizedEntryPaths.any { raw ->
            if (raw.endsWith("/")) return@any false
            val relative = if (prefix.isNotEmpty() && raw.startsWith(prefix)) {
                raw.removePrefix(prefix)
            } else if (prefix.isEmpty()) {
                raw
            } else {
                return@any false
            }
            relative.equals("index.html", ignoreCase = true)
        }
    }

    /**
     * Strips archive extensions (`.zip`, `.miniapp`) and illegal filename characters.
     */
    fun sanitizeFolderName(rawName: String?): String {
        var cleaned = rawName?.trim().orEmpty()
        if (cleaned.endsWith(".miniapp", ignoreCase = true)) {
            cleaned = cleaned.substring(0, cleaned.length - ".miniapp".length)
        } else if (cleaned.endsWith(".zip", ignoreCase = true)) {
            cleaned = cleaned.substring(0, cleaned.length - ".zip".length)
        }

        cleaned = cleaned
            .replace(ILLEGAL_NAME_CHARS, "_")
            .replace("..", "_")
            .replace(MULTI_SPACE_OR_UNDERSCORE, " ")
            .trim(' ', '.', '-', '_')

        if (cleaned.length > MAX_FOLDER_NAME_LENGTH) {
            cleaned = cleaned.substring(0, MAX_FOLDER_NAME_LENGTH).trim(' ', '.', '-', '_')
        }
        return cleaned.ifBlank { "miniapp" }
    }

    /**
     * Returns a non-existing directory under [rootDir] so importing never overwrites an existing app.
     */
    fun resolveUniqueDestinationDir(rootDir: File, desiredName: String): File {
        val base = sanitizeFolderName(desiredName)
        var candidate = File(rootDir, base)
        if (!candidate.exists()) return candidate

        var suffix = 2
        while (suffix < 10_000) {
            candidate = File(rootDir, "${base}_$suffix")
            if (!candidate.exists()) return candidate
            suffix++
        }
        return File(rootDir, "${base}_${System.currentTimeMillis()}")
    }

    /**
     * Returns true when an incoming `ACTION_VIEW` MIME type or filename represents a ZIP / `.miniapp` package.
     */
    fun shouldHandleViewIntent(mimeType: String?, nameOrPath: String?): Boolean {
        val mime = mimeType?.lowercase(Locale.US)?.trim().orEmpty()
        if (mime == "application/zip" || mime == "application/x-zip-compressed") {
            return true
        }
        val path = nameOrPath?.substringBefore('?')?.substringBefore('#')?.lowercase(Locale.US)?.trim().orEmpty()
        return path.endsWith(".zip") || path.endsWith(".miniapp")
    }
}
