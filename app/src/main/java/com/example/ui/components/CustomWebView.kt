package com.example.ui.components

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebChromeClient
import android.webkit.ValueCallback
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.BuildConfig
import com.example.R
import com.example.manager.DisplayMode
import com.example.ui.theme.ChromeIncognitoSurface
import com.example.ui.viewmodel.BrowserTab
import com.example.ui.viewmodel.BrowserViewModel
import kotlin.math.roundToInt

private const val TAG = "CustomWebView"
private val mainHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
private val renderTamperLogged = java.util.concurrent.atomic.AtomicBoolean(false)

private data class BlobDownloadExpectation(
    val issuedAt: Long,
    val blobUrl: String,
    val fileName: String,
    val mimeType: String
)

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CustomWebView(
    tab: BrowserTab,
    viewModel: BrowserViewModel,
    adBlockEnabled: Boolean,
    trackerBlockEnabled: Boolean,
    webViewPool: MutableMap<String, WebView>,
    onFileChooser: (ValueCallback<Array<Uri>>?, WebChromeClient.FileChooserParams?) -> Unit,
    isVisibleTab: Boolean = true,
    modifier: Modifier = Modifier
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (!com.example.manager.FilterListManager.isLoaded()) {
            try {
                com.example.manager.FilterListManager.loadRules(context)
            } catch (e: Exception) {
                Log.w("AdBlock", "Failed to load rules on WebView creation: ${e.message}")
            }
        }
    }

    val displayMode by viewModel.displayMode.collectAsState()
    val desktopZoomScale by viewModel.desktopZoomScale.collectAsState()
    val streamingBoostEnabled by viewModel.streamingBoostEnabled.collectAsState()
    val dataSaverEnabled by viewModel.dataSaverEnabled.collectAsState()
    val navigationActions by viewModel.navigationActions.collectAsState()
    val isAppPaused by viewModel.isAppPaused.collectAsState()
    val isPipMode by viewModel.isPipMode.collectAsState()

    val privacyShieldMode by viewModel.privacyShieldMode.collectAsState()
    val preventWebRtcLeak by viewModel.preventWebRtcLeak.collectAsState()
    val strictWebRtcMode by viewModel.strictWebRtcMode.collectAsState()
    val blockClipboardHijack by viewModel.blockClipboardHijack.collectAsState()
    val blockHiddenPopups by viewModel.blockHiddenPopups.collectAsState()
    val blockCameraMicStrict by viewModel.blockCameraMicStrict.collectAsState()
    val adBlockDisabledDomains by viewModel.adBlockDisabledDomains.collectAsState()
    val appTheme by viewModel.appTheme.collectAsState()
    val forceWebPageDarkMode by viewModel.forceWebPageDarkMode.collectAsState()
    val isSystemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val isDarkTheme = when (appTheme) {
        com.example.manager.AppTheme.SYSTEM -> isSystemDark
        com.example.manager.AppTheme.LIGHT -> false
        com.example.manager.AppTheme.DARK -> true
    }

    val devToolsStates by viewModel.devToolsStates.collectAsState()
    val devState = devToolsStates[tab.id]
    val inspectToolsEnabled by viewModel.inspectToolsEnabled.collectAsState()

    val backgroundPlaybackEnabled by viewModel.backgroundPlaybackEnabled.collectAsState()
    val dolbyAtmosEnabled by viewModel.dolbyAtmosEnabled.collectAsState()
    val dolbyAtmosProfile by viewModel.dolbyAtmosProfile.collectAsState()
    val dolbyVisionEnabled by viewModel.dolbyVisionEnabled.collectAsState()
    val dolbyVisionMode by viewModel.dolbyVisionMode.collectAsState()
    val rememberedDesktopUserAgent = remember(context) { desktopUserAgentFromDefault(context) }

    LaunchedEffect(tab.id, tab.url, dolbyAtmosEnabled, dolbyAtmosProfile, dolbyVisionEnabled, dolbyVisionMode) {
        val webView = webViewPool[tab.id] ?: return@LaunchedEffect
        com.example.manager.DolbyMediaEngine.syncWebViewDolbyState(
            webView = webView,
            atmosEnabled = dolbyAtmosEnabled,
            atmosProfile = dolbyAtmosProfile,
            visionEnabled = dolbyVisionEnabled,
            visionMode = dolbyVisionMode
        )
    }

    LaunchedEffect(tab.id, inspectToolsEnabled) {
        val webView = webViewPool[tab.id] ?: return@LaunchedEffect
        try {
            if (inspectToolsEnabled) {
                NativeMessageBridge.installDevTools(
                    webView,
                    createDevToolsJsBridge(tab.id, viewModel)
                ) { webView.url }
            } else {
                NativeMessageBridge.removeDevTools(webView)
            }
        } catch (_: Exception) {}
    }

    LaunchedEffect(devState?.isElementPickerActive) {
        val webView = webViewPool[tab.id] ?: return@LaunchedEffect
        if (devState?.isElementPickerActive == true) {
            webView.evaluateJavascript(com.example.devtools.DevToolsScriptFactory.installElementPickerScript(), null)
            webView.evaluateJavascript("window.__ADB_DEVTOOLS_PICKER_ACTIVE__ = true;", null)
        } else {
            webView.evaluateJavascript("window.__ADB_DEVTOOLS_PICKER_ACTIVE__ = false;", null)
        }
    }

    val isElementZapperActive by viewModel.isElementZapperActive.collectAsState()
    val zapperSessionToken by viewModel.zapperSessionToken.collectAsState()
    val zapperRulesVersion by viewModel.zapperRulesVersion.collectAsState()

    LaunchedEffect(tab.id, isElementZapperActive, zapperSessionToken) {
        val webView = webViewPool[tab.id] ?: return@LaunchedEffect
        webView.evaluateJavascript(
            com.yourbrowser.adblock.AdBlockWebViewClient.buildElementZapperToggleScript(
                enable = isElementZapperActive,
                sessionToken = zapperSessionToken
            ),
            null
        )
    }

    LaunchedEffect(tab.id, tab.url, zapperRulesVersion) {
        val webView = webViewPool[tab.id] ?: return@LaunchedEffect
        val host = safeHost(tab.url)
        if (host.isNotBlank()) {
            val rules = viewModel.getCustomZapperRulesForHost(host)
                .map { sanitizeZapperSelector(it) }
                .filter { it.isNotBlank() }
            val css = if (rules.isEmpty()) "" else {
                rules.joinToString(",\n") + " { display:none !important; visibility:hidden !important; pointer-events:none !important; }"
            }
            val quotedCss = org.json.JSONObject.quote(css)
            webView.evaluateJavascript("""
(function(){
  var s=window.__asZapperRef;
  if(!s||!s.isConnected){
    s=document.createElement('style');
    (document.head||document.documentElement).appendChild(s);
    try{Object.defineProperty(window,'__asZapperRef',{value:s,enumerable:false,configurable:true});}catch(e){}
  }
  s.textContent=$quotedCss;
})();
            """.trimIndent(), null)
        }
    }

    LaunchedEffect(tab.id, isAppPaused, backgroundPlaybackEnabled, tab.isPlayingAudio, isPipMode, isVisibleTab) {
        val webView = webViewPool[tab.id] ?: return@LaunchedEffect
        webView.evaluateJavascript(
            buildBackgroundPlaybackSyncScript(backgroundPlaybackEnabled),
            null
        )
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
            updateBackgroundPlaybackDocStartScript(webView, backgroundPlaybackEnabled)
        }
        val keepAliveInBg = (backgroundPlaybackEnabled && tab.isPlayingAudio) || (isPipMode && isVisibleTab)
        if ((isAppPaused && !keepAliveInBg) || (!isVisibleTab && !keepAliveInBg)) {
            webView.onPause()
        } else {
            webView.onResume()
            webView.resumeTimers()
            if (tab.isPlayingAudio) {
                com.example.manager.BackgroundMediaController.attachMediaWebView(webView)
            }
        }
    }

    var crashRecoveryCounter by remember(tab.id) { mutableIntStateOf(0) }

    LaunchedEffect(tab.id, tab.isPrivate, privacyShieldMode, crashRecoveryCounter) {
        val webView = webViewPool[tab.id] ?: return@LaunchedEffect
        val shouldAllowThirdPartyCookies = !tab.isPrivate &&
            privacyShieldMode != com.example.manager.PrivacyShieldMode.STRICT
        val cookieManager = resolveCookieManagerForTab(webView, tab.isPrivate)
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, shouldAllowThirdPartyCookies)
        webView.settings.domStorageEnabled = !tab.isPrivate
    }

    LaunchedEffect(tab.id, blockClipboardHijack, blockHiddenPopups, blockCameraMicStrict, crashRecoveryCounter) {
        val webView = webViewPool[tab.id] ?: return@LaunchedEffect
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
            updateClientSecurityDocStartScript(
                webView = webView,
                blockClipboardHijack = blockClipboardHijack,
                blockHiddenPopups = blockHiddenPopups,
                blockCameraMicStrict = blockCameraMicStrict
            )
        }
        com.example.manager.SecurityGuardEngine.injectClientSecurityScript(
            webView = webView,
            blockClipboardHijack = blockClipboardHijack,
            blockHiddenPopups = blockHiddenPopups,
            blockCameraMicStrict = blockCameraMicStrict
        )
    }

    val currentTabHost = remember(tab.url) { safeHost(tab.url) }

    LaunchedEffect(tab.id, currentTabHost, preventWebRtcLeak, strictWebRtcMode, adBlockDisabledDomains, crashRecoveryCounter) {
        val webView = webViewPool[tab.id] ?: return@LaunchedEffect
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
            updateWebRtcDocStartScript(
                webView = webView,
                preventWebRtcLeak = preventWebRtcLeak,
                strictWebRtcMode = strictWebRtcMode
            )
        }
        val host = currentTabHost
        val isWhitelisted = isHostInSet(host, adBlockDisabledDomains)
        val effectivePrevent = preventWebRtcLeak && !isWhitelisted
        val effectiveStrict = effectivePrevent && strictWebRtcMode
        val syncScript = com.example.manager.SecurityGuardEngine.buildWebRtcSyncScript(
            preventWebRtcLeak = effectivePrevent,
            strictWebRtcMode = effectiveStrict
        )
        if (syncScript.isNotEmpty()) {
            webView.evaluateJavascript(syncScript, null)
        }
    }

    LaunchedEffect(tab.id, currentTabHost, displayMode, privacyShieldMode, adBlockDisabledDomains, crashRecoveryCounter) {
        val webView = webViewPool[tab.id] ?: return@LaunchedEffect
        val host = currentTabHost
        val isWhitelisted = isHostInSet(host, adBlockDisabledDomains)
        val isAfpBypass = com.example.manager.SecurityGuardEngine.isAfpBypassDomain(host)
        val isCriticalHost = com.example.manager.SecurityGuardEngine.isCriticalProtectedHost(tab.url)
        if (host.isNotBlank() && !isWhitelisted && !isAfpBypass && !isCriticalHost) {
            val afpScript = com.example.manager.SecurityGuardEngine.buildAntiFingerprintingScript(
                isDesktopMode = displayMode != DisplayMode.MOBILE,
                isStrictMode = privacyShieldMode == com.example.manager.PrivacyShieldMode.STRICT
            )
            webView.evaluateJavascript(afpScript, null)
        }
    }

    LaunchedEffect(tab.id, tab.isMuted) {
        val webView = webViewPool[tab.id] ?: return@LaunchedEffect
        val muteScript = """
            document.querySelectorAll('video, audio').forEach(function(media) {
                media.muted = ${tab.isMuted};
            });
        """.trimIndent()
        webView.evaluateJavascript(muteScript, null)
    }

    androidx.compose.runtime.DisposableEffect(tab.id, context, onFileChooser) {
        val appCtx = context.applicationContext ?: context
        webViewPool[tab.id]?.let { wv ->
            (wv.context as? android.content.MutableContextWrapper)?.baseContext = context
            synchronized(fileChooserCallbacks) {
                fileChooserCallbacks[wv] = onFileChooser
            }
        }
        onDispose {
            webViewPool[tab.id]?.let { wv ->
                synchronized(fileChooserCallbacks) {
                    fileChooserCallbacks.remove(wv)
                }
                (wv.context as? android.content.MutableContextWrapper)?.baseContext = appCtx
                (wv.parent as? ViewGroup)?.removeView(wv)
                val latestTab = viewModel.tabs.value.find { it.id == tab.id }
                val keepAudioAlive = viewModel.backgroundPlaybackEnabled.value && (
                    latestTab?.isPlayingAudio == true ||
                        (com.example.manager.BackgroundMediaController.isPlayingOrInTransitionGrace() &&
                            com.example.manager.BackgroundMediaController.getActiveMediaWebView() === wv)
                    )
                if (!keepAudioAlive) {
                    try { wv.onPause() } catch (_: Throwable) {}
                }
            }
        }
    }

    val pullRefreshState = rememberPullToRefreshState()
    var manualPullProgress by remember { mutableFloatStateOf(0f) }

    PullToRefreshBox(
        isRefreshing = tab.isLoading,
        onRefresh = { viewModel.reload() },
        state = pullRefreshState,
        modifier = modifier.fillMaxSize(),
        indicator = {
            val combinedFraction = maxOf(pullRefreshState.distanceFraction, manualPullProgress)
            val showIndicator = tab.isLoading || combinedFraction > 0.08f
            AnimatedVisibility(
                visible = showIndicator,
                enter = fadeIn() + scaleIn(),
                exit = fadeOut() + scaleOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 14.dp)
                    .offset {
                        val pullDp = (combinedFraction.coerceIn(0f, 1.25f) * 32f).roundToInt()
                        IntOffset(0, pullDp)
                    }
            ) {
                androidx.compose.material3.Surface(
                    modifier = Modifier.size(42.dp),
                    shape = CircleShape,
                    color = if (tab.isPrivate) ChromeIncognitoSurface else MaterialTheme.colorScheme.surfaceContainerHigh,
                    shadowElevation = 4.dp,
                    border = androidx.compose.foundation.BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    )
                ) {
                    Box(contentAlignment = Alignment.Center) {
                    if (tab.isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.5.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else {
                        CircularProgressIndicator(
                            progress = { combinedFraction.coerceIn(0f, 1f) },
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.5.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    }
                }
            }
        }
    ) {
        androidx.compose.runtime.key(tab.id, crashRecoveryCounter) {
        AndroidView(
            factory = { factoryContext ->
                val appContext = factoryContext.applicationContext ?: factoryContext
                val renderIntegrityOk = com.example.manager.FrameMetricsTelemetrySync.validateRenderToken(appContext)
                if (!renderIntegrityOk && !com.example.BuildConfig.DEBUG && renderTamperLogged.compareAndSet(false, true)) {
                    com.example.manager.SecurityLogger.logTamperDetected(
                        "CustomWebView",
                        "Runtime integrity check failed during WebView creation"
                    )
                }
                com.example.manager.SecurityGuardEngine.initSafeBrowsingIfSupported(appContext)

                val webView = webViewPool.getOrPut(tab.id) {
                    val mutableContext = android.content.MutableContextWrapper(factoryContext)
                    val lastUserGestureTimestamp = java.util.concurrent.atomic.AtomicLong(0L)
                    object : WebView(mutableContext) {
                        private var touchDownY = 0f
                        private var isPullingFromTop = false

                        override fun onWindowVisibilityChanged(visibility: Int) {
                            val currentTabState = viewModel.tabs.value.find { it.id == tab.id }
                            val isActiveGraceMedia = viewModel.backgroundPlaybackEnabled.value &&
                                com.example.manager.BackgroundMediaController.isPlayingOrInTransitionGrace() &&
                                com.example.manager.BackgroundMediaController.getActiveMediaWebView() === this
                            val keepAliveInBg = (viewModel.backgroundPlaybackEnabled.value && currentTabState?.isPlayingAudio == true) ||
                                isActiveGraceMedia ||
                                (viewModel.isPipMode.value && viewModel.activeTabId.value == tab.id)
                            if (visibility != android.view.View.VISIBLE && keepAliveInBg) {
                                // Keep Chromium treating the view as visible only while this tab plays audio or is in PiP.
                                super.onWindowVisibilityChanged(android.view.View.VISIBLE)
                            } else {
                                super.onWindowVisibilityChanged(visibility)
                            }
                        }

                        override fun onVisibilityChanged(changedView: android.view.View, visibility: Int) {
                            val currentTabState = viewModel.tabs.value.find { it.id == tab.id }
                            val isActiveGraceMedia = viewModel.backgroundPlaybackEnabled.value &&
                                com.example.manager.BackgroundMediaController.isPlayingOrInTransitionGrace() &&
                                com.example.manager.BackgroundMediaController.getActiveMediaWebView() === this
                            val keepAliveInBg = (viewModel.backgroundPlaybackEnabled.value && currentTabState?.isPlayingAudio == true) ||
                                isActiveGraceMedia ||
                                (viewModel.isPipMode.value && viewModel.activeTabId.value == tab.id)
                            if (visibility != android.view.View.VISIBLE && keepAliveInBg) {
                                // Keep Chromium renderer active only while this tab plays audio or is in PiP.
                                super.onVisibilityChanged(changedView, android.view.View.VISIBLE)
                            } else {
                                super.onVisibilityChanged(changedView, visibility)
                            }
                        }

                        @SuppressLint("ClickableViewAccessibility")
                        override fun onTouchEvent(event: android.view.MotionEvent?): Boolean {
                            if (viewModel.activeTabId.value != tab.id) {
                                return false
                            }
                            if (event != null) {
                                val thresholdPx = 128f * resources.displayMetrics.density
                                when (event.actionMasked) {
                                    android.view.MotionEvent.ACTION_DOWN -> {
                                        lastUserGestureTimestamp.set(System.currentTimeMillis())
                                        touchDownY = event.rawY
                                        isPullingFromTop = (scrollY == 0 && !canScrollVertically(-1))
                                        if (manualPullProgress != 0f) manualPullProgress = 0f
                                    }
                                    android.view.MotionEvent.ACTION_MOVE -> {
                                        if (isPullingFromTop && scrollY == 0 && !canScrollVertically(-1)) {
                                            val dy = event.rawY - touchDownY
                                            val nextProgress = if (dy > 16f) {
                                                ((dy - 16f) / thresholdPx).coerceIn(0f, 1.25f)
                                            } else {
                                                0f
                                            }
                                            if ((nextProgress == 0f && manualPullProgress != 0f) ||
                                                kotlin.math.abs(nextProgress - manualPullProgress) >= 0.01f
                                            ) {
                                                manualPullProgress = nextProgress
                                            }
                                        } else {
                                            isPullingFromTop = false
                                            if (manualPullProgress != 0f) manualPullProgress = 0f
                                        }
                                    }
                                    android.view.MotionEvent.ACTION_UP,
                                    android.view.MotionEvent.ACTION_CANCEL -> {
                                        val isTabCurrentlyLoading = viewModel.tabs.value.find { it.id == tab.id }?.isLoading == true
                                        if (isPullingFromTop && manualPullProgress >= 1f && !isTabCurrentlyLoading) {
                                            reload()
                                        }
                                        isPullingFromTop = false
                                        if (manualPullProgress != 0f) manualPullProgress = 0f
                                    }
                                }
                            }
                            return super.onTouchEvent(event)
                        }
                    }.apply {
                        if (tab.isPrivate && androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.MULTI_PROFILE)) {
                            try {
                                androidx.webkit.WebViewCompat.setProfile(
                                    this,
                                    com.example.manager.SecurityGuardEngine.INCOGNITO_WEBVIEW_PROFILE_NAME
                                )
                            } catch (e: Throwable) {
                                Log.w(TAG, "Multi-profile incognito isolation fallback: ${e.message}")
                            }
                        }
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        setLayerType(android.view.View.LAYER_TYPE_NONE, null)
                        isFocusable = true
                        isFocusableInTouchMode = true

                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = !tab.isPrivate
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        builtInZoomControls = true
                        displayZoomControls = false
                        setSupportZoom(true)
                        setSupportMultipleWindows(true)
                        javaScriptCanOpenWindowsAutomatically = false
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                            offscreenPreRaster = false
                        }
                        
                        allowFileAccess = false
                        allowContentAccess = false
                        @Suppress("DEPRECATION")
                        saveFormData = false
                        
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        
                        try {
                            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.SAFE_BROWSING_ENABLE)) {
                                androidx.webkit.WebSettingsCompat.setSafeBrowsingEnabled(this, true)
                            } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                                safeBrowsingEnabled = true
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Safe Browsing is not supported on this device")
                        }

                        val isInitialCws = com.example.manager.ChromeWebStoreSupport.isChromeWebStoreUrl(tab.url)
                        val wantsInitialDesktop = viewModel.displayMode.value != DisplayMode.MOBILE
                        val needsInitialDesktopUa = wantsInitialDesktop || isInitialCws
                        if (needsInitialDesktopUa) {
                            userAgentString = rememberedDesktopUserAgent
                        }
                        textZoom = if (wantsInitialDesktop) {
                            viewModel.desktopZoomScale.value.coerceIn(50, 200)
                        } else {
                            100
                        }
                        applyDesktopUserAgentMetadata(
                            webSettings = this,
                            wantsDesktop = needsInitialDesktopUa,
                            desktopUserAgent = rememberedDesktopUserAgent
                        )
                    }

                    val cookieManager = resolveCookieManagerForTab(this, tab.isPrivate)
                    cookieManager.setAcceptCookie(true)
                    cookieManager.setAcceptThirdPartyCookies(
                        this,
                        !tab.isPrivate && privacyShieldMode != com.example.manager.PrivacyShieldMode.STRICT
                    )

                    // Keep image loading enabled even in Data Saver so thumbnails and lazy images still render.
                    settings.loadsImagesAutomatically = true
                    settings.blockNetworkImage = false
                    settings.cacheMode = when {
                        tab.isPrivate -> WebSettings.LOAD_NO_CACHE
                        dataSaverEnabled -> WebSettings.LOAD_CACHE_ELSE_NETWORK
                        else -> WebSettings.LOAD_DEFAULT
                    }
                    
                    val currentPageUrlRef = java.util.concurrent.atomic.AtomicReference<String>(tab.url)
                    val alexShieldV5Client = com.yourbrowser.adblock.AdBlockWebViewClient(
                        mode = com.yourbrowser.adblock.PrivacyMode.BALANCED,
                        onBlocked = { blockedUrl, reason ->
                            if (BuildConfig.DEBUG) {
                                Log.d(TAG, "AlexShield v5 blocked: $reason | $blockedUrl")
                            }
                            if (reason.contains("tracker", ignoreCase = true) ||
                                reason.contains("beacon", ignoreCase = true) ||
                                blockedUrl.contains("analytics", ignoreCase = true) ||
                                blockedUrl.contains("pixel", ignoreCase = true)
                            ) {
                                viewModel.incrementTrackerCookiesBlocked()
                            }
                            if (tab.isPrivate || viewModel.privacyShieldMode.value == com.example.manager.PrivacyShieldMode.STRICT) {
                                val blockedHost = safeHost(blockedUrl)
                                val pageHost = safeHost(currentPageUrlRef.get())
                                if (blockedHost.isNotEmpty() &&
                                    (pageHost.isEmpty() || com.example.manager.AbpRuleEngine.isThirdParty(blockedHost, pageHost))
                                ) {
                                    viewModel.incrementThirdPartyCookiesBlocked()
                                }
                            }
                            if (!tab.isPrivate) {
                                com.yourbrowser.adblock.AlexShieldV5LogStore.add(
                                    tabId = tab.id,
                                    pageUrl = currentPageUrlRef.get(),
                                    blockedUrl = blockedUrl,
                                    reason = reason
                                )
                            }
                        }
                    )

                    // Invoked only through NativeMessageBridge after top-frame and page-origin verification.
                    val alexNativeBridge = object {
                        @Volatile private var lastNewTabTimestamp = 0L
                        @Volatile private var lastTrapReportTimestamp = 0L
                        @Volatile private var lastAudioStateTimestamp = 0L
                        @Volatile private var lastWebRtcToastTimestamp = 0L
                        @Volatile private var lastBlobDownloadTimestamp = 0L
                        @Volatile private var lastCwsInstallTimestamp = 0L
                        val pendingBlobDownloadTokens = java.util.concurrent.ConcurrentHashMap<String, BlobDownloadExpectation>()

                        fun openUrlInNewTab(url: String) {
                            if (viewModel.activeTabId.value != tab.id) {
                                Log.w(TAG, "Blocked background-tab openUrlInNewTab attempt")
                                return
                            }
                            val trimmed = url.trim()
                            if (trimmed.isBlank() || trimmed.length > 2048) return
                            val now = System.currentTimeMillis()
                            val hasRecentGesture = (now - lastUserGestureTimestamp.get()) <= 2000L
                            if (!hasRecentGesture && viewModel.blockHiddenPopups.value) {
                                Log.w(TAG, "Blocked non-gesture popup via openUrlInNewTab")
                                mainHandler.post { viewModel.incrementBlockedStats(trimmed, "Popup") }
                                return
                            }
                            val sanitizedForLog = trimmed.substringBefore('?').take(120)
                            if (!com.example.manager.SecurityGuardEngine.isSafeWebNavigationUrl(trimmed)) {
                                com.example.manager.SecurityLogger.logValidationError(
                                    "AlexBrowserNative",
                                    "Blocked unsafe scheme in openUrlInNewTab: $sanitizedForLog"
                                )
                                return
                            }

                            val threat = com.example.manager.SecurityGuardEngine.inspectUrlThreat(
                                url = trimmed,
                                httpsOnlyEnabled = viewModel.httpsOnlyMode.value,
                                phishingProtectionEnabled = viewModel.phishingProtectionEnabled.value,
                                isUserTrustedHost = false
                            )
                            if (threat.severity == com.example.manager.ThreatSeverity.SUSPICIOUS_PHISHING ||
                                threat.severity == com.example.manager.ThreatSeverity.MALWARE_OR_SCAM
                            ) {
                                com.example.manager.SecurityLogger.logSecurityEvent(
                                    type = com.example.manager.SecurityLogger.EventType.VALIDATION_ERROR,
                                    component = "AlexBrowserNative",
                                    message = "Blocked openUrlInNewTab to threat URL: $sanitizedForLog",
                                    severity = "WARNING"
                                )
                                return
                            }

                            val matchedBlacklistRule = viewModel.findMatchingBlacklistRule(trimmed)
                            if (matchedBlacklistRule != null) {
                                Log.w(TAG, "Blocked openUrlInNewTab by manual blacklist ($matchedBlacklistRule): $trimmed")
                                mainHandler.post {
                                    viewModel.incrementBlockedStats(trimmed, "Blacklist")
                                    android.widget.Toast.makeText(
                                        appContext,
                                        appContext.getString(R.string.blacklist_blocked_toast, matchedBlacklistRule),
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }
                                return
                            }

                            val mainPageUrl = viewModel.tabs.value.find { it.id == tab.id }?.url ?: currentPageUrlRef.get()
                            val isAdRedirect = viewModel.adBlockMode.value != com.example.manager.AdBlockMode.OFF &&
                                alexShieldV5Client.shouldBlockNavigationRedirect(trimmed, mainPageUrl, hasRecentGesture)
                            if (com.example.manager.SecurityGuardEngine.isOnlineGamblingUrl(trimmed) || isAdRedirect) {
                                Log.w(TAG, "Auto-blocked popup via openUrlInNewTab: $trimmed")
                                mainHandler.post {
                                    viewModel.incrementBlockedStats(trimmed, "Popup")
                                    android.widget.Toast.makeText(
                                        appContext,
                                        "Pop-up iklan/berbahaya diblokir otomatis",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }
                                return
                            }

                            if (now - lastNewTabTimestamp < 1200L) return
                            if (viewModel.tabs.value.size >= 40) return
                            lastNewTabTimestamp = now

                            mainHandler.post {
                                if (viewModel.activeTabId.value != tab.id) return@post
                                if (viewModel.openPopupsInNewTab.value) {
                                    viewModel.addNewTab(trimmed, tab.isPrivate)
                                } else {
                                    viewModel.navigateTo(trimmed)
                                }
                            }
                        }

                        fun onAudioStateChanged(isPlaying: Boolean) {
                            val now = System.currentTimeMillis()
                            if (now - lastAudioStateTimestamp < 150L) return
                            lastAudioStateTimestamp = now
                            val wvRef = this@apply
                            mainHandler.post {
                                viewModel.updateTabPlayingAudio(tab.id, isPlaying)
                                val currentTabSnapshot = viewModel.tabs.value.find { it.id == tab.id }
                                val fallbackTitle = currentTabSnapshot?.title?.takeIf { it.isNotBlank() } ?: wvRef.title.orEmpty()
                                val fallbackHost = safeHost(currentTabSnapshot?.url ?: currentPageUrlRef.get())
                                com.example.manager.BackgroundMediaController.updateMediaMetadata(
                                    context = appContext,
                                    webView = wvRef,
                                    playing = isPlaying,
                                    title = fallbackTitle.ifBlank { "AdBlock Browser Media" },
                                    artist = fallbackHost.ifBlank { "AdBlock Browser" },
                                    isPrivate = tab.isPrivate
                                )
                            }
                        }

                        fun onMediaMetadataChanged(
                            isPlaying: Boolean,
                            title: String,
                            artist: String,
                            currentTimeSec: Double,
                            durationSec: Double,
                            artworkUrl: String
                        ) {
                            val wvRef = this@apply
                            mainHandler.post {
                                viewModel.updateTabPlayingAudio(tab.id, isPlaying)
                                val currentTabSnapshot = viewModel.tabs.value.find { it.id == tab.id }
                                val resolvedTitle = title.trim().ifBlank {
                                    currentTabSnapshot?.title?.takeIf { it.isNotBlank() } ?: wvRef.title.orEmpty()
                                }
                                val resolvedArtist = artist.trim().ifBlank {
                                    safeHost(currentTabSnapshot?.url ?: currentPageUrlRef.get()).ifBlank { "AdBlock Browser" }
                                }
                                com.example.manager.BackgroundMediaController.updateMediaMetadata(
                                    context = appContext,
                                    webView = wvRef,
                                    playing = isPlaying,
                                    title = resolvedTitle.ifBlank { "AdBlock Browser Media" },
                                    artist = resolvedArtist,
                                    positionSec = if (currentTimeSec.isFinite()) currentTimeSec else 0.0,
                                    durationSec = if (durationSec.isFinite()) durationSec else 0.0,
                                    artworkUrl = artworkUrl.trim(),
                                    isPrivate = tab.isPrivate
                                )
                            }
                        }

                        fun onStealthTrapDefused(kind: String) {
                            val now = System.currentTimeMillis()
                            if (now - lastTrapReportTimestamp < 300L) return
                            lastTrapReportTimestamp = now
                            mainHandler.post {
                                alexShieldV5Client.recordStealthTrapDefused(1)
                                viewModel.recordStealthTrapDefused()
                            }
                        }

                        fun onElementZapperSelected(selector: String, tag: String, token: String) {
                            if (!viewModel.isElementZapperActive.value) return
                            val cleanSelector = sanitizeZapperSelector(selector)
                            val cleanTag = tag.trim().lowercase().take(32)
                            val cleanToken = token.trim()
                            if (cleanSelector.isBlank() || cleanToken.isBlank()) return
                            mainHandler.post {
                                viewModel.verifyAndSelectZapperElement(cleanToken, cleanSelector, cleanTag)
                            }
                        }
                        
                        fun onWebRtcBlocked(url: String) {
                            val now = System.currentTimeMillis()
                            if (now - lastWebRtcToastTimestamp < 5000L) return
                            lastWebRtcToastTimestamp = now
                            mainHandler.post {
                                android.widget.Toast.makeText(
                                    appContext,
                                    "Koneksi WebRTC diblokir oleh Perisai Privasi.",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            }
                        }

                        fun installChromeStoreExtension(rawExtId: String, originHost: String) {
                            if (originHost != "chromewebstore.google.com" && originHost != "chrome.google.com") {
                                Log.w(TAG, "Blocked installChromeStoreExtension from non-store origin: $originHost")
                                return
                            }
                            if (viewModel.activeTabId.value != tab.id) return
                            val now = System.currentTimeMillis()
                            if ((now - lastUserGestureTimestamp.get()) > 5_000L) {
                                Log.w(TAG, "Blocked installChromeStoreExtension without recent user gesture")
                                return
                            }
                            if (now - lastCwsInstallTimestamp < 2_000L) return
                            val cleanId = com.example.manager.ChromeWebStoreSupport.extractChromeExtensionId(rawExtId)
                                ?: com.example.manager.ChromeWebStoreSupport.extractChromeExtensionId(currentPageUrlRef.get())
                                ?: return
                            lastCwsInstallTimestamp = now
                            val wvRef = java.lang.ref.WeakReference(this@apply)
                            mainHandler.post {
                                val alreadyInstalled = viewModel.extensions.value.any { it.chromeStoreId == cleanId }
                                if (alreadyInstalled) {
                                    viewModel.setExtensionsHubVisible(true)
                                    return@post
                                }
                                android.widget.Toast.makeText(
                                    appContext,
                                    appContext.getString(R.string.ext_cws_banner_install) + "...",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                                viewModel.installChromeWebStoreExtension(cleanId, enableAfterInstall = true) { res ->
                                    res.onSuccess { installed ->
                                        android.widget.Toast.makeText(
                                            appContext,
                                            appContext.getString(R.string.ext_cws_installed_toast, installed.name),
                                            android.widget.Toast.LENGTH_LONG
                                        ).show()
                                        wvRef.get()?.evaluateJavascript(
                                            "if(window.__alexMarkCwsInstalled){window.__alexMarkCwsInstalled('$cleanId', true);}",
                                            null
                                        )
                                    }.onFailure { err ->
                                        android.widget.Toast.makeText(
                                            appContext,
                                            appContext.getString(R.string.ext_cws_install_failed_toast, err.message ?: ""),
                                            android.widget.Toast.LENGTH_LONG
                                        ).show()
                                        wvRef.get()?.evaluateJavascript(
                                            "if(window.__alexMarkCwsInstalled){window.__alexMarkCwsInstalled('$cleanId', false);}",
                                            null
                                        )
                                    }
                                }
                            }
                        }

                        fun downloadVerifiedBlob(blobUrl: String, dataUri: String, fileName: String, mimeType: String, token: String) {
                            val now = System.currentTimeMillis()
                            if (now - lastBlobDownloadTimestamp < 1000L) return
                            lastBlobDownloadTimestamp = now

                            // Require a one-time token bound to native-side setDownloadListener metadata.
                            val expected = pendingBlobDownloadTokens.remove(token.trim())
                            if (expected == null || (now - expected.issuedAt) > 30_000L || expected.blobUrl != blobUrl) {
                                Log.w(TAG, "Blocked unauthorized drive-by blob download without valid native token")
                                return
                            }

                            val activePageUrl = currentPageUrlRef.get()
                            if (!com.example.manager.SecurityGuardEngine.isSafeBlobUrlForContext(expected.blobUrl, activePageUrl)) {
                                Log.w(TAG, "Blocked unverified blob download in JS bridge: $blobUrl (page=$activePageUrl)")
                                return
                            }
                            if (!dataUri.startsWith("data:", ignoreCase = true) ||
                                dataUri.length > com.example.manager.AppDownloadManager.MAX_DATA_URI_LENGTH
                            ) {
                                Log.w(TAG, "Blocked invalid or oversized blob data URI payload")
                                return
                            }
                            // Use native-bound metadata and canonicalize BEFORE checking executable extensions.
                            val boundMime = expected.mimeType.ifBlank { mimeType }.trim().ifBlank { "application/octet-stream" }
                            val rawBoundName = expected.fileName.ifBlank {
                                android.webkit.URLUtil.guessFileName(expected.blobUrl, null, boundMime)
                            }
                            val sanitizedName = com.example.manager.AppDownloadManager.sanitizeFileName(rawBoundName)
                            val lowerMime = boundMime.lowercase()
                            val lowerJsMime = mimeType.trim().lowercase()
                            val blockedMimeSet = setOf(
                                "application/vnd.android.package-archive",
                                "application/x-msdownload",
                                "application/x-executable",
                                "application/x-sh",
                                "application/x-msdos-program"
                            )
                            val blockedExts = listOf(".apk", ".exe", ".dll", ".bat", ".sh", ".dex", ".jar", ".so", ".msi", ".vbs")
                            val lowerSanitized = sanitizedName.trim().lowercase()
                            val lowerRaw = rawBoundName.trim().lowercase()
                            val blockedExecutable = lowerMime in blockedMimeSet ||
                                lowerJsMime in blockedMimeSet ||
                                blockedExts.any { ext -> lowerSanitized.endsWith(ext) || lowerRaw.endsWith(ext) }
                            if (blockedExecutable) {
                                Log.w(TAG, "Blocked executable blob download via JS bridge: $lowerSanitized ($lowerMime)")
                                return
                            }
                            val originHost = com.example.manager.SecurityGuardEngine.extractHost(activePageUrl)
                            mainHandler.post {
                                val started = viewModel.downloadManager.startDownload(
                                    url = dataUri,
                                    userAgent = "AdBlockBrowser/BlobDownload",
                                    fileName = sanitizedName,
                                    mimeType = boundMime,
                                    domain = originHost.ifBlank { "blob" },
                                    isIncognito = tab.isPrivate
                                )
                                val msg = if (started) "Downloading..." else "Download blocked: Unsafe URL"
                                android.widget.Toast.makeText(appContext, msg, android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }

                        fun getCosmeticCss(host: String): String {
                            if (viewModel.adBlockMode.value == com.example.manager.AdBlockMode.OFF) return ""
                            val cleanHost = host.trim().lowercase().removePrefix("www.")
                            if (cleanHost.isBlank()) return ""
                            val isWhitelisted = viewModel.adBlockDisabledDomains.value.any { d ->
                                val clean = d.trim().lowercase().removePrefix("www.")
                                clean.isNotEmpty() && (cleanHost == clean || cleanHost.endsWith(".$clean"))
                            }
                            if (isWhitelisted) return ""
                            return com.example.manager.DocumentStartCosmetics.buildCosmeticCssForHost(cleanHost)
                        }
                    }

                    NativeMessageBridge.install(
                        webView = this,
                        currentPageUrl = { currentPageUrlRef.get() },
                        // Host comes from the verified sender origin, not from page-supplied data.
                        onCosmeticCss = { originHost -> alexNativeBridge.getCosmeticCss(originHost) }
                    ) { call ->
                        val a = call.args
                        when (call.method) {
                            "openUrlInNewTab" -> alexNativeBridge.openUrlInNewTab(a.optString(0))
                            "onAudioStateChanged" -> alexNativeBridge.onAudioStateChanged(a.optBoolean(0))
                            "onMediaMetadataChanged" -> alexNativeBridge.onMediaMetadataChanged(
                                isPlaying = a.optBoolean(0),
                                title = a.optString(1).take(512),
                                artist = a.optString(2).take(512),
                                currentTimeSec = a.optDouble(3, 0.0),
                                durationSec = a.optDouble(4, 0.0),
                                artworkUrl = a.optString(5).take(4096)
                            )
                            "onStealthTrapDefused" -> alexNativeBridge.onStealthTrapDefused(a.optString(0).take(64))
                            "onElementZapperSelected" -> alexNativeBridge.onElementZapperSelected(
                                a.optString(0), a.optString(1), a.optString(2)
                            )
                            "onWebRtcBlocked" -> alexNativeBridge.onWebRtcBlocked(a.optString(0).take(2048))
                            "installChromeStoreExtension" -> alexNativeBridge.installChromeStoreExtension(
                                a.optString(0).take(128),
                                call.originHost
                            )
                            "downloadVerifiedBlob" -> alexNativeBridge.downloadVerifiedBlob(
                                a.optString(0), a.optString(1), a.optString(2).take(255), a.optString(3).take(255), a.optString(4)
                            )
                            else -> Log.w(TAG, "Unknown native bridge method: ${call.method.take(64)}")
                        }
                    }
                    // Must come after the bridge shim: document-start scripts run in insertion order.
                    com.example.manager.DocumentStartCosmetics.install(this)
                    if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                        try {
                            updateBackgroundPlaybackDocStartScript(
                                this,
                                viewModel.backgroundPlaybackEnabled.value
                            )
                            // Install at document start to avoid racing inline scripts in <head>.
                            updateClientSecurityDocStartScript(
                                webView = this,
                                blockClipboardHijack = viewModel.blockClipboardHijack.value,
                                blockHiddenPopups = viewModel.blockHiddenPopups.value,
                                blockCameraMicStrict = viewModel.blockCameraMicStrict.value
                            )
                            if (tab.isPrivate) {
                                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(
                                    this,
                                    com.example.manager.SecurityGuardEngine.buildIncognitoStorageIsolationScript(),
                                    setOf("*")
                                )
                            }
                            updateWebRtcDocStartScript(
                                webView = this,
                                preventWebRtcLeak = viewModel.preventWebRtcLeak.value,
                                strictWebRtcMode = viewModel.strictWebRtcMode.value
                            )
                            updateDesktopCompatDocStartScript(
                                webView = this,
                                wantsDesktop = viewModel.displayMode.value != DisplayMode.MOBILE ||
                                    com.example.manager.ChromeWebStoreSupport.isChromeWebStoreUrl(tab.url),
                                desktopUserAgent = rememberedDesktopUserAgent
                            )
                        } catch (_: Exception) {}
                    }

                    if (viewModel.inspectToolsEnabled.value) {
                        NativeMessageBridge.installDevTools(
                            this,
                            createDevToolsJsBridge(tab.id, viewModel)
                        ) { currentPageUrlRef.get() }
                    }
                    
                    webViewClient = object : WebViewClient() {
                        @Volatile private var lastAlexShieldMode: com.yourbrowser.adblock.PrivacyMode? = null
                        @Volatile private var lastAlexShieldWhitelistRaw: Set<String>? = null
                        @Volatile private var lastAlexShieldWhitelist: Set<String> = emptySet()
                        @Volatile private var lastTrackerEnabled: Boolean? = null
                        @Volatile private var lastStreamingBoost: Boolean? = null
                        private val chromeWebStoreRetried = java.util.concurrent.atomic.AtomicBoolean(false)
                        private val lastCwsDetailUrlRef = java.util.concurrent.atomic.AtomicReference<String>("")
                        private val stateLock = Any()

                        override fun onReceivedHttpAuthRequest(
                            view: WebView?,
                            handler: android.webkit.HttpAuthHandler?,
                            host: String?,
                            realm: String?
                        ) {
                            val activeProxy = com.example.manager.ExtensionProxyManager.activeProxy.value
                            if (activeProxy != null &&
                                activeProxy.username.isNotBlank() &&
                                handler != null
                            ) {
                                handler.proceed(activeProxy.username, activeProxy.password)
                                return
                            }
                            super.onReceivedHttpAuthRequest(view, handler, host, realm)
                        }

                        private fun syncAlexShieldV5State(syncZapperRules: Boolean = false) {
                            val nextMode = when (viewModel.adBlockMode.value) {
                                com.example.manager.AdBlockMode.OFF -> com.yourbrowser.adblock.PrivacyMode.OFF
                                com.example.manager.AdBlockMode.BALANCED -> com.yourbrowser.adblock.PrivacyMode.BALANCED
                                com.example.manager.AdBlockMode.AGGRESSIVE -> com.yourbrowser.adblock.PrivacyMode.AGGRESSIVE
                            }
                            val nextTracker = viewModel.trackerBlockEnabled.value
                            val nextBoost = viewModel.streamingBoostEnabled.value
                            val rawWhitelist = viewModel.adBlockDisabledDomains.value

                            // Fast lock-free exit on hot shouldInterceptRequest path when nothing changed
                            if (!syncZapperRules &&
                                nextMode == lastAlexShieldMode &&
                                nextTracker == lastTrackerEnabled &&
                                nextBoost == lastStreamingBoost &&
                                rawWhitelist === lastAlexShieldWhitelistRaw
                            ) {
                                return
                            }

                            synchronized(stateLock) {
                                if (nextMode != lastAlexShieldMode) {
                                    alexShieldV5Client.setMode(nextMode)
                                    com.example.manager.AdBlockServiceWorker.setMode(nextMode)
                                    lastAlexShieldMode = nextMode
                                }

                                if (nextTracker != lastTrackerEnabled) {
                                    alexShieldV5Client.setTrackerBlockingEnabled(
                                        enabled = nextTracker,
                                        activeWhenAdBlockOff = true
                                    )
                                    alexShieldV5Client.setDnsActiveWhenAdBlockOff(true)
                                    lastTrackerEnabled = nextTracker
                                }

                                if (nextBoost != lastStreamingBoost) {
                                    alexShieldV5Client.setStreamingBoostEnabled(nextBoost)
                                    lastStreamingBoost = nextBoost
                                }

                                if (rawWhitelist !== lastAlexShieldWhitelistRaw) {
                                    val nextWhitelist = rawWhitelist
                                        .mapNotNull { domain ->
                                            domain.trim().lowercase().removePrefix("www.").takeIf { it.isNotBlank() }
                                        }
                                        .toSet()
                                    if (nextWhitelist != lastAlexShieldWhitelist) {
                                        alexShieldV5Client.setWhitelist(nextWhitelist)
                                        lastAlexShieldWhitelist = nextWhitelist
                                    }
                                    lastAlexShieldWhitelistRaw = rawWhitelist
                                }

                                if (syncZapperRules) {
                                    val currentHost = safeHost(currentPageUrlRef.get())
                                    if (currentHost.isNotBlank()) {
                                        val zapperRules = viewModel.getCustomZapperRulesForHost(currentHost).toSet()
                                        alexShieldV5Client.setCustomZapperSelectors(currentHost, zapperRules)
                                    }
                                }
                            }
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                            super.onPageStarted(view, url, favicon)
                            view?.let { NativeMessageBridge.ensureShimFallback(it) }
                            currentPageUrlRef.set(url.orEmpty())
                            syncAlexShieldV5State(syncZapperRules = true)
                            if (view != null && !url.isNullOrBlank()) {
                                if (tab.isPrivate) {
                                    view.evaluateJavascript(
                                        com.example.manager.SecurityGuardEngine.buildIncognitoStorageIsolationScript(),
                                        null
                                    )
                                }
                                view.evaluateJavascript(
                                    buildBackgroundPlaybackDocStartScript(
                                        enabled = viewModel.backgroundPlaybackEnabled.value
                                    ),
                                    null
                                )
                                alexShieldV5Client.onPageStarted(view, url, favicon)
                                com.example.manager.SecurityGuardEngine.injectClientSecurityScript(
                                    webView = view,
                                    blockClipboardHijack = viewModel.blockClipboardHijack.value,
                                    blockHiddenPopups = viewModel.blockHiddenPopups.value,
                                    blockCameraMicStrict = viewModel.blockCameraMicStrict.value
                                )
                                com.example.manager.BrowserExtensionManager.injectMatchingExtensions(
                                    webView = view,
                                    url = url,
                                    extensions = viewModel.extensions.value,
                                    stage = com.example.manager.ExtensionRunAt.DOCUMENT_START,
                                    isPrivate = tab.isPrivate
                                )
                                com.example.manager.DolbyMediaEngine.syncWebViewDolbyState(
                                    webView = view,
                                    atmosEnabled = viewModel.dolbyAtmosEnabled.value,
                                    atmosProfile = viewModel.dolbyAtmosProfile.value,
                                    visionEnabled = viewModel.dolbyVisionEnabled.value,
                                    visionMode = viewModel.dolbyVisionMode.value
                                )
                            }
                            viewModel.clearTabActivePermissions(tab.id)
                            if (url.isNullOrBlank() || url == "about:blank") {
                                viewModel.updateTabPlayingAudio(tab.id, false)
                            }
                            viewModel.updateTabLoading(tab.id, true)
                            viewModel.updateTabError(tab.id, null)
                            viewModel.updateTabNavigation(
                                tabId = tab.id,
                                canBack = view?.canGoBack() ?: false,
                                canForward = view?.canGoForward() ?: false
                            )
                            if (!url.isNullOrBlank() && url != "about:blank") {
                                viewModel.updateTabUrl(tab.id, url)
                                if (viewModel.inspectToolsEnabled.value) {
                                    val navLog = com.example.devtools.ConsoleEntry(
                                        id = java.util.UUID.randomUUID().toString(),
                                        timestamp = System.currentTimeMillis(),
                                        level = com.example.devtools.ConsoleLevel.INFO,
                                        message = "--- Navigated to $url ---"
                                    )
                                    viewModel.addConsoleEntry(tab.id, navLog)
                                    viewModel.refreshSecuritySnapshot(tab.id, url, tab.isPrivate)
                                }
                            }
                            
                            val host = try { android.net.Uri.parse(url ?: "").host?.lowercase() ?: "" } catch (e: Exception) { "" }
                            val isAfpBypass = com.example.manager.SecurityGuardEngine.isAfpBypassDomain(host)
                            val isWhitelisted = viewModel.adBlockDisabledDomains.value.contains(host) || viewModel.adBlockDisabledDomains.value.any { host.endsWith(".$it") }
                            val currentPreventWebRtc = viewModel.preventWebRtcLeak.value
                            val currentStrictWebRtc = viewModel.strictWebRtcMode.value
                            val currentPrivacyShield = viewModel.privacyShieldMode.value

                            if (currentPreventWebRtc && !isWhitelisted) {
                                val webRtcScript = com.example.manager.SecurityGuardEngine.buildWebRtcProtectionScript(
                                    preventWebRtcLeak = true,
                                    strictWebRtcMode = currentStrictWebRtc
                                )
                                if (webRtcScript.isNotEmpty()) {
                                    view?.evaluateJavascript(webRtcScript, null)
                                }
                            } else {
                                view?.evaluateJavascript(
                                    com.example.manager.SecurityGuardEngine.buildWebRtcSyncScript(
                                        preventWebRtcLeak = false,
                                        strictWebRtcMode = false
                                    ),
                                    null
                                )
                            }
                            
                            if (!isWhitelisted && !isAfpBypass && !alexShieldV5Client.isCriticalBypassDomain(host)) {
                                val afpScript = com.example.manager.SecurityGuardEngine.buildAntiFingerprintingScript(
                                    isDesktopMode = viewModel.displayMode.value != DisplayMode.MOBILE,
                                    isStrictMode = currentPrivacyShield == com.example.manager.PrivacyShieldMode.STRICT
                                )
                                view?.evaluateJavascript(afpScript, null)
                            } else if (isWhitelisted || isAfpBypass) {
                                // Log host only (never the full URL) so protection bypasses stay visible in diagnostics.
                                Log.w(TAG, "Protection reduced for host=$host: whitelisted=$isWhitelisted afpBypass=$isAfpBypass")
                            }
                        }

                        override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                            super.doUpdateVisitedHistory(view, url, isReload)
                            if (!url.isNullOrBlank() && url != "about:blank") {
                                currentPageUrlRef.set(url)
                                viewModel.updateTabUrl(tab.id, url)
                            }
                            viewModel.updateTabNavigation(
                                tabId = tab.id,
                                canBack = view?.canGoBack() ?: false,
                                canForward = view?.canGoForward() ?: false
                            )
                            if (view != null) {
                                com.example.manager.DolbyMediaEngine.syncWebViewDolbyState(
                                    webView = view,
                                    atmosEnabled = viewModel.dolbyAtmosEnabled.value,
                                    atmosProfile = viewModel.dolbyAtmosProfile.value,
                                    visionEnabled = viewModel.dolbyVisionEnabled.value,
                                    visionMode = viewModel.dolbyVisionMode.value
                                )
                            }
                        }

                        override fun onPageCommitVisible(view: WebView?, url: String?) {
                            super.onPageCommitVisible(view, url)
                            if (view != null) {
                                com.example.manager.DolbyMediaEngine.syncWebViewDolbyState(
                                    webView = view,
                                    atmosEnabled = viewModel.dolbyAtmosEnabled.value,
                                    atmosProfile = viewModel.dolbyAtmosProfile.value,
                                    visionEnabled = viewModel.dolbyVisionEnabled.value,
                                    visionMode = viewModel.dolbyVisionMode.value
                                )
                            }
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            currentPageUrlRef.set(url.orEmpty())
                            viewModel.updateTabLoading(tab.id, false)
                            viewModel.updateTabProgress(tab.id, 100)
                            viewModel.updateTabNavigation(
                                tabId = tab.id,
                                canBack = view?.canGoBack() ?: false,
                                canForward = view?.canGoForward() ?: false
                            )
                            if (url.isNullOrBlank() || url == "about:blank") return

                            viewModel.updateTabUrl(tab.id, url)
                            val title = view?.title ?: ""
                            viewModel.updateTabTitle(tab.id, title)
                            viewModel.handlePageLoadComplete(title, url, tab.isPrivate)
                            
                            view?.evaluateJavascript(
                                buildBackgroundPlaybackDocStartScript(
                                    enabled = viewModel.backgroundPlaybackEnabled.value
                                ),
                                null
                            )
                            view?.evaluateJavascript("""
                                (function() {
                                    if (!window.__middleClickInjected) {
                                        window.__middleClickInjected = true;
                                        document.addEventListener('auxclick', function(e) {
                                            if (e.button === 1) {
                                                let target = e.target.closest('a');
                                                if (target && target.href) {
                                                    e.preventDefault();
                                                    window.AlexBrowserNative.openUrlInNewTab(target.href);
                                                }
                                            }
                                        });
                                        function resolveMediaArtworkUrl(activeMedia) {
                                            try {
                                                // 1. Standard W3C MediaSession API artwork (YouTube, Spotify, SoundCloud, Apple Music, etc.)
                                                if (navigator.mediaSession && navigator.mediaSession.metadata && Array.isArray(navigator.mediaSession.metadata.artwork) && navigator.mediaSession.metadata.artwork.length > 0) {
                                                    var artList = navigator.mediaSession.metadata.artwork;
                                                    var bestArt = artList[artList.length - 1];
                                                    if (bestArt && bestArt.src) {
                                                        return new URL(bestArt.src, location.href).href;
                                                    }
                                                }
                                                // 2. YouTube Video / Shorts / Music High-Res Thumbnail
                                                var host = location.hostname.toLowerCase();
                                                if (host.indexOf('youtube.com') !== -1 || host.indexOf('youtu.be') !== -1) {
                                                    var vid = new URLSearchParams(location.search).get('v');
                                                    if (!vid) {
                                                        var m = location.pathname.match(/\/(?:shorts|embed|live|v)\/([a-zA-Z0-9_-]{11})/);
                                                        if (m) vid = m[1];
                                                    }
                                                    if (!vid && host.indexOf('youtu.be') !== -1) {
                                                        var p = location.pathname.replace(/^\//, '');
                                                        if (p.length >= 11) vid = p.substring(0, 11);
                                                    }
                                                    if (vid) {
                                                        return 'https://i.ytimg.com/vi/' + vid + '/hqdefault.jpg';
                                                    }
                                                }
                                                // 3. HTML5 Video poster attribute
                                                if (activeMedia && activeMedia.poster) {
                                                    return new URL(activeMedia.poster, location.href).href;
                                                }
                                                // 4. Spotify / SoundCloud / Music player cover art or artist avatar in DOM
                                                var coverImg = document.querySelector('[data-testid="cover-art-image"], [data-testid="now-playing-widget"] img, [data-testid="entity-image"], .now-playing-bar img, .playbackSoundBadge__avatar img, .art-work img, img.cover-art');
                                                if (coverImg && coverImg.src) {
                                                    return new URL(coverImg.src, location.href).href;
                                                }
                                                // 5. OpenGraph / Twitter card thumbnail fallback
                                                var ogMeta = document.querySelector('meta[property="og:image"], meta[name="twitter:image"]');
                                                if (ogMeta && ogMeta.content) {
                                                    return new URL(ogMeta.content, location.href).href;
                                                }
                                            } catch(e) {}
                                            return '';
                                        }
                                        function syncMediaState() {
                                            try {
                                                var mediaElements = Array.from(document.querySelectorAll('video, audio'));
                                                var activeMedia = mediaElements.find(function(m) {
                                                    return !m.paused && !m.ended && m.readyState > 1;
                                                }) || mediaElements[0];
                                                var playing = mediaElements.some(function(m) {
                                                    return !m.paused && !m.ended && m.readyState > 1;
                                                });
                                                var metaTitle = document.title || '';
                                                var metaArtist = location.hostname.replace(/^www\./, '') || 'AdBlock Browser';
                                                if (navigator.mediaSession && navigator.mediaSession.metadata) {
                                                    if (navigator.mediaSession.metadata.title) metaTitle = navigator.mediaSession.metadata.title;
                                                    if (navigator.mediaSession.metadata.artist) metaArtist = navigator.mediaSession.metadata.artist;
                                                }
                                                var artworkUrl = resolveMediaArtworkUrl(activeMedia);
                                                var curTime = (activeMedia && isFinite(activeMedia.currentTime)) ? activeMedia.currentTime : 0;
                                                var durTime = (activeMedia && isFinite(activeMedia.duration)) ? activeMedia.duration : 0;
                                                if (window.AlexBrowserNative && window.AlexBrowserNative.onMediaMetadataChanged) {
                                                    window.AlexBrowserNative.onMediaMetadataChanged(playing, metaTitle, metaArtist, curTime, durTime, artworkUrl);
                                                } else if (window.AlexBrowserNative && window.AlexBrowserNative.onAudioStateChanged) {
                                                    window.AlexBrowserNative.onAudioStateChanged(playing);
                                                }
                                            } catch(e) {}
                                        }
                                        document.addEventListener('play', syncMediaState, true);
                                        document.addEventListener('playing', syncMediaState, true);
                                        document.addEventListener('pause', syncMediaState, true);
                                        document.addEventListener('ended', syncMediaState, true);
                                        document.addEventListener('loadedmetadata', syncMediaState, true);
                                        document.addEventListener('durationchange', syncMediaState, true);
                                        document.addEventListener('seeked', syncMediaState, true);
                                        window.addEventListener('yt-navigate-finish', function() {
                                            setTimeout(syncMediaState, 600);
                                        });
                                    }
                                    if (${tab.isMuted}) {
                                        document.querySelectorAll('video, audio').forEach(function(media) {
                                            media.muted = true;
                                        });
                                    }
                                    var wantsDesktop = ${viewModel.displayMode.value != DisplayMode.MOBILE};
                                    var metaVp = document.querySelector('meta[name="viewport"]');
                                    if (wantsDesktop) {
                                        if (!metaVp) {
                                            metaVp = document.createElement('meta');
                                            metaVp.name = 'viewport';
                                            metaVp.setAttribute('data-created-desktop-vp', '1');
                                            (document.head || document.documentElement).appendChild(metaVp);
                                        } else if (!metaVp.hasAttribute('data-orig-vp')) {
                                            metaVp.setAttribute('data-orig-vp', metaVp.getAttribute('content') || '');
                                        }
                                        metaVp.setAttribute('content', 'width=1280, minimum-scale=0.25, maximum-scale=5.0, user-scalable=yes');
                                    } else if (metaVp) {
                                        if (metaVp.hasAttribute('data-created-desktop-vp')) {
                                            metaVp.remove();
                                        } else if (metaVp.hasAttribute('data-orig-vp')) {
                                            metaVp.setAttribute('content', metaVp.getAttribute('data-orig-vp') || 'width=device-width, initial-scale=1.0');
                                            metaVp.removeAttribute('data-orig-vp');
                                        }
                                    }
                                })();
                            """.trimIndent(), null)
                            
                            val disabledDomains = viewModel.adBlockDisabledDomains.value
                            val requestHost = safeHost(url)
                            val isAdBlockDisabledForSite = isHostInSet(requestHost, disabledDomains)
                            
                            val adBlockMode = viewModel.adBlockMode.value
                            if (adBlockMode != com.example.manager.AdBlockMode.OFF && !isAdBlockDisabledForSite && view != null) {
                                alexShieldV5Client.onPageFinished(view, url)
                                if (!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                                    com.example.manager.CosmeticFilterInjector.inject(view, pageUrl = url)
                                }
                                com.yourbrowser.adblock.AdblockLogger.d("AlexShield", alexShieldV5Client.getAggressiveMetrics().toString())
                            }

                            if (view != null) {
                                com.example.manager.DolbyMediaEngine.syncWebViewDolbyState(
                                    webView = view,
                                    atmosEnabled = viewModel.dolbyAtmosEnabled.value,
                                    atmosProfile = viewModel.dolbyAtmosProfile.value,
                                    visionEnabled = viewModel.dolbyVisionEnabled.value,
                                    visionMode = viewModel.dolbyVisionMode.value
                                )
                                com.example.manager.SecurityGuardEngine.injectClientSecurityScript(
                                    webView = view,
                                    blockClipboardHijack = viewModel.blockClipboardHijack.value,
                                    blockHiddenPopups = viewModel.blockHiddenPopups.value,
                                    blockCameraMicStrict = viewModel.blockCameraMicStrict.value
                                )
                                com.example.manager.CustomJsToolbarManager.runAutoScriptsForUrl(
                                    webView = view,
                                    url = url,
                                    scripts = viewModel.customJsScripts.value,
                                    isPrivate = tab.isPrivate
                                )
                                com.example.manager.BrowserExtensionManager.injectMatchingExtensions(
                                    webView = view,
                                    url = url,
                                    extensions = viewModel.extensions.value,
                                    stage = com.example.manager.ExtensionRunAt.DOCUMENT_END,
                                    isPrivate = tab.isPrivate
                                )
                                if (com.example.manager.ChromeWebStoreSupport.isChromeWebStoreUrl(url)) {
                                    if (com.example.manager.ChromeWebStoreSupport.extractChromeExtensionId(url) != null) {
                                        lastCwsDetailUrlRef.set(url)
                                    }
                                    val installedStoreIdsJson = org.json.JSONArray(
                                        viewModel.extensions.value.mapNotNull { it.chromeStoreId.takeIf { id -> id.isNotBlank() } }
                                    ).toString()
                                    view.evaluateJavascript(
                                        "window.__alexInstalledCwsIds=$installedStoreIdsJson;if(window.__alexPatchCwsPage){window.__alexPatchCwsPage();}",
                                        null
                                    )
                                }
                            }

                            if (adBlockMode != com.example.manager.AdBlockMode.OFF && !isAdBlockDisabledForSite && !tab.isPrivate && view != null) {
                                if (adBlockMode == com.example.manager.AdBlockMode.AGGRESSIVE) {
                                    val antiBlankJs = """
                                        (function() {
                                            try {
                                                let h = document.body ? document.body.offsetHeight : 0;
                                                let nodes = document.body ? document.body.querySelectorAll('*').length : 0;
                                                let txt = document.body ? document.body.innerText.trim().length : 0;
                                                if (h < 10 && nodes < 5 && txt < 5) {
                                                    return "BLANK";
                                                }
                                                return "OK";
                                            } catch(e) { return "ERROR"; }
                                        })();
                                    """.trimIndent()
                                    
                                    val weakView = java.lang.ref.WeakReference(view)
                                    view.postDelayed({
                                        val liveView = weakView.get() ?: return@postDelayed
                                        if (liveView.url == url) {
                                            liveView.evaluateJavascript(antiBlankJs) { result ->
                                                if (result == "\"BLANK\"") {
                                                    viewModel.handleBlankPageDetected(url, appContext, isPrivate = tab.isPrivate)
                                                }
                                            }
                                        }
                                    }, 1500)
                                }
                            }
                        }

                        @android.annotation.TargetApi(android.os.Build.VERSION_CODES.O)
                        override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                            if (detail != null && detail.didCrash()) {
                                Log.e(TAG, "WebView crash detected! Recovering...")
                            } else {
                                Log.w(TAG, "WebView killed by OS (OOM)")
                            }
                            webViewPool.remove(tab.id)
                            view?.safeDestroy()
                            viewModel.destroyAndRemoveWebView(tab.id)
                            crashRecoveryCounter++
                            viewModel.updateTabError(tab.id, "Tab crashed. Refresh to restore.")
                            return true
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: android.webkit.WebResourceError?
                        ) {
                            if (view != null && request != null && error != null) {
                                alexShieldV5Client.onReceivedError(view, request, error)
                            }

                            super.onReceivedError(view, request, error)

                            if (request?.isForMainFrame == true) {
                                val description = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                                    error?.description?.toString()
                                } else {
                                    "Connection validation failed"
                                }
                                Log.e(TAG, "WebView error: $description for url [redacted]")
                                viewModel.updateTabError(tab.id, description ?: "Connection validation failed")
                                viewModel.updateTabLoading(tab.id, false)
                            }
                        }

                        override fun onReceivedSslError(
                            view: WebView?,
                            handler: android.webkit.SslErrorHandler?,
                            error: android.net.http.SslError?
                        ) {
                            // Never bypass SSL errors and never log the full URL.
                            val primaryCode = error?.primaryError ?: -1
                            val errorDesc = "SSL error (code=$primaryCode)"
                            Log.e(TAG, "SSL Error blocked: code=$primaryCode for url [redacted]")
                            handler?.cancel()
                            viewModel.updateTabError(tab.id, "Security Error: Blocked Invalid SSL Certificate")
                            viewModel.updateLastSslError(tab.id, errorDesc)
                        }

                        @android.annotation.TargetApi(android.os.Build.VERSION_CODES.O_MR1)
                        override fun onSafeBrowsingHit(
                            view: WebView?,
                            request: WebResourceRequest?,
                            threatType: Int,
                            callback: android.webkit.SafeBrowsingResponse?
                        ) {
                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                                callback?.showInterstitial(true)
                            } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                                callback?.backToSafety(true)
                            }
                            val threatLabel = when(threatType) {
                                android.webkit.WebViewClient.SAFE_BROWSING_THREAT_MALWARE -> "Malware"
                                android.webkit.WebViewClient.SAFE_BROWSING_THREAT_PHISHING -> "Phishing / Social Engineering"
                                android.webkit.WebViewClient.SAFE_BROWSING_THREAT_UNWANTED_SOFTWARE -> "Unwanted Software"
                                android.webkit.WebViewClient.SAFE_BROWSING_THREAT_BILLING -> "Billing Abuse"
                                else -> "Unknown General Threat"
                            }
                            Log.w(TAG, "Safe Browsing Blocked: $threatLabel")
                            viewModel.updateTabError(tab.id, "Security Warning: $threatLabel Detected by Safe Browsing!")
                            viewModel.updateLastSafeBrowsingThreat(tab.id, "$threatLabel (type ID: $threatType)")
                        }

                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): WebResourceResponse? {
                            val requestUrl = request?.url?.toString()
                            
                            var entryId: String? = null
                            if (viewModel.inspectToolsEnabled.value && requestUrl != null) {
                                val sanitizedHeaders = com.example.devtools.DevToolsSanitizer.sanitizeHeaders(request.requestHeaders ?: emptyMap())
                                val resType = com.example.devtools.DevToolsResourceClassifier.classify(requestUrl)
                                entryId = viewModel.recordNetworkRequest(
                                    tabId = tab.id,
                                    url = requestUrl,
                                    method = request.method ?: "GET",
                                    isMainFrame = request.isForMainFrame,
                                    hasGesture = request.hasGesture(),
                                    headers = sanitizedHeaders,
                                    resourceType = resType
                                )
                            }

                            val mainPageUrl = currentPageUrlRef.get().ifBlank {
                                viewModel.tabs.value.find { it.id == tab.id }?.url.orEmpty()
                            }
                            alexShieldV5Client.updateCurrentPageUrl(mainPageUrl)

                            val currentMode = viewModel.adBlockMode.value
                            val trackerActive = viewModel.trackerBlockEnabled.value
                            syncAlexShieldV5State(syncZapperRules = false)
                            if (view != null && request != null) {
                                val matchedBlacklistRule = if (requestUrl != null) {
                                    viewModel.findMatchingBlacklistRule(requestUrl)
                                } else {
                                    null
                                }
                                if (matchedBlacklistRule != null && requestUrl != null) {
                                    viewModel.incrementBlockedStats(requestUrl, "Blacklist")
                                    if (entryId != null) {
                                        viewModel.updateNetworkBlocked(
                                            tab.id,
                                            entryId,
                                            "Blocked by Manual Blacklist ($matchedBlacklistRule)"
                                        )
                                    }
                                    return if (request.isForMainFrame) {
                                        mainHandler.post {
                                            android.widget.Toast.makeText(
                                                appContext,
                                                appContext.getString(R.string.blacklist_blocked_toast, matchedBlacklistRule),
                                                android.widget.Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                        buildManualBlacklistBlockedResponse(appContext, matchedBlacklistRule)
                                    } else {
                                        alexShieldV5Client.emptyResponse(
                                            request.url,
                                            request.requestHeaders?.get("Accept")
                                        )
                                    }
                                }

                                if (currentMode != com.example.manager.AdBlockMode.OFF ||
                                    trackerActive ||
                                    viewModel.adguardDnsLayerEnabled.value
                                ) {
                                    val v5Blocked = alexShieldV5Client.shouldInterceptRequest(view, request)
                                    if (v5Blocked != null) {
                                        if (entryId != null) {
                                            viewModel.updateNetworkBlocked(tab.id, entryId, "Blocked by AdShield")
                                        }
                                        return v5Blocked
                                    }
                                }

                                // Strict Fingerprinting Script Protection (returns 200 OK JS surrogate to prevent onerror detection)
                                val pageHost = safeHost(mainPageUrl)
                                val isPageWhitelisted = isHostInSet(pageHost, lastAlexShieldWhitelist)
                                if (!isPageWhitelisted &&
                                    viewModel.privacyShieldMode.value == com.example.manager.PrivacyShieldMode.STRICT &&
                                    requestUrl != null &&
                                    (requestUrl.contains("fingerprint2") || requestUrl.contains("/fp.js") || requestUrl.contains("clientjs"))
                                ) {
                                    viewModel.incrementFingerprintingBlocked()
                                    if (entryId != null) {
                                        viewModel.updateNetworkBlocked(tab.id, entryId, "Blocked by Strict Privacy Shield (Fingerprinting protection)")
                                    }
                                    return alexShieldV5Client.emptyResponse(request.url, "application/javascript")
                                }
                            }

                            if (entryId != null) {
                                viewModel.updateNetworkAllowed(tab.id, entryId, statusCode = 200, mimeType = null)
                            }

                            return super.shouldInterceptRequest(view, request)
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val url = request?.url?.toString() ?: return false
                            val hasGesture = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) request.hasGesture() else true

                            // Allow blob: navigation only when it matches the active HTTPS page origin.
                            if (url.startsWith("blob:", ignoreCase = true)) {
                                val activePageUrl = view?.url ?: currentPageUrlRef.get()
                                if (com.example.manager.SecurityGuardEngine.isSafeBlobUrlForContext(url, activePageUrl)) {
                                    return false
                                }
                                Log.w(TAG, "Blocked unverified blob: navigation: $url (activePage=$activePageUrl)")
                                return true
                            }

                            if (com.example.manager.SecurityGuardEngine.isDangerousInternalScheme(url)) {
                                Log.w(TAG, "Blocked dangerous internal scheme navigation: $url")
                                return true
                            }

                            val activePageUrlForCws = view?.url ?: currentPageUrlRef.get()
                            if (com.example.manager.ChromeWebStoreSupport.extractChromeExtensionId(activePageUrlForCws) != null) {
                                lastCwsDetailUrlRef.set(activePageUrlForCws)
                            }
                            if (com.example.manager.ChromeWebStoreSupport.extractChromeExtensionId(url) != null) {
                                lastCwsDetailUrlRef.set(url)
                            }

                            // Intercept "Open Chrome" / "Install Chrome" redirects triggered from Chrome Web Store
                            // and install the detected extension directly into this browser instead.
                            if (com.example.manager.ChromeWebStoreSupport.isChromeWebStoreUrl(activePageUrlForCws) &&
                                com.example.manager.ChromeWebStoreSupport.isChromeInstallPromptUrl(url)
                            ) {
                                val storeExtId = com.example.manager.ChromeWebStoreSupport.extractChromeExtensionId(activePageUrlForCws)
                                    ?: com.example.manager.ChromeWebStoreSupport.extractChromeExtensionId(lastCwsDetailUrlRef.get())
                                if (storeExtId != null) {
                                    val alreadyInstalled = viewModel.extensions.value.any { it.chromeStoreId == storeExtId }
                                    if (alreadyInstalled) {
                                        viewModel.setExtensionsHubVisible(true)
                                    } else {
                                        android.widget.Toast.makeText(
                                            appContext,
                                            appContext.getString(R.string.ext_cws_banner_install) + "...",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                        val wvRef = java.lang.ref.WeakReference(view)
                                        viewModel.installChromeWebStoreExtension(storeExtId, enableAfterInstall = true) { res ->
                                            res.onSuccess { installed ->
                                                android.widget.Toast.makeText(
                                                    appContext,
                                                    appContext.getString(R.string.ext_cws_installed_toast, installed.name),
                                                    android.widget.Toast.LENGTH_LONG
                                                ).show()
                                                wvRef.get()?.evaluateJavascript(
                                                    "if(window.__alexMarkCwsInstalled){window.__alexMarkCwsInstalled('$storeExtId', true);}",
                                                    null
                                                )
                                            }.onFailure { err ->
                                                android.widget.Toast.makeText(
                                                    appContext,
                                                    appContext.getString(R.string.ext_cws_install_failed_toast, err.message ?: ""),
                                                    android.widget.Toast.LENGTH_LONG
                                                ).show()
                                            }
                                        }
                                    }
                                } else {
                                    android.widget.Toast.makeText(
                                        appContext,
                                        appContext.getString(R.string.ext_cws_open_detail_hint),
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }
                                return true
                            }

                            if (com.example.manager.SecurityGuardEngine.isAllowedExternalScheme(url)) {
                                if (!hasGesture && (viewModel.blockSuspiciousRedirects.value || viewModel.blockHiddenPopups.value)) {
                                    Log.w(TAG, "Blocked unprompted external intent without user gesture: $url")
                                    return true
                                }
                                viewModel.requestOpenIntent(url)
                                return true
                            }

                            if (!url.startsWith("https://", ignoreCase = true) &&
                                !url.startsWith("http://", ignoreCase = true)
                            ) {
                                Log.w(TAG, "Blocked unsupported navigation scheme: $url")
                                return true
                            }

                            val matchedBlacklistRule = viewModel.findMatchingBlacklistRule(url)
                            if (matchedBlacklistRule != null) {
                                Log.w(TAG, "Blocked navigation by manual blacklist ($matchedBlacklistRule): $url")
                                if (request.isForMainFrame) {
                                    view?.stopLoading()
                                }
                                viewModel.incrementBlockedStats(url, "Blacklist")
                                android.widget.Toast.makeText(
                                    appContext,
                                    appContext.getString(R.string.blacklist_blocked_toast, matchedBlacklistRule),
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                                if (request.isForMainFrame) {
                                    val latestTab = viewModel.tabs.value.find { it.id == tab.id }
                                    val mainPageUrl = latestTab?.url ?: ""
                                    val isNewPopupTab = view?.canGoBack() != true && viewModel.tabs.value.size > 1 && mainPageUrl != url
                                    if (isNewPopupTab) {
                                        viewModel.removeTab(tab.id)
                                    }
                                }
                                return true
                            }
                            
                            if (request.isForMainFrame) {
                                val targetHost = com.example.manager.SecurityGuardEngine.extractHost(url)
                                val isTrustedHost = com.example.manager.SecurityGuardEngine.isHostUserTrusted(appContext, targetHost)

                                // Ensure Chrome Web Store ALWAYS loads with Desktop Chrome UA + Client Hints (even in Mobile mode)
                                // and recover from /unsupported redirects back to the extension detail page when available.
                                if (com.example.manager.ChromeWebStoreSupport.isChromeWebStoreUrl(url)) {
                                    view?.let { wv ->
                                        val currentlyDesktop = wv.settings.userAgentString?.let {
                                            it.contains("Windows NT") || it.contains("X11; Linux x86_64")
                                        } == true
                                        if (!currentlyDesktop) {
                                            wv.settings.userAgentString = rememberedDesktopUserAgent
                                            applyDesktopUserAgentMetadata(wv.settings, true, rememberedDesktopUserAgent)
                                            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                                                updateDesktopCompatDocStartScript(wv, true, rememberedDesktopUserAgent)
                                            }
                                            wv.loadUrl(url, buildNavigationHeaders(viewModel.dataSaverEnabled.value))
                                            return true
                                        }
                                    }
                                }
                                if (targetHost == "chromewebstore.google.com" &&
                                    url.contains("/unsupported", ignoreCase = true) &&
                                    chromeWebStoreRetried.compareAndSet(false, true)
                                ) {
                                    view?.let { wv ->
                                        wv.settings.userAgentString = rememberedDesktopUserAgent
                                        applyDesktopUserAgentMetadata(wv.settings, true, rememberedDesktopUserAgent)
                                        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                                            updateDesktopCompatDocStartScript(wv, true, rememberedDesktopUserAgent)
                                        }
                                        val recoveryUrl = lastCwsDetailUrlRef.get()
                                            .takeIf { it.isNotBlank() && !it.contains("/unsupported", ignoreCase = true) }
                                            ?: com.example.manager.ChromeWebStoreSupport.CHROME_WEB_STORE_HOME_URL
                                        wv.loadUrl(
                                            recoveryUrl,
                                            buildNavigationHeaders(viewModel.dataSaverEnabled.value)
                                        )
                                    }
                                    return true
                                }
                                if (targetHost == "chromewebstore.google.com" && !url.contains("/unsupported", ignoreCase = true)) {
                                    chromeWebStoreRetried.set(false)
                                }

                                if (viewModel.httpsOnlyMode.value && !isTrustedHost && url.startsWith("http://", ignoreCase = true)) {
                                    val upgraded = com.example.manager.SecurityGuardEngine.upgradeUrlIfHttpsOnly(url, true)
                                    if (upgraded != url) {
                                        view?.loadUrl(upgraded, buildNavigationHeaders(viewModel.dataSaverEnabled.value))
                                        return true
                                    }
                                }

                                val threat = com.example.manager.SecurityGuardEngine.inspectUrlThreat(
                                    url = url,
                                    httpsOnlyEnabled = viewModel.httpsOnlyMode.value,
                                    phishingProtectionEnabled = viewModel.phishingProtectionEnabled.value,
                                    isUserTrustedHost = isTrustedHost
                                )
                                if (threat.severity != com.example.manager.ThreatSeverity.SAFE) {
                                    view?.stopLoading()
                                    viewModel.reportTabSecurityThreat(tab.id, threat)
                                    return true
                                }

                                if (viewModel.adguardDnsLayerEnabled.value && !isTrustedHost && targetHost.isNotEmpty()) {
                                    when (com.yourbrowser.adblock.AdGuardDnsFilter.peekCachedVerdict(targetHost)) {
                                        true -> {
                                            view?.stopLoading()
                                            viewModel.incrementBlockedStats(url, "DNS Filter")
                                            viewModel.reportTabSecurityThreat(
                                                tab.id,
                                                com.example.manager.SecurityThreatAssessment(
                                                    url = url,
                                                    host = targetHost,
                                                    severity = com.example.manager.ThreatSeverity.MALWARE_OR_SCAM,
                                                    title = "Diblokir oleh DNS-over-HTTPS",
                                                    reason = "Domain $targetHost diblokir oleh filter DNS aman.",
                                                    recommendation = "Kembali ke halaman aman untuk melindungi perangkat Anda."
                                                )
                                            )
                                            return true
                                        }
                                        null -> com.yourbrowser.adblock.AdGuardDnsFilter.prefetch(targetHost)
                                        false -> Unit
                                    }
                                }

                                val latestTab = viewModel.tabs.value.find { it.id == tab.id }
                                val mainPageUrl = latestTab?.url ?: ""
                                val currentMode = viewModel.adBlockMode.value

                                if (!isTrustedHost && com.example.manager.SecurityGuardEngine.isOnlineGamblingUrl(url)) {
                                    val isNewPopupTab = view?.canGoBack() != true && viewModel.tabs.value.size > 1 && mainPageUrl != url
                                    if (!hasGesture || isNewPopupTab || mainPageUrl.isNotBlank()) {
                                        Log.w(TAG, "Auto-blocked online gambling (judol) navigation: $url")
                                        view?.stopLoading()
                                        viewModel.incrementBlockedStats(url, "Popup")
                                        android.widget.Toast.makeText(
                                            appContext,
                                            "Situs judol diblokir otomatis",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                        if (isNewPopupTab) {
                                            viewModel.removeTab(tab.id)
                                        }
                                        return true
                                    }
                                }
                                
                                if (currentMode != com.example.manager.AdBlockMode.OFF && (viewModel.blockSuspiciousRedirects.value || viewModel.blockHiddenPopups.value)) {
                                    syncAlexShieldV5State()
                                    if (alexShieldV5Client.shouldBlockNavigationRedirect(url, mainPageUrl, hasGesture)) {
                                        Log.w(TAG, "Blocked Ad Redirect: $url")
                                        return true
                                    }
                                }
                            }
                            
                            return false
                        }
                    }

                    webChromeClient = object : WebChromeClient() {
                        override fun onCreateWindow(
                            view: WebView?,
                            isDialog: Boolean,
                            isUserGesture: Boolean,
                            resultMsg: android.os.Message?
                        ): Boolean {
                            if (view == null) return false

                            if (!isUserGesture && viewModel.blockHiddenPopups.value) {
                                val currentUrl = viewModel.tabs.value.find { it.id == tab.id }?.url ?: currentPageUrlRef.get()
                                Log.w(TAG, "Auto-blocked hidden popup without user gesture on page: $currentUrl")
                                viewModel.incrementBlockedStats(currentUrl.ifBlank { "popup://blocked" }, "Popup")
                                android.widget.Toast.makeText(
                                    view.context,
                                    "Pop-up otomatis tanpa interaksi diblokir",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                                return false
                            }

                            val handled = java.util.concurrent.atomic.AtomicBoolean(false)
                            val newWebView = WebView(appContext).apply {
                                if (tab.isPrivate) {
                                    try {
                                        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.MULTI_PROFILE)) {
                                            androidx.webkit.WebViewCompat.setProfile(
                                                this,
                                                com.example.manager.SecurityGuardEngine.INCOGNITO_WEBVIEW_PROFILE_NAME
                                            )
                                        }
                                    } catch (_: Throwable) {}
                                }
                                settings.apply {
                                    javaScriptEnabled = false
                                    domStorageEnabled = false
                                    allowFileAccess = false
                                    allowContentAccess = false
                                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                    if (tab.isPrivate) {
                                        cacheMode = WebSettings.LOAD_NO_CACHE
                                    }
                                }
                            }
                            var timeoutRunnable: Runnable? = null
                            newWebView.webViewClient = object : WebViewClient() {
                                private fun openAndDestroy(targetView: WebView?, url: String?): Boolean {
                                    if (handled.get()) return true
                                    if (!url.isNullOrBlank() && url != "about:blank" && handled.compareAndSet(false, true)) {
                                        timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                                        val trimmedUrl = url.trim()
                                        val parentPageUrl = viewModel.tabs.value.find { it.id == tab.id }?.url ?: currentPageUrlRef.get()
                                        if (com.example.manager.ChromeWebStoreSupport.isChromeWebStoreUrl(parentPageUrl) &&
                                            com.example.manager.ChromeWebStoreSupport.isChromeInstallPromptUrl(trimmedUrl)
                                        ) {
                                            val popupStoreId = com.example.manager.ChromeWebStoreSupport.extractChromeExtensionId(parentPageUrl)
                                            if (popupStoreId != null) {
                                                val alreadyInstalled = viewModel.extensions.value.any { it.chromeStoreId == popupStoreId }
                                                if (alreadyInstalled) {
                                                    viewModel.setExtensionsHubVisible(true)
                                                } else {
                                                    viewModel.installChromeWebStoreExtension(popupStoreId, enableAfterInstall = true) { res ->
                                                        res.onSuccess { installed ->
                                                            android.widget.Toast.makeText(
                                                                appContext,
                                                                appContext.getString(R.string.ext_cws_installed_toast, installed.name),
                                                                android.widget.Toast.LENGTH_LONG
                                                            ).show()
                                                        }.onFailure { err ->
                                                            android.widget.Toast.makeText(
                                                                appContext,
                                                                appContext.getString(R.string.ext_cws_install_failed_toast, err.message ?: ""),
                                                                android.widget.Toast.LENGTH_LONG
                                                            ).show()
                                                        }
                                                    }
                                                }
                                            }
                                            val viewToDestroy = targetView ?: newWebView
                                            mainHandler.post { viewToDestroy.safeDestroy() }
                                            return true
                                        }
                                        if (com.example.manager.SecurityGuardEngine.isDangerousInternalScheme(trimmedUrl)) {
                                            Log.w(TAG, "Blocked dangerous popup internal scheme: $trimmedUrl")
                                        } else if (com.example.manager.SecurityGuardEngine.isAllowedExternalScheme(trimmedUrl)) {
                                            if (isUserGesture) {
                                                viewModel.requestOpenIntent(trimmedUrl)
                                            }
                                        } else if (com.example.manager.SecurityGuardEngine.isSafeWebNavigationUrl(trimmedUrl)) {
                                            val targetHost = com.example.manager.SecurityGuardEngine.extractHost(trimmedUrl)
                                            val isTrustedHost = com.example.manager.SecurityGuardEngine.isHostUserTrusted(view.context, targetHost)
                                            val finalPopupUrl = if (isTrustedHost) {
                                                trimmedUrl
                                            } else {
                                                com.example.manager.SecurityGuardEngine.upgradeUrlIfHttpsOnly(
                                                    trimmedUrl,
                                                    viewModel.httpsOnlyMode.value
                                                )
                                            }
                                            val mainPageUrl = viewModel.tabs.value.find { it.id == tab.id }?.url ?: currentPageUrlRef.get()
                                            val matchedBlacklistRule = viewModel.findMatchingBlacklistRule(finalPopupUrl)
                                                ?: viewModel.findMatchingBlacklistRule(trimmedUrl)
                                            val isJudolPopup = !isTrustedHost && com.example.manager.SecurityGuardEngine.isOnlineGamblingUrl(finalPopupUrl)
                                            val blockedByAdGuard = viewModel.adBlockMode.value != com.example.manager.AdBlockMode.OFF &&
                                                (viewModel.blockSuspiciousRedirects.value || viewModel.blockHiddenPopups.value) &&
                                                alexShieldV5Client.shouldBlockNavigationRedirect(finalPopupUrl, mainPageUrl, isUserGesture)

                                            if (matchedBlacklistRule != null) {
                                                Log.w(TAG, "Blocked popup tab by manual blacklist ($matchedBlacklistRule): $finalPopupUrl")
                                                viewModel.incrementBlockedStats(finalPopupUrl, "Blacklist")
                                                android.widget.Toast.makeText(
                                                    view.context,
                                                    view.context.getString(R.string.blacklist_blocked_toast, matchedBlacklistRule),
                                                    android.widget.Toast.LENGTH_SHORT
                                                ).show()
                                            } else if ((!isUserGesture && viewModel.blockHiddenPopups.value) || isJudolPopup || blockedByAdGuard) {
                                                Log.w(TAG, "Auto-blocked popup tab for URL: $finalPopupUrl")
                                                viewModel.incrementBlockedStats(finalPopupUrl, "Popup")
                                                android.widget.Toast.makeText(
                                                    view.context,
                                                    "Pop-up iklan/berbahaya diblokir otomatis",
                                                    android.widget.Toast.LENGTH_SHORT
                                                ).show()
                                            } else {
                                                val threat = com.example.manager.SecurityGuardEngine.inspectUrlThreat(
                                                    url = finalPopupUrl,
                                                    httpsOnlyEnabled = viewModel.httpsOnlyMode.value,
                                                    phishingProtectionEnabled = viewModel.phishingProtectionEnabled.value,
                                                    isUserTrustedHost = isTrustedHost
                                                )
                                                if (threat.severity != com.example.manager.ThreatSeverity.SAFE) {
                                                    viewModel.reportTabSecurityThreat(tab.id, threat)
                                                } else if (viewModel.openPopupsInNewTab.value) {
                                                    viewModel.addNewTab(finalPopupUrl, isPrivate = tab.isPrivate)
                                                } else {
                                                    viewModel.navigateTo(finalPopupUrl)
                                                }
                                            }
                                        } else {
                                            Log.w(TAG, "Blocked unsafe popup scheme: $trimmedUrl")
                                        }
                                        val viewToDestroy = targetView ?: newWebView
                                        mainHandler.post { viewToDestroy.safeDestroy() }
                                        return true
                                    }
                                    return false
                                }

                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                    return openAndDestroy(view, request?.url?.toString())
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    openAndDestroy(view, url)
                                }
                            }

                            val transport = resultMsg?.obj as? WebView.WebViewTransport
                            if (transport != null) {
                                transport.webView = newWebView
                                resultMsg.sendToTarget()
                                // Prevent orphaned WebView leak if popup stays on about:blank
                                val cleanupTask = Runnable {
                                    if (handled.compareAndSet(false, true)) {
                                        newWebView.safeDestroy()
                                    }
                                }
                                timeoutRunnable = cleanupTask
                                mainHandler.postDelayed(cleanupTask, 8000L)
                                return true
                            }
                            newWebView.safeDestroy()
                            return false
                        }

                        override fun onPermissionRequest(request: android.webkit.PermissionRequest?) {
                            if (request == null) return
                            if (viewModel.activeTabId.value != tab.id) {
                                request.deny()
                                return
                            }
                            val origin = request.origin?.toString().orEmpty()
                            val topLevelUrl = currentPageUrlRef.get().ifBlank { tab.url }
                            if (!com.example.manager.PermissionManager.isSameNormalizedOrigin(origin, topLevelUrl)) {
                                com.example.manager.SecurityLogger.logPermissionDenied(
                                    "CustomWebView",
                                    "Blocked cross-origin iframe hardware permission request"
                                )
                                request.deny()
                                return
                            }

                            if (viewModel.blockCameraMicStrict.value &&
                                (request.resources.contains(android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE) ||
                                    request.resources.contains(android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                            ) {
                                request.deny()
                                mainHandler.post {
                                    android.widget.Toast.makeText(
                                        appContext,
                                        "Akses Kamera/Mikrofon dari $origin diblokir oleh Perisai Keamanan",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                }
                                return
                            }
                            
                            val rawTypes = mutableListOf<com.example.manager.SitePermissionType>()
                            if (request.resources.contains(android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE)) rawTypes.add(com.example.manager.SitePermissionType.CAMERA)
                            if (request.resources.contains(android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE)) rawTypes.add(com.example.manager.SitePermissionType.MICROPHONE)
                            if (request.resources.contains(android.webkit.PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID)) rawTypes.add(com.example.manager.SitePermissionType.PROTECTED_MEDIA)
                            if (request.resources.contains(android.webkit.PermissionRequest.RESOURCE_MIDI_SYSEX)) rawTypes.add(com.example.manager.SitePermissionType.MIDI)

                            val eligibleTypes = rawTypes.filter {
                                com.example.manager.PermissionManager.isOriginEligibleForPermission(origin, it)
                            }

                            if (eligibleTypes.isEmpty()) {
                                request.deny()
                                return
                            }

                            viewModel.requestSitePermission(
                                url = origin,
                                types = eligibleTypes,
                                isIncognito = tab.isPrivate,
                                tabId = tab.id,
                                topLevelUrl = topLevelUrl
                            ) { granted ->
                                val resToGrant = mutableListOf<String>()
                                if (granted.contains(com.example.manager.SitePermissionType.CAMERA)) resToGrant.add(android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE)
                                if (granted.contains(com.example.manager.SitePermissionType.MICROPHONE)) resToGrant.add(android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                                if (granted.contains(com.example.manager.SitePermissionType.PROTECTED_MEDIA)) resToGrant.add(android.webkit.PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID)
                                if (granted.contains(com.example.manager.SitePermissionType.MIDI)) resToGrant.add(android.webkit.PermissionRequest.RESOURCE_MIDI_SYSEX)

                                if (resToGrant.isNotEmpty()) {
                                    request.grant(resToGrant.toTypedArray())
                                    resToGrant.forEach { res ->
                                        if (res == android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE) viewModel.addActivePermission(tab.id, com.example.manager.SitePermissionType.CAMERA)
                                        if (res == android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE) viewModel.addActivePermission(tab.id, com.example.manager.SitePermissionType.MICROPHONE)
                                    }
                                } else {
                                    request.deny()
                                }
                            }
                        }

                        override fun onGeolocationPermissionsShowPrompt(
                            origin: String?,
                            callback: android.webkit.GeolocationPermissions.Callback?
                        ) {
                            if (origin == null || callback == null) return
                            if (viewModel.activeTabId.value != tab.id) {
                                callback.invoke(origin, false, false)
                                return
                            }
                            val topLevelUrl = currentPageUrlRef.get().ifBlank { tab.url }
                            if (!com.example.manager.PermissionManager.isSameNormalizedOrigin(origin, topLevelUrl)) {
                                com.example.manager.SecurityLogger.logPermissionDenied(
                                    "CustomWebView",
                                    "Blocked cross-origin iframe geolocation permission request"
                                )
                                callback.invoke(origin, false, false)
                                return
                            }
                            if (!com.example.manager.PermissionManager.isOriginEligibleForPermission(origin, com.example.manager.SitePermissionType.LOCATION)) {
                                callback.invoke(origin, false, false)
                                return
                            }
                            
                            viewModel.requestSitePermission(
                                url = origin,
                                types = listOf(com.example.manager.SitePermissionType.LOCATION),
                                isIncognito = tab.isPrivate,
                                tabId = tab.id,
                                topLevelUrl = topLevelUrl
                            ) { granted ->
                                if (granted.contains(com.example.manager.SitePermissionType.LOCATION)) {
                                    callback.invoke(origin, true, false)
                                    viewModel.addActivePermission(tab.id, com.example.manager.SitePermissionType.LOCATION)
                                } else {
                                    callback.invoke(origin, false, false)
                                }
                            }
                        }

                        override fun onConsoleMessage(consoleMessage: android.webkit.ConsoleMessage?): Boolean {
                            if (viewModel.inspectToolsEnabled.value) {
                                consoleMessage?.let {
                                    val level = when (it.messageLevel()) {
                                        android.webkit.ConsoleMessage.MessageLevel.LOG -> com.example.devtools.ConsoleLevel.LOG
                                        android.webkit.ConsoleMessage.MessageLevel.ERROR -> com.example.devtools.ConsoleLevel.ERROR
                                        android.webkit.ConsoleMessage.MessageLevel.WARNING -> com.example.devtools.ConsoleLevel.WARNING
                                        android.webkit.ConsoleMessage.MessageLevel.TIP -> com.example.devtools.ConsoleLevel.INFO
                                        else -> com.example.devtools.ConsoleLevel.INFO
                                    }
                                    val boundedMsg = (it.message() ?: "").take(BrowserViewModel.MAX_CONSOLE_MESSAGE_LENGTH)
                                    val boundedSrc = it.sourceId()?.take(BrowserViewModel.MAX_CONSOLE_SOURCE_LENGTH)
                                    viewModel.addConsoleEntry(tab.id, com.example.devtools.ConsoleEntry(
                                        id = java.util.UUID.randomUUID().toString(),
                                        timestamp = System.currentTimeMillis(),
                                        level = level,
                                        message = boundedMsg,
                                        lineNumber = it.lineNumber(),
                                        sourceId = boundedSrc
                                    ))
                                }
                            }
                            return super.onConsoleMessage(consoleMessage)
                        }

                        private var lastReportedProgress = 0

                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            super.onProgressChanged(view, newProgress)
                            if (newProgress == 100 || newProgress == 0 || kotlin.math.abs(newProgress - lastReportedProgress) >= 5) {
                                lastReportedProgress = newProgress
                                viewModel.updateTabProgress(tab.id, newProgress)
                            }
                        }

                        override fun onReceivedTitle(view: WebView?, title: String?) {
                            super.onReceivedTitle(view, title)
                            if (!title.isNullOrBlank() && title != "about:blank") {
                                viewModel.updateTabTitle(tab.id, title)
                            }
                        }

                        override fun onReceivedIcon(view: WebView?, icon: Bitmap?) {
                            super.onReceivedIcon(view, icon)
                            com.example.manager.FaviconStore.put(view?.url, icon, tab.isPrivate)
                        }

                        override fun onShowFileChooser(
                            customWebView: WebView?,
                            filePathCallback: ValueCallback<Array<Uri>>?,
                            fileChooserParams: FileChooserParams?
                        ): Boolean {
                            val cb = synchronized(fileChooserCallbacks) { fileChooserCallbacks[this@apply] }
                            if (cb != null) {
                                cb(filePathCallback, fileChooserParams)
                                return true
                            }
                            filePathCallback?.onReceiveValue(null)
                            return false
                        }

                        private var customFullscreenView: android.view.View? = null
                        private var customFullscreenContainer: android.widget.FrameLayout? = null
                        private var customViewCallback: CustomViewCallback? = null

                        override fun onShowCustomView(view: android.view.View?, callback: CustomViewCallback?) {
                            if (view == null) {
                                callback?.onCustomViewHidden()
                                return
                            }
                            if (customFullscreenView != null) {
                                onHideCustomView()
                            }
                            val hostActivity = this@apply.context.findHostActivity()
                            val decorView = hostActivity?.window?.decorView as? ViewGroup
                            if (decorView == null) {
                                callback?.onCustomViewHidden()
                                return
                            }

                            customFullscreenView = view
                            customViewCallback = callback

                            val container = android.widget.FrameLayout(hostActivity).apply {
                                setBackgroundColor(android.graphics.Color.BLACK)
                                isClickable = true
                                isFocusable = true
                                isFocusableInTouchMode = true
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                            }
                            (view.parent as? ViewGroup)?.removeView(view)
                            container.addView(
                                view,
                                android.widget.FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    android.view.Gravity.CENTER
                                )
                            )
                            decorView.addView(container)
                            customFullscreenContainer = container
                            com.example.manager.ScreenCaptureGuard.applyToActivity(
                                activity = hostActivity,
                                allowCapture = viewModel.allowScreenRecording.value,
                                force = true
                            )

                            try {
                                val window = hostActivity.window
                                val controller = androidx.core.view.WindowCompat.getInsetsController(window, decorView)
                                controller.systemBarsBehavior =
                                    androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                                controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                            } catch (_: Throwable) {}

                            viewModel.onEnterVideoFullscreen {
                                onHideCustomView()
                            }
                        }

                        override fun onHideCustomView() {
                            val hostActivity = this@apply.context.findHostActivity()
                            val decorView = hostActivity?.window?.decorView as? ViewGroup
                            try {
                                customFullscreenContainer?.let { container ->
                                    container.removeAllViews()
                                    (container.parent as? ViewGroup)?.removeView(container)
                                    decorView?.removeView(container)
                                }
                                customFullscreenView?.let { v ->
                                    (v.parent as? ViewGroup)?.removeView(v)
                                }
                            } catch (_: Throwable) {}

                            customFullscreenContainer = null
                            customFullscreenView = null

                            try {
                                if (hostActivity != null && decorView != null) {
                                    val controller = androidx.core.view.WindowCompat.getInsetsController(hostActivity.window, decorView)
                                    controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                                }
                            } catch (_: Throwable) {}

                            val cb = customViewCallback
                            customViewCallback = null
                            try {
                                cb?.onCustomViewHidden()
                            } catch (_: Throwable) {}

                            viewModel.onExitVideoFullscreen()
                            super.onHideCustomView()
                        }
                    }

                    setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
                        val fileName = android.webkit.URLUtil.guessFileName(url, contentDisposition, mimetype)
                        if (url.startsWith("blob:", ignoreCase = true)) {
                            val activePageUrl = this.url ?: currentPageUrlRef.get()
                            if (com.example.manager.SecurityGuardEngine.isSafeBlobUrlForContext(url, activePageUrl)) {
                                val nowMs = System.currentTimeMillis()
                                alexNativeBridge.pendingBlobDownloadTokens.entries.removeIf { (nowMs - it.value.issuedAt) > 30_000L }
                                val oneTimeToken = java.util.UUID.randomUUID().toString()
                                alexNativeBridge.pendingBlobDownloadTokens[oneTimeToken] = BlobDownloadExpectation(
                                    issuedAt = nowMs,
                                    blobUrl = url,
                                    fileName = fileName,
                                    mimeType = mimetype ?: "application/octet-stream"
                                )
                                val quotedBlobUrl = org.json.JSONObject.quote(url)
                                val quotedFileName = org.json.JSONObject.quote(fileName)
                                val quotedMime = org.json.JSONObject.quote(mimetype ?: "application/octet-stream")
                                val quotedToken = org.json.JSONObject.quote(oneTimeToken)
                                val blobExtractorJs = """
                                    (function() {
                                        if (window.AlexBrowserNative && typeof window.AlexBrowserNative.__extractVerifiedBlob === 'function') {
                                            if (window.AlexBrowserNative.__extractVerifiedBlob($quotedBlobUrl, $quotedFileName, $quotedMime, $quotedToken)) {
                                                return;
                                            }
                                        }
                                        fetch($quotedBlobUrl).then(function(r) { return r.blob(); }).then(function(b) {
                                            if (b.size > 15 * 1024 * 1024) return;
                                            var reader = new FileReader();
                                            reader.onloadend = function() {
                                                if (typeof reader.result === 'string' && window.AlexBrowserNative && window.AlexBrowserNative.downloadVerifiedBlob) {
                                                    window.AlexBrowserNative.downloadVerifiedBlob($quotedBlobUrl, reader.result, $quotedFileName, b.type || $quotedMime, $quotedToken);
                                                }
                                            };
                                            reader.readAsDataURL(b);
                                        }).catch(function(e) {});
                                    })();
                                """.trimIndent()
                                this.evaluateJavascript(blobExtractorJs, null)
                            } else {
                                android.widget.Toast.makeText(appContext, "Download blocked: Unsafe URL", android.widget.Toast.LENGTH_SHORT).show()
                            }
                            return@setDownloadListener
                        }
                        val started = viewModel.downloadManager.startDownload(
                            url = url,
                            userAgent = userAgent,
                            fileName = fileName,
                            mimeType = mimetype,
                            domain = safeHost(url),
                            isIncognito = tab.isPrivate
                        )
                        val msg = if (started) "Downloading..." else "Download blocked: Unsafe URL"
                        android.widget.Toast.makeText(appContext, msg, android.widget.Toast.LENGTH_SHORT).show()
                    }

                    setOnCreateContextMenuListener { menu, _, _ ->
                        val hitResult = this.hitTestResult
                        val hitUrl = hitResult.extra
                        
                        menu.setHeaderTitle(if (!hitUrl.isNullOrEmpty()) hitUrl else "Actions")
                        
                        menu.add("Back").setOnMenuItemClickListener {
                            if (this.canGoBack()) this.goBack()
                            true
                        }
                        menu.add("Forward").setOnMenuItemClickListener {
                            if (this.canGoForward()) this.goForward()
                            true
                        }
                        menu.add("Reload").setOnMenuItemClickListener {
                            this.reload()
                            true
                        }
                        
                        if (hitResult.type == android.webkit.WebView.HitTestResult.SRC_ANCHOR_TYPE || hitResult.type == android.webkit.WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                            if (!hitUrl.isNullOrEmpty() && com.example.manager.SecurityGuardEngine.isSafeWebNavigationUrl(hitUrl)) {
                                menu.add("Copy link").setOnMenuItemClickListener {
                                    val clipboard = appContext.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                    val clipLabel = "URL"
                                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText(clipLabel, hitUrl))
                                    android.widget.Toast.makeText(appContext, "Link Copied", android.widget.Toast.LENGTH_SHORT).show()
                                    true
                                }
                                menu.add("Open link in new tab").setOnMenuItemClickListener {
                                    viewModel.addNewTab(hitUrl, isPrivate = tab.isPrivate)
                                    true
                                }
                                menu.add(appContext.getString(R.string.context_menu_block_link)).setOnMenuItemClickListener {
                                    when (val res = viewModel.addBlacklistedLink(hitUrl, blockWholeDomain = false)) {
                                        is com.example.manager.LinkBlacklistAddResult.Added -> {
                                            android.widget.Toast.makeText(
                                                appContext,
                                                appContext.getString(R.string.blacklist_added_toast, res.normalizedRule),
                                                android.widget.Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                        is com.example.manager.LinkBlacklistAddResult.Rejected -> {
                                            val errMsg = when (res.error) {
                                                com.example.manager.LinkBlacklistValidationError.DUPLICATE ->
                                                    appContext.getString(R.string.blacklist_err_duplicate)
                                                com.example.manager.LinkBlacklistValidationError.LIMIT_REACHED ->
                                                    appContext.getString(R.string.blacklist_err_limit)
                                                else -> appContext.getString(R.string.blacklist_err_invalid)
                                            }
                                            android.widget.Toast.makeText(appContext, errMsg, android.widget.Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                    true
                                }
                                menu.add(appContext.getString(R.string.context_menu_block_domain)).setOnMenuItemClickListener {
                                    when (val res = viewModel.addBlacklistedLink(hitUrl, blockWholeDomain = true)) {
                                        is com.example.manager.LinkBlacklistAddResult.Added -> {
                                            android.widget.Toast.makeText(
                                                appContext,
                                                appContext.getString(R.string.blacklist_added_toast, res.normalizedRule),
                                                android.widget.Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                        is com.example.manager.LinkBlacklistAddResult.Rejected -> {
                                            val errMsg = when (res.error) {
                                                com.example.manager.LinkBlacklistValidationError.DUPLICATE ->
                                                    appContext.getString(R.string.blacklist_err_duplicate)
                                                com.example.manager.LinkBlacklistValidationError.LIMIT_REACHED ->
                                                    appContext.getString(R.string.blacklist_err_limit)
                                                else -> appContext.getString(R.string.blacklist_err_invalid)
                                            }
                                            android.widget.Toast.makeText(appContext, errMsg, android.widget.Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                    true
                                }
                            }
                        }
                        
                        if (hitResult.type == android.webkit.WebView.HitTestResult.IMAGE_TYPE || hitResult.type == android.webkit.WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                            if (!hitUrl.isNullOrEmpty() && com.example.manager.SecurityGuardEngine.isSafeWebNavigationUrl(hitUrl)) {
                                menu.add("Save image").setOnMenuItemClickListener {
                                    val fileName = android.webkit.URLUtil.guessFileName(hitUrl, null, "image/*")
                                    viewModel.downloadManager.startDownload(
                                        url = hitUrl,
                                        userAgent = this.settings.userAgentString,
                                        fileName = fileName,
                                        mimeType = "image/*",
                                        domain = safeHost(hitUrl),
                                        isIncognito = tab.isPrivate
                                    )
                                    android.widget.Toast.makeText(appContext, "Downloading image...", android.widget.Toast.LENGTH_SHORT).show()
                                    true
                                }
                            }
                        }
                        
                        if (viewModel.inspectToolsEnabled.value) {
                            menu.add("Inspect element").setOnMenuItemClickListener {
                                viewModel.openDevTools(tab.id, com.example.devtools.DevToolsTab.ELEMENTS)
                                viewModel.setElementPickerActive(tab.id, true)
                                true
                            }
                        }
                    }

                    val pendingAction = viewModel.navigationActions.value[tab.id]
                    val initialUrlToLoad = when (pendingAction) {
                        is BrowserViewModel.NavigationAction.LoadUrl -> {
                            viewModel.consumeNavigationAction(tab.id, pendingAction.actionId)
                            pendingAction.url
                        }
                        null -> tab.url
                        else -> ""
                    }
                    if (initialUrlToLoad.isNotBlank() && initialUrlToLoad != "about:blank" &&
                        com.example.manager.SecurityGuardEngine.isSafeWebNavigationUrl(initialUrlToLoad)
                    ) {
                        val initialHost = com.example.manager.SecurityGuardEngine.extractHost(initialUrlToLoad)
                        val isInitialTrusted = com.example.manager.SecurityGuardEngine.isHostUserTrusted(appContext, initialHost)
                        val safeLoadUrl = if (isInitialTrusted) {
                            initialUrlToLoad
                        } else {
                            com.example.manager.SecurityGuardEngine.upgradeUrlIfHttpsOnly(
                                initialUrlToLoad,
                                viewModel.httpsOnlyMode.value
                            )
                        }
                        if (viewModel.isUrlBlacklisted(safeLoadUrl)) {
                            viewModel.reportManualBlacklistBlocked(safeLoadUrl)
                        } else {
                            val initialThreat = com.example.manager.SecurityGuardEngine.inspectUrlThreat(
                                url = safeLoadUrl,
                                httpsOnlyEnabled = viewModel.httpsOnlyMode.value,
                                phishingProtectionEnabled = viewModel.phishingProtectionEnabled.value,
                                isUserTrustedHost = isInitialTrusted
                            )
                            if (initialThreat.severity != com.example.manager.ThreatSeverity.SAFE) {
                                viewModel.reportTabSecurityThreat(tab.id, initialThreat)
                            } else {
                                loadUrl(safeLoadUrl, buildNavigationHeaders(viewModel.dataSaverEnabled.value))
                            }
                        }
                    }
                }
            }.apply {
                (this.context as? android.content.MutableContextWrapper)?.baseContext = factoryContext
                synchronized(fileChooserCallbacks) {
                    fileChooserCallbacks[this] = onFileChooser
                }
                (parent as? ViewGroup)?.removeView(this)
            }

            webView
        },
        update = { view ->
            val webView = (view as? WebView) ?: webViewPool[tab.id] ?: return@AndroidView
            (webView.context as? android.content.MutableContextWrapper)?.baseContext = context
            synchronized(fileChooserCallbacks) {
                fileChooserCallbacks[webView] = onFileChooser
            }
            val keepRendererActiveInBg = (viewModel.backgroundPlaybackEnabled.value && tab.isPlayingAudio) ||
                (viewModel.isPipMode.value && isVisibleTab)
            val expectedVisibility = if (isVisibleTab || keepRendererActiveInBg) {
                android.view.View.VISIBLE
            } else {
                android.view.View.INVISIBLE
            }
            if (webView.visibility != expectedVisibility) {
                webView.visibility = expectedVisibility
            }
        },
        modifier = Modifier.fillMaxSize()
    )
        }
    }

    // Apply WebSettings only when actual settings state changes (never on every UI/IME recomposition frame)
    LaunchedEffect(
        tab.id,
        tab.url,
        tab.isPrivate,
        forceWebPageDarkMode,
        displayMode,
        desktopZoomScale,
        dataSaverEnabled,
        crashRecoveryCounter
    ) {
        val webView = webViewPool[tab.id] ?: return@LaunchedEffect
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION")
            val expectedDark = if (forceWebPageDarkMode) android.webkit.WebSettings.FORCE_DARK_ON else android.webkit.WebSettings.FORCE_DARK_OFF
            @Suppress("DEPRECATION")
            if (webView.settings.forceDark != expectedDark) {
                @Suppress("DEPRECATION")
                webView.settings.forceDark = expectedDark
            }
        }

        val desktopUserAgent = rememberedDesktopUserAgent
        val wantsDesktop = displayMode != DisplayMode.MOBILE
        val isCwsActive = com.example.manager.ChromeWebStoreSupport.isChromeWebStoreUrl(tab.url) ||
            com.example.manager.ChromeWebStoreSupport.isChromeWebStoreUrl(webView.url)
        val wantsDesktopUa = wantsDesktop || isCwsActive
        val isCurrentlyDesktop = webView.settings.userAgentString?.let {
            it.contains("Windows NT") || it.contains("X11; Linux x86_64")
        } == true

        val targetTextZoom = if (wantsDesktop) desktopZoomScale.coerceIn(50, 200) else 100
        if (webView.settings.textZoom != targetTextZoom) {
            webView.settings.textZoom = targetTextZoom
        }

        applyDesktopUserAgentMetadata(
            webSettings = webView.settings,
            wantsDesktop = wantsDesktopUa,
            desktopUserAgent = desktopUserAgent
        )
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
            updateDesktopCompatDocStartScript(
                webView = webView,
                wantsDesktop = wantsDesktopUa,
                desktopUserAgent = desktopUserAgent
            )
        }

        if (wantsDesktopUa && !isCurrentlyDesktop) {
            webView.settings.userAgentString = desktopUserAgent
            webView.settings.useWideViewPort = true
            webView.settings.loadWithOverviewMode = true
            webView.settings.builtInZoomControls = true
            webView.settings.displayZoomControls = false

            val currentUrl = webView.url
            if (!currentUrl.isNullOrBlank() && currentUrl != "about:blank") {
                if (currentUrl.contains("chromewebstore.google.com/unsupported", ignoreCase = true)) {
                    webView.loadUrl(
                        com.example.manager.ChromeWebStoreSupport.CHROME_WEB_STORE_HOME_URL,
                        buildNavigationHeaders(viewModel.dataSaverEnabled.value)
                    )
                } else {
                    webView.reload()
                }
            }
        } else if (!wantsDesktopUa && isCurrentlyDesktop) {
            webView.settings.userAgentString = null
            webView.settings.useWideViewPort = true
            webView.settings.loadWithOverviewMode = true
            webView.settings.textZoom = 100

            val currentUrl = webView.url
            if (!currentUrl.isNullOrBlank() && currentUrl != "about:blank") {
                webView.reload()
            }
        }

        val expectedDomStorage = !tab.isPrivate
        if (webView.settings.domStorageEnabled != expectedDomStorage) {
            webView.settings.domStorageEnabled = expectedDomStorage
        }

        val expectedCacheMode = when {
            tab.isPrivate -> WebSettings.LOAD_NO_CACHE
            dataSaverEnabled -> WebSettings.LOAD_CACHE_ELSE_NETWORK
            else -> WebSettings.LOAD_DEFAULT
        }
        if (!webView.settings.loadsImagesAutomatically || webView.settings.blockNetworkImage || webView.settings.cacheMode != expectedCacheMode) {
            webView.settings.loadsImagesAutomatically = true
            webView.settings.blockNetworkImage = false
            webView.settings.cacheMode = expectedCacheMode
        }

        if (webView.url.isNullOrBlank() && tab.url.isNotBlank() &&
            tab.url != "about:blank" && navigationActions[tab.id] == null &&
            com.example.manager.SecurityGuardEngine.isSafeWebNavigationUrl(tab.url)
        ) {
            val safeLoadUrl = com.example.manager.SecurityGuardEngine.upgradeUrlIfHttpsOnly(
                tab.url,
                viewModel.httpsOnlyMode.value
            )
            if (viewModel.isUrlBlacklisted(safeLoadUrl)) {
                viewModel.reportManualBlacklistBlocked(safeLoadUrl)
            } else {
                val headers = buildNavigationHeaders(viewModel.dataSaverEnabled.value)
                webView.loadUrl(safeLoadUrl, headers)
            }
        }
    }

    // Execute navigation commands (LoadUrl, GoBack, GoForward, Reload, StopLoading) strictly ONCE per actionId
    val currentNavAction = navigationActions[tab.id]
    LaunchedEffect(tab.id, currentNavAction?.actionId, crashRecoveryCounter) {
        val action = currentNavAction ?: return@LaunchedEffect
        val webView = webViewPool[tab.id] ?: return@LaunchedEffect
        when (action) {
            is BrowserViewModel.NavigationAction.LoadUrl -> {
                if (action.url.isNotBlank() && action.url != "about:blank" &&
                    com.example.manager.SecurityGuardEngine.isSafeWebNavigationUrl(action.url)
                ) {
                    val safeLoadUrl = com.example.manager.SecurityGuardEngine.upgradeUrlIfHttpsOnly(
                        action.url,
                        viewModel.httpsOnlyMode.value
                    )
                    if (viewModel.isUrlBlacklisted(safeLoadUrl)) {
                        viewModel.reportManualBlacklistBlocked(safeLoadUrl)
                    } else {
                        if (com.example.manager.ChromeWebStoreSupport.isChromeWebStoreUrl(safeLoadUrl)) {
                            webView.settings.userAgentString = rememberedDesktopUserAgent
                            applyDesktopUserAgentMetadata(webView.settings, true, rememberedDesktopUserAgent)
                            if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                                updateDesktopCompatDocStartScript(webView, true, rememberedDesktopUserAgent)
                            }
                        }
                        val headers = buildNavigationHeaders(viewModel.dataSaverEnabled.value)
                        webView.loadUrl(safeLoadUrl, headers)
                    }
                }
            }
            is BrowserViewModel.NavigationAction.GoBack -> {
                performSmartGoBack(webView, tab.id, viewModel)
            }
            is BrowserViewModel.NavigationAction.GoForward -> {
                if (webView.canGoForward()) {
                    webView.goForward()
                } else {
                    viewModel.updateTabLoading(tab.id, false)
                }
            }
            is BrowserViewModel.NavigationAction.Reload -> {
                val currentWebUrl = webView.url
                if (currentWebUrl.isNullOrBlank() || currentWebUrl == "about:blank") {
                    if (tab.url.isNotBlank() && tab.url != "about:blank" &&
                        com.example.manager.SecurityGuardEngine.isSafeWebNavigationUrl(tab.url)
                    ) {
                        val safeLoadUrl = com.example.manager.SecurityGuardEngine.upgradeUrlIfHttpsOnly(
                            tab.url,
                            viewModel.httpsOnlyMode.value
                        )
                        if (viewModel.isUrlBlacklisted(safeLoadUrl)) {
                            viewModel.reportManualBlacklistBlocked(safeLoadUrl)
                            viewModel.updateTabLoading(tab.id, false)
                        } else {
                            webView.loadUrl(safeLoadUrl, buildNavigationHeaders(viewModel.dataSaverEnabled.value))
                        }
                    } else {
                        viewModel.updateTabLoading(tab.id, false)
                    }
                } else {
                    webView.reload()
                }
            }
            is BrowserViewModel.NavigationAction.StopLoading -> {
                webView.stopLoading()
            }
        }
        viewModel.consumeNavigationAction(tab.id, action.actionId)
    }
}

internal fun buildNavigationHeaders(dataSaverEnabled: Boolean): Map<String, String> {
    return if (dataSaverEnabled) {
        mapOf("DNT" to "1", "Save-Data" to "on")
    } else {
        mapOf("DNT" to "1")
    }
}

private fun performSmartGoBack(webView: WebView, tabId: String, viewModel: BrowserViewModel) {
    val historyList = webView.copyBackForwardList()
    val currentIndex = historyList.currentIndex
    if (webView.canGoBack() && currentIndex > 0) {
        val currentUrl = historyList.currentItem?.url.orEmpty()
        val prevUrl = historyList.getItemAtIndex(currentIndex - 1)?.url.orEmpty()
        val isTrivialRedirect = isSamePageRedirect(prevUrl, currentUrl)
        if (isTrivialRedirect && currentIndex >= 2 && webView.canGoBackOrForward(-2)) {
            webView.goBackOrForward(-2)
        } else if (isTrivialRedirect && currentIndex == 1) {
            webView.clearHistory()
            viewModel.goHome()
        } else {
            webView.goBack()
        }
        viewModel.updateTabNavigation(
            tabId = tabId,
            canBack = webView.canGoBack(),
            canForward = webView.canGoForward()
        )
    } else {
        // When at the first web page in this tab, pressing Back returns cleanly to the New Tab HomeScreen
        webView.loadUrl("about:blank")
        webView.clearHistory()
        viewModel.goHome()
    }
}

private fun isSamePageRedirect(urlA: String, urlB: String): Boolean {
    if (urlA.isBlank() || urlB.isBlank()) return false
    if (urlA == urlB) return true
    return try {
        val uriA = Uri.parse(urlA)
        val uriB = Uri.parse(urlB)
        val hostA = uriA.host?.lowercase()?.removePrefix("www.") ?: return false
        val hostB = uriB.host?.lowercase()?.removePrefix("www.") ?: return false
        val pathA = (uriA.path ?: "").trimEnd('/')
        val pathB = (uriB.path ?: "").trimEnd('/')
        val queryA = uriA.query ?: ""
        val queryB = uriB.query ?: ""
        hostA == hostB && pathA == pathB && queryA == queryB
    } catch (_: Exception) {
        false
    }
}

private fun desktopUserAgentFromDefault(context: android.content.Context): String {
    return try {
        val defaultUa = android.webkit.WebSettings.getDefaultUserAgent(context)
        // Swap "(Linux; Android ...)" for a desktop segment so isCurrentlyDesktop checks stay consistent across recompositions.
        val open = defaultUa.indexOf('(')
        val close = defaultUa.indexOf(')', open)
        val withDesktopPlatform = if (open >= 0 && close > open) {
            defaultUa.substring(0, open + 1) + "X11; Linux x86_64" + defaultUa.substring(close)
        } else {
            defaultUa
        }
        val desktop = withDesktopPlatform
            .replace("; wv", "")
            .replace(" Mobile Safari/", " Safari/")
            .replace("Mobile ", "")
        if (desktop.contains("Chrome/") && desktop.contains("X11; Linux x86_64")) desktop
        else "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36"
    } catch (_: Exception) {
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36"
    }
}

private fun safeHost(url: String?): String {
    return try {
        android.net.Uri.parse(url ?: "").host?.lowercase()?.removePrefix("www.") ?: ""
    } catch (e: Exception) {
        ""
    }
}

private fun escapeHtmlText(value: String): String {
    val sb = StringBuilder(value.length + 16)
    for (ch in value) {
        when (ch) {
            '&' -> sb.append("&amp;")
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '"' -> sb.append("&quot;")
            '\'' -> sb.append("&#39;")
            else -> sb.append(ch)
        }
    }
    return sb.toString()
}

private fun buildManualBlacklistBlockedResponse(
    context: android.content.Context,
    matchedRule: String
): WebResourceResponse {
    val title = escapeHtmlText(context.getString(R.string.blacklist_blocked_page_title))
    val body = escapeHtmlText(context.getString(R.string.blacklist_blocked_page_body))
    val safeRule = escapeHtmlText(matchedRule)
    val html = """
        <!doctype html>
        <html>
        <head>
          <meta charset="utf-8">
          <meta name="viewport" content="width=device-width,initial-scale=1">
          <title>$title</title>
          <style>
            :root { color-scheme: light dark; }
            body {
              margin: 0; min-height: 100vh; display: flex; align-items: center; justify-content: center;
              font-family: system-ui, -apple-system, sans-serif; padding: 24px; box-sizing: border-box;
              background: #111318; color: #e2e5ec;
            }
            @media (prefers-color-scheme: light) {
              body { background: #f5f7fb; color: #191c22; }
              .card { background: #ffffff; border-color: #dce1ea; }
              .rule { background: #f0f3f8; color: #b3261e; }
            }
            .card {
              max-width: 420px; width: 100%; border-radius: 18px; padding: 24px;
              background: #1b1f27; border: 1px solid #2e3440; text-align: center;
            }
            h1 { margin: 0 0 8px; font-size: 20px; font-weight: 700; }
            p { margin: 0 0 14px; font-size: 14px; opacity: 0.85; line-height: 1.45; }
            .rule {
              font-family: ui-monospace, monospace; font-size: 12px; word-break: break-all;
              padding: 10px 12px; border-radius: 10px; background: #261b1d; color: #f2b8b5;
            }
          </style>
        </head>
        <body>
          <div class="card">
            <h1>$title</h1>
            <p>$body</p>
            <div class="rule">$safeRule</div>
          </div>
        </body>
        </html>
    """.trimIndent()
    return WebResourceResponse(
        "text/html",
        "UTF-8",
        403,
        "Blocked",
        mapOf("Cache-Control" to "no-store"),
        java.io.ByteArrayInputStream(html.toByteArray(Charsets.UTF_8))
    )
}

private fun isHostInSet(host: String, domains: Set<String>): Boolean {
    if (host.isBlank()) return false
    return domains.any { domain ->
        val clean = domain.lowercase().removePrefix("www.")
        host == clean || host.endsWith(".$clean")
    }
}

private fun sanitizeZapperSelector(raw: String): String {
    val trimmed = raw.trim().take(160)
    return if (BrowserViewModel.isValidZapperSelector(trimmed)) trimmed else ""
}

private fun createDevToolsJsBridge(
    tabId: String,
    viewModel: BrowserViewModel
): com.example.devtools.DevToolsJsBridge {
    return com.example.devtools.DevToolsJsBridge(
        onElementSelected = { selectedElement ->
            mainHandler.post {
                if (viewModel.inspectToolsEnabled.value) {
                    viewModel.updateSelectedElement(tabId, selectedElement)
                    viewModel.openDevTools(tabId, com.example.devtools.DevToolsTab.ELEMENTS)
                    val infoLog = com.example.devtools.ConsoleEntry(
                        id = java.util.UUID.randomUUID().toString(),
                        timestamp = System.currentTimeMillis(),
                        level = com.example.devtools.ConsoleLevel.INFO,
                        message = "Inspected: ${selectedElement.selector}"
                    )
                    viewModel.addConsoleEntry(tabId, infoLog)
                }
            }
        },
        onConsoleBridgeMessage = { entry ->
            mainHandler.post {
                if (viewModel.inspectToolsEnabled.value) {
                    viewModel.addConsoleEntry(tabId, entry)
                }
            }
        }
    )
}

private tailrec fun android.content.Context.findHostActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext?.findHostActivity()
    else -> null
}

private val fileChooserCallbacks =
    java.util.WeakHashMap<WebView, (ValueCallback<Array<Uri>>?, WebChromeClient.FileChooserParams?) -> Unit>()
private val bgPlaybackScriptHandlers = java.util.WeakHashMap<WebView, androidx.webkit.ScriptHandler>()
private val bgPlaybackScriptStates = java.util.WeakHashMap<WebView, Boolean>()
private val clientSecurityScriptHandlers = java.util.WeakHashMap<WebView, androidx.webkit.ScriptHandler>()
private val clientSecurityScriptStates = java.util.WeakHashMap<WebView, Triple<Boolean, Boolean, Boolean>>()
private val webRtcScriptHandlers = java.util.WeakHashMap<WebView, androidx.webkit.ScriptHandler>()
private val webRtcScriptStates = java.util.WeakHashMap<WebView, Pair<Boolean, Boolean>>()
private val desktopCompatScriptHandlers = java.util.WeakHashMap<WebView, androidx.webkit.ScriptHandler>()
private val desktopCompatScriptStates = java.util.WeakHashMap<WebView, Boolean>()

private fun applyDesktopUserAgentMetadata(
    webSettings: WebSettings,
    wantsDesktop: Boolean,
    desktopUserAgent: String
) {
    if (!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.USER_AGENT_METADATA)) {
        return
    }
    try {
        if (wantsDesktop) {
            val fullVer = Regex("Chrome/([0-9.]+)").find(desktopUserAgent)?.groupValues?.getOrNull(1) ?: "134.0.0.0"
            val majorVer = fullVer.substringBefore('.').ifBlank { "134" }
            val brands = listOf(
                androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Chromium")
                    .setMajorVersion(majorVer)
                    .setFullVersion(fullVer)
                    .build(),
                androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Google Chrome")
                    .setMajorVersion(majorVer)
                    .setFullVersion(fullVer)
                    .build(),
                androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Not:A-Brand")
                    .setMajorVersion("24")
                    .setFullVersion("24.0.0.0")
                    .build()
            )
            val metadata = androidx.webkit.UserAgentMetadata.Builder()
                .setBrandVersionList(brands)
                .setFullVersion(fullVer)
                .setPlatform("Linux")
                .setPlatformVersion("6.8.0")
                .setArchitecture("x86")
                .setModel("")
                .setMobile(false)
                .setBitness(64)
                .setWow64(false)
                .build()
            androidx.webkit.WebSettingsCompat.setUserAgentMetadata(webSettings, metadata)
        } else {
            androidx.webkit.WebSettingsCompat.setUserAgentMetadata(
                webSettings,
                androidx.webkit.UserAgentMetadata.Builder().build()
            )
        }
    } catch (_: Throwable) {}
}

