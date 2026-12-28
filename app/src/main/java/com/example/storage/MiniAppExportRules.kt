package com.example.storage

import java.util.Locale

data class ExportFileCandidate(
    val relativePath: String,
    val fileName: String,
    val sizeBytes: Long,
    val defaultSelected: Boolean,
    val isSensitive: Boolean,
    val warningReason: String?
)

data class ExportGroupRow(
    val key: String,
    val displayName: String,
    val isDirectory: Boolean,
    val files: List<ExportFileCandidate>,
    val totalBytes: Long,
    val defaultSelectedCount: Int,
    val warningReason: String?
)

/**
 * Pure, framework-free allowlist rules for deciding which MiniApp files are
 * pre-checked by default when exporting/sharing a `.miniapp` archive.
 */
object MiniAppExportRules {

    private val ALLOWED_EXTENSIONS = setOf(
        "html", "htm", "css", "js", "mjs", "wasm", "svg",
        "woff", "woff2", "ttf", "otf", "eot"
    )

    private val ALLOWED_ICON_EXTENSIONS = setOf(
        "png", "jpg", "jpeg", "webp", "ico", "svg", "gif"
    )

    private val ALLOWED_ROOT_JSON_FILES = setOf(
        "miniapp.json", "manifest.json"
    )

    private val SENSITIVE_DIRECTORIES = setOf(
        "attachments", "responses", "data", "cache", "logs",
        "backups", "uploads", "__pycache__", ".git",
        "node_modules", "tmp", "temp", "private", "secrets",
        "sessions", "chats"
    )

    private val SENSITIVE_EXTENSIONS = mapOf(
        "key" to "Key file",
        "pem" to "Certificate/key file",
        "jks" to "Keystore file",
        "keystore" to "Keystore file",
        "p12" to "Keystore file",
        "pfx" to "Keystore file",
        "crt" to "Certificate file",
        "cer" to "Certificate file",
        "der" to "Certificate file",
        "db" to "Database file",
        "db-wal" to "Database file",
        "db-shm" to "Database file",
        "sqlite" to "Database file",
        "sqlite3" to "Database file",
        "sqlite-wal" to "Database file",
        "sqlite-shm" to "Database file",
        "log" to "Log file",
        "pid" to "Runtime PID file",
        "pyc" to "Compiled cache file",
        "pyo" to "Compiled cache file",
        "py" to "Python script",
        "sh" to "Shell script",
        "bash" to "Shell script",
        "bat" to "Script file",
        "ps1" to "Script file"
    )

    private val SENSITIVE_NAME_TOKENS = listOf(
        "secret", "token", "cookie", "credential", "chat", "history"
    )

    fun normalizeRelativePath(rawPath: String): String {
        var cleaned = rawPath.replace('\\', '/').trim()
        while (cleaned.startsWith("./")) {
            cleaned = cleaned.removePrefix("./")
        }
        return cleaned.trimStart('/')
    }

    /**
     * Evaluates whether [relativePath] should be pre-checked in the `.miniapp` export sheet.
     * Precedence:
     * 1. `exportExclude` patterns in `miniapp.json` (always uncheck)
     * 2. `exportInclude` patterns in `miniapp.json` (force pre-check)
     * 3. Built-in privacy/runtime exclusions (unchecked with warning)
     * 4. Built-in static web-app allowlist (pre-checked)
     * 5. Everything else (unchecked by default as optional asset)
     */
    fun evaluateFile(
        relativePath: String,
        sizeBytes: Long,
        exportInclude: List<String> = emptyList(),
        exportExclude: List<String> = emptyList()
    ): ExportFileCandidate {
        val norm = normalizeRelativePath(relativePath)
        val fileName = norm.substringAfterLast('/')
        val lowerPath = norm.lowercase(Locale.US)
        val lowerName = fileName.lowercase(Locale.US)
        val isRootFile = !norm.contains('/')

        if (exportExclude.any { matchesManifestPattern(lowerPath, it) }) {
            return ExportFileCandidate(
                relativePath = norm,
                fileName = fileName,
                sizeBytes = sizeBytes,
                defaultSelected = false,
                isSensitive = true,
                warningReason = "Excluded by miniapp.json"
            )
        }

        if (exportInclude.any { matchesManifestPattern(lowerPath, it) }) {
            return ExportFileCandidate(
                relativePath = norm,
                fileName = fileName,
                sizeBytes = sizeBytes,
                defaultSelected = true,
                isSensitive = false,
                warningReason = null
            )
        }

        val sensitiveReason = detectSensitiveReason(lowerPath, lowerName, isRootFile)
        if (sensitiveReason != null) {
            return ExportFileCandidate(
                relativePath = norm,
                fileName = fileName,
                sizeBytes = sizeBytes,
                defaultSelected = false,
                isSensitive = true,
                warningReason = sensitiveReason
            )
        }

        if (isAllowedStaticFile(lowerName, isRootFile)) {
            return ExportFileCandidate(
                relativePath = norm,
                fileName = fileName,
                sizeBytes = sizeBytes,
                defaultSelected = true,
                isSensitive = false,
                warningReason = null
            )
        }

        return ExportFileCandidate(
            relativePath = norm,
            fileName = fileName,
            sizeBytes = sizeBytes,
            defaultSelected = false,
            isSensitive = false,
            warningReason = "Not in default app allowlist"
        )
    }

