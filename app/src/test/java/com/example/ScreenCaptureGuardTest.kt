package com.example

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.example.manager.ScreenCaptureGuard
import com.example.manager.SettingsManager
import com.example.ui.viewmodel.BrowserViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScreenCaptureGuardTest {

    private fun findJavaRoot(): File {
        val candidates = listOf(
            File("src/main/java"),
            File("app/src/main/java"),
            File("../app/src/main/java")
        )
        return candidates.firstOrNull { it.exists() } ?: File("app/src/main/java")
    }

    @Test
    fun resolveSecureFlagPolicyNeverFallsBackToInherit() {
        assertTrue(ScreenCaptureGuard.shouldBlockCapture(allowCapture = false))
        assertFalse(ScreenCaptureGuard.shouldBlockCapture(allowCapture = true))
        assertEquals(
            SecureFlagPolicy.SecureOn,
            ScreenCaptureGuard.resolveSecureFlagPolicy(allowCapture = false)
        )
        assertEquals(
            SecureFlagPolicy.SecureOff,
            ScreenCaptureGuard.resolveSecureFlagPolicy(allowCapture = true)
        )
    }

    @Test
    fun whenToggledOnThenOffAtRuntime_flagSecureClearsAndReEnforcesImmediately() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val container = FrameLayout(activity).apply {
            addView(SurfaceView(activity))
        }
        activity.setContentView(container)

        // Default OFF ("Izinkan Tangkapan Layar" = false) -> FLAG_SECURE must be active
        ScreenCaptureGuard.applyToActivity(activity, allowCapture = false)
        assertTrue(
            "FLAG_SECURE must be set on Activity window when allowCapture is false",
            (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        )

        // Turn ON ("Izinkan Tangkapan Layar" = true) -> FLAG_SECURE must be cleared
        ScreenCaptureGuard.applyToActivity(activity, allowCapture = true)
        assertFalse(
            "FLAG_SECURE must be cleared on Activity window when allowCapture is true",
            (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        )

        // Turn OFF again ("Izinkan Tangkapan Layar" = false) -> FLAG_SECURE must be re-enforced immediately
        ScreenCaptureGuard.applyToActivity(activity, allowCapture = false)
        assertTrue(
            "FLAG_SECURE must be immediately re-applied when allowCapture is turned back off",
            (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        )

        // Dialog window enforcement check
        val dialog = Dialog(activity)
        dialog.show()
        ScreenCaptureGuard.applyToWindow(dialog.window, allowCapture = false)
        assertTrue(
            "FLAG_SECURE must be set on Dialog window when allowCapture is false",
            ((dialog.window?.attributes?.flags ?: 0) and WindowManager.LayoutParams.FLAG_SECURE) != 0
        )
        ScreenCaptureGuard.applyToWindow(dialog.window, allowCapture = true)
        assertFalse(
            "FLAG_SECURE must be cleared on Dialog window when allowCapture is true",
            ((dialog.window?.attributes?.flags ?: 0) and WindowManager.LayoutParams.FLAG_SECURE) != 0
        )
        ScreenCaptureGuard.applyToWindow(dialog.window, allowCapture = false)
        assertTrue(
            "FLAG_SECURE must be re-applied on Dialog window when allowCapture is turned off",
            ((dialog.window?.attributes?.flags ?: 0) and WindowManager.LayoutParams.FLAG_SECURE) != 0
        )
        dialog.dismiss()
        controller.pause().stop().destroy()
    }

    @Test
    fun settingsManagerPersistsToggleSynchronouslyAndDefaultsToBlocked() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsManager(context)
        assertFalse("Screenshots must be blocked by default", settings.allowScreenRecording)

        settings.allowScreenRecording = true
        assertTrue(SettingsManager(context).allowScreenRecording)

        settings.allowScreenRecording = false
        assertFalse(SettingsManager(context).allowScreenRecording)
    }

    @Test
    fun mainActivityEnforcesFlagSecureOnLaunchAndLiveViewModelToggle() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        SettingsManager(context).allowScreenRecording = false

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val mainActivity = controller.get()
        val viewModel = ViewModelProvider(mainActivity)[BrowserViewModel::class.java]

        // 1. Cold start with regular tab only (no incognito tab) and DEBUG build: FLAG_SECURE MUST be active!
        assertFalse(viewModel.tabs.value.any { it.isPrivate })
        assertTrue(
            "MainActivity must enforce FLAG_SECURE on cold start when allowScreenRecording is false, even on regular tabs and debug builds",
            (mainActivity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        )

        // 2. Enable allowScreenRecording -> FLAG_SECURE must clear immediately
        viewModel.setAllowScreenRecording(true)
        assertFalse(
            "MainActivity must clear FLAG_SECURE immediately when allowScreenRecording is enabled",
            (mainActivity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        )

        // 3. Disable allowScreenRecording ("saat dimatikan") -> FLAG_SECURE must re-apply immediately
        viewModel.setAllowScreenRecording(false)
        assertTrue(
            "MainActivity must re-apply FLAG_SECURE immediately when allowScreenRecording is turned off",
            (mainActivity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        )

        // 4. Resume / window focus regained must preserve FLAG_SECURE
        mainActivity.onWindowFocusChanged(true)
        assertTrue(
            "MainActivity must keep FLAG_SECURE enforced across window focus changes",
            (mainActivity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        )

        controller.pause().stop().destroy()
    }

    @Test
    fun sourceGuardsPreventDebugOrRegularTabBypassAndInheritFallback() {
        val javaRoot = findJavaRoot()
        val mainActivitySource = File(javaRoot, "com/example/MainActivity.kt").readText()

        assertFalse(
            "MainActivity must never bypass FLAG_SECURE via !BuildConfig.DEBUG",
            mainActivitySource.contains("!BuildConfig.DEBUG")
        )
        assertFalse(
            "MainActivity must never unconditionally clear FLAG_SECURE in onCreate",
            mainActivitySource.contains("window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)")
        )

        javaRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { ktFile ->
                val content = ktFile.readText()
                assertFalse(
                    "Dialog/Popup in ${ktFile.name} must use explicit SecureOn/SecureOff instead of SecureFlagPolicy.Inherit",
                    content.contains("SecureFlagPolicy.Inherit")
                )
            }
    }
}