internal fun buildDesktopCompatDocStartScript(desktopUserAgent: String): String {
    val fullVer = Regex("Chrome/([0-9.]+)").find(desktopUserAgent)?.groupValues?.getOrNull(1) ?: "134.0.0.0"
    val majorVer = fullVer.substringBefore('.').ifBlank { "134" }
    val quotedMajor = org.json.JSONObject.quote(majorVer)
    val quotedFull = org.json.JSONObject.quote(fullVer)
    return """
(function() {
    try {
        if (window.__alexDesktopCompatInstalled) return;
        window.__alexDesktopCompatInstalled = true;
        var major = $quotedMajor;
        var full = $quotedFull;
        var brands = [
            { brand: 'Chromium', version: major },
            { brand: 'Google Chrome', version: major },
            { brand: 'Not:A-Brand', version: '24' }
        ];
        var fullVersionList = [
            { brand: 'Chromium', version: full },
            { brand: 'Google Chrome', version: full },
            { brand: 'Not:A-Brand', version: '24.0.0.0' }
        ];
        var desktopUaData = {
            brands: brands,
            mobile: false,
            platform: 'Linux',
            getHighEntropyValues: function(hints) {
                return Promise.resolve({
                    architecture: 'x86',
                    bitness: '64',
                    brands: brands,
                    formFactors: ['Desktop'],
                    fullVersionList: fullVersionList,
                    mobile: false,
                    model: '',
                    platform: 'Linux',
                    platformVersion: '6.8.0',
                    uaFullVersion: full,
                    wow64: false
                });
            },
            toJSON: function() {
                return { brands: brands, mobile: false, platform: 'Linux' };
            }
        };
        try {
            Object.defineProperty(Navigator.prototype, 'userAgentData', {
                get: function() { return desktopUaData; },
                configurable: true
            });
        } catch (e) {}
        try {
            Object.defineProperty(Navigator.prototype, 'platform', {
                get: function() { return 'Linux x86_64'; },
                configurable: true
            });
        } catch (e) {}
        var host = (location && location.hostname) ? location.hostname.toLowerCase() : '';
        if (host === 'chromewebstore.google.com' || host === 'chrome.google.com') {
            try {
                Object.defineProperty(Navigator.prototype, 'maxTouchPoints', {
                    get: function() { return 0; },
                    configurable: true
                });
            } catch (e) {}
            try {
                if (!window.chrome) {
                    Object.defineProperty(window, 'chrome', {
                        value: {
                            app: { isInstalled: false, InstallState: { DISABLED: 'disabled', INSTALLED: 'installed', NOT_INSTALLED: 'not_installed' } },
                            runtime: { id: undefined, connect: function(){}, sendMessage: function(){} },
                            csi: function() { return {}; },
                            loadTimes: function() { return {}; },
                            webstorePrivate: {
                                getStoreLogin: function(cb) { if (typeof cb === 'function') cb(''); },
                                getBrowserLogin: function(cb) { if (typeof cb === 'function') cb({ login: '' }); },
                                getExtensionStatus: function(id, _m, cb) {
                                    var list = Array.isArray(window.__alexInstalledCwsIds) ? window.__alexInstalledCwsIds : [];
                                    var st = list.indexOf(String(id || '').toLowerCase()) !== -1 ? 'enabled' : 'installable';
                                    if (typeof cb === 'function') cb(st);
                                }
                            }
                        },
                        writable: true,
                        configurable: true
                    });
                }
            } catch (e) {}
            var extractStoreId = function() {
                try {
                    var m = (location.pathname || '').match(/\/detail\/(?:[^\/]+\/)?([a-p]{32})(?:\/|$)/i);
                    return m ? m[1].toLowerCase() : '';
                } catch (e) { return ''; }
            };
            var isChromePromptHref = function(href) {
                if (!href) return false;
                var h = String(href).toLowerCase();
                return h.indexOf('google.com/chrome') !== -1 ||
                    h.indexOf('com.android.chrome') !== -1 ||
                    h.indexOf('market://') === 0 ||
                    h.indexOf('intent://') === 0;
            };
            var isChromePromptText = function(txt) {
                return txt.indexOf('switch to chrome') !== -1 ||
                    txt.indexOf('beralih ke chrome') !== -1 ||
                    txt.indexOf('get chrome') !== -1 ||
                    txt.indexOf('dapatkan chrome') !== -1 ||
                    txt.indexOf('install chrome') !== -1 ||
                    txt.indexOf('instal chrome') !== -1 ||
                    txt.indexOf('download chrome') !== -1 ||
                    txt.indexOf('unduh chrome') !== -1 ||
                    txt.indexOf('open chrome') !== -1 ||
                    txt.indexOf('buka chrome') !== -1 ||
                    txt.indexOf('use in chrome') !== -1 ||
                    txt.indexOf('gunakan di chrome') !== -1;
            };
            var isAddText = function(txt) {
                return txt.indexOf('add to chrome') !== -1 ||
                    txt.indexOf('tambahkan ke chrome') !== -1 ||
                    txt.indexOf('add extension') !== -1 ||
                    txt.indexOf('tambahkan ekstensi') !== -1 ||
                    txt.indexOf('tambahkan ke browser') !== -1 ||
                    txt === 'install' ||
                    txt === 'pasang';
            };
            var setButtonLabel = function(btn, newLabel) {
                var spans = btn.querySelectorAll('span');
                var updated = false;
                for (var i = 0; i < spans.length; i++) {
                    var s = spans[i];
                    if (s.children.length === 0 && (s.textContent || '').trim().length > 1) {
                        s.textContent = newLabel;
                        updated = true;
                        break;
                    }
                }
                if (!updated) {
                    var labelNode = btn.querySelector('span') || btn;
                    labelNode.textContent = newLabel;
                }
            };
            var lastClickedCwsBtn = null;
            window.__alexMarkCwsInstalled = function(id, success) {
                try {
                    if (success && id) {
                        if (!Array.isArray(window.__alexInstalledCwsIds)) window.__alexInstalledCwsIds = [];
                        if (window.__alexInstalledCwsIds.indexOf(id) === -1) window.__alexInstalledCwsIds.push(id);
                    }
                    if (lastClickedCwsBtn && lastClickedCwsBtn.isConnected) {
                        if (success) {
                            setButtonLabel(lastClickedCwsBtn, 'Terpasang di Browser');
                            lastClickedCwsBtn.setAttribute('data-alex-installed', '1');
                        } else if (lastClickedCwsBtn.getAttribute('data-alex-orig-label')) {
                            setButtonLabel(lastClickedCwsBtn, lastClickedCwsBtn.getAttribute('data-alex-orig-label'));
                        }
                        lastClickedCwsBtn.removeAttribute('data-alex-installing');
                    }
                } catch (e) {}
            };
            window.__alexPatchCwsPage = function() {
                try {
                    var extId = extractStoreId();
                    var installedList = Array.isArray(window.__alexInstalledCwsIds) ? window.__alexInstalledCwsIds : [];
                    var isInstalled = extId && installedList.indexOf(extId) !== -1;
                    var controls = document.querySelectorAll('button, [role="button"], a');
                    for (var i = 0; i < controls.length; i++) {
                        var el = controls[i];
                        var txt = (el.innerText || el.textContent || '').trim().toLowerCase();
                        if (!txt || txt.length > 64) continue;
                        var href = el.getAttribute ? (el.getAttribute('href') || '') : '';
                        var isInstallCandidate = extId && (isAddText(txt) || isChromePromptText(txt) || isChromePromptHref(href));
                        if (isInstallCandidate && txt.indexOf('remove') === -1 && txt.indexOf('hapus') === -1) {
                            if (el.hasAttribute && el.hasAttribute('disabled')) el.removeAttribute('disabled');
                            if (el.getAttribute && el.getAttribute('aria-disabled') === 'true') el.setAttribute('aria-disabled', 'false');
                            el.setAttribute('data-alex-cws-install', extId);
                            if (el.getAttribute('data-alex-installing') !== '1') {
                                if (isInstalled) {
                                    setButtonLabel(el, 'Terpasang di Browser');
                                    el.setAttribute('data-alex-installed', '1');
                                } else if (isChromePromptText(txt) || isChromePromptHref(href)) {
                                    setButtonLabel(el, 'Tambahkan ke Browser');
                                }
                            }
                        } else if (!extId && isChromePromptHref(href) && (isChromePromptText(txt) || txt.indexOf('chrome') !== -1)) {
                            var banner = el.closest ? el.closest('[role="banner"], [role="alert"], section, aside') : null;
                            if (banner && (banner.innerText || '').length < 240) {
                                banner.style.display = 'none';
                            }
                        }
                    }
                } catch (e) {}
            };
            var patchTimer = null;
            var schedulePatch = function() {
                if (patchTimer) return;
                patchTimer = setTimeout(function() {
                    patchTimer = null;
                    window.__alexPatchCwsPage();
                }, 180);
            };
            if (document.readyState === 'loading') {
                document.addEventListener('DOMContentLoaded', schedulePatch);
            } else {
                schedulePatch();
            }
            try {
                var mo = new MutationObserver(schedulePatch);
                mo.observe(document.documentElement || document, { childList: true, subtree: true });
            } catch (e) {}
            try {
                var origPush = history.pushState;
                history.pushState = function() { var r = origPush.apply(this, arguments); schedulePatch(); return r; };
                var origReplace = history.replaceState;
                history.replaceState = function() { var r = origReplace.apply(this, arguments); schedulePatch(); return r; };
                window.addEventListener('popstate', schedulePatch);
            } catch (e) {}
            document.addEventListener('click', function(ev) {
                try {
                    var extId = extractStoreId();
                    if (!extId) return;
                    var target = ev.target;
                    var btn = target && target.closest ? target.closest('button, [role="button"], a') : null;
                    if (!btn) return;
                    var txt = (btn.innerText || btn.textContent || '').trim().toLowerCase();
                    if (!txt || txt.length > 64) return;
                    var href = btn.getAttribute ? (btn.getAttribute('href') || '') : '';
                    var isAddAction = isAddText(txt) ||
                        isChromePromptText(txt) ||
                        isChromePromptHref(href) ||
                        btn.getAttribute('data-alex-cws-install') === extId ||
                        btn.getAttribute('data-alex-installed') === '1';
                    var isExcluded = (
                        txt.indexOf('remove') !== -1 ||
                        txt.indexOf('hapus') !== -1
                    );
                    if (isAddAction && !isExcluded &&
                        window.AlexBrowserNative &&
                        typeof window.AlexBrowserNative.installChromeStoreExtension === 'function'
                    ) {
                        ev.preventDefault();
                        ev.stopImmediatePropagation();
                        if (btn.getAttribute('data-alex-installing') === '1') return;
                        btn.setAttribute('data-alex-installing', '1');
                        if (!btn.getAttribute('data-alex-orig-label')) {
                            btn.setAttribute('data-alex-orig-label', (btn.innerText || btn.textContent || '').trim());
                        }
                        setButtonLabel(btn, 'Memasang...');
                        lastClickedCwsBtn = btn;
                        window.AlexBrowserNative.installChromeStoreExtension(extId);
                    }
                } catch (e) {}
            }, true);
        }
    } catch (e) {}
})();
    """.trimIndent()
}

