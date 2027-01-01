package com.example.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.SpaceBar
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WebAssetOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.bridge.TermuxDaemonBridge
import com.example.formatFileSize
import com.example.storage.StorageOverview
import com.example.util.LaunchDisplayConfig
import com.example.util.rememberIsAndroidTv
import com.example.util.rememberTvTextEditState
import com.example.util.tvDpadEscape
import com.example.util.tvFocusHighlight
import com.example.util.tvKeyboardGate
import com.example.ui.theme.BurntAmber
import com.example.ui.theme.BurntAmberSatinBottom
import com.example.ui.theme.BurntAmberSatinTop
import com.example.ui.theme.CraftBorder
import com.example.ui.theme.CraftBorderSubtle
import com.example.ui.theme.CraftDeepWell
import com.example.ui.theme.CraftSurfaceSolid
import com.example.ui.theme.CraftTextMuted
import com.example.ui.theme.CraftTextPrimary
import com.example.ui.theme.CraftTextSecondary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MutedSage
import com.example.ui.theme.StealthBlue

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsModalSheet(
    selectedFolderPath: String,
    launchDisplayConfig: LaunchDisplayConfig,
    storageOverview: StorageOverview,
    isTermuxInstalled: Boolean,
    isTermuxPermissionGranted: Boolean,
    isShizukuInstalled: Boolean,
    isShizukuAvailable: Boolean,
    isShizukuPermissionGranted: Boolean,
    pluginCount: Int = 0,
    pluginAttentionCount: Int = 0,
    updatableAppCount: Int = 0,
    availableUpdatesCount: Int = 0,
    commonPermissionsGrantedCount: Int,
    totalCommonPermissions: Int,
    isBatteryUnrestricted: Boolean,
    hasOverlayPermission: Boolean,
    canUseFullScreenIntent: Boolean = true,
    trustLocalByDefault: Boolean = false,
    developerConsoleEnabled: Boolean = false,
    onDismiss: () -> Unit,
    onUpdateLaunchDisplayConfig: (LaunchDisplayConfig) -> Unit,
    onSetTrustLocalByDefault: (Boolean) -> Unit = {},
    onSetDeveloperConsoleEnabled: (Boolean) -> Unit = {},
    onPickFolder: () -> Unit,
    onApplyManualPath: (String) -> Unit,
    onRefreshIntegrations: () -> Unit,
    onGrantTermux: () -> Unit,
    onRequestShizuku: () -> Unit,
    onOpenPlugins: () -> Unit = {},
    onOpenUpdates: () -> Unit = {},
    onRefreshWidgets: () -> Unit,
    onOpenStorageTab: () -> Unit,
    onRequestCommonPermissions: () -> Unit,
    onRequestBatteryUnrestricted: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestFullScreenIntent: () -> Unit = {}
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var manualPathInput by remember(selectedFolderPath) { mutableStateOf(selectedFolderPath) }
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val isTv = rememberIsAndroidTv()
    val manualPathTvEdit = rememberTvTextEditState()
    val pickFolderFocusRequester = remember { FocusRequester() }
    val applyPathFocusRequester = remember { FocusRequester() }
    val daemonRunning by TermuxDaemonBridge.isRunning.collectAsStateWithLifecycle()
    val daemonConnected by TermuxDaemonBridge.isConnected.collectAsStateWithLifecycle()
    val daemonPort by TermuxDaemonBridge.port.collectAsStateWithLifecycle()
    val daemonLastLog by TermuxDaemonBridge.lastLog.collectAsStateWithLifecycle()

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
                        text = stringResource(R.string.settings_title),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = CraftTextPrimary
                    )
                    Text(
                        text = stringResource(R.string.settings_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = CraftTextSecondary
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Clear,
                        contentDescription = "Close Settings",
                        tint = CraftTextSecondary
                    )
                }
            }

            // Current Root Directory Deep Well
            Text(
                text = "ROOT DIRECTORY",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    letterSpacing = 0.8.sp
                ),
                color = MutedSage
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .craftDeepWell(cornerRadius = 14.dp, borderColor = CraftBorder)
                    .padding(12.dp)
            ) {
                Text(
                    text = selectedFolderPath,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = CraftTextPrimary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }

            CraftSatinButton(
                onClick = {
                    onDismiss()
                    onPickFolder()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .focusRequester(pickFolderFocusRequester)
                    .testTag("change_folder_settings_button")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.FolderOpen,
                        contentDescription = null,
                        tint = MutedSage,
                        modifier = Modifier.size(19.dp)
                    )
                    Text(
                        text = "Pick Directory via File Explorer",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = CraftTextPrimary
                    )
                }
            }

            OutlinedTextField(
                value = manualPathInput,
                onValueChange = { manualPathInput = it },
                readOnly = manualPathTvEdit.readOnly,
                label = { Text("Manual Path", color = CraftTextSecondary) },
                modifier = Modifier
                    .fillMaxWidth()
                    .tvKeyboardGate(manualPathTvEdit)
                    .tvDpadEscape(
                        enabled = isTv,
                        focusManager = focusManager,
                        downFocusRequester = applyPathFocusRequester,
                        upFocusRequester = pickFolderFocusRequester
                    ),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (isTv) manualPathTvEdit.stopEditing()
                        else focusManager.clearFocus()
                    }
                ),
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = if (isTv) Color(0xFF141923) else CraftDeepWell,
                    unfocusedContainerColor = if (isTv) Color(0xFF141923) else CraftDeepWell,
                    focusedBorderColor = MutedSage,
                    unfocusedBorderColor = CraftBorder,
                    focusedTextColor = CraftTextPrimary,
                    unfocusedTextColor = CraftTextPrimary,
                    cursorColor = MutedSage
                ),
                shape = RoundedCornerShape(14.dp)
            )

            CraftUtilityButton(
                onClick = {
                    if (manualPathInput.isNotBlank()) {
                        onApplyManualPath(manualPathInput.trim())
                    }
                    onDismiss()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .focusRequester(applyPathFocusRequester)
            ) {
                Text(
                    text = "Apply Path",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = CraftTextPrimary
                )
            }

            FadingEdgeDivider(modifier = Modifier.padding(vertical = 4.dp))

            Text(
                text = "LAUNCH & DISPLAY",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    letterSpacing = 0.8.sp
                ),
                color = CraftTextSecondary
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .craftDeepWell(cornerRadius = 16.dp, borderColor = CraftBorderSubtle)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Fullscreen,
                        contentDescription = null,
                        tint = if (launchDisplayConfig.anyHidden) MutedSage else CraftTextSecondary,
                        modifier = Modifier.size(22.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "MiniApp Screen Visibility",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                            color = CraftTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = launchDisplayConfig.summaryLabel(),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (launchDisplayConfig.anyHidden) MutedSage else CraftTextSecondary,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Quick presets
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DisplayPresetChip(
                        label = "Show All",
                        selected = !launchDisplayConfig.anyHidden,
                        onClick = { onUpdateLaunchDisplayConfig(LaunchDisplayConfig()) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("display_preset_show_all")
                    )
                    DisplayPresetChip(
                        label = "No Toolbar",
                        selected = launchDisplayConfig.hideRunnerToolbar &&
                            !launchDisplayConfig.hideStatusBar &&
                            !launchDisplayConfig.hideNavigationBar,
                        onClick = {
                            onUpdateLaunchDisplayConfig(
                                LaunchDisplayConfig(hideRunnerToolbar = true)
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("display_preset_no_toolbar")
                    )
                    DisplayPresetChip(
                        label = "Hide All",
                        selected = launchDisplayConfig.allHidden,
                        onClick = {
                            onUpdateLaunchDisplayConfig(
                                LaunchDisplayConfig(
                                    hideRunnerToolbar = true,
                                    hideStatusBar = true,
                                    hideNavigationBar = true
                                )
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("display_preset_hide_all")
                    )
                }

                FadingEdgeDivider()

                DisplayToggleItem(
                    icon = Icons.Default.WebAssetOff,
                    title = "Hide Runner Toolbar",
                    subtitle = "Top bar with Back, Reload, Rotate & Close",
                    checked = launchDisplayConfig.hideRunnerToolbar,
                    testTag = "toggle_hide_runner_toolbar",
                    onCheckedChange = { checked ->
                        onUpdateLaunchDisplayConfig(
                            launchDisplayConfig.copy(hideRunnerToolbar = checked)
                        )
                    }
                )

                DisplayToggleItem(
                    icon = Icons.Default.Smartphone,
                    title = "Hide Status Bar",
                    subtitle = "System clock, notifications & battery icons",
                    checked = launchDisplayConfig.hideStatusBar,
                    testTag = "toggle_hide_status_bar",
                    onCheckedChange = { checked ->
                        onUpdateLaunchDisplayConfig(
                            launchDisplayConfig.copy(hideStatusBar = checked)
                        )
                    }
                )

                DisplayToggleItem(
                    icon = Icons.Default.SpaceBar,
                    title = "Hide Navigation Bar",
                    subtitle = "Gesture pill or Back / Home / Recents buttons",
                    checked = launchDisplayConfig.hideNavigationBar,
                    testTag = "toggle_hide_navigation_bar",
                    onCheckedChange = { checked ->
                        onUpdateLaunchDisplayConfig(
                            launchDisplayConfig.copy(hideNavigationBar = checked)
                        )
                    }
                )

                Text(
                    text = "Landscape video fullscreen is unaffected and always fills the entire screen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = CraftTextMuted,
                    fontSize = 11.sp
                )
            }

            FadingEdgeDivider(modifier = Modifier.padding(vertical = 4.dp))

            // Native Integrations Section
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "NATIVE WEBVIEW BRIDGES",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        letterSpacing = 0.8.sp
                    ),
                    color = CraftTextSecondary
                )
                CraftIconAction(
                    onClick = onRefreshIntegrations,
                    iconSize = 32.dp,
                    borderColor = CraftBorderSubtle
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Refresh Status",
                        tint = MutedSage,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            // Trust Local MiniApps by Default toggle (Remote origins are always blocked)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .craftDeepWell(cornerRadius = 16.dp, borderColor = CraftBorderSubtle)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                DisplayToggleItem(
                    icon = Icons.Default.Security,
                    title = "Trust Local MiniApps by Default",
                    subtitle = if (trustLocalByDefault) {
                        "Local apps allowed unless denied • Remote blocked"
                    } else {
                        "Ask once per app (Files, Media, Clipboard, Camera, Mic, Location, etc.)"
                    },
                    checked = trustLocalByDefault,
                    testTag = "toggle_trust_local_miniapps",
                    onCheckedChange = onSetTrustLocalByDefault
                )
            }

            // Developer Console toggle (default OFF — zero overhead when disabled)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .craftDeepWell(cornerRadius = 16.dp, borderColor = CraftBorderSubtle)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                DisplayToggleItem(
                    icon = Icons.Default.Code,
                    title = "Developer Console",
                    subtitle = if (developerConsoleEnabled) {
                        "Enabled • Floating JS log drawer in MiniApps"
                    } else {
                        "Off • Zero runtime overhead"
                    },
                    checked = developerConsoleEnabled,
                    testTag = "toggle_developer_console",
                    onCheckedChange = onSetDeveloperConsoleEnabled
                )
            }

            // Phase 1: Loopback Termux Daemon Bridge
            val daemonStateLabel = when {
                daemonConnected -> "Connected"
                daemonRunning -> "Running"
                else -> "Stopped"
            }
            val daemonSubtitle = if (daemonRunning && daemonPort > 0) {
                "$daemonStateLabel • 127.0.0.1:$daemonPort"
            } else {
                daemonStateLabel
            }
            val daemonAccent = when {
                daemonConnected -> MutedSage
                daemonRunning -> StealthBlue
                else -> CraftTextMuted
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .craftDeepWell(cornerRadius = 16.dp, borderColor = CraftBorderSubtle)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Termux Daemon Bridge",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = CraftTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = daemonSubtitle,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = if (daemonRunning && daemonPort > 0) JetBrainsMonoFontFamily else MaterialTheme.typography.bodySmall.fontFamily
                            ),
                            color = daemonAccent,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    if (daemonRunning) {
                        CraftSatinButton(
                            onClick = { TermuxDaemonBridge.stop() },
                            topColor = BurntAmberSatinTop,
                            bottomColor = BurntAmberSatinBottom,
                            borderColor = BurntAmber.copy(alpha = 0.55f),
                            cornerRadius = 9.dp,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .height(36.dp)
                                .testTag("termux_daemon_toggle_button")
                        ) {
                            Text(
                                text = "Stop",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = BurntAmber,
                                modifier = Modifier.padding(horizontal = 14.dp)
                            )
                        }
                    } else {
                        CraftUtilityButton(
                            onClick = { TermuxDaemonBridge.launchDaemon(context) },
                            cornerRadius = 9.dp,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .height(36.dp)
                                .testTag("termux_daemon_toggle_button")
                        ) {
                            Text(
                                text = "Start",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MutedSage,
                                modifier = Modifier.padding(horizontal = 14.dp)
                            )
                        }
                    }
                }
                Text(
                    text = daemonLastLog,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    ),
                    color = CraftTextSecondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("termux_daemon_status_text")
                )
            }

            // Termux Bridge Row
            val termuxColor = when {
                !isTermuxInstalled -> CraftTextMuted
                !isTermuxPermissionGranted -> BurntAmber
                else -> MutedSage
            }
            SettingsIntegrationRow(
                icon = Icons.Default.Terminal,
                iconTint = termuxColor,
                title = "Termux Service",
                subtitle = when {
                    !isTermuxInstalled -> "Not installed (Optional for CLI)"
                    !isTermuxPermissionGranted -> "Permission Missing • Cannot run commands"
                    else -> "Connected • Silent commands ready"
                },
                subtitleColor = termuxColor,
                trailing = {
                    if (isTermuxInstalled && !isTermuxPermissionGranted) {
                        CraftSatinButton(
                            onClick = onGrantTermux,
                            topColor = BurntAmberSatinTop,
                            bottomColor = BurntAmberSatinBottom,
                            borderColor = BurntAmber.copy(alpha = 0.55f),
                            cornerRadius = 9.dp,
                            modifier = Modifier.height(34.dp)
                        ) {
                            Text(
                                text = "Grant",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = BurntAmber,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    } else {
                        Icon(
                            imageVector = if (isTermuxInstalled && isTermuxPermissionGranted) Icons.Default.CheckCircle else Icons.Default.Warning,
                            contentDescription = null,
                            tint = termuxColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            )

            // Shizuku Bridge Row
            val shizukuColor = when {
                isShizukuPermissionGranted -> MutedSage
                isShizukuAvailable || isShizukuInstalled -> StealthBlue
                else -> CraftTextMuted
            }
            SettingsIntegrationRow(
                icon = Icons.Default.Security,
                iconTint = shizukuColor,
                title = "Shizuku Shell API",
                subtitle = when {
                    isShizukuPermissionGranted -> "Active • Elevated access granted"
                    isShizukuAvailable -> "Running • Tap Grant to authorize"
                    isShizukuInstalled -> "Installed • Start Shizuku or tap Connect"
                    else -> "Not installed (Optional for shell)"
                },
                subtitleColor = shizukuColor,
                trailing = {
                    if (isShizukuPermissionGranted) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "Granted",
                            tint = MutedSage,
                            modifier = Modifier.size(19.dp)
                        )
                    } else if (isShizukuAvailable || isShizukuInstalled) {
                        CraftUtilityButton(
                            onClick = onRequestShizuku,
                            cornerRadius = 9.dp,
                            modifier = Modifier.height(34.dp)
                        ) {
                            Text(
                                text = if (isShizukuAvailable) "Grant" else "Connect",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = StealthBlue,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    } else {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = CraftTextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            )

            // Headless Plugins Row
            val pluginsAccent = when {
                pluginAttentionCount > 0 -> BurntAmber
                pluginCount > 0 -> MutedSage
                else -> CraftTextSecondary
            }
            SettingsIntegrationRow(
                icon = Icons.Default.Extension,
                iconTint = pluginsAccent,
                title = "Headless Plugins",
                subtitle = when {
                    pluginCount == 0 -> "None installed • Manage plugin APKs"
                    pluginAttentionCount > 0 -> "$pluginCount installed • $pluginAttentionCount need approval"
                    else -> "$pluginCount installed • Manage trust & status"
                },
                subtitleColor = pluginsAccent,
                onClick = {
                    onDismiss()
                    onOpenPlugins()
                },
                trailing = {
                    CraftUtilityButton(
                        onClick = {
                            onDismiss()
                            onOpenPlugins()
                        },
                        cornerRadius = 9.dp,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .height(34.dp)
                            .testTag("open_plugins_sheet_button")
                    ) {
                        Text(
                            text = "Open",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = pluginsAccent,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }
            )

            // Optional MiniApp Updates Row (hidden unless at least one app has a valid GitHub repo)
            if (updatableAppCount > 0) {
                val updatesAccent = if (availableUpdatesCount > 0) BurntAmber else MutedSage
                SettingsIntegrationRow(
                    icon = Icons.Default.SystemUpdateAlt,
                    iconTint = updatesAccent,
                    title = "MiniApp Updates",
                    subtitle = if (availableUpdatesCount > 0) {
                        "$availableUpdatesCount update${if (availableUpdatesCount == 1) "" else "s"} available • $updatableAppCount tracked"
                    } else {
                        "$updatableAppCount tracked from GitHub Releases"
                    },
                    subtitleColor = if (availableUpdatesCount > 0) BurntAmber else CraftTextSecondary,
                    onClick = {
                        onDismiss()
                        onOpenUpdates()
                    },
                    trailing = {
                        CraftUtilityButton(
                            onClick = {
                                onDismiss()
                                onOpenUpdates()
                            },
                            cornerRadius = 9.dp,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .height(34.dp)
                                .testTag("open_updates_sheet_button")
                        ) {
                            Text(
                                text = if (availableUpdatesCount > 0) "Review ($availableUpdatesCount)" else "Open",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = updatesAccent,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    }
                )
            }

            // Data & Storage Row
            SettingsIntegrationRow(
                icon = Icons.Default.Storage,
                iconTint = MutedSage,
                title = "Data & Storage Manager",
                subtitle = "Saved: ${formatFileSize(storageOverview.totalSavedDataBytes)} • Backups, Clear & Delete",
                subtitleColor = MutedSage,
                onClick = {
                    onDismiss()
                    onOpenStorageTab()
                },
                trailing = {
                    CraftSatinButton(
                        onClick = {
                            onDismiss()
                            onOpenStorageTab()
                        },
                        cornerRadius = 9.dp,
                        modifier = Modifier.height(34.dp)
                    ) {
                        Text(
                            text = "Open",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MutedSage,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }
            )

            FadingEdgeDivider(modifier = Modifier.padding(vertical = 2.dp))

            Text(
                text = "PERMISSIONS & CAPABILITIES",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    letterSpacing = 0.8.sp
                ),
                color = CraftTextSecondary
            )

            SettingsIntegrationRow(
                icon = Icons.Default.NotificationsActive,
                iconTint = MutedSage,
                title = "Share Router & Notification Engine",
                subtitle = "Active • ACTION_SEND Router & Live Alerts",
                subtitleColor = CraftTextSecondary,
                trailing = {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MutedSage,
                        modifier = Modifier.size(18.dp)
                    )
                }
            )

            SettingsIntegrationRow(
                icon = Icons.Default.ContentPaste,
                iconTint = MutedSage,
                title = "Clipboard, Shortcuts & Files",
                subtitle = "Active • Custom icon.png Shortcuts & Clipboard",
                subtitleColor = CraftTextSecondary,
                trailing = {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MutedSage,
                        modifier = Modifier.size(18.dp)
                    )
                }
            )

            SettingsIntegrationRow(
                icon = Icons.Default.Radar,
                iconTint = MutedSage,
                title = "WebView Slot & Media Sniffer",
                subtitle = "Active • Multi-Tab Slot, Userscripts & Sniffer",
                subtitleColor = CraftTextSecondary,
                trailing = {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MutedSage,
                        modifier = Modifier.size(18.dp)
                    )
                }
            )

            val allCommonGranted = commonPermissionsGrantedCount >= totalCommonPermissions
            SettingsIntegrationRow(
                icon = Icons.Default.Tune,
                iconTint = if (allCommonGranted) MutedSage else StealthBlue,
                title = "Hardware & System Permissions",
                subtitle = if (allCommonGranted) {
                    "All Granted • Camera, Mic, GPS, Notifications"
                } else {
                    "$commonPermissionsGrantedCount/$totalCommonPermissions Granted • Camera, Mic, GPS, Alerts"
                },
                subtitleColor = if (allCommonGranted) MutedSage else StealthBlue,
                trailing = {
                    if (!allCommonGranted) {
                        CraftSatinButton(
                            onClick = onRequestCommonPermissions,
                            cornerRadius = 9.dp,
                            modifier = Modifier.height(34.dp)
                        ) {
                            Text(
                                text = "Grant All",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MutedSage,
                                modifier = Modifier.padding(horizontal = 10.dp)
                            )
                        }
                    } else {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = MutedSage,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            )

            SettingsIntegrationRow(
                icon = Icons.Default.NotificationsActive,
                iconTint = if (isBatteryUnrestricted) MutedSage else BurntAmber,
                title = "Background Keep Alive & Battery",
                subtitle = when {
                    isBatteryUnrestricted -> "Unrestricted • Reliable Background & Recents Alerts"
                    isTv -> "TV power settings vary • Tap Allow if exposed on this TV"
                    else -> "Optimized • Tap Allow so the system doesn't freeze Keep Alive"
                },
                subtitleColor = if (isBatteryUnrestricted) MutedSage else BurntAmber,
                trailing = {
                    if (!isBatteryUnrestricted) {
                        CraftSatinButton(
                            onClick = onRequestBatteryUnrestricted,
                            cornerRadius = 9.dp,
                            modifier = Modifier.height(34.dp)
                        ) {
                            Text(
                                text = "Allow",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = BurntAmber,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    } else {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = MutedSage,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            )

            SettingsIntegrationRow(
                icon = Icons.Default.Layers,
                iconTint = if (hasOverlayPermission) MutedSage else StealthBlue,
                title = "Floating Overlay",
                subtitle = if (hasOverlayPermission) {
                    "Allowed • Display over other apps"
                } else {
                    "Not Allowed • Tap Allow for floating MiniApp pills"
                },
                subtitleColor = if (hasOverlayPermission) MutedSage else StealthBlue,
                trailing = {
                    if (!hasOverlayPermission) {
                        CraftSatinButton(
                            onClick = onRequestOverlayPermission,
                            cornerRadius = 9.dp,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .height(34.dp)
                                .testTag("allow_overlay_permission_button")
                        ) {
                            Text(
                                text = "Allow",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = StealthBlue,
                                modifier = Modifier.padding(horizontal = 12.dp)
                            )
                        }
                    } else {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "Floating overlay permission granted",
                            tint = MutedSage,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                SettingsIntegrationRow(
                    icon = Icons.Default.NotificationsActive,
                    iconTint = if (canUseFullScreenIntent) MutedSage else BurntAmber,
                    title = "Full-Screen Alerts",
                    subtitle = if (canUseFullScreenIntent) {
                        "Allowed • Lockscreen wake alarms enabled"
                    } else {
                        "Not Allowed • Tap Allow for lockscreen wake alarms"
                    },
                    subtitleColor = if (canUseFullScreenIntent) MutedSage else BurntAmber,
                    onClick = if (!canUseFullScreenIntent) onRequestFullScreenIntent else null,
                    trailing = {
                        if (!canUseFullScreenIntent) {
                            CraftSatinButton(
                                onClick = onRequestFullScreenIntent,
                                cornerRadius = 9.dp,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .height(34.dp)
                                    .testTag("allow_fullscreen_intent_button")
                            ) {
                                Text(
                                    text = "Allow",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = BurntAmber,
                                    modifier = Modifier.padding(horizontal = 12.dp)
                                )
                            }
                        } else {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = "Full-screen alerts permission granted",
                                tint = MutedSage,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun SettingsIntegrationRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    subtitleColor: Color,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .craftDeepWell(cornerRadius = 16.dp, borderColor = CraftBorderSubtle)
            .let { mod ->
                if (onClick != null) mod.tvFocusHighlight(cornerRadius = 16.dp).clickable(onClick = onClick)
                else mod
            }
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(22.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                color = CraftTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = subtitleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 11.5.sp
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        trailing()
    }
}

@Composable
private fun DisplayPresetChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MutedSage.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surface,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .border(
                width = 1.dp,
                color = if (selected) MutedSage.copy(alpha = 0.7f) else CraftBorderSubtle,
                shape = RoundedCornerShape(10.dp)
            )
            .tvFocusHighlight(cornerRadius = 10.dp)
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                ),
                color = if (selected) MutedSage else CraftTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun DisplayToggleItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .tvFocusHighlight(cornerRadius = 12.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (checked) MutedSage else CraftTextSecondary,
            modifier = Modifier.size(20.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = CraftTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (checked) MutedSage else CraftTextMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = CraftSurfaceSolid,
                checkedTrackColor = MutedSage,
                uncheckedThumbColor = CraftTextSecondary,
                uncheckedTrackColor = CraftSurfaceSolid,
                uncheckedBorderColor = CraftBorder
            )
        )
    }
}
