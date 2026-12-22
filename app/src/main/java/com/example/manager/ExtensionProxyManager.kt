package com.example.manager

import android.content.Context
import android.util.Log
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executor

data class ExtensionProxyEndpoint(
    val scheme: String, // "http", "https", "socks5", "socks4"
    val host: String,
    val port: Int
) {
    fun toProxyRuleUrl(): String = "$scheme://$host:$port"
}

data class ParsedProxySettings(
    val mode: String, // "direct", "system", "fixed_servers", "pac_script"
    val endpoints: List<ExtensionProxyEndpoint> = emptyList(),
    val bypassList: List<String> = emptyList()
)

data class ActiveExtensionProxy(
    val extensionId: String,
    val extensionName: String,
    val mode: String,
    val endpoints: List<ExtensionProxyEndpoint>,
    val bypassList: List<String> = emptyList(),
    val hasAuthCredentials: Boolean = false,
    val connectedAtMs: Long = System.currentTimeMillis()
) {
    val primaryEndpointLabel: String
        get() = endpoints.firstOrNull()?.toProxyRuleUrl() ?: mode

    fun matchesProxyHost(host: String?): Boolean {
        val clean = host?.trim()?.lowercase(Locale.US)?.removeSurrounding("[", "]").orEmpty()
        if (clean.isEmpty()) return false
        return endpoints.any { ep ->
            ep.host.trim().lowercase(Locale.US).removeSurrounding("[", "]") == clean
        }
    }
}

/**
 * Manages real Chromium WebView proxy routing via AndroidX [ProxyController] for Chrome VPN/Proxy
 * extensions (`chrome.proxy.settings`) and persistent per-extension `chrome.storage` state.
 */
object ExtensionProxyManager {
    private const val TAG = "ExtensionProxyMgr"
    private const val STORAGE_PREFS_PREFIX = "ext_kv_storage_v1_"
    private const val MAX_STORAGE_JSON_BYTES = 128 * 1024

    private val ALLOWED_SCHEMES = setOf("http", "https", "socks5", "socks4")
    private val PAC_ENTRY_REGEX = Regex(
        """\b(HTTPS|PROXY|HTTP|SOCKS5|SOCKS4|SOCKS)\s+([A-Za-z0-9.\-\[\]:]+):(\d{1,5})\b""",
        RegexOption.IGNORE_CASE
    )
    private val HOST_VALID_REGEX = Regex("""^[A-Za-z0-9.\-\[\]:]{1,253}$""")

    private val _activeProxy = MutableStateFlow<ActiveExtensionProxy?>(null)
    val activeProxy: StateFlow<ActiveExtensionProxy?> = _activeProxy.asStateFlow()

    private val credentialLock = Any()
    private var proxyUsernameChars: CharArray? = null
    private var proxyPasswordChars: CharArray? = null

    private fun storeCredentials(username: String, password: String) {
        synchronized(credentialLock) {
            wipeCredentialsLocked()
            if (username.isNotBlank()) {
                proxyUsernameChars = username.toCharArray()
                proxyPasswordChars = password.toCharArray()
            }
        }
    }

    private fun wipeCredentialsLocked() {
        proxyUsernameChars?.let { java.util.Arrays.fill(it, '\u0000') }
        proxyPasswordChars?.let { java.util.Arrays.fill(it, '\u0000') }
        proxyUsernameChars = null
        proxyPasswordChars = null
    }

    fun wipeCredentials() {
        synchronized(credentialLock) {
            wipeCredentialsLocked()
        }
    }

    /**
     * Returns proxy credentials only if [host] matches an active proxy endpoint host.
     */
    fun getCredentialsForProxyHost(host: String?): Pair<String, String>? {
        val active = _activeProxy.value ?: return null
        if (!active.hasAuthCredentials || !active.matchesProxyHost(host)) return null
        return synchronized(credentialLock) {
            val u = proxyUsernameChars ?: return@synchronized null
            val p = proxyPasswordChars ?: CharArray(0)
            String(u) to String(p)
        }
    }