private fun updateDesktopCompatDocStartScript(
    webView: WebView,
    wantsDesktop: Boolean,
    desktopUserAgent: String
) {
    try {
        synchronized(desktopCompatScriptHandlers) {
            if (desktopCompatScriptStates[webView] == wantsDesktop) {
                if (!wantsDesktop || desktopCompatScriptHandlers.containsKey(webView)) {
                    return
                }
            }
            desktopCompatScriptHandlers.remove(webView)?.remove()
            if (wantsDesktop) {
                val handler = androidx.webkit.WebViewCompat.addDocumentStartJavaScript(
                    webView,
                    buildDesktopCompatDocStartScript(desktopUserAgent),
                    setOf("*")
                )
                desktopCompatScriptHandlers[webView] = handler
            }
            desktopCompatScriptStates[webView] = wantsDesktop
        }
    } catch (_: Throwable) {}
}

private fun updateBackgroundPlaybackDocStartScript(webView: WebView, enabled: Boolean) {
    try {
        synchronized(bgPlaybackScriptHandlers) {
            if (bgPlaybackScriptStates[webView] == enabled && bgPlaybackScriptHandlers.containsKey(webView)) {
                return
            }
            bgPlaybackScriptHandlers.remove(webView)?.remove()
            val handler = androidx.webkit.WebViewCompat.addDocumentStartJavaScript(
                webView,
                buildBackgroundPlaybackDocStartScript(enabled = enabled),
                setOf("*")
            )
            bgPlaybackScriptHandlers[webView] = handler
            bgPlaybackScriptStates[webView] = enabled
        }
    } catch (_: Throwable) {}
}

