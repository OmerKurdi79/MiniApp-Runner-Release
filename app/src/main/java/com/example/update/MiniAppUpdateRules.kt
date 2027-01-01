package com.example.update

import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long
)

data class ReleaseInfo(
    val tagName: String,
    val htmlUrl: String,
    val isDraft: Boolean,
    val isPrerelease: Boolean,
    val publishedAt: String,
    val assets: List<ReleaseAsset>
)

data class MiniAppUpdateSpec(
    val repo: String,
    val version: String? = null,
    val tagPrefix: String? = null,
    val asset: String? = null
)

data class MatchedRelease(
    val repo: String,
    val tagName: String,
    val version: String,
    val htmlUrl: String,
    val publishedAt: String,
    val asset: ReleaseAsset
)

data class ManifestSafetySnapshot(
    val repo: String? = null,
    val version: String? = null,
    val virtualOrigin: Boolean = false
)

enum class UpdateSafetyWarningType {
    REPO_CHANGED,
    REPO_REMOVED,
    VIRTUAL_ORIGIN_CHANGED
}

data class UpdateSafetyWarning(
    val type: UpdateSafetyWarningType,
    val message: String
)

data class StagedSafetyReport(
    val warnings: List<UpdateSafetyWarning> = emptyList()
) {
    val hasRepoLockIssue: Boolean
        get() = warnings.any {
            it.type == UpdateSafetyWarningType.REPO_CHANGED ||
                it.type == UpdateSafetyWarningType.REPO_REMOVED
        }

    val hasWarnings: Boolean
        get() = warnings.isNotEmpty()
}

data class DiffOptions(
    val maxTextFileBytes: Long = 256L * 1024L,
    val maxLineLength: Int = 1024,
    val maxAvgLineLength: Int = 220,
    val maxTotalDiffBytes: Int = 1024 * 1024,
    val maxLcsLines: Int = 400
)

/**
 * Pure, framework-free rules for optional GitHub Releases MiniApp updates:
 * - Strict `owner/repo` validation & HTTPS host allowlisting
 * - Unified single/multi-app release + asset matching & version comparison
 * - Case-insensitive repo-lock & `virtualOrigin`-flip safety checks
 * - Compact bounded `.diff.txt` generator with minified/binary/large-file guards
 */
object MiniAppUpdateRules {
    const val MAX_REDIRECT_HOPS = 5

    private val OWNER_SEGMENT_REGEX = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?$")
    private val REPO_SEGMENT_REGEX = Regex("^[A-Za-z0-9._-]{1,100}$")
    private val TEXT_EXTENSIONS = setOf("html", "htm", "js", "mjs", "css", "json", "svg", "md", "txt")

    fun normalizeRepo(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split('/')
        if (parts.size != 2) return null
        val owner = parts[0]
        val repo = parts[1]
        if (!OWNER_SEGMENT_REGEX.matches(owner)) return null
        if (!REPO_SEGMENT_REGEX.matches(repo)) return null
        if (repo == "." || repo == ".." || repo.contains("..")) return null
        return "$owner/$repo"
    }

    fun isValidRepo(raw: String?): Boolean = normalizeRepo(raw) != null

