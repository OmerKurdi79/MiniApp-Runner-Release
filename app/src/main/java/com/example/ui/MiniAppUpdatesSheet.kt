package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.formatFileSize
import com.example.ui.theme.BurntAmber
import com.example.ui.theme.BurntAmberSatinBottom
import com.example.ui.theme.BurntAmberSatinTop
import com.example.ui.theme.CraftBorder
import com.example.ui.theme.CraftBorderSubtle
import com.example.ui.theme.CraftSurfaceElevated
import com.example.ui.theme.CraftTextMuted
import com.example.ui.theme.CraftTextPrimary
import com.example.ui.theme.CraftTextSecondary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MutedSage
import com.example.ui.theme.MutedSageInk
import com.example.ui.theme.StealthBlue
import com.example.update.MiniAppUpdater
import com.example.update.StagedSafetyReport
import com.example.update.UpdateCandidate
import com.example.update.UpdateCheckSchedule
import com.example.update.UpdateSafetyWarningType

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MiniAppUpdatesSheet(
    updatableAppCount: Int,
    candidates: List<UpdateCandidate>,
    isChecking: Boolean,
    busyAppStorageId: String?,
    isUpdatingAll: Boolean,
    schedule: UpdateCheckSchedule,
    lastCheckAtMs: Long,
    onDismiss: () -> Unit,
    onCheckAll: () -> Unit,
    onUpdateAll: () -> Unit,
    onShareDiff: (UpdateCandidate) -> Unit,
    onApplyUpdate: (UpdateCandidate) -> Unit,
    onSelectSchedule: (UpdateCheckSchedule) -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val anyBusy = isChecking || isUpdatingAll || busyAppStorageId != null

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "MiniApp Updates",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = CraftTextPrimary
                    )
                    val subtitle = when {
                        isChecking -> "Checking GitHub releases…"
                        candidates.isNotEmpty() -> "${candidates.size} update${if (candidates.size == 1) "" else "s"} available • $updatableAppCount tracked"
                        lastCheckAtMs > 0L -> "$updatableAppCount tracked • Checked ${formatRelativeTime(lastCheckAtMs)}"
                        else -> "$updatableAppCount tracked from GitHub Releases"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (candidates.isNotEmpty()) BurntAmber else CraftTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                CraftUtilityButton(
                    onClick = onCheckAll,
                    enabled = !anyBusy && updatableAppCount > 0,
                    cornerRadius = 10.dp,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .height(36.dp)
                        .testTag("updates_check_all_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isChecking) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = MutedSage
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Check all updates",
                                tint = MutedSage,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Text(
                            text = "Check All",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MutedSage
                        )
                    }
                }
            }

            // Quiet check-only auto-check schedule selector (Off by default)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .craftDeepWell(cornerRadius = 16.dp, borderColor = CraftBorderSubtle)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "AUTO-CHECK (CHECK ONLY)",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.7.sp
                    ),
                    color = CraftTextSecondary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    UpdateCheckSchedule.entries.forEach { option ->
                        val selected = option == schedule
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (selected) MutedSage.copy(alpha = 0.18f) else CraftSurfaceElevated
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (selected) MutedSage.copy(alpha = 0.65f) else CraftBorderSubtle,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .clickable(enabled = !anyBusy) { onSelectSchedule(option) }
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                                .testTag("update_schedule_${option.prefValue}"),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = option.label,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                ),
                                color = if (selected) MutedSage else CraftTextSecondary
                            )
                        }
                    }
                }
                Text(
                    text = "Never installs updates automatically. Posts a quiet notification when a new release is found.",
                    style = MaterialTheme.typography.labelSmall,
                    color = CraftTextMuted
                )
            }

            // Update All primary button when multiple updates exist
            if (candidates.size > 1) {
                CraftSatinButton(
                    onClick = onUpdateAll,
                    enabled = !anyBusy,
                    topColor = BurntAmberSatinTop,
                    bottomColor = BurntAmberSatinBottom,
                    borderColor = BurntAmber.copy(alpha = 0.5f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .testTag("updates_apply_all_button")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (isUpdatingAll) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = BurntAmber
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.SystemUpdateAlt,
                                contentDescription = null,
                                tint = BurntAmber,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Text(
                            text = if (isUpdatingAll) "Updating…" else "Update All (${candidates.size})",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = CraftTextPrimary
                        )
                    }
                }
            }

            // Update candidates or clean empty state
            if (candidates.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .craftDeepWell(cornerRadius = 16.dp, borderColor = CraftBorderSubtle)
                        .padding(vertical = 22.dp, horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MutedSage,
                        modifier = Modifier.size(24.dp)
                    )
                    Text(
                        text = if (isChecking) "Checking releases…" else "All tracked MiniApps are up to date",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = CraftTextPrimary
                    )
                    Text(
                        text = "Your local MiniApps without a GitHub repo are untouched.",
                        style = MaterialTheme.typography.labelSmall,
                        color = CraftTextMuted
                    )
                }
            } else {
                candidates.forEach { candidate ->
                    val isItemBusy = busyAppStorageId == candidate.app.storageId || isUpdatingAll
                    UpdateCandidateRow(
                        candidate = candidate,
                        isBusy = isItemBusy,
                        globalDisabled = anyBusy && !isItemBusy,
                        onOpenReleaseNotes = {
                            MiniAppUpdater.openReleaseNotes(context, candidate.match.htmlUrl)
                        },
                        onShareDiff = { onShareDiff(candidate) },
                        onApplyUpdate = { onApplyUpdate(candidate) }
                    )
                }
            }
        }
    }
}

