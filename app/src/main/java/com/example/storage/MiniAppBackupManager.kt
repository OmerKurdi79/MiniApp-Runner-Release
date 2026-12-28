package com.example.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.util.Log
import com.example.bridge.NativeFileManagerBridge
import com.example.manifest.MiniAppManifestLoader
import com.example.model.MiniAppItem
import com.example.scanner.DirectoryScanner
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Exports and restores MiniApp data, app folders, and heavy Data/ folders.
 * Supports custom external backup directory, multi-select 3-layer backups,
 * smart change-detection, retention limits, and incremental Data_Mirror sync.
 */
object MiniAppBackupManager {
    private const val TAG = "MiniAppBackupManager"
    private const val FORMAT_VERSION = 2
    private const val MANIFEST_ENTRY = "backup_manifest.json"
    private const val PREFS_NAME = "miniapp_backup_prefs"
    private const val KEY_BACKUP_DIR = "backup_dir_path"
    private const val KEY_RETENTION_LIMIT = "retention_limit"
    private const val KEY_SCHEDULE_MODE = "schedule_mode"
    private const val KEY_CUSTOM_HOURS = "custom_hours"
    private const val KEY_LAST_AUTO_AT = "last_auto_backup_at"
    private const val KEY_LAST_FINGERPRINT = "last_auto_fingerprint"
    private const val CONFIG_FILE_NAME = "backup_config.json"
    private const val DATA_MIRROR_DIR = "Data_Mirror"
    private const val STREAM_BUFFER_BYTES = 64 * 1024
    const val SHARE_EXPORT_DIR_NAME = "miniapp_exports"
    private const val STALE_EXPORT_MAX_AGE_MS = 60L * 60L * 1000L
    private const val MAX_CACHED_EXPORTS = 5
    const val MINIAPP_SHARE_MIME_TYPE = "application/zip"

    data class SharePackageResult(
        val success: Boolean,
        val message: String,
        val outputFile: File? = null,
        val shareIntent: Intent? = null
    )

    data class ExportPreview(
        val item: MiniAppItem,
        val targetExists: Boolean,
        val isSingleFile: Boolean,
        val files: List<ExportFileCandidate>,
        val groups: List<ExportGroupRow>,
        val errorMessage: String? = null
    ) {
        val defaultSelectedPaths: Set<String>
            get() = files.filter { it.defaultSelected }.map { it.relativePath }.toSet()

        val skippedSensitiveCount: Int
            get() = files.count { !it.defaultSelected && it.isSensitive }
    }

