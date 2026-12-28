package com.example.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.example.R
import com.example.formatFileSize
import com.example.model.MiniAppItem
import com.example.storage.MiniAppStorageUsage
import com.example.ui.theme.CraftBorder
import com.example.ui.theme.CraftBorderSubtle
import com.example.ui.theme.CraftDeepWell
import com.example.ui.theme.CraftSurfaceBottom
import com.example.ui.theme.CraftSurfaceElevated
import com.example.ui.theme.CraftSurfaceTop
import com.example.ui.theme.CraftTextMuted
import com.example.ui.theme.CraftTextPrimary
import com.example.ui.theme.CraftTextSecondary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MatteCrimson
import com.example.ui.theme.MatteCrimsonBorder
import com.example.ui.theme.MatteCrimsonSurface
import com.example.ui.theme.MutedSage
import com.example.ui.theme.MutedSageSatinBottom
import com.example.ui.theme.MutedSageSatinTop
import com.example.ui.theme.MutedSageTint
import com.example.ui.theme.StealthBlue
import com.example.ui.theme.StealthBlueSatinBottom
import com.example.ui.theme.StealthBlueSatinTop
import com.example.ui.theme.StealthBlueTint
import com.example.util.rememberIsAndroidTv
import com.example.util.rememberTvTextEditState
import com.example.util.tvDpadEscape
import com.example.util.tvFocusHighlight
import com.example.util.tvKeyboardGate
import java.io.File
import java.util.Locale

private val HeaderEmblemBrush = Brush.verticalGradient(listOf(MutedSageSatinTop, MutedSageSatinBottom))
private val CardFallbackIconBrush = Brush.verticalGradient(listOf(StealthBlueSatinTop, StealthBlueSatinBottom))
private val CardIconShape = RoundedCornerShape(14.dp)

