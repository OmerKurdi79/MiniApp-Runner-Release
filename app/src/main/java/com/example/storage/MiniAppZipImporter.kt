package com.example.storage

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.example.scanner.DirectoryScanner
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

data class ZipImportResult(
    val success: Boolean,
    val appName: String = "",
    val installedDir: File? = null,
    val message: String,
    val updatedInPlace: Boolean = false
)

data class ArchiveExtractResult(
    val success: Boolean,
    val appRootDir: File? = null,
    val appName: String = "",
    val folderBaseName: String = "",
    val errorMessage: String = ""
)

data class ZipCollisionInfo(
    val uri: Uri,
    val archiveName: String,
    val appName: String,
    val existingDir: File
)

/**
 * Safely imports and updates `.zip` / `.miniapp` archives into the configured MiniApps directory
 * using Android's built-in [ZipInputStream] (zero external dependencies).
 */
object MiniAppZipImporter {
    private const val TAG = "MiniAppZipImporter"
    private const val STREAM_BUFFER_BYTES = 32 * 1024
    private const val UTF8_BOM = "\uFEFF"
    private const val MAX_MANIFEST_BYTES = 256L * 1024L
    const val STAGING_PREFIX = ".staging_"
    const val ROLLBACK_PREFIX = ".rollback_"

