package com.example.manager

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.util.Locale

enum class AppLanguage(val code: String, val displayNameRes: String) {
    INDONESIAN("id", "Bahasa Indonesia"),
    ENGLISH("en", "English"),
    SYSTEM("system", "Default Sistem (System Default)")
}

object AppLanguageManager {
    const val KEY_APP_LANGUAGE = "app_language_preference"

    fun apply(lang: AppLanguage) {
        val locales = when (lang) {
            AppLanguage.SYSTEM -> LocaleListCompat.getEmptyLocaleList()
            AppLanguage.INDONESIAN -> LocaleListCompat.forLanguageTags("id")
            AppLanguage.ENGLISH -> LocaleListCompat.forLanguageTags("en")
        }
        try {
            AppCompatDelegate.setApplicationLocales(locales)
        } catch (_: Throwable) {
            // Ignored in unit tests without an AppCompat host.
        }
    }

    /** Resolves unsupported system locales strictly to Indonesian ("id"). */
    fun resolveEffectiveLocale(
        language: AppLanguage,
        systemLanguageOverride: String? = null
    ): Locale {
        return when (language) {
            AppLanguage.INDONESIAN -> Locale.forLanguageTag("id")
            AppLanguage.ENGLISH -> Locale.forLanguageTag("en")
            AppLanguage.SYSTEM -> {
                val sysLang = (systemLanguageOverride ?: getSystemLanguageCode()).lowercase()
                if (sysLang == "id" || sysLang == "in") {
                    Locale.forLanguageTag("id")
                } else if (sysLang.startsWith("en")) {
                    Locale.forLanguageTag("en")
                } else {
                    Locale.forLanguageTag("id")
                }
            }
        }
    }

    /** Reads the device system language code without app-level overrides. */
    fun getSystemLanguageCode(): String {
        return try {
            val sysConfig = Resources.getSystem().configuration
            val locales = sysConfig.locales
            if (!locales.isEmpty) {
                locales[0].language
            } else {
                @Suppress("DEPRECATION")
                sysConfig.locale?.language ?: Locale.getDefault().language
            }
        } catch (_: Exception) {
            "id"
        }
    }

    fun createLocalizedContext(baseContext: Context, language: AppLanguage): Context {
        val locale = resolveEffectiveLocale(language)
        Locale.setDefault(locale)
        val config = Configuration(baseContext.resources.configuration)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            config.setLocales(LocaleList(locale))
        } else {
            @Suppress("DEPRECATION")
            config.setLocale(locale)
        }
        return baseContext.createConfigurationContext(config)
    }

    fun applyLocale(context: Context, language: AppLanguage) {
        apply(language)
        val locale = resolveEffectiveLocale(language)
        Locale.setDefault(locale)
        
        val res = context.resources
        val config = Configuration(res.configuration)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            config.setLocales(LocaleList(locale))
        } else {
            @Suppress("DEPRECATION")
            config.setLocale(locale)
        }
        @Suppress("DEPRECATION")
        res.updateConfiguration(config, res.displayMetrics)

        val appCtx = context.applicationContext
        if (appCtx != null && appCtx != context) {
            val appRes = appCtx.resources
            val appConfig = Configuration(appRes.configuration)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                appConfig.setLocales(LocaleList(locale))
            } else {
                @Suppress("DEPRECATION")
                appConfig.setLocale(locale)
            }
            @Suppress("DEPRECATION")
            appRes.updateConfiguration(appConfig, appRes.displayMetrics)
        }
    }
}
