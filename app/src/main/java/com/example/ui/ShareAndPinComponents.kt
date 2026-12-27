package com.example.ui

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.MiniAppItem
import com.example.ui.theme.CraftBorder
import com.example.ui.theme.CraftDeepWell
import com.example.ui.theme.CraftSurfaceSolid
import com.example.ui.theme.CraftTextMuted
import com.example.ui.theme.CraftTextPrimary
import com.example.ui.theme.CraftTextSecondary
import com.example.util.rememberIsAndroidTv
import com.example.util.rememberTvTextEditState
import com.example.util.tvDpadEscape
import com.example.util.tvFocusHighlight
import com.example.util.tvKeyboardGate
import com.example.ui.theme.MutedSage
import com.example.ui.theme.MutedSageTint
import com.example.ui.theme.StealthBlue
import com.example.ui.theme.StealthBlueTint

@Composable
fun RenameShortcutDialog(
    item: MiniAppItem,
    onDismiss: () -> Unit,
    onConfirmPin: (String) -> Unit
) {
    val context = LocalContext.current
    var shortcutName by remember(item.id) { mutableStateOf(item.title) }

    val customIconBitmap = rememberMiniAppIcon(item.iconPath)
    val focusManager = LocalFocusManager.current
    val isTv = rememberIsAndroidTv()
    val shortcutTvEdit = rememberTvTextEditState()
    val liveWidgetFocusRequester = remember { FocusRequester() }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(25.dp),
        titleContentColor = CraftTextPrimary,
        textContentColor = CraftTextSecondary,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (customIconBitmap != null) {
                    Image(
                        bitmap = customIconBitmap,
                        contentDescription = "${item.title} icon",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(StealthBlueTint)
                            .border(1.dp, StealthBlue.copy(alpha = 0.4f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.PushPin,
                            contentDescription = null,
                            tint = StealthBlue,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                Column {
                    Text(
                        text = "Pin MiniApp",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = CraftTextPrimary
                    )
                    Text(
                        text = if (item.iconPath != null) "Using custom icon.png" else "Auto-generated badge icon",
                        style = MaterialTheme.typography.labelSmall,
                        color = MutedSage
                    )
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Customize the Home Screen shortcut label or pin a live Canvas Widget:",
                    style = MaterialTheme.typography.bodySmall,
                    color = CraftTextSecondary
                )
                OutlinedTextField(
                    value = shortcutName,
                    onValueChange = { shortcutName = it },
                    readOnly = shortcutTvEdit.readOnly,
                    label = { Text("Shortcut Label", color = CraftTextSecondary) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (isTv) shortcutTvEdit.stopEditing()
                            else focusManager.clearFocus()
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvKeyboardGate(shortcutTvEdit)
                        .tvDpadEscape(
                            enabled = isTv,
                            focusManager = focusManager,
                            downFocusRequester = liveWidgetFocusRequester
                        )
                        .testTag("shortcut_name_input"),
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = if (isTv) Color(0xFF141923) else CraftDeepWell,
                        unfocusedContainerColor = if (isTv) Color(0xFF141923) else CraftDeepWell,
                        focusedBorderColor = MutedSage,
                        unfocusedBorderColor = CraftBorder,
                        focusedTextColor = CraftTextPrimary,
                        unfocusedTextColor = CraftTextPrimary,
                        cursorColor = MutedSage
                    )
                )
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CraftUtilityButton(
                    onClick = {
                        val pinned = com.example.widget.MiniAppWidgetProvider.pinAppWidget(context, item.path)
                        if (pinned) {
                            Toast.makeText(context, "Pinning widget to Home screen…", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, "Widget pinning unsupported by launcher", Toast.LENGTH_SHORT).show()
                        }
                        onDismiss()
                    },
                    modifier = Modifier
                        .height(40.dp)
                        .focusRequester(liveWidgetFocusRequester)
                ) {
                    Text(
                        text = "Live Widget",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = StealthBlue,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                }

                CraftSatinButton(
                    onClick = { onConfirmPin(shortcutName.trim().ifBlank { item.title }) },
                    modifier = Modifier
                        .height(40.dp)
                        .testTag("confirm_pin_shortcut_button")
                ) {
                    Text(
                        text = "Shortcut",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = MutedSage,
                        modifier = Modifier.padding(horizontal = 14.dp)
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = CraftTextSecondary)
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareTargetSelectorSheet(
    sharedText: String,
    sharedSubject: String?,
    apps: List<MiniAppItem>,
    onDismiss: () -> Unit,
    onSelectApp: (MiniAppItem, String) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var editablePayload by remember(sharedText) { mutableStateOf(sharedText) }
    var filterQuery by remember { mutableStateOf("") }

    val filteredApps = remember(apps, filterQuery) {
        if (filterQuery.isBlank()) apps
        else apps.filter {
            it.title.contains(filterQuery, ignoreCase = true) ||
                it.folderName.contains(filterQuery, ignoreCase = true)
        }
    }

    val focusManager = LocalFocusManager.current
    val isTv = rememberIsAndroidTv()
    val payloadTvEdit = rememberTvTextEditState()
    val filterTvEdit = rememberTvTextEditState()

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
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MutedSageTint)
                            .border(1.dp, MutedSage.copy(alpha = 0.4f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                            tint = MutedSage,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Route Shared Content",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = CraftTextPrimary
                        )
                        Text(
                            text = "Select a MiniApp to receive this payload",
                            style = MaterialTheme.typography.labelSmall,
                            color = MutedSage
                        )
                    }
                }

                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Clear,
                        contentDescription = "Cancel Share",
                        tint = CraftTextSecondary
                    )
                }
            }

            OutlinedTextField(
                value = editablePayload,
                onValueChange = { editablePayload = it },
                readOnly = payloadTvEdit.readOnly,
                label = {
                    Text(
                        text = if (!sharedSubject.isNullOrBlank()) "Shared Payload ($sharedSubject)" else "Shared Text / URL",
                        color = CraftTextSecondary
                    )
                },
                maxLines = 3,
                modifier = Modifier
                    .fillMaxWidth()
                    .tvKeyboardGate(payloadTvEdit)
                    .tvDpadEscape(enabled = isTv && !payloadTvEdit.isEditing, focusManager = focusManager)
                    .testTag("shared_payload_input"),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = if (isTv) Color(0xFF141923) else CraftDeepWell,
                    unfocusedContainerColor = if (isTv) Color(0xFF141923) else CraftDeepWell,
                    focusedBorderColor = MutedSage,
                    unfocusedBorderColor = CraftBorder,
                    focusedTextColor = CraftTextPrimary,
                    unfocusedTextColor = CraftTextPrimary,
                    cursorColor = MutedSage
                )
            )

            if (apps.size > 4) {
                OutlinedTextField(
                    value = filterQuery,
                    onValueChange = { filterQuery = it },
                    readOnly = filterTvEdit.readOnly,
                    placeholder = { Text("Filter MiniApps…", color = CraftTextMuted, fontSize = 13.sp) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = CraftTextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (isTv) filterTvEdit.stopEditing()
                            else focusManager.clearFocus()
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvKeyboardGate(filterTvEdit)
                        .tvDpadEscape(isTv, focusManager),
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = if (isTv) Color(0xFF141923) else CraftDeepWell,
                        unfocusedContainerColor = if (isTv) Color(0xFF141923) else CraftDeepWell,
                        focusedBorderColor = MutedSage,
                        unfocusedBorderColor = CraftBorder,
                        focusedTextColor = CraftTextPrimary,
                        unfocusedTextColor = CraftTextPrimary,
                        cursorColor = MutedSage
                    )
                )
            }

            if (filteredApps.isEmpty()) {
                Text(
                    text = "No MiniApps found in the current directory.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = CraftTextSecondary,
                    modifier = Modifier.padding(vertical = 18.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredApps, key = { "share_${it.id}" }) { app ->
                        val iconBmp = rememberMiniAppIcon(app.iconPath)

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .craftDeepWell(cornerRadius = 18.dp, borderColor = CraftBorder)
                                .tvFocusHighlight(cornerRadius = 18.dp)
                                .clickable { onSelectApp(app, editablePayload) }
                                .padding(12.dp)
                                .testTag("share_target_${app.id.hashCode()}"),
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
                                        .clip(RoundedCornerShape(11.dp))
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(11.dp))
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

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = app.title,
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold),
                                    color = CraftTextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = app.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CraftTextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            CraftSatinButton(
                                onClick = { onSelectApp(app, editablePayload) },
                                cornerRadius = 10.dp,
                                modifier = Modifier.height(36.dp)
                            ) {
                                Text(
                                    text = "Open",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = MutedSage,
                                    modifier = Modifier.padding(horizontal = 12.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