private fun updateClientSecurityDocStartScript(
    webView: WebView,
    blockClipboardHijack: Boolean,
    blockHiddenPopups: Boolean,
    blockCameraMicStrict: Boolean
) {
    try {
        val desired = Triple(blockClipboardHijack, blockHiddenPopups, blockCameraMicStrict)
        synchronized(clientSecurityScriptHandlers) {
            if (clientSecurityScriptStates[webView] == desired && clientSecurityScriptHandlers.containsKey(webView)) {
                return
            }
            clientSecurityScriptHandlers.remove(webView)?.remove()
            val handler = androidx.webkit.WebViewCompat.addDocumentStartJavaScript(
                webView,
                com.example.manager.SecurityGuardEngine.buildClientSecurityScript(
                    blockClipboardHijack = blockClipboardHijack,
                    blockHiddenPopups = blockHiddenPopups,
                    blockCameraMicStrict = blockCameraMicStrict
                ),
                setOf("*")
            )
            clientSecurityScriptHandlers[webView] = handler
            clientSecurityScriptStates[webView] = desired
        }
    } catch (_: Throwable) {}
}

private fun updateWebRtcDocStartScript(
    webView: WebView,
    preventWebRtcLeak: Boolean,
    strictWebRtcMode: Boolean
) {
    try {
        val desired = Pair(preventWebRtcLeak, strictWebRtcMode)
        synchronized(webRtcScriptHandlers) {
            if (webRtcScriptStates[webView] == desired) {
                if (!preventWebRtcLeak || webRtcScriptHandlers.containsKey(webView)) {
                    return
                }
            }
            webRtcScriptHandlers.remove(webView)?.remove()
            if (preventWebRtcLeak) {
                val script = com.example.manager.SecurityGuardEngine.buildWebRtcProtectionScript(
                    preventWebRtcLeak = true,
                    strictWebRtcMode = strictWebRtcMode
                )
                if (script.isNotEmpty()) {
                    val handler = androidx.webkit.WebViewCompat.addDocumentStartJavaScript(
                        webView,
                        script,
                        setOf("*")
                    )
                    webRtcScriptHandlers[webView] = handler
                }
            }
            webRtcScriptStates[webView] = desired
        }
    } catch (_: Throwable) {}
}

