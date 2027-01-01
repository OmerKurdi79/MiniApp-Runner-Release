package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderDelete
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.scanner.DirectoryScanner
import com.example.storage.AutoBackupScheduler
import android.widget.Toast
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formatFileSize
import com.example.model.MiniAppItem
import com.example.storage.MiniAppBackupManager
import com.example.storage.MiniAppStorageUsage
import com.example.storage.OrphanedAppStorage
import com.example.storage.StorageKeyEntry
import com.example.storage.StorageOverview
import com.example.ui.theme.BurntAmber
import com.example.ui.theme.BurntAmberSatinBottom
import com.example.ui.theme.BurntAmberSatinTop
import com.example.ui.theme.ChampagneGold
import com.example.ui.theme.CraftBorder
import com.example.ui.theme.CraftBorderSubtle
import com.example.ui.theme.CraftDeepWell
import com.example.ui.theme.CraftSurfaceElevated
import com.example.ui.theme.CraftSurfaceSolid
import com.example.ui.theme.CraftTextMuted
import com.example.ui.theme.CraftTextPrimary
import com.example.ui.theme.CraftTextSecondary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MatteCrimson
import com.example.ui.theme.MatteCrimsonBorder
import com.example.ui.theme.MatteCrimsonSurface
import com.example.ui.theme.MutedSage
import com.example.ui.theme.MutedSageInk
import com.example.ui.theme.MutedSageSatinBottom
import com.example.ui.theme.MutedSageSatinTop
import com.example.ui.theme.MutedSageTint
import com.example.ui.theme.StealthBlue
import com.example.ui.theme.StealthBlueTint
import java.io.File

import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import com.example.bridge.BridgePermissionDecision
import com.example.bridge.BridgePermissionGroup
import com.example.bridge.BridgeSecurityPolicy
import com.example.storage.CachedVideoItemInfo
import com.example.storage.OrphanedHeavyDataDir
import com.example.update.MiniAppUpdater
import com.example.update.UpdateCandidate
import com.example.util.rememberIsAndroidTv
import com.example.util.rememberTvTextEditState
import com.example.util.tvDpadEscape
import com.example.util.tvFocusHighlight
import com.example.util.tvKeyboardGate

private enum class StorageSortMode {
    SAVED_DATA,
    FOLDER_SIZE,
    NAME
}

/**
 * Embedded Storage Console used directly inside the Top Mode Pill "Storage" view.
 */