    private fun detectSensitiveReason(
        lowerPath: String,
        lowerName: String,
        isRootFile: Boolean
    ): String? {
        val segments = lowerPath.split('/')
        if (segments.size > 1) {
            for (i in 0 until segments.size - 1) {
                if (segments[i] in SENSITIVE_DIRECTORIES) {
                    return "Private/runtime folder (${segments[i]}/)"
                }
            }
        }

        if (lowerName == ".env" || lowerName.startsWith(".env.")) {
            return "Environment file"
        }

        if (lowerName.endsWith(".sqlite-wal") || lowerName.endsWith(".sqlite-shm")) {
            return "Database file"
        }
        val ext = extractExtension(lowerName)
        SENSITIVE_EXTENSIONS[ext]?.let { return it }

        val matchedToken = SENSITIVE_NAME_TOKENS.firstOrNull { token ->
            lowerPath.contains(token)
        }
        if (matchedToken != null) {
            return "Name matches '$matchedToken'"
        }

        if (ext == "json" && !(isRootFile && lowerName in ALLOWED_ROOT_JSON_FILES)) {
            return "Runtime/data JSON file"
        }

        return null
    }

    private fun isAllowedStaticFile(lowerName: String, isRootFile: Boolean): Boolean {
        if (isRootFile && lowerName in ALLOWED_ROOT_JSON_FILES) return true
        val ext = extractExtension(lowerName)
        if (ext in ALLOWED_EXTENSIONS) return true
        val baseName = lowerName.substringBeforeLast('.', missingDelimiterValue = lowerName)
        if (baseName == "icon" && ext in ALLOWED_ICON_EXTENSIONS) return true
        return false
    }

    private fun extractExtension(lowerFileName: String): String {
        val dot = lowerFileName.lastIndexOf('.')
        if (dot <= 0 || dot == lowerFileName.lastIndex) return ""
        return lowerFileName.substring(dot + 1)
    }

    /**
     * Groups evaluated files into top-level folders and top-level files for the compact
     * Export Preview sheet. Safe-selected items appear before skipped/sensitive items.
     */
    fun buildGroupRows(files: List<ExportFileCandidate>): List<ExportGroupRow> {
        val grouped = linkedMapOf<String, MutableList<ExportFileCandidate>>()
        for (file in files.sortedBy { it.relativePath.lowercase(Locale.US) }) {
            val slashIdx = file.relativePath.indexOf('/')
            val key = if (slashIdx > 0) file.relativePath.substring(0, slashIdx) else file.relativePath
            grouped.getOrPut(key) { mutableListOf() }.add(file)
        }

        return grouped.map { (key, groupFiles) ->
            val isDir = groupFiles.size > 1 || groupFiles.first().relativePath.contains('/')
            val totalBytes = groupFiles.sumOf { it.sizeBytes }
            val defaultCount = groupFiles.count { it.defaultSelected }
            val firstWarning = groupFiles.firstOrNull { it.isSensitive }?.warningReason
                ?: groupFiles.firstOrNull { !it.defaultSelected }?.warningReason
            ExportGroupRow(
                key = key,
                displayName = if (isDir) "$key/" else key,
                isDirectory = isDir,
                files = groupFiles,
                totalBytes = totalBytes,
                defaultSelectedCount = defaultCount,
                warningReason = when {
                    defaultCount == groupFiles.size -> null
                    defaultCount == 0 -> firstWarning
                    else -> "${groupFiles.size - defaultCount} skipped by default"
                }
            )
        }.sortedWith(
            compareByDescending<ExportGroupRow> { it.defaultSelectedCount > 0 }
                .thenBy { !it.isDirectory }
                .thenBy { it.displayName.lowercase(Locale.US) }
        )
    }

    /**
     * Simple, linear-time glob and folder-prefix matcher (supports `*` and `?`, no regex backtracking).
     * Patterns ending with `/` or matching a bare folder name match everything under that prefix.
     */
    fun matchesManifestPattern(rawRelativePath: String, rawPattern: String): Boolean {
        val path = normalizeRelativePath(rawRelativePath).lowercase(Locale.US)
        val pattern = normalizeRelativePath(rawPattern).lowercase(Locale.US)
        if (pattern.isEmpty() || path.isEmpty()) return false

        // Folder prefix match: e.g. "assets/" or "docs" matching "docs/readme.md"
        val trimmedDir = pattern.trimEnd('/')
        if (pattern.endsWith("/")) {
            return path.startsWith("$trimmedDir/")
        }
        if (path == pattern || path.startsWith("$trimmedDir/")) {
            return true
        }

        // Glob match against full relative path
        if (wildcardMatch(path, pattern)) return true

        // Convenience: filename-only patterns like "*.py" or ".env*" match at any depth
        if (!pattern.contains('/')) {
            val fileName = path.substringAfterLast('/')
            if (wildcardMatch(fileName, pattern)) return true
        }

        return false
    }

    /**
     * Iterative two-pointer wildcard matcher (`*` matches any sequence including `/`, `?` matches one char).
     */
    private fun wildcardMatch(text: String, pattern: String): Boolean {
        var t = 0
        var p = 0
        var starIdx = -1
        var matchIdx = 0

        while (t < text.length) {
            when {
                p < pattern.length && (pattern[p] == '?' || pattern[p] == text[t]) -> {
                    t++
                    p++
                }
                p < pattern.length && pattern[p] == '*' -> {
                    starIdx = p
                    matchIdx = t
                    p++
                }
                starIdx != -1 -> {
                    p = starIdx + 1
                    matchIdx++
                    t = matchIdx
                }
                else -> return false
            }
        }
        while (p < pattern.length && pattern[p] == '*') {
            p++
        }
        return p == pattern.length
    }
}
