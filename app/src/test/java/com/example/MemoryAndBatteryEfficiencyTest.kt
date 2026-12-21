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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
}