@Composable
fun MainHeader(
    isScanning: Boolean,
    rootFolderName: String,
    refreshFocusRequester: FocusRequester? = null,
    onImportZip: (() -> Unit)? = null,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Layered Satin Monogram Emblem (Zero neon glow)
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CardIconShape)
                    .background(HeaderEmblemBrush)
                    .border(1.dp, MutedSage.copy(alpha = 0.45f), CardIconShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Code,
                    contentDescription = null,
                    tint = MutedSage,
                    modifier = Modifier.size(22.dp)
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "MiniApp Runner",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = CraftTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    BreathingStatusDot(isActive = isScanning)
                }
                Text(
                    text = if (isScanning) "SCANNING SOURCE…" else "/$rootFolderName",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        letterSpacing = 0.5.sp
                    ),
                    color = if (isScanning) MutedSage else CraftTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onImportZip != null) {
                CraftIconAction(
                    onClick = onImportZip,
                    modifier = Modifier.testTag("header_import_zip_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.FileUpload,
                        contentDescription = "Import ZIP",
                        tint = CraftTextPrimary,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }

            CraftIconAction(
                onClick = onRefresh,
                modifier = Modifier
                    .then(
                        if (refreshFocusRequester != null) Modifier.focusRequester(refreshFocusRequester)
                        else Modifier
                    )
                    .testTag("header_refresh_button")
            ) {
                if (isScanning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = MutedSage,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.refresh_apps),
                        tint = MutedSage,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }

            CraftIconAction(
                onClick = onOpenSettings,
                modifier = Modifier.testTag("header_settings_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = "Console Settings",
                    tint = CraftTextPrimary,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}

@Composable
fun SearchBarComponent(
    query: String,
    onQueryChange: (String) -> Unit
) {
    val focusManager = LocalFocusManager.current
    val isTv = rememberIsAndroidTv()
    val tvEdit = rememberTvTextEditState()

    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        readOnly = tvEdit.readOnly,
        modifier = Modifier
            .fillMaxWidth()
            .tvKeyboardGate(tvEdit)
            .tvDpadEscape(isTv, focusManager)
            .testTag("search_input"),
        placeholder = {
            Text(
                text = stringResource(R.string.search_placeholder),
                style = MaterialTheme.typography.bodyMedium,
                color = CraftTextMuted
            )
        },
        leadingIcon = {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = "Search",
                tint = CraftTextSecondary,
                modifier = Modifier.size(19.dp)
            )
        },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        imageVector = Icons.Default.Clear,
                        contentDescription = "Clear search",
                        tint = CraftTextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(
            onDone = {
                if (isTv) tvEdit.stopEditing()
                else focusManager.clearFocus()
            }
        ),
        shape = RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = if (isTv) Color(0xFF141923) else CraftDeepWell,
            unfocusedContainerColor = if (isTv) Color(0xFF141923) else CraftDeepWell,
            focusedBorderColor = MutedSage.copy(alpha = 0.7f),
            unfocusedBorderColor = CraftBorder,
            focusedTextColor = CraftTextPrimary,
            unfocusedTextColor = CraftTextPrimary,
            cursorColor = MutedSage
        )
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MiniAppCard(
    item: MiniAppItem,
    storageUsage: MiniAppStorageUsage?,
    isSelected: Boolean = false,
    cardFocusRequester: FocusRequester? = null,
    inTvGrid: Boolean = false,
    modifier: Modifier = Modifier,
    onLaunch: () -> Unit,
    onRename: () -> Unit,
    onPinToHome: () -> Unit,
    onManageData: () -> Unit
) {
    val formattedDate = remember(item.lastModified) {
        formatShortTimestamp(item.lastModified)
    }
    val savedDataBytes = storageUsage?.totalSavedDataBytes ?: 0L
    val diskName = remember(item.appRootPath) { File(item.appRootPath).name }

    val customIconBitmap = rememberMiniAppIcon(item.iconPath)
    val isTv = rememberIsAndroidTv()
    val runButtonFocusRequester = remember { FocusRequester() }
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    var cardIsFocused by remember { mutableStateOf(false) }
    var longPressTriggered by remember { mutableStateOf(false) }
    val tvScale by animateFloatAsState(
        targetValue = if (isTv && cardIsFocused) 1.04f else 1f,
        animationSpec = tween(durationMillis = 140),
        label = "tv_card_focus_scale"
    )

    if (isTv) {
        LaunchedEffect(cardIsFocused) {
            if (cardIsFocused) {
                runCatching { bringIntoViewRequester.bringIntoView() }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (isTv) {
                    Modifier
                        .zIndex(if (cardIsFocused) 2f else 0f)
                        .graphicsLayer {
                            scaleX = tvScale
                            scaleY = tvScale
                        }
                        .bringIntoViewRequester(bringIntoViewRequester)
                        .then(
                            if (cardFocusRequester != null) Modifier.focusRequester(cardFocusRequester)
                            else Modifier
                        )
                } else {
                    Modifier
                }
            )
            .craftSurface(
                cornerRadius = 25.dp,
                leftAccentColor = if (isSelected) MutedSage else null
            )
            .then(
                if (isTv) {
                    Modifier
                        .onFocusChanged { cardIsFocused = it.isFocused }
                        .onPreviewKeyEvent { event ->
                            if (!cardIsFocused) return@onPreviewKeyEvent false
                            when (event.key) {
                                Key.Menu -> {
                                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                                        onManageData()
                                    }
                                    true
                                }
                                Key.Enter, Key.NumPadEnter, Key.DirectionCenter -> {
                                    when (event.type) {
                                        KeyEventType.KeyDown -> {
                                            if (event.nativeKeyEvent.repeatCount == 0) {
                                                longPressTriggered = false
                                            }
                                            if (!longPressTriggered &&
                                                (event.nativeKeyEvent.isLongPress || event.nativeKeyEvent.repeatCount >= 4)
                                            ) {
                                                longPressTriggered = true
                                                onManageData()
                                            }
                                        }
                                        KeyEventType.KeyUp -> {
                                            val wasLongPress = longPressTriggered
                                            longPressTriggered = false
                                            if (!wasLongPress) {
                                                onLaunch()
                                            }
                                        }
                                        else -> Unit
                                    }
                                    true
                                }
                                Key.DirectionRight -> {
                                    if (inTvGrid) {
                                        false
                                    } else {
                                        if (event.type == KeyEventType.KeyDown) {
                                            runCatching { runButtonFocusRequester.requestFocus() }
                                        }
                                        true
                                    }
                                }
                                else -> false
                            }
                        }
                } else {
                    Modifier
                }
            )
            .tvFocusHighlight(cornerRadius = 25.dp)
            .clickable(onClick = onLaunch)
            .padding(16.dp)
            .testTag("local_card_${item.id.hashCode()}"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Row 1: App Icon + Title & Source Path + Quick Utility Icons (Rename, Data, Pin)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (customIconBitmap != null) {
                Image(
                    bitmap = customIconBitmap,
                    contentDescription = "${item.title} icon",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CardIconShape)
                        .border(1.dp, CraftBorder, CardIconShape)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CardIconShape)
                        .background(CardFallbackIconBrush)
                        .border(1.dp, StealthBlue.copy(alpha = 0.35f), CardIconShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Code,
                        contentDescription = null,
                        tint = StealthBlue,
                        modifier = Modifier.size(21.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = CraftTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (item.isFolderApp) "dir/$diskName" else diskName,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFontFamily
                    ),
                    color = CraftTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CraftIconAction(
                    onClick = onRename,
                    iconSize = 36.dp,
                    borderColor = CraftBorderSubtle,
                    modifier = Modifier.testTag("rename_app_${item.id.hashCode()}")
                ) {
                    Icon(
                        imageVector = Icons.Default.DriveFileRenameOutline,
                        contentDescription = stringResource(R.string.rename_app_action),
                        tint = CraftTextSecondary,
                        modifier = Modifier.size(17.dp)
                    )
                }

                CraftIconAction(
                    onClick = onManageData,
                    iconSize = 36.dp,
                    borderColor = CraftBorderSubtle,
                    modifier = Modifier.testTag("manage_data_${item.id.hashCode()}")
                ) {
                    Icon(
                        imageVector = Icons.Default.Storage,
                        contentDescription = stringResource(R.string.manage_app_data),
                        tint = MutedSage,
                        modifier = Modifier.size(17.dp)
                    )
                }

                CraftIconAction(
                    onClick = onPinToHome,
                    iconSize = 36.dp,
                    borderColor = CraftBorderSubtle,
                    modifier = Modifier.testTag("pin_shortcut_${item.id.hashCode()}")
                ) {
                    Icon(
                        imageVector = Icons.Default.PushPin,
                        contentDescription = "Pin to Home Screen",
                        tint = StealthBlue,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }

        FadingEdgeDivider()

        // Row 2: Tabular Metadata Wells on left + Tactile Satin Run CTA on right
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .craftDeepWell(cornerRadius = 8.dp)
                        .padding(horizontal = 7.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = formatFileSize(item.folderTotalBytes),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = StealthBlue,
                        maxLines = 1
                    )
                }

                Box(
                    modifier = Modifier
                        .craftDeepWell(
                            cornerRadius = 8.dp,
                            borderColor = if (savedDataBytes > 0L) MutedSage.copy(alpha = 0.4f) else CraftBorderSubtle
                        )
                        .tvFocusHighlight(cornerRadius = 8.dp)
                        .clickable(onClick = onManageData)
                        .padding(horizontal = 7.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (savedDataBytes > 0L) {
                            "Data ${formatFileSize(savedDataBytes)}"
                        } else {
                            "0 B"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = if (savedDataBytes > 0L) MutedSage else CraftTextMuted,
                        maxLines = 1
                    )
                }

                Text(
                    text = formattedDate,
                    style = MaterialTheme.typography.labelSmall,
                    color = CraftTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(10.dp))

            CraftSatinButton(
                onClick = onLaunch,
                cornerRadius = 11.dp,
                modifier = Modifier
                    .height(38.dp)
                    .focusRequester(runButtonFocusRequester)
                    .testTag("launch_app_${item.id.hashCode()}")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = MutedSage,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.launch_app),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.5.sp
                        ),
                        color = CraftTextPrimary
                    )
                }
            }
        }
    }
}

