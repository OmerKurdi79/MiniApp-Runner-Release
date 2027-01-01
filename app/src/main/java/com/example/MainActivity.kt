package com.example

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Looper
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.Settings
import android.webkit.WebSettings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SortByAlpha
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.model.MiniAppItem
import com.example.overlay.FloatingOverlayManager
import com.example.scanner.DirectoryScanner
import com.example.storage.MiniAppBackupManager
import com.example.storage.MiniAppZipImportRules
import com.example.storage.MiniAppZipImporter
import com.example.storage.ZipCollisionInfo
import com.example.ui.AppDataManageSheet
import com.example.ui.CraftSatinButton
import com.example.ui.EmptyLocalAppsCard
import com.example.ui.ExportMiniAppPreviewSheet
import com.example.ui.HeroSubMetricsRow
import com.example.ui.MainHeader
import com.example.ui.MiniAppCard
import com.example.ui.MiniAppUpdatesSheet
import com.example.ui.PermissionNoticeBanner
import com.example.ui.PluginsModalSheet
import com.example.ui.RenameMiniAppDialog
import com.example.ui.RenameShortcutDialog
import com.example.ui.ReorderableMiniAppRow
import com.example.ui.RunnerTopMode
import com.example.ui.SearchBarComponent
import com.example.ui.SettingsModalSheet
import com.example.ui.ShareTargetSelectorSheet
import com.example.ui.StorageConsoleSection
import com.example.ui.TopModePills
import com.example.ui.UpdateSafetyWarningDialog
import com.example.ui.craftDeepWell
import com.example.update.MiniAppUpdateScheduler
import com.example.ui.theme.CraftBorder
import com.example.ui.theme.CraftBorderSubtle
import com.example.ui.theme.CraftSurfaceElevated
import com.example.ui.theme.CraftTextMuted
import com.example.ui.theme.CraftTextPrimary
import com.example.ui.theme.CraftTextSecondary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MutedSage
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.StealthBlue
import com.example.util.NotificationEngine
import com.example.util.openSettingsSafely
import com.example.util.rememberIsAndroidTv
import com.example.util.tvGridColumnCount
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale

class MainActivity : ComponentActivity() {

    companion object {
        @Volatile
        private var webViewWarmed = false
    }

    private var sharedTextState by mutableStateOf<String?>(null)
    private var sharedSubjectState by mutableStateOf<String?>(null)
    private var incomingZipUriState by mutableStateOf<Uri?>(null)
    private var openUpdatesSheetState by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            setTranslucent(false)
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.BLACK)
        )
        extractIncomingIntent(intent)
        scheduleWebViewPrewarm()

        setContent {
            MyApplicationTheme {
                MainScreen(
                    incomingSharedText = sharedTextState,
                    incomingSharedSubject = sharedSubjectState,
                    incomingZipUri = incomingZipUriState,
                    openUpdatesSheetRequest = openUpdatesSheetState,
                    onConsumeSharedText = {
                        sharedTextState = null
                        sharedSubjectState = null
                    },
                    onConsumeZipUri = {
                        incomingZipUriState = null
                    },
                    onConsumeOpenUpdatesSheet = {
                        openUpdatesSheetState = false
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractIncomingIntent(intent)
    }

    private fun scheduleWebViewPrewarm() {
        if (webViewWarmed) return
        val appCtx = applicationContext
        Looper.myQueue().addIdleHandler {
            if (!webViewWarmed) {
                webViewWarmed = true
                try {
                    WebSettings.getDefaultUserAgent(appCtx)
                } catch (_: Throwable) {}
            }
            false
        }
    }

    private fun extractIncomingIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(MiniAppUpdateScheduler.EXTRA_OPEN_UPDATES_SHEET, false) == true) {
            openUpdatesSheetState = true
        }
        when (intent?.action) {
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                    ?: intent.clipData?.let { clip ->
                        if (clip.itemCount > 0) clip.getItemAt(0).coerceToText(this)?.toString() else null
                    }
                val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
                if (!text.isNullOrBlank()) {
                    sharedTextState = text
                    sharedSubjectState = subject
                }
            }
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return
                val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
                if (scheme != "content" && scheme != "file") return
                val displayName = MiniAppZipImporter.resolveDisplayName(this, uri)
                if (MiniAppZipImportRules.shouldHandleViewIntent(intent.type, displayName) ||
                    MiniAppZipImportRules.shouldHandleViewIntent(contentResolver.getType(uri), uri.path)
                ) {
                    incomingZipUriState = uri
                }
            }
        }
    }
}

