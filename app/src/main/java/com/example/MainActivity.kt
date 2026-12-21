package com.example

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.zIndex
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import com.example.manager.AppTheme
import com.example.ui.components.safeDestroy
import com.example.ui.screens.BrowserScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SplashScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.BrowserViewModel

private const val TAG = "MainActivity"

enum class NavigationRoute {
    SPLASH, BROWSER, SETTINGS
}

class MainActivity : AppCompatActivity() {

    private lateinit var viewModel: BrowserViewModel
    private var mFilePathCallback: ValueCallback<Array<Uri>>? = null
    private var mCameraPhotoUri: Uri? = null

    private val mFilePickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (mFilePathCallback != null) {
            val rawResults: Array<Uri>? = if (result.resultCode == Activity.RESULT_OK) {
                val data = result.data
                if (data != null && (data.data != null || data.clipData != null)) {
                    val dataString = data.dataString
                    val clipData = data.clipData
                    if (clipData != null) {
                        Array(clipData.itemCount) { i -> clipData.getItemAt(i).uri }
                    } else if (dataString != null) {
                        arrayOf(Uri.parse(dataString))
                    } else {
                        data.data?.let { arrayOf(it) }
                    }
                } else {
                    mCameraPhotoUri?.let { arrayOf(it) }
                }
            } else {
                null
            }
            val safeResults = rawResults
                ?.filter { uri ->
                    com.example.manager.SecurityGuardEngine.isSafeFileChooserResultUri(
                        context = this,
                        uri = uri,
                        allowedCameraUri = mCameraPhotoUri
                    )
                }
                ?.takeIf { it.isNotEmpty() }
                ?.toTypedArray()
            mFilePathCallback?.onReceiveValue(safeResults)
            mFilePathCallback = null
            mCameraPhotoUri = null
        }
    }

    private fun createTempImageFileUri(): Uri? {
        return try {
            val baseDir = externalCacheDir ?: cacheDir
            // Must match path="camera" in res/xml/file_paths.xml.
            val relativeCameraDir = java.io.File(baseDir, "camera").apply {
                if (!exists()) mkdirs()
            }
            val imageFile = java.io.File.createTempFile(
                "captured_image_",
                ".jpg",
                relativeCameraDir
            )
            androidx.core.content.FileProvider.getUriForFile(
                this,
                "$packageName.fileprovider",
                imageFile
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create temp image file", e)
            null
        }
    }

    override fun attachBaseContext(newBase: Context) {
        val contextToAttach = try {
            val settingsManager = com.example.manager.SettingsManager(newBase)
            com.example.manager.AppLanguageManager.createLocalizedContext(newBase, settingsManager.appLanguage)
        } catch (_: Throwable) {
            newBase
        }
        super.attachBaseContext(contextToAttach)
    }

    private fun currentAllowScreenCapture(): Boolean {
        return if (::viewModel.isInitialized) {
            viewModel.allowScreenRecording.value
        } else {
            com.example.manager.SettingsManager(this).allowScreenRecording
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        com.example.manager.FrameMetricsTelemetrySync.syncDisplayFrameState(this)
        super.onCreate(savedInstanceState)
        val initialSettings = com.example.manager.SettingsManager(this)
        com.example.manager.ScreenCaptureGuard.applyToActivity(
            activity = this,
            allowCapture = initialSettings.allowScreenRecording
        )
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            ),
            navigationBarStyle = androidx.activity.SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT
            )
        )
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        com.example.manager.ScreenCaptureGuard.applyToActivity(
            activity = this,
            allowCapture = initialSettings.allowScreenRecording
        )

        com.example.manager.SecurityGuardEngine.initSafeBrowsingIfSupported(applicationContext)
        // Always purge any orphaned disk-backed incognito WebView profile on cold start before attaching WebViews.
        com.example.manager.SecurityGuardEngine.purgeIncognitoWebViewProfile()

        // Must be installed before any WebView loads content.
        com.example.manager.AdBlockServiceWorker.install()

        val initialDnsLayerEnabled = initialSettings.adguardDnsLayerEnabled
        val initialDohProvider = initialSettings.dohProvider
        val initialCustomDohUrl = initialSettings.customDohUrl
        val initialStrictQuantumTls = initialSettings.strictQuantumTlsEnabled
        com.example.crypto.QuantumTlsHardening.setStrictTls13Mode(initialStrictQuantumTls)
        lifecycleScope.launch(Dispatchers.IO) {
            com.example.manager.FaviconStore.init(applicationContext)
            if (!com.example.manager.FilterListManager.isLoaded()) {
                try {
                    com.example.manager.FilterListManager.loadRules(applicationContext)
                } catch (_: Exception) {}
            }
            com.yourbrowser.adblock.AdguardDnsClient.init(applicationContext)
            com.yourbrowser.adblock.AdGuardDnsFilter.configureProvider(initialDohProvider, initialCustomDohUrl)
            com.yourbrowser.adblock.AdGuardDnsFilter.setEnabled(initialDnsLayerEnabled)
            com.example.crypto.QuantumKeyVault.initializeAndRefreshPosture(applicationContext)
        }

        viewModel = ViewModelProvider(this)[BrowserViewModel::class.java]
        lifecycleScope.launch(Dispatchers.Main.immediate) {
            viewModel.allowScreenRecording.collect { allowCapture ->
                com.example.manager.ScreenCaptureGuard.applyToActivity(
                    activity = this@MainActivity,
                    allowCapture = allowCapture
                )
            }
        }
        com.example.manager.AppLanguageManager.applyLocale(this, viewModel.appLanguage.value)
        if (savedInstanceState == null) {
            handleIncomingBrowserIntent(intent)
        }

        // Tracks app swipe-away from Recents to manage tab persistence and media notifications.
        try {
            startService(android.content.Intent(this, com.example.manager.TabPersistenceService::class.java))
        } catch (e: SecurityException) {
            com.example.manager.SecurityLogger.logPermissionDenied("MainActivity", "TabPersistenceService")
        } catch (e: Exception) {
            com.example.manager.SecurityLogger.logServiceError("MainActivity", "TabPersistenceService", e)
        }

        setContent {
            val currentLanguage by viewModel.appLanguage.collectAsState()

            LaunchedEffect(currentLanguage) {
                com.example.manager.AppLanguageManager.applyLocale(this@MainActivity, currentLanguage)
            }

            val localizedConfig = remember(currentLanguage) {
                val locale = com.example.manager.AppLanguageManager.resolveEffectiveLocale(currentLanguage)
                android.content.res.Configuration(resources.configuration).apply {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                        setLocales(android.os.LocaleList(locale))
                    } else {
                        @Suppress("DEPRECATION")
                        setLocale(locale)
                    }
                }
            }

            val currentTheme by viewModel.appTheme.collectAsState()
            val currentAccentPreset by viewModel.accentPreset.collectAsState()
            val currentDynamicColor by viewModel.dynamicColorEnabled.collectAsState()
            val allowScreenRecording by viewModel.allowScreenRecording.collectAsState()
            val systemDark = isSystemInDarkTheme()

            LaunchedEffect(allowScreenRecording) {
                com.example.manager.ScreenCaptureGuard.applyToActivity(
                    activity = this@MainActivity,
                    allowCapture = allowScreenRecording
                )
            }

            val isDarkTheme = when (currentTheme) {
                AppTheme.SYSTEM -> systemDark
                AppTheme.LIGHT -> false
                AppTheme.DARK -> true
            }

            CompositionLocalProvider(
                androidx.compose.ui.platform.LocalConfiguration provides localizedConfig,
                androidx.activity.compose.LocalActivityResultRegistryOwner provides this@MainActivity,
                com.example.manager.LocalAllowScreenCapture provides allowScreenRecording
            ) {
                MyApplicationTheme(
                    darkTheme = isDarkTheme,
                    accentPreset = currentAccentPreset,
                    dynamicColor = currentDynamicColor
                ) {
                    Scaffold(modifier = Modifier.fillMaxSize()) { _ ->
                        // Keep BrowserScreen mounted behind Settings so pooled WebViews survive route switches.
                        var currentRoute by remember {
                            mutableStateOf(
                                if (!viewModel.isColdStartCompleted) NavigationRoute.SPLASH else NavigationRoute.BROWSER
                            )
                        }
                        val showSettingsRequested by viewModel.showSettings.collectAsState()
                        LaunchedEffect(showSettingsRequested) {
                            if (showSettingsRequested && currentRoute == NavigationRoute.BROWSER) {
                                currentRoute = NavigationRoute.SETTINGS
                            } else if (!showSettingsRequested && currentRoute == NavigationRoute.SETTINGS) {
                                currentRoute = NavigationRoute.BROWSER
                            }
                        }

                        when (currentRoute) {
                            NavigationRoute.SPLASH -> {
                                SplashScreen(
                                    onTimeout = {
                                        viewModel.isColdStartCompleted = true
                                        currentRoute = NavigationRoute.BROWSER
                                    }
                                )
                            }
                            NavigationRoute.BROWSER, NavigationRoute.SETTINGS -> {
                                val isSettingsOpen = (currentRoute == NavigationRoute.SETTINGS)
                                androidx.compose.foundation.layout.Box(modifier = Modifier.fillMaxSize()) {
                                    androidx.compose.foundation.layout.Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .zIndex(if (isSettingsOpen) 0f else 1f)
                                            .alpha(if (isSettingsOpen) 0f else 1f)
                                    ) {
                                        BrowserScreen(
                                            viewModel = viewModel,
                                            onFileChooser = { filePathCallback, fileChooserParams ->
                                                handleWebViewFileChooser(filePathCallback, fileChooserParams)
                                            },
                                            onNavigateToSettings = {
                                                viewModel.setSettingsVisible(true)
                                                currentRoute = NavigationRoute.SETTINGS
                                            },
                                            isSettingsOpen = isSettingsOpen
                                        )
                                    }

                                    if (isSettingsOpen) {
                                        androidx.compose.foundation.layout.Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .zIndex(2f)
                                        ) {
                                            SettingsScreen(
                                                viewModel = viewModel,
                                                onBack = {
                                                    viewModel.setSettingsVisible(false)
                                                    currentRoute = NavigationRoute.BROWSER
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        com.example.manager.ScreenCaptureGuard.applyToActivity(this, currentAllowScreenCapture())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            com.example.manager.ScreenCaptureGuard.applyToActivity(this, currentAllowScreenCapture())
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: android.content.res.Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        viewModel.setPipMode(isInPictureInPictureMode)
        com.example.manager.ScreenCaptureGuard.applyToActivity(this, currentAllowScreenCapture())
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
    }

    override fun onPause() {
        super.onPause()
        val tabsSnapshot = viewModel.tabs.value
        val activeTabId = viewModel.activeTabId.value
        val playingTabIds = tabsSnapshot.filter { it.isPlayingAudio }.map { it.id }.toSet()
        val activeMediaWv = com.example.manager.BackgroundMediaController.getActiveMediaWebView()
        val hasAudioTab = playingTabIds.isNotEmpty() || com.example.manager.BackgroundMediaController.isPlayingOrInTransitionGrace()
        val bgPlaybackOn = viewModel.backgroundPlaybackEnabled.value
        val inPip = viewModel.isPipMode.value
        val keepAppAwakeForMedia = inPip || (bgPlaybackOn && hasAudioTab)

        if (!keepAppAwakeForMedia) {
            viewModel.setAppPaused(true)
            val pooled = synchronized(viewModel.webViewPool) { viewModel.webViewPool.values.toList() }
            pooled.forEach { wv ->
                try { wv.onPause() } catch (_: Exception) {}
            }
            try { pooled.firstOrNull()?.pauseTimers() } catch (_: Exception) {}
        } else {
            viewModel.setAppPaused(false)
            val entries = synchronized(viewModel.webViewPool) { viewModel.webViewPool.entries.toList() }
            entries.forEach { (tabId, wv) ->
                val keepTabAlive = (bgPlaybackOn && (tabId in playingTabIds || wv === activeMediaWv)) ||
                    (inPip && tabId == activeTabId)
                try {
                    if (keepTabAlive) {
                        wv.onResume()
                        wv.resumeTimers()
                        if (bgPlaybackOn && !inPip) {
                            wv.evaluateJavascript(
                                com.example.ui.components.buildBackgroundTransitionResumeScript(),
                                null
                            )
                        }
                    } else {
                        wv.onPause()
                    }
                } catch (_: Exception) {}
            }
            if (hasAudioTab) {
                com.example.manager.TabPersistenceService.syncMediaSession(
                    context = applicationContext,
                    isPlaying = true,
                    title = com.example.manager.BackgroundMediaController.currentTitle,
                    artist = com.example.manager.BackgroundMediaController.currentArtist,
                    positionMs = com.example.manager.BackgroundMediaController.positionMs,
                    durationMs = com.example.manager.BackgroundMediaController.durationMs,
                    artworkUrl = com.example.manager.BackgroundMediaController.currentArtworkUrl
                )
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (::viewModel.isInitialized) {
            viewModel.lockPasswordVault()
            viewModel.flushTabPersistenceNow()
            viewModel.flushPendingStatsNow()
        }
        val tabsSnapshot = viewModel.tabs.value
        val activeTabId = viewModel.activeTabId.value
        val playingTabIds = tabsSnapshot.filter { it.isPlayingAudio }.map { it.id }.toSet()
        val activeMediaWv = com.example.manager.BackgroundMediaController.getActiveMediaWebView()
        val hasAudioTab = playingTabIds.isNotEmpty() || com.example.manager.BackgroundMediaController.isPlayingOrInTransitionGrace()
        val bgPlaybackOn = viewModel.backgroundPlaybackEnabled.value
        val inPip = viewModel.isPipMode.value
        val keepAppAwakeForMedia = inPip || (bgPlaybackOn && hasAudioTab)

        if (!keepAppAwakeForMedia) {
            viewModel.setAppPaused(true)
            val pooled = synchronized(viewModel.webViewPool) { viewModel.webViewPool.values.toList() }
            pooled.forEach { wv ->
                try { wv.onPause() } catch (_: Exception) {}
            }
            try { pooled.firstOrNull()?.pauseTimers() } catch (_: Exception) {}
            // Release native AudioEffect DSP handles while the browser is idle in background.
            com.example.manager.DolbyMediaEngine.releaseNativeEffects()
        } else {
            viewModel.setAppPaused(false)
            val entries = synchronized(viewModel.webViewPool) { viewModel.webViewPool.entries.toList() }
            entries.forEach { (tabId, wv) ->
                val keepTabAlive = (bgPlaybackOn && (tabId in playingTabIds || wv === activeMediaWv)) ||
                    (inPip && tabId == activeTabId)
                try {
                    if (keepTabAlive) {
                        wv.onResume()
                        wv.resumeTimers()
                        if (bgPlaybackOn && !inPip) {
                            wv.evaluateJavascript(
                                com.example.ui.components.buildBackgroundTransitionResumeScript(),
                                null
                            )
                        }
                    } else {
                        wv.onPause()
                    }
                } catch (_: Exception) {}
            }
            if (hasAudioTab) {
                com.example.manager.TabPersistenceService.syncMediaSession(
                    context = applicationContext,
                    isPlaying = true,
                    title = com.example.manager.BackgroundMediaController.currentTitle,
                    artist = com.example.manager.BackgroundMediaController.currentArtist,
                    positionMs = com.example.manager.BackgroundMediaController.positionMs,
                    durationMs = com.example.manager.BackgroundMediaController.durationMs,
                    artworkUrl = com.example.manager.BackgroundMediaController.currentArtworkUrl
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        com.example.manager.FrameMetricsTelemetrySync.syncDisplayFrameState(this)
        com.example.manager.ScreenCaptureGuard.applyToActivity(this, currentAllowScreenCapture())
        viewModel.setAppPaused(false)
        if (::viewModel.isInitialized) {
            val resumeScript = com.example.ui.components.buildAppForegroundResumeScript()
            val pooled = synchronized(viewModel.webViewPool) { viewModel.webViewPool.values.toList() }
            pooled.forEach { wv ->
                try {
                    wv.evaluateJavascript(resumeScript, null)
                } catch (_: Throwable) {}
            }
        }
        if (::viewModel.isInitialized && viewModel.dolbyAtmosEnabled.value) {
            com.example.manager.DolbyMediaEngine.applyNativeDolbyAtmosState(
                context = applicationContext,
                enabled = true,
                profile = viewModel.dolbyAtmosProfile.value
            )
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        com.example.manager.FaviconStore.trimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            com.example.manager.BackgroundMediaController.trimMemory()
        }
        if (::viewModel.isInitialized &&
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            // Hibernate only idle non-audio tabs (active tab and audio-playing tabs are preserved).
            viewModel.requestHibernateInactiveTabs()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        com.example.manager.FaviconStore.trimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        com.example.manager.BackgroundMediaController.trimMemory()
        if (::viewModel.isInitialized) {
            viewModel.requestHibernateInactiveTabs()
        }
    }

    private fun handleWebViewFileChooser(
        filePathCallback: ValueCallback<Array<Uri>>?,
        fileChooserParams: WebChromeClient.FileChooserParams?
    ) {
        mFilePathCallback?.onReceiveValue(null)
        mFilePathCallback = filePathCallback

        try {
            val acceptTypes = fileChooserParams?.acceptTypes ?: emptyArray()
            val isMultiple = fileChooserParams?.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE

            val contentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                if (isMultiple) {
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
                if (acceptTypes.size > 1) {
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, acceptTypes)
                } else if (acceptTypes.isNotEmpty() && acceptTypes[0].isNotEmpty()) {
                    type = acceptTypes[0]
                } else {
                    type = "*/*"
                }
            }

            val cameraIntents = mutableListOf<Intent>()
            val photoUri = createTempImageFileUri()
            if (photoUri != null) {
                mCameraPhotoUri = photoUri
                val captureIntent = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).apply {
                    putExtra(android.provider.MediaStore.EXTRA_OUTPUT, photoUri)
                    addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
                cameraIntents.add(captureIntent)
            }

            val chooserIntent = Intent(Intent.ACTION_CHOOSER).apply {
                putExtra(Intent.EXTRA_INTENT, contentIntent)
                putExtra(Intent.EXTRA_TITLE, "Upload File")
                if (cameraIntents.isNotEmpty()) {
                    putExtra(Intent.EXTRA_INITIAL_INTENTS, cameraIntents.toTypedArray())
                }
            }

            mFilePickerLauncher.launch(chooserIntent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch device file picker activity manager.", e)
            mFilePathCallback?.onReceiveValue(null)
            mFilePathCallback = null
            mCameraPhotoUri = null
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (::viewModel.isInitialized) {
            handleIncomingBrowserIntent(intent)
        }
    }

    private fun handleIncomingBrowserIntent(incomingIntent: Intent?) {
        if (incomingIntent?.action != Intent.ACTION_VIEW) return
        val rawUrl = incomingIntent.dataString?.trim() ?: return
        if (!com.example.manager.SecurityGuardEngine.isSafeWebNavigationUrl(rawUrl)) {
            Log.w(TAG, "Rejected unsafe external ACTION_VIEW URI: $rawUrl")
            return
        }
        val currentTabs = viewModel.tabs.value
        val activeId = viewModel.activeTabId.value
        val activeTab = currentTabs.find { it.id == activeId }
        if (activeTab != null && !activeTab.isPrivate && activeTab.url.isBlank()) {
            viewModel.navigateTo(rawUrl)
        } else {
            viewModel.addNewTab(url = rawUrl, isPrivate = false)
        }
    }

    override fun onDestroy() {
        // Detach Activity context from pooled WebViews even during configuration changes to prevent Activity leaks.
        try {
            if (::viewModel.isInitialized) {
                viewModel.exitVideoFullscreen()
                val pooledSnapshot = synchronized(viewModel.webViewPool) {
                    viewModel.webViewPool.values.toList()
                }
                pooledSnapshot.forEach { wv ->
                    (wv.context as? android.content.MutableContextWrapper)?.let { wrapper ->
                        wrapper.baseContext = applicationContext
                    }
                    (wv.parent as? android.view.ViewGroup)?.removeView(wv)
                }
            }
        } catch (_: Exception) {}

        // Clear cookies only on a real finish, not on configuration changes.
        try {
            if (isFinishing && !isChangingConfigurations) {
                if (::viewModel.isInitialized) {
                    val pooled = synchronized(viewModel.webViewPool) {
                        val copy = viewModel.webViewPool.values.toList()
                        viewModel.webViewPool.clear()
                        copy
                    }
                    pooled.forEach { wv ->
                        wv.safeDestroy()
                    }
                }
                com.example.manager.DolbyMediaEngine.releaseNativeEffects()
                com.example.manager.BackgroundMediaController.clearSession(
                    context = applicationContext,
                    onlyIfPrivate = false
                )
                com.example.manager.SecurityGuardEngine.purgeIncognitoWebViewProfile()
                val settingsManager = com.example.manager.SettingsManager(this)
                if (settingsManager.clearCookiesOnExit) {
                    android.webkit.CookieManager.getInstance().removeAllCookies { success ->
                        if (!success) {
                            com.example.manager.SecurityLogger.logCookieClearFailed(
                                "MainActivity",
                                Exception("CookieManager.removeAllCookies failed")
                            )
                        }
                    }
                    android.webkit.CookieManager.getInstance().flush()
                    android.webkit.WebStorage.getInstance().deleteAllData()
                }
            }
        } catch (e: Exception) {
            com.example.manager.SecurityLogger.logSecurityEvent(
                type = com.example.manager.SecurityLogger.EventType.COOKIE_CLEAR_FAILED,
                component = "MainActivity",
                message = "Failed to clear cookies on exit",
                exception = e
            )
        }
        
        mFilePathCallback?.onReceiveValue(null)
        mFilePathCallback = null
        super.onDestroy()
    }
}