@Composable
fun StorageConsoleSection(
    apps: List<MiniAppItem>,
    overview: StorageOverview,
    isBusy: Boolean,
    selectedFolderPath: String = DirectoryScanner.DEFAULT_DIR.absolutePath,
    onRefresh: () -> Unit,
    onSelectApp: (MiniAppItem) -> Unit,
    onClearWebViewCache: () -> Unit,
    onClearLegacyWebViewStorage: () -> Unit,
    onDeleteOrphanedData: (OrphanedAppStorage) -> Unit,
    onDeleteOrphanedHeavyData: (OrphanedHeavyDataDir) -> Unit = {},
    onDeleteCachedVideo: (CachedVideoItemInfo) -> Unit = {},
    onClearAllVideoCache: () -> Unit = {},
    onClearTorrServerCache: (stopDaemon: Boolean) -> Unit = {},
    onRequestBackupAll: (includeAppFiles: Boolean, selectedIds: Set<String>, includeState: Boolean, includeHeavyData: Boolean) -> Unit,
    onRequestRestoreGlobal: () -> Unit
) {
    var sortMode by remember { mutableStateOf(StorageSortMode.SAVED_DATA) }
    var showBackupAllDialog by remember { mutableStateOf(false) }
    var showRestoreHubDialog by remember { mutableStateOf(false) }
    var showBackupFolderDialog by remember { mutableStateOf(false) }
    var showAutoBackupDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val uiScope = rememberCoroutineScope()
    var vaultVersion by remember { mutableStateOf(0) }
    val backupDir = remember(vaultVersion) { MiniAppBackupManager.getBackupDir(context) }
    var snapshots by remember { mutableStateOf<List<MiniAppBackupManager.BackupSnapshotInfo>>(emptyList()) }
    LaunchedEffect(vaultVersion) {
        snapshots = withContext(Dispatchers.IO) {
            MiniAppBackupManager.listBackupSnapshots(context)
        }
    }
    val autoCfg = remember(vaultVersion) { MiniAppBackupManager.getAutoBackupConfig(context) }
    var askWipeLegacyInline by remember { mutableStateOf(false) }
    var askClearAllVideosInline by remember { mutableStateOf(false) }
    var askClearTorrInline by remember { mutableStateOf(false) }
    var expandCachedVideos by remember { mutableStateOf(false) }
    var pendingPurgeOrphanId by remember { mutableStateOf<String?>(null) }
    var pendingPurgeHeavyFolder by remember { mutableStateOf<String?>(null) }

    val sortedApps = remember(apps, overview, sortMode) {
        when (sortMode) {
            StorageSortMode.SAVED_DATA -> apps.sortedByDescending {
                overview.perAppUsage[it.storageId]?.totalSavedDataBytes ?: 0L
            }
            StorageSortMode.FOLDER_SIZE -> apps.sortedByDescending { it.folderTotalBytes }
            StorageSortMode.NAME -> apps.sortedBy { it.title.lowercase() }
        }
    }

    val totalSavedAcrossApps = remember(overview) {
        overview.totalSavedDataBytes.coerceAtLeast(1L)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Overview Footprint Card
        StorageBreakdownCard(
            overview = overview,
            isBusy = isBusy,
            onRefresh = onRefresh
        )

        // Global Backup / Restore Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CraftSatinButton(
                onClick = { showBackupAllDialog = true },
                enabled = !isBusy && apps.isNotEmpty(),
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
                    .testTag("backup_all_apps_button")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Backup,
                        contentDescription = null,
                        tint = MutedSage,
                        modifier = Modifier.size(17.dp)
                    )
                    Text(
                        text = "Backup All",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = CraftTextPrimary
                    )
                }
            }

            CraftUtilityButton(
                onClick = { showRestoreHubDialog = true },
                enabled = !isBusy,
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
                    .testTag("restore_global_backup_button")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Restore,
                        contentDescription = null,
                        tint = StealthBlue,
                        modifier = Modifier.size(17.dp)
                    )
                    Text(
                        text = "Restore (${snapshots.size})",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = CraftTextPrimary
                    )
                }
            }
        }

        // Backup Vault & Auto-Backup Strip
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .craftSurface(cornerRadius = 16.dp)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "BACKUP VAULT • ${snapshots.size} SNAPSHOTS",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            letterSpacing = 0.6.sp
                        ),
                        color = MutedSage
                    )
                    Text(
                        text = backupDir.absolutePath,
                        style = MaterialTheme.typography.labelSmall,
                        color = CraftTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CraftUtilityButton(
                        onClick = { showBackupFolderDialog = true },
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text("Folder", fontSize = 11.5.sp, color = CraftTextPrimary, modifier = Modifier.padding(horizontal = 8.dp))
                    }
                    CraftUtilityButton(
                        onClick = { showAutoBackupDialog = true },
                        modifier = Modifier.height(32.dp)
                    ) {
                        val schedLabel = if (autoCfg.mode == MiniAppBackupManager.ScheduleMode.OFF) {
                            "Auto: Off"
                        } else if (autoCfg.mode == MiniAppBackupManager.ScheduleMode.CUSTOM) {
                            "Auto: ${autoCfg.customHours}h"
                        } else {
                            "Auto: ${autoCfg.mode.label}"
                        }
                        Text(schedLabel, fontSize = 11.5.sp, color = StealthBlue, modifier = Modifier.padding(horizontal = 8.dp))
                    }
                }
            }
        }

        FadingEdgeDivider()

        // Per-App Storage Header + Sort Pills (with 2.5dp active underline)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "PER-APP ISOLATED STORAGE",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    letterSpacing = 0.8.sp
                ),
                color = CraftTextSecondary
            )
            Text(
                text = "Tap to inspect",
                style = MaterialTheme.typography.labelSmall,
                color = MutedSage
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .craftDeepWell(cornerRadius = 14.dp, borderColor = CraftBorderSubtle)
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            StorageSortPill(
                label = "Saved Data",
                selected = sortMode == StorageSortMode.SAVED_DATA,
                onClick = { sortMode = StorageSortMode.SAVED_DATA },
                modifier = Modifier.weight(1f)
            )
            StorageSortPill(
                label = "Folder Size",
                selected = sortMode == StorageSortMode.FOLDER_SIZE,
                onClick = { sortMode = StorageSortMode.FOLDER_SIZE },
                modifier = Modifier.weight(1f)
            )
            StorageSortPill(
                label = "A–Z",
                selected = sortMode == StorageSortMode.NAME,
                onClick = { sortMode = StorageSortMode.NAME },
                modifier = Modifier.weight(1f)
            )
        }

        if (sortedApps.isEmpty()) {
            Text(
                text = "No mini-apps installed in the selected folder yet.",
                style = MaterialTheme.typography.bodySmall,
                color = CraftTextSecondary,
                modifier = Modifier.padding(vertical = 12.dp)
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                sortedApps.forEach { app ->
                    key(app.storageId) {
                        val usage = overview.perAppUsage[app.storageId]
                        AppStorageRowCard(
                            app = app,
                            usage = usage,
                            totalSavedBytes = totalSavedAcrossApps,
                            totalFoldersBytes = overview.totalAppFoldersBytes.coerceAtLeast(1L),
                            showFolderShare = sortMode == StorageSortMode.FOLDER_SIZE,
                            onClick = { onSelectApp(app) }
                        )
                    }
                }
            }
        }

        // Orphaned Leftover Data (saved state + orphaned Data/ folders) with Inline Ask confirms
        if (overview.orphanedApps.isNotEmpty() || overview.orphanedHeavyDirs.isNotEmpty()) {
            FadingEdgeDivider()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = BurntAmber,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "LEFTOVER DATA FROM REMOVED APPS (${overview.orphanedApps.size + overview.orphanedHeavyDirs.size})",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        letterSpacing = 0.7.sp
                    ),
                    color = BurntAmber
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                overview.orphanedApps.forEach { orphan ->
                    val confirming = pendingPurgeOrphanId == orphan.storageId
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .craftSurface(
                                cornerRadius = 18.dp,
                                borderColor = BurntAmber.copy(alpha = 0.4f),
                                leftAccentColor = BurntAmber
                            )
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = orphan.lastKnownTitle,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                    color = CraftTextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${formatFileSize(orphan.totalSavedDataBytes)} • ${orphan.localStorageKeyCount} saved keys",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = BurntAmber
                                )
                            }
                            if (!confirming) {
                                CraftSatinButton(
                                    onClick = { pendingPurgeOrphanId = orphan.storageId },
                                    topColor = MatteCrimsonSurface,
                                    bottomColor = CraftDeepWell,
                                    borderColor = MatteCrimsonBorder,
                                    cornerRadius = 10.dp,
                                    modifier = Modifier.height(34.dp)
                                ) {
                                    Text(
                                        text = "Purge",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = MatteCrimson,
                                        modifier = Modifier.padding(horizontal = 12.dp)
                                    )
                                }
                            }
                        }

                        if (confirming) {
                            InlineAskConfirmBar(
                                prompt = "Erase leftover data for ${orphan.lastKnownTitle}?",
                                confirmLabel = "Delete",
                                confirmColor = MatteCrimson,
                                onKeep = { pendingPurgeOrphanId = null },
                                onConfirm = {
                                    pendingPurgeOrphanId = null
                                    onDeleteOrphanedData(orphan)
                                }
                            )
                        }
                    }
                }

                overview.orphanedHeavyDirs.forEach { heavy ->
                    val confirming = pendingPurgeHeavyFolder == heavy.folderName
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .craftSurface(
                                cornerRadius = 18.dp,
                                borderColor = BurntAmber.copy(alpha = 0.4f),
                                leftAccentColor = BurntAmber
                            )
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Data/${heavy.folderName}",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                    color = CraftTextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${formatFileSize(heavy.sizeBytes)} • ${heavy.fileCount} files (orphaned heavy folder)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = BurntAmber
                                )
                            }
                            if (!confirming) {
                                CraftSatinButton(
                                    onClick = { pendingPurgeHeavyFolder = heavy.folderName },
                                    topColor = MatteCrimsonSurface,
                                    bottomColor = CraftDeepWell,
                                    borderColor = MatteCrimsonBorder,
                                    cornerRadius = 10.dp,
                                    modifier = Modifier.height(34.dp)
                                ) {
                                    Text(
                                        text = "Purge",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = MatteCrimson,
                                        modifier = Modifier.padding(horizontal = 12.dp)
                                    )
                                }
                            }
                        }

                        if (confirming) {
                            InlineAskConfirmBar(
                                prompt = "Delete leftover folder Data/${heavy.folderName}?",
                                confirmLabel = "Delete",
                                confirmColor = MatteCrimson,
                                onKeep = { pendingPurgeHeavyFolder = null },
                                onConfirm = {
                                    pendingPurgeHeavyFolder = null
                                    onDeleteOrphanedHeavyData(heavy)
                                }
                            )
                        }
                    }
                }
            }
        }

        FadingEdgeDivider()

        // Media & Streaming Caches Section (ExoPlayer Offline Cache + TorrServer Cache)
        Text(
            text = "MEDIA & STREAMING CACHES",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                letterSpacing = 0.8.sp
            ),
            color = CraftTextSecondary
        )

        // Offline Video Cache (ExoPlayer SimpleCache)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .craftDeepWell(cornerRadius = 18.dp, borderColor = CraftBorder)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = overview.cachedVideos.isNotEmpty()) {
                        expandCachedVideos = !expandCachedVideos
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Movie,
                    contentDescription = null,
                    tint = MutedSage,
                    modifier = Modifier.size(21.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Offline Video Cache",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = CraftTextPrimary
                    )
                    Text(
                        text = "${formatFileSize(overview.videoOfflineCacheBytes)} • ${overview.cachedVideos.size} saved stream${if (overview.cachedVideos.size == 1) "" else "s"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = CraftTextSecondary
                    )
                }
                if (overview.cachedVideos.isNotEmpty()) {
                    Icon(
                        imageVector = if (expandCachedVideos) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (expandCachedVideos) "Collapse videos" else "Expand videos",
                        tint = CraftTextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                if (!askClearAllVideosInline && overview.videoOfflineCacheBytes > 0L) {
                    CraftUtilityButton(
                        onClick = { askClearAllVideosInline = true },
                        enabled = !isBusy,
                        cornerRadius = 10.dp,
                        modifier = Modifier
                            .height(36.dp)
                            .testTag("clear_video_offline_cache_button")
                    ) {
                        Text(
                            text = "Clear All",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MatteCrimson,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }
            }

            if (askClearAllVideosInline) {
                InlineAskConfirmBar(
                    prompt = "Delete all ${overview.cachedVideos.size} offline cached videos (${formatFileSize(overview.videoOfflineCacheBytes)})?",
                    confirmLabel = "Delete All",
                    confirmColor = MatteCrimson,
                    onKeep = { askClearAllVideosInline = false },
                    onConfirm = {
                        askClearAllVideosInline = false
                        expandCachedVideos = false
                        onClearAllVideoCache()
                    }
                )
            }

            AnimatedVisibility(visible = expandCachedVideos && overview.cachedVideos.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    overview.cachedVideos.forEach { vid ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .craftSurface(cornerRadius = 14.dp, borderColor = CraftBorderSubtle)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = vid.title,
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = CraftTextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val minsText = if (vid.cachedDurationMs > 0L) {
                                    " • ~${(vid.cachedDurationMs / 60_000L).coerceAtLeast(1L)}m buffered"
                                } else ""
                                val ownerText = if (vid.ownerTitle.isNotBlank()) " • ${vid.ownerTitle}" else ""
                                Text(
                                    text = "${formatFileSize(vid.cachedBytes)}$minsText$ownerText",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CraftTextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = { onDeleteCachedVideo(vid) },
                                enabled = !isBusy,
                                modifier = Modifier
                                    .size(36.dp)
                                    .testTag("delete_cached_video_${vid.cacheKey}")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DeleteForever,
                                    contentDescription = "Delete cached video ${vid.title}",
                                    tint = MatteCrimson,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // TorrServer Disk Cache
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .craftDeepWell(cornerRadius = 18.dp, borderColor = CraftBorder)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.CloudDownload,
                    contentDescription = null,
                    tint = ChampagneGold,
                    modifier = Modifier.size(21.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "TorrServer Cache",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                            color = CraftTextPrimary
                        )
                        Text(
                            text = if (overview.isTorrServerRunning) "RUNNING" else "IDLE",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = if (overview.isTorrServerRunning) MutedSage else CraftTextMuted
                        )
                    }
                    Text(
                        text = "${formatFileSize(overview.torrServerCacheBytes)} • ${overview.torrServerCacheFiles} files (in Android Cache)",
                        style = MaterialTheme.typography.bodySmall,
                        color = CraftTextSecondary
                    )
                }
                if (!askClearTorrInline && (overview.torrServerCacheBytes > 0L || overview.isTorrServerRunning)) {
                    CraftUtilityButton(
                        onClick = { askClearTorrInline = true },
                        enabled = !isBusy,
                        cornerRadius = 10.dp,
                        modifier = Modifier
                            .height(36.dp)
                            .testTag("clear_torrserver_cache_button")
                    ) {
                        Text(
                            text = if (overview.isTorrServerRunning) "Manage" else "Clear",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = ChampagneGold,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }
            }

            if (askClearTorrInline) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = { askClearTorrInline = false },
                        modifier = Modifier.height(36.dp)
                    ) {
                        Text("Cancel", color = CraftTextSecondary, fontSize = 12.sp)
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    CraftUtilityButton(
                        onClick = {
                            askClearTorrInline = false
                            onClearTorrServerCache(false)
                        },
                        enabled = !isBusy,
                        cornerRadius = 10.dp,
                        modifier = Modifier.height(36.dp)
                    ) {
                        Text(
                            text = "Clear Cache",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = ChampagneGold,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                    if (overview.isTorrServerRunning) {
                        CraftSatinButton(
                            onClick = {
                                askClearTorrInline = false
                                onClearTorrServerCache(true)
                            },
                            enabled = !isBusy,
                            topColor = MatteCrimsonSurface,
                            bottomColor = CraftDeepWell,
                            borderColor = MatteCrimsonBorder,
                            cornerRadius = 10.dp,
                            modifier = Modifier.height(36.dp)
                        ) {
                            Text(
                                text = "Stop & Wipe",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MatteCrimson,
                                modifier = Modifier.padding(horizontal = 10.dp)
                            )
                        }
                    }
                }
            }
        }

        FadingEdgeDivider()

        // Shared WebView Engine Section
        Text(
            text = "SHARED WEBVIEW ENGINE",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                letterSpacing = 0.8.sp
            ),
            color = CraftTextSecondary
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .craftDeepWell(cornerRadius = 18.dp, borderColor = CraftBorder)
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.CleaningServices,
                contentDescription = null,
                tint = StealthBlue,
                modifier = Modifier.size(21.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "WebView Disk Cache",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = CraftTextPrimary
                )
                Text(
                    text = "${formatFileSize(overview.webViewCacheBytes)} • Safe to clear anytime",
                    style = MaterialTheme.typography.bodySmall,
                    color = CraftTextSecondary
                )
            }
            CraftUtilityButton(
                onClick = onClearWebViewCache,
                enabled = !isBusy,
                cornerRadius = 10.dp,
                modifier = Modifier
                    .height(36.dp)
                    .testTag("clear_webview_cache_button")
            ) {
                Text(
                    text = "Clear",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = StealthBlue,
                    modifier = Modifier.padding(horizontal = 14.dp)
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .craftDeepWell(cornerRadius = 18.dp, borderColor = CraftBorder)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteSweep,
                    contentDescription = null,
                    tint = BurntAmber,
                    modifier = Modifier.size(21.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Shared Engine Storage & Cookies",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = CraftTextPrimary
                    )
                    Text(
                        text = "${formatFileSize(overview.legacyWebViewStorageBytes)} • Legacy storage, cookies & IndexedDB",
                        style = MaterialTheme.typography.bodySmall,
                        color = CraftTextSecondary
                    )
                }
                if (!askWipeLegacyInline) {
                    CraftSatinButton(
                        onClick = { askWipeLegacyInline = true },
                        enabled = !isBusy,
                        topColor = BurntAmberSatinTop,
                        bottomColor = BurntAmberSatinBottom,
                        borderColor = BurntAmber.copy(alpha = 0.55f),
                        cornerRadius = 10.dp,
                        modifier = Modifier
                            .height(36.dp)
                            .testTag("wipe_legacy_webview_button")
                    ) {
                        Text(
                            text = "Wipe",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = BurntAmber,
                            modifier = Modifier.padding(horizontal = 14.dp)
                        )
                    }
                }
            }

            if (askWipeLegacyInline) {
                InlineAskConfirmBar(
                    prompt = "Wipe shared cookies & legacy WebView data? Isolated app data stays safe.",
                    confirmLabel = "Wipe",
                    confirmColor = BurntAmber,
                    onKeep = { askWipeLegacyInline = false },
                    onConfirm = {
                        askWipeLegacyInline = false
                        onClearLegacyWebViewStorage()
                    }
                )
            }
        }
    }

    if (showBackupAllDialog) {
        var includeState by remember { mutableStateOf(true) }
        var includeAppFiles by remember { mutableStateOf(true) }
        var includeHeavyData by remember { mutableStateOf(false) }
        var skipIfUnchanged by remember { mutableStateOf(true) }
        var selectedIds by remember(apps) { mutableStateOf(apps.map { it.id }.toSet()) }
        var localBusy by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { if (!localBusy) showBackupAllDialog = false },
            containerColor = CraftSurfaceSolid,
            shape = RoundedCornerShape(25.dp),
            titleContentColor = CraftTextPrimary,
            textContentColor = CraftTextSecondary,
            title = { Text("Backup Mini-Apps", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 430.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Vault: ${backupDir.absolutePath}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MutedSage,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    // Layer 1: Small App State
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .craftDeepWell(cornerRadius = 12.dp)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Small App Data (localStorage)", style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = CraftTextPrimary)
                            Text("Saved settings & state (${formatFileSize(overview.totalSavedDataBytes)})", style = MaterialTheme.typography.labelSmall, color = CraftTextSecondary)
                        }
                        Switch(checked = includeState, onCheckedChange = { includeState = it }, colors = SwitchDefaults.colors(checkedThumbColor = MutedSageInk, checkedTrackColor = MutedSage))
                    }
                    // Layer 2: App Files (Apps/)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .craftDeepWell(cornerRadius = 12.dp)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("App Files (Apps/)", style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = CraftTextPrimary)
                            Text("HTML/JS/CSS & icons (${formatFileSize(overview.totalAppFoldersBytes)})", style = MaterialTheme.typography.labelSmall, color = CraftTextSecondary)
                        }
                        Switch(checked = includeAppFiles, onCheckedChange = { includeAppFiles = it }, colors = SwitchDefaults.colors(checkedThumbColor = MutedSageInk, checkedTrackColor = MutedSage))
                    }
                    // Layer 3: Heavy Data (Data/)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .craftDeepWell(cornerRadius = 12.dp)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Heavy Data (Data/)", style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = CraftTextPrimary)
                            Text("Pack Data/<app>/ inside .zip", style = MaterialTheme.typography.labelSmall, color = CraftTextSecondary)
                        }
                        Switch(checked = includeHeavyData, onCheckedChange = { includeHeavyData = it }, colors = SwitchDefaults.colors(checkedThumbColor = MutedSageInk, checkedTrackColor = MutedSage))
                    }
                    // Smart skip if unchanged
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { skipIfUnchanged = !skipIfUnchanged },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = skipIfUnchanged, onCheckedChange = { skipIfUnchanged = it }, colors = CheckboxDefaults.colors(checkedColor = MutedSage))
                        Text("Skip if nothing changed", style = MaterialTheme.typography.labelSmall, color = CraftTextSecondary)
                    }
                    // Multi-select header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Select Apps (${selectedIds.size}/${apps.size})", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = CraftTextPrimary)
                        TextButton(onClick = {
                            selectedIds = if (selectedIds.size == apps.size) emptySet() else apps.map { it.id }.toSet()
                        }) {
                            Text(if (selectedIds.size == apps.size) "None" else "All", color = StealthBlue, fontSize = 12.sp)
                        }
                    }
                    apps.forEach { app ->
                        val checked = app.id in selectedIds
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedIds = if (checked) selectedIds - app.id else selectedIds + app.id
                                }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { isChecked ->
                                    selectedIds = if (isChecked) selectedIds + app.id else selectedIds - app.id
                                },
                                colors = CheckboxDefaults.colors(checkedColor = MutedSage)
                            )
                            Text(
                                text = app.title,
                                style = MaterialTheme.typography.bodySmall,
                                color = CraftTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    // Fast Data_Mirror Sync button
                    OutlinedButton(
                        enabled = !localBusy,
                        onClick = {
                            localBusy = true
                            val chosenFolders = apps.filter { it.id in selectedIds && it.isFolderApp }.map { it.folderName }
                            uiScope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    MiniAppBackupManager.syncHeavyDataMirror(
                                        context,
                                        selectedFolderPath,
                                        chosenFolders
                                    )
                                }
                                localBusy = false
                                vaultVersion++
                                Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(1.dp, CraftBorder),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Sync Data/ -> Data_Mirror/ (Incremental)", fontSize = 12.sp, color = StealthBlue)
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        enabled = !localBusy && selectedIds.isNotEmpty(),
                        onClick = {
                            showBackupAllDialog = false
                            onRequestBackupAll(includeAppFiles, selectedIds.toSet(), includeState, includeHeavyData)
                        }
                    ) {
                        Text("Save As…", color = CraftTextSecondary)
                    }
                    CraftSatinButton(
                        enabled = !localBusy && selectedIds.isNotEmpty(),
                        onClick = {
                            localBusy = true
                            val chosenApps = apps.filter { it.id in selectedIds }
                            uiScope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    MiniAppBackupManager.exportSelectedBackupToDir(
                                        context = context,
                                        apps = chosenApps,
                                        rootDirPath = selectedFolderPath,
                                        includeState = includeState,
                                        includeAppFiles = includeAppFiles,
                                        includeHeavyData = includeHeavyData,
                                        skipIfUnchanged = skipIfUnchanged
                                    )
                                }
                                localBusy = false
                                vaultVersion++
                                showBackupAllDialog = false
                                Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                            }
                        },
                        modifier = Modifier.height(42.dp)
                    ) {
                        Text(
                            text = if (localBusy) "Saving…" else "Save to Vault",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = MutedSage,
                            modifier = Modifier.padding(horizontal = 14.dp)
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(enabled = !localBusy, onClick = { showBackupAllDialog = false }) {
                    Text("Cancel", color = CraftTextSecondary)
                }
            }
        )
    }

    if (showRestoreHubDialog) {
        var restoreBusy by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!restoreBusy) showRestoreHubDialog = false },
            containerColor = CraftSurfaceSolid,
            shape = RoundedCornerShape(25.dp),
            titleContentColor = CraftTextPrimary,
            textContentColor = CraftTextSecondary,
            title = { Text("Restore Backup", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Vault: ${backupDir.absolutePath}", style = MaterialTheme.typography.labelSmall, color = MutedSage, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (snapshots.isEmpty()) {
                        Text("No .zip snapshots in vault yet.", style = MaterialTheme.typography.bodySmall, color = CraftTextSecondary)
                    } else {
                        snapshots.forEach { snap ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .craftDeepWell(cornerRadius = 12.dp)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(snap.name, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), color = CraftTextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${formatShortTimestamp(snap.lastModified)} • ${formatFileSize(snap.sizeBytes)}", style = MaterialTheme.typography.labelSmall, color = CraftTextSecondary)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(
                                        enabled = !restoreBusy,
                                        onClick = {
                                            restoreBusy = true
                                            uiScope.launch {
                                                val res = withContext(Dispatchers.IO) {
                                                    MiniAppBackupManager.restoreFromFile(context, snap.file, selectedFolderPath)
                                                }
                                                restoreBusy = false
                                                if (res.success) {
                                                    onRefresh()
                                                    showRestoreHubDialog = false
                                                }
                                                Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    ) {
                                        Text("Restore", color = MutedSage, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    }
                                    IconButton(
                                        enabled = !restoreBusy,
                                        onClick = {
                                            restoreBusy = true
                                            uiScope.launch {
                                                withContext(Dispatchers.IO) {
                                                    MiniAppBackupManager.deleteBackupSnapshot(snap.file)
                                                }
                                                restoreBusy = false
                                                vaultVersion++
                                            }
                                        },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Default.DeleteForever, contentDescription = "Delete", tint = MatteCrimson, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                    OutlinedButton(
                        enabled = !restoreBusy,
                        onClick = {
                            restoreBusy = true
                            uiScope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    MiniAppBackupManager.restoreHeavyDataMirror(context, selectedFolderPath)
                                }
                                restoreBusy = false
                                Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(1.dp, CraftBorder),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Restore Data_Mirror/ -> Data/", fontSize = 12.sp, color = StealthBlue)
                    }
                }
            },
            confirmButton = {
                CraftSatinButton(
                    enabled = !restoreBusy,
                    onClick = {
                        showRestoreHubDialog = false
                        onRequestRestoreGlobal()
                    },
                    modifier = Modifier.height(42.dp)
                ) {
                    Text("Pick .zip File…", color = StealthBlue, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 14.dp))
                }
            },
            dismissButton = {
                TextButton(enabled = !restoreBusy, onClick = { showRestoreHubDialog = false }) {
                    Text("Close", color = CraftTextSecondary)
                }
            }
        )
    }

    if (showBackupFolderDialog) {
        var pathText by remember { mutableStateOf(backupDir.absolutePath) }
        var moveExisting by remember { mutableStateOf(true) }
        var moveBusy by remember { mutableStateOf(false) }
        val focusManager = LocalFocusManager.current
        val isTv = rememberIsAndroidTv()
        val pathTvEdit = rememberTvTextEditState()
        AlertDialog(
            onDismissRequest = { if (!moveBusy) showBackupFolderDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(25.dp),
            titleContentColor = CraftTextPrimary,
            textContentColor = CraftTextSecondary,
            title = { Text("Backup Vault Folder", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Keep backups outside MiniApps/ so uninstalling never deletes them.", style = MaterialTheme.typography.bodySmall, color = CraftTextSecondary)
                    androidx.compose.material3.OutlinedTextField(
                        value = pathText,
                        onValueChange = { pathText = it },
                        readOnly = pathTvEdit.readOnly,
                        singleLine = true,
                        enabled = !moveBusy,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (isTv) pathTvEdit.stopEditing()
                                else focusManager.clearFocus()
                            }
                        ),
                        label = { Text("Folder Path") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .tvKeyboardGate(pathTvEdit)
                            .tvDpadEscape(isTv, focusManager)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable(enabled = !moveBusy) { moveExisting = !moveExisting },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = moveExisting, enabled = !moveBusy, onCheckedChange = { moveExisting = it }, colors = CheckboxDefaults.colors(checkedColor = MutedSage))
                        Text("Move existing backups to new folder", style = MaterialTheme.typography.bodySmall, color = CraftTextPrimary)
                    }
                }
            },
            confirmButton = {
                CraftSatinButton(
                    enabled = !moveBusy,
                    onClick = {
                        moveBusy = true
                        uiScope.launch {
                            val (ok, msg) = withContext(Dispatchers.IO) {
                                MiniAppBackupManager.setBackupDir(context, pathText, moveExisting)
                            }
                            moveBusy = false
                            vaultVersion++
                            if (ok) showBackupFolderDialog = false
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        }
                    },
                    modifier = Modifier.height(42.dp)
                ) {
                    Text(if (moveBusy) "Moving…" else "Save Path", color = MutedSage, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 14.dp))
                }
            },
            dismissButton = {
                TextButton(enabled = !moveBusy, onClick = { showBackupFolderDialog = false }) {
                    Text("Cancel", color = CraftTextSecondary)
                }
            }
        )
    }

    if (showAutoBackupDialog) {
        var selectedMode by remember { mutableStateOf(autoCfg.mode) }
        var customHoursText by remember { mutableStateOf(autoCfg.customHours.toString()) }
        var retentionText by remember { mutableStateOf(autoCfg.retentionLimit.toString()) }
        val focusManager = LocalFocusManager.current
        val isTv = rememberIsAndroidTv()
        val customHoursTvEdit = rememberTvTextEditState()
        val retentionTvEdit = rememberTvTextEditState()
        AlertDialog(
            onDismissRequest = { showAutoBackupDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(25.dp),
            titleContentColor = CraftTextPrimary,
            textContentColor = CraftTextSecondary,
            title = { Text("Auto-Backup Schedule", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MiniAppBackupManager.ScheduleMode.entries.forEach { mode ->
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { selectedMode = mode },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            androidx.compose.material3.RadioButton(selected = selectedMode == mode, onClick = { selectedMode = mode })
                            Text(mode.label, color = CraftTextPrimary, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (selectedMode == MiniAppBackupManager.ScheduleMode.CUSTOM) {
                        androidx.compose.material3.OutlinedTextField(
                            value = customHoursText,
                            onValueChange = { customHoursText = it.filter { ch -> ch.isDigit() } },
                            readOnly = customHoursTvEdit.readOnly,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    if (isTv) customHoursTvEdit.stopEditing()
                                    else focusManager.clearFocus()
                                }
                            ),
                            label = { Text("Interval (hours)") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .tvKeyboardGate(customHoursTvEdit)
                                .tvDpadEscape(isTv, focusManager)
                        )
                    }
                    androidx.compose.material3.OutlinedTextField(
                        value = retentionText,
                        onValueChange = { retentionText = it.filter { ch -> ch.isDigit() } },
                        readOnly = retentionTvEdit.readOnly,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (isTv) retentionTvEdit.stopEditing()
                                else focusManager.clearFocus()
                            }
                        ),
                        label = { Text("Keep last N backups") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .tvKeyboardGate(retentionTvEdit)
                            .tvDpadEscape(isTv, focusManager)
                    )
                }
            },
            confirmButton = {
                CraftSatinButton(
                    onClick = {
                        val hours = customHoursText.toIntOrNull() ?: 24
                        val keep = retentionText.toIntOrNull() ?: 7
                        MiniAppBackupManager.saveAutoBackupConfig(context, selectedMode, hours, keep)
                        AutoBackupScheduler.schedule(context)
                        vaultVersion++
                        showAutoBackupDialog = false
                        Toast.makeText(context, "Auto-Backup: ${selectedMode.label} (keep $keep)", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.height(42.dp)
                ) {
                    Text("Save", color = MutedSage, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 16.dp))
                }
            },
            dismissButton = {
                TextButton(onClick = { showAutoBackupDialog = false }) {
                    Text("Cancel", color = CraftTextSecondary)
                }
            }
        )
    }
}

@Composable
private fun StorageBreakdownCard(
    overview: StorageOverview,
    isBusy: Boolean,
    onRefresh: () -> Unit
) {
    val savedData = overview.totalSavedDataBytes + overview.totalOrphanedDataBytes
    val folders = overview.totalAppFoldersBytes
    val heavyData = overview.totalHeavyDataBytes + overview.totalOrphanedHeavyBytes
    val mediaCache = overview.totalMediaCacheBytes
    val cache = overview.webViewCacheBytes + overview.legacyWebViewStorageBytes
    val total = (savedData + folders + heavyData + mediaCache + cache).coerceAtLeast(1L)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .craftSurface(cornerRadius = 25.dp)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "TOTAL RUNNER FOOTPRINT",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        letterSpacing = 0.8.sp
                    ),
                    color = CraftTextMuted
                )
                Text(
                    text = formatFileSize(overview.grandTotalBytes),
                    style = MaterialTheme.typography.displaySmall.copy(
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = CraftTextPrimary
                )
            }

            CraftIconAction(
                onClick = onRefresh,
                modifier = Modifier.testTag("storage_refresh_button")
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = MutedSage,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Refresh Storage",
                        tint = MutedSage,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Matte proportional bar (Zero glow)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(CraftDeepWell),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            val savedWeight = (savedData.toFloat() / total.toFloat()).coerceAtLeast(if (savedData > 0) 0.04f else 0f)
            val folderWeight = (folders.toFloat() / total.toFloat()).coerceAtLeast(if (folders > 0) 0.04f else 0f)
            val heavyWeight = (heavyData.toFloat() / total.toFloat()).coerceAtLeast(if (heavyData > 0) 0.04f else 0f)
            val mediaWeight = (mediaCache.toFloat() / total.toFloat()).coerceAtLeast(if (mediaCache > 0) 0.04f else 0f)
            val cacheWeight = (cache.toFloat() / total.toFloat()).coerceAtLeast(if (cache > 0) 0.04f else 0f)

            if (savedWeight > 0f) Box(modifier = Modifier.weight(savedWeight).height(8.dp).background(MutedSage))
            if (folderWeight > 0f) Box(modifier = Modifier.weight(folderWeight).height(8.dp).background(StealthBlue))
            if (heavyWeight > 0f) Box(modifier = Modifier.weight(heavyWeight).height(8.dp).background(Color(0xFF9E86D8)))
            if (mediaWeight > 0f) Box(modifier = Modifier.weight(mediaWeight).height(8.dp).background(BurntAmber))
            if (cacheWeight > 0f) Box(modifier = Modifier.weight(cacheWeight).height(8.dp).background(ChampagneGold))
        }

        // Legend Grid
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LegendDotItem(MutedSage, "Saved State", formatFileSize(savedData), Modifier.weight(1f))
                LegendDotItem(StealthBlue, "Apps Code", formatFileSize(folders), Modifier.weight(1f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LegendDotItem(Color(0xFF9E86D8), "Heavy Data/", formatFileSize(heavyData), Modifier.weight(1f))
                LegendDotItem(BurntAmber, "Media Cache", formatFileSize(mediaCache), Modifier.weight(1f))
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LegendDotItem(ChampagneGold, "WebView Cache", formatFileSize(cache), Modifier.weight(1f))
                Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun LegendDotItem(
    color: Color,
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .background(color, CircleShape)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = CraftTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold
            ),
            color = CraftTextPrimary
        )
    }
}

