package com.example

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.bridge.BridgePermissionDecision
import com.example.bridge.BridgePermissionGroup
import com.example.bridge.BridgePermissionManager
import com.example.bridge.ShizukuBridge
import com.example.bridge.TermuxBridge
import com.example.model.MiniAppItem
import com.example.plugin.PluginInfo
import com.example.plugin.PluginManager
import com.example.plugin.PluginTrustStatus
import com.example.scanner.DirectoryScanner
import com.example.torrent.TorrServerManager
import com.example.storage.AutoBackupScheduler
import com.example.storage.MiniAppBackupManager
import com.example.storage.MiniAppStorageManager
import com.example.storage.MiniAppZipImporter
import com.example.storage.StorageKeyEntry
import com.example.storage.StorageOverview
import com.example.storage.ZipCollisionInfo
import com.example.storage.ZipImportResult
import com.example.update.MiniAppUpdateScheduler
import com.example.update.MiniAppUpdater
import com.example.update.StagedSafetyReport
import com.example.update.UpdateCandidate
import com.example.update.UpdateCheckSchedule
import com.example.util.LaunchDisplayConfig
import com.example.util.ShortcutHelper
import com.example.widget.MiniAppWidgetProvider
import com.example.widget.WidgetCanvasEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.ui.invalidateMiniAppIconCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class MiniAppSortMode {
    ALPHABETICAL,
    RECENTLY_ADDED,
    CUSTOM
}