@Composable
private fun UpdateCandidateRow(
    candidate: UpdateCandidate,
    isBusy: Boolean,
    globalDisabled: Boolean,
    onOpenReleaseNotes: () -> Unit,
    onShareDiff: () -> Unit,
    onApplyUpdate: () -> Unit
) {
    val enabled = !isBusy && !globalDisabled
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .craftDeepWell(cornerRadius = 16.dp, borderColor = CraftBorder)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = candidate.app.title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = CraftTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val verText = "${candidate.installedVersion ?: "current"} → ${candidate.match.version}"
                val sizeText = if (candidate.match.asset.sizeBytes > 0L) {
                    " • ${formatFileSize(candidate.match.asset.sizeBytes)}"
                } else {
                    ""
                }
                Text(
                    text = verText + sizeText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = BurntAmber,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = candidate.spec.repo,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = CraftTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (candidate.match.htmlUrl.isNotBlank()) {
                CraftUtilityButton(
                    onClick = onOpenReleaseNotes,
                    enabled = enabled,
                    cornerRadius = 9.dp,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .height(34.dp)
                        .testTag("update_release_notes_${candidate.app.storageId}")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = "Release notes",
                            tint = StealthBlue,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Notes",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = StealthBlue
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CraftUtilityButton(
                onClick = onShareDiff,
                enabled = enabled,
                cornerRadius = 10.dp,
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .height(38.dp)
                    .testTag("update_share_diff_${candidate.app.storageId}")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        tint = CraftTextPrimary,
                        modifier = Modifier.size(15.dp)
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
                onClick = onApplyUpdate,
                enabled = enabled,
                modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .height(38.dp)
                    .testTag("update_apply_${candidate.app.storageId}")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = MutedSage
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = null,
                            tint = MutedSage,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    Text(
                        text = when {
                            isBusy -> "Working…"
                            candidate.isStaged -> "Apply Update"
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

@Composable
fun UpdateSafetyWarningDialog(
    appName: String,
    report: StagedSafetyReport,
    onDismiss: () -> Unit,
    onConfirmProceed: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(25.dp),
        titleContentColor = CraftTextPrimary,
        textContentColor = CraftTextSecondary,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = BurntAmber
                )
                Text(
                    text = "Update Warning",
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "The downloaded update for \"$appName\" triggered the following check${if (report.warnings.size == 1) "" else "s"}:",
                    style = MaterialTheme.typography.bodySmall,
                    color = CraftTextSecondary
                )
                report.warnings.forEach { warning ->
                    val label = when (warning.type) {
                        UpdateSafetyWarningType.REPO_CHANGED -> "REPO CHANGED"
                        UpdateSafetyWarningType.REPO_REMOVED -> "REPO REMOVED"
                        UpdateSafetyWarningType.VIRTUAL_ORIGIN_CHANGED -> "ORIGIN CHANGED"
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .craftDeepWell(cornerRadius = 12.dp, borderColor = BurntAmber.copy(alpha = 0.5f))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Bold
                            ),
                            color = BurntAmber
                        )
                        Text(
                            text = warning.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = CraftTextPrimary
                        )
                    }
                }
                Text(
                    text = "Your saved permissions remain unchanged. Only proceed if you trust this release.",
                    style = MaterialTheme.typography.labelSmall,
                    color = CraftTextMuted
                )
            }
        },
        confirmButton = {
            CraftSatinButton(
                onClick = onConfirmProceed,
                topColor = BurntAmberSatinTop,
                bottomColor = BurntAmberSatinBottom,
                borderColor = BurntAmber.copy(alpha = 0.6f),
                modifier = Modifier
                    .height(40.dp)
                    .testTag("update_warning_proceed_button")
            ) {
                Text(
                    text = "Apply Anyway",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = BurntAmber,
                    modifier = Modifier.padding(horizontal = 14.dp)
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("update_warning_cancel_button")
            ) {
                Text("Cancel", color = CraftTextSecondary)
            }
        }
    )
}

private fun formatRelativeTime(timestampMs: Long): String {
    val diffMs = (System.currentTimeMillis() - timestampMs).coerceAtLeast(0L)
    val minutes = diffMs / 60_000L
    val hours = minutes / 60L
    val days = hours / 24L
    return when {
        minutes < 1L -> "just now"
        minutes < 60L -> "${minutes}m ago"
        hours < 24L -> "${hours}h ago"
        else -> "${days}d ago"
    }
}