    /**
     * Parses a Chrome `chrome.proxy.ProxyConfig` JSON object (`fixed_servers`, `pac_script`,
     * `direct`, or `system`) into validated proxy endpoints.
     */
    fun parseChromeProxyConfig(configObj: JSONObject?): ParsedProxySettings? {
        if (configObj == null) return null
        val valueObj = configObj.optJSONObject("value") ?: configObj
        val mode = valueObj.optString("mode", "").trim().lowercase(Locale.US)
        if (mode.isEmpty()) return null

        return when (mode) {
            "direct", "system", "auto_detect" -> ParsedProxySettings(mode = mode)
            "fixed_servers" -> {
                val rules = valueObj.optJSONObject("rules") ?: return null
                val endpoints = mutableListOf<ExtensionProxyEndpoint>()
                listOf("singleProxy", "proxyForHttps", "proxyForHttp", "fallbackProxy").forEach { key ->
                    parseServerObject(rules.optJSONObject(key))?.let { ep ->
                        if (endpoints.none { it == ep }) endpoints.add(ep)
                    }
                }
                val bypassList = mutableListOf<String>()
                rules.optJSONArray("bypassList")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val b = arr.optString(i, "").trim()
                        if (b.isNotEmpty() && b.length <= 128 && bypassList.size < 64) {
                            bypassList.add(b)
                        }
                    }
                }
                if (endpoints.isEmpty()) null else ParsedProxySettings(
                    mode = "fixed_servers",
                    endpoints = endpoints,
                    bypassList = bypassList
                )
            }
            "pac_script" -> {
                val pacObj = valueObj.optJSONObject("pacScript") ?: return null
                val pacData = pacObj.optString("data", "")
                val endpoints = extractEndpointsFromPacScript(pacData)
                if (endpoints.isEmpty()) {
                    null
                } else {
                    ParsedProxySettings(
                        mode = "pac_script",
                        endpoints = endpoints,
                        bypassList = listOf("localhost", "127.0.0.1", "<local>")
                    )
                }
            }
            else -> null
        }
    }

    private fun parseServerObject(serverObj: JSONObject?): ExtensionProxyEndpoint? {
        if (serverObj == null) return null
        val rawScheme = serverObj.optString("scheme", "http").trim().lowercase(Locale.US)
        val scheme = if (rawScheme == "socks") "socks5" else rawScheme
        if (scheme !in ALLOWED_SCHEMES) return null

        val host = serverObj.optString("host", "").trim()
        if (!isValidProxyHost(host)) return null

        val defaultPort = when (scheme) {
            "https" -> 443
            "socks5", "socks4" -> 1080
            else -> 8080
        }
        val port = serverObj.optInt("port", defaultPort)
        if (port !in 1..65535) return null

        return ExtensionProxyEndpoint(scheme = scheme, host = host, port = port)
    }

    /**
     * Extracts proxy server endpoints declared in a PAC script (`PROXY`, `HTTPS`, `SOCKS5`, `SOCKS`).
     */
    fun extractEndpointsFromPacScript(pacScript: String): List<ExtensionProxyEndpoint> {
        if (pacScript.isBlank()) return emptyList()
        val results = mutableListOf<ExtensionProxyEndpoint>()
        PAC_ENTRY_REGEX.findAll(pacScript).forEach { match ->
            val directive = match.groupValues[1].uppercase(Locale.US)
            val host = match.groupValues[2].trim()
            val port = match.groupValues[3].toIntOrNull() ?: return@forEach
            if (!isValidProxyHost(host) || port !in 1..65535) return@forEach

            val scheme = when (directive) {
                "HTTPS" -> "https"
                "SOCKS5", "SOCKS" -> "socks5"
                "SOCKS4" -> "socks4"
                else -> "http"
            }
            val ep = ExtensionProxyEndpoint(scheme = scheme, host = host, port = port)
            if (results.none { it == ep } && results.size < 8) {
                results.add(ep)
            }
        }
        return results
    }

    /**
     * Parses a manual user-entered proxy string (`https://host:443`, `socks5://host:1080`, or `host:port`).
     */
    fun parseManualProxyEndpoint(rawInput: String): ExtensionProxyEndpoint? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty() || trimmed.length > 300) return null
        val hasScheme = trimmed.contains("://")
        val scheme = if (hasScheme) {
            trimmed.substringBefore("://").lowercase(Locale.US).let { if (it == "socks") "socks5" else it }
        } else {
            "http"
        }
        if (scheme !in ALLOWED_SCHEMES) return null
        val hostPort = (if (hasScheme) trimmed.substringAfter("://") else trimmed)
            .substringBefore("/")
            .substringAfterLast("@")
            .trim()
        val lastColon = hostPort.lastIndexOf(':')
        if (lastColon <= 0 || lastColon == hostPort.lastIndex) return null
        val host = hostPort.substring(0, lastColon).trim()
        val port = hostPort.substring(lastColon + 1).toIntOrNull() ?: return null
        if (!isValidProxyHost(host) || port !in 1..65535) return null
        return ExtensionProxyEndpoint(scheme = scheme, host = host, port = port)
    }

    private fun isValidProxyHost(host: String): Boolean {
        if (host.isBlank() || host.length > 253) return false
        if (!HOST_VALID_REGEX.matches(host)) return false
        if (host.contains("..")) return false
        return true
    }

    fun isProxyOverrideSupported(): Boolean {
        return try {
            WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Applies a parsed Chrome proxy configuration to all app WebViews via AndroidX [ProxyController].
     */
    fun applyChromeProxyConfig(
        extensionId: String,
        extensionName: String,
        configObj: JSONObject?,
        username: String = "",
        password: String = "",
        onComplete: ((Boolean, String) -> Unit)? = null
    ): Boolean {
        val parsed = parseChromeProxyConfig(configObj)
        if (parsed == null) {
            onComplete?.invoke(false, "Konfigurasi proxy tidak valid atau tidak didukung")
            return false
        }
        if (parsed.mode == "direct" || parsed.mode == "system" || parsed.mode == "auto_detect") {
            clearProxyOverride(extensionId = extensionId) { ok ->
                onComplete?.invoke(ok, "Proxy / VPN ekstensi diputuskan")
            }
            return true
        }
        return applyEndpoints(
            extensionId = extensionId,
            extensionName = extensionName,
            mode = parsed.mode,
            endpoints = parsed.endpoints,
            bypassList = parsed.bypassList,
            username = username,
            password = password,
            onComplete = onComplete
        )
    }

    fun applyEndpoints(
        extensionId: String,
        extensionName: String,
        mode: String = "fixed_servers",
        endpoints: List<ExtensionProxyEndpoint>,
        bypassList: List<String> = emptyList(),
        username: String = "",
        password: String = "",
        onComplete: ((Boolean, String) -> Unit)? = null
    ): Boolean {
        if (endpoints.isEmpty()) {
            onComplete?.invoke(false, "Server proxy kosong")
            return false
        }
        val activeState = ActiveExtensionProxy(
            extensionId = extensionId,
            extensionName = extensionName,
            mode = mode,
            endpoints = endpoints,
            bypassList = bypassList,
            hasAuthCredentials = username.isNotBlank()
        )
        if (!isProxyOverrideSupported()) {
            onComplete?.invoke(false, "WebView perangkat tidak mendukung Proxy Override")
            return false
        }
        return try {
            val builder = ProxyConfig.Builder()
            endpoints.forEach { ep ->
                builder.addProxyRule(ep.toProxyRuleUrl())
            }
            builder.addBypassRule("localhost")
            builder.addBypassRule("127.0.0.1")
            builder.addBypassRule("::1")
            builder.addBypassRule("extension.local")
            bypassList.forEach { rule ->
                if (rule.isNotBlank() && rule != "<local>") {
                    builder.addBypassRule(rule)
                }
            }
            val config = builder.build()
            val directExecutor = Executor { r -> r.run() }
            storeCredentials(username, password)
            ProxyController.getInstance().setProxyOverride(config, directExecutor) {
                _activeProxy.value = activeState
                if (com.example.BuildConfig.DEBUG) {
                    Log.d(TAG, "Applied WebView proxy override for $extensionName -> ${activeState.primaryEndpointLabel}")
                }
                onComplete?.invoke(true, "Terhubung ke ${activeState.primaryEndpointLabel}")
            }
            true
        } catch (e: Throwable) {
            wipeCredentials()
            Log.w(TAG, "Failed to apply WebView proxy override: ${e.message}")
            onComplete?.invoke(false, "Gagal menerapkan proxy: ${e.message}")
            false
        }
    }

    fun clearProxyOverride(
        extensionId: String? = null,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        val current = _activeProxy.value
        if (extensionId != null && current != null && current.extensionId != extensionId) {
            onComplete?.invoke(true)
            return
        }
        wipeCredentials()
        _activeProxy.value = null
        if (!isProxyOverrideSupported()) {
            onComplete?.invoke(true)
            return
        }
        try {
            val directExecutor = Executor { r -> r.run() }
            ProxyController.getInstance().clearProxyOverride(directExecutor) {
                if (com.example.BuildConfig.DEBUG) {
                    Log.d(TAG, "Cleared WebView proxy override")
                }
                onComplete?.invoke(true)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to clear WebView proxy override: ${e.message}")
            onComplete?.invoke(false)
        }
    }

    fun buildCurrentChromeProxyStateJson(): JSONObject {
        val cur = _activeProxy.value
        return JSONObject().apply {
            put("levelOfControl", if (cur != null) "controlled_by_this_extension" else "controllable_by_this_extension")
            val valueObj = JSONObject()
            if (cur == null) {
                valueObj.put("mode", "system")
            } else {
                valueObj.put("mode", cur.mode)
                val first = cur.endpoints.firstOrNull()
                if (first != null) {
                    val rules = JSONObject().apply {
                        put(
                            "singleProxy",
                            JSONObject().apply {
                                put("scheme", first.scheme)
                                put("host", first.host)
                                put("port", first.port)
                            }
                        )
                        put("bypassList", JSONArray(cur.bypassList))
                    }
                    valueObj.put("rules", rules)
                }
            }
            put("value", valueObj)
        }
    }

    /**
     * Loads persisted `chrome.storage` JSON map for [extensionId] from encrypted preferences.
     */
    fun loadExtensionStorageJson(context: Context, extensionId: String): String {
        return try {
            val key = STORAGE_PREFS_PREFIX + sanitizeStorageKey(extensionId)
            val raw = EncryptedPreferencesManager.getPreferences(context).getString(key, null)
            if (raw.isNullOrBlank()) "{}" else {
                JSONObject(raw).toString()
            }
        } catch (_: Exception) {
            "{}"
        }
    }

    /**
     * Persists `chrome.storage` JSON map for [extensionId] into encrypted preferences (bounded).
     */
    fun saveExtensionStorageJson(context: Context, extensionId: String, storageJson: String): Boolean {
        if (storageJson.toByteArray(Charsets.UTF_8).size > MAX_STORAGE_JSON_BYTES) return false
        return try {
            val normalized = JSONObject(storageJson).toString()
            val key = STORAGE_PREFS_PREFIX + sanitizeStorageKey(extensionId)
            EncryptedPreferencesManager.getPreferences(context).edit().putString(key, normalized).apply()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun clearExtensionStorage(context: Context, extensionId: String) {
        try {
            val key = STORAGE_PREFS_PREFIX + sanitizeStorageKey(extensionId)
            EncryptedPreferencesManager.getPreferences(context).edit().remove(key).apply()
        } catch (_: Exception) {}
    }

    private fun sanitizeStorageKey(extId: String): String {
        return extId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64)
    }
}