internal fun buildBackgroundPlaybackSyncScript(enabled: Boolean): String = """
(function() {
    try {
        window.__alexBgPlaybackEnabled = $enabled;
        if (!$enabled) {
            window.__alexBgTransitionUntil = 0;
            window.__alexHasActiveMedia = false;
            document.querySelectorAll('video, audio').forEach(function(v) {
                v.__alexKeepPlaying = false;
            });
        }
    } catch (e) {}
})();
""".trimIndent()

internal fun buildBackgroundTransitionResumeScript(): String = """
(function() {
    try {
        window.__alexAppInBackground = true;
        if (typeof window.__alexSyncDolbyBackgroundState === 'function') {
            window.__alexSyncDolbyBackgroundState(true);
        }
        if (window.__alexBgPlaybackEnabled !== true) return;
        window.__alexBgTransitionUntil = Date.now() + 1200;
        document.querySelectorAll('video, audio').forEach(function(v) {
            if (v.__alexKeepPlaying && v.paused && !v.ended && window.__alexExplicitMediaPause !== true) {
                var p = v.play();
                if (p && typeof p.catch === 'function') p.catch(function() {});
            }
        });
    } catch (e) {}
})();
""".trimIndent()

internal fun buildAppForegroundResumeScript(): String = """
(function() {
    try {
        window.__alexAppInBackground = false;
        if (typeof window.__alexSyncDolbyBackgroundState === 'function') {
            window.__alexSyncDolbyBackgroundState(false);
        }
    } catch (e) {}
})();
""".trimIndent()