@Composable
private fun StorageSortPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .height(36.dp)
            .clip(shape)
            .background(if (selected) CraftSurfaceElevated else Color.Transparent, shape)
            .clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            ),
            color = if (selected) CraftTextPrimary else CraftTextSecondary,
            modifier = Modifier.align(Alignment.Center)
        )
        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 14.dp)
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .background(MutedSage, RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp))
            )
        }
    }
}

@Composable
private fun AppStorageRowCard(
    app: MiniAppItem,
    usage: MiniAppStorageUsage?,
    totalSavedBytes: Long,
    totalFoldersBytes: Long,
    showFolderShare: Boolean,
    onClick: () -> Unit
) {
    val savedBytes = usage?.totalSavedDataBytes ?: 0L
    val keyCount = usage?.localStorageKeyCount ?: 0
    val idbCount = usage?.idbDatabases?.size ?: 0
    val shareFraction = if (showFolderShare) {
        (app.folderTotalBytes.toFloat() / totalFoldersBytes.toFloat()).coerceIn(0f, 1f)
    } else {
        if (savedBytes > 0L) (savedBytes.toFloat() / totalSavedBytes.toFloat()).coerceIn(0f, 1f) else 0f
    }

    val iconBmp = rememberMiniAppIcon(app.iconPath)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .craftSurface(cornerRadius = 22.dp)
            .tvFocusHighlight(cornerRadius = 22.dp)
            .clickable(onClick = onClick)
            .padding(14.dp)
            .testTag("storage_app_row_${app.storageId}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (iconBmp != null) {
            Image(
                bitmap = iconBmp,
                contentDescription = "${app.title} icon",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, CraftBorderSubtle, RoundedCornerShape(12.dp))
            )
        } else {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MutedSageTint),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Code,
                    contentDescription = null,
                    tint = MutedSage,
                    modifier = Modifier.size(19.dp)
                )
            }
        }

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = app.title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = CraftTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                val appTotalBytes = savedBytes + app.folderTotalBytes + (usage?.heavyDataBytes ?: 0L)
                Text(
                    text = formatFileSize(appTotalBytes),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold),
                    color = MutedSage
                )
            }
            val heavyBytes = usage?.heavyDataBytes ?: 0L
            Text(
                text = buildString {
                    append("State ${formatFileSize(savedBytes)} • App ${formatFileSize(app.folderTotalBytes)}")
                    if (heavyBytes > 0L) append(" • Data ${formatFileSize(heavyBytes)}")
                    if (keyCount > 0) append(" • ${keyCount}k")
                    if (idbCount > 0) append(" • ${idbCount}db")
                },
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                color = CraftTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Locked Matte Circular Progress Ring for percentage share readout
        CircularShareRing(
            fraction = shareFraction,
            ringColor = if (showFolderShare) StealthBlue else MutedSage,
            size = 42.dp,
            strokeWidth = 3.5.dp
        )
    }
}

