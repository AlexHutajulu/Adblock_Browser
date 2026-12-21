package com.example.manager

import java.net.URI
import java.util.Locale

enum class LinkBlacklistValidationError {
    EMPTY,
    INVALID_URL,
    UNSUPPORTED_SCHEME,
    DUPLICATE,
    LIMIT_REACHED
}

sealed class LinkBlacklistAddResult {
    data class Added(val normalizedRule: String) : LinkBlacklistAddResult()
    data class Rejected(val error: LinkBlacklistValidationError) : LinkBlacklistAddResult()
}

data class LinkBlacklistRule(
    val rawRule: String,
    val host: String,
    val port: Int?,
    val path: String?,
    val queryParams: List<Pair<String, String>>
) {
    val isDomainOnly: Boolean
        get() = path == null && queryParams.isEmpty()
}

/**
 * Normalizes and matches user-defined manual link/domain blacklist entries.
 * Pure Kotlin (no Android framework dependencies) so it is fast on WebView IO threads
 * and directly testable on JVM.
 */
object LinkBlacklistMatcher {
    const val MAX_RULE_LENGTH = 512

    private val FORBIDDEN_SCHEMES = setOf(
        "javascript", "data", "file", "blob", "about", "intent",
        "mailto", "tel", "sms", "content", "chrome", "view-source"
    )

    private val HOST_PATTERN = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$|^localhost$|^\\d{1,3}(?:\\.\\d{1,3}){3}$")
    private val URL_EXTRACT_PATTERN = Regex("https?://[^\\s<>\"'()\\[\\]]+", RegexOption.IGNORE_CASE)

    fun extractCandidate(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return ""
        if (!trimmed.any { it.isWhitespace() }) return trimmed
        val extracted = URL_EXTRACT_PATTERN.find(trimmed)?.value
        return extracted?.trimEnd('.', ',', ';', ')', ']', '"', '\'') ?: trimmed
    }

    /**
     * Normalizes user-pasted URL/domain into a canonical blacklist rule.
     * - When [blockWholeDomain] is true, strips path & query and returns normalized host (and non-default port if present).
     * - When [blockWholeDomain] is false, keeps normalized host + path (dropping volatile query params on non-root paths,
     *   or preserving query params on root path like `example.com/?ad=1` so the whole domain is not blocked unintentionally).
     */
    fun normalizeEntry(
        rawInput: String,
        blockWholeDomain: Boolean = false
    ): Result<String> {
        val candidate = extractCandidate(rawInput).trim()
        if (candidate.isEmpty()) {
            return Result.failure(ValidationException(LinkBlacklistValidationError.EMPTY))
        }
        if (candidate.length > MAX_RULE_LENGTH * 2) {
            return Result.failure(ValidationException(LinkBlacklistValidationError.INVALID_URL))
        }

        val schemeIdx = candidate.indexOf("://")
        val colonIdx = candidate.indexOf(':')
        if (schemeIdx < 0 && colonIdx > 0) {
            val possibleScheme = candidate.substring(0, colonIdx).lowercase(Locale.US)
            if (possibleScheme in FORBIDDEN_SCHEMES) {
                return Result.failure(ValidationException(LinkBlacklistValidationError.UNSUPPORTED_SCHEME))
            }
        }

        val withScheme = if (schemeIdx >= 0) {
            val scheme = candidate.substring(0, schemeIdx).lowercase(Locale.US)
            if (scheme != "http" && scheme != "https") {
                return Result.failure(ValidationException(LinkBlacklistValidationError.UNSUPPORTED_SCHEME))
            }
            candidate
        } else {
            val cleanedPrefix = candidate.removePrefix("//")
            "https://$cleanedPrefix"
        }

        val parsed = parseNormalizedUri(withScheme)
            ?: return Result.failure(ValidationException(LinkBlacklistValidationError.INVALID_URL))

        val hostPort = buildHostPort(parsed.host, parsed.port)
        val normalized = if (blockWholeDomain) {
            hostPort
        } else {
            val cleanPath = parsed.path
            val cleanQuery = parsed.query
            when {
                cleanPath != null -> "$hostPort$cleanPath"
                !cleanQuery.isNullOrEmpty() -> "$hostPort/?$cleanQuery"
                else -> hostPort
            }
        }

        if (normalized.length > MAX_RULE_LENGTH) {
            return Result.failure(ValidationException(LinkBlacklistValidationError.INVALID_URL))
        }
        return Result.success(normalized)
    }

    fun previewRule(rawInput: String, blockWholeDomain: Boolean): String? {
        return normalizeEntry(rawInput, blockWholeDomain).getOrNull()
    }

    fun isDomainOnlyRule(rule: String): Boolean {
        return !rule.contains('/') && !rule.contains('?')
    }

    fun compile(rule: String): LinkBlacklistRule? {
        val trimmed = rule.trim()
        if (trimmed.isEmpty()) return null
        val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        val parsed = parseNormalizedUri(withScheme) ?: return null
        val queryPairs = parseQueryPairs(parsed.query)
        return LinkBlacklistRule(
            rawRule = trimmed,
            host = parsed.host,
            port = parsed.port,
            path = parsed.path,
            queryParams = queryPairs
        )
    }

