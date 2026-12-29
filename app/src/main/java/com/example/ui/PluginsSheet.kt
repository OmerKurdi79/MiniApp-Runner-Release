package com.example.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.example.PluginUiItem
import com.example.plugin.PluginManager
import com.example.plugin.PluginTrustStatus
import com.example.ui.theme.BurntAmber
import com.example.ui.theme.BurntAmberSatinBottom
import com.example.ui.theme.BurntAmberSatinTop
import com.example.ui.theme.CraftBorder
import com.example.ui.theme.CraftBorderSubtle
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
import com.example.ui.theme.StealthBlue
import com.example.util.openSettingsSafely
import com.example.util.tvFocusHighlight

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginsModalSheet(
    plugins: List<PluginUiItem>,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onApprovePlugin: (PluginUiItem) -> Unit,
    onRevokePlugin: (PluginUiItem) -> Unit,
    onStopPlugin: (PluginUiItem) -> Unit,
    onSetActivePlugin: (id: String, packageName: String) -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var pendingApprove by remember { mutableStateOf<PluginUiItem?>(null) }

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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Headless Plugins",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = CraftTextPrimary
                    )
                    Text(
                        text = "Approve, switch, stop, or remove installed plugin APKs.",
                        style = MaterialTheme.typography.bodySmall,
                        color = CraftTextSecondary
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    CraftIconAction(
                        onClick = onRefresh,
                        iconSize = 36.dp,
                        borderColor = CraftBorderSubtle,
                        modifier = Modifier.testTag("plugins_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh plugins",
                            tint = MutedSage,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .tvFocusHighlight(cornerRadius = 12.dp)
                            .testTag("plugins_close_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Clear,
                            contentDescription = "Close plugins",
                            tint = CraftTextSecondary
                        )
                    }
                }
            }

            FadingEdgeDivider()

            if (plugins.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .craftDeepWell(cornerRadius = 16.dp, borderColor = CraftBorderSubtle)
                        .padding(horizontal = 16.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Default.Extension,
                        contentDescription = null,
                        tint = CraftTextMuted,
                        modifier = Modifier.size(28.dp)
                    )
                    Text(
                        text = "No plugins installed",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = CraftTextPrimary
                    )
                    Text(
                        text = "Install a compatible headless plugin APK and tap Refresh to review and approve it here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = CraftTextMuted
                    )
                }
            } else {
                plugins.forEach { item ->
                    PluginItemCard(
                        item = item,
                        onApproveClick = { pendingApprove = item },
                        onRevokeClick = { onRevokePlugin(item) },
                        onStopClick = { onStopPlugin(item) },
                        onSetActiveClick = { onSetActivePlugin(item.info.id, item.info.packageName) },
                        onUninstallClick = { launchPluginUninstall(context, item.info.packageName) }
                    )
                }
            }
        }
    }

    val confirmTarget = pendingApprove
    if (confirmTarget != null) {
        val isChanged = confirmTarget.trustStatus == PluginTrustStatus.SIGNATURE_CHANGED
        AlertDialog(
            onDismissRequest = { pendingApprove = null },
            containerColor = CraftSurfaceSolid,
            titleContentColor = CraftTextPrimary,
            textContentColor = CraftTextSecondary,
            icon = {
                Icon(
                    imageVector = if (isChanged) Icons.Default.Warning else Icons.Default.VerifiedUser,
                    contentDescription = null,
                    tint = if (isChanged) MatteCrimson else BurntAmber
                )
            },
            title = {
                Text(
                    text = if (isChanged) "Re-approve Updated Plugin?" else "Approve Plugin?",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = if (isChanged) {
                            "This plugin's signing certificate changed since it was last approved. Only re-approve if you built or trust this new signature."
                        } else {
                            "Approving lets MiniApp Runner execute this plugin's native binary directly from its APK."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = CraftTextSecondary
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .craftDeepWell(cornerRadius = 12.dp, borderColor = CraftBorderSubtle)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "PACKAGE",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                letterSpacing = 0.6.sp
                            ),
                            color = CraftTextMuted
                        )
                        Text(
                            text = confirmTarget.info.packageName,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp
                            ),
                            color = CraftTextPrimary
                        )
                        Text(
                            text = "SIGNING CERT SHA-256",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                letterSpacing = 0.6.sp
                            ),
                            color = CraftTextMuted
                        )
                        Text(
                            text = confirmTarget.info.certSha256.ifBlank { "Unavailable" },
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = 11.sp
                            ),
                            color = if (isChanged) MatteCrimson else BurntAmber
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingApprove = null },
                    modifier = Modifier
                        .tvFocusHighlight(cornerRadius = 10.dp)
                        .testTag("plugin_approve_cancel_button")
                ) {
                    Text("Cancel", color = CraftTextSecondary)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onApprovePlugin(confirmTarget)
                        pendingApprove = null
                    },
                    enabled = confirmTarget.info.certSha256.isNotBlank(),
                    modifier = Modifier
                        .tvFocusHighlight(cornerRadius = 10.dp)
                        .testTag("plugin_approve_confirm_button")
                ) {
                    Text(
                        text = if (isChanged) "Re-approve" else "Trust & Approve",
                        color = if (isChanged) MatteCrimson else MutedSage,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PluginItemCard(
    item: PluginUiItem,
    onApproveClick: () -> Unit,
    onRevokeClick: () -> Unit,
    onStopClick: () -> Unit,
    onSetActiveClick: () -> Unit,
    onUninstallClick: () -> Unit
) {
    val info = item.info
    val isDaemon = info.id.equals("torrserver", ignoreCase = true)

    val (badgeLabel, badgeColor) = when (item.trustStatus) {
        PluginTrustStatus.VERIFIED -> "Verified" to MutedSage
        PluginTrustStatus.APPROVED -> "Approved" to StealthBlue
        PluginTrustStatus.APPROVAL_REQUIRED -> "Approval Required" to BurntAmber
        PluginTrustStatus.SIGNATURE_CHANGED -> "Signature Changed" to MatteCrimson
    }

    val cardBorder = when {
        item.trustStatus == PluginTrustStatus.SIGNATURE_CHANGED -> MatteCrimsonBorder
        item.isRunning -> MutedSage.copy(alpha = 0.42f)
        item.trustStatus == PluginTrustStatus.APPROVAL_REQUIRED -> BurntAmber.copy(alpha = 0.32f)
        else -> CraftBorderSubtle
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .craftDeepWell(cornerRadius = 16.dp, borderColor = cardBorder)
            .padding(14.dp)
            .testTag("plugin_card_${info.packageName}"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = info.name,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = CraftTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                PluginStatusPill(
                    label = info.id,
                    accentColor = CraftTextSecondary,
                    monospaced = true
                )
            }
            val metaLine = if (info.version.isNotBlank()) {
                "${info.version} · ${info.packageName}"
            } else {
                info.packageName
            }
            Text(
                text = metaLine,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 11.sp
                ),
                color = CraftTextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PluginStatusPill(label = badgeLabel, accentColor = badgeColor)

            if (isDaemon) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (item.isRunning) MutedSage.copy(alpha = 0.14f) else CraftSurfaceElevated)
                        .border(
                            1.dp,
                            if (item.isRunning) MutedSage.copy(alpha = 0.45f) else CraftBorderSubtle,
                            RoundedCornerShape(8.dp)
                        )
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    BreathingStatusDot(
                        isActive = item.isRunning,
                        activeColor = MutedSage,
                        idleColor = CraftTextMuted,
                        size = 6.dp
                    )
                    Text(
                        text = if (item.isRunning) "Running" else "Stopped",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (item.isRunning) MutedSage else CraftTextMuted
                    )
                }
            }

            if (item.hasMultipleForId && item.isActiveForId) {
                PluginStatusPill(label = "Active", accentColor = MutedSage)
            }
        }

        Text(
            text = "SHA-256  ${PluginManager.formatShortSha256(info.certSha256)}",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 11.sp
            ),
            color = CraftTextMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        if (!info.binaryExists) {
            Text(
                text = "Binary missing in nativeLibraryDir (${info.binaryName})",
                style = MaterialTheme.typography.labelSmall,
                color = BurntAmber
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (item.trustStatus) {
                PluginTrustStatus.APPROVAL_REQUIRED -> {
                    CraftSatinButton(
                        onClick = onApproveClick,
                        cornerRadius = 10.dp,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .heightIn(min = 36.dp)
                            .testTag("plugin_approve_button_${info.id}")
                    ) {
                        Text(
                            text = "Approve",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MutedSage,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }
                PluginTrustStatus.SIGNATURE_CHANGED -> {
                    CraftSatinButton(
                        onClick = onApproveClick,
                        topColor = MatteCrimsonSurface,
                        bottomColor = MatteCrimsonSurface,
                        borderColor = MatteCrimsonBorder,
                        cornerRadius = 10.dp,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .heightIn(min = 36.dp)
                            .testTag("plugin_reapprove_button_${info.id}")
                    ) {
                        Text(
                            text = "Re-approve",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MatteCrimson,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }
                PluginTrustStatus.APPROVED -> {
                    CraftUtilityButton(
                        onClick = onRevokeClick,
                        cornerRadius = 10.dp,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .heightIn(min = 36.dp)
                            .testTag("plugin_revoke_button_${info.id}")
                    ) {
                        Text(
                            text = "Revoke",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = CraftTextPrimary,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }
                PluginTrustStatus.VERIFIED -> Unit
            }

            if (item.isRunning) {
                CraftSatinButton(
                    onClick = onStopClick,
                    topColor = BurntAmberSatinTop,
                    bottomColor = BurntAmberSatinBottom,
                    borderColor = BurntAmber.copy(alpha = 0.55f),
                    cornerRadius = 10.dp,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 36.dp)
                        .testTag("plugin_stop_button_${info.id}")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Stop,
                            contentDescription = null,
                            tint = BurntAmber,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "Stop",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = BurntAmber
                        )
                    }
                }
            }

            if (item.hasMultipleForId && !item.isActiveForId) {
                CraftUtilityButton(
                    onClick = onSetActiveClick,
                    cornerRadius = 10.dp,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 36.dp)
                        .testTag("plugin_set_active_button_${info.packageName}")
                ) {
                    Text(
                        text = "Set Active",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = StealthBlue,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                }
            }

            CraftSatinButton(
                onClick = onUninstallClick,
                topColor = MatteCrimsonSurface,
                bottomColor = MatteCrimsonSurface,
                borderColor = MatteCrimsonBorder.copy(alpha = 0.7f),
                cornerRadius = 10.dp,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .heightIn(min = 36.dp)
                    .testTag("plugin_uninstall_button_${info.id}")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = null,
                        tint = MatteCrimson,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "Uninstall",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MatteCrimson
                    )
                }
            }
        }
    }
}

@Composable
private fun PluginStatusPill(
    label: String,
    accentColor: Color,
    monospaced: Boolean = false
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(accentColor.copy(alpha = 0.14f))
            .border(1.dp, accentColor.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = if (monospaced) JetBrainsMonoFontFamily else MaterialTheme.typography.labelSmall.fontFamily,
                fontWeight = FontWeight.SemiBold
            ),
            color = accentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun launchPluginUninstall(context: Context, packageName: String) {
    val hostContext = generateSequence(context) { ctx ->
        (ctx as? ContextWrapper)?.baseContext
    }.firstOrNull { it is Activity } ?: context

    val deleteIntent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName")).apply {
        if (hostContext !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val detailsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")).apply {
        if (hostContext !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    openSettingsSafely(
        context = hostContext,
        candidates = listOf(deleteIntent, detailsIntent),
        unavailableMessage = "Unable to open uninstall screen for $packageName"
    )
}