/**
 * Reorder Mode Row — supports BOTH vertical drag-handle reordering AND tactile Up/Down arrows,
 * with a locked 3.5dp Muted Sage left accent bar when actively dragged/selected.
 */
@Composable
fun ReorderableMiniAppRow(
    item: MiniAppItem,
    index: Int,
    totalCount: Int,
    isDragging: Boolean,
    dragOffsetY: Float,
    onDragStart: () -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRename: () -> Unit
) {
    val diskName = remember(item.appRootPath) { File(item.appRootPath).name }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .zIndex(if (isDragging) 10f else 0f)
            .graphicsLayer {
                translationY = if (isDragging) dragOffsetY else 0f
                scaleX = if (isDragging) 1.015f else 1f
                scaleY = if (isDragging) 1.015f else 1f
            }
            .craftSurface(
                cornerRadius = 22.dp,
                topColor = if (isDragging) CraftSurfaceElevated else CraftSurfaceTop,
                bottomColor = CraftSurfaceBottom,
                borderColor = if (isDragging) MutedSage.copy(alpha = 0.5f) else CraftBorder,
                leftAccentColor = if (isDragging) MutedSage else null
            )
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("reorder_row_${item.id.hashCode()}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Drag Handle with vertical drag gesture
        Box(
            modifier = Modifier
                .size(44.dp)
                .craftDeepWell(
                    cornerRadius = 12.dp,
                    borderColor = if (isDragging) MutedSage.copy(alpha = 0.6f) else CraftBorder
                )
                .pointerInput(item.id) {
                    detectDragGestures(
                        onDragStart = { onDragStart() },
                        onDragEnd = { onDragEnd() },
                        onDragCancel = { onDragEnd() },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            onDragDelta(dragAmount.y)
                        }
                    )
                }
                .testTag("drag_handle_${item.id.hashCode()}"),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.DragHandle,
                contentDescription = "Drag to reorder ${item.title}",
                tint = if (isDragging) MutedSage else CraftTextSecondary,
                modifier = Modifier.size(20.dp)
            )
        }

        // Rank badge
        Text(
            text = String.format(Locale.US, "%02d", index + 1),
            style = MaterialTheme.typography.labelMedium.copy(
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Bold
            ),
            color = if (isDragging) MutedSage else CraftTextMuted
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = CraftTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = diskName,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                color = CraftTextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Quick Rename shortcut right in Reorder mode too
        CraftIconAction(
            onClick = onRename,
            iconSize = 36.dp,
            borderColor = CraftBorderSubtle,
            modifier = Modifier.testTag("reorder_rename_${item.id.hashCode()}")
        ) {
            Icon(
                imageVector = Icons.Default.DriveFileRenameOutline,
                contentDescription = "Rename ${item.title}",
                tint = StealthBlue,
                modifier = Modifier.size(16.dp)
            )
        }

        // Move Up / Move Down precise buttons
        CraftIconAction(
            onClick = onMoveUp,
            enabled = index > 0,
            iconSize = 36.dp,
            borderColor = if (index > 0) CraftBorder else CraftBorderSubtle,
            modifier = Modifier.testTag("move_up_${item.id.hashCode()}")
        ) {
            Icon(
                imageVector = Icons.Default.KeyboardArrowUp,
                contentDescription = "Move ${item.title} up",
                tint = if (index > 0) CraftTextPrimary else CraftTextMuted.copy(alpha = 0.4f),
                modifier = Modifier.size(20.dp)
            )
        }

        CraftIconAction(
            onClick = onMoveDown,
            enabled = index < totalCount - 1,
            iconSize = 36.dp,
            borderColor = if (index < totalCount - 1) CraftBorder else CraftBorderSubtle,
            modifier = Modifier.testTag("move_down_${item.id.hashCode()}")
        ) {
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = "Move ${item.title} down",
                tint = if (index < totalCount - 1) CraftTextPrimary else CraftTextMuted.copy(alpha = 0.4f),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/**
 * Quiet Text empty state (no bloated card clutter — purposeful, calm, clear action).
 */
@Composable
fun EmptyLocalAppsCard(
    isFiltered: Boolean = false,
    onOpenSettings: () -> Unit,
    onImportZip: (() -> Unit)? = null,
    onClearFilter: () -> Unit = {}
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = if (isFiltered) Icons.Default.Search else Icons.Default.FolderOpen,
            contentDescription = null,
            tint = CraftTextMuted,
            modifier = Modifier.size(26.dp)
        )

        Text(
            text = if (isFiltered) "No matching mini-apps" else stringResource(R.string.no_apps_found),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = CraftTextPrimary
        )

        Text(
            text = if (isFiltered) "Try another keyword or clear the search filter." else stringResource(R.string.no_apps_tip),
            style = MaterialTheme.typography.bodySmall,
            color = CraftTextSecondary,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            lineHeight = 18.sp
        )

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!isFiltered && onImportZip != null) {
                CraftSatinButton(
                    onClick = onImportZip,
                    modifier = Modifier
                        .height(42.dp)
                        .testTag("empty_import_zip_button")
                ) {
                    Text(
                        text = "Import ZIP",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = MutedSage,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
            }

            CraftSatinButton(
                onClick = if (isFiltered) onClearFilter else onOpenSettings,
                modifier = Modifier.height(42.dp)
            ) {
                Text(
                    text = if (isFiltered) "Clear Filter" else "Open Directory Settings",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = if (!isFiltered && onImportZip != null) CraftTextPrimary else MutedSage,
                    modifier = Modifier.padding(horizontal = 18.dp)
                )
            }
        }
    }
}

@Composable
fun PermissionNoticeBanner(onRequestPermission: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .craftSurface(
                cornerRadius = 22.dp,
                topColor = MatteCrimsonSurface,
                bottomColor = CraftDeepWell,
                borderColor = MatteCrimsonBorder,
                topSheenColor = MatteCrimson.copy(alpha = 0.35f),
                leftAccentColor = MatteCrimson
            )
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = Icons.Default.Security,
            contentDescription = null,
            tint = MatteCrimson,
            modifier = Modifier.size(24.dp)
        )

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.grant_permission),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = CraftTextPrimary
            )
            Text(
                text = stringResource(R.string.permission_rationale),
                style = MaterialTheme.typography.bodySmall,
                color = CraftTextSecondary,
                lineHeight = 16.sp
            )
        }

        CraftSatinButton(
            onClick = onRequestPermission,
            topColor = MatteCrimson.copy(alpha = 0.25f),
            bottomColor = MatteCrimsonSurface,
            borderColor = MatteCrimsonBorder,
            cornerRadius = 10.dp,
            modifier = Modifier.height(38.dp)
        ) {
            Text(
                text = "Grant",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = CraftTextPrimary,
                modifier = Modifier.padding(horizontal = 14.dp)
            )
        }
    }
}