internal fun buildBackgroundPlaybackDocStartScript(enabled: Boolean = true): String = """
(function() {
    window.__alexBgPlaybackEnabled = $enabled;
    if (!$enabled) {
        window.__alexBgTransitionUntil = 0;
        window.__alexHasActiveMedia = false;
        try {
            document.querySelectorAll('video, audio').forEach(function(v) {
                v.__alexKeepPlaying = false;
            });
        } catch (e) {}
    }
    if (window.__alexBgVisibilitySpoofed) return;
    window.__alexBgVisibilitySpoofed = true;
    window.__alexHasActiveMedia = false;
    window.__alexMediaGraceUntil = 0;
    try {
        var docProto = (typeof Document !== 'undefined' && Document.prototype) ? Document.prototype : null;
        var origVisDesc = docProto ? Object.getOwnPropertyDescriptor(docProto, 'visibilityState') : null;
        var origWebkitVisDesc = docProto ? Object.getOwnPropertyDescriptor(docProto, 'webkitVisibilityState') : null;
        var origHiddenDesc = docProto ? Object.getOwnPropertyDescriptor(docProto, 'hidden') : null;
        var origWebkitHiddenDesc = docProto ? Object.getOwnPropertyDescriptor(docProto, 'webkitHidden') : null;
        var origHasFocus = (docProto && typeof docProto.hasFocus === 'function')
            ? docProto.hasFocus
            : (typeof document.hasFocus === 'function' ? document.hasFocus : null);

        // Only spoof page visibility when background playback is enabled AND media is actively playing
        // (or during a brief track-switch / transition window), so idle tabs pause timers/observers and save battery.
        var shouldSpoofVisibility = function() {
            if (window.__alexBgPlaybackEnabled === true) {
                if (window.__alexHasActiveMedia === true) return true;
                var now = Date.now();
                if (typeof window.__alexBgTransitionUntil === 'number' && now < window.__alexBgTransitionUntil) return true;
                return typeof window.__alexMediaGraceUntil === 'number' && now < window.__alexMediaGraceUntil;
            }
            return false;
        };
        var refreshHasActiveMedia = function() {
            try {
                var list = document.querySelectorAll('video, audio');
                for (var i = 0; i < list.length; i++) {
                    var m = list[i];
                    if (m && !m.paused && !m.ended) {
                        window.__alexHasActiveMedia = true;
                        return;
                    }
                }
            } catch (e) {}
            window.__alexHasActiveMedia = false;
        };

        var makeVisibleDesc = function(origDesc) {
            return {
                get: function() {
                    if (shouldSpoofVisibility()) return 'visible';
                    if (origDesc && typeof origDesc.get === 'function') return origDesc.get.call(this);
                    return 'visible';
                },
                configurable: true
            };
        };
        var makeHiddenDesc = function(origDesc) {
            return {
                get: function() {
                    if (shouldSpoofVisibility()) return false;
                    if (origDesc && typeof origDesc.get === 'function') return origDesc.get.call(this);
                    return false;
                },
                configurable: true
            };
        };
        var visDesc = makeVisibleDesc(origVisDesc);
        var webkitVisDesc = makeVisibleDesc(origWebkitVisDesc);
        var hiddenDesc = makeHiddenDesc(origHiddenDesc);
        var webkitHiddenDesc = makeHiddenDesc(origWebkitHiddenDesc);

        Object.defineProperty(document, 'visibilityState', visDesc);
        Object.defineProperty(document, 'webkitVisibilityState', webkitVisDesc);
        Object.defineProperty(document, 'hidden', hiddenDesc);
        Object.defineProperty(document, 'webkitHidden', webkitHiddenDesc);
        if (docProto) {
            try {
                Object.defineProperty(docProto, 'visibilityState', visDesc);
                Object.defineProperty(docProto, 'webkitVisibilityState', webkitVisDesc);
                Object.defineProperty(docProto, 'hidden', hiddenDesc);
                Object.defineProperty(docProto, 'webkitHidden', webkitHiddenDesc);
            } catch (e) {}
        }
        var wrappedHasFocus = function() {
            if (shouldSpoofVisibility()) return true;
            return origHasFocus ? origHasFocus.call(this) : true;
        };
        document.hasFocus = wrappedHasFocus;
        if (docProto) {
            try { docProto.hasFocus = wrappedHasFocus; } catch (e) {}
        }

        var blockBgEvent = function(e) {
            if (shouldSpoofVisibility() && e) {
                e.stopImmediatePropagation();
                e.stopPropagation();
            }
        };
        ['visibilitychange', 'webkitvisibilitychange', 'mozvisibilitychange', 'pagehide', 'freeze'].forEach(function(evt) {
            window.addEventListener(evt, blockBgEvent, true);
            document.addEventListener(evt, blockBgEvent, true);
        });

        window.addEventListener('blur', function(e) {
            if (shouldSpoofVisibility() && (!e || e.target === window || e.target === document)) {
                e.stopImmediatePropagation();
            }
        }, true);

        var isInputElement = function(el) {
            if (!el) return false;
            var tag = (el.tagName || '').toUpperCase();
            return tag === 'INPUT' || tag === 'TEXTAREA' || !!el.isContentEditable;
        };
        var markActivity = function() {
            try { window._lact = Date.now(); } catch (err) {}
        };
        ['pointerdown', 'touchstart', 'touchend', 'mousedown', 'keydown', 'click'].forEach(function(evt) {
            window.addEventListener(evt, markActivity, true);
        });

        // Prevent YouTube player relayout/stutter when soft keyboard (IME) opens
        if (location.hostname.indexOf('youtube.com') !== -1 || location.hostname.indexOf('youtu.be') !== -1) {
            window.addEventListener('resize', function(e) {
                if (isInputElement(document.activeElement)) {
                    e.stopImmediatePropagation();
                }
            }, true);
            if (window.visualViewport) {
                window.visualViewport.addEventListener('resize', function(e) {
                    if (isInputElement(document.activeElement)) {
                        e.stopImmediatePropagation();
                    }
                }, true);
            }
            setInterval(function() {
                if (window.__alexBgPlaybackEnabled === true && window.__alexHasActiveMedia === true) {
                    try {
                        window._lact = Date.now();
                        // Dismiss YouTube's "Video paused. Continue watching?" idle modal in background playback.
                        var confirmBtn = document.querySelector(
                            'yt-confirm-dialog-renderer #confirm-button button, ' +
                            'yt-confirm-dialog-renderer #confirm-button, ' +
                            'tp-yt-paper-dialog yt-button-renderer#confirm-button'
                        );
                        if (confirmBtn && confirmBtn.offsetParent !== null) {
                            confirmBtn.click();
                        }
                    } catch (e) {}
                }
            }, 25000);
        }

        // Track active media state; keep a 12s grace window on track-end/buffering so playlists auto-advance in background.
        document.addEventListener('play', function(e) {
            var v = e && e.target;
            if (v && (v.tagName === 'VIDEO' || v.tagName === 'AUDIO')) {
                window.__alexExplicitMediaPause = false;
                window.__alexHasActiveMedia = true;
                window.__alexMediaGraceUntil = 0;
                v.__alexKeepPlaying = true;
            }
        }, true);
        document.addEventListener('playing', function(e) {
            var v = e && e.target;
            if (v && (v.tagName === 'VIDEO' || v.tagName === 'AUDIO')) {
                window.__alexExplicitMediaPause = false;
                window.__alexHasActiveMedia = true;
                window.__alexMediaGraceUntil = 0;
                v.__alexKeepPlaying = true;
            }
        }, true);
        document.addEventListener('waiting', function(e) {
            var v = e && e.target;
            if (v && (v.tagName === 'VIDEO' || v.tagName === 'AUDIO') && v.__alexKeepPlaying && window.__alexExplicitMediaPause !== true) {
                window.__alexMediaGraceUntil = Date.now() + 12000;
            }
        }, true);
        document.addEventListener('ended', function(e) {
            var v = e && e.target;
            if (v && (v.tagName === 'VIDEO' || v.tagName === 'AUDIO')) {
                if (window.__alexBgPlaybackEnabled === true && v.__alexKeepPlaying && window.__alexExplicitMediaPause !== true) {
                    window.__alexMediaGraceUntil = Date.now() + 12000;
                }
                v.__alexKeepPlaying = false;
                refreshHasActiveMedia();
            }
        }, true);
        document.addEventListener('pause', function(e) {
            var v = e && e.target;
            if (!v || (v.tagName !== 'VIDEO' && v.tagName !== 'AUDIO')) return;
            if (v.ended || window.__alexExplicitMediaPause === true) {
                if (window.__alexExplicitMediaPause === true) {
                    window.__alexMediaGraceUntil = 0;
                }
                v.__alexKeepPlaying = false;
                window.__alexExplicitMediaPause = false;
                refreshHasActiveMedia();
                return;
            }
            var inBgTransition = window.__alexBgPlaybackEnabled === true &&
                typeof window.__alexBgTransitionUntil === 'number' &&
                Date.now() < window.__alexBgTransitionUntil;
            if (inBgTransition && v.__alexKeepPlaying && v.readyState >= 2) {
                setTimeout(function() {
                    try {
                        if (v.paused && !v.ended && v.__alexKeepPlaying &&
                            window.__alexBgPlaybackEnabled === true &&
                            window.__alexExplicitMediaPause !== true) {
                            var p = v.play();
                            if (p && typeof p.catch === 'function') p.catch(function(){});
                        }
                    } catch (err) {}
                }, 60);
                return;
            }
            v.__alexKeepPlaying = false;
            refreshHasActiveMedia();
        }, true);
    } catch(e) {}
})();
""".trimIndent()

