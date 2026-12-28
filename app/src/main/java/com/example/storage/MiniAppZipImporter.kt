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
import java.util.zip.ZipInputStream

data class ZipImportResult(
    val success: Boolean,
    val appName: String = "",
    val installedDir: File? = null,
    val message: String
)

/**
 * Safely imports a single `.zip` or `.miniapp` archive into the configured MiniApps directory
 * using Android's built-in [ZipInputStream] (zero external dependencies).
 */
object MiniAppZipImporter {
    private const val TAG = "MiniAppZipImporter"
    private const val STREAM_BUFFER_BYTES = 32 * 1024
    private const val UTF8_BOM = "\uFEFF"
    private const val MAX_MANIFEST_BYTES = 256L * 1024L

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

    fun importFromUri(
        context: Context,
        uri: Uri,
        configuredRootDirPath: String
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
        val tempDir = File(context.cacheDir, "miniapp_zip_import_${System.nanoTime()}").apply {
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

            val extractedEntries = mutableListOf<String>()
            var entryCount = 0
            var totalBytes = 0L
            val buffer = ByteArray(STREAM_BUFFER_BYTES)

            inputStream.use { raw ->
                ZipInputStream(BufferedInputStream(raw)).use { zis ->
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        try {
                            val normalized = MiniAppZipImportRules.normalizeZipEntryPath(entry.name)
                            if (normalized == null) {
                                continue
                            }

                            entryCount++
                            if (entryCount > MiniAppZipImportRules.MAX_ENTRIES) {
                                return ZipImportResult(
                                    success = false,
                                    message = "Archive has too many files (max ${MiniAppZipImportRules.MAX_ENTRIES})."
                                )
                            }

                            val outFile = File(tempDir, normalized.trimEnd('/'))
                            if (!MiniAppZipImportRules.isSafeChildPath(tempDir, outFile)) {
                                Log.w(TAG, "Blocked unsafe ZIP entry path: ${entry.name}")
                                continue
                            }

                            if (entry.isDirectory || normalized.endsWith("/")) {
                                outFile.mkdirs()
                                extractedEntries.add(normalized)
                                continue
                            }

                            outFile.parentFile?.let { parent ->
                                if (!parent.exists()) parent.mkdirs()
                                if (!MiniAppZipImportRules.isSafeChildPath(tempDir, parent)) {
                                    Log.w(TAG, "Blocked unsafe ZIP parent path: ${entry.name}")
                                    continue
                                }
                            }

                            var entryBytes = 0L
                            FileOutputStream(outFile).use { fos ->
                                while (true) {
                                    val read = zis.read(buffer)
                                    if (read <= 0) break
                                    entryBytes += read
                                    totalBytes += read
                                    if (entryBytes > MiniAppZipImportRules.MAX_SINGLE_ENTRY_BYTES) {
                                        return ZipImportResult(
                                            success = false,
                                            message = "A file in this archive exceeds the 100 MB safety limit."
                                        )
                                    }
                                    if (totalBytes > MiniAppZipImportRules.MAX_TOTAL_EXTRACTED_BYTES) {
                                        return ZipImportResult(
                                            success = false,
                                            message = "Archive exceeds the 250 MB extracted size limit."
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
            }

            if (extractedEntries.isEmpty()) {
                return ZipImportResult(
                    success = false,
                    message = "Archive is empty or contains no valid files."
                )
            }

            val unwrapFolder = MiniAppZipImportRules.detectSingleTopLevelFolder(extractedEntries)
            if (!MiniAppZipImportRules.hasRootIndexHtml(extractedEntries, unwrapFolder)) {
                return ZipImportResult(
                    success = false,
                    message = "Import failed: archive must contain index.html at its root."
                )
            }

            val resolvedSourceDir = if (unwrapFolder != null) {
                File(tempDir, unwrapFolder).takeIf {
                    MiniAppZipImportRules.isSafeChildPath(tempDir, it) && it.isDirectory
                } ?: tempDir
            } else {
                tempDir
            }

            val manifestName = readManifestAppName(resolvedSourceDir)
            val displayAppName = manifestName?.takeIf { it.isNotBlank() }
                ?: unwrapFolder?.takeIf { it.isNotBlank() }
                ?: MiniAppZipImportRules.sanitizeFolderName(archiveName)

            val folderBaseName = MiniAppZipImportRules.sanitizeFolderName(
                manifestName?.takeIf { it.isNotBlank() }
                    ?: unwrapFolder?.takeIf { it.isNotBlank() }
                    ?: archiveName
            )
            val destDir = MiniAppZipImportRules.resolveUniqueDestinationDir(targetRoot, folderBaseName)

            val moved = moveDirectorySafely(resolvedSourceDir, destDir)
            if (!moved) {
                runCatching { destDir.deleteRecursively() }
                return ZipImportResult(
                    success = false,
                    message = "Could not save imported files to ${targetRoot.name}."
                )
            }

            return ZipImportResult(
                success = true,
                appName = displayAppName,
                installedDir = destDir,
                message = "Imported $displayAppName"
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
