package com.example.manager

import android.content.Context
import android.content.SharedPreferences

enum class AppTheme {
    SYSTEM, LIGHT, DARK
}

enum class AppAccentPreset {
    COBALT, EMERALD, CORAL, VIOLET, AMBER, MONOCHROME
}

enum class DisplayMode {
    MOBILE, DESKTOP
}

enum class AdBlockMode {
    OFF, BALANCED, AGGRESSIVE
}

enum class PrivacyShieldMode {
    STANDARD, STRICT
}

class SettingsManager(private val context: Context) {
    private val prefs: SharedPreferences
        get() = EncryptedPreferencesManager.getPreferences(context)

    companion object {
        private const val KEY_SEARCH_ENGINE = "search_engine"
        private const val KEY_AD_BLOCK = "ad_block_enabled"
        private const val KEY_TRACKER_BLOCK = "tracker_block_enabled"
        private const val KEY_ADGUARD_DNS = "adguard_dns_layer_enabled"
        private const val KEY_DOH_PROVIDER = "doh_provider_v1"
        private const val KEY_CUSTOM_DOH_URL = "custom_doh_url_v1"
        private const val KEY_CUSTOM_ABP_RULES = "custom_abp_filter_rules_v1"
        private const val KEY_MANUAL_BLACKLIST_LINKS = "manual_blacklist_links_v1"
        private const val ZAPPER_KEY_PREFIX = "zapper_rules_"
        const val MAX_CUSTOM_ABP_RULES = 500
        const val MAX_MANUAL_BLACKLIST_LINKS = 500
        private const val KEY_THEME = "app_theme"
        private const val KEY_ACCENT_PRESET = "app_accent_preset_v1"
        private const val KEY_DYNAMIC_COLOR = "dynamic_color_enabled_v1"
        private const val KEY_DISPLAY_MODE = "display_mode"
        private const val KEY_STREAMING_BOOST = "streaming_boost_enabled"
        private const val KEY_DOWNLOAD_ACCEL = "download_acceleration"
        private const val KEY_DATA_SAVER = "data_saver_enabled"

        private const val KEY_LAST_OPENED_URL = "last_opened_url"
        private const val KEY_INSPECT_TOOLS = "inspect_tools_enabled"
        private const val KEY_ALLOW_SCREEN_RECORDING = "allow_screen_recording"
        private const val KEY_AGGRESSIVE_AD_BLOCK = "aggressive_ad_block"
        private const val KEY_BACKGROUND_PLAYBACK = "background_playback_enabled"
        
        private const val KEY_PRIVACY_SHIELD_MODE = "privacy_shield_mode"
        private const val KEY_PREVENT_WEBRTC_LEAK = "prevent_webrtc_leak"
        private const val KEY_STRICT_WEBRTC_MODE = "strict_webrtc_mode"
        private const val KEY_CLEAR_COOKIES_ON_EXIT = "clear_cookies_on_exit"
        private const val KEY_STRICT_QUANTUM_TLS = "strict_quantum_tls_enabled"
        private const val KEY_PQ_SCRIPT_SIGNING = "pq_script_signing_enforced"
        private const val KEY_VAULT_BIOMETRIC_LOCK = "vault_biometric_lock_enabled"
        
        private const val KEY_TRACKER_COOKIES_BLOCKED = "tracker_cookies_blocked"
        private const val KEY_FINGERPRINTING_BLOCKED = "fingerprinting_blocked"
        private const val KEY_THIRD_PARTY_COOKIES_BLOCKED = "third_party_cookies_blocked"
        private const val KEY_STEALTH_TRAPS_DEFUSED = "stealth_traps_defused_count"

        private const val DIRTY_TRACKER = 1 shl 0
        private const val DIRTY_FINGERPRINTING = 1 shl 1
        private const val DIRTY_THIRD_PARTY = 1 shl 2
        private const val DIRTY_STEALTH_TRAPS = 1 shl 3
        private const val COUNTER_FLUSH_DELAY_MS = 5_000L

        private val counterFlushExecutor: java.util.concurrent.ScheduledExecutorService by lazy {
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "AlexBrowser-StatsFlush").apply { isDaemon = true }
            }
        }
    }

    private val trackerCookiesAtomic by lazy {
        java.util.concurrent.atomic.AtomicLong(prefs.getLong(KEY_TRACKER_COOKIES_BLOCKED, 0L))
    }
    private val fingerprintingAtomic by lazy {
        java.util.concurrent.atomic.AtomicLong(prefs.getLong(KEY_FINGERPRINTING_BLOCKED, 0L))
    }
    private val thirdPartyCookiesAtomic by lazy {
        java.util.concurrent.atomic.AtomicLong(prefs.getLong(KEY_THIRD_PARTY_COOKIES_BLOCKED, 0L))
    }
    private val stealthTrapsAtomic by lazy {
        java.util.concurrent.atomic.AtomicLong(prefs.getLong(KEY_STEALTH_TRAPS_DEFUSED, 0L))
    }

    private val dirtyCounterMask = java.util.concurrent.atomic.AtomicInteger(0)
    private val flushScheduled = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun scheduleDebouncedCounterFlush(dirtyBit: Int) {
        dirtyCounterMask.getAndUpdate { it or dirtyBit }
        if (flushScheduled.compareAndSet(false, true)) {
            try {
                counterFlushExecutor.schedule(
                    {
                        flushScheduled.set(false)
                        flushPendingCountersNow()
                    },
                    COUNTER_FLUSH_DELAY_MS,
                    java.util.concurrent.TimeUnit.MILLISECONDS
                )
            } catch (_: Throwable) {
                flushScheduled.set(false)
                flushPendingCountersNow()
            }
        }
    }

    /** Persists all dirty blocked-stat counters in a single encrypted SharedPreferences batch. */
    fun flushPendingCountersNow() {
        val mask = dirtyCounterMask.getAndSet(0)
        if (mask == 0) return
        try {
            val editor = prefs.edit()
            if ((mask and DIRTY_TRACKER) != 0) {
                editor.putLong(KEY_TRACKER_COOKIES_BLOCKED, trackerCookiesAtomic.get())
            }
            if ((mask and DIRTY_FINGERPRINTING) != 0) {
                editor.putLong(KEY_FINGERPRINTING_BLOCKED, fingerprintingAtomic.get())
            }
            if ((mask and DIRTY_THIRD_PARTY) != 0) {
                editor.putLong(KEY_THIRD_PARTY_COOKIES_BLOCKED, thirdPartyCookiesAtomic.get())
            }
            if ((mask and DIRTY_STEALTH_TRAPS) != 0) {
                editor.putLong(KEY_STEALTH_TRAPS_DEFUSED, stealthTrapsAtomic.get())
            }
            editor.apply()
        } catch (_: Throwable) {
            dirtyCounterMask.getAndUpdate { it or mask }
        }
    }

    var trackersCookiesBlockedCount: Long
        get() = trackerCookiesAtomic.get()
        set(value) {
            trackerCookiesAtomic.set(value)
            dirtyCounterMask.getAndUpdate { it and DIRTY_TRACKER.inv() }
            prefs.edit().putLong(KEY_TRACKER_COOKIES_BLOCKED, value).apply()
        }
        
    var fingerprintingBlockedCount: Long
        get() = fingerprintingAtomic.get()
        set(value) {
            fingerprintingAtomic.set(value)
            dirtyCounterMask.getAndUpdate { it and DIRTY_FINGERPRINTING.inv() }
            prefs.edit().putLong(KEY_FINGERPRINTING_BLOCKED, value).apply()
        }
        
    var thirdPartyCookiesBlockedCount: Long
        get() = thirdPartyCookiesAtomic.get()
        set(value) {
            thirdPartyCookiesAtomic.set(value)
            dirtyCounterMask.getAndUpdate { it and DIRTY_THIRD_PARTY.inv() }
            prefs.edit().putLong(KEY_THIRD_PARTY_COOKIES_BLOCKED, value).apply()
        }
        
    fun incrementTrackerCookies() {
        trackerCookiesAtomic.incrementAndGet()
        scheduleDebouncedCounterFlush(DIRTY_TRACKER)
    }

    fun incrementFingerprinting() {
        fingerprintingAtomic.incrementAndGet()
        scheduleDebouncedCounterFlush(DIRTY_FINGERPRINTING)
    }

    fun incrementThirdPartyCookies() {
        thirdPartyCookiesAtomic.incrementAndGet()
        scheduleDebouncedCounterFlush(DIRTY_THIRD_PARTY)
    }

    var privacyShieldMode: PrivacyShieldMode
        get() {
            val name = prefs.getString(KEY_PRIVACY_SHIELD_MODE, PrivacyShieldMode.STANDARD.name) ?: PrivacyShieldMode.STANDARD.name
            return try { PrivacyShieldMode.valueOf(name) } catch (e: Exception) { PrivacyShieldMode.STANDARD }
        }
        set(value) = prefs.edit().putString(KEY_PRIVACY_SHIELD_MODE, value.name).apply()
        
    var preventWebRtcLeak: Boolean
        get() = prefs.getBoolean(KEY_PREVENT_WEBRTC_LEAK, true)
        set(value) = prefs.edit().putBoolean(KEY_PREVENT_WEBRTC_LEAK, value).apply()
        
    var strictWebRtcMode: Boolean
        get() = prefs.getBoolean(KEY_STRICT_WEBRTC_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_STRICT_WEBRTC_MODE, value).apply()
        
    var clearCookiesOnExit: Boolean
        get() = prefs.getBoolean(KEY_CLEAR_COOKIES_ON_EXIT, false)
        set(value) = prefs.edit().putBoolean(KEY_CLEAR_COOKIES_ON_EXIT, value).apply()

    var strictQuantumTlsEnabled: Boolean
        get() = prefs.getBoolean(KEY_STRICT_QUANTUM_TLS, false)
        set(value) = prefs.edit().putBoolean(KEY_STRICT_QUANTUM_TLS, value).apply()

    var pqScriptSigningEnforced: Boolean
        get() = prefs.getBoolean(KEY_PQ_SCRIPT_SIGNING, true)
        set(value) = prefs.edit().putBoolean(KEY_PQ_SCRIPT_SIGNING, value).apply()

    var vaultBiometricLockEnabled: Boolean
        get() = prefs.getBoolean(KEY_VAULT_BIOMETRIC_LOCK, true)
        set(value) = prefs.edit().putBoolean(KEY_VAULT_BIOMETRIC_LOCK, value).apply()

    var isBackgroundPlaybackEnabled: Boolean
        get() = prefs.getBoolean(KEY_BACKGROUND_PLAYBACK, true)
        set(value) = prefs.edit().putBoolean(KEY_BACKGROUND_PLAYBACK, value).apply()

    // Defaults to false so the entire app remains protected by FLAG_SECURE unless explicitly allowed.
    var allowScreenRecording: Boolean
        get() = prefs.getBoolean(KEY_ALLOW_SCREEN_RECORDING, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ALLOW_SCREEN_RECORDING, value).commit()
        }

    var isInspectToolsEnabled: Boolean
        get() = prefs.getBoolean(KEY_INSPECT_TOOLS, false)
        set(value) = prefs.edit().putBoolean(KEY_INSPECT_TOOLS, value).apply()

    var lastOpenedUrl: String
        get() = prefs.getString(KEY_LAST_OPENED_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_OPENED_URL, value).apply()

    var isStreamingBoostEnabled: Boolean
        get() = prefs.getBoolean(KEY_STREAMING_BOOST, false)
        set(value) = prefs.edit().putBoolean(KEY_STREAMING_BOOST, value).apply()

    var downloadAcceleration: String
        get() = DownloadHelper.resolveParallelConnections(
            prefs.getString(KEY_DOWNLOAD_ACCEL, "4")
        ).toString()
        set(value) = prefs.edit().putString(
            KEY_DOWNLOAD_ACCEL,
            DownloadHelper.resolveParallelConnections(value).toString()
        ).apply()

    var isDataSaverEnabled: Boolean
        get() = prefs.getBoolean(KEY_DATA_SAVER, false)
        set(value) = prefs.edit().putBoolean(KEY_DATA_SAVER, value).apply()

    var displayMode: DisplayMode
        get() {
            val isTablet = context.resources.configuration.smallestScreenWidthDp >= 600
            val defaultMode = if (isTablet) DisplayMode.DESKTOP.name else DisplayMode.MOBILE.name
            val name = prefs.getString(KEY_DISPLAY_MODE, defaultMode) ?: defaultMode
            
            if (name == "DESKTOP_1" || name == "DESKTOP_2") {
                prefs.edit().putString(KEY_DISPLAY_MODE, DisplayMode.DESKTOP.name).apply()
                return DisplayMode.DESKTOP
            }
            
            return try {
                DisplayMode.valueOf(name)
            } catch (e: Exception) {
                if (isTablet) DisplayMode.DESKTOP else DisplayMode.MOBILE
            }
        }
        set(value) = prefs.edit().putString(KEY_DISPLAY_MODE, value.name).apply()

    var selectedSearchEngine: String
        get() = prefs.getString(KEY_SEARCH_ENGINE, "Google") ?: "Google"
        set(value) = prefs.edit().putString(KEY_SEARCH_ENGINE, value).apply()

    var adBlockMode: AdBlockMode
        get() {
            val name = prefs.getString("ad_block_mode", AdBlockMode.BALANCED.name) ?: AdBlockMode.BALANCED.name
            return try {
                AdBlockMode.valueOf(name)
            } catch (e: Exception) {
                AdBlockMode.BALANCED
            }
        }
        set(value) = prefs.edit().putString("ad_block_mode", value.name).apply()


    var isTrackerBlockEnabled: Boolean
        get() = prefs.getBoolean(KEY_TRACKER_BLOCK, true)
        set(value) = prefs.edit().putBoolean(KEY_TRACKER_BLOCK, value).apply()

    var adguardDnsLayerEnabled: Boolean
        get() = prefs.getBoolean(KEY_ADGUARD_DNS, true)
        set(value) {
            prefs.edit().putBoolean(KEY_ADGUARD_DNS, value).apply()
            com.yourbrowser.adblock.AdGuardDnsFilter.setEnabled(value)
        }

    var dohProvider: com.yourbrowser.adblock.DohProvider
        get() {
            val raw = prefs.getString(
                KEY_DOH_PROVIDER,
                com.yourbrowser.adblock.DohProvider.ADGUARD_DEFAULT.name
            ) ?: com.yourbrowser.adblock.DohProvider.ADGUARD_DEFAULT.name
            return try {
                com.yourbrowser.adblock.DohProvider.valueOf(raw)
            } catch (_: Exception) {
                com.yourbrowser.adblock.DohProvider.ADGUARD_DEFAULT
            }
        }
        set(value) {
            prefs.edit().putString(KEY_DOH_PROVIDER, value.name).apply()
            com.yourbrowser.adblock.AdGuardDnsFilter.configureProvider(value, customDohUrl)
        }

    var customDohUrl: String
        get() = prefs.getString(KEY_CUSTOM_DOH_URL, "") ?: ""
        set(value) {
            val trimmed = value.trim()
            prefs.edit().putString(KEY_CUSTOM_DOH_URL, trimmed).apply()
            if (dohProvider == com.yourbrowser.adblock.DohProvider.CUSTOM) {
                com.yourbrowser.adblock.AdGuardDnsFilter.configureProvider(
                    com.yourbrowser.adblock.DohProvider.CUSTOM,
                    trimmed
                )
            }
        }
        
    var openPopupsInNewTab: Boolean
        get() = prefs.getBoolean("open_popups_new_tab_v3", true)
        set(value) = prefs.edit().putBoolean("open_popups_new_tab_v3", value).apply()

    var blockSuspiciousRedirects: Boolean
        get() = prefs.getBoolean("block_suspicious_redirects", true)
        set(value) = prefs.edit().putBoolean("block_suspicious_redirects", value).apply()

    fun getAdBlockDisabledDomains(): Set<String> {
        return prefs.getStringSet("adblock_disabled_domains", emptySet())?.toSet() ?: emptySet()
    }

    fun setAdBlockDisabledForDomain(domain: String, disabled: Boolean) {
        val normalized = domain.lowercase().trim().removePrefix("www.")
        if (normalized.isBlank()) return
        val current = getAdBlockDisabledDomains().map { it.lowercase().trim().removePrefix("www.") }.toMutableSet()
        if (disabled) {
            current.add(normalized)
        } else {
            current.remove(normalized)
        }
        prefs.edit().putStringSet("adblock_disabled_domains", current).apply()
    }

    fun clearAdBlockExceptions() {
        prefs.edit().remove("adblock_disabled_domains").apply()
    }

    fun getCustomZapperRules(domain: String): List<String> {
        val normalized = domain.lowercase().trim().removePrefix("www.")
        if (normalized.isBlank()) return emptyList()
        val raw = prefs.getString("zapper_rules_$normalized", null) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        if (raw.trimStart().startsWith("[")) {
            return try {
                val arr = org.json.JSONArray(raw)
                val list = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i).trim()
                    if (item.isNotBlank()) list.add(item)
                }
                list
            } catch (_: Exception) {
                emptyList()
            }
        }
        return raw.split("|||zap|||").filter { it.isNotBlank() }
    }

    fun saveCustomZapperRules(domain: String, selectors: List<String>) {
        val normalized = domain.lowercase().trim().removePrefix("www.")
        if (normalized.isBlank()) return
        val editor = prefs.edit()
        if (selectors.isEmpty()) {
            editor.remove("$ZAPPER_KEY_PREFIX$normalized")
        } else {
            val arr = org.json.JSONArray()
            selectors.filter { it.isNotBlank() }.forEach { arr.put(it.trim()) }
            editor.putString("$ZAPPER_KEY_PREFIX$normalized", arr.toString())
        }
        editor.apply()
    }

    fun getAllCustomZapperRules(): Map<String, List<String>> {
        val result = java.util.TreeMap<String, List<String>>()
        val allKeys = try {
            prefs.all.keys.toList()
        } catch (_: Exception) {
            emptyList()
        }
        for (key in allKeys) {
            if (!key.startsWith(ZAPPER_KEY_PREFIX)) continue
            val domain = key.removePrefix(ZAPPER_KEY_PREFIX).lowercase().trim().removePrefix("www.")
            if (domain.isBlank()) continue
            val rules = getCustomZapperRules(domain)
            if (rules.isNotEmpty()) {
                result[domain] = rules
            }
        }
        return result
    }

    fun clearAllCustomZapperRules() {
        val allKeys = try {
            prefs.all.keys.filter { it.startsWith(ZAPPER_KEY_PREFIX) }
        } catch (_: Exception) {
            emptyList()
        }
        if (allKeys.isEmpty()) return
        val editor = prefs.edit()
        allKeys.forEach { editor.remove(it) }
        editor.apply()
    }

    fun getCustomAbpRules(): List<String> {
        val raw = prefs.getString(KEY_CUSTOM_ABP_RULES, null) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = org.json.JSONArray(raw)
            val list = ArrayList<String>(minOf(arr.length(), MAX_CUSTOM_ABP_RULES))
            for (i in 0 until minOf(arr.length(), MAX_CUSTOM_ABP_RULES)) {
                val item = arr.optString(i).trim()
                if (item.isNotBlank()) list.add(item)
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveCustomAbpRules(rules: List<String>) {
        val cleaned = LinkedHashSet<String>()
        for (rule in rules) {
            val trimmed = rule.trim()
            if (trimmed.isNotBlank() && cleaned.size < MAX_CUSTOM_ABP_RULES) {
                cleaned.add(trimmed)
            }
        }
        val editor = prefs.edit()
        if (cleaned.isEmpty()) {
            editor.remove(KEY_CUSTOM_ABP_RULES)
        } else {
            val arr = org.json.JSONArray()
            cleaned.forEach { arr.put(it) }
            editor.putString(KEY_CUSTOM_ABP_RULES, arr.toString())
        }
        editor.apply()
    }

    fun getManualBlacklistedLinks(): List<String> {
        val raw = prefs.getString(KEY_MANUAL_BLACKLIST_LINKS, null) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = org.json.JSONArray(raw)
            val list = ArrayList<String>(minOf(arr.length(), MAX_MANUAL_BLACKLIST_LINKS))
            for (i in 0 until minOf(arr.length(), MAX_MANUAL_BLACKLIST_LINKS)) {
                val item = arr.optString(i).trim()
                if (item.isNotBlank()) list.add(item)
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveManualBlacklistedLinks(entries: List<String>) {
        val cleaned = LinkedHashSet<String>()
        for (entry in entries) {
            val trimmed = entry.trim()
            if (trimmed.isNotBlank() && cleaned.size < MAX_MANUAL_BLACKLIST_LINKS) {
                cleaned.add(trimmed)
            }
        }
        val editor = prefs.edit()
        if (cleaned.isEmpty()) {
            editor.remove(KEY_MANUAL_BLACKLIST_LINKS)
        } else {
            val arr = org.json.JSONArray()
            cleaned.forEach { arr.put(it) }
            editor.putString(KEY_MANUAL_BLACKLIST_LINKS, arr.toString())
        }
        editor.apply()
    }

    fun clearManualBlacklistedLinks() {
        prefs.edit().remove(KEY_MANUAL_BLACKLIST_LINKS).apply()
    }

    var stealthTrapsDefusedCount: Long
        get() = stealthTrapsAtomic.get()
        set(value) {
            stealthTrapsAtomic.set(value)
            dirtyCounterMask.getAndUpdate { it and DIRTY_STEALTH_TRAPS.inv() }
            prefs.edit().putLong(KEY_STEALTH_TRAPS_DEFUSED, value).apply()
        }

    fun incrementStealthTrapsDefused() {
        stealthTrapsAtomic.incrementAndGet()
        scheduleDebouncedCounterFlush(DIRTY_STEALTH_TRAPS)
    }

    var appTheme: AppTheme
        get() {
            val name = prefs.getString(KEY_THEME, AppTheme.SYSTEM.name) ?: AppTheme.SYSTEM.name
            return try {
                AppTheme.valueOf(name)
            } catch (e: Exception) {
                AppTheme.SYSTEM
            }
        }
        set(value) = prefs.edit().putString(KEY_THEME, value.name).apply()

    var accentPreset: AppAccentPreset
        get() {
            val name = prefs.getString(KEY_ACCENT_PRESET, AppAccentPreset.COBALT.name) ?: AppAccentPreset.COBALT.name
            return try {
                AppAccentPreset.valueOf(name)
            } catch (_: Exception) {
                AppAccentPreset.COBALT
            }
        }
        set(value) = prefs.edit().putString(KEY_ACCENT_PRESET, value.name).apply()

    var dynamicColorEnabled: Boolean
        get() = prefs.getBoolean(KEY_DYNAMIC_COLOR, false)
        set(value) = prefs.edit().putBoolean(KEY_DYNAMIC_COLOR, value).apply()

    var appLanguage: AppLanguage
        get() {
            val name = prefs.getString(AppLanguageManager.KEY_APP_LANGUAGE, AppLanguage.INDONESIAN.name) ?: AppLanguage.INDONESIAN.name
            return try {
                AppLanguage.valueOf(name)
            } catch (e: Exception) {
                AppLanguage.INDONESIAN
            }
        }
        set(value) = prefs.edit().putString(AppLanguageManager.KEY_APP_LANGUAGE, value.name).apply()

    var forceWebPageDarkMode: Boolean
        get() = prefs.getBoolean("force_web_page_dark_mode", false)
        set(value) = prefs.edit().putBoolean("force_web_page_dark_mode", value).apply()

    var isSavePasswordsEnabled: Boolean
        get() = prefs.getBoolean("pref_save_passwords_v1", false)
        set(value) = prefs.edit().putBoolean("pref_save_passwords_v1", value).apply()

    var isAutofillEnabled: Boolean
        get() = prefs.getBoolean("pref_autofill_v1", false)
        set(value) = prefs.edit().putBoolean("pref_autofill_v1", value).apply()

    var dolbyAtmosEnabled: Boolean
        get() = prefs.getBoolean("dolby_atmos_enabled_v2", false)
        set(value) = prefs.edit().putBoolean("dolby_atmos_enabled_v2", value).apply()

    var dolbyAtmosProfile: DolbyAtmosProfile
        get() {
            val raw = prefs.getString("dolby_atmos_profile_v1", DolbyAtmosProfile.DYNAMIC.name) ?: DolbyAtmosProfile.DYNAMIC.name
            return try { DolbyAtmosProfile.valueOf(raw) } catch (_: Exception) { DolbyAtmosProfile.DYNAMIC }
        }
        set(value) = prefs.edit().putString("dolby_atmos_profile_v1", value.name).apply()

    var dolbyVisionEnabled: Boolean
        get() = prefs.getBoolean("dolby_vision_enabled_v2", false)
        set(value) = prefs.edit().putBoolean("dolby_vision_enabled_v2", value).apply()

    var dolbyVisionMode: DolbyVisionMode
        get() {
            val raw = prefs.getString("dolby_vision_mode_v1", DolbyVisionMode.VIVID.name) ?: DolbyVisionMode.VIVID.name
            return try { DolbyVisionMode.valueOf(raw) } catch (_: Exception) { DolbyVisionMode.VIVID }
        }
        set(value) = prefs.edit().putString("dolby_vision_mode_v1", value.name).apply()

    fun saveTabs(tabs: List<com.example.ui.viewmodel.BrowserTab>, activeTabId: String) {
        val jsonArray = org.json.JSONArray()
        tabs.filter { !it.isPrivate }.forEach { tab ->
            val obj = org.json.JSONObject().apply {
                put("id", tab.id)
                put("url", tab.url)
                put("title", tab.title)
                put("isPrivate", false)
                put("isPinned", tab.isPinned)
                if (!tab.groupName.isNullOrBlank()) {
                    put("groupName", tab.groupName)
                }
            }
            jsonArray.put(obj)
        }
        prefs.edit()
            .putString("persisted_tabs_v3_json", jsonArray.toString())
            .remove("persisted_tabs_v2")
            .putString("persisted_active_tab_id_v2", activeTabId)
            .apply()
    }

    fun loadTabs(): List<com.example.ui.viewmodel.BrowserTab>? {
        val jsonStr = prefs.getString("persisted_tabs_v3_json", null)
        if (jsonStr != null) {
            if (jsonStr.isBlank()) return emptyList()
            return try {
                val arr = org.json.JSONArray(jsonStr)
                val result = mutableListOf<com.example.ui.viewmodel.BrowserTab>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val isPrivate = obj.optBoolean("isPrivate", false)
                    if (isPrivate) continue
                    val id = obj.optString("id").takeIf { it.isNotBlank() } ?: java.util.UUID.randomUUID().toString()
                    val url = obj.optString("url", "")
                    val title = obj.optString("title", "New Tab")
                    val isPinned = obj.optBoolean("isPinned", false)
                    val groupName = obj.optString("groupName", "").trim().takeIf { it.isNotEmpty() }?.take(24)
                    result.add(
                        com.example.ui.viewmodel.BrowserTab(
                            id = id,
                            url = url,
                            title = title,
                            isPrivate = false,
                            isPinned = isPinned,
                            groupName = groupName
                        )
                    )
                }
                result
            } catch (_: Exception) {
                null
            }
        }

        // Legacy fallback for persisted_tabs_v2
        val serialized = prefs.getString("persisted_tabs_v2", null) ?: return null
        if (serialized.isBlank()) return emptyList()
        val parts = serialized.split("|||tab|||")
        return parts.mapNotNull { part ->
            val fields = part.split("|||field|||")
            if (fields.size >= 4) {
                val isPrivate = fields[3].toBoolean()
                if (isPrivate) null
                else com.example.ui.viewmodel.BrowserTab(
                    id = fields[0],
                    url = fields[1],
                    title = fields[2],
                    isPrivate = false
                )
            } else {
                null
            }
        }
    }

    fun getActiveTabId(): String? {
        return prefs.getString("persisted_active_tab_id_v2", null)
    }

    fun clearPersistedTabs() {
        prefs.edit()
            .remove("persisted_tabs_v3_json")
            .remove("persisted_tabs_v2")
            .remove("persisted_active_tab_id_v2")
            .apply()
    }
}