    fun resolveDisplayName(context: Context, uri: Uri): String {
        if (uri.scheme.equals("content", ignoreCase = true)) {
            try {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) {
                            val name = cursor.getString(idx)?.trim()
                            if (!name.isNullOrBlank()) return name
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not query display name for $uri", e)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty().ifBlank { "miniapp.zip" }
    }

    /**
     * Quickly checks whether importing [uri] would collide with an existing app folder of the same
     * sanitized name so the UI can offer "Update in-place" vs. "Import as new copy".
     */
    fun findCollisionForUri(
        context: Context,
        uri: Uri,
        configuredRootDirPath: String
    ): ZipCollisionInfo? {
        val targetRoot = DirectoryScanner.resolveEffectiveAppsDir(File(configuredRootDirPath))
        if (!targetRoot.exists() || !targetRoot.isDirectory) return null
        val archiveName = resolveDisplayName(context, uri)
        val tempDir = File(context.cacheDir, "miniapp_zip_probe_${System.nanoTime()}").apply { mkdirs() }
        return try {
            val stream = context.contentResolver.openInputStream(uri) ?: return null
            val extracted = stream.use { extractArchiveStreamToDir(it, tempDir, archiveName) }
            if (!extracted.success || extracted.folderBaseName.isBlank()) return null
            val existing = File(targetRoot, extracted.folderBaseName)
            if (existing.exists() && existing.isDirectory) {
                ZipCollisionInfo(
                    uri = uri,
                    archiveName = archiveName,
                    appName = extracted.appName.ifBlank { existing.name },
                    existingDir = existing
                )
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    fun importFromUri(
        context: Context,
        uri: Uri,
        configuredRootDirPath: String,
        replaceExistingDir: File? = null
    ): ZipImportResult {
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "content" && scheme != "file") {
            return ZipImportResult(
                success = false,
                message = "Unsupported file source. Pick a local .zip or .miniapp file."
            )
        }

        val targetRoot = DirectoryScanner.resolveEffectiveAppsDir(File(configuredRootDirPath))
        if (!targetRoot.exists() && !targetRoot.mkdirs()) {
            return ZipImportResult(
                success = false,
                message = "Cannot access MiniApps folder: ${targetRoot.absolutePath}"
            )
        }

        val archiveName = resolveDisplayName(context, uri)
        // Stage on the same filesystem when replacing in-place so renameTo swap stays atomic
        val stageParent = if (replaceExistingDir != null) {
            replaceExistingDir.parentFile ?: targetRoot
        } else {
            context.cacheDir
        }
        val tempDir = File(stageParent, "${STAGING_PREFIX}import_${System.nanoTime()}").apply {
            mkdirs()
        }

        try {
            val inputStream = try {
                context.contentResolver.openInputStream(uri)
            } catch (e: Exception) {
                Log.w(TAG, "Failed opening archive URI: $uri", e)
                null
            } ?: return ZipImportResult(
                success = false,
                message = "Could not open archive file."
            )

            val extracted = inputStream.use { extractArchiveStreamToDir(it, tempDir, archiveName) }
            if (!extracted.success || extracted.appRootDir == null) {
                return ZipImportResult(
                    success = false,
                    message = extracted.errorMessage.ifBlank { "Import failed." }
                )
            }

            if (replaceExistingDir != null && replaceExistingDir.exists() && replaceExistingDir.isDirectory) {
                val swapped = applyStagedUpdate(replaceExistingDir, extracted.appRootDir)
                return if (swapped) {
                    ZipImportResult(
                        success = true,
                        appName = extracted.appName,
                        installedDir = replaceExistingDir,
                        message = "Updated ${extracted.appName} (data preserved)",
                        updatedInPlace = true
                    )
                } else {
                    ZipImportResult(
                        success = false,
                        message = "Could not replace ${replaceExistingDir.name}. Previous version restored."
                    )
                }
            }

            val destDir = MiniAppZipImportRules.resolveUniqueDestinationDir(targetRoot, extracted.folderBaseName)
            val moved = moveDirectorySafely(extracted.appRootDir, destDir)
            if (!moved) {
                runCatching { destDir.deleteRecursively() }
                return ZipImportResult(
                    success = false,
                    message = "Could not save imported files to ${targetRoot.name}."
                )
            }

            return ZipImportResult(
                success = true,
                appName = extracted.appName,
                installedDir = destDir,
                message = "Imported ${extracted.appName}"
            )
        } catch (e: Exception) {
            Log.e(TAG, "ZIP import failed for $uri", e)
            return ZipImportResult(
                success = false,
                message = "Import failed: ${e.message ?: "Invalid ZIP archive"}"
            )
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    /**
     * Safely extracts a ZIP/MiniApp stream into [extractRootDir] applying all Zip Slip,
     * entry-count, size-limit, single top-level folder unwrap, and root `index.html` checks.
     */
    fun extractArchiveStreamToDir(
        inputStream: InputStream,
        extractRootDir: File,
        archiveNameHint: String = "miniapp.zip"
    ): ArchiveExtractResult {
        if (!extractRootDir.exists() && !extractRootDir.mkdirs()) {
            return ArchiveExtractResult(false, errorMessage = "Could not create staging directory.")
        }

        val extractedEntries = mutableListOf<String>()
        var entryCount = 0
        var totalBytes = 0L
        val buffer = ByteArray(STREAM_BUFFER_BYTES)

        return try {
            ZipInputStream(BufferedInputStream(inputStream)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    try {
                        val normalized = MiniAppZipImportRules.normalizeZipEntryPath(entry.name) ?: continue
                        entryCount++
                        if (entryCount > MiniAppZipImportRules.MAX_ENTRIES) {
                            return ArchiveExtractResult(
                                false,
                                errorMessage = "Archive has too many files (max ${MiniAppZipImportRules.MAX_ENTRIES})."
                            )
                        }

                        val outFile = File(extractRootDir, normalized.trimEnd('/'))
                        if (!MiniAppZipImportRules.isSafeChildPath(extractRootDir, outFile)) {
                            Log.w(TAG, "Blocked unsafe ZIP entry path: ${entry.name}")
                            continue
                        }

                        if (entry.isDirectory || normalized.endsWith("/")) {
                            outFile.mkdirs()
                            extractedEntries.add(normalized)
                            continue
                        }

                        outFile.parentFile?.let { parent ->
                            val isRootParent = runCatching {
                                parent.canonicalPath == extractRootDir.canonicalPath
                            }.getOrDefault(false)
                            if (!isRootParent && !MiniAppZipImportRules.isSafeChildPath(extractRootDir, parent)) {
                                Log.w(TAG, "Blocked unsafe ZIP parent path: ${entry.name}")
                                continue
                            }
                            if (!parent.exists()) parent.mkdirs()
                        }

                        var entryBytes = 0L
                        FileOutputStream(outFile).use { fos ->
                            while (true) {
                                val read = zis.read(buffer)
                                if (read <= 0) break
                                entryBytes += read
                                totalBytes += read
                                if (entryBytes > MiniAppZipImportRules.MAX_SINGLE_ENTRY_BYTES) {
                                    return ArchiveExtractResult(
                                        false,
                                        errorMessage = "A file in this archive exceeds the 100 MB safety limit."
                                    )
                                }
                                if (totalBytes > MiniAppZipImportRules.MAX_TOTAL_EXTRACTED_BYTES) {
                                    return ArchiveExtractResult(
                                        false,
                                        errorMessage = "Archive exceeds the 250 MB extracted size limit."
                                    )
                                }
                                fos.write(buffer, 0, read)
                            }
                        }
                        extractedEntries.add(normalized)
                    } finally {
                        runCatching { zis.closeEntry() }
                    }
                }
            }

            if (extractedEntries.isEmpty()) {
                return ArchiveExtractResult(false, errorMessage = "Archive is empty or contains no valid files.")
            }

            val unwrapFolder = MiniAppZipImportRules.detectSingleTopLevelFolder(extractedEntries)
            if (!MiniAppZipImportRules.hasRootIndexHtml(extractedEntries, unwrapFolder)) {
                return ArchiveExtractResult(
                    false,
                    errorMessage = "Archive must contain index.html at its root."
                )
            }

            val resolvedSourceDir = if (unwrapFolder != null) {
                File(extractRootDir, unwrapFolder).takeIf {
                    MiniAppZipImportRules.isSafeChildPath(extractRootDir, it) && it.isDirectory
                } ?: extractRootDir
            } else {
                extractRootDir
            }

            val manifestName = readManifestAppName(resolvedSourceDir)
            val displayAppName = manifestName?.takeIf { it.isNotBlank() }
                ?: unwrapFolder?.takeIf { it.isNotBlank() }
                ?: MiniAppZipImportRules.sanitizeFolderName(archiveNameHint)
            val folderBaseName = MiniAppZipImportRules.sanitizeFolderName(displayAppName)

            ArchiveExtractResult(
                success = true,
                appRootDir = resolvedSourceDir,
                appName = displayAppName,
                folderBaseName = folderBaseName
            )
        } catch (e: Exception) {
            ArchiveExtractResult(
                false,
                errorMessage = "Invalid archive: ${e.message ?: "Extraction failed"}"
            )
        }
    }

    /**
     * Atomically swaps [stagedAppRootDir] into the exact path of [targetAppDir] using a hidden
     * dot-prefixed `.rollback_<id>` folder in the same parent directory so `storageId`,
     * `localStorage`, `IndexedDB`, and permissions stay completely untouched.
     */
    fun applyStagedUpdate(targetAppDir: File, stagedAppRootDir: File): Boolean {
        val parent = targetAppDir.parentFile ?: return false
        if (!stagedAppRootDir.exists() || !stagedAppRootDir.isDirectory) return false
        if (!File(stagedAppRootDir, "index.html").isFile &&
            stagedAppRootDir.listFiles()?.none { it.name.equals("index.html", ignoreCase = true) } != false
        ) {
            return false
        }

        val rollbackDir = File(parent, "${ROLLBACK_PREFIX}${System.nanoTime()}")
        val hadExisting = targetAppDir.exists()
        if (hadExisting) {
            if (!targetAppDir.renameTo(rollbackDir)) {
                Log.w(TAG, "Failed moving existing app to rollback dir: ${rollbackDir.path}")
                return false
            }
        }

        val promoted = moveDirectorySafely(stagedAppRootDir, targetAppDir)
        if (!promoted || !targetAppDir.exists()) {
            Log.e(TAG, "Swap failed for ${targetAppDir.path}; rolling back")
            runCatching { targetAppDir.deleteRecursively() }
            if (hadExisting && rollbackDir.exists()) {
                rollbackDir.renameTo(targetAppDir)
            }
            return false
        }

        if (rollbackDir.exists()) {
            runCatching { rollbackDir.deleteRecursively() }
        }
        return true
    }

    /**
     * Removes stale hidden `.staging_*` and `.rollback_*` temp directories left behind by
     * interrupted imports or cancelled updates.
     */
    fun cleanupStaleTempDirs(configuredRootDirPath: String, maxAgeMs: Long = 6L * 3600_000L) {
        try {
            val appsDir = DirectoryScanner.resolveEffectiveAppsDir(File(configuredRootDirPath))
            if (!appsDir.exists() || !appsDir.isDirectory) return
            val cutoff = System.currentTimeMillis() - maxAgeMs
            appsDir.listFiles()?.forEach { child ->
                if (child.isDirectory &&
                    (child.name.startsWith(STAGING_PREFIX) || child.name.startsWith(ROLLBACK_PREFIX)) &&
                    child.lastModified() < cutoff
                ) {
                    runCatching { child.deleteRecursively() }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun readManifestAppName(appRoot: File): String? {
        val manifestFile = File(appRoot, "miniapp.json")
        if (!manifestFile.exists() || !manifestFile.isFile || manifestFile.length() > MAX_MANIFEST_BYTES) {
            return null
        }
        return try {
            val raw = manifestFile.readText(Charsets.UTF_8).removePrefix(UTF8_BOM)
            val json = JSONObject(raw)
            json.optString("name", "").trim().takeIf { it.isNotEmpty() }
                ?: json.optString("title", "").trim().takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            Log.w(TAG, "Ignoring unreadable miniapp.json while naming ZIP import", e)
            null
        }
    }

    private fun moveDirectorySafely(source: File, destination: File): Boolean {
        if (source.renameTo(destination)) return true
        return try {
            source.copyRecursively(destination, overwrite = false)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed moving imported directory to ${destination.absolutePath}", e)
            false
        }
    }
}
