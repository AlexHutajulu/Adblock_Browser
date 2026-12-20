package com.example.manager

import android.net.Uri

enum class SearchEngine(
    val engineName: String,
    val queryUrl: String,
    val homeUrl: String,
    val description: String = ""
) {
    GOOGLE(
        "Google",
        "https://www.google.com/search?q=",
        "https://www.google.com",
        "Mesin pencari utama (Default)"
    ),
    BING(
        "Bing",
        "https://www.bing.com/search?q=",
        "https://www.bing.com",
        "Microsoft Bing"
    ),
    DUCKDUCKGO(
        "DuckDuckGo",
        "https://duckduckgo.com/?q=",
        "https://duckduckgo.com",
        "Privasi tanpa pelacakan"
    ),
    YAHOO(
        "Yahoo",
        "https://search.yahoo.com/search?p=",
        "https://search.yahoo.com",
        "Yahoo Search"
    ),
    BRAVE(
        "Brave Search",
        "https://search.brave.com/search?q=",
        "https://search.brave.com",
        "Independen & berfokus privasi"
    ),
    ECOSIA(
        "Ecosia",
        "https://www.ecosia.org/search?q=",
        "https://www.ecosia.org",
        "Menanam pohon saat mencari"
    ),
    YANDEX(
        "Yandex",
        "https://yandex.com/search/?text=",
        "https://yandex.com",
        "Yandex Search"
    ),
    STARTPAGE(
        "Startpage",
        "https://www.startpage.com/sp/search?query=",
        "https://www.startpage.com",
        "Hasil Google dengan privasi penuh"
    );

    companion object {
        fun fromName(name: String?): SearchEngine {
            if (name.isNullOrBlank()) return GOOGLE
            return values().find { it.engineName.equals(name.trim(), ignoreCase = true) } ?: GOOGLE
        }

        fun getAllEngines(): List<SearchEngine> = values().toList()
    }
}

object SearchEngineManager {
    private val IPV4_PATTERN =
        Regex("^(?:25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)\\.(?:25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)\\.(?:25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)\\.(?:25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)(?::\\d+)?(/.*)?$")
    private val URL_PATTERN =
        Regex("^(?i)([a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}(:\\d+)?(/.*)?$")
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun parseUrlOrQuery(input: String, selectedEngine: SearchEngine): String {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return selectedEngine.homeUrl

        // Treat non-http(s) schemes (javascript:, file:, content:, data:, intent:) as search queries.
        if (trimmed.equals("about:blank", ignoreCase = true)) return "about:blank"
        val hasSafeWebScheme = trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
        if (hasSafeWebScheme) return trimmed

        // Use https:// because network_security_config disables cleartext traffic.
        val isLocalhost = trimmed.startsWith("localhost", ignoreCase = true)
        val isIp = IPV4_PATTERN.matches(trimmed)
        if (isLocalhost || isIp) {
            return "https://$trimmed"
        }

        if (URL_PATTERN.matches(trimmed)) {
            return "https://$trimmed"
        }

        val encodedQuery = Uri.encode(trimDoubleSpaces(trimmed))
        return "${selectedEngine.queryUrl}$encodedQuery"
    }

    private const val MAX_PASTE_AND_GO_LENGTH = 2048
    private val BLOCKED_PASTE_SCHEMES = listOf(
        "javascript:",
        "vbscript:",
        "data:",
        "file:",
        "content:",
        "intent:"
    )

    /**
     * Sanitizes clipboard text read on explicit user tap of "Paste & Go".
     * Never called passively on focus (avoids Android 12+ silent clipboard reads).
     * Strips control characters, caps length, and rejects dangerous active/local URI schemes.
     */
    fun sanitizeClipboardForPasteAndGo(raw: CharSequence?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.toString()
            .replace("\u0000", "")
            .replace('\r', ' ')
            .replace('\n', ' ')
            .replace(WHITESPACE_REGEX, " ")
            .trim()
            .take(MAX_PASTE_AND_GO_LENGTH)
        if (cleaned.isEmpty()) return null
        val lower = cleaned.lowercase(java.util.Locale.US)
        if (BLOCKED_PASTE_SCHEMES.any { lower.startsWith(it) }) return null
        return cleaned
    }

    fun isLikelyDirectUrl(input: String): Boolean {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return false
        return trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true) ||
            URL_PATTERN.matches(trimmed) ||
            IPV4_PATTERN.matches(trimmed)
    }

    private fun trimDoubleSpaces(str: String): String {
        return str.replace(WHITESPACE_REGEX, " ")
    }
}