/**
 * Per-MiniApp Data Inspector, Source Rename, Clear Data, Backup/Restore, and Folder Delete Sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppDataManageSheet(
    app: MiniAppItem,
    usage: MiniAppStorageUsage?,
    keys: List<StorageKeyEntry>,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onRenameApp: () -> Unit,
    onLoadKeys: () -> Unit,
    onDeleteSingleKey: (String) -> Unit,
    onClearAppData: () -> Unit,
    onQuickBackup: (includeAppFiles: Boolean) -> Unit,
    onExportBackupPicker: (includeAppFiles: Boolean) -> Unit,
    onExportShareMiniApp: () -> Unit = {},
    onRestoreBackup: () -> Unit,
    onDeleteMiniApp: (alsoClearSavedData: Boolean) -> Unit,
    trustLocalByDefault: Boolean = false,
    bridgePermissions: Map<BridgePermissionGroup, BridgePermissionDecision> = emptyMap(),
    onSetBridgePermission: (BridgePermissionGroup, BridgePermissionDecision) -> Unit = { _, _ -> },
    updateCandidate: UpdateCandidate? = null,
    isCheckingUpdates: Boolean = false,
    isUpdateBusy: Boolean = false,
    onCheckAppUpdate: () -> Unit = {},
    onShareUpdateDiff: (UpdateCandidate) -> Unit = {},
    onApplyUpdate: (UpdateCandidate) -> Unit = {}
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showKeysInspector by remember { mutableStateOf(false) }
    var showPermissions by remember(app.storageId) { mutableStateOf(false) }
    var showBackupOptions by remember { mutableStateOf(false) }
    var askClearInline by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(app.storageId) {
        onLoadKeys()
    }

    val savedBytes = usage?.totalSavedDataBytes ?: 0L
    val lsBytes = usage?.localStorageBytes ?: 0L
    val lsKeysCount = usage?.localStorageKeyCount ?: keys.size
    val idbBytes = usage?.idbBytes ?: 0L
    val idbCount = usage?.idbDatabases?.size ?: 0

    val iconBmp = rememberMiniAppIcon(app.iconPath)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = CraftSurfaceSolid,
        shape = RoundedCornerShape(topStart = 25.dp, topEnd = 25.dp),
        scrimColor = Color.Black.copy(alpha = 0.78f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // App Header + Rename Source trigger
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (iconBmp != null) {
                    Image(
                        bitmap = iconBmp,
                        contentDescription = "${app.title} icon",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .border(1.dp, CraftBorder, RoundedCornerShape(14.dp))
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MutedSageTint)
                            .border(1.dp, MutedSage.copy(alpha = 0.35f), RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Code,
                            contentDescription = null,
                            tint = MutedSage,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = app.title,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = CraftTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = app.appRootPath,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        color = CraftTextMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                CraftIconAction(
                    onClick = onRenameApp,
                    modifier = Modifier.testTag("sheet_rename_app_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.DriveFileRenameOutline,
                        contentDescription = "Rename source & title",
                        tint = StealthBlue,
                        modifier = Modifier.size(18.dp)
                    )
                }

                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Clear,
                        contentDescription = "Close",
                        tint = CraftTextSecondary
                    )
                }
            }

            // 2-Column Sunken Metrics
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .craftDeepWell(cornerRadius = 18.dp, borderColor = MutedSage.copy(alpha = 0.35f))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "SAVED DATA",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold
                        ),
                        color = MutedSage
                    )
                    Text(
                        text = formatFileSize(savedBytes),
                        style = MaterialTheme.typography.displaySmall.copy(
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = CraftTextPrimary
                    )
                    Text(
                        text = "$lsKeysCount keys (${formatFileSize(lsBytes)})" +
                            if (idbCount > 0) " • $idbCount DB (${formatFileSize(idbBytes)})" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = CraftTextSecondary
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .craftDeepWell(cornerRadius = 18.dp, borderColor = StealthBlue.copy(alpha = 0.35f))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = if (app.isFolderApp) "APP FOLDER" else "HTML FILE",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold
                        ),
                        color = StealthBlue
                    )
                    Text(
                        text = formatFileSize(app.folderTotalBytes),
                        style = MaterialTheme.typography.displaySmall.copy(
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = CraftTextPrimary
                    )
                    Text(
                        text = "${app.fileCount} ${if (app.fileCount == 1) "file" else "files"} on storage",
                        style = MaterialTheme.typography.labelSmall,
                        color = CraftTextSecondary
                    )
                }
            }

            // Expandable Saved Keys Inspector
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .craftDeepWell(cornerRadius = 18.dp, borderColor = CraftBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showKeysInspector = !showKeysInspector }
                        .padding(14.dp)
                        .testTag("toggle_keys_inspector"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Key,
                            contentDescription = null,
                            tint = MutedSage,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Inspect Saved Keys ($lsKeysCount)",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                            color = CraftTextPrimary
                        )
                    }
                    Icon(
                        imageVector = if (showKeysInspector) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = "Toggle Keys Inspector",
                        tint = CraftTextSecondary
                    )
                }

                AnimatedVisibility(visible = showKeysInspector) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FadingEdgeDivider()
                        if (keys.isEmpty()) {
                            Text(
                                text = "No isolated localStorage keys saved yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = CraftTextSecondary,
                                modifier = Modifier.padding(vertical = 6.dp)
                            )
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 210.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                items(keys, key = { it.key }) { entry ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(CraftSurfaceSolid)
                                            .border(1.dp, CraftBorderSubtle, RoundedCornerShape(12.dp))
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = entry.key,
                                                    style = MaterialTheme.typography.labelMedium.copy(
                                                        fontWeight = FontWeight.Bold,
                                                        fontFamily = JetBrainsMonoFontFamily
                                                    ),
                                                    color = MutedSage,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                Text(
                                                    text = formatFileSize(entry.sizeBytes),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = StealthBlue
                                                )
                                            }
                                            Text(
                                                text = entry.valuePreview.ifBlank { "(empty)" },
                                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                                color = CraftTextSecondary,
                                                fontSize = 11.sp,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        IconButton(
                                            onClick = { onDeleteSingleKey(entry.key) },
                                            modifier = Modifier.size(34.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Clear,
                                                contentDescription = "Delete key ${entry.key}",
                                                tint = MatteCrimson,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (usage != null && usage.idbDatabases.isNotEmpty()) {
                            Text(
                                text = "INDEXEDDB DATABASES",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = StealthBlue
                            )
                            usage.idbDatabases.forEach { db ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(CraftSurfaceSolid)
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = db.name,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                        color = CraftTextPrimary
                                    )
                                    Text(
                                        text = formatFileSize(db.sizeBytes),
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = StealthBlue
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Optional Per-App GitHub Releases Update Section (only when miniapp.json has a valid `repo`)
            val appUpdateSpec = remember(app.appRootPath, app.isFolderApp, app.lastModified) {
                MiniAppUpdater.readUpdateSpec(app)
            }
            if (appUpdateSpec != null) {
                val appContext = LocalContext.current
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .craftDeepWell(
                            cornerRadius = 18.dp,
                            borderColor = if (updateCandidate != null) BurntAmber.copy(alpha = 0.5f) else CraftBorder
                        )
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.SystemUpdateAlt,
                                contentDescription = null,
                                tint = if (updateCandidate != null) BurntAmber else MutedSage,
                                modifier = Modifier.size(18.dp)
                            )
                            Column {
                                Text(
                                    text = "GITHUB UPDATE",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.8.sp
                                    ),
                                    color = if (updateCandidate != null) BurntAmber else MutedSage
                                )
                                val subtitle = if (updateCandidate != null) {
                                    val sizeLabel = if (updateCandidate.match.asset.sizeBytes > 0L) {
                                        " • ${formatFileSize(updateCandidate.match.asset.sizeBytes)}"
                                    } else {
                                        ""
                                    }
                                    "${updateCandidate.installedVersion ?: "current"} → ${updateCandidate.match.version}$sizeLabel"
                                } else {
                                    "${appUpdateSpec.repo}${appUpdateSpec.version?.let { " • v$it" }.orEmpty()}"
                                }
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (updateCandidate != null) BurntAmber else CraftTextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        CraftUtilityButton(
                            onClick = onCheckAppUpdate,
                            enabled = !isBusy && !isCheckingUpdates && !isUpdateBusy,
                            cornerRadius = 9.dp,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .height(34.dp)
                                .testTag("app_check_update_button")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (isCheckingUpdates) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(12.dp),
                                        strokeWidth = 2.dp,
                                        color = MutedSage
                                    )
                                }
                                Text(
                                    text = "Check",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MutedSage
                                )
                            }
                        }
                    }

                    if (updateCandidate != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (updateCandidate.match.htmlUrl.isNotBlank()) {
                                CraftUtilityButton(
                                    onClick = { MiniAppUpdater.openReleaseNotes(appContext, updateCandidate.match.htmlUrl) },
                                    enabled = !isUpdateBusy,
                                    cornerRadius = 9.dp,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .height(36.dp)
                                        .testTag("app_update_notes_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                        contentDescription = "Release notes",
                                        tint = StealthBlue,
                                        modifier = Modifier
                                            .padding(horizontal = 10.dp)
                                            .size(15.dp)
                                    )
                                }
                            }
                            CraftUtilityButton(
                                onClick = { onShareUpdateDiff(updateCandidate) },
                                enabled = !isUpdateBusy,
                                cornerRadius = 9.dp,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .height(36.dp)
                                    .testTag("app_update_share_diff_button")
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Share,
                                        contentDescription = null,
                                        tint = CraftTextPrimary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "Share Diff",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = CraftTextPrimary,
                                        maxLines = 1
                                    )
                                }
                            }
                            CraftSatinButton(
                                onClick = { onApplyUpdate(updateCandidate) },
                                enabled = !isUpdateBusy,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .height(36.dp)
                                    .testTag("app_update_apply_button")
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    if (isUpdateBusy) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(13.dp),
                                            strokeWidth = 2.dp,
                                            color = MutedSage
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.Download,
                                            contentDescription = null,
                                            tint = MutedSage,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                    Text(
                                        text = when {
                                            isUpdateBusy -> "Working…"
                                            updateCandidate.isStaged -> "Apply Update"
                                            else -> "Update"
                                        },
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = MutedSage,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Collapsible Per-MiniApp Bridge & WebView Permissions (collapsed by default)
            val allowedPermCount = remember(bridgePermissions, trustLocalByDefault) {
                BridgePermissionGroup.entries.count { group ->
                    val decision = bridgePermissions[group] ?: BridgePermissionDecision.UNSET
                    BridgeSecurityPolicy.isEffectivelyAllowed(decision, trustLocalByDefault, group)
                }
            }
            val blockedPermCount = remember(bridgePermissions) {
                BridgePermissionGroup.entries.count { group ->
                    bridgePermissions[group] == BridgePermissionDecision.DENY
                }
            }
            val permSummary = if (blockedPermCount > 0) {
                "$allowedPermCount allowed • $blockedPermCount blocked"
            } else {
                "$allowedPermCount / ${BridgePermissionGroup.entries.size} allowed"
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .craftDeepWell(cornerRadius = 18.dp, borderColor = CraftBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showPermissions = !showPermissions }
                        .padding(14.dp)
                        .testTag("toggle_permissions_section"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Security,
                            contentDescription = null,
                            tint = if (blockedPermCount > 0) BurntAmber else MutedSage,
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            Text(
                                text = "PERMISSIONS",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.8.sp
                                ),
                                color = MutedSage
                            )
                            Text(
                                text = permSummary,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (blockedPermCount > 0) BurntAmber else CraftTextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Icon(
                        imageVector = if (showPermissions) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = "Toggle Permissions",
                        tint = CraftTextSecondary
                    )
                }

                AnimatedVisibility(visible = showPermissions) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp)
                            .padding(bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BridgePermissionGroup.entries.forEach { group ->
                            val decision = bridgePermissions[group] ?: BridgePermissionDecision.UNSET
                            val checked = BridgeSecurityPolicy.isEffectivelyAllowed(decision, trustLocalByDefault, group)
                            val statusLabel = BridgeSecurityPolicy.formatPermissionStatusLabel(decision, trustLocalByDefault, group)
                            val icon = when (group) {
                                BridgePermissionGroup.FILES -> Icons.Default.Key
                                BridgePermissionGroup.MEDIA -> Icons.Default.PhotoLibrary
                                BridgePermissionGroup.CLIPBOARD -> Icons.Default.ContentPaste
                                BridgePermissionGroup.CAMERA -> Icons.Default.Videocam
                                BridgePermissionGroup.MICROPHONE -> Icons.Default.Mic
                                BridgePermissionGroup.LOCATION -> Icons.Default.LocationOn
                                BridgePermissionGroup.NETWORK -> if (checked) Icons.Default.Wifi else Icons.Default.WifiOff
                                BridgePermissionGroup.TERMUX -> Icons.Default.Terminal
                                BridgePermissionGroup.SHIZUKU -> Icons.Default.Security
                                BridgePermissionGroup.PLUGINS -> Icons.Default.Extension
                                BridgePermissionGroup.APPS -> Icons.Default.Apps
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .tvFocusHighlight(cornerRadius = 12.dp)
                                    .clickable {
                                        val next = if (checked) BridgePermissionDecision.DENY else BridgePermissionDecision.ALLOW
                                        onSetBridgePermission(group, next)
                                    }
                                    .padding(vertical = 4.dp, horizontal = 2.dp)
                                    .testTag("perm_toggle_${group.prefSuffix}"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = if (checked) MutedSage else CraftTextSecondary,
                                    modifier = Modifier.size(19.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = group.displayName,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = CraftTextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = statusLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = when (decision) {
                                            BridgePermissionDecision.DENY -> MatteCrimson
                                            BridgePermissionDecision.ALLOW -> MutedSage
                                            BridgePermissionDecision.UNSET -> {
                                                if (trustLocalByDefault || group.defaultAllowWhenUnset) MutedSage
                                                else CraftTextMuted
                                            }
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Switch(
                                    checked = checked,
                                    onCheckedChange = { allow ->
                                        val next = if (allow) BridgePermissionDecision.ALLOW else BridgePermissionDecision.DENY
                                        onSetBridgePermission(group, next)
                                    },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = MutedSageInk,
                                        checkedTrackColor = MutedSage,
                                        uncheckedThumbColor = CraftTextSecondary,
                                        uncheckedTrackColor = CraftSurfaceElevated,
                                        uncheckedBorderColor = CraftBorder
                                    )
                                )
                            }
                        }
                    }
                }
            }

            // One-tap Export / Share as .miniapp (app files only — excludes private user data)
            CraftUtilityButton(
                onClick = onExportShareMiniApp,
                enabled = !isBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("app_export_miniapp_button")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        tint = MutedSage,
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(
                            text = "Export / Share (.miniapp)",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = CraftTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "App files only • excludes saved data & tokens",
                            style = MaterialTheme.typography.labelSmall,
                            color = CraftTextSecondary,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Backup & Restore Actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CraftSatinButton(
                    onClick = { showBackupOptions = true },
                    enabled = !isBusy,
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                        .testTag("app_backup_button")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.Backup, contentDescription = null, tint = MutedSage, modifier = Modifier.size(18.dp))
                        Text("Backup", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold), color = CraftTextPrimary)
                    }
                }

                CraftUtilityButton(
                    onClick = onRestoreBackup,
                    enabled = !isBusy,
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                        .testTag("app_restore_button")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.Restore, contentDescription = null, tint = StealthBlue, modifier = Modifier.size(18.dp))
                        Text("Restore", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold), color = CraftTextPrimary)
                    }
                }
            }

            // Clear Saved Data with Inline Ask confirm
            if (!askClearInline) {
                CraftSatinButton(
                    onClick = { askClearInline = true },
                    enabled = !isBusy,
                    topColor = BurntAmberSatinTop,
                    bottomColor = BurntAmberSatinBottom,
                    borderColor = BurntAmber.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .testTag("app_clear_data_button")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.CleaningServices, contentDescription = null, tint = BurntAmber, modifier = Modifier.size(18.dp))
                        Text(
                            text = "Clear Saved Data (${formatFileSize(savedBytes)})",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = CraftTextPrimary
                        )
                    }
                }
            } else {
                InlineAskConfirmBar(
                    prompt = "Erase $lsKeysCount keys (${formatFileSize(savedBytes)})? HTML files stay safe.",
                    confirmLabel = "Clear",
                    confirmColor = BurntAmber,
                    onKeep = { askClearInline = false },
                    onConfirm = {
                        askClearInline = false
                        onClearAppData()
                    },
                    modifier = Modifier.testTag("confirm_clear_app_data_button")
                )
            }

            FadingEdgeDivider()

            // Danger Zone: Delete Mini-App & Source Folder
            CraftSatinButton(
                onClick = { showDeleteConfirm = true },
                enabled = !isBusy,
                topColor = MatteCrimsonSurface,
                bottomColor = CraftDeepWell,
                borderColor = MatteCrimsonBorder,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("app_delete_folder_button")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.FolderDelete, contentDescription = null, tint = MatteCrimson, modifier = Modifier.size(19.dp))
                    Text(
                        text = if (app.isFolderApp) "Delete Mini-App & Folder" else "Delete Mini-App File",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = MatteCrimson
                    )
                }
            }
        }
    }

    // Backup Options Dialog
    if (showBackupOptions) {
        var includeAppFiles by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { showBackupOptions = false },
            containerColor = CraftSurfaceSolid,
            shape = RoundedCornerShape(25.dp),
            titleContentColor = CraftTextPrimary,
            textContentColor = CraftTextSecondary,
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Backup, contentDescription = null, tint = MutedSage)
                    Text("Backup '${app.title}'", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Export this mini-app's saved data (${formatFileSize(savedBytes)}) as a standard .zip backup.",
                        style = MaterialTheme.typography.bodySmall,
                        color = CraftTextSecondary
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .craftDeepWell(cornerRadius = 14.dp)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (app.isFolderApp) "Include App Folder" else "Include HTML File",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = CraftTextPrimary
                            )
                            Text(
                                text = "Full backup with code & assets (${formatFileSize(app.folderTotalBytes)})",
                                style = MaterialTheme.typography.labelSmall,
                                color = CraftTextSecondary
                            )
                        }
                        Switch(
                            checked = includeAppFiles,
                            onCheckedChange = { includeAppFiles = it },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = MutedSageInk,
                                checkedTrackColor = MutedSage
                            )
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            showBackupOptions = false
                            onQuickBackup(includeAppFiles)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(1.dp, CraftBorder),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = CraftTextPrimary),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.SaveAlt, contentDescription = null, modifier = Modifier.size(16.dp), tint = MutedSage)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Quick Save to Backup Vault",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            },
            confirmButton = {
                CraftSatinButton(
                    onClick = {
                        showBackupOptions = false
                        onExportBackupPicker(includeAppFiles)
                    },
                    modifier = Modifier.height(42.dp)
                ) {
                    Text(
                        text = "Save .zip As…",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = MutedSage,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showBackupOptions = false }) {
                    Text("Cancel", color = CraftTextSecondary)
                }
            }
        )
    }

    // Delete Mini-App & Folder Confirmation Dialog
    if (showDeleteConfirm) {
        var alsoClearData by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            containerColor = CraftSurfaceSolid,
            shape = RoundedCornerShape(25.dp),
            titleContentColor = CraftTextPrimary,
            textContentColor = CraftTextSecondary,
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.DeleteForever, contentDescription = null, tint = MatteCrimson)
                    Text(
                        text = if (app.isFolderApp) "Delete Mini-App Folder?" else "Delete Mini-App File?",
                        fontWeight = FontWeight.Bold,
                        color = MatteCrimson
                    )
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = if (app.isFolderApp) {
                            "Permanently deletes the entire folder (${app.fileCount} files, ${formatFileSize(app.folderTotalBytes)}) from storage:"
                        } else {
                            "Permanently deletes this HTML file (${formatFileSize(app.folderTotalBytes)}) from storage:"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = CraftTextSecondary
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .craftDeepWell(cornerRadius = 12.dp, borderColor = MatteCrimsonBorder)
                            .padding(10.dp)
                    ) {
                        Text(
                            text = app.appRootPath,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                            color = MatteCrimson
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { alsoClearData = !alsoClearData },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = alsoClearData,
                            onCheckedChange = { alsoClearData = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = MatteCrimson,
                                uncheckedColor = CraftTextSecondary,
                                checkmarkColor = CraftTextPrimary
                            )
                        )
                        Text(
                            text = "Also delete saved data (${formatFileSize(savedBytes)})",
                            style = MaterialTheme.typography.bodySmall,
                            color = CraftTextPrimary
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirm = false
                        onDeleteMiniApp(alsoClearData)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MatteCrimson, contentColor = CraftTextPrimary),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.testTag("confirm_delete_miniapp_button")
                ) {
                    Text("Delete Permanently", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel", color = CraftTextSecondary)
                }
            }
        )
    }
}
