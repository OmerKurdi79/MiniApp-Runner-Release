package com.example.storage

import androidx.compose.runtime.Immutable

@Immutable
data class AppStorageIdentity(
    val storageId: String,
    val displayName: String,
    val folderName: String,
    val appRootPath: String,
    val isFolderApp: Boolean
)

@Immutable
data class StorageKeyEntry(
    val key: String,
    val valuePreview: String,
    val sizeBytes: Long
)

@Immutable
data class IdbDatabaseInfo(
    val name: String,
    val scopedName: String,
    val sizeBytes: Long
)

@Immutable
data class MiniAppStorageUsage(
    val storageId: String,
    val appTitle: String,
    val folderName: String,
    val appRootPath: String,
    val isFolderApp: Boolean,
    val localStorageBytes: Long = 0L,
    val localStorageKeyCount: Int = 0,
    val idbBytes: Long = 0L,
    val idbDatabases: List<IdbDatabaseInfo> = emptyList(),
    val folderTotalBytes: Long = 0L,
    val heavyDataBytes: Long = 0L,
    val fileCount: Int = 0,
    val lastUpdatedAt: Long = 0L
) {
    val totalSavedDataBytes: Long
        get() = localStorageBytes + idbBytes

    val combinedTotalBytes: Long
        get() = totalSavedDataBytes + folderTotalBytes + heavyDataBytes
}

@Immutable
data class OrphanedAppStorage(
    val storageId: String,
    val lastKnownTitle: String,
    val lastKnownFolderName: String,
    val localStorageBytes: Long,
    val localStorageKeyCount: Int,
    val idbBytes: Long,
    val lastUpdatedAt: Long
) {
    val totalSavedDataBytes: Long
        get() = localStorageBytes + idbBytes
}

@Immutable
data class OrphanedHeavyDataDir(
    val folderName: String,
    val path: String,
    val sizeBytes: Long,
    val fileCount: Int
)

@Immutable
data class CachedVideoItemInfo(
    val cacheKey: String,
    val title: String,
    val cachedBytes: Long,
    val totalBytes: Long,
    val durationMs: Long,
    val cachedDurationMs: Long,
    val ownerStorageId: String,
    val ownerTitle: String,
    val updatedAtMs: Long
)

@Immutable
data class StorageOverview(
    val perAppUsage: Map<String, MiniAppStorageUsage> = emptyMap(),
    val orphanedApps: List<OrphanedAppStorage> = emptyList(),
    val orphanedHeavyDirs: List<OrphanedHeavyDataDir> = emptyList(),
    val totalSavedDataBytes: Long = 0L,
    val totalOrphanedDataBytes: Long = 0L,
    val totalOrphanedHeavyBytes: Long = 0L,
    val totalAppFoldersBytes: Long = 0L,
    val totalHeavyDataBytes: Long = 0L,
    val videoOfflineCacheBytes: Long = 0L,
    val cachedVideos: List<CachedVideoItemInfo> = emptyList(),
    val torrServerCacheBytes: Long = 0L,
    val torrServerCacheFiles: Int = 0,
    val isTorrServerRunning: Boolean = false,
    val webViewCacheBytes: Long = 0L,
    val legacyWebViewStorageBytes: Long = 0L,
    val lastScannedAt: Long = 0L
) {
    val totalMediaCacheBytes: Long
        get() = videoOfflineCacheBytes + torrServerCacheBytes

    val grandTotalBytes: Long
        get() = totalSavedDataBytes +
            totalOrphanedDataBytes +
            totalOrphanedHeavyBytes +
            totalAppFoldersBytes +
            totalHeavyDataBytes +
            videoOfflineCacheBytes +
            torrServerCacheBytes +
            webViewCacheBytes +
            legacyWebViewStorageBytes
}

@Immutable
data class BackupResult(
    val success: Boolean,
    val message: String,
    val savedFilePath: String? = null,
    val bytesWritten: Long = 0L,
    val appsBackedUp: Int = 0
)

@Immutable
data class RestoreResult(
    val success: Boolean,
    val message: String,
    val appsRestored: Int = 0,
    val keysRestored: Int = 0,
    val filesRestored: Int = 0
)

@Immutable
data class RenameMiniAppResult(
    val success: Boolean,
    val message: String,
    val oldStorageId: String = "",
    val newStorageId: String = "",
    val oldOrderKey: String = "",
    val newOrderKey: String = "",
    val newAppRootPath: String = "",
    val newEntryFilePath: String = "",
    val updatedTitle: String = ""
)