    fun isAllowedGitHubUrl(rawUrl: String?, allowApiHost: Boolean): Boolean {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        return try {
            val uri = URI(trimmed)
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            if (uri.userInfo != null) return false
            if (uri.port != -1 && uri.port != 443) return false
            val host = uri.host?.lowercase(Locale.US)?.takeIf { it.isNotBlank() } ?: return false
            when {
                allowApiHost && host == "api.github.com" -> true
                host == "github.com" -> true
                host == "githubusercontent.com" -> true
                host.endsWith(".githubusercontent.com") -> true
                else -> false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun extractVersionFromTag(tagName: String, tagPrefix: String?): String {
        var value = tagName.trim()
        val prefix = tagPrefix?.trim().orEmpty()
        if (prefix.isNotEmpty() && value.startsWith(prefix)) {
            value = value.removePrefix(prefix)
        }
        if ((value.startsWith("v") || value.startsWith("V")) && value.length > 1 && value[1].isDigit()) {
            value = value.substring(1)
        }
        return value.trim()
    }

    /**
     * Compares two version strings. Supports semver-style numeric segments (`1.2.10 > 1.2.2`),
     * treats release as newer than prerelease suffix (`1.0.0 > 1.0.0-rc.1`), and falls back
     * to case-insensitive lexicographical comparison for non-numeric tokens.
     */
    fun compareVersions(local: String?, remote: String?): Int {
        val a = normalizeVersionToken(local)
        val b = normalizeVersionToken(remote)
        if (a == b) return 0
        if (a.isEmpty()) return -1
        if (b.isEmpty()) return 1

        val (aCore, aPre) = splitPrerelease(a)
        val (bCore, bPre) = splitPrerelease(b)
        val aParts = aCore.split('.')
        val bParts = bCore.split('.')
        val maxLen = maxOf(aParts.size, bParts.size)

        for (i in 0 until maxLen) {
            val pa = aParts.getOrNull(i) ?: "0"
            val pb = bParts.getOrNull(i) ?: "0"
            val na = pa.toLongOrNull()
            val nb = pb.toLongOrNull()
            val cmp = when {
                na != null && nb != null -> na.compareTo(nb)
                else -> pa.compareTo(pb, ignoreCase = true)
            }
            if (cmp != 0) return cmp
        }

        return when {
            aPre.isEmpty() && bPre.isNotEmpty() -> 1
            aPre.isNotEmpty() && bPre.isEmpty() -> -1
            else -> aPre.compareTo(bPre, ignoreCase = true)
        }
    }

    fun isUpdateAvailable(localVersion: String?, remoteVersion: String?): Boolean {
        val remote = normalizeVersionToken(remoteVersion)
        if (remote.isEmpty()) return false
        val local = normalizeVersionToken(localVersion)
        if (local.isEmpty()) return true
        return compareVersions(local, remote) < 0
    }

    fun selectBestRelease(
        releases: List<ReleaseInfo>,
        spec: MiniAppUpdateSpec
    ): MatchedRelease? {
        val normalizedRepo = normalizeRepo(spec.repo) ?: return null
        val prefix = spec.tagPrefix?.trim().orEmpty()
        val exactAsset = spec.asset?.trim().orEmpty()

        var best: MatchedRelease? = null
        for (release in releases) {
            if (release.isDraft || release.isPrerelease) continue
            if (prefix.isNotEmpty() && !release.tagName.startsWith(prefix)) continue

            val matchedAsset = if (exactAsset.isNotEmpty()) {
                release.assets.firstOrNull { it.name.equals(exactAsset, ignoreCase = true) }
            } else {
                release.assets.firstOrNull {
                    it.name.endsWith(".miniapp", ignoreCase = true) ||
                        it.name.endsWith(".zip", ignoreCase = true)
                }
            } ?: continue

            if (!isAllowedGitHubUrl(matchedAsset.downloadUrl, allowApiHost = false)) continue

            val version = extractVersionFromTag(release.tagName, prefix)
            if (version.isEmpty()) continue

            val candidate = MatchedRelease(
                repo = normalizedRepo,
                tagName = release.tagName,
                version = version,
                htmlUrl = release.htmlUrl,
                publishedAt = release.publishedAt,
                asset = matchedAsset
            )
            if (best == null || compareVersions(best.version, candidate.version) < 0) {
                best = candidate
            }
        }
        return best
    }

    fun validateStagedManifest(
        installed: ManifestSafetySnapshot,
        staged: ManifestSafetySnapshot
    ): StagedSafetyReport {
        val warnings = mutableListOf<UpdateSafetyWarning>()
        val installedRepo = normalizeRepo(installed.repo)
        val stagedRepo = normalizeRepo(staged.repo)

        if (installedRepo != null) {
            when {
                stagedRepo == null -> warnings.add(
                    UpdateSafetyWarning(
                        type = UpdateSafetyWarningType.REPO_REMOVED,
                        message = "This update removes the 'repo' field from miniapp.json (expected $installedRepo)."
                    )
                )
                !installedRepo.equals(stagedRepo, ignoreCase = true) -> warnings.add(
                    UpdateSafetyWarning(
                        type = UpdateSafetyWarningType.REPO_CHANGED,
                        message = "This update changes 'repo' from $installedRepo to $stagedRepo."
                    )
                )
            }
        }

        if (installed.virtualOrigin != staged.virtualOrigin) {
            val fromLabel = if (installed.virtualOrigin) "https://miniapp.local" else "file://"
            val toLabel = if (staged.virtualOrigin) "https://miniapp.local" else "file://"
            warnings.add(
                UpdateSafetyWarning(
                    type = UpdateSafetyWarningType.VIRTUAL_ORIGIN_CHANGED,
                    message = "Origin switches from $fromLabel to $toLabel, which can hide existing IndexedDB data."
                )
            )
        }

        return StagedSafetyReport(warnings)
    }

    fun isReadableTextFile(file: File): Boolean {
        val ext = file.extension.lowercase(Locale.US)
        return ext in TEXT_EXTENSIONS
    }

    fun shouldSkipLineDiff(
        file: File,
        bytes: ByteArray,
        options: DiffOptions = DiffOptions()
    ): String? {
        if (!isReadableTextFile(file)) return "binary file"
        if (bytes.size.toLong() > options.maxTextFileBytes) return "large file (> ${options.maxTextFileBytes / 1024} KB)"
        if (bytes.any { it == 0.toByte() }) return "binary content"
        val text = bytes.toString(Charsets.UTF_8)
        if (text.isEmpty()) return null
        val lines = text.split('\n')
        var maxLen = 0
        for (line in lines) {
            if (line.length > maxLen) maxLen = line.length
        }
        if (maxLen > options.maxLineLength) return "minified/long line (${maxLen} chars)"
        val avgLen = text.length / lines.size.coerceAtLeast(1)
        if (lines.size >= 3 && avgLen > options.maxAvgLineLength) return "minified/dense text (avg ${avgLen} chars/line)"
        return null
    }

    fun generateBoundedDiff(
        oldDir: File,
        newDir: File,
        appName: String,
        oldVersion: String?,
        newVersion: String,
        activePermissions: List<String>,
        options: DiffOptions = DiffOptions()
    ): String {
        val oldFiles = collectRelativeFiles(oldDir)
        val newFiles = collectRelativeFiles(newDir)

        val added = newFiles.keys.filter { it !in oldFiles }.sorted()
        val removed = oldFiles.keys.filter { it !in newFiles }.sorted()
        val common = oldFiles.keys.filter { it in newFiles }.sorted()
        val modified = mutableListOf<String>()

        for (rel in common) {
            val oldBytes = oldFiles[rel]!!.readBytes()
            val newBytes = newFiles[rel]!!.readBytes()
            if (!oldBytes.contentEquals(newBytes)) {
                modified.add(rel)
            }
        }

        val sb = StringBuilder(8 * 1024)
        sb.appendLine("=== MiniApp Update Diff ===")
        sb.appendLine("App: $appName")
        sb.appendLine("Version: ${oldVersion?.takeIf { it.isNotBlank() } ?: "unknown"} -> $newVersion")
        sb.appendLine(
            "Active Permissions: ${
                if (activePermissions.isEmpty()) "None" else activePermissions.joinToString(", ")
            }"
        )
        sb.appendLine()
        sb.appendLine("Review Instruction:")
        sb.appendLine("Inspect this diff for suspicious network requests, hidden shell/Termux/Shizuku commands,")
        sb.appendLine("obfuscation, unexpected data exfiltration, or logic that abuses the active permissions above.")
        sb.appendLine()
        sb.appendLine("--- Summary ---")
        sb.appendLine("Added (${added.size}): ${if (added.isEmpty()) "none" else added.joinToString(", ")}")
        sb.appendLine("Removed (${removed.size}): ${if (removed.isEmpty()) "none" else removed.joinToString(", ")}")
        sb.appendLine("Modified (${modified.size}): ${if (modified.isEmpty()) "none" else modified.joinToString(", ")}")
        sb.appendLine()

        var truncated = false
        fun appendSection(text: String) {
            if (truncated) return
            val currentBytes = sb.length
            if (currentBytes + text.length > options.maxTotalDiffBytes) {
                sb.appendLine("... [Diff output capped at ${options.maxTotalDiffBytes / 1024} KB — review remaining files manually]")
                truncated = true
                return
            }
            sb.append(text)
        }

        for (rel in added) {
            val file = newFiles[rel]!!
            val bytes = file.readBytes()
            val skipReason = shouldSkipLineDiff(file, bytes, options)
            if (skipReason != null) {
                appendSection("+++ $rel ($skipReason — review manually; size=${bytes.size}B, sha256=${sha256Short(bytes)})\n\n")
            } else {
                val lines = bytes.toString(Charsets.UTF_8).replace("\r\n", "\n").split('\n')
                val block = buildString {
                    appendLine("+++ $rel (added, ${bytes.size}B)")
                    for (line in lines) append('+').appendLine(line)
                    appendLine()
                }
                appendSection(block)
            }
        }

        for (rel in removed) {
            val file = oldFiles[rel]!!
            val bytes = file.readBytes()
            val skipReason = shouldSkipLineDiff(file, bytes, options)
            if (skipReason != null) {
                appendSection("--- $rel ($skipReason — size=${bytes.size}B, sha256=${sha256Short(bytes)})\n\n")
            } else {
                appendSection("--- $rel (removed, ${bytes.size}B, sha256=${sha256Short(bytes)})\n\n")
            }
        }

        for (rel in modified) {
            val oldFile = oldFiles[rel]!!
            val newFile = newFiles[rel]!!
            val oldBytes = oldFile.readBytes()
            val newBytes = newFile.readBytes()
            val skipOld = shouldSkipLineDiff(oldFile, oldBytes, options)
            val skipNew = shouldSkipLineDiff(newFile, newBytes, options)
            val skipReason = skipNew ?: skipOld
            if (skipReason != null) {
                appendSection(
                    "=== $rel ($skipReason — review manually; " +
                        "old=${oldBytes.size}B/${sha256Short(oldBytes)} -> " +
                        "new=${newBytes.size}B/${sha256Short(newBytes)})\n\n"
                )
            } else {
                val oldLines = oldBytes.toString(Charsets.UTF_8).replace("\r\n", "\n").split('\n')
                val newLines = newBytes.toString(Charsets.UTF_8).replace("\r\n", "\n").split('\n')
                val diffLines = computeCompactLineDiff(oldLines, newLines, options.maxLcsLines)
                val block = buildString {
                    appendLine("=== $rel (${oldBytes.size}B -> ${newBytes.size}B)")
                    for (d in diffLines) appendLine(d)
                    appendLine()
                }
                appendSection(block)
            }
        }

        return sb.toString()
    }

    private fun computeCompactLineDiff(
        oldLines: List<String>,
        newLines: List<String>,
        maxLcsLines: Int
    ): List<String> {
        var prefix = 0
        val minLen = minOf(oldLines.size, newLines.size)
        while (prefix < minLen && oldLines[prefix] == newLines[prefix]) {
            prefix++
        }
        var suffix = 0
        while (suffix < (minLen - prefix) &&
            oldLines[oldLines.size - 1 - suffix] == newLines[newLines.size - 1 - suffix]
        ) {
            suffix++
        }

        val oldMid = oldLines.subList(prefix, oldLines.size - suffix)
        val newMid = newLines.subList(prefix, newLines.size - suffix)
        val out = mutableListOf<String>()

        if (oldMid.size <= maxLcsLines && newMid.size <= maxLcsLines) {
            val n = oldMid.size
            val m = newMid.size
            val dp = Array(n + 1) { IntArray(m + 1) }
            for (i in n - 1 downTo 0) {
                for (j in m - 1 downTo 0) {
                    dp[i][j] = if (oldMid[i] == newMid[j]) {
                        dp[i + 1][j + 1] + 1
                    } else {
                        maxOf(dp[i + 1][j], dp[i][j + 1])
                    }
                }
            }
            var i = 0
            var j = 0
            while (i < n && j < m) {
                if (oldMid[i] == newMid[j]) {
                    i++
                    j++
                } else if (dp[i + 1][j] >= dp[i][j + 1]) {
                    out.add("-${oldMid[i]}")
                    i++
                } else {
                    out.add("+${newMid[j]}")
                    j++
                }
            }
            while (i < n) out.add("-${oldMid[i++]}")
            while (j < m) out.add("+${newMid[j++]}")
        } else {
            for (line in oldMid) out.add("-$line")
            for (line in newMid) out.add("+$line")
        }
        return out
    }

    private fun collectRelativeFiles(root: File): Map<String, File> {
        if (!root.exists() || !root.isDirectory) return emptyMap()
        val result = linkedMapOf<String, File>()
        root.walkTopDown()
            .onEnter { dir ->
                dir == root || (!dir.name.startsWith(".staging_") && !dir.name.startsWith(".rollback_") && dir.name != "__MACOSX")
            }
            .filter { it.isFile && it.name != ".DS_Store" && !it.name.startsWith("._") }
            .forEach { file ->
                val rel = file.relativeTo(root).path.replace(File.separatorChar, '/')
                result[rel] = file
            }
        return result
    }

    private fun normalizeVersionToken(raw: String?): String {
        var v = raw?.trim().orEmpty()
        if ((v.startsWith("v") || v.startsWith("V")) && v.length > 1 && v[1].isDigit()) {
            v = v.substring(1)
        }
        return v.substringBefore('+').trim()
    }

    private fun splitPrerelease(version: String): Pair<String, String> {
        val dash = version.indexOf('-')
        return if (dash >= 0) {
            version.substring(0, dash) to version.substring(dash + 1)
        } else {
            version to ""
        }
    }

    private fun sha256Short(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex = StringBuilder(16)
        for (i in 0 until minOf(8, digest.size)) {
            val v = digest[i].toInt() and 0xFF
            hex.append("0123456789abcdef"[v ushr 4])
            hex.append("0123456789abcdef"[v and 0x0F])
        }
        return hex.toString()
    }
}