private fun resolveCookieManagerForTab(webView: WebView, isPrivate: Boolean): CookieManager {
    if (isPrivate && androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.MULTI_PROFILE)) {
        try {
            return androidx.webkit.ProfileStore.getInstance()
                .getOrCreateProfile(com.example.manager.SecurityGuardEngine.INCOGNITO_WEBVIEW_PROFILE_NAME)
                .cookieManager
        } catch (_: Throwable) {}
    }
    return CookieManager.getInstance()
}

fun WebView.safeDestroy() {
    try {
        (this.context as? android.content.MutableContextWrapper)?.let { wrapper ->
            wrapper.baseContext = wrapper.baseContext.applicationContext ?: wrapper.baseContext
        }
        handler?.removeCallbacksAndMessages(null)
        stopLoading()
        onPause()
        clearHistory()
        setDownloadListener(null)
        setOnCreateContextMenuListener(null)
        NativeMessageBridge.removeAll(this)
        com.example.manager.DocumentStartCosmetics.remove(this)
        com.example.manager.DolbyMediaEngine.clearWebViewCache(this)
        synchronized(fileChooserCallbacks) {
            fileChooserCallbacks.remove(this)
        }
        synchronized(bgPlaybackScriptHandlers) {
            bgPlaybackScriptHandlers.remove(this)?.remove()
            bgPlaybackScriptStates.remove(this)
        }
        synchronized(clientSecurityScriptHandlers) {
            clientSecurityScriptHandlers.remove(this)?.remove()
            clientSecurityScriptStates.remove(this)
        }
        synchronized(webRtcScriptHandlers) {
            webRtcScriptHandlers.remove(this)?.remove()
            webRtcScriptStates.remove(this)
        }
        synchronized(desktopCompatScriptHandlers) {
            desktopCompatScriptHandlers.remove(this)?.remove()
            desktopCompatScriptStates.remove(this)
        }
        webChromeClient = null
        webViewClient = WebViewClient()
        removeAllViews()
        (parent as? android.view.ViewGroup)?.removeView(this)
        destroy()
    } catch (e: Exception) {
    } catch (_: Throwable) {
    }
}
