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

    override fun onCreate(savedInstanceState: Bundle?) {
        com.example.manager.FrameMetricsTelemetrySync.syncDisplayFrameState(this)
        super.onCreate(savedInstanceState)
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
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)

        com.example.manager.SecurityGuardEngine.initSafeBrowsingIfSupported(applicationContext)
        // Always purge any orphaned disk-backed incognito WebView profile on cold start before attaching WebViews.
        com.example.manager.SecurityGuardEngine.purgeIncognitoWebViewProfile()

        // Must be installed before any WebView loads content.
        com.example.manager.AdBlockServiceWorker.install()

        val initialSettings = com.example.manager.SettingsManager(this)
        val initialDnsLayerEnabled = initialSettings.adguardDnsLayerEnabled
        val initialDohProvider = initialSettings.dohProvider
        val initialCustomDohUrl = initialSettings.customDohUrl
        val initialStrictQuantumTls = initialSettings.strictQuantumTlsEnabled
        com.example.crypto.QuantumTlsHardening.setStrictTls13Mode(initialStrictQuantumTls)
        lifecycleScope.launch(Dispatchers.IO) {
            com.example.manager.FaviconStore.init(applicationContext)
            com.yourbrowser.adblock.AdGuardDnsFilter.configureProvider(initialDohProvider, initialCustomDohUrl)
            com.yourbrowser.adblock.AdGuardDnsFilter.setEnabled(initialDnsLayerEnabled)
            com.example.crypto.QuantumKeyVault.initializeAndRefreshPosture(applicationContext)
        }

        viewModel = ViewModelProvider(this)[BrowserViewModel::class.java]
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
            val tabs by viewModel.tabs.collectAsState()
            val activeTabId by viewModel.activeTabId.collectAsState()
            val hasIncognitoTab = remember(tabs, activeTabId) {
                tabs.any { it.isPrivate }
            }
            val systemDark = isSystemInDarkTheme()
            
            LaunchedEffect(allowScreenRecording, hasIncognitoTab) {
                // Enforce FLAG_SECURE whenever any incognito tab exists unless user explicitly allows screenshots.
                val shouldBlockCapture = !BuildConfig.DEBUG &&
                    hasIncognitoTab &&
                    !allowScreenRecording
                if (shouldBlockCapture) {
                    window.setFlags(
                        android.view.WindowManager.LayoutParams.FLAG_SECURE,
                        android.view.WindowManager.LayoutParams.FLAG_SECURE
                    )
                } else {
                    window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                }
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    try {
                        setRecentsScreenshotEnabled(!shouldBlockCapture)
                    } catch (_: Throwable) {}
                }
                if (window.decorView.isAttachedToWindow) {
                    try {
                        windowManager.updateViewLayout(window.decorView, window.attributes)
                    } catch (_: Throwable) {}
                }
            }

            val isDarkTheme = when (currentTheme) {
                AppTheme.SYSTEM -> systemDark
                AppTheme.LIGHT -> false
                AppTheme.DARK -> true
            }

            CompositionLocalProvider(
                androidx.compose.ui.platform.LocalConfiguration provides localizedConfig,
                androidx.activity.compose.LocalActivityResultRegistryOwner provides this@MainActivity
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

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: android.content.res.Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        viewModel.setPipMode(isInPictureInPictureMode)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
    }

    override fun onPause() {
        super.onPause()
        val hasAudioTab = viewModel.tabs.value.any { it.isPlayingAudio } ||
            com.example.manager.BackgroundMediaController.isPlaying
        if (!viewModel.backgroundPlaybackEnabled.value && !viewModel.isPipMode.value && !hasAudioTab) {
            viewModel.setAppPaused(true)
        } else {
            viewModel.setAppPaused(false)
            val bgPlaybackOn = viewModel.backgroundPlaybackEnabled.value
            viewModel.webViewPool.values.forEach { wv ->
                try {
                    wv.onResume()
                    wv.resumeTimers()
                    if (bgPlaybackOn && !viewModel.isPipMode.value) {
                        wv.evaluateJavascript(
                            com.example.ui.components.buildBackgroundTransitionResumeScript(),
                            null
                        )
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
        }
        val hasAudioTab = viewModel.tabs.value.any { it.isPlayingAudio } ||
            com.example.manager.BackgroundMediaController.isPlaying
        if (!viewModel.backgroundPlaybackEnabled.value && !viewModel.isPipMode.value && !hasAudioTab) {
            viewModel.setAppPaused(true)
        } else {
            viewModel.setAppPaused(false)
            val bgPlaybackOn = viewModel.backgroundPlaybackEnabled.value
            viewModel.webViewPool.values.forEach { wv ->
                try {
                    wv.onResume()
                    wv.resumeTimers()
                    if (bgPlaybackOn && !viewModel.isPipMode.value) {
                        wv.evaluateJavascript(
                            com.example.ui.components.buildBackgroundTransitionResumeScript(),
                            null
                        )
                    }
                } catch (_: Exception) {}
            }
            try {
                startService(Intent(this, com.example.manager.TabPersistenceService::class.java))
            } catch (_: Exception) {}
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
        viewModel.setAppPaused(false)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::viewModel.isInitialized &&
            !viewModel.backgroundPlaybackEnabled.value &&
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            viewModel.requestHibernateInactiveTabs()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (::viewModel.isInitialized && !viewModel.backgroundPlaybackEnabled.value) {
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
