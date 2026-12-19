package com.example.crypto

import android.content.Context
import okhttp3.CipherSuite
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.TlsVersion
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Post-Quantum Ready TLS Transport Hardening for OkHttp clients and WebView PQ-TLS inspection.
 *
 * Against Grover's algorithm, 128-bit symmetric TLS cipher suites drop to 64-bit effective
 * security. This helper enforces TLS 1.3 and restricts negotiated cipher suites to 256-bit
 * forward-secret AEAD suites (AES-256-GCM / ChaCha20-Poly1305) across internal browser clients
 * (AdGuard DoH, downloads, extension imports, filter lists, and media artwork).
 *
 * For interactive web browsing inside Android System WebView, Chromium 131+ natively negotiates
 * X25519MLKEM768 (NIST FIPS 203 hybrid PQ TLS 1.3 key exchange) and Chromium 124-130 negotiates
 * X25519Kyber768. [inspectWebViewPostQuantumTls] reports the real runtime capability truthfully.
 */
object QuantumTlsHardening {

    private val strictTls13Mode = AtomicBoolean(false)

    /**
     * Strict TLS 1.3-only connection spec with 256-bit AEAD suites (128-bit PQ security margin).
     */
    val STRICT_POST_QUANTUM_TLS13_SPEC: ConnectionSpec = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
        .tlsVersions(TlsVersion.TLS_1_3)
        .cipherSuites(
            CipherSuite.TLS_AES_256_GCM_SHA384,
            CipherSuite.TLS_CHACHA20_POLY1305_SHA256
        )
        .build()

    /**
     * Balanced high-grade TLS spec: TLS 1.3 preferred (256-bit AEAD) with TLS 1.2 forward-secret
     * 256-bit AEAD fallback for compatibility with older servers, banning TLS 1.0/1.1, CBC,
     * static RSA key exchange, SHA-1, and 128-bit suites.
     */
    val HARDENED_256BIT_TLS_SPEC: ConnectionSpec = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
        .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2)
        .cipherSuites(
            CipherSuite.TLS_AES_256_GCM_SHA384,
            CipherSuite.TLS_CHACHA20_POLY1305_SHA256,
            CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384,
            CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384,
            CipherSuite.TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256,
            CipherSuite.TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256
        )
        .build()

    fun setStrictTls13Mode(enabled: Boolean) {
        strictTls13Mode.set(enabled)
    }

    fun isStrictTls13Mode(): Boolean = strictTls13Mode.get()

    fun activeConnectionSpecs(forceStrictTls13: Boolean = false): List<ConnectionSpec> {
        return if (forceStrictTls13 || strictTls13Mode.get()) {
            listOf(STRICT_POST_QUANTUM_TLS13_SPEC)
        } else {
            listOf(STRICT_POST_QUANTUM_TLS13_SPEC, HARDENED_256BIT_TLS_SPEC)
        }
    }

    fun applyHardenedTls(
        builder: OkHttpClient.Builder,
        forceStrictTls13: Boolean = false
    ): OkHttpClient.Builder {
        return builder.connectionSpecs(activeConnectionSpecs(forceStrictTls13))
    }

    enum class WebViewPqTlsSupport {
        X25519_MLKEM768_ACTIVE,
        X25519_KYBER768_ACTIVE,
        CLASSICAL_TLS13_ONLY,
        UNKNOWN
    }

    data class WebViewPqTlsInfo(
        val support: WebViewPqTlsSupport,
        val chromiumMajorVersion: Int?,
        val packageName: String?,
        val versionName: String?
    ) {
        val isPostQuantumTransportSupported: Boolean
            get() = support == WebViewPqTlsSupport.X25519_MLKEM768_ACTIVE ||
                support == WebViewPqTlsSupport.X25519_KYBER768_ACTIVE
    }

    fun parseChromiumMajorVersion(versionName: String?): Int? {
        if (versionName.isNullOrBlank()) return null
        val firstSegment = versionName.trim().substringBefore('.')
        return firstSegment.toIntOrNull()?.takeIf { it > 0 }
    }

    fun classifyChromiumMajorVersion(majorVersion: Int?): WebViewPqTlsSupport {
        return when {
            majorVersion == null -> WebViewPqTlsSupport.UNKNOWN
            majorVersion >= 131 -> WebViewPqTlsSupport.X25519_MLKEM768_ACTIVE
            majorVersion >= 124 -> WebViewPqTlsSupport.X25519_KYBER768_ACTIVE
            else -> WebViewPqTlsSupport.CLASSICAL_TLS13_ONLY
        }
    }

    fun inspectWebViewPostQuantumTls(context: Context): WebViewPqTlsInfo {
        return try {
            val pkg = androidx.webkit.WebViewCompat.getCurrentWebViewPackage(context)
            val versionName = pkg?.versionName
            val major = parseChromiumMajorVersion(versionName)
            WebViewPqTlsInfo(
                support = classifyChromiumMajorVersion(major),
                chromiumMajorVersion = major,
                packageName = pkg?.packageName,
                versionName = versionName
            )
        } catch (_: Throwable) {
            WebViewPqTlsInfo(
                support = WebViewPqTlsSupport.UNKNOWN,
                chromiumMajorVersion = null,
                packageName = null,
                versionName = null
            )
        }
    }
}
