package com.example.manager

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.SecureFlagPolicy

/**
 * Provides the active user preference for allowing screenshots and screen recording.
 * Defaults to `false` so standalone or nested overlays remain protected by `FLAG_SECURE`.
 */
val LocalAllowScreenCapture = compositionLocalOf { false }

@Composable
fun rememberScreenCaptureSecurePolicy(
    allowCapture: Boolean = LocalAllowScreenCapture.current
): SecureFlagPolicy = ScreenCaptureGuard.resolveSecureFlagPolicy(allowCapture)

@Composable
fun rememberScreenCapturePopupProperties(
    focusable: Boolean = true,
    allowCapture: Boolean = LocalAllowScreenCapture.current
): PopupProperties = PopupProperties(
    focusable = focusable,
    securePolicy = ScreenCaptureGuard.resolveSecureFlagPolicy(allowCapture)
)

/**
 * Enforces `FLAG_SECURE` directly on the underlying [Window] of an active Compose
 * `Dialog`, `AlertDialog`, or `ModalBottomSheet` so runtime changes apply immediately.
 */
@Composable
fun EnforceDialogWindowCapturePolicy(
    allowCapture: Boolean = LocalAllowScreenCapture.current
) {
    val view = LocalView.current
    SideEffect {
        var parent: ViewParent? = view.parent
        while (parent != null && parent !is DialogWindowProvider) {
            parent = parent.parent
        }
        val dialogWindow = (parent as? DialogWindowProvider)?.window
        if (dialogWindow != null) {
            ScreenCaptureGuard.applyToWindow(
                window = dialogWindow,
                activity = null,
                allowCapture = allowCapture
            )
        }
    }
}

object ScreenCaptureGuard {

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val lastAppliedWindowSecure = java.util.WeakHashMap<Window, Boolean>()

    /**
     * Returns `true` whenever screenshots and screen recording must be blocked.
     * Never bypassed by `BuildConfig.DEBUG` or regular-tab state: turning OFF
     * "Izinkan Tangkapan Layar" (`allowCapture == false`) blocks capture across the entire app.
     */
    fun shouldBlockCapture(allowCapture: Boolean): Boolean = !allowCapture

    fun resolveSecureFlagPolicy(allowCapture: Boolean): SecureFlagPolicy =
        if (shouldBlockCapture(allowCapture)) {
            SecureFlagPolicy.SecureOn
        } else {
            SecureFlagPolicy.SecureOff
        }

    fun findActivity(context: Context?): Activity? {
        var current = context
        var depth = 0
        while (current is ContextWrapper && depth < 16) {
            if (current is Activity) return current
            current = current.baseContext
            depth++
        }
        return current as? Activity
    }

    fun applyToContext(context: Context?, allowCapture: Boolean) {
        findActivity(context)?.let { activity ->
            applyToActivity(activity, allowCapture)
        }
    }

    fun applyToActivity(activity: Activity?, allowCapture: Boolean, force: Boolean = false) {
        if (activity == null) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post {
                if (!activity.isDestroyed) {
                    applyToWindowInternal(activity.window, activity, allowCapture, force)
                }
            }
            return
        }
        applyToWindowInternal(activity.window, activity, allowCapture, force)
    }

    fun applyToWindow(window: Window?, activity: Activity? = null, allowCapture: Boolean, force: Boolean = false) {
        if (window == null) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post {
                applyToWindowInternal(window, activity, allowCapture, force)
            }
            return
        }
        applyToWindowInternal(window, activity, allowCapture, force)
    }

    private fun applyToWindowInternal(
        window: Window?,
        activity: Activity?,
        allowCapture: Boolean,
        force: Boolean = false
    ) {
        if (window == null) return
        val shouldBlock = shouldBlockCapture(allowCapture)
        val wasBlocked = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        val alreadyApplied = synchronized(lastAppliedWindowSecure) {
            lastAppliedWindowSecure[window] == shouldBlock
        }
        // O(1) fast path when FLAG_SECURE and window state already match, avoiding per-frame WindowManager IPC.
        if (!force && wasBlocked == shouldBlock && alreadyApplied) {
            return
        }

        if (shouldBlock) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }

        val currentAttrs = window.attributes
        val isNowBlocked = (currentAttrs.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (isNowBlocked != shouldBlock) {
            val updated = WindowManager.LayoutParams().apply {
                copyFrom(currentAttrs)
                flags = if (shouldBlock) {
                    flags or WindowManager.LayoutParams.FLAG_SECURE
                } else {
                    flags and WindowManager.LayoutParams.FLAG_SECURE.inv()
                }
            }
            window.attributes = updated
        }

        if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                activity.setRecentsScreenshotEnabled(!shouldBlock)
            } catch (_: Throwable) {}
        }

        val decor = window.peekDecorView()
        if (decor != null) {
            syncSurfaceViewsSecure(decor, shouldBlock)
            if (decor.isAttachedToWindow) {
                val wm = activity?.windowManager
                    ?: (window.context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)
                try {
                    wm?.updateViewLayout(decor, window.attributes)
                } catch (_: Throwable) {}
                if (wasBlocked != shouldBlock) {
                    decor.invalidate()
                    decor.postInvalidateOnAnimation()
                    decor.requestLayout()
                }
            }
        }
        synchronized(lastAppliedWindowSecure) {
            lastAppliedWindowSecure[window] = shouldBlock
        }
    }

    fun syncSurfaceViewsSecure(root: View?, secure: Boolean) {
        if (root == null) return
        if (root is SurfaceView) {
            try {
                root.setSecure(secure)
            } catch (_: Throwable) {}
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                syncSurfaceViewsSecure(root.getChildAt(i), secure)
            }
        }
    }
}