@Composable
fun MainScreen(
    viewModel: MainViewModel = viewModel(),
    incomingSharedText: String? = null,
    incomingSharedSubject: String? = null,
    incomingZipUri: Uri? = null,
    openUpdatesSheetRequest: Boolean = false,
    onConsumeSharedText: () -> Unit = {},
    onConsumeZipUri: () -> Unit = {},
    onConsumeOpenUpdatesSheet: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    val selectedFolderPath by viewModel.selectedFolderPath.collectAsStateWithLifecycle()
    val launchDisplayConfig by viewModel.launchDisplayConfig.collectAsStateWithLifecycle()
    val trustLocalByDefault by viewModel.trustLocalByDefault.collectAsStateWithLifecycle()
    val bridgePermissionsVersion by viewModel.bridgePermissionsVersion.collectAsStateWithLifecycle()
    val developerConsoleEnabled by viewModel.developerConsoleEnabled.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val localApps by viewModel.filteredLocalApps.collectAsStateWithLifecycle()
    val allLocalApps by viewModel.localApps.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val statusMessage by viewModel.statusMessage.collectAsStateWithLifecycle()
    val sortMode by viewModel.sortMode.collectAsStateWithLifecycle()

    val isTermuxInstalled by viewModel.isTermuxInstalled.collectAsStateWithLifecycle()
    val isTermuxPermissionGranted by viewModel.isTermuxPermissionGranted.collectAsStateWithLifecycle()
    val isShizukuInstalled by viewModel.isShizukuInstalled.collectAsStateWithLifecycle()
    val isShizukuAvailable by viewModel.isShizukuAvailable.collectAsStateWithLifecycle()
    val isShizukuPermissionGranted by viewModel.isShizukuPermissionGranted.collectAsStateWithLifecycle()
    val plugins by viewModel.plugins.collectAsStateWithLifecycle()
    val updatableAppCount by viewModel.updatableAppCount.collectAsStateWithLifecycle()
    val availableUpdates by viewModel.availableUpdates.collectAsStateWithLifecycle()
    val isCheckingUpdates by viewModel.isCheckingUpdates.collectAsStateWithLifecycle()
    val busyUpdateAppStorageId by viewModel.busyUpdateAppStorageId.collectAsStateWithLifecycle()
    val isUpdatingAll by viewModel.isUpdatingAll.collectAsStateWithLifecycle()
    val updateCheckSchedule by viewModel.updateCheckSchedule.collectAsStateWithLifecycle()
    val lastUpdateCheckAtMs by viewModel.lastUpdateCheckAtMs.collectAsStateWithLifecycle()
    val pendingUpdateWarning by viewModel.pendingUpdateWarning.collectAsStateWithLifecycle()

    val storageOverview by viewModel.storageOverview.collectAsStateWithLifecycle()
    val isStorageBusy by viewModel.isStorageBusy.collectAsStateWithLifecycle()
    val inspectedAppKeys by viewModel.inspectedAppKeys.collectAsStateWithLifecycle()

    var activeMode by remember { mutableStateOf(RunnerTopMode.APPS) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var showPluginsSheet by remember { mutableStateOf(false) }
    var showUpdatesSheet by remember { mutableStateOf(false) }
    var pendingZipCollision by remember { mutableStateOf<ZipCollisionInfo?>(null) }
    var appPendingManage by remember { mutableStateOf<MiniAppItem?>(null) }
    var exportPreview by remember { mutableStateOf<MiniAppBackupManager.ExportPreview?>(null) }
    var appPendingRename by remember { mutableStateOf<MiniAppItem?>(null) }
    var appPendingShortcutPin by remember { mutableStateOf<MiniAppItem?>(null) }
    var pendingSingleBackup by remember { mutableStateOf<Pair<MiniAppItem, Boolean>?>(null) }
    var pendingAllBackupRequest by remember { mutableStateOf<PendingAllBackupRequest?>(null) }
    var pendingRestoreTargetApp by remember { mutableStateOf<MiniAppItem?>(null) }

    val isTv = rememberIsAndroidTv()
    val lazyListState = rememberLazyListState()
    val tvCardFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val tvHeaderRefreshFocusRequester = remember { FocusRequester() }
    var hasAppliedInitialTvFocus by remember { mutableStateOf(false) }
    var lastLaunchedAppId by remember { mutableStateOf<String?>(null) }
    var pendingRestoreTvFocus by remember { mutableStateOf(false) }
    var restoreTvFocusTick by remember { mutableIntStateOf(0) }

    // Drag-to-reorder live state
    var draggingAppId by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    val latestAllApps by rememberUpdatedState(allLocalApps)
    val itemSwapThresholdPx = remember(density) { with(density) { 78.dp.toPx() } }

    var hasStoragePermission by remember { mutableStateOf(checkStoragePermission(context)) }
    var commonPermissionsGrantedCount by remember { mutableStateOf(countGrantedCommonPermissions(context)) }
    val totalCommonPermissions = remember { getCommonRuntimePermissions().size }
    var isBatteryUnrestricted by remember { mutableStateOf(checkBatteryUnrestricted(context)) }
    var hasOverlayPermission by remember { mutableStateOf(FloatingOverlayManager.hasOverlayPermission(context)) }
    var canUseFullScreenIntent by remember { mutableStateOf(NotificationEngine.canUseFullScreenIntent(context)) }

    val rootFolderName = remember(selectedFolderPath) {
        File(selectedFolderPath).name.ifBlank { "MiniApps" }
    }

    // Return to Apps tab on system Back when in Reorder or Storage mode
    BackHandler(enabled = activeMode != RunnerTopMode.APPS) {
        activeMode = RunnerTopMode.APPS
        draggingAppId = null
        dragOffsetY = 0f
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasStoragePermission = checkStoragePermission(context)
                commonPermissionsGrantedCount = countGrantedCommonPermissions(context)
                isBatteryUnrestricted = checkBatteryUnrestricted(context)
                hasOverlayPermission = FloatingOverlayManager.hasOverlayPermission(context)
                canUseFullScreenIntent = NotificationEngine.canUseFullScreenIntent(context)
                viewModel.refreshIntegrationStatus()
                if (hasStoragePermission) {
                    viewModel.scanCurrentDirectory(force = false)
                }
                if (isTv && pendingRestoreTvFocus && lastLaunchedAppId != null) {
                    restoreTvFocusTick++
                }
                com.example.widget.MiniAppWidgetProvider.runCatchUpAutoRefreshesIfDueAsync(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val legacyPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasStoragePermission = isGranted
        if (isGranted) viewModel.scanCurrentDirectory()
    }

    val commonPermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        commonPermissionsGrantedCount = countGrantedCommonPermissions(context)
        Toast.makeText(context, "Permissions updated", Toast.LENGTH_SHORT).show()
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            val resolvedPath = resolveDocTreePath(uri)
            viewModel.setDirectoryPath(resolvedPath ?: DirectoryScanner.DEFAULT_DIR.absolutePath)
        }
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? ->
        val singleReq = pendingSingleBackup
        val allReq = pendingAllBackupRequest
        pendingSingleBackup = null
        pendingAllBackupRequest = null

        if (uri != null) {
            when {
                singleReq != null -> viewModel.exportSingleAppBackupToUri(singleReq.first, singleReq.second, uri)
                allReq != null -> viewModel.exportAllAppsBackupToUri(
                    includeAppFiles = allReq.includeAppFiles,
                    destUri = uri,
                    selectedIds = allReq.selectedIds,
                    includeState = allReq.includeState,
                    includeHeavyData = allReq.includeHeavyData
                )
            }
        }
    }

    val restoreBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val target = pendingRestoreTargetApp
        pendingRestoreTargetApp = null
        if (uri != null) {
            viewModel.restoreBackupFromUri(uri, target)
        }
    }

    val importZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.checkZipImportCollision(uri) { collision ->
                if (collision != null) {
                    pendingZipCollision = collision
                } else {
                    viewModel.importMiniAppZip(uri)
                }
            }
        }
    }

    var pendingConfirmZipUri by remember { mutableStateOf<Uri?>(null) }

    LaunchedEffect(incomingZipUri) {
        val uri = incomingZipUri ?: return@LaunchedEffect
        onConsumeZipUri()
        if (!viewModel.hasConfiguredRootDir()) {
            pendingConfirmZipUri = uri
        } else {
            viewModel.checkZipImportCollision(uri) { collision ->
                if (collision != null) {
                    pendingZipCollision = collision
                } else {
                    viewModel.importMiniAppZip(uri)
                }
            }
        }
    }

    LaunchedEffect(openUpdatesSheetRequest) {
        if (openUpdatesSheetRequest) {
            onConsumeOpenUpdatesSheet()
            showUpdatesSheet = true
            viewModel.checkAllMiniAppUpdates(forceFresh = false)
        }
    }

    LaunchedEffect(statusMessage) {
        statusMessage?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            viewModel.clearStatusMessage()
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            val tvColumns = if (isTv) tvGridColumnCount(maxWidth.value) else 1
            val horizontalPad = if (isTv) 40.dp else 16.dp
            val maxContentWidth = if (isTv) 1280.dp else 520.dp
            val listTopPad = if (isTv) 24.dp else 8.dp
            val listBottomPad = if (isTv) 48.dp else 36.dp

            LaunchedEffect(restoreTvFocusTick, activeMode, localApps, tvColumns) {
                if (!isTv || !pendingRestoreTvFocus || activeMode != RunnerTopMode.APPS) return@LaunchedEffect
                val targetId = lastLaunchedAppId ?: return@LaunchedEffect
                val appIndex = localApps.indexOfFirst { it.id == targetId }
                if (appIndex < 0) return@LaunchedEffect
                pendingRestoreTvFocus = false
                val headerItems = 4 + (if (!hasStoragePermission) 1 else 0)
                val targetRowIndex = headerItems + (appIndex / tvColumns.coerceAtLeast(1))
                runCatching { lazyListState.animateScrollToItem(targetRowIndex) }
                delay(60L)
                runCatching { tvCardFocusRequesters[targetId]?.requestFocus() }
            }

            LaunchedEffect(isTv, activeMode, isScanning, localApps.firstOrNull()?.id) {
                if (!isTv || hasAppliedInitialTvFocus || activeMode != RunnerTopMode.APPS) return@LaunchedEffect
                if (localApps.isNotEmpty()) {
                    delay(80L)
                    val firstId = localApps.first().id
                    val requester = tvCardFocusRequesters[firstId]
                    if (requester != null && runCatching { requester.requestFocus() }.isSuccess) {
                        hasAppliedInitialTvFocus = true
                    }
                } else if (!isScanning) {
                    // Brief wait so an imminent initial scan can still land focus on the first card
                    delay(250L)
                    if (!hasAppliedInitialTvFocus && !isScanning && localApps.isEmpty()) {
                        runCatching { tvHeaderRefreshFocusRequester.requestFocus() }
                        hasAppliedInitialTvFocus = true
                    }
                }
            }

            LazyColumn(
                state = lazyListState,
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = maxContentWidth)
                    .padding(horizontal = horizontalPad),
                contentPadding = PaddingValues(top = listTopPad, bottom = listBottomPad),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 1. Float-on-Black Console Header
                item(key = "header") {
                    MainHeader(
                        isScanning = isScanning,
                        rootFolderName = rootFolderName,
                        refreshFocusRequester = if (isTv) tvHeaderRefreshFocusRequester else null,
                        onImportZip = {
                            runCatching {
                                importZipLauncher.launch(
                                    arrayOf(
                                        "application/zip",
                                        "application/x-zip-compressed",
                                        "application/octet-stream"
                                    )
                                )
                            }.onFailure {
                                Toast.makeText(context, "No document picker available on this device", Toast.LENGTH_SHORT).show()
                            }
                        },
                        onRefresh = { viewModel.scanCurrentDirectory() },
                        onOpenSettings = {
                            commonPermissionsGrantedCount = countGrantedCommonPermissions(context)
                            isBatteryUnrestricted = checkBatteryUnrestricted(context)
                            canUseFullScreenIntent = NotificationEngine.canUseFullScreenIntent(context)
                            viewModel.refreshIntegrationStatus()
                            showSettingsSheet = true
                        }
                    )
                }

                // 2. Locked Top Mode Pills (Apps | Reorder | Storage) with 2.5dp Muted Sage underline
                item(key = "top_mode_pills") {
                    TopModePills(
                        selectedMode = activeMode,
                        appCount = allLocalApps.size,
                        onSelectMode = { nextMode ->
                            draggingAppId = null
                            dragOffsetY = 0f
                            if (nextMode == RunnerTopMode.STORAGE) {
                                viewModel.refreshStorageOverview()
                            }
                            activeMode = nextMode
                        }
                    )
                }

                // 3. Storage Permission Notice (if missing)
                if (!hasStoragePermission) {
                    item(key = "permission_banner") {
                        PermissionNoticeBanner(
                            onRequestPermission = {
                                requestAllFilesStoragePermission(context, legacyPermissionLauncher::launch)
                            }
                        )
                    }
                }

                // 4. Mode-Specific Console Content (0ms Instant Snap)
                when (activeMode) {
                    RunnerTopMode.APPS -> {
                        // Deep Well Search Bar
                        item(key = "search_bar") {
                            SearchBarComponent(
                                query = searchQuery,
                                onQueryChange = { viewModel.updateSearchQuery(it) }
                            )
                        }

                        // Section label row
                        item(key = "apps_section_label") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val sectionHeaderText = when (sortMode) {
                                    MiniAppSortMode.RECENTLY_ADDED -> "RECENTLY ADDED • ${localApps.size}"
                                    MiniAppSortMode.CUSTOM -> "CUSTOM ORDER • ${localApps.size}"
                                    MiniAppSortMode.ALPHABETICAL -> "MINI-APPS • ${localApps.size}"
                                }
                                Text(
                                    text = sectionHeaderText,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = JetBrainsMonoFontFamily,
                                        letterSpacing = 0.8.sp
                                    ),
                                    color = CraftTextSecondary
                                )

                                if (allLocalApps.size > 1) {
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { activeMode = RunnerTopMode.REORDER }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                            .testTag("quick_reorder_link"),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.SwapVert,
                                            contentDescription = null,
                                            tint = MutedSage,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = "Reorder",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                            color = MutedSage
                                        )
                                    }
                                }
                            }
                        }

                        if (localApps.isEmpty()) {
                            item(key = "empty_apps") {
                                EmptyLocalAppsCard(
                                    isFiltered = searchQuery.isNotBlank(),
                                    onOpenSettings = {
                                        commonPermissionsGrantedCount = countGrantedCommonPermissions(context)
                                        viewModel.refreshIntegrationStatus()
                                        showSettingsSheet = true
                                    },
                                    onImportZip = {
                                        runCatching {
                                            importZipLauncher.launch(
                                                arrayOf(
                                                    "application/zip",
                                                    "application/x-zip-compressed",
                                                    "application/octet-stream"
                                                )
                                            )
                                        }.onFailure {
                                            Toast.makeText(context, "No document picker available on this device", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    onClearFilter = { viewModel.updateSearchQuery("") }
                                )
                            }
                        } else if (isTv && tvColumns > 1) {
                            val appRows = localApps.chunked(tvColumns)
                            itemsIndexed(
                                items = appRows,
                                key = { rowIdx, row -> "tv_row_${rowIdx}_${row.first().id}" }
                            ) { _, rowApps ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    for (app in rowApps) {
                                        val cardReq = tvCardFocusRequesters.getOrPut(app.id) { FocusRequester() }
                                        MiniAppCard(
                                            item = app,
                                            storageUsage = storageOverview.perAppUsage[app.storageId],
                                            cardFocusRequester = cardReq,
                                            inTvGrid = true,
                                            modifier = Modifier.weight(1f),
                                            onLaunch = {
                                                lastLaunchedAppId = app.id
                                                pendingRestoreTvFocus = true
                                                WebAppActivity.launch(context, app.path, app.title)
                                            },
                                            onRename = { appPendingRename = app },
                                            onPinToHome = { appPendingShortcutPin = app },
                                            onManageData = {
                                                viewModel.refreshStorageOverview()
                                                appPendingManage = app
                                            }
                                        )
                                    }
                                    repeat(tvColumns - rowApps.size) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        } else {
                            items(localApps, key = { it.id }) { app ->
                                val cardReq = if (isTv) tvCardFocusRequesters.getOrPut(app.id) { FocusRequester() } else null
                                MiniAppCard(
                                    item = app,
                                    storageUsage = storageOverview.perAppUsage[app.storageId],
                                    cardFocusRequester = cardReq,
                                    onLaunch = {
                                        if (isTv) {
                                            lastLaunchedAppId = app.id
                                            pendingRestoreTvFocus = true
                                        }
                                        WebAppActivity.launch(context, app.path, app.title)
                                    },
                                    onRename = {
                                        appPendingRename = app
                                    },
                                    onPinToHome = {
                                        appPendingShortcutPin = app
                                    },
                                    onManageData = {
                                        viewModel.refreshStorageOverview()
                                        appPendingManage = app
                                    }
                                )
                            }
                        }
                    }

                    RunnerTopMode.REORDER -> {
                        item(key = "reorder_toolbar") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .craftDeepWell(cornerRadius = 18.dp, borderColor = CraftBorder)
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "CUSTOM ORDER & RENAME",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = JetBrainsMonoFontFamily,
                                                letterSpacing = 0.8.sp
                                            ),
                                            color = MutedSage
                                        )
                                        Text(
                                            text = stringResource(R.string.reorder_hint),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = CraftTextSecondary
                                        )
                                    }

                                    CraftSatinButton(
                                        onClick = {
                                            draggingAppId = null
                                            dragOffsetY = 0f
                                            activeMode = RunnerTopMode.APPS
                                        },
                                        cornerRadius = 10.dp,
                                        modifier = Modifier
                                            .height(36.dp)
                                            .testTag("done_reorder_button")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                tint = MutedSage,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Text(
                                                text = stringResource(R.string.done_reordering),
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                color = CraftTextPrimary
                                            )
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    val isRecentActive = sortMode == MiniAppSortMode.RECENTLY_ADDED
                                    val isAlphaActive = sortMode == MiniAppSortMode.ALPHABETICAL

                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(
                                                if (isRecentActive) MutedSage.copy(alpha = 0.14f) else CraftSurfaceElevated
                                            )
                                            .border(
                                                1.dp,
                                                if (isRecentActive) MutedSage.copy(alpha = 0.7f) else CraftBorderSubtle,
                                                RoundedCornerShape(10.dp)
                                            )
                                            .clickable { viewModel.setSortRecentlyAdded() }
                                            .padding(horizontal = 10.dp, vertical = 9.dp)
                                            .testTag("sort_recently_added_button"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Schedule,
                                                contentDescription = null,
                                                tint = if (isRecentActive) MutedSage else StealthBlue,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Text(
                                                text = stringResource(R.string.sort_recently_added),
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                color = if (isRecentActive) MutedSage else CraftTextPrimary
                                            )
                                        }
                                    }

                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(
                                                if (isAlphaActive) StealthBlue.copy(alpha = 0.14f) else CraftSurfaceElevated
                                            )
                                            .border(
                                                1.dp,
                                                if (isAlphaActive) StealthBlue.copy(alpha = 0.7f) else CraftBorderSubtle,
                                                RoundedCornerShape(10.dp)
                                            )
                                            .clickable { viewModel.resetCustomOrder() }
                                            .padding(horizontal = 10.dp, vertical = 9.dp)
                                            .testTag("reset_order_button"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.SortByAlpha,
                                                contentDescription = null,
                                                tint = if (isAlphaActive) StealthBlue else CraftTextSecondary,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Text(
                                                text = stringResource(R.string.reset_order),
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                color = if (isAlphaActive) StealthBlue else CraftTextPrimary
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (allLocalApps.isEmpty()) {
                            item(key = "empty_reorder") {
                                EmptyLocalAppsCard(
                                    isFiltered = false,
                                    onOpenSettings = { showSettingsSheet = true }
                                )
                            }
                        } else {
                            itemsIndexed(allLocalApps, key = { _, item -> "reorder_${item.id}" }) { index, app ->
                                val isDragging = draggingAppId == app.id
                                ReorderableMiniAppRow(
                                    item = app,
                                    index = index,
                                    totalCount = allLocalApps.size,
                                    isDragging = isDragging,
                                    dragOffsetY = if (isDragging) dragOffsetY else 0f,
                                    onDragStart = {
                                        draggingAppId = app.id
                                        dragOffsetY = 0f
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    onDragDelta = { deltaY ->
                                        dragOffsetY += deltaY
                                        var curIdx = latestAllApps.indexOfFirst { it.id == app.id }
                                        if (curIdx != -1) {
                                            while (dragOffsetY > itemSwapThresholdPx && curIdx < latestAllApps.lastIndex) {
                                                viewModel.moveMiniAppInMemory(curIdx, curIdx + 1)
                                                dragOffsetY -= itemSwapThresholdPx
                                                curIdx++
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            }
                                            while (dragOffsetY < -itemSwapThresholdPx && curIdx > 0) {
                                                viewModel.moveMiniAppInMemory(curIdx, curIdx - 1)
                                                dragOffsetY += itemSwapThresholdPx
                                                curIdx--
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            }
                                        }
                                    },
                                    onDragEnd = {
                                        draggingAppId = null
                                        dragOffsetY = 0f
                                        viewModel.commitCustomOrder()
                                    },
                                    onMoveUp = {
                                        viewModel.moveMiniAppByDelta(app, -1)
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    },
                                    onMoveDown = {
                                        viewModel.moveMiniAppByDelta(app, 1)
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    },
                                    onRename = {
                                        appPendingRename = app
                                    }
                                )
                            }
                        }
                    }

                    RunnerTopMode.STORAGE -> {
                        item(key = "storage_console") {
                            StorageConsoleSection(
                                apps = allLocalApps,
                                overview = storageOverview,
                                isBusy = isStorageBusy,
                                selectedFolderPath = selectedFolderPath,
                                onRefresh = { viewModel.refreshStorageOverview() },
                                onSelectApp = { chosenApp ->
                                    viewModel.refreshStorageOverview()
                                    appPendingManage = chosenApp
                                },
                                onClearWebViewCache = { viewModel.clearWebViewCache() },
                                onClearLegacyWebViewStorage = { viewModel.clearLegacyWebViewStorage() },
                                onDeleteOrphanedData = { orphan ->
                                    viewModel.deleteOrphanedAppData(orphan.storageId, orphan.lastKnownTitle)
                                },
                                onDeleteOrphanedHeavyData = { heavy ->
                                    viewModel.deleteOrphanedHeavyData(heavy.folderName)
                                },
                                onDeleteCachedVideo = { vid ->
                                    viewModel.deleteCachedVideo(vid.cacheKey, vid.title)
                                },
                                onClearAllVideoCache = {
                                    viewModel.clearAllVideoOfflineCache()
                                },
                                onClearTorrServerCache = { stopDaemon ->
                                    viewModel.clearTorrServerCache(stopDaemon)
                                },
                                onRequestBackupAll = { includeAppFiles, selectedIds, includeState, includeHeavyData ->
                                    pendingSingleBackup = null
                                    pendingAllBackupRequest = PendingAllBackupRequest(
                                        includeAppFiles = includeAppFiles,
                                        selectedIds = selectedIds,
                                        includeState = includeState,
                                        includeHeavyData = includeHeavyData
                                    )
                                    runCatching {
                                        exportBackupLauncher.launch(
                                            MiniAppBackupManager.suggestAllAppsBackupFilename(includeAppFiles)
                                        )
                                    }.onFailure {
                                        pendingAllBackupRequest = null
                                        Toast.makeText(context, "No document picker available on this device", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                onRequestRestoreGlobal = {
                                    pendingRestoreTargetApp = null
                                    restoreBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    // Per-MiniApp Data Inspector, Clear, Backup/Restore, Permissions, Source Rename & Folder Delete Sheet
    appPendingManage?.let { targetApp ->
        val freshApp = allLocalApps.find { it.id == targetApp.id } ?: targetApp
        val bridgePermissions = remember(freshApp.storageId, bridgePermissionsVersion) {
            viewModel.getBridgePermissions(freshApp.storageId)
        }
        val appUpdateCandidate = availableUpdates.find { it.app.storageId == freshApp.storageId }
        AppDataManageSheet(
            app = freshApp,
            usage = storageOverview.perAppUsage[freshApp.storageId],
            keys = inspectedAppKeys,
            isBusy = isStorageBusy,
            trustLocalByDefault = trustLocalByDefault,
            bridgePermissions = bridgePermissions,
            onSetBridgePermission = { group, decision ->
                viewModel.setBridgePermission(freshApp.storageId, group, decision)
            },
            updateCandidate = appUpdateCandidate,
            isCheckingUpdates = isCheckingUpdates,
            isUpdateBusy = busyUpdateAppStorageId == freshApp.storageId || isUpdatingAll,
            onCheckAppUpdate = { viewModel.checkSingleMiniAppUpdate(freshApp) },
            onShareUpdateDiff = { candidate ->
                viewModel.shareMiniAppUpdateDiff(candidate) { shareIntent ->
                    runCatching { context.startActivity(shareIntent) }.onFailure {
                        Toast.makeText(context, "No app available to share diff", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onApplyUpdate = { candidate -> viewModel.applyMiniAppUpdate(candidate) },
            onDismiss = { appPendingManage = null },
            onRenameApp = {
                appPendingManage = null
                appPendingRename = freshApp
            },
            onLoadKeys = { viewModel.loadKeysForApp(freshApp.storageId) },
            onDeleteSingleKey = { key -> viewModel.deleteSingleKey(freshApp.storageId, key) },
            onClearAppData = { viewModel.clearMiniAppData(freshApp) },
            onQuickBackup = { includeFiles -> viewModel.quickBackupSingleApp(freshApp, includeFiles) },
            onExportBackupPicker = { includeFiles ->
                pendingAllBackupRequest = null
                pendingSingleBackup = Pair(freshApp, includeFiles)
                exportBackupLauncher.launch(
                    MiniAppBackupManager.suggestSingleAppBackupFilename(freshApp, includeFiles)
                )
            },
            onExportShareMiniApp = {
                viewModel.loadExportPreview(freshApp) { preview ->
                    exportPreview = preview
                }
            },
            onRestoreBackup = {
                pendingRestoreTargetApp = freshApp
                restoreBackupLauncher.launch(arrayOf("application/zip", "application/json", "*/*"))
            },
            onDeleteMiniApp = { alsoClearData ->
                viewModel.deleteMiniApp(freshApp, alsoClearData) {
                    appPendingManage = null
                }
            }
        )
    }

    exportPreview?.let { preview ->
        ExportMiniAppPreviewSheet(
            preview = preview,
            isBusy = isStorageBusy,
            onDismiss = { exportPreview = null },
            onConfirmShare = { selectedPaths ->
                exportPreview = null
                viewModel.exportMiniAppForShare(preview.item, selectedPaths) { shareIntent ->
                    runCatching {
                        context.startActivity(shareIntent)
                    }.onFailure {
                        Toast.makeText(context, "No app available to share .miniapp file", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    pendingConfirmZipUri?.let { zipUri ->
        val zipDisplayName = remember(zipUri) { MiniAppZipImporter.resolveDisplayName(context, zipUri) }
        AlertDialog(
            onDismissRequest = { pendingConfirmZipUri = null },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(25.dp),
            titleContentColor = CraftTextPrimary,
            textContentColor = CraftTextSecondary,
            title = { Text("Import MiniApp?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "No MiniApps directory is set up yet. Import \"$zipDisplayName\" into:\n$selectedFolderPath",
                    style = MaterialTheme.typography.bodySmall,
                    color = CraftTextSecondary
                )
            },
            confirmButton = {
                CraftSatinButton(
                    onClick = {
                        pendingConfirmZipUri = null
                        viewModel.importMiniAppZip(zipUri)
                    },
                    modifier = Modifier.height(40.dp)
                ) {
                    Text(
                        text = "Import",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = MutedSage,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingConfirmZipUri = null }) {
                    Text("Cancel", color = CraftTextSecondary)
                }
            }
        )
    }

    // Source-Level MiniApp Rename Dialog (HTML <title> + Disk Folder/File + Storage Migration)
    appPendingRename?.let { targetApp ->
        RenameMiniAppDialog(
            item = targetApp,
            isBusy = isStorageBusy,
            onDismiss = { appPendingRename = null },
            onConfirmRename = { newTitle, newSourceName ->
                viewModel.renameMiniApp(
                    item = targetApp,
                    newTitle = newTitle,
                    newSourceName = newSourceName
                ) {
                    appPendingRename = null
                }
            }
        )
    }

    // Pin Shortcut / Live Canvas Widget Dialog
    appPendingShortcutPin?.let { targetApp ->
        RenameShortcutDialog(
            item = targetApp,
            onDismiss = { appPendingShortcutPin = null },
            onConfirmPin = { customShortcutName ->
                viewModel.pinAppToHomeScreen(context, targetApp, customShortcutName)
                appPendingShortcutPin = null
            }
        )
    }

    // Android Share Sheet Receiver & App Router (ACTION_SEND)
    if (!incomingSharedText.isNullOrBlank()) {
        ShareTargetSelectorSheet(
            sharedText = incomingSharedText,
            sharedSubject = incomingSharedSubject,
            apps = allLocalApps,
            onDismiss = onConsumeSharedText,
            onSelectApp = { chosenApp, editedPayload ->
                onConsumeSharedText()
                WebAppActivity.launch(
                    context = context,
                    path = chosenApp.path,
                    title = chosenApp.title,
                    sharedText = editedPayload,
                    sharedSubject = incomingSharedSubject
                )
            }
        )
    }

    // Console & Directory Settings Sheet
    if (showSettingsSheet) {
        SettingsModalSheet(
            selectedFolderPath = selectedFolderPath,
            launchDisplayConfig = launchDisplayConfig,
            storageOverview = storageOverview,
            isTermuxInstalled = isTermuxInstalled,
            isTermuxPermissionGranted = isTermuxPermissionGranted,
            isShizukuInstalled = isShizukuInstalled,
            isShizukuAvailable = isShizukuAvailable,
            isShizukuPermissionGranted = isShizukuPermissionGranted,
            pluginCount = plugins.size,
            pluginAttentionCount = plugins.count {
                it.trustStatus == com.example.plugin.PluginTrustStatus.APPROVAL_REQUIRED ||
                    it.trustStatus == com.example.plugin.PluginTrustStatus.SIGNATURE_CHANGED
            },
            updatableAppCount = updatableAppCount,
            availableUpdatesCount = availableUpdates.size,
            commonPermissionsGrantedCount = commonPermissionsGrantedCount,
            totalCommonPermissions = totalCommonPermissions,
            isBatteryUnrestricted = isBatteryUnrestricted,
            hasOverlayPermission = hasOverlayPermission,
            canUseFullScreenIntent = canUseFullScreenIntent,
            trustLocalByDefault = trustLocalByDefault,
            developerConsoleEnabled = developerConsoleEnabled,
            onDismiss = { showSettingsSheet = false },
            onUpdateLaunchDisplayConfig = { viewModel.updateLaunchDisplayConfig(it) },
            onSetTrustLocalByDefault = { viewModel.setTrustLocalByDefault(it) },
            onSetDeveloperConsoleEnabled = { viewModel.setDeveloperConsoleEnabled(it) },
            onPickFolder = { folderPickerLauncher.launch(null) },
            onApplyManualPath = { viewModel.setDirectoryPath(it) },
            onRefreshIntegrations = {
                commonPermissionsGrantedCount = countGrantedCommonPermissions(context)
                isBatteryUnrestricted = checkBatteryUnrestricted(context)
                hasOverlayPermission = FloatingOverlayManager.hasOverlayPermission(context)
                canUseFullScreenIntent = NotificationEngine.canUseFullScreenIntent(context)
                viewModel.refreshIntegrationStatus()
            },
            onGrantTermux = { viewModel.grantTermuxPermission() },
            onRequestShizuku = { viewModel.requestShizukuPermission() },
            onOpenPlugins = {
                viewModel.refreshPlugins()
                showPluginsSheet = true
            },
            onOpenUpdates = {
                showUpdatesSheet = true
                if (availableUpdates.isEmpty() && !isCheckingUpdates) {
                    viewModel.checkAllMiniAppUpdates(forceFresh = false)
                }
            },
            onRefreshWidgets = { viewModel.refreshHomeWidgets(context) },
            onOpenStorageTab = {
                viewModel.refreshStorageOverview()
                activeMode = RunnerTopMode.STORAGE
            },
            onRequestCommonPermissions = {
                commonPermissionsLauncher.launch(getCommonRuntimePermissions().toTypedArray())
            },
            onRequestBatteryUnrestricted = {
                requestBatteryUnrestricted(context)
            },
            onRequestOverlayPermission = {
                FloatingOverlayManager.requestOverlayPermission(context)
            },
            onRequestFullScreenIntent = {
                NotificationEngine.openFullScreenIntentSettings(context)
            }
        )
    }

    if (showPluginsSheet) {
        PluginsModalSheet(
            plugins = plugins,
            onDismiss = { showPluginsSheet = false },
            onRefresh = { viewModel.refreshPlugins() },
            onApprovePlugin = { viewModel.approvePlugin(it) },
            onRevokePlugin = { viewModel.revokePlugin(it) },
            onStopPlugin = { viewModel.stopPlugin(it) },
            onSetActivePlugin = { id, pkg -> viewModel.setActivePlugin(id, pkg) }
        )
    }

    if (showUpdatesSheet) {
        MiniAppUpdatesSheet(
            updatableAppCount = updatableAppCount,
            candidates = availableUpdates,
            isChecking = isCheckingUpdates,
            busyAppStorageId = busyUpdateAppStorageId,
            isUpdatingAll = isUpdatingAll,
            schedule = updateCheckSchedule,
            lastCheckAtMs = lastUpdateCheckAtMs,
            onDismiss = { showUpdatesSheet = false },
            onCheckAll = { viewModel.checkAllMiniAppUpdates(forceFresh = true) },
            onUpdateAll = { viewModel.updateAllMiniAppUpdates() },
            onShareDiff = { candidate ->
                viewModel.shareMiniAppUpdateDiff(candidate) { shareIntent ->
                    runCatching { context.startActivity(shareIntent) }.onFailure {
                        Toast.makeText(context, "No app available to share diff", Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onApplyUpdate = { candidate -> viewModel.applyMiniAppUpdate(candidate) },
            onSelectSchedule = { viewModel.setUpdateCheckSchedule(it) }
        )
    }

    pendingZipCollision?.let { collision ->
        AlertDialog(
            onDismissRequest = { pendingZipCollision = null },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(25.dp),
            titleContentColor = CraftTextPrimary,
            textContentColor = CraftTextSecondary,
            title = { Text("Folder Already Exists", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "\"${collision.existingDir.name}\" already exists. Update in-place to keep localStorage, IndexedDB, and permissions intact, or import as a separate copy.",
                    style = MaterialTheme.typography.bodySmall,
                    color = CraftTextSecondary
                )
            },
            confirmButton = {
                CraftSatinButton(
                    onClick = {
                        val target = collision
                        pendingZipCollision = null
                        viewModel.importMiniAppZip(target.uri, replaceExistingDir = target.existingDir)
                    },
                    modifier = Modifier.height(40.dp)
                ) {
                    Text(
                        text = "Update In-Place",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = MutedSage,
                        modifier = Modifier.padding(horizontal = 14.dp)
                    )
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { pendingZipCollision = null }) {
                        Text("Cancel", color = CraftTextSecondary)
                    }
                    TextButton(
                        onClick = {
                            val target = collision
                            pendingZipCollision = null
                            viewModel.importMiniAppZip(target.uri, replaceExistingDir = null)
                        }
                    ) {
                        Text("New Copy", color = StealthBlue)
                    }
                }
            }
        )
    }

    pendingUpdateWarning?.let { (candidate, report) ->
        UpdateSafetyWarningDialog(
            appName = candidate.app.title,
            report = report,
            onDismiss = { viewModel.dismissPendingUpdateWarning() },
            onConfirmProceed = {
                viewModel.dismissPendingUpdateWarning()
                viewModel.applyMiniAppUpdate(
                    candidate = candidate,
                    allowRepoWarning = true,
                    allowOriginWarning = true
                )
            }
        )
    }
}

fun checkBatteryUnrestricted(context: Context): Boolean {
    return try {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        pm.isIgnoringBatteryOptimizations(context.packageName)
    } catch (_: Exception) {
        false
    }
}

fun requestBatteryUnrestricted(context: Context) {
    val candidates = listOf(
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
        },
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    )
    openSettingsSafely(context, candidates)
}

fun requestAllFilesStoragePermission(context: Context, launchLegacyPermission: (String) -> Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val candidates = listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:${context.packageName}")
            },
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        )
        openSettingsSafely(context, candidates)
    } else {
        launchLegacyPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
}

fun getCommonRuntimePermissions(): List<String> {
    val list = mutableListOf(
        Manifest.permission.CAMERA,
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        list.add(Manifest.permission.POST_NOTIFICATIONS)
        list.add(Manifest.permission.READ_MEDIA_IMAGES)
        list.add(Manifest.permission.READ_MEDIA_VIDEO)
        list.add(Manifest.permission.READ_MEDIA_AUDIO)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        list.add(Manifest.permission.BLUETOOTH_CONNECT)
        list.add(Manifest.permission.BLUETOOTH_SCAN)
    }
    return list
}

fun countGrantedCommonPermissions(context: Context): Int {
    return getCommonRuntimePermissions().count { perm ->
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }
}

fun checkStoragePermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
    }
}

private data class PendingAllBackupRequest(
    val includeAppFiles: Boolean,
    val selectedIds: Set<String>,
    val includeState: Boolean,
    val includeHeavyData: Boolean
)

fun resolveDocTreePath(uri: Uri): String? {
    return try {
        val docId = DocumentsContract.getTreeDocumentId(uri)
        val split = docId.split(":")
        val type = split[0]
        if ("primary".equals(type, ignoreCase = true)) {
            val relativePath = if (split.size > 1) split[1] else ""
            "${Environment.getExternalStorageDirectory().absolutePath}/$relativePath"
        } else {
            "/storage/$type/${if (split.size > 1) split[1] else ""}"
        }
    } catch (_: Exception) {
        null
    }
}

fun formatFileSize(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB")
    val digitGroups = (Math.log10(bytes.toDouble()) / Math.log10(1024.0)).toInt()
    val value = bytes / Math.pow(1024.0, digitGroups.toDouble())
    return String.format(Locale.US, "%.1f %s", value, units[digitGroups.coerceAtMost(units.size - 1)])
}
