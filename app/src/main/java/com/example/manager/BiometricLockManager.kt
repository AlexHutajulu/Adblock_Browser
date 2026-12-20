package com.example.manager

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Biometric & Device-Credential Lock helper scoped strictly to the Password Vault.
 *
 * Uses AndroidX BiometricPrompt:
 * - Android 11+ (API 30+): BIOMETRIC_STRONG or DEVICE_CREDENTIAL
 * - Android 7-10 (API 24-29): BIOMETRIC_WEAK or DEVICE_CREDENTIAL (avoids API 28-29
 *   IllegalArgumentException when combining BIOMETRIC_STRONG with DEVICE_CREDENTIAL).
 */
object BiometricLockManager {

    private const val TAG = "BiometricLockManager"

    enum class BiometricAvailability {
        AVAILABLE,
        NOT_ENROLLED,
        UNAVAILABLE
    }

    internal fun allowedAuthenticatorsForSdk(sdkInt: Int = Build.VERSION.SDK_INT): Int {
        return if (sdkInt >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        }
    }

    fun checkAvailability(context: Context): BiometricAvailability {
        return try {
            val manager = BiometricManager.from(context)
            when (manager.canAuthenticate(allowedAuthenticatorsForSdk())) {
                BiometricManager.BIOMETRIC_SUCCESS -> BiometricAvailability.AVAILABLE
                BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricAvailability.NOT_ENROLLED
                else -> BiometricAvailability.UNAVAILABLE
            }
        } catch (_: Throwable) {
            BiometricAvailability.UNAVAILABLE
        }
    }

    fun findFragmentActivity(context: Context): FragmentActivity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is FragmentActivity) return current
            current = current.baseContext
        }
        return current as? FragmentActivity
    }

    fun authenticateForPasswordVault(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
        onCancelled: () -> Unit = {}
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                super.onAuthenticationSucceeded(result)
                onSuccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                super.onAuthenticationError(errorCode, errString)
                val isUserCancel = errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_CANCELED
                if (isUserCancel) {
                    onCancelled()
                } else {
                    SecurityLogger.logSecurityEvent(
                        type = SecurityLogger.EventType.AUTHENTICATION_FAILED,
                        component = TAG,
                        message = "Password vault biometric authentication error (code=$errorCode)",
                        severity = "WARNING"
                    )
                    onError(errString.toString())
                }
            }

            override fun onAuthenticationFailed() {
                super.onAuthenticationFailed()
                // Framework keeps prompt open for retry; do not dismiss on single failed scan.
            }
        }

        try {
            val prompt = BiometricPrompt(activity, executor, callback)
            val promptInfo = BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setAllowedAuthenticators(allowedAuthenticatorsForSdk())
                .setConfirmationRequired(false)
                .build()
            prompt.authenticate(promptInfo)
        } catch (t: Throwable) {
            SecurityLogger.logSecurityEvent(
                type = SecurityLogger.EventType.AUTHENTICATION_FAILED,
                component = TAG,
                message = "Unable to launch biometric prompt: ${t.message}",
                severity = "WARNING"
            )
            onError(t.message ?: "Biometric prompt unavailable")
        }
    }
}
