package com.example.ui.viewmodel

import android.app.Application
import android.content.Context
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AppDatabase
import com.example.data.BookmarkItem
import com.example.data.BrowserRepository
import com.example.data.HistoryItem
import com.example.manager.AppTheme
import com.example.manager.DisplayMode
import com.example.manager.SearchEngine
import com.example.manager.SearchEngineManager
import com.example.manager.SettingsManager
import com.example.manager.PermissionManager
import com.example.manager.PermissionState
import com.example.manager.SitePermissionType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlinx.coroutines.flow.update
import com.example.devtools.*
import com.example.ui.components.safeDestroy

data class BrowserTab(
    val id: String = UUID.randomUUID().toString(),
    val url: String = "",
    val title: String = "New Tab",
    val progress: Int = 0,
    val isLoading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isPrivate: Boolean = false,
    val loadError: String? = null,
    val isPlayingAudio: Boolean = false,
    val isMuted: Boolean = false,
    val isSuspended: Boolean = false,
    val isPinned: Boolean = false,
    val groupName: String? = null
)

class BrowserViewModel(application: Application) : AndroidViewModel(application) {
    private val TAG = "BrowserViewModel"

    private val db: AppDatabase by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AppDatabase.getDatabase(application)
    }
    private val repository = BrowserRepository { db }
    val downloadRepository = com.example.data.DownloadRepository { db.downloadDao() }
    val downloadManager = com.example.manager.AppDownloadManager(application, downloadRepository, viewModelScope)
    private val settings = SettingsManager(application)
    val permissionManager = PermissionManager(application)

    var isColdStartCompleted: Boolean
        get() = sharedColdStartCompleted
        set(value) {
            sharedColdStartCompleted = value
        }

    val webViewPool: MutableMap<String, WebView>
        get() = sharedWebViewPool

    private val _isVideoFullscreen = MutableStateFlow(false)
    val isVideoFullscreen = _isVideoFullscreen.asStateFlow()

    @Volatile
    private var exitVideoFullscreenCallback: (() -> Unit)? = null

    fun onEnterVideoFullscreen(exitCallback: () -> Unit) {
        exitVideoFullscreenCallback = exitCallback
        _isVideoFullscreen.value = true
    }

    fun onExitVideoFullscreen() {
        exitVideoFullscreenCallback = null
        _isVideoFullscreen.value = false
    }

    fun exitVideoFullscreen(): Boolean {
        val cb = exitVideoFullscreenCallback
        if (cb != null) {
            exitVideoFullscreenCallback = null
            _isVideoFullscreen.value = false
            cb.invoke()
            return true
        }
        if (_isVideoFullscreen.value) {
            _isVideoFullscreen.value = false
            return true
        }
        return false
    }

    fun destroyAndRemoveWebView(tabId: String) {
        val wv = sharedWebViewPool.remove(tabId) ?: return
        wv.safeDestroy()
    }

    data class PendingPermissionRequest(
        val url: String,
        val types: List<SitePermissionType>,
        val isIncognito: Boolean = false,
        val onGrant: (List<SitePermissionType>) -> Unit,
        val onDeny: () -> Unit
    )

    private val _pendingPermissionRequest = MutableStateFlow<PendingPermissionRequest?>(null)
    val pendingPermissionRequest = _pendingPermissionRequest.asStateFlow()

    private val _intentToOpen = MutableStateFlow<String?>(null)
    val intentToOpen = _intentToOpen.asStateFlow()

    fun requestOpenIntent(url: String) {
        _intentToOpen.value = url
    }

    fun clearIntentToOpen() {
        _intentToOpen.value = null
    }

    private val _activePermissions = MutableStateFlow<Map<String, Set<SitePermissionType>>>(emptyMap())
    val activePermissions = _activePermissions.asStateFlow()

    fun requestSitePermission(
        url: String,
        types: List<SitePermissionType>,
        isIncognito: Boolean,
        tabId: String = _activeTabId.value,
        topLevelUrl: String? = null,
        onResult: (granted: List<SitePermissionType>) -> Unit
    ) {
        if (tabId != _activeTabId.value) {
            onResult(emptyList())
            return
        }
        if (topLevelUrl != null && !PermissionManager.isSameNormalizedOrigin(url, topLevelUrl)) {
            com.example.manager.SecurityLogger.logPermissionDenied(
                "BrowserViewModel",
                "Blocked cross-origin iframe permission request"
            )
            onResult(emptyList())
            return
        }
        val granted = mutableListOf<SitePermissionType>()
        val unhandled = mutableListOf<SitePermissionType>()

        for (type in types) {
            if (!PermissionManager.isOriginEligibleForPermission(url, type)) {
                continue
            }
            val state = if (isIncognito) PermissionState.ASK else permissionManager.getWebsitePermission(url, type)
            when (state) {
                PermissionState.ALLOW -> granted.add(type)
                PermissionState.BLOCK -> { /* blocked */ }
                PermissionState.ASK -> unhandled.add(type)
            }
        }

        if (unhandled.isEmpty()) {
            onResult(granted)
            return
        }

        // Deny any existing superseded permission prompt so its WebView callback never hangs
        _pendingPermissionRequest.value?.onDeny?.invoke()

        _pendingPermissionRequest.value = PendingPermissionRequest(
            url = PermissionManager.normalizePermissionOrigin(url) ?: url,
            types = unhandled,
            isIncognito = isIncognito,
            onGrant = { newlyGranted ->
                onResult(granted + newlyGranted)
                _pendingPermissionRequest.value = null
            },
            onDeny = {
                onResult(granted)
                _pendingPermissionRequest.value = null
            }
        )
    }

    fun handlePermissionChoice(url: String, type: SitePermissionType, state: PermissionState, isIncognito: Boolean) {
        if (!isIncognito) {
            permissionManager.setWebsitePermission(url, type, state)
        }
    }

    fun clearPendingPermissionRequest() {
        _pendingPermissionRequest.value = null
    }

    fun addActivePermission(tabId: String, type: SitePermissionType) {
        _activePermissions.update { currentMap ->
            val current = currentMap.toMutableMap()
            val set = current[tabId]?.toMutableSet() ?: mutableSetOf()
            set.add(type)
            current[tabId] = set
            current
        }
    }

    fun removeActivePermission(tabId: String, type: SitePermissionType) {
        _activePermissions.update { currentMap ->
            val current = currentMap.toMutableMap()
            val set = current[tabId]?.toMutableSet() ?: mutableSetOf()
            set.remove(type)
            if (set.isEmpty()) {
                current.remove(tabId)
            } else {
                current[tabId] = set
            }
            current
        }
    }

    fun clearTabActivePermissions(tabId: String) {
        _activePermissions.update { it - tabId }
    }

    val bookmarksState: StateFlow<List<BookmarkItem>> = repository.allBookmarks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val historyState: StateFlow<List<HistoryItem>> = repository.allHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _showSettings = MutableStateFlow(false)
    val showSettings = _showSettings.asStateFlow()

    private val _showHistory = MutableStateFlow(false)
    val showHistory = _showHistory.asStateFlow()

    private val _showBookmarks = MutableStateFlow(false)
    val showBookmarks = _showBookmarks.asStateFlow()

    private val _showTabsDialog = MutableStateFlow(false)
    val showTabsDialog = _showTabsDialog.asStateFlow()

    private val _showDownloadsDialog = MutableStateFlow(false)
    val showDownloadsDialog = _showDownloadsDialog.asStateFlow()

    fun setDownloadsVisible(visible: Boolean) {
        _showDownloadsDialog.value = visible
    }

    private val _tabs = MutableStateFlow<List<BrowserTab>>(
        run {
            val loaded = settings.loadTabs()
            if (!loaded.isNullOrEmpty()) {
                loaded.map { tab ->
                    if (tab.title == "Loading..." && tab.url == "https://www.google.com") {
                        tab.copy(url = "", title = "New Tab")
                    } else tab
                }
            } else {
                listOf(BrowserTab(url = "", title = "New Tab", isPrivate = false))
            }
        }
    )
    val tabs = _tabs.asStateFlow()

    private val _activeTabId = MutableStateFlow(
        run {
            val savedActiveId = settings.getActiveTabId()
            val loadedIds = _tabs.value.map { it.id }
            if (savedActiveId != null && savedActiveId in loadedIds) {
                savedActiveId
            } else {
                _tabs.value[0].id
            }
        }
    )
    val activeTabId = _activeTabId.asStateFlow()

    private var tabSaveJob: kotlinx.coroutines.Job? = null

    private fun saveCurrentTabsToPreferences() {
        tabSaveJob?.cancel()
        tabSaveJob = null
        val regularTabs = _tabs.value.filter { !it.isPrivate }
        settings.saveTabs(regularTabs, _activeTabId.value)
    }

    private fun saveCurrentTabsToPreferencesDebounced() {
        tabSaveJob?.cancel()
        tabSaveJob = viewModelScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(350L)
            val regularTabs = _tabs.value.filter { !it.isPrivate }
            settings.saveTabs(regularTabs, _activeTabId.value)
        }
    }

    fun flushTabPersistenceNow() {
        tabSaveJob?.cancel()
        tabSaveJob = null
        val regularTabs = _tabs.value.filter { !it.isPrivate }
        settings.saveTabs(regularTabs, _activeTabId.value)
    }

    private val _adBlockMode = MutableStateFlow(settings.adBlockMode)
    val adBlockMode = _adBlockMode.asStateFlow()

    private val _adBlockEnabled = MutableStateFlow(settings.adBlockMode != com.example.manager.AdBlockMode.OFF)
    val adBlockEnabled = _adBlockEnabled.asStateFlow()

    private val _trackerBlockEnabled = MutableStateFlow(settings.isTrackerBlockEnabled)
    val trackerBlockEnabled = _trackerBlockEnabled.asStateFlow()

    private val _adguardDnsLayerEnabled = MutableStateFlow(settings.adguardDnsLayerEnabled)
    val adguardDnsLayerEnabled = _adguardDnsLayerEnabled.asStateFlow()

    private val _dohProvider = MutableStateFlow(settings.dohProvider)
    val dohProvider = _dohProvider.asStateFlow()

    private val _customDohUrl = MutableStateFlow(settings.customDohUrl)
    val customDohUrl = _customDohUrl.asStateFlow()

    private val _customAbpRules = MutableStateFlow(settings.getCustomAbpRules())
    val customAbpRules = _customAbpRules.asStateFlow()

    private val _blacklistedLinks = MutableStateFlow(settings.getManualBlacklistedLinks())
    val blacklistedLinks = _blacklistedLinks.asStateFlow()

    @Volatile
    private var compiledBlacklistRules: List<com.example.manager.LinkBlacklistRule> =
        com.example.manager.LinkBlacklistMatcher.compileAll(_blacklistedLinks.value)

    private val _showLinkBlacklistDialog = MutableStateFlow(false)
    val showLinkBlacklistDialog = _showLinkBlacklistDialog.asStateFlow()

    private val _blockedLinkEvent = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val blockedLinkEvent = _blockedLinkEvent.asSharedFlow()

    fun setLinkBlacklistDialogVisible(visible: Boolean) {
        _showLinkBlacklistDialog.value = visible
    }

    fun isUrlBlacklisted(url: String?): Boolean {
        return com.example.manager.LinkBlacklistMatcher.isBlocked(url, compiledBlacklistRules)
    }

    fun findMatchingBlacklistRule(url: String?): String? {
        return com.example.manager.LinkBlacklistMatcher.findMatchingRule(url, compiledBlacklistRules)?.rawRule
    }

    fun addBlacklistedLink(
        rawInput: String,
        blockWholeDomain: Boolean = false
    ): com.example.manager.LinkBlacklistAddResult {
        val current = _blacklistedLinks.value
        if (current.size >= SettingsManager.MAX_MANUAL_BLACKLIST_LINKS) {
            return com.example.manager.LinkBlacklistAddResult.Rejected(
                com.example.manager.LinkBlacklistValidationError.LIMIT_REACHED
            )
        }
        val normalizedResult = com.example.manager.LinkBlacklistMatcher.normalizeEntry(
            rawInput = rawInput,
            blockWholeDomain = blockWholeDomain
        )
        val normalized = normalizedResult.getOrElse { err ->
            val reason = (err as? com.example.manager.LinkBlacklistMatcher.ValidationException)?.error
                ?: com.example.manager.LinkBlacklistValidationError.INVALID_URL
            return com.example.manager.LinkBlacklistAddResult.Rejected(reason)
        }
        if (current.any { it.equals(normalized, ignoreCase = true) }) {
            return com.example.manager.LinkBlacklistAddResult.Rejected(
                com.example.manager.LinkBlacklistValidationError.DUPLICATE
            )
        }
        val updated = listOf(normalized) + current
        settings.saveManualBlacklistedLinks(updated)
        val saved = settings.getManualBlacklistedLinks()
        compiledBlacklistRules = com.example.manager.LinkBlacklistMatcher.compileAll(saved)
        _blacklistedLinks.value = saved
        return com.example.manager.LinkBlacklistAddResult.Added(normalized)
    }

    fun removeBlacklistedLink(entry: String) {
        val updated = _blacklistedLinks.value.filterNot { it == entry }
        settings.saveManualBlacklistedLinks(updated)
        val saved = settings.getManualBlacklistedLinks()
        compiledBlacklistRules = com.example.manager.LinkBlacklistMatcher.compileAll(saved)
        _blacklistedLinks.value = saved
    }

    fun clearAllBlacklistedLinks() {
        settings.clearManualBlacklistedLinks()
        compiledBlacklistRules = emptyList()
        _blacklistedLinks.value = emptyList()
    }

    fun reportManualBlacklistBlocked(url: String) {
        incrementBlockedStats(url, "Blacklist")
        _blockedLinkEvent.tryEmit(url)
    }

    private val _readingListItems = MutableStateFlow(
        com.example.manager.PageExportManager.loadReadingList(application)
    )
    val readingListItems = _readingListItems.asStateFlow()

    private val _showReadingListDialog = MutableStateFlow(false)
    val showReadingListDialog = _showReadingListDialog.asStateFlow()

    fun setReadingListVisible(visible: Boolean) {
        if (visible) {
            _readingListItems.value = com.example.manager.PageExportManager.loadReadingList(getApplication())
        }
        _showReadingListDialog.value = visible
    }

    fun saveCurrentPageToReadingList(
        webView: WebView?,
        tab: BrowserTab,
        onComplete: (saved: Boolean, blockedIncognito: Boolean) -> Unit
    ) {
        if (tab.isPrivate) {
            onComplete(false, true)
            return
        }
        if (!com.example.manager.PageExportManager.canSaveForReadingList(tab.url, isPrivate = false)) {
            onComplete(false, false)
            return
        }

        val appCtx = getApplication<Application>()
        val persistSnapshot: (com.example.manager.PageExportManager.ExtractedArticle) -> Unit = { article ->
            viewModelScope.launch(Dispatchers.IO) {
                val saved = com.example.manager.PageExportManager.saveReadingListItem(
                    context = appCtx,
                    url = tab.url,
                    title = article.title.ifBlank { tab.title },
                    excerpt = article.excerpt,
                    bodyText = article.body,
                    isPrivate = false
                )
                if (saved != null) {
                    _readingListItems.value = com.example.manager.PageExportManager.loadReadingList(appCtx)
                    val archiveFile = com.example.manager.PageExportManager.getArchiveTargetFile(appCtx, saved.id)
                    withContext(Dispatchers.Main) {
                        if (webView != null && archiveFile != null) {
                            runCatching {
                                webView.saveWebArchive(archiveFile.absolutePath, false) { savedPath ->
                                    if (!savedPath.isNullOrBlank()) {
                                        viewModelScope.launch(Dispatchers.IO) {
                                            _readingListItems.value =
                                                com.example.manager.PageExportManager.markArchiveSaved(appCtx, saved.id)
                                        }
                                    }
                                }
                            }
                        }
                        onComplete(true, false)
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        onComplete(false, false)
                    }
                }
            }
        }

        if (webView != null) {
            try {
                webView.evaluateJavascript(com.example.manager.PageExportManager.ARTICLE_EXTRACT_JS) { rawJson ->
                    val article = com.example.manager.PageExportManager.parseExtractedArticleJson(rawJson, tab.title)
                    persistSnapshot(article)
                }
            } catch (_: Exception) {
                persistSnapshot(
                    com.example.manager.PageExportManager.ExtractedArticle(
                        title = tab.title,
                        excerpt = "",
                        body = ""
                    )
                )
            }
        } else {
            persistSnapshot(
                com.example.manager.PageExportManager.ExtractedArticle(
                    title = tab.title,
                    excerpt = "",
                    body = ""
                )
            )
        }
    }

    fun toggleReadingListRead(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _readingListItems.value = com.example.manager.PageExportManager.toggleReadState(getApplication(), id)
        }
    }

    fun deleteReadingListItem(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _readingListItems.value = com.example.manager.PageExportManager.deleteItem(getApplication(), id)
        }
    }

    fun clearReadingList() {
        viewModelScope.launch(Dispatchers.IO) {
            com.example.manager.PageExportManager.clearAll(getApplication())
            _readingListItems.value = emptyList()
        }
    }

    fun openReadingListItemInNewTab(url: String) {
        if (!com.example.manager.SecurityGuardEngine.isSafeWebNavigationUrl(url)) return
        _showReadingListDialog.value = false
        addNewTab(url = url, isPrivate = false)
    }

    private val _privacyShieldMode = MutableStateFlow(settings.privacyShieldMode)
    val privacyShieldMode = _privacyShieldMode.asStateFlow()

    private val _preventWebRtcLeak = MutableStateFlow(settings.preventWebRtcLeak)
    val preventWebRtcLeak = _preventWebRtcLeak.asStateFlow()

    private val _strictWebRtcMode = MutableStateFlow(settings.strictWebRtcMode)
    val strictWebRtcMode = _strictWebRtcMode.asStateFlow()

    private val _clearCookiesOnExit = MutableStateFlow(settings.clearCookiesOnExit)
    val clearCookiesOnExit = _clearCookiesOnExit.asStateFlow()
    
    private val _trackerCookiesBlockedCount = MutableStateFlow(settings.trackersCookiesBlockedCount)
    val trackerCookiesBlockedCount = _trackerCookiesBlockedCount.asStateFlow()

    private val _fingerprintingBlockedCount = MutableStateFlow(settings.fingerprintingBlockedCount)
    val fingerprintingBlockedCount = _fingerprintingBlockedCount.asStateFlow()

    private val _thirdPartyCookiesBlockedCount = MutableStateFlow(settings.thirdPartyCookiesBlockedCount)
    val thirdPartyCookiesBlockedCount = _thirdPartyCookiesBlockedCount.asStateFlow()
    
    private val _openPopupsInNewTab = MutableStateFlow(settings.openPopupsInNewTab)
    val openPopupsInNewTab = _openPopupsInNewTab.asStateFlow()

    private val _blockSuspiciousRedirects = MutableStateFlow(settings.blockSuspiciousRedirects)
    val blockSuspiciousRedirects = _blockSuspiciousRedirects.asStateFlow()

    private val _selectedSearchEngine = MutableStateFlow(settings.selectedSearchEngine)
    val selectedSearchEngine = _selectedSearchEngine.asStateFlow()

    private val _appTheme = MutableStateFlow(settings.appTheme)
    val appTheme = _appTheme.asStateFlow()

    private val _accentPreset = MutableStateFlow(settings.accentPreset)
    val accentPreset = _accentPreset.asStateFlow()

    private val _dynamicColorEnabled = MutableStateFlow(settings.dynamicColorEnabled)
    val dynamicColorEnabled = _dynamicColorEnabled.asStateFlow()

    private val _appLanguage = MutableStateFlow(settings.appLanguage)
    val appLanguage = _appLanguage.asStateFlow()

    private val _forceWebPageDarkMode = MutableStateFlow(settings.forceWebPageDarkMode)
    val forceWebPageDarkMode = _forceWebPageDarkMode.asStateFlow()

    private val _dolbyDeviceCapabilities = MutableStateFlow(
        com.example.manager.DolbyMediaEngine.detectDeviceCapabilities(application)
    )
    val dolbyDeviceCapabilities = _dolbyDeviceCapabilities.asStateFlow()

    private val _dolbyAtmosEnabled = MutableStateFlow(
        settings.dolbyAtmosEnabled && _dolbyDeviceCapabilities.value.canEnableAtmos
    )
    val dolbyAtmosEnabled = _dolbyAtmosEnabled.asStateFlow()

    private val _dolbyAtmosProfile = MutableStateFlow(settings.dolbyAtmosProfile)
    val dolbyAtmosProfile = _dolbyAtmosProfile.asStateFlow()

    private val _dolbyVisionEnabled = MutableStateFlow(
        settings.dolbyVisionEnabled && _dolbyDeviceCapabilities.value.canEnableDolbyVision
    )
    val dolbyVisionEnabled = _dolbyVisionEnabled.asStateFlow()

    private val _dolbyVisionMode = MutableStateFlow(settings.dolbyVisionMode)
    val dolbyVisionMode = _dolbyVisionMode.asStateFlow()

    private val _lastDolbyActivationMessage = MutableStateFlow<String?>(null)
    val lastDolbyActivationMessage = _lastDolbyActivationMessage.asStateFlow()

    fun clearDolbyActivationMessage() {
        _lastDolbyActivationMessage.value = null
    }

    private val _showDolbyDialog = MutableStateFlow(false)
    val showDolbyDialog = _showDolbyDialog.asStateFlow()

    fun setDolbyDialogVisible(visible: Boolean) {
        _showDolbyDialog.value = visible
    }

    private val _quickLinks = MutableStateFlow(com.example.manager.QuickLinkStore.load(application))
    val quickLinks = _quickLinks.asStateFlow()

    private val _displayMode = MutableStateFlow(settings.displayMode)
    val displayMode = _displayMode.asStateFlow()

    private val _streamingBoostEnabled = MutableStateFlow(settings.isStreamingBoostEnabled)
    val streamingBoostEnabled = _streamingBoostEnabled.asStateFlow()

    private val _downloadAcceleration = MutableStateFlow(settings.downloadAcceleration)
    val downloadAcceleration = _downloadAcceleration.asStateFlow()

    private val _inspectToolsEnabled = MutableStateFlow(settings.isInspectToolsEnabled)
    val inspectToolsEnabled = _inspectToolsEnabled.asStateFlow()

    private val _allowScreenRecording = MutableStateFlow(settings.allowScreenRecording)
    val allowScreenRecording = _allowScreenRecording.asStateFlow()

    private val _dataSaverEnabled = MutableStateFlow(settings.isDataSaverEnabled)
    val dataSaverEnabled = _dataSaverEnabled.asStateFlow()

    private val _backgroundPlaybackEnabled = MutableStateFlow(settings.isBackgroundPlaybackEnabled)
    val backgroundPlaybackEnabled = _backgroundPlaybackEnabled.asStateFlow()

    private val _isPipMode = MutableStateFlow(false)
    val isPipMode = _isPipMode.asStateFlow()

    private val _isAppPaused = MutableStateFlow(false)
    val isAppPaused = _isAppPaused.asStateFlow()

    fun setAppPaused(paused: Boolean) {
        _isAppPaused.value = paused
    }

    fun setPipMode(enabled: Boolean) {
        _isPipMode.value = enabled
    }

    private val devToolsController = com.example.devtools.DevToolsStateController(
        maxConsoleMessageLength = MAX_CONSOLE_MESSAGE_LENGTH,
        maxConsoleSourceLength = MAX_CONSOLE_SOURCE_LENGTH,
        maxConsoleEntriesPerTab = MAX_CONSOLE_ENTRIES_PER_TAB,
        maxConsoleEntriesPerSecond = MAX_CONSOLE_ENTRIES_PER_SECOND
    )
    val devToolsStates = devToolsController.states

    init {
        if (settings.dolbyAtmosEnabled && !_dolbyAtmosEnabled.value) {
            settings.dolbyAtmosEnabled = false
        }
        if (settings.dolbyVisionEnabled && !_dolbyVisionEnabled.value) {
            settings.dolbyVisionEnabled = false
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                com.example.manager.FilterListManager.loadRules(getApplication())
                Log.d(TAG, "AdBlock filter lists loaded successfully")
            } catch (e: Exception) {
                Log.w(TAG, "Filter list load failed: ${e.message}")
            }
            try {
                val refreshed = com.example.manager.DolbyMediaEngine.detectDeviceCapabilities(getApplication())
                onDolbyCapabilitiesChanged(refreshed)
                com.example.manager.DolbyMediaEngine.applyNativeDolbyAtmosState(
                    context = getApplication(),
                    enabled = _dolbyAtmosEnabled.value,
                    profile = _dolbyAtmosProfile.value
                )
            } catch (e: Exception) {
                Log.w(TAG, "Initial Dolby capability sync warning: ${e.message}")
            }
        }
    }

    fun toggleDevTools(tabId: String) = devToolsController.toggleDevTools(tabId)

    fun openDevTools(tabId: String, tab: DevToolsTab) = devToolsController.openDevTools(tabId, tab)

    fun setDevToolsTab(tabId: String, tab: DevToolsTab) = devToolsController.setDevToolsTab(tabId, tab)

    fun setElementPickerActive(tabId: String, active: Boolean) = devToolsController.setElementPickerActive(tabId, active)

    fun updateSelectedElement(tabId: String, element: SelectedElement) = devToolsController.updateSelectedElement(tabId, element)

    fun addConsoleEntry(tabId: String, entry: ConsoleEntry) =
        devToolsController.addConsoleEntry(tabId, entry, _inspectToolsEnabled.value)

    fun addConsoleResult(tabId: String, command: String, result: String) =
        devToolsController.addConsoleResult(tabId, command, result)

    fun clearConsole(tabId: String) = devToolsController.clearConsole(tabId)

    fun recordNetworkRequest(
        tabId: String,
        url: String,
        method: String,
        isMainFrame: Boolean,
        hasGesture: Boolean,
        headers: Map<String, String>,
        resourceType: ResourceType
    ): String = devToolsController.recordNetworkRequest(tabId, url, method, isMainFrame, hasGesture, headers, resourceType)

    fun updateNetworkBlocked(tabId: String, entryId: String, reason: String) =
        devToolsController.updateNetworkBlocked(tabId, entryId, reason)

    fun updateNetworkAllowed(tabId: String, entryId: String, statusCode: Int? = null, mimeType: String? = null) =
        devToolsController.updateNetworkAllowed(tabId, entryId, statusCode, mimeType)

    fun clearNetwork(tabId: String) = devToolsController.clearNetwork(tabId)

    fun updateDomSource(tabId: String, source: String) = devToolsController.updateDomSource(tabId, source)

    fun updateStorageSnapshot(tabId: String, snapshot: StorageSnapshot) =
        devToolsController.updateStorageSnapshot(tabId, snapshot)

    fun refreshSecuritySnapshot(tabId: String, currentUrl: String, isPrivate: Boolean) {
        devToolsController.refreshSecuritySnapshot(
            tabId = tabId,
            currentUrl = currentUrl,
            isPrivate = isPrivate,
            adBlockModeName = adBlockMode.value.name,
            isTrackerBlockEnabled = trackerBlockEnabled.value,
            thirdPartyCookiesAllowed = !isPrivate && (privacyShieldMode.value != com.example.manager.PrivacyShieldMode.STRICT),
            safeBrowsingReady = com.example.manager.SecurityGuardEngine.isSafeBrowsingRuntimeReady
        )
    }

    fun updateLastSslError(tabId: String, error: String) = devToolsController.updateLastSslError(tabId, error)

    fun updateLastSafeBrowsingThreat(tabId: String, threat: String) =
        devToolsController.updateLastSafeBrowsingThreat(tabId, threat)

    fun clearDevToolsState(tabId: String) = devToolsController.clearDevToolsState(tabId)

    private val _adBlockDisabledDomains = MutableStateFlow(settings.getAdBlockDisabledDomains())
    val adBlockDisabledDomains = _adBlockDisabledDomains.asStateFlow()

    fun setAdBlockDisabledForDomain(domain: String, disabled: Boolean) {
        settings.setAdBlockDisabledForDomain(domain, disabled)
        _adBlockDisabledDomains.value = settings.getAdBlockDisabledDomains()
    }

    fun addWhitelistedDomain(rawInput: String): Boolean {
        val normalized = normalizeWhitelistDomainInput(rawInput)
        if (normalized.isEmpty()) return false
        setAdBlockDisabledForDomain(normalized, true)
        return true
    }

    fun removeWhitelistedDomain(domain: String) {
        setAdBlockDisabledForDomain(domain, false)
    }

    fun clearAllAdBlockExceptions() {
        settings.clearAdBlockExceptions()
        _adBlockDisabledDomains.value = emptySet()
    }

    fun getBlockedLogsForPage(url: String): List<com.yourbrowser.adblock.BlockedRequest> {
        return com.yourbrowser.adblock.AlexShieldV5LogStore.getBlockedLogsForPage(url)
    }

    fun clearBlockedLogs() {
        com.yourbrowser.adblock.AlexShieldV5LogStore.clearAll()
    }

    fun incrementBlockedStats(blockedUrl: String, reason: String = "Popup") {
        val activeId = _activeTabId.value
        val activeTab = _tabs.value.find { it.id == activeId }
        if (activeTab?.isPrivate != true) {
            com.yourbrowser.adblock.AlexShieldV5LogStore.add(
                tabId = activeId,
                pageUrl = activeTab?.url.orEmpty(),
                blockedUrl = blockedUrl,
                reason = reason
            )
        }
    }

    fun toggleTabMute(tabId: String) {
        _tabs.update { currentTabs ->
            currentTabs.map {
                if (it.id == tabId) it.copy(isMuted = !it.isMuted) else it
            }
        }
    }

    fun updateTabPlayingAudio(tabId: String, isPlayingAudio: Boolean) {
        val existing = _tabs.value.find { it.id == tabId } ?: return
        if (existing.isPlayingAudio == isPlayingAudio) return
        _tabs.update { currentTabs ->
            currentTabs.map {
                if (it.id == tabId) it.copy(isPlayingAudio = isPlayingAudio) else it
            }
        }
    }

    private val _stealthTrapsDefusedCount = MutableStateFlow(settings.stealthTrapsDefusedCount)
    val stealthTrapsDefusedCount = _stealthTrapsDefusedCount.asStateFlow()

    fun recordStealthTrapDefused() {
        settings.incrementStealthTrapsDefused()
        _stealthTrapsDefusedCount.value = settings.stealthTrapsDefusedCount
    }

    private val _isElementZapperActive = MutableStateFlow(false)
    val isElementZapperActive = _isElementZapperActive.asStateFlow()

    private val _zapperSessionToken = MutableStateFlow("")
    val zapperSessionToken = _zapperSessionToken.asStateFlow()

    private val _zapperPreviewSelector = MutableStateFlow("")
    val zapperPreviewSelector = _zapperPreviewSelector.asStateFlow()

    private val _zapperPreviewTag = MutableStateFlow("")
    val zapperPreviewTag = _zapperPreviewTag.asStateFlow()

    private val _zapperRulesVersion = MutableStateFlow(0)
    val zapperRulesVersion = _zapperRulesVersion.asStateFlow()

    private fun loadSanitizedZapperMap(): Map<String, List<String>> {
        val raw = settings.getAllCustomZapperRules()
        val result = java.util.TreeMap<String, List<String>>()
        for ((host, selectors) in raw) {
            val valid = selectors.filter { isValidZapperSelector(it) }
            if (valid.isNotEmpty()) {
                result[host] = valid
            }
        }
        return result
    }

    private val _allCustomZapperRules = MutableStateFlow(loadSanitizedZapperMap())
    val allCustomZapperRules = _allCustomZapperRules.asStateFlow()

    fun setElementZapperActive(active: Boolean) {
        if (active) {
            _zapperSessionToken.value = java.util.UUID.randomUUID().toString()
            _isElementZapperActive.value = true
        } else {
            _isElementZapperActive.value = false
            _zapperSessionToken.value = ""
            _zapperPreviewSelector.value = ""
            _zapperPreviewTag.value = ""
        }
    }

    fun verifyAndSelectZapperElement(token: String, selector: String, tag: String): Boolean {
        val activeToken = _zapperSessionToken.value
        if (!_isElementZapperActive.value || activeToken.isBlank() || token != activeToken) {
            return false
        }
        val cleanSel = selector.trim().take(160)
        if (!isValidZapperSelector(cleanSel)) return false
        val cleanTag = tag.trim().take(32).replace(ZAPPER_TAG_SANITIZE_REGEX, "")
        _zapperPreviewSelector.value = cleanSel
        _zapperPreviewTag.value = cleanTag
        return true
    }

    fun onZapperElementSelected(selector: String, tag: String) {
        val cleanSel = selector.trim().take(160)
        if (!isValidZapperSelector(cleanSel)) return
        _zapperPreviewSelector.value = cleanSel
        _zapperPreviewTag.value = tag.trim().take(32).replace(ZAPPER_TAG_SANITIZE_REGEX, "")
    }

    fun getCustomZapperRulesForHost(host: String): List<String> {
        return settings.getCustomZapperRules(host).filter { isValidZapperSelector(it) }
    }

    fun addCustomZapperRule(host: String, selector: String) {
        val norm = host.lowercase().trim().removeSurrounding("[", "]").trimEnd('.').removePrefix("www.")
        val cleanSelector = selector.trim().take(160)
        if (norm.isBlank() || !isValidZapperSelector(cleanSelector)) return
        val current = settings.getCustomZapperRules(norm)
            .filter { isValidZapperSelector(it) }
            .toMutableList()
        if (!current.contains(cleanSelector) && current.size < MAX_ZAPPER_RULES_PER_HOST) {
            current.add(cleanSelector)
            settings.saveCustomZapperRules(norm, current)
            _allCustomZapperRules.value = loadSanitizedZapperMap()
            _zapperRulesVersion.update { it + 1 }
        }
        _zapperPreviewSelector.value = ""
        _zapperPreviewTag.value = ""
    }

    fun undoLastCustomZapperRule(host: String): Boolean {
        val norm = host.lowercase().trim().removePrefix("www.")
        if (norm.isBlank()) return false
        val current = settings.getCustomZapperRules(norm).toMutableList()
        if (current.isEmpty()) return false
        current.removeAt(current.lastIndex)
        settings.saveCustomZapperRules(norm, current)
        _allCustomZapperRules.value = loadSanitizedZapperMap()
        _zapperRulesVersion.update { it + 1 }
        return true
    }

    fun removeCustomZapperRule(host: String, selector: String) {
        val norm = host.lowercase().trim().removePrefix("www.")
        if (norm.isBlank()) return
        val current = settings.getCustomZapperRules(norm)
            .filterNot { it.trim() == selector.trim() }
        settings.saveCustomZapperRules(norm, current)
        _allCustomZapperRules.value = loadSanitizedZapperMap()
        _zapperRulesVersion.update { it + 1 }
    }

    fun clearCustomZapperRulesForHost(host: String) {
        val norm = host.lowercase().trim().removePrefix("www.")
        if (norm.isBlank()) return
        settings.saveCustomZapperRules(norm, emptyList())
        _allCustomZapperRules.value = loadSanitizedZapperMap()
        _zapperRulesVersion.update { it + 1 }
    }

    fun clearAllCustomZapperRules() {
        settings.clearAllCustomZapperRules()
        _allCustomZapperRules.value = emptyMap()
        _zapperRulesVersion.update { it + 1 }
    }

    fun addCustomAbpRule(rawRule: String): com.example.manager.FilterListManager.CustomRuleValidationError? {
        val (cleanRule, err) = com.example.manager.FilterListManager.validateCustomAbpRule(rawRule)
        if (err != null || cleanRule == null) {
            return err ?: com.example.manager.FilterListManager.CustomRuleValidationError.UNPARSEABLE
        }
        val current = _customAbpRules.value.toMutableList()
        if (!current.contains(cleanRule)) {
            if (current.size >= com.example.manager.SettingsManager.MAX_CUSTOM_ABP_RULES) {
                return com.example.manager.FilterListManager.CustomRuleValidationError.TOO_LONG
            }
            current.add(0, cleanRule)
            settings.saveCustomAbpRules(current)
            val saved = settings.getCustomAbpRules()
            _customAbpRules.value = saved
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    com.example.manager.FilterListManager.reloadWithCustomRules(getApplication(), saved)
                }
            }
        }
        return null
    }

    fun removeCustomAbpRule(rule: String) {
        val updated = _customAbpRules.value.filterNot { it == rule }
        settings.saveCustomAbpRules(updated)
        val saved = settings.getCustomAbpRules()
        _customAbpRules.value = saved
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                com.example.manager.FilterListManager.reloadWithCustomRules(getApplication(), saved)
            }
        }
    }

    fun clearAllCustomAbpRules() {
        settings.saveCustomAbpRules(emptyList())
        _customAbpRules.value = emptyList()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                com.example.manager.FilterListManager.reloadWithCustomRules(getApplication(), emptyList())
            }
        }
    }

    private val _hibernateInactiveTabsSignal = MutableStateFlow(0L)
    val hibernateInactiveTabsSignal = _hibernateInactiveTabsSignal.asStateFlow()

    fun requestHibernateInactiveTabs() {
        _hibernateInactiveTabsSignal.value = System.currentTimeMillis()
    }

    fun markTabSuspended(tabId: String, suspended: Boolean) {
        _tabs.update { currentTabs ->
            currentTabs.map {
                if (it.id == tabId && it.isSuspended != suspended) {
                    it.copy(isSuspended = suspended, isLoading = false, isPlayingAudio = if (suspended) false else it.isPlayingAudio)
                } else it
            }
        }
    }

    // Each action carries a unique actionId so CustomWebView consumes it strictly once.
    sealed class NavigationAction(val actionId: String = UUID.randomUUID().toString()) {
        data class LoadUrl(val url: String, val id: String = UUID.randomUUID().toString()) : NavigationAction(id)
        data class GoBack(val id: String = UUID.randomUUID().toString()) : NavigationAction(id)
        data class GoForward(val id: String = UUID.randomUUID().toString()) : NavigationAction(id)
        data class Reload(val id: String = UUID.randomUUID().toString()) : NavigationAction(id)
        data class StopLoading(val id: String = UUID.randomUUID().toString()) : NavigationAction(id)
    }

    private val _navigationActions = MutableStateFlow<Map<String, NavigationAction>>(emptyMap())
    val navigationActions = _navigationActions.asStateFlow()

    // Per-tab visited URL history stack to guarantee reliable step-by-step Back navigation
    private val _tabHistoryStacks = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val tabHistoryStacks = _tabHistoryStacks.asStateFlow()

    fun pushTabHistoryUrl(tabId: String, url: String) {
        if (url.isBlank() || url == "about:blank") return
        _tabHistoryStacks.update { stacks ->
            val currentStack = stacks[tabId] ?: emptyList()
            if (currentStack.lastOrNull() == url) stacks
            else stacks + (tabId to (currentStack + url).takeLast(50))
        }
    }

    fun getTabHistoryStack(tabId: String): List<String> {
        return _tabHistoryStacks.value[tabId] ?: emptyList()
    }

    fun getActiveTab(): BrowserTab? {
        return _tabs.value.find { it.id == _activeTabId.value }
    }

    fun consumeNavigationAction(tabId: String, actionId: String? = null) {
        _navigationActions.update { currentMap ->
            val current = currentMap[tabId] ?: return@update currentMap
            if (actionId == null || current.actionId == actionId) {
                currentMap - tabId
            } else {
                currentMap
            }
        }
    }

    fun navigateTo(inputUrl: String) {
        val activeId = _activeTabId.value
        if (inputUrl.isBlank()) {
            _tabs.update { currentTabs ->
                currentTabs.map {
                    if (it.id == activeId) {
                        it.copy(
                            url = "",
                            title = if (it.isPrivate) "Private Tab" else "New Tab",
                            loadError = null,
                            isLoading = false,
                            progress = 0,
                            canGoBack = false,
                            canGoForward = false
                        )
                    } else it
                }
            }
            consumeNavigationAction(activeId)
            saveCurrentTabsToPreferences()
            return
        }

        val engine = SearchEngine.fromName(_selectedSearchEngine.value)
        val parsedUrl = SearchEngineManager.parseUrlOrQuery(inputUrl, engine)
        val host = com.example.manager.SecurityGuardEngine.extractHost(parsedUrl)
        val isTrusted = com.example.manager.SecurityGuardEngine.isHostUserTrusted(getApplication(), host)
        val finalUrl = if (isTrusted) {
            parsedUrl
        } else {
            com.example.manager.SecurityGuardEngine.upgradeUrlIfHttpsOnly(parsedUrl, _httpsOnlyMode.value)
        }

        if (isUrlBlacklisted(finalUrl)) {
            Log.w(TAG, "Blocked navigation to manually blacklisted URL: $finalUrl")
            reportManualBlacklistBlocked(finalUrl)
            return
        }

        val baseThreat = com.example.manager.SecurityGuardEngine.inspectUrlThreat(
            url = finalUrl,
            httpsOnlyEnabled = _httpsOnlyMode.value,
            phishingProtectionEnabled = _phishingProtectionEnabled.value,
            isUserTrustedHost = isTrusted
        )
        val threat = if (baseThreat.severity == com.example.manager.ThreatSeverity.SAFE &&
            _adguardDnsLayerEnabled.value && !isTrusted && host.isNotEmpty()
        ) {
            when (com.yourbrowser.adblock.AdGuardDnsFilter.peekCachedVerdict(host)) {
                true -> {
                    incrementBlockedStats(finalUrl, "DNS Filter")
                    com.example.manager.SecurityThreatAssessment(
                        url = finalUrl,
                        host = host,
                        severity = com.example.manager.ThreatSeverity.MALWARE_OR_SCAM,
                        title = "Diblokir oleh DNS-over-HTTPS",
                        reason = "Domain $host diblokir oleh filter DNS aman.",
                        recommendation = "Kembali ke halaman aman untuk melindungi perangkat Anda."
                    )
                }
                null -> {
                    com.yourbrowser.adblock.AdGuardDnsFilter.prefetch(host)
                    baseThreat
                }
                false -> baseThreat
            }
        } else {
            baseThreat
        }
        if (threat.severity != com.example.manager.ThreatSeverity.SAFE) {
            _tabSecurityThreats.update { it + (activeId to threat) }
        } else {
            _tabSecurityThreats.update { it - activeId }
        }

        pushTabHistoryUrl(activeId, finalUrl)

        _tabs.update { currentTabs ->
            currentTabs.map {
                if (it.id == activeId) it.copy(url = finalUrl, loadError = null, isLoading = threat.severity == com.example.manager.ThreatSeverity.SAFE, progress = 10) else it
            }
        }

        if (threat.severity == com.example.manager.ThreatSeverity.SAFE) {
            _navigationActions.update { it + (activeId to NavigationAction.LoadUrl(finalUrl)) }
        }
        saveCurrentTabsToPreferences()
    }

    fun goBack() {
        val activeId = _activeTabId.value
        val currentTab = _tabs.value.find { it.id == activeId } ?: return
        if (currentTab.url.isBlank() || currentTab.url == "about:blank") return
        _tabs.update { currentTabs ->
            currentTabs.map {
                if (it.id == activeId) it.copy(loadError = null) else it
            }
        }
        _navigationActions.update { it + (activeId to NavigationAction.GoBack()) }
    }

    fun goForward() {
        val activeId = _activeTabId.value
        _tabs.update { currentTabs ->
            currentTabs.map {
                if (it.id == activeId) it.copy(loadError = null) else it
            }
        }
        _navigationActions.update { it + (activeId to NavigationAction.GoForward()) }
    }

    fun reload() {
        val activeId = _activeTabId.value
        val activeTab = _tabs.value.find { it.id == activeId }
        if (activeTab == null || activeTab.url.isBlank() || activeTab.url == "about:blank") return
        _tabs.update { currentTabs ->
            currentTabs.map {
                if (it.id == activeId) it.copy(loadError = null, isLoading = true, progress = 10) else it
            }
        }
        _navigationActions.update { it + (activeId to NavigationAction.Reload()) }
    }

    fun stop() {
        val activeId = _activeTabId.value
        _tabs.update { currentTabs ->
            currentTabs.map {
                if (it.id == activeId) it.copy(isLoading = false) else it
            }
        }
        _navigationActions.update { it + (activeId to NavigationAction.StopLoading()) }
    }

    fun goHome() {
        navigateTo("") // Go to the home screen cleanly
    }

    fun addNewTab(url: String = "", isPrivate: Boolean = false) {
        val rawTrimmed = url.trim()
        val safeInitialUrl = if (rawTrimmed.isEmpty() || rawTrimmed.equals("about:blank", ignoreCase = true)) {
            ""
        } else if (com.example.manager.SecurityGuardEngine.isSafeWebNavigationUrl(rawTrimmed)) {
            val host = com.example.manager.SecurityGuardEngine.extractHost(rawTrimmed)
            val isTrusted = com.example.manager.SecurityGuardEngine.isHostUserTrusted(getApplication(), host)
            if (isTrusted) {
                rawTrimmed
            } else {
                com.example.manager.SecurityGuardEngine.upgradeUrlIfHttpsOnly(rawTrimmed, _httpsOnlyMode.value)
            }
        } else {
            Log.w(TAG, "Rejected unsafe scheme in addNewTab: $rawTrimmed")
            ""
        }

        if (safeInitialUrl.isNotEmpty() && isUrlBlacklisted(safeInitialUrl)) {
            Log.w(TAG, "Blocked new tab to manually blacklisted URL: $safeInitialUrl")
            reportManualBlacklistBlocked(safeInitialUrl)
            return
        }

        if (safeInitialUrl.isNotEmpty() && com.example.manager.SecurityGuardEngine.isOnlineGamblingUrl(safeInitialUrl)) {
            Log.w(TAG, "Auto-blocked online gambling (judol) new tab URL: $safeInitialUrl")
            incrementBlockedStats(safeInitialUrl, "Popup")
            return
        }

        val newTab = BrowserTab(
            url = safeInitialUrl,
            title = if (isPrivate) "Private Tab" else "New Tab",
            isPrivate = isPrivate
        )
        _tabs.update { it + newTab }
        _pendingPermissionRequest.value?.onDeny?.invoke()
        _pendingPermissionRequest.value = null
        _activeTabId.update { newTab.id }
        _showTabsDialog.update { false }

        if (_backgroundPlaybackEnabled.value) {
            val playingTabIds = _tabs.value.filter { it.isPlayingAudio }.map { it.id }.toSet()
            if (playingTabIds.isNotEmpty()) {
                val activeAudioViews = synchronized(webViewPool) {
                    playingTabIds.mapNotNull { webViewPool[it] }
                }
                activeAudioViews.forEach { wv ->
                    try {
                        wv.onResume()
                        wv.resumeTimers()
                    } catch (_: Exception) {}
                }
            }
        }

        if (safeInitialUrl.isNotEmpty() && safeInitialUrl != "about:blank") {
            val host = com.example.manager.SecurityGuardEngine.extractHost(safeInitialUrl)
            val isTrusted = com.example.manager.SecurityGuardEngine.isHostUserTrusted(getApplication(), host)
            val baseThreat = com.example.manager.SecurityGuardEngine.inspectUrlThreat(
                url = safeInitialUrl,
                httpsOnlyEnabled = _httpsOnlyMode.value,
                phishingProtectionEnabled = _phishingProtectionEnabled.value,
                isUserTrustedHost = isTrusted
            )
            val threat = if (baseThreat.severity == com.example.manager.ThreatSeverity.SAFE &&
                _adguardDnsLayerEnabled.value && !isTrusted && host.isNotEmpty()
            ) {
                when (com.yourbrowser.adblock.AdGuardDnsFilter.peekCachedVerdict(host)) {
                    true -> {
                        incrementBlockedStats(safeInitialUrl, "DNS Filter")
                        com.example.manager.SecurityThreatAssessment(
                            url = safeInitialUrl,
                            host = host,
                            severity = com.example.manager.ThreatSeverity.MALWARE_OR_SCAM,
                            title = "Diblokir oleh DNS-over-HTTPS",
                            reason = "Domain $host diblokir oleh filter DNS aman.",
                            recommendation = "Kembali ke halaman aman untuk melindungi perangkat Anda."
                        )
                    }
                    null -> {
                        com.yourbrowser.adblock.AdGuardDnsFilter.prefetch(host)
                        baseThreat
                    }
                    false -> baseThreat
                }
            } else {
                baseThreat
            }
            if (threat.severity != com.example.manager.ThreatSeverity.SAFE) {
                _tabSecurityThreats.update { it + (newTab.id to threat) }
            } else {
                _navigationActions.update { it + (newTab.id to NavigationAction.LoadUrl(safeInitialUrl)) }
            }
        }
        saveCurrentTabsToPreferences()
    }

    private val _closedTabs = mutableListOf<BrowserTab>()
    
    private fun cleanupClosedTabState(tabId: String) {
        val closingWv = synchronized(webViewPool) { webViewPool[tabId] }
        if (closingWv != null) {
            com.example.manager.BackgroundMediaController.clearSession(
                context = getApplication(),
                onlyIfPrivate = false,
                matchingWebView = closingWv
            )
        }
        if (_activeTabId.value == tabId) {
            _pendingPermissionRequest.value?.onDeny?.invoke()
            _pendingPermissionRequest.value = null
        }
        destroyAndRemoveWebView(tabId)
        clearDevToolsState(tabId)
        clearTabActivePermissions(tabId)
        _tabHistoryStacks.update { it - tabId }
        _navigationActions.update { it - tabId }
        _tabSecurityThreats.update { it - tabId }
        com.yourbrowser.adblock.AlexShieldV5LogStore.clearTab(tabId)
    }

    private val _privateSessionHosts = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun recordPrivateHost(host: String) {
        val raw = host.lowercase().trim()
        val clean = raw.removePrefix("www.")
        if (raw.isNotEmpty()) _privateSessionHosts.add(raw)
        if (clean.isNotEmpty()) _privateSessionHosts.add(clean)
    }

    private fun onAllPrivateTabsClosed() {
        com.example.manager.BackgroundMediaController.clearSession(
            context = getApplication(),
            onlyIfPrivate = true
        )
        downloadManager.clearIncognitoEntries()
        com.example.manager.SecurityGuardEngine.clearTemporaryBypasses()
        viewModelScope.launch(Dispatchers.IO) {
            downloadRepository.clearIncognito()
        }

        com.example.manager.SecurityGuardEngine.purgeIncognitoWebViewProfile()
        try {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.MULTI_PROFILE)) {
                val incognitoProfile = androidx.webkit.ProfileStore.getInstance()
                    .getProfile(com.example.manager.SecurityGuardEngine.INCOGNITO_WEBVIEW_PROFILE_NAME)
                incognitoProfile?.cookieManager?.removeAllCookies(null)
                incognitoProfile?.cookieManager?.flush()
                incognitoProfile?.webStorage?.deleteAllData()
            }
        } catch (_: Throwable) {}

        val cookieManager = android.webkit.CookieManager.getInstance()
        val webStorage = android.webkit.WebStorage.getInstance()
        val privateHostsToPurge = _privateSessionHosts.toSet()
        _privateSessionHosts.clear()

        com.example.manager.FaviconStore.clearPrivateSessionFavicons(privateHostsToPurge)

        for (host in privateHostsToPurge) {
            try {
                webStorage.deleteOrigin("https://$host")
                webStorage.deleteOrigin("http://$host")
                val regDomain = com.example.manager.SiteDomainPolicy.registrableDomain(host)
                val cookieString = cookieManager.getCookie("https://$host") ?: cookieManager.getCookie("http://$host")
                if (!cookieString.isNullOrBlank()) {
                    for (part in cookieString.split(";")) {
                        val name = part.substringBefore("=").trim()
                        if (name.isNotEmpty()) {
                            cookieManager.setCookie("https://$host", "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/; Secure")
                            cookieManager.setCookie("https://$host", "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/")
                            cookieManager.setCookie("https://$host", "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; domain=.$host; path=/; Secure")
                            cookieManager.setCookie("https://$host", "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; domain=$host; path=/; Secure")
                            cookieManager.setCookie("http://$host", "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/")
                            if (regDomain.isNotEmpty() && regDomain != host) {
                                cookieManager.setCookie("https://$host", "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; domain=.$regDomain; path=/; Secure")
                                cookieManager.setCookie("https://$host", "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; domain=$regDomain; path=/; Secure")
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        // Android WebView shares one process-wide CookieManager; only clear global session cookies when no regular web tab is open.
        val hasActiveRegularWebTabs = _tabs.value.any {
            !it.isPrivate && it.url.isNotBlank() && it.url != "about:blank"
        }
        if (!hasActiveRegularWebTabs) {
            try {
                cookieManager.removeSessionCookies(null)
            } catch (e: Exception) {
                Log.w(TAG, "Session cookie cleanup warning: ${e.message}")
            }
        }
        try {
            cookieManager.flush()
        } catch (_: Exception) {}
    }

    fun closeAllPrivateTabs() {
        val privateTabIds = _tabs.value.filter { it.isPrivate }.map { it.id }
        val nonPrivateTabs = _tabs.value.filter { !it.isPrivate }
        privateTabIds.forEach { cleanupClosedTabState(it) }
        
        if (nonPrivateTabs.isEmpty()) {
            val newTab = BrowserTab(url = "", title = "New Tab", isPrivate = false)
            _tabs.update { listOf(newTab) }
            _activeTabId.update { newTab.id }
            if (newTab.url.isNotEmpty()) {
                _navigationActions.update { it + (newTab.id to NavigationAction.LoadUrl(newTab.url)) }
            }
        } else {
            _tabs.update { nonPrivateTabs }
            if (_activeTabId.value !in _tabs.value.map { it.id }) {
                _activeTabId.update { _tabs.value.last().id }
            }
        }
        if (privateTabIds.isNotEmpty()) {
            onAllPrivateTabsClosed()
        }
        saveCurrentTabsToPreferences()
    }

    fun closeAllTabs(isIncognito: Boolean = false) {
        if (isIncognito) {
            closeAllPrivateTabs()
            return
        }
        val currentNormalTabs = _tabs.value.filter { !it.isPrivate }
        currentNormalTabs.forEach {
            _closedTabs.add(it)
            cleanupClosedTabState(it.id)
        }
        val privateTabs = _tabs.value.filter { it.isPrivate }
        val newTab = BrowserTab(url = "", title = "New Tab", isPrivate = false)
        _tabs.update { privateTabs + newTab }
        _activeTabId.update { newTab.id }
        saveCurrentTabsToPreferences()
    }

    fun togglePinTab(tabId: String) {
        _tabs.update { current ->
            val toggled = current.map { tab ->
                if (tab.id == tabId) tab.copy(isPinned = !tab.isPinned) else tab
            }
            val pinned = toggled.filter { it.isPinned }
            val unpinned = toggled.filter { !it.isPinned }
            pinned + unpinned
        }
        saveCurrentTabsToPreferences()
    }

    fun setTabGroup(tabId: String, rawGroupName: String?) {
        val clean = normalizeTabGroupName(rawGroupName)
        _tabs.update { current ->
            current.map { tab ->
                if (tab.id == tabId) tab.copy(groupName = clean) else tab
            }
        }
        saveCurrentTabsToPreferences()
    }

    fun duplicateTab(tabId: String) {
        val current = _tabs.value
        val idx = current.indexOfFirst { it.id == tabId }
        if (idx < 0) return
        val source = current[idx]
        val duplicated = BrowserTab(
            url = source.url,
            title = source.title,
            isPrivate = source.isPrivate,
            isPinned = false,
            groupName = source.groupName
        )
        val updated = current.toMutableList().apply {
            add(idx + 1, duplicated)
        }
        _tabs.value = updated
        _activeTabId.value = duplicated.id
        if (duplicated.url.isNotBlank() && duplicated.url != "about:blank") {
            _navigationActions.update { it + (duplicated.id to NavigationAction.LoadUrl(duplicated.url)) }
        }
        saveCurrentTabsToPreferences()
    }

    fun closeAllUnpinnedTabs(isIncognito: Boolean = false) {
        val toClose = _tabs.value.filter { it.isPrivate == isIncognito && !it.isPinned }
        if (toClose.isEmpty()) return
        toClose.forEach { tab ->
            if (!tab.isPrivate) _closedTabs.add(tab)
            cleanupClosedTabState(tab.id)
        }
        val remaining = _tabs.value.filterNot { tab -> toClose.any { it.id == tab.id } }
        val finalTabs = if (remaining.none { !it.isPrivate } && !isIncognito) {
            val newTab = BrowserTab(url = "", title = "New Tab", isPrivate = false)
            remaining + newTab
        } else if (remaining.isEmpty()) {
            listOf(BrowserTab(url = "", title = "New Tab", isPrivate = false))
        } else {
            remaining
        }
        _tabs.value = finalTabs
        if (finalTabs.none { it.id == _activeTabId.value }) {
            val preferred = finalTabs.lastOrNull { it.isPrivate == isIncognito } ?: finalTabs.last()
            _activeTabId.value = preferred.id
        }
        if (isIncognito && finalTabs.none { it.isPrivate }) {
            onAllPrivateTabsClosed()
        }
        saveCurrentTabsToPreferences()
    }

    fun closeOtherTabs(keepTabId: String) {
        val current = _tabs.value
        val keepTab = current.find { it.id == keepTabId } ?: return
        val toClose = current.filter {
            it.isPrivate == keepTab.isPrivate && it.id != keepTabId && !it.isPinned
        }
        if (toClose.isEmpty()) return
        toClose.forEach { tab ->
            if (!tab.isPrivate) _closedTabs.add(tab)
            cleanupClosedTabState(tab.id)
        }
        _tabs.value = current.filterNot { tab -> toClose.any { it.id == tab.id } }
        _activeTabId.value = keepTabId
        saveCurrentTabsToPreferences()
    }

    fun removeTab(tabId: String) {
        val oldTabs = _tabs.value
        val tabToRemove = oldTabs.find { it.id == tabId }
        val wasPrivate = tabToRemove?.isPrivate == true
        if (tabToRemove != null && !wasPrivate) {
            _closedTabs.add(tabToRemove)
        }
        cleanupClosedTabState(tabId)

        if (oldTabs.size <= 1) {
            val newTab = BrowserTab(
                url = "",
                title = "New Tab",
                isPrivate = false
            )
            _tabs.update { listOf(newTab) }
            _activeTabId.update { newTab.id }
            
            if (newTab.url.isNotEmpty()) {
                _navigationActions.update { it + (newTab.id to NavigationAction.LoadUrl(newTab.url)) }
            }
            if (wasPrivate) {
                onAllPrivateTabsClosed()
            }
            saveCurrentTabsToPreferences()
            return
        }

        val updatedTabs = oldTabs.filter { it.id != tabId }
        _tabs.update { updatedTabs }

        if (_activeTabId.value == tabId) {
            _activeTabId.update { updatedTabs.last().id }
        }
        if (wasPrivate && updatedTabs.none { it.isPrivate }) {
            onAllPrivateTabsClosed()
        }
        saveCurrentTabsToPreferences()
    }

    fun reopenClosedTab() {
        if (_closedTabs.isNotEmpty()) {
            val tabToRestore = _closedTabs.removeAt(_closedTabs.lastIndex)
            val newTabId = java.util.UUID.randomUUID().toString()
            val restoredTab = tabToRestore.copy(
                id = newTabId,
                isLoading = tabToRestore.url.isNotBlank() && tabToRestore.url != "about:blank",
                loadError = null
            )
            _tabs.update { it + restoredTab }
            _activeTabId.update { newTabId }
            if (restoredTab.url.isNotBlank() && restoredTab.url != "about:blank") {
                _navigationActions.update { it + (newTabId to NavigationAction.LoadUrl(restoredTab.url)) }
            }
            saveCurrentTabsToPreferences()
        }
    }

    fun nextTab() {
        val currentTabs = _tabs.value
        if (currentTabs.size > 1) {
            val currentIndex = currentTabs.indexOfFirst { it.id == _activeTabId.value }
            if (currentIndex != -1) {
                val nextIndex = (currentIndex + 1) % currentTabs.size
                _activeTabId.update { currentTabs[nextIndex].id }
                saveCurrentTabsToPreferences()
            }
        }
    }

    fun prevTab() {
        val currentTabs = _tabs.value
        if (currentTabs.size > 1) {
            val currentIndex = currentTabs.indexOfFirst { it.id == _activeTabId.value }
            if (currentIndex != -1) {
                val prevIndex = if (currentIndex - 1 < 0) currentTabs.size - 1 else currentIndex - 1
                _activeTabId.update { currentTabs[prevIndex].id }
                saveCurrentTabsToPreferences()
            }
        }
    }

    fun selectTab(tabId: String) {
        if (_activeTabId.value != tabId) {
            _pendingPermissionRequest.value?.onDeny?.invoke()
            _pendingPermissionRequest.value = null
        }
        _tabs.update { currentTabs ->
            currentTabs.map {
                if (it.id == tabId && it.isSuspended) it.copy(isSuspended = false) else it
            }
        }
        _activeTabId.update { tabId }
        _showTabsDialog.update { false }
        saveCurrentTabsToPreferences()
    }

    fun updateTabUrl(tabId: String, url: String) {
        if (url.isNotBlank() && url != "about:blank") {
            pushTabHistoryUrl(tabId, url)
        }
        val existing = _tabs.value.find { it.id == tabId } ?: return
        if (existing.url == url) return
        if (!existing.isPrivate && url != "about:blank") {
            settings.lastOpenedUrl = url
        }
        _tabs.update { currentTabs ->
            currentTabs.map { tab ->
                if (tab.id == tabId) tab.copy(url = url) else tab
            }
        }
        saveCurrentTabsToPreferencesDebounced()
    }

    fun updateTabTitle(tabId: String, title: String) {
        val existing = _tabs.value.find { it.id == tabId } ?: return
        val newTitle = when {
            title.isNotBlank() && title != "about:blank" -> title
            existing.url.isNotBlank() && !existing.url.startsWith("about:") -> {
                try {
                    android.net.Uri.parse(existing.url).host ?: "Untitled"
                } catch (e: Exception) { "Untitled" }
            }
            else -> existing.title.ifBlank { "Untitled" }
        }
        if (existing.title == newTitle) return
        _tabs.update { currentTabs ->
            currentTabs.map { tab ->
                if (tab.id == tabId) tab.copy(title = newTitle) else tab
            }
        }
        saveCurrentTabsToPreferencesDebounced()
    }

    fun updateTabProgress(tabId: String, progress: Int) {
        val existing = _tabs.value.find { it.id == tabId } ?: return
        if (existing.progress == progress) return
        _tabs.update { currentTabs ->
            currentTabs.map {
                if (it.id == tabId) it.copy(progress = progress) else it
            }
        }
    }

    fun updateTabLoading(tabId: String, isLoading: Boolean) {
        val existing = _tabs.value.find { it.id == tabId } ?: return
        if (existing.isLoading == isLoading) return
        _tabs.update { currentTabs ->
            currentTabs.map {
                if (it.id == tabId) it.copy(isLoading = isLoading) else it
            }
        }
    }

    fun updateTabNavigation(tabId: String, canBack: Boolean, canForward: Boolean) {
        val existing = _tabs.value.find { it.id == tabId } ?: return
        if (existing.canGoBack == canBack && existing.canGoForward == canForward) return
        _tabs.update { currentTabs ->
            currentTabs.map {
                if (it.id == tabId) it.copy(canGoBack = canBack, canGoForward = canForward) else it
            }
        }
    }

    fun updateTabError(tabId: String, errorDescription: String?) {
        val existing = _tabs.value.find { it.id == tabId } ?: return
        if (existing.loadError == errorDescription) return
        _tabs.update { currentTabs ->
            currentTabs.map {
                if (it.id == tabId) it.copy(loadError = errorDescription) else it
            }
        }
    }

    fun handlePageLoadComplete(title: String, url: String, incognito: Boolean) {
        if (incognito) {
            val host = try { android.net.Uri.parse(url).host } catch (_: Exception) { null }
            if (!host.isNullOrBlank()) {
                recordPrivateHost(host)
            }
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                repository.addHistory(title, url)
            }
        }
    }

    fun handleBlankPageDetected(url: String, context: android.content.Context, isPrivate: Boolean = false) {
        if (isPrivate) return
        viewModelScope.launch(Dispatchers.Main) {
            val host = try {
                android.net.Uri.parse(url).host?.lowercase()?.removePrefix("www.") ?: ""
            } catch (_: Exception) {
                ""
            }
            if (host.isEmpty()) return@launch

            val disabledDomains = _adBlockDisabledDomains.value
            val isHostBlocked = disabledDomains.contains(host) || disabledDomains.any { host.endsWith(".$it") }
            if (isHostBlocked) return@launch

            // Never silently disable privacy/security shields from untrusted DOM signals; notify user to opt in manually.
            if (_adBlockMode.value == com.example.manager.AdBlockMode.AGGRESSIVE) {
                android.widget.Toast.makeText(
                    context,
                    "Halaman tampak kosong di mode Agresif. Jika perlu, nonaktifkan AdBlock situs ini secara manual melalui ikon Perisai.",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    fun toggleBookmark(title: String, url: String) {
        viewModelScope.launch(Dispatchers.IO) {
            if (repository.isBookmarked(url)) {
                repository.deleteBookmarkByUrl(url)
                Log.d(TAG, "Bookmark deleted securely")
            } else {
                repository.addBookmark(title, url)
                Log.d(TAG, "Bookmark added securely")
            }
        }
    }

    fun deleteHistoryItem(id: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteHistory(id)
        }
    }

    fun deleteBookmarkItem(id: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteBookmark(id)
        }
    }

    fun clearAllHistory() {
        _tabHistoryStacks.value = emptyMap()
        _closedTabs.clear()
        viewModelScope.launch(Dispatchers.IO) {
            repository.clearHistory()
        }
    }

    fun clearAllBookmarks() {
        viewModelScope.launch(Dispatchers.IO) {
            repository.clearBookmarks()
        }
    }

    fun setAdBlockMode(mode: com.example.manager.AdBlockMode) {
        settings.adBlockMode = mode
        _adBlockMode.value = mode
        _adBlockEnabled.value = (mode != com.example.manager.AdBlockMode.OFF)
    }

    fun toggleAdBlock() {
        val newMode = when (_adBlockMode.value) {
            com.example.manager.AdBlockMode.OFF -> com.example.manager.AdBlockMode.BALANCED
            com.example.manager.AdBlockMode.BALANCED -> com.example.manager.AdBlockMode.OFF
            com.example.manager.AdBlockMode.AGGRESSIVE -> com.example.manager.AdBlockMode.OFF
        }
        setAdBlockMode(newMode)
    }

    fun setAdBlockEnabled(enabled: Boolean) {
        val newMode = if (enabled) com.example.manager.AdBlockMode.BALANCED else com.example.manager.AdBlockMode.OFF
        setAdBlockMode(newMode)
    }

    fun setAggressiveAdBlockEnabled(enabled: Boolean) {
        val newMode = if (enabled) com.example.manager.AdBlockMode.AGGRESSIVE else com.example.manager.AdBlockMode.BALANCED
        setAdBlockMode(newMode)
    }

    fun setTrackerBlockEnabled(enabled: Boolean) {
        settings.isTrackerBlockEnabled = enabled
        _trackerBlockEnabled.value = enabled
    }

    fun setAdguardDnsLayerEnabled(enabled: Boolean) {
        settings.adguardDnsLayerEnabled = enabled
        _adguardDnsLayerEnabled.value = enabled
        com.yourbrowser.adblock.AdGuardDnsFilter.setEnabled(enabled)
    }

    fun setDohProvider(
        provider: com.yourbrowser.adblock.DohProvider,
        customUrl: String = _customDohUrl.value
    ): Boolean {
        val trimmedUrl = customUrl.trim()
        if (provider == com.yourbrowser.adblock.DohProvider.CUSTOM &&
            !com.yourbrowser.adblock.AdGuardDnsFilter.isValidCustomDohUrl(trimmedUrl, resolveDns = false)
        ) {
            return false
        }
        if (provider == com.yourbrowser.adblock.DohProvider.CUSTOM) {
            settings.customDohUrl = trimmedUrl
            _customDohUrl.value = trimmedUrl
        }
        settings.dohProvider = provider
        _dohProvider.value = provider
        com.yourbrowser.adblock.AdGuardDnsFilter.configureProvider(provider, trimmedUrl)
        return true
    }

    fun setPrivacyShieldMode(mode: com.example.manager.PrivacyShieldMode) {
        settings.privacyShieldMode = mode
        _privacyShieldMode.value = mode
    }

    fun setPreventWebRtcLeak(enabled: Boolean) {
        settings.preventWebRtcLeak = enabled
        _preventWebRtcLeak.value = enabled
    }

    fun setStrictWebRtcMode(enabled: Boolean) {
        settings.strictWebRtcMode = enabled
        _strictWebRtcMode.value = enabled
    }

    fun setClearCookiesOnExit(enabled: Boolean) {
        settings.clearCookiesOnExit = enabled
        _clearCookiesOnExit.value = enabled
    }

    fun incrementTrackerCookiesBlocked() {
        settings.incrementTrackerCookies()
        _trackerCookiesBlockedCount.value = settings.trackersCookiesBlockedCount
    }

    fun incrementFingerprintingBlocked() {
        settings.incrementFingerprinting()
        _fingerprintingBlockedCount.value = settings.fingerprintingBlockedCount
    }

    fun incrementThirdPartyCookiesBlocked() {
        settings.incrementThirdPartyCookies()
        _thirdPartyCookiesBlockedCount.value = settings.thirdPartyCookiesBlockedCount
    }

    fun flushPendingStatsNow() {
        settings.flushPendingCountersNow()
    }

    fun emergencyPrivacyReset() {
        val existingWebViews = synchronized(sharedWebViewPool) {
            val copy = sharedWebViewPool.values.toList()
            sharedWebViewPool.clear()
            copy
        }
        existingWebViews.forEach { it.safeDestroy() }

        com.example.manager.BackgroundMediaController.clearSession(
            context = getApplication(),
            onlyIfPrivate = false,
            matchingWebView = null
        )
        lockPasswordVault()
        _pendingPermissionRequest.value?.onDeny?.invoke()
        _pendingPermissionRequest.value = null

        val privTab = BrowserTab(url = "", title = "Private Tab", isPrivate = true)
        _tabs.update { listOf(privTab) }
        _activeTabId.update { privTab.id }
        _navigationActions.update { emptyMap() }
        _tabHistoryStacks.value = emptyMap()
        _tabSecurityThreats.value = emptyMap()
        _closedTabs.clear()
        settings.clearPersistedTabs()
        
        _intentToOpen.value = null
        
        _activePermissions.value = emptyMap()
        devToolsController.clearAll()
        com.example.manager.SecurityGuardEngine.clearTemporaryBypasses()
        com.example.manager.SecurityGuardEngine.purgeIncognitoWebViewProfile()
        clearBlockedLogs()

        viewModelScope.launch(Dispatchers.IO) {
            repository.clearHistory()
            downloadRepository.clearIncognito()
        }
        
        try {
            android.webkit.WebStorage.getInstance().deleteAllData()
            android.webkit.CookieManager.getInstance().removeAllCookies(null)
            android.webkit.CookieManager.getInstance().flush()
        } catch (e: Exception) {
            Log.w(TAG, "Cookie/WebStorage clear warning: ${e.message}")
        }
    }
    
    fun setOpenPopupsInNewTab(enabled: Boolean) {
        settings.openPopupsInNewTab = enabled
        _openPopupsInNewTab.value = enabled
    }

    fun setBlockSuspiciousRedirects(enabled: Boolean) {
        settings.blockSuspiciousRedirects = enabled
        _blockSuspiciousRedirects.value = enabled
    }

    fun setSearchEngine(name: String) {
        settings.selectedSearchEngine = name
        _selectedSearchEngine.value = name
    }

    fun setTheme(theme: AppTheme) {
        settings.appTheme = theme
        _appTheme.value = theme
    }

    fun setAccentPreset(preset: com.example.manager.AppAccentPreset) {
        settings.accentPreset = preset
        _accentPreset.value = preset
    }

    fun setDynamicColorEnabled(enabled: Boolean) {
        settings.dynamicColorEnabled = enabled
        _dynamicColorEnabled.value = enabled
    }

    fun setAppLanguage(language: com.example.manager.AppLanguage) {
        settings.appLanguage = language
        _appLanguage.value = language
        com.example.manager.AppLanguageManager.applyLocale(getApplication(), language)
    }

    fun setForceWebPageDarkMode(enabled: Boolean) {
        settings.forceWebPageDarkMode = enabled
        _forceWebPageDarkMode.value = enabled
    }

    fun setDolbyAtmosEnabled(enabled: Boolean): com.example.manager.DolbyActivationDecision {
        if (!enabled) {
            settings.dolbyAtmosEnabled = false
            _dolbyAtmosEnabled.value = false
            com.example.manager.DolbyMediaEngine.applyNativeDolbyAtmosState(
                context = getApplication(),
                enabled = false,
                profile = _dolbyAtmosProfile.value
            )
            val decision = com.example.manager.DolbyActivationDecision(
                allowed = true,
                reason = "Dolby Atmos dimatikan."
            )
            _lastDolbyActivationMessage.value = decision.reason
            return decision
        }

        val currentCapabilities = _dolbyDeviceCapabilities.value.assessment
        val decision = com.example.manager.evaluateDolbyActivation(
            feature = com.example.manager.DolbyFeature.ATMOS,
            capabilities = currentCapabilities
        )
        if (!decision.allowed) {
            settings.dolbyAtmosEnabled = false
            _dolbyAtmosEnabled.value = false
            _lastDolbyActivationMessage.value = decision.reason
            return decision
        }

        settings.dolbyAtmosEnabled = true
        _dolbyAtmosEnabled.value = true
        com.example.manager.DolbyMediaEngine.applyNativeDolbyAtmosState(
            context = getApplication(),
            enabled = true,
            profile = _dolbyAtmosProfile.value
        )
        _lastDolbyActivationMessage.value = decision.reason
        return decision
    }

    fun setDolbyAtmosProfile(profile: com.example.manager.DolbyAtmosProfile) {
        settings.dolbyAtmosProfile = profile
        _dolbyAtmosProfile.value = profile
        if (_dolbyAtmosEnabled.value && _dolbyDeviceCapabilities.value.canEnableAtmos) {
            com.example.manager.DolbyMediaEngine.applyNativeDolbyAtmosState(
                context = getApplication(),
                enabled = true,
                profile = profile
            )
        }
    }

    fun setDolbyVisionEnabled(enabled: Boolean): com.example.manager.DolbyActivationDecision {
        if (!enabled) {
            settings.dolbyVisionEnabled = false
            _dolbyVisionEnabled.value = false
            val decision = com.example.manager.DolbyActivationDecision(
                allowed = true,
                reason = "Dolby Vision dimatikan."
            )
            _lastDolbyActivationMessage.value = decision.reason
            return decision
        }

        val currentCapabilities = _dolbyDeviceCapabilities.value.assessment
        val decision = com.example.manager.evaluateDolbyActivation(
            feature = com.example.manager.DolbyFeature.VISION,
            capabilities = currentCapabilities
        )
        if (!decision.allowed) {
            settings.dolbyVisionEnabled = false
            _dolbyVisionEnabled.value = false
            _lastDolbyActivationMessage.value = decision.reason
            return decision
        }

        settings.dolbyVisionEnabled = true
        _dolbyVisionEnabled.value = true
        _lastDolbyActivationMessage.value = decision.reason
        return decision
    }

    fun setDolbyVisionMode(mode: com.example.manager.DolbyVisionMode) {
        settings.dolbyVisionMode = mode
        _dolbyVisionMode.value = mode
    }

    fun onDolbyCapabilitiesChanged(updated: com.example.manager.DolbyDeviceCapabilities) {
        _dolbyDeviceCapabilities.value = updated
        if (_dolbyAtmosEnabled.value && !updated.canEnableAtmos) {
            settings.dolbyAtmosEnabled = false
            _dolbyAtmosEnabled.value = false
            com.example.manager.DolbyMediaEngine.applyNativeDolbyAtmosState(
                context = getApplication(),
                enabled = false,
                profile = _dolbyAtmosProfile.value
            )
            _lastDolbyActivationMessage.value = updated.atmosDisabledReason
        }
        if (_dolbyVisionEnabled.value && !updated.canEnableDolbyVision) {
            settings.dolbyVisionEnabled = false
            _dolbyVisionEnabled.value = false
            _lastDolbyActivationMessage.value = updated.visionDisabledReason
        }
    }

    fun refreshDolbyDeviceCapabilities() {
        val updated = com.example.manager.DolbyMediaEngine.detectDeviceCapabilities(
            context = getApplication(),
            forceRefresh = true
        )
        onDolbyCapabilitiesChanged(updated)
    }

    fun addQuickLink(title: String, rawUrl: String): Boolean {
        val normUrl = com.example.manager.QuickLinkStore.normalizeUrl(rawUrl) ?: return false
        val cleanTitle = title.trim().ifBlank {
            try { android.net.Uri.parse(normUrl).host?.removePrefix("www.") ?: normUrl } catch (_: Exception) { normUrl }
        }
        val current = _quickLinks.value
        val nextPos = (current.maxOfOrNull { it.position } ?: -1) + 1
        val newItem = com.example.manager.QuickLink(
            id = java.util.UUID.randomUUID().toString(),
            title = cleanTitle,
            url = normUrl,
            enabled = true,
            position = nextPos
        )
        val updated = current + newItem
        com.example.manager.QuickLinkStore.save(getApplication<Application>(), updated)
        _quickLinks.value = com.example.manager.QuickLinkStore.load(getApplication<Application>())
        return true
    }

    fun updateQuickLink(id: String, title: String, rawUrl: String, enabled: Boolean): Boolean {
        val normUrl = com.example.manager.QuickLinkStore.normalizeUrl(rawUrl) ?: return false
        val cleanTitle = title.trim().ifBlank {
            try { android.net.Uri.parse(normUrl).host?.removePrefix("www.") ?: normUrl } catch (_: Exception) { normUrl }
        }
        val updated = _quickLinks.value.map { item ->
            if (item.id == id) item.copy(title = cleanTitle, url = normUrl, enabled = enabled) else item
        }
        com.example.manager.QuickLinkStore.save(getApplication<Application>(), updated)
        _quickLinks.value = com.example.manager.QuickLinkStore.load(getApplication<Application>())
        return true
    }

    fun deleteQuickLink(id: String) {
        val updated = _quickLinks.value.filterNot { it.id == id }
        com.example.manager.QuickLinkStore.save(getApplication<Application>(), updated)
        _quickLinks.value = com.example.manager.QuickLinkStore.load(getApplication<Application>())
    }

    fun resetQuickLinksToDefaults() {
        _quickLinks.value = com.example.manager.QuickLinkStore.resetToDefaults(getApplication<Application>())
    }

    fun setDisplayMode(mode: DisplayMode) {
        settings.displayMode = mode
        _displayMode.value = mode
    }

    fun setInspectToolsEnabled(enabled: Boolean) {
        settings.isInspectToolsEnabled = enabled
        _inspectToolsEnabled.value = enabled
    }

    fun setBackgroundPlaybackEnabled(enabled: Boolean) {
        settings.isBackgroundPlaybackEnabled = enabled
        _backgroundPlaybackEnabled.value = enabled
    }

    fun setAllowScreenRecording(enabled: Boolean) {
        settings.allowScreenRecording = enabled
        _allowScreenRecording.value = enabled
    }

    fun setStreamingBoostEnabled(enabled: Boolean) {
        settings.isStreamingBoostEnabled = enabled
        _streamingBoostEnabled.value = enabled
    }
    
    fun setDownloadAcceleration(mode: String) {
        val normalized = com.example.manager.DownloadHelper.resolveParallelConnections(mode).toString()
        settings.downloadAcceleration = normalized
        _downloadAcceleration.value = normalized
    }
    
    fun setDataSaverEnabled(enabled: Boolean) {
        settings.isDataSaverEnabled = enabled
        _dataSaverEnabled.value = enabled
    }

    fun resetToDefaults() {
        setAdBlockMode(com.example.manager.AdBlockMode.BALANCED)
        setTrackerBlockEnabled(true)
        setBlockSuspiciousRedirects(true)
        setOpenPopupsInNewTab(true)
        setAdguardDnsLayerEnabled(true)
        setDohProvider(com.yourbrowser.adblock.DohProvider.ADGUARD_DEFAULT, "")
        setPrivacyShieldMode(com.example.manager.PrivacyShieldMode.STANDARD)
        setPreventWebRtcLeak(true)
        setStrictWebRtcMode(false)
        setHttpsOnlyMode(true)
        setPhishingProtectionEnabled(true)
        setBlockCameraMicStrict(false)
        setBlockClipboardHijack(true)
        setBlockHiddenPopups(true)
        setAllowScreenRecording(false)
        setStrictQuantumTlsEnabled(false)
        setPqScriptSigningEnforced(true)
        setVaultBiometricLockEnabled(true)
        setClearCookiesOnExit(false)
        setBackgroundPlaybackEnabled(true)
        setStreamingBoostEnabled(false)
        setDataSaverEnabled(false)
        setDownloadAcceleration("4")
        setInspectToolsEnabled(false)
        setForceWebPageDarkMode(false)
        setSearchEngine("Google")
        setTheme(AppTheme.SYSTEM)
        setAccentPreset(com.example.manager.AppAccentPreset.COBALT)
        setDynamicColorEnabled(false)
        setAppLanguage(com.example.manager.AppLanguage.INDONESIAN)
        settings.clearAdBlockExceptions()
        _adBlockDisabledDomains.value = emptySet()
        val isTablet = getApplication<Application>().resources.configuration.smallestScreenWidthDp >= 600
        setDisplayMode(if (isTablet) DisplayMode.DESKTOP else DisplayMode.MOBILE)
    }

    fun clearBrowserCacheOnly(context: Context) {
        try {
            val tempWebView = android.webkit.WebView(context)
            tempWebView.clearCache(true)
            tempWebView.destroy()
            Log.d(TAG, "Browser HTTP/disk cache cleared without touching cookies or tabs.")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear browser cache", e)
        }
    }

    fun clearCacheAndCookies(context: Context, closeTabs: Boolean = true) {
        try {
            val tempWebView = android.webkit.WebView(context)
            tempWebView.clearCache(true)
            tempWebView.destroy()
            android.webkit.WebStorage.getInstance().deleteAllData()
            val cookieManager = android.webkit.CookieManager.getInstance()
            cookieManager.removeAllCookies(null)
            cookieManager.flush()
            com.example.manager.SecurityGuardEngine.purgeIncognitoWebViewProfile()

            if (closeTabs) {
                val existingWebViews = synchronized(sharedWebViewPool) {
                    val copy = sharedWebViewPool.values.toList()
                    sharedWebViewPool.clear()
                    copy
                }
                existingWebViews.forEach { it.safeDestroy() }
                com.example.manager.BackgroundMediaController.clearSession(
                    context = getApplication(),
                    onlyIfPrivate = false,
                    matchingWebView = null
                )
                _pendingPermissionRequest.value?.onDeny?.invoke()
                _pendingPermissionRequest.value = null
                _activePermissions.value = emptyMap()
                _tabHistoryStacks.value = emptyMap()
                _tabSecurityThreats.value = emptyMap()
                _navigationActions.value = emptyMap()
                devToolsController.clearAll()
                com.example.manager.SecurityGuardEngine.clearTemporaryBypasses()
                settings.clearPersistedTabs()
                val defaultTab = BrowserTab(url = "", title = "New Tab", isPrivate = false)
                _tabs.update { listOf(defaultTab) }
                _activeTabId.update { defaultTab.id }
                _showTabsDialog.update { false }
            }

            Log.d(TAG, "Cache, cookies & site storage cleared successfully (closeTabs=$closeTabs).")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to clear cache & cookies", e)
        }
    }

    fun setSettingsVisible(visible: Boolean) { _showSettings.value = visible }
    fun setHistoryVisible(visible: Boolean) { _showHistory.value = visible }
    fun setBookmarksVisible(visible: Boolean) { _showBookmarks.value = visible }
    fun setTabsDialogVisible(visible: Boolean) { _showTabsDialog.value = visible }

    private val _screenOrientationMode = MutableStateFlow(
        com.example.manager.CustomJsToolbarManager.getScreenOrientationMode(application)
    )
    val screenOrientationMode = _screenOrientationMode.asStateFlow()

    private val _deviceTiltState = MutableStateFlow(com.example.manager.DeviceTiltState())
    val deviceTiltState = _deviceTiltState.asStateFlow()

    private val _smartTiltDismissedQuadrant = MutableStateFlow<com.example.manager.PhysicalTiltQuadrant?>(null)
    val smartTiltDismissedQuadrant = _smartTiltDismissedQuadrant.asStateFlow()

    private val _desktopZoomScale = MutableStateFlow(
        com.example.manager.CustomJsToolbarManager.getDesktopZoomScale(application)
    )
    val desktopZoomScale = _desktopZoomScale.asStateFlow()

    fun setDesktopZoomScale(scale: Int) {
        val clamped = scale.coerceIn(50, 200)
        com.example.manager.CustomJsToolbarManager.setDesktopZoomScale(getApplication(), clamped)
        _desktopZoomScale.value = clamped
    }

    fun adjustDesktopZoomScale(delta: Int): Int {
        val next = (_desktopZoomScale.value + delta).coerceIn(50, 200)
        setDesktopZoomScale(next)
        return next
    }

    fun updateDeviceTilt(angleDegrees: Int, sensorAvailable: Boolean) {
        val current = _deviceTiltState.value
        if (!sensorAvailable || angleDegrees < 0) {
            if (current.isSensorActive != sensorAvailable || current.angleDegrees != -1) {
                _deviceTiltState.value = current.copy(angleDegrees = -1, isSensorActive = sensorAvailable)
            }
            return
        }
        val nextQuadrant = com.example.manager.CustomJsToolbarManager.computeTiltQuadrantWithHysteresis(
            angleDegrees = angleDegrees,
            currentQuadrant = current.quadrant
        )
        // Reset dismissed tilt suggestion when physical quadrant changes back
        if (nextQuadrant != current.quadrant && _smartTiltDismissedQuadrant.value != null && _smartTiltDismissedQuadrant.value != nextQuadrant) {
            _smartTiltDismissedQuadrant.value = null
        }
        if (nextQuadrant != current.quadrant || kotlin.math.abs(angleDegrees - current.angleDegrees) >= 3 || !current.isSensorActive) {
            _deviceTiltState.value = com.example.manager.DeviceTiltState(
                angleDegrees = angleDegrees,
                quadrant = nextQuadrant,
                isSensorActive = true
            )
        }
    }

    fun dismissSmartTiltSuggestion() {
        _smartTiltDismissedQuadrant.value = _deviceTiltState.value.quadrant
    }

    fun setScreenOrientationMode(mode: com.example.manager.ScreenOrientationMode) {
        com.example.manager.CustomJsToolbarManager.setScreenOrientationMode(getApplication(), mode)
        _screenOrientationMode.value = mode
        _smartTiltDismissedQuadrant.value = null
    }

    fun cycleScreenOrientationMode(): com.example.manager.ScreenOrientationMode {
        val next = when (_screenOrientationMode.value) {
            com.example.manager.ScreenOrientationMode.AUTO_SENSOR -> com.example.manager.ScreenOrientationMode.LANDSCAPE
            com.example.manager.ScreenOrientationMode.LANDSCAPE -> com.example.manager.ScreenOrientationMode.PORTRAIT
            com.example.manager.ScreenOrientationMode.PORTRAIT -> com.example.manager.ScreenOrientationMode.AUTO_SENSOR
        }
        setScreenOrientationMode(next)
        return next
    }

    private val _shortcutBarVisible = MutableStateFlow(
        com.example.manager.CustomJsToolbarManager.getShortcutBarVisible(application)
    )
    val shortcutBarVisible = _shortcutBarVisible.asStateFlow()

    fun setShortcutBarVisible(visible: Boolean) {
        com.example.manager.CustomJsToolbarManager.setShortcutBarVisible(getApplication(), visible)
        _shortcutBarVisible.value = visible
    }

    private val _shortcutBarPosition = MutableStateFlow(
        com.example.manager.CustomJsToolbarManager.getShortcutBarPosition(application)
    )
    val shortcutBarPosition = _shortcutBarPosition.asStateFlow()

    fun setShortcutBarPosition(position: com.example.manager.ShortcutBarPosition) {
        com.example.manager.CustomJsToolbarManager.setShortcutBarPosition(getApplication(), position)
        _shortcutBarPosition.value = position
    }

    fun toggleShortcutBarPosition(): com.example.manager.ShortcutBarPosition {
        val next = if (_shortcutBarPosition.value == com.example.manager.ShortcutBarPosition.TOP) {
            com.example.manager.ShortcutBarPosition.BOTTOM
        } else {
            com.example.manager.ShortcutBarPosition.TOP
        }
        setShortcutBarPosition(next)
        return next
    }

    private val _enabledBuiltInShortcuts = MutableStateFlow(
        com.example.manager.CustomJsToolbarManager.getEnabledBuiltInShortcuts(application)
    )
    val enabledBuiltInShortcuts = _enabledBuiltInShortcuts.asStateFlow()

    fun toggleBuiltInShortcut(shortcutId: String) {
        val current = _enabledBuiltInShortcuts.value.toMutableSet()
        if (current.contains(shortcutId)) {
            current.remove(shortcutId)
        } else {
            current.add(shortcutId)
        }
        com.example.manager.CustomJsToolbarManager.setEnabledBuiltInShortcuts(getApplication(), current)
        _enabledBuiltInShortcuts.value = current
    }

    private val _customJsScripts = MutableStateFlow(
        com.example.manager.CustomJsToolbarManager.TEMPLATE_GALLERY
    )
    val customJsScripts = _customJsScripts.asStateFlow()

    private val _showCustomJsStudio = MutableStateFlow(false)
    val showCustomJsStudio = _showCustomJsStudio.asStateFlow()

    fun setCustomJsStudioVisible(visible: Boolean) {
        _showCustomJsStudio.value = visible
    }

    fun saveCustomJsScript(script: com.example.manager.CustomToolbarScript) {
        val current = _customJsScripts.value.toMutableList()
        val existingIdx = current.indexOfFirst { it.id == script.id }
        if (existingIdx >= 0) {
            current[existingIdx] = script
        } else {
            current.add(0, script)
        }
        com.example.manager.CustomJsToolbarManager.saveScripts(getApplication(), current)
        _customJsScripts.value = current
    }

    fun deleteCustomJsScript(scriptId: String) {
        val updated = _customJsScripts.value.filterNot { it.id == scriptId }
        com.example.manager.CustomJsToolbarManager.saveScripts(getApplication(), updated)
        _customJsScripts.value = updated
    }

    fun toggleCustomJsScriptEnabled(scriptId: String) {
        val updated = _customJsScripts.value.map {
            if (it.id == scriptId) it.copy(isEnabled = !it.isEnabled) else it
        }
        com.example.manager.CustomJsToolbarManager.saveScripts(getApplication(), updated)
        _customJsScripts.value = updated
    }

    fun restoreDefaultJsTemplates() {
        val current = _customJsScripts.value.toMutableList()
        val existingIds = current.map { it.id }.toSet()
        com.example.manager.CustomJsToolbarManager.TEMPLATE_GALLERY.forEach { tpl ->
            if (tpl.id !in existingIds) {
                current.add(tpl.copy(isEnabled = true))
            }
        }
        com.example.manager.CustomJsToolbarManager.saveScripts(getApplication(), current)
        _customJsScripts.value = current
    }

    fun exportCustomJsScriptsToJson(): String {
        return com.example.manager.CustomJsToolbarManager.serializeScriptsToJson(_customJsScripts.value)
    }

    fun importCustomJsScriptsFromJson(jsonStr: String, mergeWithExisting: Boolean = true): Int {
        val imported = com.example.manager.CustomJsToolbarManager.parseImportedScriptsFromJson(jsonStr)
        if (imported.isEmpty()) return 0
        val builtInIds = com.example.manager.CustomJsToolbarManager.TEMPLATE_GALLERY.map { it.id }.toSet()
        val updated = if (mergeWithExisting) {
            val map = _customJsScripts.value.associateBy { it.id }.toMutableMap()
            imported.forEach { script ->
                if (script.id !in builtInIds) {
                    map[script.id] = script
                }
            }
            map.values.toList()
        } else {
            val preservedBuiltIns = _customJsScripts.value.filter { it.id in builtInIds }
            preservedBuiltIns + imported.filter { it.id !in builtInIds }
        }
        com.example.manager.CustomJsToolbarManager.saveScripts(getApplication(), updated)
        _customJsScripts.value = updated
        return imported.size
    }

    private val _httpsOnlyMode = MutableStateFlow(
        com.example.manager.SecurityGuardEngine.isHttpsOnlyEnabled(application)
    )
    val httpsOnlyMode = _httpsOnlyMode.asStateFlow()

    fun setHttpsOnlyMode(enabled: Boolean) {
        com.example.manager.SecurityGuardEngine.setHttpsOnlyEnabled(getApplication(), enabled)
        _httpsOnlyMode.value = enabled
        if (enabled) {
            val upgrades = mutableMapOf<String, String>()
            _tabs.value.forEach { tab ->
                if (tab.url.startsWith("http://", ignoreCase = true)) {
                    val host = com.example.manager.SecurityGuardEngine.extractHost(tab.url)
                    val isTrusted = com.example.manager.SecurityGuardEngine.isHostUserTrusted(getApplication(), host)
                    if (!isTrusted) {
                        val upgraded = com.example.manager.SecurityGuardEngine.upgradeUrlIfHttpsOnly(tab.url, true)
                        if (upgraded != tab.url) {
                            upgrades[tab.id] = upgraded
                        }
                    }
                }
            }
            if (upgrades.isNotEmpty()) {
                _tabs.update { current ->
                    current.map { tab ->
                        val nextUrl = upgrades[tab.id]
                        if (nextUrl != null) tab.copy(url = nextUrl, isLoading = true) else tab
                    }
                }
                _navigationActions.update { current ->
                    val next = current.toMutableMap()
                    upgrades.forEach { (tabId, nextUrl) ->
                        next[tabId] = NavigationAction.LoadUrl(nextUrl)
                    }
                    next
                }
            }
        } else {
            _tabSecurityThreats.update { current ->
                current.filterValues { it.severity != com.example.manager.ThreatSeverity.HTTP_INSECURE }
            }
        }
    }

    private val _phishingProtectionEnabled = MutableStateFlow(
        com.example.manager.SecurityGuardEngine.isPhishingProtectionEnabled(application)
    )
    val phishingProtectionEnabled = _phishingProtectionEnabled.asStateFlow()

    fun setPhishingProtectionEnabled(enabled: Boolean) {
        com.example.manager.SecurityGuardEngine.setPhishingProtectionEnabled(getApplication(), enabled)
        _phishingProtectionEnabled.value = enabled
        if (enabled) {
            val detectedThreats = mutableMapOf<String, com.example.manager.SecurityThreatAssessment>()
            _tabs.value.forEach { tab ->
                if (tab.url.startsWith("http://", ignoreCase = true) || tab.url.startsWith("https://", ignoreCase = true)) {
                    val host = com.example.manager.SecurityGuardEngine.extractHost(tab.url)
                    val isTrusted = com.example.manager.SecurityGuardEngine.isHostUserTrusted(getApplication(), host)
                    val assessment = com.example.manager.SecurityGuardEngine.inspectUrlThreat(
                        url = tab.url,
                        httpsOnlyEnabled = _httpsOnlyMode.value,
                        phishingProtectionEnabled = true,
                        isUserTrustedHost = isTrusted
                    )
                    if (assessment.severity == com.example.manager.ThreatSeverity.SUSPICIOUS_PHISHING ||
                        assessment.severity == com.example.manager.ThreatSeverity.MALWARE_OR_SCAM
                    ) {
                        detectedThreats[tab.id] = assessment
                    }
                }
            }
            if (detectedThreats.isNotEmpty()) {
                _tabSecurityThreats.update { it + detectedThreats }
                _tabs.update { current ->
                    current.map { tab ->
                        if (detectedThreats.containsKey(tab.id)) tab.copy(isLoading = false) else tab
                    }
                }
                _navigationActions.update { current ->
                    val next = current.toMutableMap()
                    detectedThreats.keys.forEach { tabId ->
                        next[tabId] = NavigationAction.StopLoading()
                    }
                    next
                }
            }
        } else {
            _tabSecurityThreats.update { current ->
                current.filterValues {
                    it.severity != com.example.manager.ThreatSeverity.SUSPICIOUS_PHISHING &&
                        it.severity != com.example.manager.ThreatSeverity.MALWARE_OR_SCAM
                }
            }
        }
    }

    private val _blockCameraMicStrict = MutableStateFlow(
        com.example.manager.SecurityGuardEngine.isBlockCameraMicStrict(application)
    )
    val blockCameraMicStrict = _blockCameraMicStrict.asStateFlow()

    fun setBlockCameraMicStrict(enabled: Boolean) {
        com.example.manager.SecurityGuardEngine.setBlockCameraMicStrict(getApplication(), enabled)
        _blockCameraMicStrict.value = enabled
        if (enabled) {
            _activePermissions.update { current ->
                val updated = mutableMapOf<String, Set<SitePermissionType>>()
                current.forEach { (tabId, perms) ->
                    val remaining = perms - SitePermissionType.CAMERA - SitePermissionType.MICROPHONE
                    if (remaining.isNotEmpty()) {
                        updated[tabId] = remaining
                    }
                }
                updated
            }
            val pending = _pendingPermissionRequest.value
            if (pending != null && pending.types.any {
                    it == SitePermissionType.CAMERA || it == SitePermissionType.MICROPHONE
                }
            ) {
                pending.onDeny.invoke()
                _pendingPermissionRequest.value = null
            }
        }
    }

    private val _blockClipboardHijack = MutableStateFlow(
        com.example.manager.SecurityGuardEngine.isBlockClipboardHijack(application)
    )
    val blockClipboardHijack = _blockClipboardHijack.asStateFlow()

    fun setBlockClipboardHijack(enabled: Boolean) {
        com.example.manager.SecurityGuardEngine.setBlockClipboardHijack(getApplication(), enabled)
        _blockClipboardHijack.value = enabled
    }

    private val _blockHiddenPopups = MutableStateFlow(
        com.example.manager.SecurityGuardEngine.isBlockHiddenPopups(application)
    )
    val blockHiddenPopups = _blockHiddenPopups.asStateFlow()

    // --- Post-Quantum Cryptography & Quantum-Resistant Security State ---

    val quantumPosture: StateFlow<com.example.crypto.QuantumKeyVault.QuantumSecurityPosture> =
        com.example.crypto.QuantumKeyVault.postureFlow

    private val _strictQuantumTlsEnabled = MutableStateFlow(settings.strictQuantumTlsEnabled)
    val strictQuantumTlsEnabled: StateFlow<Boolean> = _strictQuantumTlsEnabled.asStateFlow()

    private val _pqScriptSigningEnforced = MutableStateFlow(settings.pqScriptSigningEnforced)
    val pqScriptSigningEnforced: StateFlow<Boolean> = _pqScriptSigningEnforced.asStateFlow()

    private val _isQuantumActionRunning = MutableStateFlow(false)
    val isQuantumActionRunning: StateFlow<Boolean> = _isQuantumActionRunning.asStateFlow()

    fun setStrictQuantumTlsEnabled(enabled: Boolean) {
        settings.strictQuantumTlsEnabled = enabled
        _strictQuantumTlsEnabled.value = enabled
        com.example.crypto.QuantumTlsHardening.setStrictTls13Mode(enabled)
        viewModelScope.launch(Dispatchers.IO) {
            com.example.crypto.QuantumKeyVault.refreshPosture(getApplication())
        }
    }

    fun setPqScriptSigningEnforced(enabled: Boolean) {
        settings.pqScriptSigningEnforced = enabled
        _pqScriptSigningEnforced.value = enabled
        if (!enabled) {
            com.example.manager.SecurityLogger.logSecurityEvent(
                type = com.example.manager.SecurityLogger.EventType.VALIDATION_ERROR,
                component = "BrowserViewModel",
                message = "PQ script signing enforcement disabled by user",
                severity = "WARNING"
            )
        }
        val app = getApplication<Application>()
        _extensions.value = com.example.manager.BrowserExtensionManager.loadExtensions(app)
        _customJsScripts.value = com.example.manager.CustomJsToolbarManager.loadScripts(app)
    }

    fun refreshQuantumPosture() {
        viewModelScope.launch(Dispatchers.IO) {
            com.example.crypto.QuantumKeyVault.initializeAndRefreshPosture(getApplication())
        }
    }

    fun runQuantumSelfTest(
        onComplete: (com.example.crypto.PostQuantumCryptoEngine.CryptoSelfTestReport) -> Unit
    ) {
        if (_isQuantumActionRunning.value) return
        _isQuantumActionRunning.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val report = com.example.crypto.QuantumKeyVault.runSelfTest(getApplication())
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    onComplete(report)
                }
            } finally {
                _isQuantumActionRunning.value = false
            }
        }
    }

    fun rotateQuantumKeys(
        onComplete: (com.example.crypto.QuantumKeyVault.KeyRotationResult) -> Unit
    ) {
        if (_isQuantumActionRunning.value) return
        _isQuantumActionRunning.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = com.example.crypto.QuantumKeyVault.rotateKeys(getApplication())
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    onComplete(result)
                }
            } finally {
                _isQuantumActionRunning.value = false
            }
        }
    }

    fun setBlockHiddenPopups(enabled: Boolean) {
        com.example.manager.SecurityGuardEngine.setBlockHiddenPopups(getApplication(), enabled)
        _blockHiddenPopups.value = enabled
    }

    private val _isSavePasswordsEnabled = MutableStateFlow(settings.isSavePasswordsEnabled)
    val isSavePasswordsEnabled = _isSavePasswordsEnabled.asStateFlow()

    val savedPasswordsState: StateFlow<List<com.example.data.PasswordItem>> = repository.allPasswords
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _vaultBiometricLockEnabled = MutableStateFlow(settings.vaultBiometricLockEnabled)
    val vaultBiometricLockEnabled: StateFlow<Boolean> = _vaultBiometricLockEnabled.asStateFlow()

    private val _isPasswordVaultUnlocked = MutableStateFlow(false)
    val isPasswordVaultUnlocked: StateFlow<Boolean> = _isPasswordVaultUnlocked.asStateFlow()

    fun setVaultBiometricLockEnabled(enabled: Boolean) {
        settings.vaultBiometricLockEnabled = enabled
        _vaultBiometricLockEnabled.value = enabled
        if (enabled) {
            _isPasswordVaultUnlocked.value = false
        }
    }

    fun unlockPasswordVault() {
        _isPasswordVaultUnlocked.value = true
    }

    fun lockPasswordVault() {
        _isPasswordVaultUnlocked.value = false
    }

    fun savePasswordCredential(
        originInput: String,
        siteName: String,
        username: String,
        password: String,
        notes: String = "",
        existingId: String? = null,
        existingCreatedAt: Long? = null,
        onComplete: (Result<Unit>) -> Unit = {}
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = try {
                val encryptedItem = com.example.manager.PasswordVaultManager.createEncryptedItem(
                    context = getApplication(),
                    originInput = originInput,
                    siteName = siteName,
                    username = username,
                    password = password,
                    notes = notes,
                    existingId = existingId,
                    existingCreatedAt = existingCreatedAt
                )
                repository.upsertPassword(encryptedItem)
                Result.success(Unit)
            } catch (t: Throwable) {
                Result.failure(t)
            }
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                onComplete(result)
            }
        }
    }

    fun decryptPasswordCredential(
        item: com.example.data.PasswordItem,
        onComplete: (Result<com.example.manager.PasswordVaultManager.DecryptedPasswordEntry>) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = try {
                Result.success(com.example.manager.PasswordVaultManager.decryptItem(getApplication(), item))
            } catch (t: Throwable) {
                Result.failure(t)
            }
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                onComplete(result)
            }
        }
    }

    fun deletePasswordCredential(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deletePassword(id)
        }
    }

    fun clearAllSavedPasswords() {
        viewModelScope.launch(Dispatchers.IO) {
            repository.clearAllPasswords()
        }
    }

    // --- Post-Quantum Encrypted Backup (.alexvault AQP1) & Signed Audit Log Export ---

    fun exportEncryptedBackupToUri(
        uri: android.net.Uri,
        passphrase: CharArray,
        includePasswords: Boolean,
        onComplete: (Result<com.example.crypto.QuantumBackupManager.BackupPayload>) -> Unit
    ) {
        if (_isQuantumActionRunning.value) {
            com.example.crypto.PostQuantumCryptoEngine.wipeChars(passphrase)
            return
        }
        _isQuantumActionRunning.value = true
        viewModelScope.launch(Dispatchers.IO) {
            val result = try {
                val appCtx = getApplication<Application>()
                val payload = com.example.crypto.QuantumBackupManager.collectPayload(
                    context = appCtx,
                    bookmarks = bookmarksState.value,
                    quickLinks = _quickLinks.value,
                    adBlockWhitelist = _adBlockDisabledDomains.value,
                    encryptedPasswords = savedPasswordsState.value,
                    includePasswords = includePasswords
                )
                val sealed = com.example.crypto.QuantumBackupManager.sealBackup(
                    payload = payload,
                    passphrase = passphrase
                )
                com.example.crypto.QuantumBackupManager.writeBytesToUri(appCtx, uri, sealed)
                com.example.manager.SecurityLogger.logSecurityEvent(
                    type = com.example.manager.SecurityLogger.EventType.CRYPTO_SELF_TEST_PASSED,
                    component = "QuantumBackup",
                    message = "Exported AQP1 encrypted backup (bookmarks=${payload.bookmarks.size}, passwords=${payload.passwords.size})",
                    severity = "INFO"
                )
                com.example.crypto.QuantumKeyVault.refreshPosture(appCtx)
                Result.success(payload)
            } catch (t: Throwable) {
                com.example.crypto.PostQuantumCryptoEngine.wipeChars(passphrase)
                Result.failure(t)
            } finally {
                _isQuantumActionRunning.value = false
            }
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                onComplete(result)
            }
        }
    }

    fun importEncryptedBackupFromUri(
        uri: android.net.Uri,
        passphrase: CharArray,
        onComplete: (Result<com.example.crypto.QuantumBackupManager.RestoreSummary>) -> Unit
    ) {
        if (_isQuantumActionRunning.value) {
            com.example.crypto.PostQuantumCryptoEngine.wipeChars(passphrase)
            return
        }
        _isQuantumActionRunning.value = true
        viewModelScope.launch(Dispatchers.IO) {
            val result = try {
                val appCtx = getApplication<Application>()
                val rawBytes = com.example.crypto.QuantumBackupManager.readBoundedBytesFromUri(appCtx, uri)
                val payload = com.example.crypto.QuantumBackupManager.openBackup(
                    encryptedBytes = rawBytes,
                    passphrase = passphrase
                )

                // 1. Merge Bookmarks (skip duplicate URLs)
                var bookmarksAdded = 0
                val existingBookmarkUrls = bookmarksState.value.map { it.url }.toMutableSet()
                for (bm in payload.bookmarks) {
                    if (bm.url !in existingBookmarkUrls) {
                        repository.addBookmark(bm.title, bm.url)
                        existingBookmarkUrls.add(bm.url)
                        bookmarksAdded++
                    }
                }

                // 2. Merge Quick Links (deduplicate by URL)
                val currentLinks = com.example.manager.QuickLinkStore.load(appCtx).toMutableList()
                val existingLinkUrls = currentLinks.map { it.url.lowercase() }.toMutableSet()
                var quickLinksMerged = 0
                for (ql in payload.quickLinks) {
                    if (ql.url.lowercase() !in existingLinkUrls) {
                        currentLinks.add(ql.copy(position = currentLinks.size))
                        existingLinkUrls.add(ql.url.lowercase())
                        quickLinksMerged++
                    }
                }
                if (quickLinksMerged > 0) {
                    com.example.manager.QuickLinkStore.save(appCtx, currentLinks)
                    _quickLinks.value = com.example.manager.QuickLinkStore.load(appCtx)
                }

                // 3. Merge AdBlock Whitelist
                val existingWhitelist = settings.getAdBlockDisabledDomains()
                var whitelistAdded = 0
                for (domain in payload.adBlockWhitelist) {
                    if (domain !in existingWhitelist) {
                        settings.setAdBlockDisabledForDomain(domain, true)
                        whitelistAdded++
                    }
                }
                if (whitelistAdded > 0) {
                    _adBlockDisabledDomains.value = settings.getAdBlockDisabledDomains()
                }

                // 4. Re-encrypt & merge Passwords under this device's own PQ Vault DEK
                val existingCredKeys = savedPasswordsState.value
                    .map { "${it.origin}|${it.username.lowercase()}" }
                    .toMutableSet()
                var passwordsRestored = 0
                for (pw in payload.passwords) {
                    val key = "${pw.origin}|${pw.username.lowercase()}"
                    if (key !in existingCredKeys) {
                        val encItem = com.example.manager.PasswordVaultManager.createEncryptedItem(
                            context = appCtx,
                            originInput = pw.origin,
                            siteName = pw.siteName,
                            username = pw.username,
                            password = pw.password,
                            notes = pw.notes,
                            existingCreatedAt = pw.createdAt
                        )
                        repository.upsertPassword(encItem)
                        existingCredKeys.add(key)
                        passwordsRestored++
                    }
                }

                val summary = com.example.crypto.QuantumBackupManager.RestoreSummary(
                    bookmarksAdded = bookmarksAdded,
                    quickLinksMerged = quickLinksMerged,
                    whitelistAdded = whitelistAdded,
                    passwordsRestored = passwordsRestored
                )
                com.example.manager.SecurityLogger.logSecurityEvent(
                    type = com.example.manager.SecurityLogger.EventType.CRYPTO_SELF_TEST_PASSED,
                    component = "QuantumBackup",
                    message = "Restored AQP1 backup (bookmarks=$bookmarksAdded, quickLinks=$quickLinksMerged, whitelist=$whitelistAdded, passwords=$passwordsRestored)",
                    severity = "INFO"
                )
                com.example.crypto.QuantumKeyVault.refreshPosture(appCtx)
                Result.success(summary)
            } catch (t: Throwable) {
                com.example.crypto.PostQuantumCryptoEngine.wipeChars(passphrase)
                Result.failure(t)
            } finally {
                _isQuantumActionRunning.value = false
            }
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                onComplete(result)
            }
        }
    }

    fun exportSignedAuditReportToUri(
        uri: android.net.Uri,
        onComplete: (Result<Int>) -> Unit
    ) {
        if (_isQuantumActionRunning.value) return
        _isQuantumActionRunning.value = true
        viewModelScope.launch(Dispatchers.IO) {
            val result = try {
                val appCtx = getApplication<Application>()
                val reportText = com.example.manager.SecurityLogger.exportSignedAuditReport(appCtx)
                val count = com.example.manager.SecurityLogger.getAuditChainLength()
                com.example.crypto.QuantumBackupManager.writeBytesToUri(
                    appCtx,
                    uri,
                    reportText.toByteArray(Charsets.UTF_8)
                )
                com.example.crypto.QuantumKeyVault.refreshPosture(appCtx)
                Result.success(count)
            } catch (t: Throwable) {
                Result.failure(t)
            } finally {
                _isQuantumActionRunning.value = false
            }
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                onComplete(result)
            }
        }
    }

    fun setSavePasswordsEnabled(enabled: Boolean) {
        settings.isSavePasswordsEnabled = enabled
        _isSavePasswordsEnabled.value = enabled
    }

    private val _isAutofillEnabled = MutableStateFlow(settings.isAutofillEnabled)
    val isAutofillEnabled = _isAutofillEnabled.asStateFlow()

    fun setAutofillEnabled(enabled: Boolean) {
        settings.isAutofillEnabled = enabled
        _isAutofillEnabled.value = enabled
    }

    private val _tabSecurityThreats = MutableStateFlow<Map<String, com.example.manager.SecurityThreatAssessment>>(emptyMap())
    val tabSecurityThreats = _tabSecurityThreats.asStateFlow()

    fun reportTabSecurityThreat(tabId: String, threat: com.example.manager.SecurityThreatAssessment) {
        _tabSecurityThreats.value = _tabSecurityThreats.value + (tabId to threat)
    }

    fun clearTabSecurityThreat(tabId: String) {
        _tabSecurityThreats.value = _tabSecurityThreats.value - tabId
    }

    fun proceedDespiteSecurityThreat(tabId: String, threat: com.example.manager.SecurityThreatAssessment) {
        com.example.manager.SecurityGuardEngine.allowHostTemporarily(getApplication(), threat.host)
        _tabSecurityThreats.value = _tabSecurityThreats.value - tabId
        _tabs.value = _tabs.value.map {
            if (it.id == tabId) it.copy(url = threat.url, loadError = null, isLoading = true, progress = 15) else it
        }
        _navigationActions.value = _navigationActions.value.toMutableMap().apply {
            put(tabId, NavigationAction.LoadUrl(threat.url))
        }
    }

    private val _extensions = MutableStateFlow(
        com.example.manager.BrowserExtensionManager.BUILT_IN_EXTENSIONS
    )
    val extensions = _extensions.asStateFlow()

    private val _showExtensionsHub = MutableStateFlow(false)
    val showExtensionsHub = _showExtensionsHub.asStateFlow()

    private val _activePopupExtension = MutableStateFlow<com.example.manager.BrowserExtension?>(null)
    val activePopupExtension = _activePopupExtension.asStateFlow()

    val activeExtensionProxy = com.example.manager.ExtensionProxyManager.activeProxy

    fun setExtensionsHubVisible(visible: Boolean) {
        _showExtensionsHub.value = visible
    }

    fun openExtensionPopup(extension: com.example.manager.BrowserExtension) {
        _activePopupExtension.value = extension
    }

    fun closeExtensionPopup() {
        _activePopupExtension.value = null
    }

    private val _showPasswordVaultDialog = MutableStateFlow(false)
    val showPasswordVaultDialog = _showPasswordVaultDialog.asStateFlow()

    fun setPasswordVaultDialogVisible(visible: Boolean) {
        _showPasswordVaultDialog.value = visible
    }

    fun toggleExtensionEnabled(extensionId: String) {
        val target = _extensions.value.firstOrNull { it.id == extensionId } ?: return
        val nextEnabled = !target.isEnabled
        if (!nextEnabled) {
            com.example.manager.ExtensionProxyManager.clearProxyOverride(extensionId)
        }
        val updated = _extensions.value.map { ext ->
            when {
                ext.id == extensionId -> ext.copy(isEnabled = nextEnabled)
                nextEnabled && target.hasTheme && ext.hasTheme -> ext.copy(isEnabled = false)
                nextEnabled && target.hasNewTabOverride && ext.hasNewTabOverride -> ext.copy(isEnabled = false)
                else -> ext
            }
        }
        com.example.manager.BrowserExtensionManager.saveExtensions(getApplication(), updated)
        _extensions.value = updated
    }

    fun toggleExtensionPinned(extensionId: String) {
        val updated = _extensions.value.map {
            if (it.id == extensionId) it.copy(isPinnedToToolbar = !it.isPinnedToToolbar) else it
        }
        com.example.manager.BrowserExtensionManager.saveExtensions(getApplication(), updated)
        _extensions.value = updated
    }

    fun toggleExtensionAllowInPrivate(extensionId: String) {
        val updated = _extensions.value.map {
            if (it.id == extensionId) it.copy(allowInPrivate = !it.allowInPrivate) else it
        }
        com.example.manager.BrowserExtensionManager.saveExtensions(getApplication(), updated)
        _extensions.value = updated
    }

    fun saveOrUpdateExtension(extension: com.example.manager.BrowserExtension) {
        val current = _extensions.value.toMutableList()
        val idx = current.indexOfFirst { it.id == extension.id }
        if (idx >= 0) {
            current[idx] = extension
        } else {
            current.add(0, extension)
        }
        com.example.manager.BrowserExtensionManager.saveExtensions(getApplication(), current)
        _extensions.value = current
    }

    fun deleteExtension(extensionId: String) {
        val target = _extensions.value.firstOrNull { it.id == extensionId }
        com.example.manager.ExtensionProxyManager.clearProxyOverride(extensionId)
        com.example.manager.ExtensionProxyManager.clearExtensionStorage(
            getApplication(),
            target?.chromeStoreId?.ifBlank { extensionId } ?: extensionId
        )
        if (_activePopupExtension.value?.id == extensionId) {
            _activePopupExtension.value = null
        }
        val updated = _extensions.value.filterNot { it.id == extensionId }
        com.example.manager.BrowserExtensionManager.saveExtensions(getApplication(), updated)
        _extensions.value = updated
    }

    fun importExtensionsFromUri(uri: android.net.Uri, displayName: String, onResult: (Int) -> Unit) {
        viewModelScope.launch {
            val imported = com.example.manager.BrowserExtensionManager.importExtensionFromUri(
                getApplication(),
                uri,
                displayName
            ).map { com.example.manager.BrowserExtensionManager.enforceExternalImportSafety(it) }
            if (imported.isNotEmpty()) {
                val map = _extensions.value.associateBy { it.id }.toMutableMap()
                imported.forEach { ext ->
                    if (ext.id !in com.example.manager.BrowserExtensionManager.BUILT_IN_EXTENSION_IDS) {
                        map[ext.id] = ext
                    }
                }
                val updated = map.values.toList()
                com.example.manager.BrowserExtensionManager.saveExtensions(getApplication(), updated)
                _extensions.value = updated
            }
            onResult(imported.size)
        }
    }

    fun importExtensionsFromUrl(urlStr: String, onResult: (Result<Int>) -> Unit) {
        viewModelScope.launch {
            val res = com.example.manager.BrowserExtensionManager.importExtensionFromUrl(urlStr)
            res.onSuccess { rawList ->
                val list = rawList.map { com.example.manager.BrowserExtensionManager.enforceExternalImportSafety(it) }
                val map = _extensions.value.associateBy { it.id }.toMutableMap()
                list.forEach { ext ->
                    if (ext.id !in com.example.manager.BrowserExtensionManager.BUILT_IN_EXTENSION_IDS) {
                        map[ext.id] = ext
                    }
                }
                val updated = map.values.toList()
                com.example.manager.BrowserExtensionManager.saveExtensions(getApplication(), updated)
                _extensions.value = updated
                onResult(Result.success(list.size))
            }.onFailure { err ->
                onResult(Result.failure(err))
            }
        }
    }

    private val _installingChromeStoreExtId = MutableStateFlow<String?>(null)
    val installingChromeStoreExtId = _installingChromeStoreExtId.asStateFlow()

    fun installChromeWebStoreExtension(
        urlOrId: String,
        enableAfterInstall: Boolean = true,
        onResult: (Result<com.example.manager.BrowserExtension>) -> Unit
    ) {
        val normalizedStoreId = com.example.manager.ChromeWebStoreSupport.extractChromeExtensionId(urlOrId)
        if (normalizedStoreId != null && _installingChromeStoreExtId.value == normalizedStoreId) {
            return
        }
        _installingChromeStoreExtId.value = normalizedStoreId ?: urlOrId.trim()
        viewModelScope.launch {
            try {
                val res = com.example.manager.BrowserExtensionManager.importExtensionFromUrl(urlOrId)
                res.onSuccess { rawList ->
                    val safeExt = rawList
                        .map { com.example.manager.BrowserExtensionManager.enforceExternalImportSafety(it) }
                        .firstOrNull { it.id !in com.example.manager.BrowserExtensionManager.BUILT_IN_EXTENSION_IDS }
                    if (safeExt == null) {
                        onResult(Result.failure(IllegalArgumentException("Paket ekstensi Chrome Web Store tidak valid")))
                        return@onSuccess
                    }
                    // User explicitly triggered install from Chrome Web Store: activate & pin on toolbar immediately
                    // while still keeping allowInPrivate = false and full ML-DSA-87 signing on save.
                    val installed = if (enableAfterInstall) {
                        safeExt.copy(isEnabled = true, isPinnedToToolbar = true, allowInPrivate = false)
                    } else {
                        safeExt
                    }
                    val map = _extensions.value.associateBy { it.id }.toMutableMap()
                    if (installed.isEnabled && installed.hasTheme) {
                        map.entries.forEach { (k, v) ->
                            if (v.hasTheme && k != installed.id) map[k] = v.copy(isEnabled = false)
                        }
                    }
                    if (installed.isEnabled && installed.hasNewTabOverride) {
                        map.entries.forEach { (k, v) ->
                            if (v.hasNewTabOverride && k != installed.id) map[k] = v.copy(isEnabled = false)
                        }
                    }
                    map[installed.id] = installed
                    val updated = map.values.toList()
                    com.example.manager.BrowserExtensionManager.saveExtensions(getApplication(), updated)
                    _extensions.value = updated
                    onResult(Result.success(installed))
                }.onFailure { err ->
                    onResult(Result.failure(err))
                }
            } finally {
                _installingChromeStoreExtId.value = null
            }
        }
    }

    fun openChromeWebStore() {
        _showExtensionsHub.value = false
        if (_displayMode.value == DisplayMode.MOBILE) {
            setDisplayMode(DisplayMode.DESKTOP)
        }
        navigateTo(com.example.manager.ChromeWebStoreSupport.CHROME_WEB_STORE_HOME_URL)
    }

    fun importExtensionsFromRawText(rawText: String, fileName: String = "Custom_Extension.js"): Int {
        val imported = com.example.manager.BrowserExtensionManager.parseExtensionFromRawText(
            rawText = rawText,
            fileName = fileName,
            sourceType = com.example.manager.ExtensionSourceType.EXTERNAL_FILE,
            sourceUrl = ""
        ).map { com.example.manager.BrowserExtensionManager.enforceExternalImportSafety(it) }
        if (imported.isEmpty()) return 0
        val map = _extensions.value.associateBy { it.id }.toMutableMap()
        imported.forEach { ext ->
            if (ext.id !in com.example.manager.BrowserExtensionManager.BUILT_IN_EXTENSION_IDS) {
                map[ext.id] = ext
            }
        }
        val updated = map.values.toList()
        com.example.manager.BrowserExtensionManager.saveExtensions(getApplication(), updated)
        _extensions.value = updated
        return imported.size
    }

    fun exportExtensionsToJson(onlyCustom: Boolean = false): String {
        val list = if (onlyCustom) {
            _extensions.value.filter { it.sourceType != com.example.manager.ExtensionSourceType.BUILT_IN }
        } else {
            _extensions.value
        }
        return com.example.manager.BrowserExtensionManager.serializeExtensionsJson(list)
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            downloadRepository.clearIncognito()
            val app = getApplication<Application>()
            val verifiedScripts = com.example.manager.CustomJsToolbarManager.loadScripts(app)
            val verifiedExtensions = com.example.manager.BrowserExtensionManager.loadExtensions(app)
            _customJsScripts.value = verifiedScripts
            _extensions.value = verifiedExtensions
        }
    }

    override fun onCleared() {
        super.onCleared()
        _pendingPermissionRequest.value?.onDeny?.invoke()
        _pendingPermissionRequest.value = null
        exitVideoFullscreenCallback = null
        closeAllPrivateTabs()
        flushTabPersistenceNow()
        flushPendingStatsNow()
        val remaining = synchronized(sharedWebViewPool) {
            val copy = sharedWebViewPool.values.toList()
            sharedWebViewPool.clear()
            copy
        }
        remaining.forEach { it.safeDestroy() }
        com.example.manager.ExtensionProxyManager.clearProxyOverride()
        com.example.manager.DolbyMediaEngine.releaseNativeEffects()
    }

    companion object {
        @Volatile
        var sharedColdStartCompleted: Boolean = false

        val sharedWebViewPool: MutableMap<String, WebView> = java.util.Collections.synchronizedMap(
            object : java.util.LinkedHashMap<String, WebView>(16, 0.75f, true) {}
        )

        const val MAX_CONSOLE_MESSAGE_LENGTH = 2000
        const val MAX_CONSOLE_SOURCE_LENGTH = 256
        const val MAX_CONSOLE_ENTRIES_PER_TAB = 200
        const val MAX_CONSOLE_ENTRIES_PER_SECOND = 60
        const val MAX_ZAPPER_RULES_PER_HOST = 100
        private val ZAPPER_TAG_SANITIZE_REGEX = Regex("[^a-zA-Z0-9_-]")
        private val WHITESPACE_COLLAPSE_REGEX = Regex("\\s+")

        fun normalizeTabGroupName(raw: String?): String? {
            val cleaned = raw.orEmpty()
                .replace(WHITESPACE_COLLAPSE_REGEX, " ")
                .trim()
                .take(24)
            return cleaned.ifEmpty { null }
        }

        fun filterAndOrderTabs(
            tabs: List<BrowserTab>,
            isIncognito: Boolean,
            query: String = "",
            selectedGroup: String? = null,
            pinnedOnly: Boolean = false
        ): List<BrowserTab> {
            val q = query.trim().lowercase(java.util.Locale.US)
            val scoped = tabs.filter { tab ->
                if (tab.isPrivate != isIncognito) return@filter false
                if (pinnedOnly && !tab.isPinned) return@filter false
                if (!selectedGroup.isNullOrBlank() && tab.groupName != selectedGroup) return@filter false
                if (q.isNotEmpty()) {
                    val matchesTitle = tab.title.lowercase(java.util.Locale.US).contains(q)
                    val matchesUrl = tab.url.lowercase(java.util.Locale.US).contains(q)
                    val matchesGroup = tab.groupName?.lowercase(java.util.Locale.US)?.contains(q) == true
                    if (!matchesTitle && !matchesUrl && !matchesGroup) return@filter false
                }
                true
            }
            val pinned = scoped.filter { it.isPinned }
            val unpinned = scoped.filter { !it.isPinned }
            return pinned + unpinned
        }

        fun normalizeWhitelistDomainInput(raw: String): String {
            var cleaned = raw.trim().lowercase(java.util.Locale.US)
            if (cleaned.isEmpty()) return ""
            cleaned = cleaned.removePrefix("https://").removePrefix("http://")
            cleaned = cleaned.substringBefore('/').substringBefore('?').substringBefore('#')
            cleaned = cleaned.substringBefore(':').trimEnd('.').removePrefix("www.")
            if (cleaned.isEmpty() || cleaned.length > 253 || !cleaned.contains('.')) return ""
            if (cleaned.startsWith('.') || cleaned.startsWith('-') || cleaned.endsWith('-')) return ""
            if (!cleaned.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' }) return ""
            if (cleaned.contains("..")) return ""
            return cleaned
        }

        fun isValidZapperSelector(raw: String): Boolean {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.length > 160) return false
            if (trimmed.contains('{') || trimmed.contains('}') || trimmed.contains(';') ||
                trimmed.contains('<') || trimmed.contains('>') || trimmed.contains('@') ||
                trimmed.contains('\n') || trimmed.contains('\r') || trimmed.contains('\u0000')
            ) {
                return false
            }
            if (trimmed.count { it == '\'' } % 2 != 0 || trimmed.count { it == '"' } % 2 != 0) return false
            if (trimmed.count { it == '[' } != trimmed.count { it == ']' }) return false
            val lower = trimmed.lowercase()
            if (lower == "html" || lower == "body" || lower == ":root" || lower == "*" ||
                lower.contains("url(") || lower.contains("expression(") ||
                lower.contains("javascript:") || lower.contains("/*") || lower.contains("*/")
            ) {
                return false
            }
            return true
        }
    }
}