    private val SLUG_INVALID_REGEX = Regex("[^a-z0-9_-]")
    private val MULTI_UNDERSCORE_REGEX = Regex("_+")
    private val TIMESTAMP_FORMATTER = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    }

    const val QUICK_BACKUP_DIR_NAME = "MiniApps-Backups"

    enum class ScheduleMode(val label: String, val defaultHours: Long) {
        OFF("Off", 0L),
        DAILY("Daily", 24L),
        WEEKLY("Weekly", 24L * 7L),
        MONTHLY("Monthly", 24L * 30L),
        CUSTOM("Custom", 48L);

        companion object {
            fun fromString(raw: String?): ScheduleMode {
                return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: OFF
            }
        }
    }

    data class AutoBackupConfig(
        val mode: ScheduleMode = ScheduleMode.OFF,
        val customHours: Int = 24,
        val retentionLimit: Int = 7,
        val lastAutoBackupAt: Long = 0L
    )

    data class BackupSnapshotInfo(
        val file: File,
        val name: String,
        val sizeBytes: Long,
        val lastModified: Long
    )

    val DEFAULT_BACKUP_DIR: File
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), QUICK_BACKUP_DIR_NAME)

    fun getBackupDir(context: Context): File {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_BACKUP_DIR, null)?.trim()
        val dir = if (!saved.isNullOrBlank()) File(saved) else DEFAULT_BACKUP_DIR
        return dir
    }

    fun setBackupDir(context: Context, newPath: String, moveExisting: Boolean = true): Pair<Boolean, String> {
        val clean = newPath.trim()
        if (clean.isBlank()) return Pair(false, "Backup path cannot be empty")
        val newDir = File(clean)
        val oldDir = getBackupDir(context)
        if (oldDir.absolutePath == newDir.absolutePath) {
            return Pair(true, "Backup folder is already set to ${newDir.absolutePath}")
        }
        return try {
            if (!newDir.exists() && !newDir.mkdirs()) {
                return Pair(false, "Cannot create backup folder: ${newDir.absolutePath}")
            }
            var movedCount = 0
            if (moveExisting && oldDir.exists() && oldDir.isDirectory) {
                val entries = oldDir.listFiles() ?: emptyArray()
                for (entry in entries) {
                    if (entry.name.endsWith(".zip", ignoreCase = true) ||
                        entry.name == CONFIG_FILE_NAME ||
                        entry.name == DATA_MIRROR_DIR
                    ) {
                        val dest = File(newDir, entry.name)
                        if (moveFileOrDirectory(entry, dest)) movedCount++
                    }
                }
            }
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_BACKUP_DIR, newDir.absolutePath)
                .apply()
            val msg = if (movedCount > 0) {
                "Backup folder updated & moved $movedCount items to ${newDir.name}"
            } else {
                "Backup folder updated to ${newDir.absolutePath}"
            }
            Pair(true, msg)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to update backup folder", e)
            Pair(false, "Failed to move backups: ${e.message}")
        }
    }

    private fun moveFileOrDirectory(src: File, dest: File): Boolean {
        return try {
            if (src.renameTo(dest)) return true
            if (src.isDirectory) {
                src.copyRecursively(dest, overwrite = true)
                src.deleteRecursively()
            } else {
                src.copyTo(dest, overwrite = true)
                src.delete()
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Could not move ${src.absolutePath} -> ${dest.absolutePath}", e)
            false
        }
    }

    fun getAutoBackupConfig(context: Context): AutoBackupConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val mode = ScheduleMode.fromString(prefs.getString(KEY_SCHEDULE_MODE, ScheduleMode.OFF.name))
        val customHours = prefs.getInt(KEY_CUSTOM_HOURS, 24).coerceIn(1, 24 * 90)
        val retention = prefs.getInt(KEY_RETENTION_LIMIT, 7).coerceIn(1, 50)
        val lastAt = prefs.getLong(KEY_LAST_AUTO_AT, 0L)
        return AutoBackupConfig(mode, customHours, retention, lastAt)
    }

    fun saveAutoBackupConfig(
        context: Context,
        mode: ScheduleMode,
        customHours: Int,
        retentionLimit: Int
    ) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SCHEDULE_MODE, mode.name)
            .putInt(KEY_CUSTOM_HOURS, customHours.coerceIn(1, 24 * 90))
            .putInt(KEY_RETENTION_LIMIT, retentionLimit.coerceIn(1, 50))
            .apply()
        persistConfigToBackupDir(context)
    }

    private fun persistConfigToBackupDir(context: Context) {
        try {
            val dir = getBackupDir(context)
            if (!dir.exists()) dir.mkdirs()
            val cfg = getAutoBackupConfig(context)
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val json = JSONObject().apply {
                put("scheduleMode", cfg.mode.name)
                put("customHours", cfg.customHours)
                put("retentionLimit", cfg.retentionLimit)
                put("lastAutoBackupAt", cfg.lastAutoBackupAt)
                put("lastFingerprint", prefs.getString(KEY_LAST_FINGERPRINT, "") ?: "")
                put("updatedAt", System.currentTimeMillis())
            }
            File(dir, CONFIG_FILE_NAME).writeText(json.toString(2))
        } catch (_: Exception) {}
    }

    fun listBackupSnapshots(context: Context): List<BackupSnapshotInfo> {
        val dir = getBackupDir(context)
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        return (dir.listFiles() ?: emptyArray())
            .asSequence()
            .filter { it.isFile && it.name.endsWith(".zip", ignoreCase = true) }
            .map { BackupSnapshotInfo(it, it.name, it.length(), it.lastModified()) }
            .sortedByDescending { it.lastModified }
            .toList()
    }

    fun deleteBackupSnapshot(file: File): Boolean {
        return try {
            file.exists() && file.delete()
        } catch (_: Exception) {
            false
        }
    }

    private fun timestamp(): String {
        return TIMESTAMP_FORMATTER.get()!!.format(Date())
    }

    private fun safeFilenameSlug(raw: String): String {
        return raw.lowercase(Locale.US)
            .replace(SLUG_INVALID_REGEX, "_")
            .replace(MULTI_UNDERSCORE_REGEX, "_")
            .trim('_')
            .take(36)
            .ifBlank { "miniapp" }
    }

    fun suggestSingleAppBackupFilename(item: MiniAppItem, includeAppFiles: Boolean): String {
        val kind = if (includeAppFiles) "full" else "data"
        return "${safeFilenameSlug(item.title)}_${kind}_${timestamp()}.zip"
    }

    fun suggestAllAppsBackupFilename(includeAppFiles: Boolean): String {
        val kind = if (includeAppFiles) "full_all" else "data_all"
        return "miniapps_${kind}_${timestamp()}.zip"
    }

    fun quickSaveSingleAppBackup(
        context: Context,
        item: MiniAppItem,
        rootDirPath: String,
        includeAppFiles: Boolean
    ): BackupResult {
        return try {
            val backupDir = getBackupDir(context)
            if (!backupDir.exists()) backupDir.mkdirs()
            val outFile = File(backupDir, suggestSingleAppBackupFilename(item, includeAppFiles))
            FileOutputStream(outFile).use { fos ->
                val res = exportSingleAppBackup(context, item, rootDirPath, includeAppFiles, fos)
                if (res.success) {
                    pruneOldSnapshots(backupDir, getAutoBackupConfig(context).retentionLimit)
                    res.copy(
                        savedFilePath = outFile.absolutePath,
                        bytesWritten = outFile.length(),
                        message = "Saved backup to ${backupDir.name}/${outFile.name}"
                    )
                } else {
                    outFile.delete()
                    res
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Quick backup failed for ${item.title}", e)
            BackupResult(false, "Backup failed: ${e.message}")
        }
    }

    /**
     * Computes a fast change fingerprint across selected apps' files and saved localStorage.
     */
    fun computeAppsFingerprint(
        context: Context,
        apps: List<MiniAppItem>,
        rootDirPath: String
    ): String {
        var fileCount = 0L
        var totalBytes = 0L
        var maxMod = 0L
        val effectiveAppsRoot = DirectoryScanner.resolveEffectiveAppsDir(File(rootDirPath)).absolutePath
        for (item in apps) {
            val sid = item.storageId.ifBlank {
                MiniAppStorageManager.resolveIdentity(context, item.path, item.title, effectiveAppsRoot).storageId
            }
            val lsFile = MiniAppStorageManager.getLocalStorageFile(context, sid)
            if (lsFile.exists()) {
                fileCount++
                totalBytes += lsFile.length()
                if (lsFile.lastModified() > maxMod) maxMod = lsFile.lastModified()
            }
            val target = MiniAppStorageManager.resolveDeletableTarget(item, effectiveAppsRoot)
            if (target != null && target.exists()) {
                target.walkTopDown()
                    .onEnter { sub -> sub == target || !MiniAppStorageManager.isTransientRuntimeDirectory(sub) }
                    .forEach { f ->
                        if (f.isFile && !MiniAppStorageManager.isTransientRuntimeFile(f)) {
                            fileCount++
                            totalBytes += f.length()
                            if (f.lastModified() > maxMod) maxMod = f.lastModified()
                        }
                    }
            }
        }
        return "${apps.size}:$fileCount:$totalBytes:$maxMod"
    }

    /**
     * Flexible 3-layer backup (State, App Files, Heavy Data) for selected MiniApps into the configured Backup Folder.
     */
    fun exportSelectedBackupToDir(
        context: Context,
        apps: List<MiniAppItem>,
        rootDirPath: String,
        includeState: Boolean,
        includeAppFiles: Boolean,
        includeHeavyData: Boolean,
        skipIfUnchanged: Boolean = false,
        filenamePrefix: String = "miniapps"
    ): BackupResult {
        if (apps.isEmpty()) return BackupResult(false, "No MiniApps selected for backup")
        if (!includeState && !includeAppFiles && !includeHeavyData) {
            return BackupResult(false, "Select at least one layer (State, App Files, or Heavy Data)")
        }
        return try {
            val backupDir = getBackupDir(context)
            if (!backupDir.exists()) backupDir.mkdirs()

            val fingerprint = computeAppsFingerprint(context, apps, rootDirPath)
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (skipIfUnchanged) {
                val lastFp = prefs.getString(KEY_LAST_FINGERPRINT, null)
                if (lastFp == fingerprint && listBackupSnapshots(context).isNotEmpty()) {
                    prefs.edit().putLong(KEY_LAST_AUTO_AT, System.currentTimeMillis()).apply()
                    return BackupResult(true, "No changes detected — skipped duplicate backup", appsBackedUp = 0)
                }
            }

            val tag = buildString {
                if (includeState) append("s")
                if (includeAppFiles) append("a")
                if (includeHeavyData) append("d")
            }
            val outFile = File(backupDir, "${filenamePrefix}_${tag}_${timestamp()}.zip")
            try {
            val effectiveAppsRoot = DirectoryScanner.resolveEffectiveAppsDir(File(rootDirPath)).absolutePath
            val dataRoot = DirectoryScanner.resolveDataRootDir(File(rootDirPath))

            val appsManifestArray = JSONArray()
            val copyBuffer = ByteArray(STREAM_BUFFER_BYTES)
            ZipOutputStream(BufferedOutputStream(FileOutputStream(outFile), STREAM_BUFFER_BYTES)).use { zos ->
                for (item in apps) {
                    val storageId = item.storageId.ifBlank {
                        MiniAppStorageManager.resolveIdentity(context, item.path, item.title, effectiveAppsRoot).storageId
                    }
                    val target = MiniAppStorageManager.resolveDeletableTarget(item, effectiveAppsRoot)
                    val folderName = if (item.isFolderApp) (target?.name ?: item.folderName) else item.folderName
                    val usage = MiniAppStorageManager.getUsageForApp(context, item, storageId)

                    appsManifestArray.put(
                        JSONObject().apply {
                            put("appTitle", item.title)
                            put("folderName", folderName)
                            put("entryFileName", File(item.id).name)
                            put("storageId", storageId)
                            put("isFolderApp", item.isFolderApp)
                            put("localStorageKeyCount", usage.localStorageKeyCount)
                            put("localStorageBytes", usage.localStorageBytes)
                        }
                    )

                    if (includeState) {
                        val lsJson = MiniAppStorageManager.loadLocalStorageJson(context, storageId)
                        writeStringEntry(zos, "apps/$storageId/storage/local_storage.json", lsJson)
                        val metaFile = MiniAppStorageManager.getMetaFile(context, storageId)
                        if (metaFile.exists() && metaFile.canRead()) {
                            writeBytesEntry(zos, "apps/$storageId/storage/meta.json", metaFile.readBytes())
                        }
                    }

                    if (includeAppFiles && target != null && target.exists()) {
                        if (target.isDirectory) {
                            addDirectoryToZip(zos, target, "apps/$storageId/app_files/${target.name}", copyBuffer)
                        } else if (target.isFile) {
                            addFileToZip(zos, target, "apps/$storageId/app_files/${target.name}", copyBuffer)
                        }
                    }

                    if (includeHeavyData && item.isFolderApp && folderName.isNotBlank()) {
                        val appDataDir = File(dataRoot, folderName)
                        if (appDataDir.exists() && appDataDir.isDirectory) {
                            addDirectoryToZip(zos, appDataDir, "heavy_data/$folderName", copyBuffer)
                        }
                    }
                }

                val manifest = JSONObject().apply {
                    put("formatVersion", FORMAT_VERSION)
                    put("type", "all_apps")
                    put("createdAt", System.currentTimeMillis())
                    put("includesState", includeState)
                    put("includesAppFiles", includeAppFiles)
                    put("includesHeavyData", includeHeavyData)
                    put("appCount", apps.size)
                    put("apps", appsManifestArray)
                }
                writeStringEntry(zos, MANIFEST_ENTRY, manifest.toString(2))
            }
            } catch (zipErr: Exception) {
                runCatching { outFile.delete() }
                throw zipErr
            }

            prefs.edit()
                .putString(KEY_LAST_FINGERPRINT, fingerprint)
                .apply {
                    if (filenamePrefix == "auto") putLong(KEY_LAST_AUTO_AT, System.currentTimeMillis())
                }
                .apply()
            persistConfigToBackupDir(context)
            pruneOldSnapshots(backupDir, getAutoBackupConfig(context).retentionLimit)

            BackupResult(
                success = true,
                message = "Saved ${apps.size} apps to ${backupDir.name}/${outFile.name}",
                savedFilePath = outFile.absolutePath,
                bytesWritten = outFile.length(),
                appsBackedUp = apps.size
            )
        } catch (e: Exception) {
            Log.e(TAG, "exportSelectedBackupToDir failed", e)
            BackupResult(false, "Backup failed: ${e.message}")
        }
    }

    /**
     * Incremental mirror sync of MiniApps/Data/ -> <BackupDir>/Data_Mirror/
     * Copies only new or modified files without re-zipping gigabytes of media.
     */
    fun syncHeavyDataMirror(
        context: Context,
        rootDirPath: String,
        folderNames: List<String> = emptyList()
    ): BackupResult {
        return try {
            val dataRoot = DirectoryScanner.resolveDataRootDir(File(rootDirPath))
            if (!dataRoot.exists() || !dataRoot.isDirectory) {
                return BackupResult(false, "No Data/ folder found to sync")
            }
            val mirrorRoot = File(getBackupDir(context), DATA_MIRROR_DIR).also { if (!it.exists()) it.mkdirs() }
            val dirsToSync = if (folderNames.isNotEmpty()) {
                folderNames.map { File(dataRoot, it) }.filter { it.exists() && it.isDirectory }
            } else {
                (dataRoot.listFiles() ?: emptyArray()).filter { it.isDirectory && !it.name.startsWith(".") }
            }

            var copiedCount = 0
            var copiedBytes = 0L
            for (srcDir in dirsToSync) {
                val destDir = File(mirrorRoot, srcDir.name)
                val baseCanonical = srcDir.canonicalPath.trimEnd(File.separatorChar) + File.separator
                srcDir.walkTopDown().forEach { f ->
                    if (f.isFile && f.canRead()) {
                        val rel = f.canonicalPath.removePrefix(baseCanonical)
                        val destFile = File(destDir, rel)
                        if (!destFile.exists() ||
                            destFile.length() != f.length() ||
                            destFile.lastModified() < f.lastModified()
                        ) {
                            destFile.parentFile?.mkdirs()
                            f.copyTo(destFile, overwrite = true)
                            destFile.setLastModified(f.lastModified())
                            copiedCount++
                            copiedBytes += f.length()
                        }
                    }
                }
            }
            val msg = if (copiedCount == 0) {
                "Data_Mirror is already up to date"
            } else {
                "Synced $copiedCount changed files to Data_Mirror/"
            }
            BackupResult(true, msg, mirrorRoot.absolutePath, copiedBytes, dirsToSync.size)
        } catch (e: Exception) {
            Log.e(TAG, "syncHeavyDataMirror failed", e)
            BackupResult(false, "Data mirror sync failed: ${e.message}")
        }
    }

    fun restoreHeavyDataMirror(context: Context, rootDirPath: String): RestoreResult {
        return try {
            val mirrorRoot = File(getBackupDir(context), DATA_MIRROR_DIR)
            if (!mirrorRoot.exists() || !mirrorRoot.isDirectory) {
                return RestoreResult(false, "No Data_Mirror/ found in backup folder")
            }
            val dataRoot = DirectoryScanner.resolveDataRootDir(File(rootDirPath)).also { if (!it.exists()) it.mkdirs() }
            var restoredFiles = 0
            val baseCanonical = mirrorRoot.canonicalPath.trimEnd(File.separatorChar) + File.separator
            mirrorRoot.walkTopDown().forEach { f ->
                if (f.isFile && f.canRead()) {
                    val rel = f.canonicalPath.removePrefix(baseCanonical)
                    val destFile = File(dataRoot, rel)
                    if (!destFile.exists() ||
                        destFile.length() != f.length() ||
                        destFile.lastModified() < f.lastModified()
                    ) {
                        destFile.parentFile?.mkdirs()
                        f.copyTo(destFile, overwrite = true)
                        destFile.setLastModified(f.lastModified())
                        restoredFiles++
                    }
                }
            }
            RestoreResult(true, "Restored $restoredFiles files from Data_Mirror/", filesRestored = restoredFiles)
        } catch (e: Exception) {
            Log.e(TAG, "restoreHeavyDataMirror failed", e)
            RestoreResult(false, "Data mirror restore failed: ${e.message}")
        }
    }

    private fun pruneOldSnapshots(backupDir: File, keepCount: Int) {
        val zips = (backupDir.listFiles() ?: return)
            .asSequence()
            .filter { it.isFile && it.name.endsWith(".zip", ignoreCase = true) }
            .map { it to it.lastModified() }
            .sortedByDescending { it.second }
            .toList()
        if (zips.size > keepCount) {
            zips.drop(keepCount).forEach { (file, _) -> file.delete() }
        }
    }

    fun exportSingleAppBackupToUri(
        context: Context,
        item: MiniAppItem,
        rootDirPath: String,
        includeAppFiles: Boolean,
        destUri: Uri
    ): BackupResult {
        return try {
            val os = context.contentResolver.openOutputStream(destUri)
                ?: return BackupResult(false, "Could not open destination file for writing")
            os.use { stream ->
                exportSingleAppBackup(context, item, rootDirPath, includeAppFiles, stream)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Export single app backup to URI failed", e)
            BackupResult(false, "Backup failed: ${e.message}")
        }
    }

    fun cleanupStaleShareExports(
        cacheDir: File,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = STALE_EXPORT_MAX_AGE_MS,
        maxKeep: Int = MAX_CACHED_EXPORTS
    ) {
        try {
            val exportDir = File(cacheDir, SHARE_EXPORT_DIR_NAME)
            if (!exportDir.exists() || !exportDir.isDirectory) return
            val files = exportDir.listFiles()?.filter { it.isFile }.orEmpty()
            val remaining = mutableListOf<File>()
            for (file in files) {
                if (nowMs - file.lastModified() > maxAgeMs) {
                    file.delete()
                } else {
                    remaining.add(file)
                }
            }
            if (remaining.size > maxKeep) {
                remaining.sortedByDescending { it.lastModified() }
                    .drop(maxKeep)
                    .forEach { it.delete() }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Skipping stale .miniapp export cleanup: ${e.message}")
        }
    }

    /**
     * Scans a MiniApp's files and builds the preview list using safe allowlist defaults
     * plus optional `exportInclude` / `exportExclude` patterns from `miniapp.json`.
     */
    fun buildShareExportPreview(
        context: Context,
        item: MiniAppItem,
        rootDirPath: String
    ): ExportPreview {
        return try {
            val effectiveAppsRoot = DirectoryScanner.resolveEffectiveAppsDir(File(rootDirPath)).absolutePath
            val target = MiniAppStorageManager.resolveDeletableTarget(item, effectiveAppsRoot)
            if (target == null || !target.exists()) {
                return ExportPreview(
                    item = item,
                    targetExists = false,
                    isSingleFile = !item.isFolderApp,
                    files = emptyList(),
                    groups = emptyList(),
                    errorMessage = "App files not found on storage"
                )
            }

            if (target.isFile) {
                val single = ExportFileCandidate(
                    relativePath = "index.html",
                    fileName = "index.html",
                    sizeBytes = target.length(),
                    defaultSelected = true,
                    isSensitive = false,
                    warningReason = null
                )
                return ExportPreview(
                    item = item,
                    targetExists = true,
                    isSingleFile = true,
                    files = listOf(single),
                    groups = MiniAppExportRules.buildGroupRows(listOf(single))
                )
            }

            val manifest = MiniAppManifestLoader.parseOptionalManifestForApp(context, item.path)
            val includePatterns = manifest?.exportInclude.orEmpty()
            val excludePatterns = manifest?.exportExclude.orEmpty()
            val baseCanonical = target.canonicalPath.trimEnd(File.separatorChar) + File.separator
            val candidates = mutableListOf<ExportFileCandidate>()

            target.walkTopDown()
                .onEnter { subDir ->
                    if (subDir == target) true
                    else {
                        val name = subDir.name
                        name != ".git" && name != "__pycache__"
                    }
                }
                .forEach { f ->
                    if (f.isFile && f.canRead() && MiniAppZipImportRules.isSafeChildPath(target, f)) {
                        val rel = f.canonicalPath.removePrefix(baseCanonical).replace(File.separatorChar, '/')
                        if (rel.isNotBlank()) {
                            candidates.add(
                                MiniAppExportRules.evaluateFile(
                                    relativePath = rel,
                                    sizeBytes = f.length(),
                                    exportInclude = includePatterns,
                                    exportExclude = excludePatterns
                                )
                            )
                        }
                    }
                }

            val sortedFiles = candidates.sortedBy { it.relativePath.lowercase(Locale.US) }
            ExportPreview(
                item = item,
                targetExists = true,
                isSingleFile = false,
                files = sortedFiles,
                groups = MiniAppExportRules.buildGroupRows(sortedFiles)
            )
        } catch (e: Exception) {
            Log.e(TAG, "buildShareExportPreview failed", e)
            ExportPreview(
                item = item,
                targetExists = false,
                isSingleFile = !item.isFolderApp,
                files = emptyList(),
                groups = emptyList(),
                errorMessage = "Could not inspect app files: ${e.message}"
            )
        }
    }

    /**
     * Packages a MiniApp as a shareable `.miniapp` archive in app cache and prepares a
     * FileProvider `ACTION_SEND` chooser Intent.
     * Safety default: [includeUserData] is false so localStorage/cookies/tokens/meta are excluded,
     * and when [selectedRelativePaths] is null only safe allowlisted files are packaged.
     */
    fun exportMiniAppSharePackage(
        context: Context,
        item: MiniAppItem,
        rootDirPath: String,
        includeUserData: Boolean = false,
        selectedRelativePaths: Set<String>? = null
    ): SharePackageResult {
        return try {
            val effectiveSelection: Set<String>? = if (!includeUserData) {
                val chosen = selectedRelativePaths
                    ?.map { MiniAppExportRules.normalizeRelativePath(it) }
                    ?.filter { it.isNotBlank() }
                    ?.toSet()
                    ?: buildShareExportPreview(context, item, rootDirPath).let { preview ->
                        if (!preview.targetExists) {
                            return SharePackageResult(
                                success = false,
                                message = preview.errorMessage ?: "App files not found on storage"
                            )
                        }
                        preview.defaultSelectedPaths
                    }
                if (chosen.isEmpty()) {
                    return SharePackageResult(
                        success = false,
                        message = "Select at least one file to export"
                    )
                }
                chosen
            } else {
                selectedRelativePaths
            }

            cleanupStaleShareExports(context.cacheDir)
            val exportDir = File(context.cacheDir, SHARE_EXPORT_DIR_NAME).apply { mkdirs() }
            val safeBaseName = MiniAppZipImportRules.sanitizeFolderName(item.title)
                .replace(' ', '_')
                .ifBlank { "miniapp" }
            val outFile = File(exportDir, "$safeBaseName.miniapp")
            if (outFile.exists()) {
                outFile.delete()
            }

            val packResult = FileOutputStream(outFile).use { fos ->
                exportSingleAppBackup(
                    context = context,
                    item = item,
                    rootDirPath = rootDirPath,
                    includeAppFiles = true,
                    outputStream = fos,
                    includeUserData = includeUserData,
                    shareablePackageLayout = !includeUserData,
                    selectedRelativePaths = effectiveSelection
                )
            }
            if (!packResult.success || !outFile.exists() || outFile.length() == 0L) {
                outFile.delete()
                return SharePackageResult(
                    success = false,
                    message = packResult.message.ifBlank { "Could not create .miniapp package" }
                )
            }

            val shareIntent = NativeFileManagerBridge.buildShareFileIntent(
                context = context,
                fileOrUriPath = outFile.absolutePath,
                mimeTypeOverride = MINIAPP_SHARE_MIME_TYPE,
                chooserTitle = "Share ${outFile.name}",
                fileResolver = { File(it) }
            ) ?: run {
                outFile.delete()
                return SharePackageResult(
                    success = false,
                    message = "Could not prepare share link for ${outFile.name}"
                )
            }

            SharePackageResult(
                success = true,
                message = "Ready to share ${outFile.name}",
                outputFile = outFile,
                shareIntent = shareIntent
            )
        } catch (e: Exception) {
            Log.e(TAG, "exportMiniAppSharePackage failed", e)
            SharePackageResult(false, "Export failed: ${e.message}")
        }
    }

    fun exportSingleAppBackup(
        context: Context,
        item: MiniAppItem,
        rootDirPath: String,
        includeAppFiles: Boolean,
        outputStream: OutputStream,
        includeUserData: Boolean = true,
        shareablePackageLayout: Boolean = false,
        selectedRelativePaths: Set<String>? = null
    ): BackupResult {
        return try {
            val effectiveAppsRoot = DirectoryScanner.resolveEffectiveAppsDir(File(rootDirPath)).absolutePath
            val targetFolderOrFile = MiniAppStorageManager.resolveDeletableTarget(item, effectiveAppsRoot)

            if (shareablePackageLayout && (targetFolderOrFile == null || !targetFolderOrFile.exists())) {
                return BackupResult(false, "App files not found on storage")
            }

            val normalizedAllowlist = selectedRelativePaths
                ?.map { MiniAppExportRules.normalizeRelativePath(it) }
                ?.filter { it.isNotBlank() }
                ?.toSet()

            var exportedFileCount = 0
            val copyBuffer = ByteArray(STREAM_BUFFER_BYTES)
            ZipOutputStream(BufferedOutputStream(outputStream, STREAM_BUFFER_BYTES)).use { zos ->
                if (includeUserData) {
                    val storageId = item.storageId.ifBlank {
                        MiniAppStorageManager.resolveIdentity(context, item.path, item.title, rootDirPath).storageId
                    }
                    val lsJson = MiniAppStorageManager.loadLocalStorageJson(context, storageId)
                    val usage = MiniAppStorageManager.getUsageForApp(context, item, storageId)
                    val manifest = JSONObject().apply {
                        put("formatVersion", FORMAT_VERSION)
                        put("type", "single_app")
                        put("createdAt", System.currentTimeMillis())
                        put("appTitle", item.title)
                        put("folderName", if (item.isFolderApp) (targetFolderOrFile?.name ?: item.folderName) else item.folderName)
                        put("entryFileName", File(item.id).name)
                        put("storageId", storageId)
                        put("isFolderApp", item.isFolderApp)
                        put("includesAppFiles", includeAppFiles)
                        put("localStorageKeyCount", usage.localStorageKeyCount)
                        put("localStorageBytes", usage.localStorageBytes)
                    }
                    writeStringEntry(zos, MANIFEST_ENTRY, manifest.toString(2))
                    writeStringEntry(zos, "storage/local_storage.json", lsJson)

                    val metaFile = MiniAppStorageManager.getMetaFile(context, storageId)
                    if (metaFile.exists() && metaFile.canRead()) {
                        writeBytesEntry(zos, "storage/meta.json", metaFile.readBytes())
                    }
                }

                if (includeAppFiles && targetFolderOrFile != null && targetFolderOrFile.exists()) {
                    if (shareablePackageLayout) {
                        val safeFolder = MiniAppZipImportRules.sanitizeFolderName(
                            if (targetFolderOrFile.isDirectory) targetFolderOrFile.name else item.title
                        )
                        if (targetFolderOrFile.isDirectory) {
                            exportedFileCount = addFilteredDirectoryToZip(
                                zos = zos,
                                dir = targetFolderOrFile,
                                basePath = safeFolder,
                                buffer = copyBuffer,
                                allowedRelativePaths = normalizedAllowlist
                            )
                        } else if (targetFolderOrFile.isFile) {
                            if (normalizedAllowlist == null || "index.html" in normalizedAllowlist) {
                                addFileToZip(zos, targetFolderOrFile, "$safeFolder/index.html", copyBuffer)
                                exportedFileCount = 1
                            }
                        }
                    } else {
                        if (targetFolderOrFile.isDirectory) {
                            addDirectoryToZip(zos, targetFolderOrFile, "app_files/${targetFolderOrFile.name}", copyBuffer)
                        } else if (targetFolderOrFile.isFile) {
                            addFileToZip(zos, targetFolderOrFile, "app_files/${targetFolderOrFile.name}", copyBuffer)
                        }
                    }
                }
            }

            if (shareablePackageLayout && exportedFileCount == 0) {
                return BackupResult(false, "No selected files found to export")
            }

            val label = when {
                shareablePackageLayout -> "$exportedFileCount app file${if (exportedFileCount == 1) "" else "s"}"
                includeAppFiles && includeUserData -> "app + data"
                includeAppFiles -> "app files"
                else -> "saved data"
            }
            BackupResult(
                success = true,
                message = "Backed up '${item.title}' ($label)",
                appsBackedUp = 1
            )
        } catch (e: Exception) {
            Log.e(TAG, "exportSingleAppBackup failed", e)
            BackupResult(false, "Backup error: ${e.message}")
        }
    }

    fun exportAllAppsBackupToUri(
        context: Context,
        apps: List<MiniAppItem>,
        rootDirPath: String,
        includeAppFiles: Boolean,
        destUri: Uri,
        includeState: Boolean = true,
        includeHeavyData: Boolean = false
    ): BackupResult {
        return try {
            val os = context.contentResolver.openOutputStream(destUri)
                ?: return BackupResult(false, "Could not open destination file for writing")
            os.use { stream ->
                exportAllAppsBackup(
                    context = context,
                    apps = apps,
                    rootDirPath = rootDirPath,
                    includeAppFiles = includeAppFiles,
                    outputStream = stream,
                    includeState = includeState,
                    includeHeavyData = includeHeavyData
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "exportAllAppsBackupToUri failed", e)
            BackupResult(false, "Full backup failed: ${e.message}")
        }
    }

    fun exportAllAppsBackup(
        context: Context,
        apps: List<MiniAppItem>,
        rootDirPath: String,
        includeAppFiles: Boolean,
        outputStream: OutputStream,
        includeState: Boolean = true,
        includeHeavyData: Boolean = false
    ): BackupResult {
        return try {
            val appsManifestArray = JSONArray()
            val effectiveAppsRoot = DirectoryScanner.resolveEffectiveAppsDir(File(rootDirPath)).absolutePath
            val dataRoot = DirectoryScanner.resolveDataRootDir(File(rootDirPath))
            val copyBuffer = ByteArray(STREAM_BUFFER_BYTES)
            ZipOutputStream(BufferedOutputStream(outputStream, STREAM_BUFFER_BYTES)).use { zos ->
                for (item in apps) {
                    val storageId = item.storageId.ifBlank {
                        MiniAppStorageManager.resolveIdentity(context, item.path, item.title, effectiveAppsRoot).storageId
                    }
                    val target = MiniAppStorageManager.resolveDeletableTarget(item, effectiveAppsRoot)
                    val folderName = if (item.isFolderApp) (target?.name ?: item.folderName) else item.folderName
                    val usage = MiniAppStorageManager.getUsageForApp(context, item, storageId)

                    appsManifestArray.put(
                        JSONObject().apply {
                            put("appTitle", item.title)
                            put("folderName", folderName)
                            put("entryFileName", File(item.id).name)
                            put("storageId", storageId)
                            put("isFolderApp", item.isFolderApp)
                            put("localStorageKeyCount", usage.localStorageKeyCount)
                            put("localStorageBytes", usage.localStorageBytes)
                        }
                    )

                    if (includeState) {
                        val lsJson = MiniAppStorageManager.loadLocalStorageJson(context, storageId)
                        writeStringEntry(zos, "apps/$storageId/storage/local_storage.json", lsJson)
                        val metaFile = MiniAppStorageManager.getMetaFile(context, storageId)
                        if (metaFile.exists() && metaFile.canRead()) {
                            writeBytesEntry(zos, "apps/$storageId/storage/meta.json", metaFile.readBytes())
                        }
                    }

                    if (includeAppFiles && target != null && target.exists()) {
                        if (target.isDirectory) {
                            addDirectoryToZip(zos, target, "apps/$storageId/app_files/${target.name}", copyBuffer)
                        } else if (target.isFile) {
                            addFileToZip(zos, target, "apps/$storageId/app_files/${target.name}", copyBuffer)
                        }
                    }

                    if (includeHeavyData && item.isFolderApp && folderName.isNotBlank()) {
                        val appDataDir = File(dataRoot, folderName)
                        if (appDataDir.exists() && appDataDir.isDirectory) {
                            addDirectoryToZip(zos, appDataDir, "heavy_data/$folderName", copyBuffer)
                        }
                    }
                }

                val manifest = JSONObject().apply {
                    put("formatVersion", FORMAT_VERSION)
                    put("type", "all_apps")
                    put("createdAt", System.currentTimeMillis())
                    put("includesState", includeState)
                    put("includesAppFiles", includeAppFiles)
                    put("includesHeavyData", includeHeavyData)
                    put("appCount", apps.size)
                    put("apps", appsManifestArray)
                }
                writeStringEntry(zos, MANIFEST_ENTRY, manifest.toString(2))
            }

            val label = buildString {
                if (includeState) append("state")
                if (includeAppFiles) { if (isNotEmpty()) append(" + "); append("apps") }
                if (includeHeavyData) { if (isNotEmpty()) append(" + "); append("Data/") }
            }.ifBlank { "backup" }
            BackupResult(
                success = true,
                message = "Backed up ${apps.size} mini-apps ($label)",
                appsBackedUp = apps.size
            )
        } catch (e: Exception) {
            Log.e(TAG, "exportAllAppsBackup failed", e)
            BackupResult(false, "Backup error: ${e.message}")
        }
    }

    // =========================================================================
    // RESTORE FROM ZIP OR JSON BACKUP
    // =========================================================================

    fun restoreFromFile(
        context: Context,
        file: File,
        rootDirPath: String,
        targetApp: MiniAppItem? = null
    ): RestoreResult {
        return try {
            if (!file.exists() || !file.canRead()) {
                return RestoreResult(false, "Cannot read backup file: ${file.name}")
            }
            if (file.length() == 0L) {
                return RestoreResult(false, "Selected backup file is empty")
            }
            val isZip = FileInputStream(file).use { fis ->
                val magic = ByteArray(2)
                fis.read(magic) == 2 && magic[0] == 0x50.toByte() && magic[1] == 0x4B.toByte()
            }
            if (!isZip) {
                if (targetApp == null) {
                    return RestoreResult(false, "Select a specific MiniApp first to restore a raw .json file, or choose a .zip backup")
                }
                if (file.length() > 32L * 1024L * 1024L) {
                    return RestoreResult(false, "JSON backup file is too large to restore")
                }
                return restoreRawJsonForApp(context, file.readText(Charsets.UTF_8), targetApp, rootDirPath)
            }
            restoreFromZipFileStreaming(context, file, rootDirPath, targetApp)
        } catch (e: Exception) {
            Log.e(TAG, "restoreFromFile failed", e)
            RestoreResult(false, "Restore failed: ${e.message}")
        }
    }

    fun restoreFromUri(
        context: Context,
        sourceUri: Uri,
        rootDirPath: String,
        targetApp: MiniAppItem? = null
    ): RestoreResult {
        val tempFile = File(context.cacheDir, "restore_stream_${System.nanoTime()}.tmp")
        return try {
            val input = context.contentResolver.openInputStream(sourceUri)
                ?: return RestoreResult(false, "Unable to read selected backup file")
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            input.use { src ->
                BufferedOutputStream(FileOutputStream(tempFile), STREAM_BUFFER_BYTES).use { dst ->
                    var read: Int
                    while (src.read(buffer).also { read = it } != -1) {
                        dst.write(buffer, 0, read)
                    }
                }
            }
            restoreFromFile(context, tempFile, rootDirPath, targetApp)
        } catch (e: Exception) {
            Log.e(TAG, "restoreFromUri failed", e)
            RestoreResult(false, "Restore failed: ${e.message}")
        } finally {
            try {
                if (tempFile.exists()) tempFile.delete()
            } catch (_: Exception) {}
        }
    }

    private fun restoreFromZipFileStreaming(
        context: Context,
        zipFileOnDisk: File,
        rootDirPath: String,
        targetApp: MiniAppItem?
    ): RestoreResult {
        val copyBuffer = ByteArray(STREAM_BUFFER_BYTES)
        ZipFile(zipFileOnDisk).use { zip ->
            val manifestEntry = zip.getEntry(MANIFEST_ENTRY)
                ?: return RestoreResult(false, "Not a valid MiniApp Runner backup archive (missing manifest)")
            val manifestStr = zip.getInputStream(manifestEntry).use { String(readEntryBytes(it), Charsets.UTF_8) }
            val manifest = JSONObject(manifestStr)
            val type = manifest.optString("type", "single_app")
            val rawRoot = File(rootDirPath)
            val effectiveAppsRoot = DirectoryScanner.resolveEffectiveAppsDir(rawRoot).also { if (!it.exists()) it.mkdirs() }
            val dataRoot = DirectoryScanner.resolveDataRootDir(rawRoot)

            val allEntries = ArrayList<ZipEntry>()
            val enumeration = zip.entries()
            while (enumeration.hasMoreElements()) {
                val e = enumeration.nextElement()
                if (!e.isDirectory) allEntries.add(e)
            }

            val result = if (type == "all_apps") {
                restoreAllAppsStreaming(context, zip, allEntries, manifest, effectiveAppsRoot, copyBuffer)
            } else {
                restoreSingleAppStreaming(context, zip, allEntries, manifest, effectiveAppsRoot, targetApp, copyBuffer)
            }

            if (result.success) {
                var heavyFilesRestored = 0
                val canonicalDataRoot = dataRoot.canonicalFile
                val dataPrefix = canonicalDataRoot.path.trimEnd(File.separatorChar) + File.separator
                for (entry in allEntries) {
                    if (!entry.name.startsWith("heavy_data/")) continue
                    if (!dataRoot.exists()) dataRoot.mkdirs()
                    val rel = entry.name.removePrefix("heavy_data/").trimStart('/')
                    if (rel.isNotBlank() && !rel.contains("..")) {
                        val destFile = File(canonicalDataRoot, rel).canonicalFile
                        if (destFile.path.startsWith(dataPrefix)) {
                            streamZipEntryToFile(zip, entry, destFile, copyBuffer)
                            heavyFilesRestored++
                        }
                    }
                }
                if (heavyFilesRestored > 0) {
                    return result.copy(
                        filesRestored = result.filesRestored + heavyFilesRestored,
                        message = "${result.message} (+$heavyFilesRestored data files)"
                    )
                }
            }
            return result
        }
    }

    private fun restoreSingleAppStreaming(
        context: Context,
        zip: ZipFile,
        allEntries: List<ZipEntry>,
        manifest: JSONObject,
        rootDir: File,
        targetApp: MiniAppItem?,
        copyBuffer: ByteArray
    ): RestoreResult {
        var filesRestored = 0
        val folderName = manifest.optString("folderName", "")
        val entryFileName = manifest.optString("entryFileName", "index.html")
        val isFolderApp = manifest.optBoolean("isFolderApp", true)
        val appTitle = targetApp?.title ?: manifest.optString("appTitle", folderName.ifBlank { "MiniApp" })

        val canonicalRoot = rootDir.canonicalFile
        val rootPrefix = canonicalRoot.path.trimEnd(File.separatorChar) + File.separator
        for (entry in allEntries) {
            if (!entry.name.startsWith("app_files/")) continue
            val relativePath = entry.name.removePrefix("app_files/").trimStart('/')
            if (relativePath.isBlank() || relativePath.contains("..")) continue
            val destFile = File(canonicalRoot, relativePath).canonicalFile
            if (!destFile.path.startsWith(rootPrefix)) continue
            streamZipEntryToFile(zip, entry, destFile, copyBuffer)
            filesRestored++
        }

        val identity = if (targetApp != null) {
            MiniAppStorageManager.resolveIdentity(context, targetApp.path, targetApp.title, rootDir.absolutePath)
        } else {
            val candidateEntryFile = if (isFolderApp && folderName.isNotBlank()) {
                File(File(rootDir, folderName), entryFileName)
            } else {
                File(rootDir, entryFileName)
            }
            if (candidateEntryFile.exists() || filesRestored > 0) {
                MiniAppStorageManager.resolveIdentityForLocalFile(candidateEntryFile, rootDir, appTitle)
            } else {
                val sid = manifest.optString("storageId", "").ifBlank {
                    MiniAppStorageManager.sanitizeStorageId(folderName.ifBlank { appTitle })
                }
                AppStorageIdentity(
                    storageId = sid,
                    displayName = appTitle,
                    folderName = folderName,
                    appRootPath = candidateEntryFile.parentFile?.absolutePath ?: rootDir.absolutePath,
                    isFolderApp = isFolderApp
                )
            }
        }

        var keysRestored = 0
        val lsEntry = zip.getEntry("storage/local_storage.json")
        if (lsEntry != null) {
            val lsText = zip.getInputStream(lsEntry).use { String(readEntryBytes(it), Charsets.UTF_8) }
            val obj = JSONObject(lsText)
            val map = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optString(k, "")
            }
            MiniAppStorageManager.writeLocalStorageMap(context, identity, map)
            keysRestored = map.size
        }

        val summaryParts = mutableListOf<String>()
        if (keysRestored > 0) summaryParts.add("$keysRestored saved keys")
        if (filesRestored > 0) summaryParts.add("$filesRestored app files")
        val details = if (summaryParts.isNotEmpty()) summaryParts.joinToString(" & ") else "metadata"

        return RestoreResult(
            success = true,
            message = "Restored '$appTitle' ($details)",
            appsRestored = 1,
            keysRestored = keysRestored,
            filesRestored = filesRestored
        )
    }

    private fun restoreAllAppsStreaming(
        context: Context,
        zip: ZipFile,
        allEntries: List<ZipEntry>,
        manifest: JSONObject,
        rootDir: File,
        copyBuffer: ByteArray
    ): RestoreResult {
        val appsArray = manifest.optJSONArray("apps") ?: return RestoreResult(false, "Backup archive contains no apps")
        val canonicalRoot = rootDir.canonicalFile
        val rootPrefix = canonicalRoot.path.trimEnd(File.separatorChar) + File.separator

        // Index app_files entries by storageId in a single O(M) pass instead of O(N*M) scanning
        val entriesByStorageId = HashMap<String, MutableList<ZipEntry>>()
        for (entry in allEntries) {
            if (!entry.name.startsWith("apps/")) continue
            val rest = entry.name.removePrefix("apps/")
            val sepIdx = rest.indexOf('/')
            if (sepIdx <= 0) continue
            val sid = rest.substring(0, sepIdx)
            if (rest.startsWith("$sid/app_files/")) {
                entriesByStorageId.getOrPut(sid) { ArrayList() }.add(entry)
            }
        }

        var appsRestored = 0
        var totalKeysRestored = 0
        var totalFilesRestored = 0

        for (i in 0 until appsArray.length()) {
            val appMeta = appsArray.optJSONObject(i) ?: continue
            val archivedStorageId = appMeta.optString("storageId", "")
            if (archivedStorageId.isBlank()) continue

            val appTitle = appMeta.optString("appTitle", archivedStorageId)
            val folderName = appMeta.optString("folderName", "")
            val entryFileName = appMeta.optString("entryFileName", "index.html")
            val isFolderApp = appMeta.optBoolean("isFolderApp", true)

            val filePrefix = "apps/$archivedStorageId/app_files/"
            entriesByStorageId[archivedStorageId]?.forEach { entry ->
                val rel = entry.name.removePrefix(filePrefix).trimStart('/')
                if (rel.isNotBlank() && !rel.contains("..")) {
                    val destFile = File(canonicalRoot, rel).canonicalFile
                    if (destFile.path.startsWith(rootPrefix)) {
                        streamZipEntryToFile(zip, entry, destFile, copyBuffer)
                        totalFilesRestored++
                    }
                }
            }

            val candidateEntry = if (isFolderApp && folderName.isNotBlank()) {
                File(File(rootDir, folderName), entryFileName)
            } else {
                File(rootDir, entryFileName)
            }

            val identity = if (candidateEntry.exists()) {
                MiniAppStorageManager.resolveIdentityForLocalFile(candidateEntry, rootDir, appTitle)
            } else {
                AppStorageIdentity(
                    storageId = archivedStorageId,
                    displayName = appTitle,
                    folderName = folderName,
                    appRootPath = candidateEntry.absolutePath,
                    isFolderApp = isFolderApp
                )
            }

            val lsEntry = zip.getEntry("apps/$archivedStorageId/storage/local_storage.json")
            if (lsEntry != null) {
                val lsText = zip.getInputStream(lsEntry).use { String(readEntryBytes(it), Charsets.UTF_8) }
                val obj = JSONObject(lsText)
                val map = LinkedHashMap<String, String>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k] = obj.optString(k, "")
                }
                if (map.isNotEmpty() || candidateEntry.exists()) {
                    MiniAppStorageManager.writeLocalStorageMap(context, identity, map)
                }
                totalKeysRestored += map.size
            }
            appsRestored++
        }

        return RestoreResult(
            success = true,
            message = "Restored $appsRestored mini-apps ($totalKeysRestored keys, $totalFilesRestored files)",
            appsRestored = appsRestored,
            keysRestored = totalKeysRestored,
            filesRestored = totalFilesRestored
        )
    }

    private fun streamZipEntryToFile(zip: ZipFile, entry: ZipEntry, destFile: File, buffer: ByteArray) {
        destFile.parentFile?.mkdirs()
        zip.getInputStream(entry).use { input ->
            BufferedOutputStream(FileOutputStream(destFile), STREAM_BUFFER_BYTES).use { output ->
                var read: Int
                while (input.read(buffer).also { read = it } != -1) {
                    output.write(buffer, 0, read)
                }
            }
        }
    }

    fun restoreFromBytes(
        context: Context,
        bytes: ByteArray,
        rootDirPath: String,
        targetApp: MiniAppItem? = null
    ): RestoreResult {
        if (bytes.isEmpty()) return RestoreResult(false, "Selected backup file is empty")

        // Check if ZIP magic bytes ("PK")
        val isZip = bytes.size >= 2 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()
        if (!isZip) {
            // Try plain JSON key-value restore into targetApp
            if (targetApp == null) {
                return RestoreResult(false, "Select a specific MiniApp first to restore a raw .json file, or choose a .zip backup")
            }
            return restoreRawJsonForApp(context, String(bytes, Charsets.UTF_8), targetApp, rootDirPath)
        }

        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(bytes.inputStream()).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    entries[entry.name] = readEntryBytes(zis)
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val manifestBytes = entries[MANIFEST_ENTRY]
            ?: return RestoreResult(false, "Not a valid MiniApp Runner backup archive (missing manifest)")

        val manifest = JSONObject(String(manifestBytes, Charsets.UTF_8))
        val type = manifest.optString("type", "single_app")
        val rawRoot = File(rootDirPath)
        val effectiveAppsRoot = DirectoryScanner.resolveEffectiveAppsDir(rawRoot).also { if (!it.exists()) it.mkdirs() }
        val dataRoot = DirectoryScanner.resolveDataRootDir(rawRoot)

        val result = if (type == "all_apps") {
            restoreAllAppsArchive(context, manifest, entries, effectiveAppsRoot)
        } else {
            restoreSingleAppArchive(context, manifest, entries, effectiveAppsRoot, targetApp)
        }

        val heavyEntries = entries.filterKeys { it.startsWith("heavy_data/") }
        if (result.success && heavyEntries.isNotEmpty()) {
            if (!dataRoot.exists()) dataRoot.mkdirs()
            val canonicalDataRoot = dataRoot.canonicalFile
            val dataPrefix = canonicalDataRoot.path.trimEnd(File.separatorChar) + File.separator
            var heavyFilesRestored = 0
            heavyEntries.forEach { (entryName, content) ->
                val rel = entryName.removePrefix("heavy_data/").trimStart('/')
                if (rel.isNotBlank() && !rel.contains("..")) {
                    val destFile = File(canonicalDataRoot, rel).canonicalFile
                    if (destFile.path.startsWith(dataPrefix)) {
                        destFile.parentFile?.mkdirs()
                        destFile.writeBytes(content)
                        heavyFilesRestored++
                    }
                }
            }
            return result.copy(
                filesRestored = result.filesRestored + heavyFilesRestored,
                message = "${result.message} (+$heavyFilesRestored data files)"
            )
        }
        return result
    }

    private fun restoreRawJsonForApp(
        context: Context,
        rawJson: String,
        targetApp: MiniAppItem,
        rootDirPath: String
    ): RestoreResult {
        return try {
            val obj = JSONObject(rawJson.trim())
            val map = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optString(k, "")
            }
            val identity = MiniAppStorageManager.resolveIdentity(context, targetApp.path, targetApp.title, rootDirPath)
            MiniAppStorageManager.writeLocalStorageMap(context, identity, map)
            RestoreResult(
                success = true,
                message = "Restored ${map.size} keys into '${targetApp.title}'",
                appsRestored = 1,
                keysRestored = map.size
            )
        } catch (e: Exception) {
            RestoreResult(false, "Invalid JSON backup file: ${e.message}")
        }
    }

    private fun restoreSingleAppArchive(
        context: Context,
        manifest: JSONObject,
        entries: Map<String, ByteArray>,
        rootDir: File,
        targetApp: MiniAppItem?
    ): RestoreResult {
        var filesRestored = 0
        val folderName = manifest.optString("folderName", "")
        val entryFileName = manifest.optString("entryFileName", "index.html")
        val isFolderApp = manifest.optBoolean("isFolderApp", true)
        val appTitle = targetApp?.title ?: manifest.optString("appTitle", folderName.ifBlank { "MiniApp" })

        // 1. Restore app files if present in archive
        val appFileEntries = entries.filterKeys { it.startsWith("app_files/") }
        if (appFileEntries.isNotEmpty()) {
            val canonicalRoot = rootDir.canonicalFile
            val rootPrefix = canonicalRoot.path.trimEnd(File.separatorChar) + File.separator
            for ((entryName, content) in appFileEntries) {
                val relativePath = entryName.removePrefix("app_files/").trimStart('/')
                if (relativePath.isBlank() || relativePath.contains("..")) continue
                val destFile = File(canonicalRoot, relativePath).canonicalFile
                if (!destFile.path.startsWith(rootPrefix)) continue
                destFile.parentFile?.mkdirs()
                destFile.writeBytes(content)
                filesRestored++
            }
        }

        // 2. Resolve target storage identity
        val identity = if (targetApp != null) {
            MiniAppStorageManager.resolveIdentity(context, targetApp.path, targetApp.title, rootDir.absolutePath)
        } else {
            val candidateEntryFile = if (isFolderApp && folderName.isNotBlank()) {
                File(File(rootDir, folderName), entryFileName)
            } else {
                File(rootDir, entryFileName)
            }
            if (candidateEntryFile.exists() || filesRestored > 0) {
                MiniAppStorageManager.resolveIdentityForLocalFile(candidateEntryFile, rootDir, appTitle)
            } else {
                val sid = manifest.optString("storageId", "").ifBlank {
                    MiniAppStorageManager.sanitizeStorageId(folderName.ifBlank { appTitle })
                }
                AppStorageIdentity(
                    storageId = sid,
                    displayName = appTitle,
                    folderName = folderName,
                    appRootPath = candidateEntryFile.parentFile?.absolutePath ?: rootDir.absolutePath,
                    isFolderApp = isFolderApp
                )
            }
        }

        // 3. Restore localStorage key-value pairs
        var keysRestored = 0
        val lsBytes = entries["storage/local_storage.json"]
        if (lsBytes != null) {
            val obj = JSONObject(String(lsBytes, Charsets.UTF_8))
            val map = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optString(k, "")
            }
            MiniAppStorageManager.writeLocalStorageMap(context, identity, map)
            keysRestored = map.size
        }

        val summaryParts = mutableListOf<String>()
        if (keysRestored > 0) summaryParts.add("$keysRestored saved keys")
        if (filesRestored > 0) summaryParts.add("$filesRestored app files")
        val details = if (summaryParts.isNotEmpty()) summaryParts.joinToString(" & ") else "metadata"

        return RestoreResult(
            success = true,
            message = "Restored '$appTitle' ($details)",
            appsRestored = 1,
            keysRestored = keysRestored,
            filesRestored = filesRestored
        )
    }

    private fun restoreAllAppsArchive(
        context: Context,
        manifest: JSONObject,
        entries: Map<String, ByteArray>,
        rootDir: File
    ): RestoreResult {
        val appsArray = manifest.optJSONArray("apps") ?: return RestoreResult(false, "Backup archive contains no apps")
        val canonicalRoot = rootDir.canonicalFile
        val rootPrefix = canonicalRoot.path.trimEnd(File.separatorChar) + File.separator

        var appsRestored = 0
        var totalKeysRestored = 0
        var totalFilesRestored = 0

        for (i in 0 until appsArray.length()) {
            val appMeta = appsArray.optJSONObject(i) ?: continue
            val archivedStorageId = appMeta.optString("storageId", "")
            if (archivedStorageId.isBlank()) continue

            val appTitle = appMeta.optString("appTitle", archivedStorageId)
            val folderName = appMeta.optString("folderName", "")
            val entryFileName = appMeta.optString("entryFileName", "index.html")
            val isFolderApp = appMeta.optBoolean("isFolderApp", true)

            val filePrefix = "apps/$archivedStorageId/app_files/"
            entries.filterKeys { it.startsWith(filePrefix) }.forEach { (entryName, content) ->
                val rel = entryName.removePrefix(filePrefix).trimStart('/')
                if (rel.isNotBlank() && !rel.contains("..")) {
                    val destFile = File(canonicalRoot, rel).canonicalFile
                    if (destFile.path.startsWith(rootPrefix)) {
                        destFile.parentFile?.mkdirs()
                        destFile.writeBytes(content)
                        totalFilesRestored++
                    }
                }
            }

            val candidateEntry = if (isFolderApp && folderName.isNotBlank()) {
                File(File(rootDir, folderName), entryFileName)
            } else {
                File(rootDir, entryFileName)
            }

            val identity = if (candidateEntry.exists()) {
                MiniAppStorageManager.resolveIdentityForLocalFile(candidateEntry, rootDir, appTitle)
            } else {
                AppStorageIdentity(
                    storageId = archivedStorageId,
                    displayName = appTitle,
                    folderName = folderName,
                    appRootPath = candidateEntry.absolutePath,
                    isFolderApp = isFolderApp
                )
            }

            val lsBytes = entries["apps/$archivedStorageId/storage/local_storage.json"]
            if (lsBytes != null) {
                val obj = JSONObject(String(lsBytes, Charsets.UTF_8))
                val map = LinkedHashMap<String, String>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k] = obj.optString(k, "")
                }
                if (map.isNotEmpty() || candidateEntry.exists()) {
                    MiniAppStorageManager.writeLocalStorageMap(context, identity, map)
                }
                totalKeysRestored += map.size
            }
            appsRestored++
        }

        return RestoreResult(
            success = true,
            message = "Restored $appsRestored mini-apps ($totalKeysRestored keys, $totalFilesRestored files)",
            appsRestored = appsRestored,
            keysRestored = totalKeysRestored,
            filesRestored = totalFilesRestored
        )
    }

    // =========================================================================
    // ZIP HELPERS
    // =========================================================================

    private fun writeStringEntry(zos: ZipOutputStream, entryName: String, content: String) {
        writeBytesEntry(zos, entryName, content.toByteArray(Charsets.UTF_8))
    }

    private fun writeBytesEntry(zos: ZipOutputStream, entryName: String, bytes: ByteArray) {
        zos.putNextEntry(ZipEntry(entryName))
        zos.write(bytes)
        zos.closeEntry()
    }

    private fun addFileToZip(zos: ZipOutputStream, file: File, entryPath: String, buffer: ByteArray) {
        zos.putNextEntry(ZipEntry(entryPath))
        FileInputStream(file).use { input ->
            var read: Int
            while (input.read(buffer).also { read = it } != -1) {
                zos.write(buffer, 0, read)
            }
        }
        zos.closeEntry()
    }

    private fun addDirectoryToZip(zos: ZipOutputStream, dir: File, basePath: String, buffer: ByteArray) {
        val baseCanonical = dir.canonicalPath.trimEnd(File.separatorChar) + File.separator
        dir.walkTopDown()
            .onEnter { subDir ->
                subDir == dir || !MiniAppStorageManager.isTransientRuntimeDirectory(subDir)
            }
            .forEach { f ->
                if (f.isFile && f.canRead() && !MiniAppStorageManager.isTransientRuntimeFile(f)) {
                    val rel = f.canonicalPath.removePrefix(baseCanonical).replace(File.separatorChar, '/')
                    if (rel.isNotBlank()) {
                        addFileToZip(zos, f, "$basePath/$rel", buffer)
                    }
                }
            }
    }

    private fun addFilteredDirectoryToZip(
        zos: ZipOutputStream,
        dir: File,
        basePath: String,
        buffer: ByteArray,
        allowedRelativePaths: Set<String>?
    ): Int {
        val baseCanonical = dir.canonicalPath.trimEnd(File.separatorChar) + File.separator
        var added = 0
        dir.walkTopDown()
            .onEnter { subDir ->
                subDir == dir || (subDir.name != ".git" && subDir.name != "__pycache__")
            }
            .forEach { f ->
                if (f.isFile && f.canRead() && MiniAppZipImportRules.isSafeChildPath(dir, f)) {
                    val rel = f.canonicalPath.removePrefix(baseCanonical).replace(File.separatorChar, '/')
                    val normalized = MiniAppExportRules.normalizeRelativePath(rel)
                    if (normalized.isNotBlank() && (allowedRelativePaths == null || normalized in allowedRelativePaths)) {
                        addFileToZip(zos, f, "$basePath/$normalized", buffer)
                        added++
                    }
                }
            }
        return added
    }

    private fun readEntryBytes(input: InputStream): ByteArray {
        val baos = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var n: Int
        while (input.read(buffer).also { n = it } != -1) {
            baos.write(buffer, 0, n)
        }
        return baos.toByteArray()
    }
}