data class PluginUiItem(
    val info: PluginInfo,
    val trustStatus: PluginTrustStatus,
    val isActiveForId: Boolean,
    val hasMultipleForId: Boolean,
    val isRunning: Boolean
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences("miniapp_runner_prefs", Context.MODE_PRIVATE)

    private val _selectedFolderPath = MutableStateFlow(
        prefs.getString("selected_dir", DirectoryScanner.DEFAULT_DIR.absolutePath)
            ?: DirectoryScanner.DEFAULT_DIR.absolutePath
    )
    val selectedFolderPath: StateFlow<String> = _selectedFolderPath.asStateFlow()

    private val _launchDisplayConfig = MutableStateFlow(LaunchDisplayConfig.load(prefs))
    val launchDisplayConfig: StateFlow<LaunchDisplayConfig> = _launchDisplayConfig.asStateFlow()

    private val _trustLocalByDefault = MutableStateFlow(BridgePermissionManager.isTrustLocalByDefault(prefs))
    val trustLocalByDefault: StateFlow<Boolean> = _trustLocalByDefault.asStateFlow()

    private val _bridgePermissionsVersion = MutableStateFlow(0)
    val bridgePermissionsVersion: StateFlow<Int> = _bridgePermissionsVersion.asStateFlow()

    private val _developerConsoleEnabled = MutableStateFlow(
        com.example.runner.DevToolsConsoleBuffer.isEnabled(prefs)
    )
    val developerConsoleEnabled: StateFlow<Boolean> = _developerConsoleEnabled.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _localApps = MutableStateFlow<List<MiniAppItem>>(emptyList())
    val localApps: StateFlow<List<MiniAppItem>> = _localApps.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _sortMode = MutableStateFlow(MiniAppSortMode.ALPHABETICAL)
    val sortMode: StateFlow<MiniAppSortMode> = _sortMode.asStateFlow()

    private val _hasCustomOrder = MutableStateFlow(false)
    val hasCustomOrder: StateFlow<Boolean> = _hasCustomOrder.asStateFlow()

    // Storage & Data Control State
    private val _storageOverview = MutableStateFlow(StorageOverview())
    val storageOverview: StateFlow<StorageOverview> = _storageOverview.asStateFlow()

    private val _isStorageBusy = MutableStateFlow(false)
    val isStorageBusy: StateFlow<Boolean> = _isStorageBusy.asStateFlow()

    private val _inspectedAppKeys = MutableStateFlow<List<StorageKeyEntry>>(emptyList())
    val inspectedAppKeys: StateFlow<List<StorageKeyEntry>> = _inspectedAppKeys.asStateFlow()

    // Integration Status
    private val _isTermuxInstalled = MutableStateFlow(false)
    val isTermuxInstalled: StateFlow<Boolean> = _isTermuxInstalled.asStateFlow()

    private val _isTermuxPermissionGranted = MutableStateFlow(false)
    val isTermuxPermissionGranted: StateFlow<Boolean> = _isTermuxPermissionGranted.asStateFlow()

    private val _isShizukuInstalled = MutableStateFlow(false)
    val isShizukuInstalled: StateFlow<Boolean> = _isShizukuInstalled.asStateFlow()

    private val _isShizukuAvailable = MutableStateFlow(false)
    val isShizukuAvailable: StateFlow<Boolean> = _isShizukuAvailable.asStateFlow()

    private val _isShizukuPermissionGranted = MutableStateFlow(false)
    val isShizukuPermissionGranted: StateFlow<Boolean> = _isShizukuPermissionGranted.asStateFlow()

    private val _plugins = MutableStateFlow<List<PluginUiItem>>(emptyList())
    val plugins: StateFlow<List<PluginUiItem>> = _plugins.asStateFlow()

    // Optional Serverless GitHub Releases Update State (zero overhead when no app has a valid `repo`)
    private val _updatableAppCount = MutableStateFlow(0)
    val updatableAppCount: StateFlow<Int> = _updatableAppCount.asStateFlow()

    private val _availableUpdates = MutableStateFlow<List<UpdateCandidate>>(emptyList())
    val availableUpdates: StateFlow<List<UpdateCandidate>> = _availableUpdates.asStateFlow()

    private val _isCheckingUpdates = MutableStateFlow(false)
    val isCheckingUpdates: StateFlow<Boolean> = _isCheckingUpdates.asStateFlow()

    private val _busyUpdateAppStorageId = MutableStateFlow<String?>(null)
    val busyUpdateAppStorageId: StateFlow<String?> = _busyUpdateAppStorageId.asStateFlow()

    private val _isUpdatingAll = MutableStateFlow(false)
    val isUpdatingAll: StateFlow<Boolean> = _isUpdatingAll.asStateFlow()

    private val _updateCheckSchedule = MutableStateFlow(MiniAppUpdateScheduler.getSchedule(application))
    val updateCheckSchedule: StateFlow<UpdateCheckSchedule> = _updateCheckSchedule.asStateFlow()

    private val _lastUpdateCheckAtMs = MutableStateFlow(MiniAppUpdateScheduler.getLastCheckAtMs(application))
    val lastUpdateCheckAtMs: StateFlow<Long> = _lastUpdateCheckAtMs.asStateFlow()

    private val _pendingUpdateWarning = MutableStateFlow<Pair<UpdateCandidate, StagedSafetyReport>?>(null)
    val pendingUpdateWarning: StateFlow<Pair<UpdateCandidate, StagedSafetyReport>?> = _pendingUpdateWarning.asStateFlow()

    private var scanJob: Job? = null
    private var storageOverviewJob: Job? = null
    @Volatile private var lastScanCompletedAtMs: Long = 0L

    private val shizukuStateListener: () -> Unit = {
        refreshIntegrationStatus()
    }

    val filteredLocalApps: StateFlow<List<MiniAppItem>> = combine(_localApps, _searchQuery) { apps, query ->
        if (query.isBlank()) {
            apps
        } else {
            apps.filter {
                it.title.contains(query, ignoreCase = true) ||
                    it.folderName.contains(query, ignoreCase = true) ||
                    it.path.contains(query, ignoreCase = true)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        val app = getApplication<Application>()
        ShizukuBridge.initListeners(app)
        ShizukuBridge.addStateListener(shizukuStateListener)
        val initialSortMode = loadSortMode(_selectedFolderPath.value)
        _sortMode.value = initialSortMode
        _hasCustomOrder.value = initialSortMode == MiniAppSortMode.CUSTOM

        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                WidgetCanvasEngine.cleanupLegacyDockFiles(app)
                MiniAppWidgetProvider.ensureDefaultConfigFileExists()
                MiniAppUpdater.cleanupStaleArtifacts(app, _selectedFolderPath.value)
            }
            refreshIntegrationStatus()
            scanCurrentDirectory(force = true)
            AutoBackupScheduler.runIfDueAsync(app, _selectedFolderPath.value)
            MiniAppUpdateScheduler.runIfDueAsync(app, _selectedFolderPath.value)
        }
    }

    override fun onCleared() {
        super.onCleared()
        ShizukuBridge.removeStateListener(shizukuStateListener)
    }

    // =========================================================================
    // CUSTOM REORDERING & SORT MODES (PERSISTED PER ROOT DIRECTORY)
    // =========================================================================

    private fun orderPrefKey(rootDirPath: String): String {
        return "miniapp_order_${rootDirPath.trimEnd('/', '\\')}"
    }

    private fun sortModePrefKey(rootDirPath: String): String {
        return "miniapp_sort_mode_${rootDirPath.trimEnd('/', '\\')}"
    }

    private fun addedTimesPrefKey(rootDirPath: String): String {
        return "miniapp_added_times_${rootDirPath.trimEnd('/', '\\')}"
    }

    private fun orderKeyFor(item: MiniAppItem): String {
        return File(item.appRootPath).name
    }

    private fun loadSortMode(rootDirPath: String): MiniAppSortMode {
        val raw = prefs.getString(sortModePrefKey(rootDirPath), null)
        if (raw != null) {
            return try {
                MiniAppSortMode.valueOf(raw)
            } catch (_: Exception) {
                MiniAppSortMode.ALPHABETICAL
            }
        }
        return if (loadSavedOrder(rootDirPath).isNotEmpty()) {
            MiniAppSortMode.CUSTOM
        } else {
            MiniAppSortMode.ALPHABETICAL
        }
    }

    private fun saveSortMode(rootDirPath: String, mode: MiniAppSortMode) {
        prefs.edit().putString(sortModePrefKey(rootDirPath), mode.name).apply()
        _sortMode.value = mode
        _hasCustomOrder.value = mode == MiniAppSortMode.CUSTOM
    }

    private fun loadAddedTimes(rootDirPath: String): MutableMap<String, Long> {
        val raw = prefs.getString(addedTimesPrefKey(rootDirPath), null) ?: return mutableMapOf()
        return try {
            val obj = JSONObject(raw)
            val result = mutableMapOf<String, Long>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val ts = obj.optLong(key, 0L)
                if (key.isNotBlank() && ts > 0L) {
                    result[key] = ts
                }
            }
            result
        } catch (_: Exception) {
            mutableMapOf()
        }
    }

    private fun saveAddedTimes(rootDirPath: String, times: Map<String, Long>) {
        val obj = JSONObject()
        times.forEach { (key, value) -> obj.put(key, value) }
        prefs.edit().putString(addedTimesPrefKey(rootDirPath), obj.toString()).apply()
    }

    private fun syncAddedTimes(apps: List<MiniAppItem>, rootDirPath: String): Map<String, Long> {
        val existing = loadAddedTimes(rootDirPath)
        if (apps.isEmpty()) return existing

        var changed = false
        val isFirstSeed = existing.isEmpty()
        val newlyDiscovered = apps.filter { !existing.containsKey(orderKeyFor(it)) }

        if (newlyDiscovered.isNotEmpty()) {
            changed = true
            if (isFirstSeed) {
                newlyDiscovered.forEach { item ->
                    existing[orderKeyFor(item)] = item.lastModified
                }
            } else {
                val baseNow = maxOf(
                    System.currentTimeMillis(),
                    (existing.values.maxOrNull() ?: 0L) + 1L
                )
                newlyDiscovered
                    .sortedBy { it.lastModified }
                    .forEachIndexed { idx, item ->
                        existing[orderKeyFor(item)] = baseNow + idx
                    }
            }
        }

        val activeKeys = apps.map { orderKeyFor(it) }.toSet()
        val iterator = existing.keys.iterator()
        while (iterator.hasNext()) {
            if (iterator.next() !in activeKeys) {
                iterator.remove()
                changed = true
            }
        }

        if (changed) {
            saveAddedTimes(rootDirPath, existing)
        }
        return existing
    }

    private fun loadSavedOrder(rootDirPath: String): List<String> {
        val raw = prefs.getString(orderPrefKey(rootDirPath), null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val result = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val entry = arr.optString(i)
                if (entry.isNotBlank()) result.add(entry)
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveOrder(rootDirPath: String, keys: List<String>) {
        val arr = JSONArray()
        keys.forEach { arr.put(it) }
        prefs.edit().putString(orderPrefKey(rootDirPath), arr.toString()).apply()
    }

    private fun applySavedOrder(apps: List<MiniAppItem>, rootDirPath: String): List<MiniAppItem> {
        val addedTimes = syncAddedTimes(apps, rootDirPath)
        val savedKeys = loadSavedOrder(rootDirPath)
        val effectiveMode = when (val mode = loadSortMode(rootDirPath)) {
            MiniAppSortMode.CUSTOM -> if (savedKeys.isNotEmpty()) MiniAppSortMode.CUSTOM else MiniAppSortMode.ALPHABETICAL
            else -> mode
        }
        _sortMode.value = effectiveMode
        _hasCustomOrder.value = effectiveMode == MiniAppSortMode.CUSTOM

        return when (effectiveMode) {
            MiniAppSortMode.RECENTLY_ADDED -> {
                apps.sortedWith(
                    compareByDescending<MiniAppItem> { addedTimes[orderKeyFor(it)] ?: it.lastModified }
                        .thenByDescending { it.lastModified }
                        .thenBy { it.title.lowercase() }
                )
            }
            MiniAppSortMode.CUSTOM -> {
                val orderMap = savedKeys.withIndex().associate { (idx, key) -> key to idx }
                apps.sortedWith(
                    compareBy<MiniAppItem> { orderMap[orderKeyFor(it)] ?: Int.MAX_VALUE }
                        .thenBy { it.title.lowercase() }
                )
            }
            MiniAppSortMode.ALPHABETICAL -> {
                apps.sortedBy { it.title.lowercase() }
            }
        }
    }

    fun moveMiniAppInMemory(fromIndex: Int, toIndex: Int) {
        val current = _localApps.value
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) return
        val mutable = current.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
        _localApps.value = mutable
        _sortMode.value = MiniAppSortMode.CUSTOM
        _hasCustomOrder.value = true
    }

    fun commitCustomOrder() {
        val current = _localApps.value
        if (current.isEmpty()) return
        val rootPath = _selectedFolderPath.value
        saveOrder(rootPath, current.map { orderKeyFor(it) })
        saveSortMode(rootPath, MiniAppSortMode.CUSTOM)
    }

    fun moveMiniApp(fromIndex: Int, toIndex: Int) {
        moveMiniAppInMemory(fromIndex, toIndex)
        commitCustomOrder()
    }

    fun moveMiniAppByDelta(item: MiniAppItem, delta: Int) {
        val current = _localApps.value
        val fromIdx = current.indexOfFirst { it.id == item.id }
        if (fromIdx == -1) return
        val toIdx = (fromIdx + delta).coerceIn(0, current.lastIndex)
        if (toIdx != fromIdx) {
            moveMiniApp(fromIdx, toIdx)
        }
    }

    fun setSortRecentlyAdded() {
        val rootPath = _selectedFolderPath.value
        prefs.edit().remove(orderPrefKey(rootPath)).apply()
        saveSortMode(rootPath, MiniAppSortMode.RECENTLY_ADDED)
        _localApps.value = applySavedOrder(_localApps.value, rootPath)
        _statusMessage.value = "Sorted: Recently added at top"
    }

    fun resetCustomOrder() {
        val rootPath = _selectedFolderPath.value
        prefs.edit().remove(orderPrefKey(rootPath)).apply()
        saveSortMode(rootPath, MiniAppSortMode.ALPHABETICAL)
        _localApps.value = _localApps.value.sortedBy { it.title.lowercase() }
        _statusMessage.value = "Order reset to A–Z"
    }

    // =========================================================================
    // SOURCE-LEVEL MINI-APP RENAME (HTML <title> + DISK FOLDER/FILE)
    // =========================================================================

    fun renameMiniApp(
        item: MiniAppItem,
        newTitle: String,
        newSourceName: String?,
        onRenamed: (MiniAppItem?) -> Unit = {}
    ) {
        val app = getApplication<Application>()
        val rootPath = _selectedFolderPath.value
        viewModelScope.launch {
            _isStorageBusy.value = true
            try {
                val result = withContext(Dispatchers.IO) {
                    MiniAppStorageManager.renameMiniAppOnDisk(
                        context = app,
                        item = item,
                        rootDirPath = rootPath,
                        newTitleRaw = newTitle,
                        newSourceNameRaw = newSourceName
                    )
                }
                if (result.success) {
                    // Keep exact custom order position & added timestamp when the folder/file name changes
                    val savedOrder = loadSavedOrder(rootPath)
                    if (savedOrder.isNotEmpty() && result.oldOrderKey != result.newOrderKey) {
                        val updatedOrder = savedOrder.map { key ->
                            if (key == result.oldOrderKey) result.newOrderKey else key
                        }
                        saveOrder(rootPath, updatedOrder)
                    }
                    if (result.oldOrderKey != result.newOrderKey) {
                        val addedTimes = loadAddedTimes(rootPath)
                        val previousTs = addedTimes.remove(result.oldOrderKey)
                        if (previousTs != null) {
                            addedTimes[result.newOrderKey] = previousTs
                            saveAddedTimes(rootPath, addedTimes)
                        }
                    }

                    WidgetCanvasEngine.invalidateCachesForApp(item.folderName)
                    invalidateMiniAppIconCache()
                    val (rescanned, overview) = withContext(Dispatchers.IO) {
                        val dir = File(rootPath)
                        val found = applySavedOrder(DirectoryScanner.scanLocalDirectory(dir), rootPath)
                        val ov = MiniAppStorageManager.computeStorageOverview(app, found, rootPath)
                        MiniAppWidgetProvider.updateAllWidgets(app, null)
                        found to ov
                    }
                    _localApps.value = rescanned
                    _storageOverview.value = overview

                    val renamedItem = rescanned.find {
                        it.id == result.newEntryFilePath || it.appRootPath == result.newAppRootPath
                    }
                    onRenamed(renamedItem)
                }
                _statusMessage.value = result.message
            } catch (e: Exception) {
                _statusMessage.value = "Rename failed: ${e.message}"
            } finally {
                _isStorageBusy.value = false
            }
        }
    }

    // =========================================================================
    // INTEGRATIONS & DIRECTORY SCANNING
    // =========================================================================

    fun refreshIntegrationStatus() {
        val app = getApplication<Application>()
        ShizukuBridge.initListeners(app)
        _isTermuxInstalled.value = TermuxBridge.isTermuxInstalled(app)
        _isTermuxPermissionGranted.value = TermuxBridge.isPermissionGranted(app)
        _isShizukuInstalled.value = ShizukuBridge.isShizukuInstalled(app)
        _isShizukuAvailable.value = ShizukuBridge.isShizukuAvailable()
        _isShizukuPermissionGranted.value = ShizukuBridge.isPermissionGranted()
        refreshPlugins()
    }

    fun refreshPlugins() {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val all = PluginManager.discoverPlugins(app)
            val grouped = all.groupBy { it.id.lowercase(java.util.Locale.US) }
            val items = all.map { info ->
                val idKey = info.id.lowercase(java.util.Locale.US)
                val sameId = grouped[idKey].orEmpty()
                val active = PluginManager.selectPluginForId(app, info.id, all)
                val trust = PluginManager.evaluateTrust(app, info)
                val isRunning = info.id.equals("torrserver", ignoreCase = true) &&
                    TorrServerManager.isPluginPackageRunning(info.packageName)
                PluginUiItem(
                    info = info,
                    trustStatus = trust,
                    isActiveForId = active?.packageName == info.packageName,
                    hasMultipleForId = sameId.size > 1,
                    isRunning = isRunning
                )
            }
            _plugins.value = items
        }
    }

    fun approvePlugin(item: PluginUiItem) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val ok = PluginManager.approvePlugin(app, item.info)
            if (ok) {
                _statusMessage.value = "Approved ${item.info.name}"
            } else {
                _statusMessage.value = "Could not verify signing certificate for ${item.info.packageName}"
            }
            refreshPlugins()
        }
    }

    fun revokePlugin(item: PluginUiItem) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            PluginManager.revokePlugin(app, item.info.packageName)
            val stopped = if (item.info.id.equals("torrserver", ignoreCase = true)) {
                TorrServerManager.stopIfPackageRunning(item.info.packageName)
            } else {
                false
            }
            _statusMessage.value = if (stopped) {
                "Revoked and stopped ${item.info.name}"
            } else {
                "Revoked approval for ${item.info.name}"
            }
            refreshPlugins()
        }
    }

    fun stopPlugin(item: PluginUiItem) {
        viewModelScope.launch(Dispatchers.IO) {
            val stopped = if (item.info.id.equals("torrserver", ignoreCase = true)) {
                TorrServerManager.stopIfPackageRunning(item.info.packageName)
            } else {
                false
            }
            if (stopped) {
                _statusMessage.value = "Stopped ${item.info.name}"
            }
            refreshPlugins()
        }
    }

    fun setActivePlugin(id: String, packageName: String) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            PluginManager.setActivePlugin(app, id, packageName)
            refreshPlugins()
        }
    }

    fun grantTermuxPermission() {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val success = TermuxBridge.tryAutoGrantPermissionViaShizuku(app)
            _isTermuxPermissionGranted.value = TermuxBridge.isPermissionGranted(app)
            if (success) {
                _statusMessage.value = "Termux RUN_COMMAND permission granted!"
            } else {
                _statusMessage.value = "Could not auto-grant permission. Authorize Shizuku first."
            }
        }
    }

    fun requestShizukuPermission() {
        val app = getApplication<Application>()
        ShizukuBridge.initListeners(app)
        if (!ShizukuBridge.isShizukuAvailable()) {
            ShizukuBridge.requestBinderRefresh(app)
            if (!ShizukuBridge.isShizukuAvailable()) {
                val opened = ShizukuBridge.openShizukuApp(app)
                if (!opened) {
                    _statusMessage.value = "Start the Shizuku service in the Shizuku app first"
                }
                return
            }
        }

        ShizukuBridge.requestPermission { _, grantResult ->
            val granted = grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED
            _isShizukuAvailable.value = ShizukuBridge.isShizukuAvailable()
            _isShizukuPermissionGranted.value = granted || ShizukuBridge.isPermissionGranted()
            if (_isShizukuPermissionGranted.value) {
                _statusMessage.value = "Shizuku permission active!"
            } else {
                _statusMessage.value = "Please allow MiniApp Runner in Shizuku"
            }
        }
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    fun setDirectoryPath(path: String) {
        _selectedFolderPath.value = path
        prefs.edit().putString("selected_dir", path).apply()
        val mode = loadSortMode(path)
        _sortMode.value = mode
        _hasCustomOrder.value = mode == MiniAppSortMode.CUSTOM
        scanCurrentDirectory()
    }

    fun scanCurrentDirectory(force: Boolean = true) {
        if (!force && (android.os.SystemClock.uptimeMillis() - lastScanCompletedAtMs) < 500L) {
            return
        }
        val app = getApplication<Application>()
        val rootPath = _selectedFolderPath.value
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            _isScanning.value = true
            try {
                val found = withContext(Dispatchers.IO) {
                    val dir = File(rootPath)
                    if (!dir.exists()) {
                        dir.mkdirs()
                    }
                    val scanned = DirectoryScanner.scanLocalDirectory(dir)
                    val ordered = applySavedOrder(scanned, rootPath)
                    MiniAppWidgetProvider.updateAllWidgets(app, null)
                    ordered
                }
                _localApps.value = found
                _updatableAppCount.value = withContext(Dispatchers.IO) {
                    MiniAppUpdater.countUpdatableApps(found)
                }
                lastScanCompletedAtMs = android.os.SystemClock.uptimeMillis()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _statusMessage.value = "Scan error: ${e.message}"
            } finally {
                _isScanning.value = false
            }
        }
    }

    // =========================================================================
    // PER-MINIAPP DATA CONTROL, BACKUP, RESTORE & FOLDER DELETION
    // =========================================================================

    fun refreshStorageOverview() {
        val app = getApplication<Application>()
        storageOverviewJob?.cancel()
        storageOverviewJob = viewModelScope.launch(Dispatchers.IO) {
            val overview = MiniAppStorageManager.computeStorageOverview(
                app,
                _localApps.value,
                _selectedFolderPath.value
            )
            _storageOverview.value = overview
        }
    }

    fun loadKeysForApp(storageId: String) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            _inspectedAppKeys.value = MiniAppStorageManager.getStorageKeys(app, storageId)
        }
    }

    fun deleteSingleKey(storageId: String, key: String) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val removed = MiniAppStorageManager.removeItem(app, storageId, key)
            if (removed) {
                _inspectedAppKeys.value = MiniAppStorageManager.getStorageKeys(app, storageId)
                _storageOverview.value = MiniAppStorageManager.computeStorageOverview(
                    app,
                    _localApps.value,
                    _selectedFolderPath.value
                )
                _statusMessage.value = "Removed key '$key'"
            }
        }
    }

    fun clearMiniAppData(item: MiniAppItem) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            _isStorageBusy.value = true
            try {
                val sid = item.storageId.ifBlank {
                    MiniAppStorageManager.resolveIdentity(app, item.path, item.title, _selectedFolderPath.value).storageId
                }
                MiniAppStorageManager.clearAppData(app, sid, item.title, item.folderName)
                _inspectedAppKeys.value = emptyList()
                _storageOverview.value = MiniAppStorageManager.computeStorageOverview(
                    app,
                    _localApps.value,
                    _selectedFolderPath.value
                )
                _statusMessage.value = "Cleared saved data for '${item.title}'"
            } catch (e: Exception) {
                _statusMessage.value = "Error clearing data: ${e.message}"
            } finally {
                _isStorageBusy.value = false
            }
        }
    }

    fun deleteOrphanedAppData(storageId: String, label: String) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            _isStorageBusy.value = true
            try {
                MiniAppStorageManager.deleteOrphanedStorage(app, storageId)
                _storageOverview.value = MiniAppStorageManager.computeStorageOverview(
                    app,
                    _localApps.value,
                    _selectedFolderPath.value
                )
                _statusMessage.value = "Purged leftover data for '$label'"
            } catch (e: Exception) {
                _statusMessage.value = "Error removing leftover data: ${e.message}"
            } finally {
                _isStorageBusy.value = false
            }
        }
    }

    fun deleteMiniApp(item: MiniAppItem, alsoClearSavedData: Boolean, onDeleted: () -> Unit = {}) {
        val app = getApplication<Application>()
        val rootPath = _selectedFolderPath.value
        viewModelScope.launch {
            _isStorageBusy.value = true
            try {
                val (ok, msg) = withContext(Dispatchers.IO) {
                    MiniAppStorageManager.deleteMiniAppFromDisk(
                        context = app,
                        item = item,
                        rootDirPath = rootPath,
                        alsoClearSavedData = alsoClearSavedData
                    )
                }
                if (ok) {
                    if (alsoClearSavedData) {
                        BridgePermissionManager.clearDecisions(app, item.storageId)
                        _bridgePermissionsVersion.value = _bridgePermissionsVersion.value + 1
                    }
                    scanJob?.cancel()
                    if (item.isFolderApp && item.folderName.isNotBlank()) {
                        WidgetCanvasEngine.invalidateCachesForApp(item.folderName)
                    }
                    invalidateMiniAppIconCache()
                    val (updatedList, overview) = withContext(Dispatchers.IO) {
                        val dir = File(rootPath)
                        val found = applySavedOrder(DirectoryScanner.scanLocalDirectory(dir), rootPath)
                        val ov = MiniAppStorageManager.computeStorageOverview(app, found, rootPath)
                        MiniAppWidgetProvider.updateAllWidgets(app, null)
                        found to ov
                    }
                    _localApps.value = updatedList
                    _storageOverview.value = overview
                    onDeleted()
                }
                _statusMessage.value = msg
            } catch (e: Exception) {
                _statusMessage.value = "Delete failed: ${e.message}"
            } finally {
                _isStorageBusy.value = false
            }
        }
    }

    fun quickBackupSingleApp(item: MiniAppItem, includeAppFiles: Boolean) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            _isStorageBusy.value = true
            try {
                val result = MiniAppBackupManager.quickSaveSingleAppBackup(
                    context = app,
                    item = item,
                    rootDirPath = _selectedFolderPath.value,
                    includeAppFiles = includeAppFiles
                )
                _statusMessage.value = result.message
            } finally {
                _isStorageBusy.value = false
            }
        }
    }

    fun exportSingleAppBackupToUri(item: MiniAppItem, includeAppFiles: Boolean, destUri: Uri) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            _isStorageBusy.value = true
            try {
                val result = MiniAppBackupManager.exportSingleAppBackupToUri(
                    context = app,
                    item = item,
                    rootDirPath = _selectedFolderPath.value,
                    includeAppFiles = includeAppFiles,
                    destUri = destUri
                )
                _statusMessage.value = result.message
            } finally {
                _isStorageBusy.value = false
            }
        }
    }

    fun exportAllAppsBackupToUri(
        includeAppFiles: Boolean,
        destUri: Uri,
        selectedIds: Set<String>? = null,
        includeState: Boolean = true,
        includeHeavyData: Boolean = false
    ) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            _isStorageBusy.value = true
            try {
                val targetApps = if (!selectedIds.isNullOrEmpty()) {
                    _localApps.value.filter { it.id in selectedIds }
                } else {
                    _localApps.value
                }
                val result = MiniAppBackupManager.exportAllAppsBackupToUri(
                    context = app,
                    apps = targetApps,
                    rootDirPath = _selectedFolderPath.value,
                    includeAppFiles = includeAppFiles,
                    destUri = destUri,
                    includeState = includeState,
                    includeHeavyData = includeHeavyData
                )
                _statusMessage.value = result.message
            } finally {
                _isStorageBusy.value = false
            }
        }
    }

    fun restoreBackupFromUri(sourceUri: Uri, targetApp: MiniAppItem? = null) {
        val app = getApplication<Application>()
        val rootPath = _selectedFolderPath.value
        viewModelScope.launch {
            _isStorageBusy.value = true
            try {
                val result = withContext(Dispatchers.IO) {
                    MiniAppBackupManager.restoreFromUri(
                        context = app,
                        sourceUri = sourceUri,
                        rootDirPath = rootPath,
                        targetApp = targetApp
                    )
                }
                if (result.success) {
                    invalidateMiniAppIconCache()
                    val (updated, overview, keys) = withContext(Dispatchers.IO) {
                        val dir = File(rootPath)
                        val found = applySavedOrder(DirectoryScanner.scanLocalDirectory(dir), rootPath)
                        val ov = MiniAppStorageManager.computeStorageOverview(app, found, rootPath)
                        val refreshedKeys = if (targetApp != null && targetApp.storageId.isNotBlank()) {
                            MiniAppStorageManager.getStorageKeys(app, targetApp.storageId)
                        } else {
                            null
                        }
                        Triple(found, ov, refreshedKeys)
                    }
                    _localApps.value = updated
                    _storageOverview.value = overview
                    if (keys != null) {
                        _inspectedAppKeys.value = keys
                    }
                }
                _statusMessage.value = result.message
            } catch (e: Exception) {
                _statusMessage.value = "Restore error: ${e.message}"
            } finally {
                _isStorageBusy.value = false
            }
        }
    }

    fun clearWebViewCache() {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            _isStorageBusy.value = true
            try {
                MiniAppStorageManager.clearWebViewCache(app)
                _storageOverview.value = MiniAppStorageManager.computeStorageOverview(
                    app,
                    _localApps.value,
                    _selectedFolderPath.value
                )
                _statusMessage.value = "Cleared WebView cache"
            } finally {
                _isStorageBusy.value = false
            }
        }
    }

    fun clearLegacyWebViewStorage() {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            _isStorageBusy.value = true
            try {
                MiniAppStorageManager.clearLegacyWebViewStorage(app)
                _storageOverview.value = MiniAppStorageManager.computeStorageOverview(
                    app,
                    _localApps.value,
                    _selectedFolderPath.value
                )
                _statusMessage.value = "Cleared shared legacy WebView storage & cookies"
            } finally {
                _isStorageBusy.value = false
            }
        }
    }

    fun deleteCachedVideo(cacheKey: String, title: String) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            _isStorageBusy.value = true
            try {
                com.example.player.VideoOfflineCacheManager.deleteCache(app, cacheKey)
                _storageOverview.value = MiniAppStorageManager.computeStorageOverview(
                    app,
                    _localApps.value,
                    _selectedFolderPath.value
                )
                _statusMessage.value = "Removed cached video '$title'"
            } catch (e: Exception) {
                _statusMessage.value = "Failed to remove cached video: ${e.message}"
            } finally {
                _isStorageBusy.value = false
            }
        }
    }

    fun clearAllVideoOfflineCache() {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            _isStorageBusy.value = true
            try {
                com.example.player.VideoOfflineCacheManager.clearAllCache(app)
                _storageOverview.value = MiniAppStorageManager.computeStorageOverview(
                    app,
                    _localApps.value,
                    _selectedFolderPath.value
                )
                _statusMessage.value = "Cleared all offline video cache"
            } catch (e: Exception) {
                _statusMessage.value = "Failed to clear video cache: ${e.message}"
            } finally {
                _isStorageBusy.value = false
            }
        }
    }

    fun clearTorrServerCache(stopDaemon: Boolean = false) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            _isStorageBusy.value = true
            try {
                if (stopDaemon) {
                    com.example.torrent.TorrServerManager.clearCacheAndStop(app)
                } else {
                    com.example.torrent.TorrServerManager.clearCache(app, null)
                }
                _storageOverview.value = MiniAppStorageManager.computeStorageOverview(
                    app,
                    _localApps.value,
                    _selectedFolderPath.value
                )
                _statusMessage.value = if (stopDaemon) {
                    "Stopped TorrServer & cleared cache"
                } else {
                    "Cleared TorrServer cache"
                }
            } catch (e: Exception) {
                _statusMessage.value = "Failed to clear TorrServer cache: ${e.message}"
            } finally {
                _isStorageBusy.value = false
            }
        }
    }

    fun deleteOrphanedHeavyData(folderName: String) {
        val app = getApplication<Application>()
        val rootPath = _selectedFolderPath.value
        viewModelScope.launch(Dispatchers.IO) {
            _isStorageBusy.value = true
            try {
                val ok = MiniAppStorageManager.deleteOrphanedHeavyDataDir(rootPath, folderName)
                _storageOverview.value = MiniAppStorageManager.computeStorageOverview(
                    app,
                    _localApps.value,
                    rootPath
                )
                _statusMessage.value = if (ok) {
                    "Purged leftover Data/$folderName"
                } else {
                    "Could not remove Data/$folderName"
                }
            } catch (e: Exception) {
                _statusMessage.value = "Error removing Data/$folderName: ${e.message}"
            } finally {
                _isStorageBusy.value = false
            }
        }
    }

    fun pinDedicatedSingleWidget(context: Context, appPath: String, title: String, isCompact: Boolean = false) {
        val pinned = MiniAppWidgetProvider.pinAppWidget(context, appPath, isCompact)
        if (pinned) {
            _statusMessage.value = "Pinning '$title' widget to Home screen…"
        } else {
            _statusMessage.value = "Widget pinning is not supported by your current launcher"
        }
    }

    fun updateLaunchDisplayConfig(config: LaunchDisplayConfig) {
        LaunchDisplayConfig.save(prefs, config)
        _launchDisplayConfig.value = config
    }

    fun setTrustLocalByDefault(enabled: Boolean) {
        BridgePermissionManager.setTrustLocalByDefault(getApplication(), enabled)
        _trustLocalByDefault.value = enabled
        _bridgePermissionsVersion.value = _bridgePermissionsVersion.value + 1
    }

    fun getBridgePermissions(storageId: String): Map<BridgePermissionGroup, BridgePermissionDecision> {
        return BridgePermissionManager.getAllDecisions(getApplication(), storageId)
    }

    fun setBridgePermission(
        storageId: String,
        group: BridgePermissionGroup,
        decision: BridgePermissionDecision
    ) {
        BridgePermissionManager.setDecision(getApplication(), storageId, group, decision)
        _bridgePermissionsVersion.value = _bridgePermissionsVersion.value + 1
    }

    fun hasConfiguredRootDir(): Boolean {
        val saved = prefs.getString("selected_dir", null)?.trim()
        if (!saved.isNullOrBlank()) return File(saved).exists()
        return DirectoryScanner.DEFAULT_DIR.exists()
    }

    fun checkZipImportCollision(
        uri: Uri,
        onResult: (ZipCollisionInfo?) -> Unit
    ) {
        val app = getApplication<Application>()
        val rootPath = _selectedFolderPath.value
        viewModelScope.launch {
            val collision = withContext(Dispatchers.IO) {
                MiniAppZipImporter.findCollisionForUri(app, uri, rootPath)
            }
            onResult(collision)
        }
    }

    fun importMiniAppZip(
        uri: Uri,
        replaceExistingDir: File? = null,
        onComplete: ((ZipImportResult) -> Unit)? = null
    ) {
        val app = getApplication<Application>()
        val rootPath = _selectedFolderPath.value
        viewModelScope.launch {
            _isStorageBusy.value = true
            try {
                val result = withContext(Dispatchers.IO) {
                    MiniAppZipImporter.importFromUri(
                        context = app,
                        uri = uri,
                        configuredRootDirPath = rootPath,
                        replaceExistingDir = replaceExistingDir
                    )
                }
                if (result.success) {
                    invalidateMiniAppIconCache()
                    val found = withContext(Dispatchers.IO) {
                        val dir = File(rootPath)
                        val scanned = DirectoryScanner.scanLocalDirectory(dir)
                        val ordered = applySavedOrder(scanned, rootPath)
                        MiniAppWidgetProvider.updateAllWidgets(app, null)
                        ordered
                    }
                    _localApps.value = found
                    _updatableAppCount.value = withContext(Dispatchers.IO) {
                        MiniAppUpdater.countUpdatableApps(found)
                    }
                    lastScanCompletedAtMs = android.os.SystemClock.uptimeMillis()
                    refreshStorageOverview()
                }
                _statusMessage.value = result.message
                onComplete?.invoke(result)
            } catch (e: Exception) {
                val fallback = ZipImportResult(false, message = "Import failed: ${e.message ?: "Unknown error"}")
                _statusMessage.value = fallback.message
                onComplete?.invoke(fallback)
            } finally {
                _isStorageBusy.value = false
            }
        }
    }

    // =========================================================================
    // OPTIONAL SERVERLESS GITHUB RELEASES UPDATES
    // =========================================================================

    fun setUpdateCheckSchedule(schedule: UpdateCheckSchedule) {
        MiniAppUpdateScheduler.setSchedule(getApplication(), schedule)
        _updateCheckSchedule.value = schedule
    }

    fun dismissPendingUpdateWarning() {
        _pendingUpdateWarning.value = null
    }

    fun checkAllMiniAppUpdates(forceFresh: Boolean = true) {
        if (_isCheckingUpdates.value) return
        val app = getApplication<Application>()
        val currentApps = _localApps.value
        viewModelScope.launch {
            _isCheckingUpdates.value = true
            try {
                val summary = withContext(Dispatchers.IO) {
                    MiniAppUpdater.checkUpdatesForApps(app, currentApps, forceFresh = forceFresh)
                }
                _updatableAppCount.value = summary.updatableAppCount
                _availableUpdates.value = summary.updates
                if (summary.updatableAppCount > 0) {
                    val now = System.currentTimeMillis()
                    MiniAppUpdateScheduler.recordCheckTimestamp(app, now)
                    _lastUpdateCheckAtMs.value = now
                }
                when {
                    summary.updates.isNotEmpty() -> {
                        val n = summary.updates.size
                        _statusMessage.value = "$n update${if (n == 1) "" else "s"} available"
                    }
                    summary.errors.isNotEmpty() -> {
                        _statusMessage.value = summary.errors.first()
                    }
                    else -> {
                        _statusMessage.value = "All tracked MiniApps are up to date"
                    }
                }
            } finally {
                _isCheckingUpdates.value = false
            }
        }
    }

    fun checkSingleMiniAppUpdate(targetApp: MiniAppItem) {
        if (_isCheckingUpdates.value) return
        val app = getApplication<Application>()
        viewModelScope.launch {
            _isCheckingUpdates.value = true
            try {
                val result = withContext(Dispatchers.IO) {
                    MiniAppUpdater.checkSingleAppUpdate(app, targetApp, forceFresh = true)
                }
                result.onSuccess { candidate ->
                    val existingOthers = _availableUpdates.value.filterNot {
                        it.app.storageId == targetApp.storageId
                    }
                    _availableUpdates.value = if (candidate != null) {
                        (existingOthers + candidate).sortedBy { it.app.title.lowercase() }
                    } else {
                        existingOthers
                    }
                    _statusMessage.value = if (candidate != null) {
                        "Update ${candidate.match.version} available"
                    } else {
                        "${targetApp.title} is up to date"
                    }
                }.onFailure { err ->
                    _statusMessage.value = err.message ?: "Could not check for updates"
                }
            } finally {
                _isCheckingUpdates.value = false
            }
        }
    }

    fun shareMiniAppUpdateDiff(
        candidate: UpdateCandidate,
        onShareReady: (Intent) -> Unit
    ) {
        if (_busyUpdateAppStorageId.value != null || _isUpdatingAll.value) return
        val app = getApplication<Application>()
        viewModelScope.launch {
            _busyUpdateAppStorageId.value = candidate.app.storageId
            try {
                val diffResult = withContext(Dispatchers.IO) {
                    MiniAppUpdater.buildAndShareDiff(app, candidate)
                }
                if (diffResult.success && diffResult.shareIntent != null) {
                    // Mark staged so "Apply Update" reuses downloaded files without re-downloading
                    _availableUpdates.value = _availableUpdates.value.map {
                        if (it.app.storageId == candidate.app.storageId) {
                            it.copy(isStaged = true, stagedVersion = candidate.match.version)
                        } else {
                            it
                        }
                    }
                    onShareReady(diffResult.shareIntent)
                } else {
                    _statusMessage.value = diffResult.message
                }
            } finally {
                _busyUpdateAppStorageId.value = null
            }
        }
    }

    fun applyMiniAppUpdate(
        candidate: UpdateCandidate,
        allowRepoWarning: Boolean = false,
        allowOriginWarning: Boolean = false
    ) {
        if (_busyUpdateAppStorageId.value != null || _isUpdatingAll.value) return
        val app = getApplication<Application>()
        viewModelScope.launch {
            _busyUpdateAppStorageId.value = candidate.app.storageId
            try {
                val result = withContext(Dispatchers.IO) {
                    MiniAppUpdater.applyUpdate(
                        context = app,
                        candidate = candidate,
                        allowRepoWarning = allowRepoWarning,
                        allowOriginWarning = allowOriginWarning
                    )
                }
                if (result.needsConfirmation && result.safetyReport.hasWarnings) {
                    // Keep staged mark updated so retrying Apply won't re-download
                    _availableUpdates.value = _availableUpdates.value.map {
                        if (it.app.storageId == candidate.app.storageId) {
                            it.copy(isStaged = true, stagedVersion = candidate.match.version)
                        } else {
                            it
                        }
                    }
                    _pendingUpdateWarning.value = candidate to result.safetyReport
                    return@launch
                }
                if (result.success) {
                    _availableUpdates.value = _availableUpdates.value.filterNot {
                        it.app.storageId == candidate.app.storageId
                    }
                    invalidateMiniAppIconCache()
                    scanCurrentDirectory(force = true)
                    refreshStorageOverview()
                }
                _statusMessage.value = result.message
            } finally {
                _busyUpdateAppStorageId.value = null
            }
        }
    }

    fun updateAllMiniAppUpdates() {
        val snapshot = _availableUpdates.value
        if (snapshot.isEmpty() || _isUpdatingAll.value || _busyUpdateAppStorageId.value != null) return
        val app = getApplication<Application>()
        viewModelScope.launch {
            _isUpdatingAll.value = true
            var updatedCount = 0
            var warningPair: Pair<UpdateCandidate, StagedSafetyReport>? = null
            val remaining = mutableListOf<UpdateCandidate>()
            try {
                for (candidate in snapshot) {
                    val result = withContext(Dispatchers.IO) {
                        MiniAppUpdater.applyUpdate(app, candidate)
                    }
                    when {
                        result.success -> updatedCount++
                        result.needsConfirmation && result.safetyReport.hasWarnings -> {
                            val stagedCandidate = candidate.copy(
                                isStaged = true,
                                stagedVersion = candidate.match.version
                            )
                            remaining.add(stagedCandidate)
                            if (warningPair == null) {
                                warningPair = stagedCandidate to result.safetyReport
                            }
                        }
                        else -> {
                            remaining.add(candidate)
                        }
                    }
                }
                _availableUpdates.value = remaining
                if (updatedCount > 0) {
                    invalidateMiniAppIconCache()
                    scanCurrentDirectory(force = true)
                    refreshStorageOverview()
                }
                if (warningPair != null) {
                    _pendingUpdateWarning.value = warningPair
                    _statusMessage.value = if (updatedCount > 0) {
                        "Updated $updatedCount • 1 needs review"
                    } else {
                        "Review update warnings before applying"
                    }
                } else if (updatedCount > 0) {
                    _statusMessage.value = "Updated $updatedCount MiniApp${if (updatedCount == 1) "" else "s"}"
                } else {
                    _statusMessage.value = "No updates were applied"
                }
            } finally {
                _isUpdatingAll.value = false
            }
        }
    }

    fun setDeveloperConsoleEnabled(enabled: Boolean) {
        com.example.runner.DevToolsConsoleBuffer.setEnabled(getApplication(), enabled)
        _developerConsoleEnabled.value = enabled
    }

    fun loadExportPreview(
        item: MiniAppItem,
        onLoaded: (MiniAppBackupManager.ExportPreview) -> Unit
    ) {
        val app = getApplication<Application>()
        val rootPath = _selectedFolderPath.value
        viewModelScope.launch {
            _isStorageBusy.value = true
            try {
                val preview = withContext(Dispatchers.IO) {
                    MiniAppBackupManager.buildShareExportPreview(
                        context = app,
                        item = item,
                        rootDirPath = rootPath
                    )
                }
                if (preview.targetExists) {
                    onLoaded(preview)
                } else {
                    _statusMessage.value = preview.errorMessage ?: "MiniApp source files not found"
                }
            } catch (e: Exception) {
                _statusMessage.value = "Could not inspect files: ${e.message ?: "Unknown error"}"
            } finally {
                _isStorageBusy.value = false
            }
        }
    }

    fun exportMiniAppForShare(
        item: MiniAppItem,
        selectedRelativePaths: Set<String>? = null,
        onShareReady: (Intent) -> Unit
    ) {
        val app = getApplication<Application>()
        val rootPath = _selectedFolderPath.value
        viewModelScope.launch {
            _isStorageBusy.value = true
            try {
                val result = withContext(Dispatchers.IO) {
                    MiniAppBackupManager.exportMiniAppSharePackage(
                        context = app,
                        item = item,
                        rootDirPath = rootPath,
                        includeUserData = false,
                        selectedRelativePaths = selectedRelativePaths
                    )
                }
                if (result.success && result.shareIntent != null) {
                    onShareReady(result.shareIntent)
                } else {
                    _statusMessage.value = result.message
                }
            } catch (e: Exception) {
                _statusMessage.value = "Export failed: ${e.message ?: "Unknown error"}"
            } finally {
                _isStorageBusy.value = false
            }
        }
    }

    fun refreshHomeWidgets(context: Context) {
        val appCtx = context.applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            WidgetCanvasEngine.invalidateCachesForApp(null)
            MiniAppWidgetProvider.updateAllWidgets(appCtx, null)
            _statusMessage.value = "Home screen widgets refreshed"
        }
    }

    fun pinAppToHomeScreen(context: Context, item: MiniAppItem, customName: String = item.title) {
        val finalName = customName.trim().ifBlank { item.title }
        val success = ShortcutHelper.pinShortcut(
            context = context,
            name = finalName,
            appPath = item.path,
            iconPath = item.iconPath,
            currentAppUrl = item.path
        )
        if (success) {
            val iconInfo = if (item.iconPath != null) " (Custom icon)" else ""
            _statusMessage.value = "Added '$finalName' to Home screen$iconInfo"
        } else {
            _statusMessage.value = "Your launcher does not support home screen shortcuts"
        }
    }
}