    fun compileAll(rules: List<String>): List<LinkBlacklistRule> {
        if (rules.isEmpty()) return emptyList()
        return rules.mapNotNull { compile(it) }
    }

    fun findMatchingRule(url: String?, compiledRules: List<LinkBlacklistRule>): LinkBlacklistRule? {
        if (url.isNullOrBlank() || compiledRules.isEmpty()) return null
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }

        val target = parseNormalizedUri(trimmed) ?: return null
        var targetQueryPairs: List<Pair<String, String>>? = null

        for (rule in compiledRules) {
            if (!hostMatches(target.host, rule.host)) continue
            if (rule.port != null && target.port != rule.port) continue

            val rulePath = rule.path
            if (rulePath != null) {
                val targetPath = target.path ?: ""
                if (!pathMatches(targetPath, rulePath)) continue
            }

            if (rule.queryParams.isNotEmpty()) {
                val pairs = targetQueryPairs ?: parseQueryPairs(target.query).also { targetQueryPairs = it }
                if (!queryMatches(pairs, rule.queryParams)) continue
            }

            return rule
        }
        return null
    }

    fun isBlocked(url: String?, compiledRules: List<LinkBlacklistRule>): Boolean {
        return findMatchingRule(url, compiledRules) != null
    }

    private fun hostMatches(targetHost: String, ruleHost: String): Boolean {
        return targetHost == ruleHost || targetHost.endsWith(".$ruleHost")
    }

    private fun pathMatches(targetPath: String, rulePath: String): Boolean {
        if (targetPath == rulePath) return true
        return targetPath.startsWith("$rulePath/")
    }

    private fun queryMatches(
        targetPairs: List<Pair<String, String>>,
        rulePairs: List<Pair<String, String>>
    ): Boolean {
        if (targetPairs.isEmpty()) return false
        for (req in rulePairs) {
            val matched = targetPairs.any { (k, v) ->
                k == req.first && (req.second.isEmpty() || v == req.second)
            }
            if (!matched) return false
        }
        return true
    }

    private data class ParsedUri(
        val host: String,
        val port: Int?,
        val path: String?,
        val query: String?
    )

    private fun parseNormalizedUri(urlWithScheme: String): ParsedUri? {
        val withoutFragment = urlWithScheme.substringBefore('#').trim()
        val uri = try {
            URI(withoutFragment)
        } catch (_: Exception) {
            // Fallback for unencoded characters in query/path
            val safeEncoded = withoutFragment
                .replace(" ", "%20")
                .replace("|", "%7C")
                .replace("^", "%5E")
                .replace("{", "%7B")
                .replace("}", "%7D")
            try {
                URI(safeEncoded)
            } catch (_: Exception) {
                return null
            }
        }

        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "http" && scheme != "https") return null

        val rawHost = (uri.host ?: extractHostFallback(withoutFragment))
            ?.lowercase(Locale.US)
            ?.trimEnd('.')
            ?.removePrefix("www.")
            ?: return null

        if (rawHost.isEmpty() || !HOST_PATTERN.matches(rawHost)) return null

        val rawPort = uri.port
        val normalizedPort = when {
            rawPort <= 0 -> null
            scheme == "http" && rawPort == 80 -> null
            scheme == "https" && rawPort == 443 -> null
            rawPort in 1..65535 -> rawPort
            else -> return null
        }

        val rawPath = uri.rawPath.orEmpty()
        val collapsedPath = rawPath.replace(Regex("/+"), "/").trimEnd('/')
        val normalizedPath = if (collapsedPath.isEmpty() || collapsedPath == "/") {
            null
        } else {
            val withLeadingSlash = if (collapsedPath.startsWith('/')) collapsedPath else "/$collapsedPath"
            withLeadingSlash.lowercase(Locale.US)
        }

        val rawQuery = uri.rawQuery?.trim()?.takeIf { it.isNotEmpty() }

        return ParsedUri(
            host = rawHost,
            port = normalizedPort,
            path = normalizedPath,
            query = rawQuery
        )
    }

    private fun extractHostFallback(urlWithScheme: String): String? {
        val afterScheme = urlWithScheme.substringAfter("://", "")
        if (afterScheme.isEmpty()) return null
        val authority = afterScheme
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringAfterLast('@')
        val hostOnly = authority.substringBefore(':')
        return hostOnly.takeIf { it.isNotBlank() }
    }

    private fun buildHostPort(host: String, port: Int?): String {
        return if (port != null) "$host:$port" else host
    }

    private fun parseQueryPairs(rawQuery: String?): List<Pair<String, String>> {
        if (rawQuery.isNullOrBlank()) return emptyList()
        return rawQuery
            .split('&')
            .mapNotNull { part ->
                val trimmed = part.trim()
                if (trimmed.isEmpty()) return@mapNotNull null
                val eqIdx = trimmed.indexOf('=')
                if (eqIdx < 0) {
                    trimmed.lowercase(Locale.US) to ""
                } else {
                    val key = trimmed.substring(0, eqIdx).trim().lowercase(Locale.US)
                    val value = trimmed.substring(eqIdx + 1).trim().lowercase(Locale.US)
                    if (key.isEmpty()) null else key to value
                }
            }
    }

    internal class ValidationException(
        val error: LinkBlacklistValidationError
    ) : IllegalArgumentException(error.name)
}
