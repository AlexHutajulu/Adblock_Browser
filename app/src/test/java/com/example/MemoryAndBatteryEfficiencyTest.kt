package com.example

import android.app.Activity
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.webkit.WebView
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.example.manager.BackgroundMediaController
import com.example.manager.BrowserExtensionManager
import com.example.manager.DolbyAtmosProfile
import com.example.manager.DolbyMediaEngine
import com.example.manager.DolbyVisionMode
import com.example.manager.FaviconStore
import com.example.ui.components.buildBackgroundPlaybackDocStartScript
import com.example.ui.components.buildBackgroundPlaybackSyncScript
import com.example.ui.viewmodel.BrowserViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MemoryAndBatteryEfficiencyTest {

    private fun findJavaRoot(): File {
        val candidates = listOf(
            File("src/main/java"),
            File("app/src/main/java"),
            File("../app/src/main/java")
        )
        return candidates.firstOrNull { it.exists() } ?: File("app/src/main/java")
    }

    @Before
    fun resetMediaStateBefore() {
        BackgroundMediaController.clearSession(
            ApplicationProvider.getApplicationContext(),
            onlyIfPrivate = false
        )
    }

    @After
    fun resetMediaStateAfter() {
        BackgroundMediaController.clearSession(
            ApplicationProvider.getApplicationContext(),
            onlyIfPrivate = false
        )
    }

    @Test
    fun mainActivityPausesIdleBrowserEvenWhenBackgroundPlaybackSettingIsEnabled() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val viewModel = ViewModelProvider(activity)[BrowserViewModel::class.java]

        // Default backgroundPlaybackEnabled is true, but no tab is playing audio
        viewModel.setBackgroundPlaybackEnabled(true)
        assertFalse(viewModel.tabs.value.any { it.isPlayingAudio })

        controller.pause().stop()
        assertTrue(
            "Idle browser with no playing media must enter paused state on background to save battery",
            viewModel.isAppPaused.value
        )

        // Resume and simulate active audio playback: now background playback MUST stay awake
        controller.start().resume()
        assertFalse(viewModel.isAppPaused.value)
        val activeTabId = viewModel.activeTabId.value
        viewModel.updateTabPlayingAudio(activeTabId, true)

        controller.pause().stop()
        assertFalse(
            "Browser with active audio playback and backgroundPlaybackEnabled=true must stay active in background",
            viewModel.isAppPaused.value
        )

        // Cleanup
        viewModel.updateTabPlayingAudio(activeTabId, false)
        controller.destroy()
    }

    @Test
    fun mainActivityOnDestroyDetachesActivityContextFromPooledWebViews() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val viewModel = ViewModelProvider(activity)[BrowserViewModel::class.java]

        val wrappedCtx = MutableContextWrapper(activity)
        val dummyWebView = WebView(wrappedCtx)
        val testTabId = "leak-check-tab"
        viewModel.webViewPool[testTabId] = dummyWebView

        // Simulate Activity destruction (e.g., configuration change or finish)
        controller.pause().stop().destroy()

        assertNotSame(
            "Pooled WebView MutableContextWrapper must never retain a destroyed Activity reference",
            activity,
            wrappedCtx.baseContext
        )
        assertEquals(activity.applicationContext, wrappedCtx.baseContext)
        viewModel.webViewPool.remove(testTabId)
    }

    @Test
    fun backgroundPlaybackScriptSpoofsVisibilityOnlyWhenMediaIsActive() {
        val script = buildBackgroundPlaybackDocStartScript(enabled = true)
        assertTrue(
            "Visibility spoofing must be gated on shouldSpoofVisibility() / __alexHasActiveMedia",
            script.contains("shouldSpoofVisibility()") && script.contains("__alexHasActiveMedia")
        )
        assertTrue(
            "YouTube keepalive interval must skip when no media is active",
            script.contains("window.__alexBgPlaybackEnabled === true && window.__alexHasActiveMedia === true")
        )
        assertTrue(
            "BackgroundPlaybackPauseTest invariant must remain satisfied",
            script.contains("if (window.__alexBgPlaybackEnabled === true)")
        )

        val syncOff = buildBackgroundPlaybackSyncScript(enabled = false)
        assertTrue(syncOff.contains("window.__alexHasActiveMedia = false;"))
    }

    @Test
    fun sponsorSkipExtensionDoesNotUseBusyPollingSetInterval() {
        val sponsorExt = BrowserExtensionManager.BUILT_IN_EXTENSIONS.first { it.id == "ext_sponsor_skip" }
        assertFalse(
            "SponsorBlock extension must not run a 450ms busy-polling setInterval loop",
            sponsorExt.jsCode.contains("setInterval(")
        )
        assertTrue(
            "SponsorBlock extension should use event-driven MutationObserver with hidden check",
            sponsorExt.jsCode.contains("MutationObserver") && sponsorExt.jsCode.contains("document.hidden")
        )
    }

    @Test
    fun faviconAndMediaCachesRespectTrimMemory() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FaviconStore.init(context)
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        FaviconStore.put("https://private-trim-test.example", bmp, isPrivate = true)
        assertTrue(FaviconStore.get("private-trim-test.example") != null)

        FaviconStore.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertNull(
            "Private favicon cache must be evicted under memory pressure",
            FaviconStore.get("private-trim-test.example")
        )
        BackgroundMediaController.trimMemory()
    }

    @Test
    fun dolbySyncSkipsRedundantEvaluationsAndReleasesNativeEffectsCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val evalCount = java.util.concurrent.atomic.AtomicInteger(0)
        val countingWebView = object : WebView(context) {
            override fun evaluateJavascript(script: String, resultCallback: android.webkit.ValueCallback<String>?) {
                evalCount.incrementAndGet()
            }
        }

        // When both Atmos and Vision are OFF and never enabled, 0 JS evaluations should occur
        DolbyMediaEngine.syncWebViewDolbyState(
            webView = countingWebView,
            atmosEnabled = false,
            atmosProfile = DolbyAtmosProfile.DYNAMIC,
            visionEnabled = false,
            visionMode = DolbyVisionMode.VIVID
        )
        assertEquals("Disabled Dolby effects must not compile/eval JS unnecessarily", 0, evalCount.get())

        // Enabling Vision triggers 1 eval; repeating identical state triggers 0 additional evals
        DolbyMediaEngine.syncWebViewDolbyState(
            webView = countingWebView,
            atmosEnabled = false,
            atmosProfile = DolbyAtmosProfile.DYNAMIC,
            visionEnabled = true,
            visionMode = DolbyVisionMode.VIVID
        )
        assertEquals(1, evalCount.get())

        DolbyMediaEngine.syncWebViewDolbyState(
            webView = countingWebView,
            atmosEnabled = false,
            atmosProfile = DolbyAtmosProfile.DYNAMIC,
            visionEnabled = true,
            visionMode = DolbyVisionMode.VIVID
        )
        assertEquals("Duplicate Dolby state must be deduplicated per WebView", 1, evalCount.get())

        // Turning Vision OFF after it was ON must run 1 teardown eval; a subsequent OFF sync must run 0
        DolbyMediaEngine.syncWebViewDolbyState(
            webView = countingWebView,
            atmosEnabled = false,
            atmosProfile = DolbyAtmosProfile.DYNAMIC,
            visionEnabled = false,
            visionMode = DolbyVisionMode.VIVID
        )
        assertEquals("Turning Dolby OFF after being ON must evaluate teardown JS once", 2, evalCount.get())

        DolbyMediaEngine.syncWebViewDolbyState(
            webView = countingWebView,
            atmosEnabled = false,
            atmosProfile = DolbyAtmosProfile.DYNAMIC,
            visionEnabled = false,
            visionMode = DolbyVisionMode.VIVID
        )
        assertEquals("Subsequent OFF syncs must not evaluate JS again", 2, evalCount.get())

        DolbyMediaEngine.clearWebViewCache(countingWebView)
        DolbyMediaEngine.releaseNativeEffects()
    }

    @Test
    fun sourceGuardsVerifyMemoryLeakAndBatteryFixesRemainIntact() {
        val javaRoot = findJavaRoot()
        val customWebViewSource = File(javaRoot, "com/example/ui/components/CustomWebView.kt").readText()
        val passwordVaultSource = File(javaRoot, "com/example/manager/PasswordVaultManager.kt").readText()
        val viewModelSource = File(javaRoot, "com/example/ui/viewmodel/BrowserViewModel.kt").readText()
        val browserScreenSource = File(javaRoot, "com/example/ui/screens/BrowserScreen.kt").readText()

        assertTrue(
            "CustomWebView must detach MutableContextWrapper and fileChooserCallbacks in DisposableEffect",
            customWebViewSource.contains("DisposableEffect(tab.id, context, onFileChooser)") &&
                customWebViewSource.contains("fileChooserCallbacks.remove(wv)")
        )
        assertTrue(
            "CustomWebView safeDestroy must clear pending handler callbacks and listeners",
            customWebViewSource.contains("handler?.removeCallbacksAndMessages(null)") &&
                customWebViewSource.contains("DocumentStartCosmetics.remove(this)") &&
                customWebViewSource.contains("DolbyMediaEngine.clearWebViewCache(this)")
        )
        val safeDestroyBody = customWebViewSource.substringAfter("fun WebView.safeDestroy()")
        assertFalse(
            "WebView.safeDestroy must not call loadUrl(\"about:blank\") before destroy (prevents re-entrant Chromium native crash)",
            safeDestroyBody.contains("loadUrl(\"about:blank\")")
        )
        assertTrue(
            "onCreateWindow popup cleanup must defer safeDestroy via mainHandler to avoid re-entrant Chromium crash and detached View.post leak",
            customWebViewSource.contains("mainHandler.post { viewToDestroy.safeDestroy() }") &&
                customWebViewSource.contains("mainHandler.postDelayed(cleanupTask, 8000L)") &&
                customWebViewSource.contains("timeoutRunnable?.let { mainHandler.removeCallbacks(it) }")
        )
        assertTrue(
            "PasswordVaultManager clipboard auto-clear must use applicationContext",
            passwordVaultSource.contains("val appContext = context.applicationContext ?: context")
        )
        assertTrue(
            "BrowserViewModel.onCleared must destroy remaining pooled WebViews and release Dolby effects",
            viewModelSource.contains("DolbyMediaEngine.releaseNativeEffects()") &&
                viewModelSource.contains("exitVideoFullscreenCallback = null")
        )
        assertTrue(
            "BrowserScreen must not keep idle non-audio tabs awake solely because backgroundPlaybackEnabled is true",
            browserScreenSource.contains("val keepAlive = (backgroundPlaybackEnabled && tabObj?.isPlayingAudio == true)")
        )
        val mainActivitySource = File(javaRoot, "com/example/MainActivity.kt").readText()
        assertFalse(
            "MainActivity must not run ScreenCaptureGuard.applyToActivity inside a per-recomposition SideEffect",
            mainActivitySource.contains("SideEffect {")
        )
        assertTrue(
            "MainActivity must flush debounced tab persistence onStop",
            mainActivitySource.contains("viewModel.flushTabPersistenceNow()")
        )
    }

    @Test
    fun redundantTabUpdatesSkipListReallocationAndFaviconMemoryLookupWorks() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val viewModel = ViewModelProvider(activity)[BrowserViewModel::class.java]

        val tabId = viewModel.activeTabId.value
        viewModel.updateTabProgress(tabId, 50)
        viewModel.updateTabLoading(tabId, true)
        viewModel.updateTabNavigation(tabId, canBack = true, canForward = false)
        val snapshotBefore = viewModel.tabs.value

        // Calling with identical values must NOT allocate a new list or trigger Compose recomposition
        viewModel.updateTabProgress(tabId, 50)
        viewModel.updateTabLoading(tabId, true)
        viewModel.updateTabNavigation(tabId, canBack = true, canForward = false)
        viewModel.updateTabPlayingAudio(tabId, false)

        assertTrue(
            "Identical tab state updates must keep the exact same List instance to avoid Compose recomposition storms",
            snapshotBefore === viewModel.tabs.value
        )

        // Memory-only favicon lookup returns cached bitmap synchronously without disk I/O
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        FaviconStore.put("https://mem-fast.example", bmp, isPrivate = true)
        assertTrue(FaviconStore.getMemoryCached("mem-fast.example") != null)
        assertNull(FaviconStore.getMemoryCached("never-seen-host.example"))

        viewModel.flushTabPersistenceNow()
        controller.pause().stop().destroy()
    }

    @Test
    fun visualBugFixesForHomeHistoryChromeWebStoreDesktopAndVaultFabAreInPlace() {
        val desktopScript = com.example.ui.components.buildDesktopCompatDocStartScript(
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"
        )
        assertTrue(desktopScript.contains("mobile: false"))
        assertTrue(desktopScript.contains("platform: 'Linux'"))
        assertTrue(desktopScript.contains("Linux x86_64"))
        assertTrue(desktopScript.contains("chromewebstore.google.com"))
        assertTrue(desktopScript.contains("maxTouchPoints"))

        val javaRoot = findJavaRoot()
        val homeSource = File(javaRoot, "com/example/ui/screens/HomeScreen.kt").readText()
        assertTrue(
            "HomeScreen must apply navigationBarsPadding so bottom history items are not clipped",
            homeSource.contains(".navigationBarsPadding()")
        )
        assertTrue(
            "HomeScreen must deduplicate recent history entries by URL",
            homeSource.contains(".distinctBy { it.url.trim().trimEnd('/').lowercase() }")
        )

        val vaultSource = File(javaRoot, "com/example/ui/components/PasswordVaultDialog.kt").readText()
        assertTrue(
            "PasswordVaultDialog must use decorFitsSystemWindows = true and navigationBarsPadding on FAB",
            vaultSource.contains("decorFitsSystemWindows = true") &&
                vaultSource.contains(".navigationBarsPadding()")
        )

        val customWebViewSource = File(javaRoot, "com/example/ui/components/CustomWebView.kt").readText()
        assertTrue(
            "CustomWebView must configure UserAgentMetadata Client Hints for desktop mode",
            customWebViewSource.contains("WebSettingsCompat.setUserAgentMetadata") &&
                customWebViewSource.contains("USER_AGENT_METADATA")
        )
        assertTrue(
            "CustomWebView doUpdateVisitedHistory must sync SPA URLs for Chrome Web Store detail detection",
            customWebViewSource.contains("currentPageUrlRef.set(url)") &&
                customWebViewSource.contains("installChromeStoreExtension")
        )
        assertTrue(
            "NativeMessageBridge must expose installChromeStoreExtension for direct 1-click store installs",
            com.example.ui.components.NativeMessageBridge.SHIM_JS.contains("installChromeStoreExtension:")
        )
        assertTrue(
            "Desktop compat script must hook Chrome Web Store Add-to-Chrome clicks directly",
            desktopScript.contains("add to chrome") &&
                desktopScript.contains("tambahkan ke chrome") &&
                desktopScript.contains("installChromeStoreExtension(extId)")
        )
        val browserScreenSource = File(javaRoot, "com/example/ui/screens/BrowserScreen.kt").readText()
        assertTrue(
            "DesktopBrowserLayout must also render ChromeWebStoreInstallBanner",
            browserScreenSource.contains("detectedDesktopStoreExtId")
        )
    }

    @Test
    fun backgroundMediaForegroundServiceAndHyperIslandKeepAliveAreConfigured() {
        val javaRoot = findJavaRoot()
        val manifestFile = File(javaRoot.parentFile, "AndroidManifest.xml")
        val manifest = manifestFile.readText()
        assertTrue(
            "AndroidManifest must declare FOREGROUND_SERVICE permission",
            manifest.contains("android.permission.FOREGROUND_SERVICE")
        )
        assertTrue(
            "AndroidManifest must declare FOREGROUND_SERVICE_MEDIA_PLAYBACK permission",
            manifest.contains("android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK")
        )
        assertTrue(
            "AndroidManifest must declare WAKE_LOCK permission",
            manifest.contains("android.permission.WAKE_LOCK")
        )
        assertTrue(
            "TabPersistenceService must declare foregroundServiceType=mediaPlayback",
            manifest.contains("android:foregroundServiceType=\"mediaPlayback\"")
        )

        val serviceSource = File(javaRoot, "com/example/manager/TabPersistenceService.kt").readText()
        assertTrue(
            "TabPersistenceService must promote to FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK",
            serviceSource.contains("FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK") &&
                serviceSource.contains("startForegroundService(intent)")
        )
        assertTrue(
            "TabPersistenceService must acquire bounded PARTIAL_WAKE_LOCK while playing and release on demote",
            serviceSource.contains("PARTIAL_WAKE_LOCK") &&
                serviceSource.contains("demoteForegroundMedia")
        )

        val bgScript = buildBackgroundPlaybackDocStartScript(enabled = true)
        assertTrue(
            "Background playback script must include track-switch grace window and YouTube idle dialog dismissal",
            bgScript.contains("__alexMediaGraceUntil") &&
                bgScript.contains("yt-confirm-dialog-renderer")
        )

        // Verify grace window vs explicit pause semantics
        val context = ApplicationProvider.getApplicationContext<Context>()
        BackgroundMediaController.clearSession(context, onlyIfPrivate = false)
        assertFalse(BackgroundMediaController.isPlayingOrInTransitionGrace())
        BackgroundMediaController.play(context)
        assertTrue(BackgroundMediaController.isPlayingOrInTransitionGrace())
        BackgroundMediaController.pause(context)
        assertFalse(
            "Explicit user pause must immediately end background keep-alive grace",
            BackgroundMediaController.isPlayingOrInTransitionGrace()
        )
    }

    @Test
    fun thermalOptimizationsPreventLayoutThrashingPerRequestCryptoAndIdleTabMounting() {
        val visualKiller = com.yourbrowser.adblock.AdBlockWebViewClient.buildVisualAdKiller(aggressive = true)
        assertFalse(
            "VisualAdKiller must not blindly scan all div/section/aside nodes on every mutation",
            visualKiller.contains("document.querySelectorAll('div,section,aside')")
        )
        assertTrue(
            "VisualAdKiller must bound per-sweep candidates and check cheap text match before layout queries",
            visualKiller.contains("MAX_SCAN_PER_SWEEP") &&
                visualKiller.contains("hasGambling(el)&&isIAB(el)") &&
                visualKiller.contains("new WeakSet()")
        )

        val ruleSet = com.example.manager.AbpRuleEngine.build(
            sequenceOf(
                "||ads.example.com/banner.js",
                "@@||safe.example.com/analytics.js",
                "||forced.example.com/script.js\$important",
                "@@||forced.example.com/script.js"
            )
        )
        val blockedEval = ruleSet.evaluateRequest(
            "https://ads.example.com/banner.js",
            "news.example.org",
            com.example.manager.AbpRuleEngine.ResourceType.SCRIPT
        )
        assertTrue("Domain-indexed block rule must match", blockedEval.blockMatch != null)
        assertFalse(blockedEval.explicitlyAllowed)

        val allowedEval = ruleSet.evaluateRequest(
            "https://safe.example.com/analytics.js",
            "news.example.org",
            com.example.manager.AbpRuleEngine.ResourceType.SCRIPT
        )
        assertNull("Allow rule must prevent blocking", allowedEval.blockMatch)
        assertTrue("Allow rule flag must be preserved in single-pass evaluation", allowedEval.explicitlyAllowed)

        val importantEval = ruleSet.evaluateRequest(
            "https://forced.example.com/script.js",
            "news.example.org",
            com.example.manager.AbpRuleEngine.ResourceType.SCRIPT
        )
        assertTrue("\$important rule must still override @@ allow rule", importantEval.blockMatch != null)

        assertTrue(com.yourbrowser.adblock.HeuristicsEngine.isGamblingHost("promo.slotgacor.net"))
        assertTrue(com.yourbrowser.adblock.HeuristicsEngine.isGamblingHost("bet88-login.example.com"))
        assertTrue(com.yourbrowser.adblock.HeuristicsEngine.isGamblingHost("go.daftar-slot.org"))
        assertFalse(com.yourbrowser.adblock.HeuristicsEngine.isGamblingHost("news.google.com"))

        val dolbyScript = DolbyMediaEngine.buildWebViewDolbyEngineScript(
            atmosEnabled = true,
            atmosProfile = com.example.manager.DolbyAtmosProfile.MUSIC,
            visionEnabled = true,
            visionMode = com.example.manager.DolbyVisionMode.VIVID
        )
        assertTrue(
            "Dolby Vision script must disable GPU CSS video filter when app is in background",
            dolbyScript.contains("__alexSyncDolbyBackgroundState") &&
                dolbyScript.contains("!inBg && !document.hidden")
        )

        val javaRoot = findJavaRoot()
        val settingsSource = File(javaRoot, "com/example/manager/SettingsManager.kt").readText()
        assertTrue(
            "SettingsManager must debounce encrypted counter writes instead of encrypting on every blocked request",
            settingsSource.contains("scheduleDebouncedCounterFlush") &&
                settingsSource.contains("fun flushPendingCountersNow()")
        )
        val mainActivitySource = File(javaRoot, "com/example/MainActivity.kt").readText()
        assertTrue(
            "MainActivity must flush debounced blocked-stat counters onStop",
            mainActivitySource.contains("viewModel.flushPendingStatsNow()")
        )
        val browserScreenSource = File(javaRoot, "com/example/ui/screens/BrowserScreen.kt").readText()
        assertFalse(
            "BrowserScreen must not keep every pooled WebView mounted simultaneously in Compose",
            browserScreenSource.contains("webViewPool.containsKey(tabItem.id)")
        )
    }
}
