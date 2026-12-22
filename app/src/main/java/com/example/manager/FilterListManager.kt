package com.example.manager

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.TimeUnit

object FilterListManager {

    private const val TAG = "FilterListManager"
    private const val CACHE_DURATION_MS = 24 * 60 * 60 * 1000L
    internal const val MAX_SINGLE_LIST_BYTES = 8 * 1024 * 1024
    internal const val MAX_TOTAL_CACHE_BYTES = 20 * 1024 * 1024
    private const val MAX_REDIRECTS = 3
    internal const val MAX_RULE_LINE_LENGTH = 2048
    internal const val MAX_NET_RULES = 150_000
    internal const val MAX_COSMETIC_RULES = 80_000
    internal const val MIN_REFRESH_COOLDOWN_MS = 60_000L

    @Volatile
    private var lastDownloadAttemptMs: Long = 0L
    private val urlFailureCount = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val urlBackoffUntilMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    internal fun computeBackoffDelayMs(failures: Int): Long {
        if (failures <= 0) return 0L
        val shift = (failures - 1).coerceIn(0, 5)
        return minOf(30_000L * (1L shl shift), 15 * 60_000L)
    }

    // Intentionally empty to avoid GPL/CC-BY-SA third-party filter lists; rules come from bundled fallback.txt.
    private val FILTER_LIST_URLS = emptyMap<String, String>()

    data class ParsedRules(
        val ruleSet: AbpRuleEngine.RuleSet
    )

    enum class CustomRuleValidationError {
        EMPTY,
        TOO_LONG,
        UNSAFE_SYNTAX,
        UNSAFE_COSMETIC_SELECTOR,
        UNPARSEABLE
    }

    internal const val MAX_CUSTOM_RULE_LINE_LENGTH = 512

    @Volatile
    private var cachedRules: ParsedRules? = null

    @Volatile
    private var cachedBaseRawText: String? = null

    private val loadMutex = Mutex()

    /**
     * Validates a single user-authored ABP/uBO filter rule line.
     * Supports network block rules (`||ads.example.com^`), allowlist exceptions (`@@||safe.example.com^`),
     * and safe cosmetic rules (`example.com##.banner`, `##.sponsored`) while rejecting scriptlet injection,
     * active HTML/JS syntax, and unsafe CSS selectors via [AbpRuleEngine.isSafeCosmeticSelector].
     */
    fun validateCustomAbpRule(rawRule: String): Pair<String?, CustomRuleValidationError?> {
        val trimmed = rawRule.trim()
        if (trimmed.isEmpty()) return null to CustomRuleValidationError.EMPTY
        if (trimmed.length > MAX_CUSTOM_RULE_LINE_LENGTH) return null to CustomRuleValidationError.TOO_LONG
        if (trimmed.any { it == '\n' || it == '\r' || it == '\u0000' }) {
            return null to CustomRuleValidationError.UNSAFE_SYNTAX
        }

        val lower = trimmed.lowercase(Locale.US)
        if (lower.contains("##+js") ||
            lower.contains("#@#+js") ||
            lower.contains("#%#") ||
            lower.contains("#$#") ||
            lower.contains("#?#") ||
            lower.contains("<script") ||
            lower.contains("javascript:")
        ) {
            return null to CustomRuleValidationError.UNSAFE_SYNTAX
        }

        if (trimmed.startsWith("!") || trimmed.startsWith("[")) {
            return null to CustomRuleValidationError.UNPARSEABLE
        }
        if (trimmed.startsWith("/") && trimmed.endsWith("/") && trimmed.length > 2) {
            return null to CustomRuleValidationError.UNPARSEABLE
        }

        if (trimmed.contains("#@#") || trimmed.contains("##")) {
            val marker = if (trimmed.contains("#@#")) "#@#" else "##"
            val parts = trimmed.split(marker, limit = 2)
            if (parts.size != 2) return null to CustomRuleValidationError.UNPARSEABLE
            val selector = parts[1].trim()
            if (selector.isEmpty() || !AbpRuleEngine.isSafeCosmeticSelector(selector)) {
                return null to CustomRuleValidationError.UNSAFE_COSMETIC_SELECTOR
            }
        }

        val parsed = AbpRuleEngine.build(sequenceOf(trimmed))
        if (parsed.totalRulesParsed <= 0) {
            return null to CustomRuleValidationError.UNPARSEABLE
        }
        return trimmed to null
    }

    internal fun isSafeFilterListUrl(
        urlStr: String,
        resolveDns: Boolean = true
    ): Boolean {
        val trimmed = urlStr.trim()
        if (trimmed.isEmpty() || trimmed.length > 2048) return false
        val uri = try {
            Uri.parse(trimmed)
        } catch (_: Exception) {
            return false
        }
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
        if (scheme != "https") return false

        val host = uri.host?.lowercase(Locale.US)?.trim()?.removeSurrounding("[", "]")?.trimEnd('.') ?: return false
        if (host.isEmpty() ||
            host == "localhost" ||
            host.endsWith(".localhost") ||
            host.endsWith(".local") ||
            host.endsWith(".internal") ||
            host == "0.0.0.0" ||
            host == "::1" ||
            SecurityGuardEngine.isLocalOrPrivateAddress(host)
        ) {
            return false
        }

        if (!resolveDns) return true

        return try {
            val addresses = InetAddress.getAllByName(host)
            if (addresses.isEmpty()) return false
            addresses.all { addr -> !isRestrictedAddress(addr) }
        } catch (_: Exception) {
            false
        }
    }

    internal fun isRestrictedAddress(addr: InetAddress): Boolean {
        if (addr.isLoopbackAddress ||
            addr.isAnyLocalAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress
        ) {
            return true
        }
        if (addr is Inet4Address) {
            val b = addr.address
            val b0 = b[0].toInt() and 0xFF
            val b1 = b[1].toInt() and 0xFF
            // 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16, 100.64.0.0/10 (CGNAT), 127.0.0.0/8, 169.254.0.0/16, 198.18.0.0/15, 240.0.0.0/4
            if (b0 == 10) return true
            if (b0 == 172 && b1 in 16..31) return true
            if (b0 == 192 && b1 == 168) return true
            if (b0 == 127 || b0 == 0 || b0 >= 224) return true
            if (b0 == 100 && (b1 and 0xC0) == 64) return true
            if (b0 == 169 && b1 == 254) return true
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return true
        } else if (addr is Inet6Address) {
            val b = addr.address
            val firstByte = b[0].toInt() and 0xFF
            // Unique Local Address fc00::/7
            if ((firstByte and 0xFE) == 0xFC) return true
            // Link-Local fe80::/10 (explicit byte guard in addition to InetAddress.isLinkLocalAddress)
            if (firstByte == 0xFE && ((b[1].toInt() and 0xC0) == 0x80)) return true
            // Discard Prefix 100::/64 (RFC 6666)
            if (firstByte == 0x01 && (b[1].toInt() and 0xFF) == 0x00) return true

            // IPv4-mapped IPv6 Address (::ffff:0:0/96 or ::ffff:a.b.c.d)
            val isIpv4Mapped = (0..9).all { b[it] == 0.toByte() } &&
                b[10] == 0xFF.toByte() && b[11] == 0xFF.toByte()
            val isIpv4Compatible = (0..11).all { b[it] == 0.toByte() }
            if (isIpv4Mapped || isIpv4Compatible) {
                val b0 = b[12].toInt() and 0xFF
                val b1 = b[13].toInt() and 0xFF
                if (b0 == 10) return true
                if (b0 == 172 && b1 in 16..31) return true
                if (b0 == 192 && b1 == 168) return true
                if (b0 == 127 || b0 == 0 || b0 >= 224) return true
                if (b0 == 100 && (b1 and 0xC0) == 64) return true
                if (b0 == 169 && b1 == 254) return true
                if (b0 == 198 && (b1 == 18 || b1 == 19)) return true
            }
        }
        return false
    }

    internal fun readBoundedUtf8Stream(input: InputStream, maxBytes: Int): String? {
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                return null
            }
            out.write(buffer, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun loadBaseRawRules(context: Context): String {
        val cacheFile = File(context.cacheDir, "adblock_rules.txt")
        return if (cacheFile.exists() &&
            cacheFile.length() in 1..MAX_TOTAL_CACHE_BYTES.toLong() &&
            System.currentTimeMillis() - cacheFile.lastModified() < CACHE_DURATION_MS
        ) {
            Log.d(TAG, "Loading rules from cache (${cacheFile.length() / 1024}KB)")
            try {
                cacheFile.inputStream().use { readBoundedUtf8Stream(it, MAX_TOTAL_CACHE_BYTES) }
            } catch (_: Exception) {
                null
            } ?: run {
                cacheFile.delete()
                downloadAllLists(context, cacheFile)
            }
        } else {
            if (cacheFile.exists() && cacheFile.length() > MAX_TOTAL_CACHE_BYTES) {
                cacheFile.delete()
            }
            Log.d(TAG, "Downloading fresh filter lists...")
            downloadAllLists(context, cacheFile)
        }
    }

    suspend fun loadRules(context: Context): ParsedRules = withContext(Dispatchers.IO) {
        cachedRules?.let { return@withContext it }
        loadMutex.withLock {
            cachedRules?.let { return@withLock it }
            val rawText = loadBaseRawRules(context)
            cachedBaseRawText = rawText
            val customRules = runCatching { SettingsManager(context).getCustomAbpRules() }.getOrDefault(emptyList())
            parseRulesWithCustom(rawText, customRules).also { cachedRules = it }
        }
    }

    /**
     * Rebuilds the in-memory [AbpRuleEngine.RuleSet] by combining the cached base list with the
     * user's sanitized custom ABP/uBO filter rules so changes apply immediately across all tabs.
     */
    suspend fun reloadWithCustomRules(context: Context, customRules: List<String>): ParsedRules = withContext(Dispatchers.IO) {
        loadMutex.withLock {
            val baseText = cachedBaseRawText ?: loadBaseRawRules(context).also { cachedBaseRawText = it }
            parseRulesWithCustom(baseText, customRules).also { cachedRules = it }
        }
    }

    fun isLoaded(): Boolean = cachedRules != null

    fun getCachedRules(): ParsedRules? = cachedRules

    private fun fetchFilterListSecurely(client: OkHttpClient, initialUrl: String): String? {
        var currentUrl = initialUrl
        var redirects = 0

        while (redirects <= MAX_REDIRECTS) {
            if (!isSafeFilterListUrl(currentUrl, resolveDns = true)) {
                Log.w(TAG, "Blocked unsafe filter list URL: $currentUrl")
                return null
            }

            val request = Request.Builder()
                .url(currentUrl)
                .cacheControl(okhttp3.CacheControl.FORCE_NETWORK)
                .header("User-Agent", "AlexBrowser/1.0 AdBlocker")
                .build()

            client.newCall(request).execute().use { response ->
                val code = response.code
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val location = response.header("Location") ?: return null
                    val resolved = request.url.resolve(location)?.toString() ?: return null
                    currentUrl = resolved
                    redirects++
                    return@use
                }

                if (!response.isSuccessful) {
                    return null
                }

                val contentLength = response.body?.contentLength() ?: -1L
                if (contentLength > MAX_SINGLE_LIST_BYTES) {
                    Log.w(TAG, "Filter list exceeded size cap ($contentLength bytes): $currentUrl")
                    return null
                }

                val stream = response.body?.byteStream() ?: return null
                return readBoundedUtf8Stream(stream, MAX_SINGLE_LIST_BYTES)
            }
        }
        return null
    }

    /** Rejects loopback, private, link-local, CGNAT, and multicast IPs at socket connection time to prevent DNS rebinding. */
    val SAFE_PUBLIC_DNS: okhttp3.Dns = object : okhttp3.Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val cleanHost = hostname.trim().lowercase(Locale.US).removeSurrounding("[", "]").trimEnd('.')
            if (cleanHost.isEmpty() || SecurityGuardEngine.isLocalOrPrivateAddress(cleanHost)) {
                throw java.net.UnknownHostException("Blocked local or private host: $hostname")
            }
            val resolved = okhttp3.Dns.SYSTEM.lookup(hostname)
            val safeAddresses = resolved.filter { addr -> !isRestrictedAddress(addr) }
            if (safeAddresses.isEmpty() || safeAddresses.size != resolved.size) {
                throw java.net.UnknownHostException("Blocked restricted or private IP resolution for $hostname")
            }
            return safeAddresses
        }
    }

    private fun downloadAllLists(context: Context, cacheFile: File): String {
        val clientBuilder = com.example.crypto.QuantumTlsHardening.applyHardenedTls(
            OkHttpClient.Builder()
                .dns(SAFE_PUBLIC_DNS)
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .callTimeout(40, TimeUnit.SECONDS)
        )
        CertificatePinning.buildPinner()?.let { clientBuilder.certificatePinner(it) }
        val client = clientBuilder.build()

        val now = System.currentTimeMillis()
        if (now - lastDownloadAttemptMs < MIN_REFRESH_COOLDOWN_MS && cacheFile.exists() && cacheFile.length() > 0) {
            Log.d(TAG, "Skipping filter download: within cooldown window")
            return cacheFile.readText(Charsets.UTF_8)
        }
        lastDownloadAttemptMs = now

        val combined = StringBuilder()
        var successCount = 0

        for ((name, url) in FILTER_LIST_URLS) {
            val backoffUntil = urlBackoffUntilMs[url] ?: 0L
            if (System.currentTimeMillis() < backoffUntil) {
                Log.w(TAG, "Skipping $name: in exponential backoff window")
                continue
            }
            try {
                val body = fetchFilterListSecurely(client, url)
                if (!body.isNullOrBlank() && !CertificatePinning.isSafeFilterListContent(body)) {
                    Log.w(TAG, "Discarding $name: downloaded list contains active content")
                    continue
                }
                if (!body.isNullOrBlank()) {
                    urlFailureCount.remove(url)
                    urlBackoffUntilMs.remove(url)
                    if (combined.length + body.length <= MAX_TOTAL_CACHE_BYTES) {
                        combined.appendLine("! === $name ===")
                        combined.appendLine(body)
                        successCount++
                        Log.d(TAG, "Downloaded $name: ${body.length / 1024}KB")
                    } else {
                        Log.w(TAG, "Skipping $name: total filter cache limit reached")
                    }
                } else {
                    val fails = (urlFailureCount[url] ?: 0) + 1
                    urlFailureCount[url] = fails
                    urlBackoffUntilMs[url] = System.currentTimeMillis() + computeBackoffDelayMs(fails)
                }
            } catch (e: Exception) {
                val fails = (urlFailureCount[url] ?: 0) + 1
                urlFailureCount[url] = fails
                urlBackoffUntilMs[url] = System.currentTimeMillis() + computeBackoffDelayMs(fails)
                Log.w(TAG, "Failed to download $name: ${e.message}")
            }
        }

        return if (successCount > 0) {
            val result = combined.toString()
            try {
                val tmpFile = File(context.cacheDir, "adblock_rules.txt.tmp")
                tmpFile.writeText(result, Charsets.UTF_8)
                if (!tmpFile.renameTo(cacheFile)) {
                    cacheFile.writeText(result, Charsets.UTF_8)
                    tmpFile.delete()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to write filter cache atomically: ${e.message}")
            }
            result
        } else {
            Log.w(TAG, "All downloads failed, using built-in fallback list")
            loadBundledFallback(context)
        }
    }

    internal fun loadBundledFallback(context: Context): String {
        return try {
            context.assets.open("adblock/fallback.txt").bufferedReader(Charsets.UTF_8).use {
                it.readText()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load bundled fallback filter list: ${e.message}")
            ""
        }
    }

    internal fun parseRules(raw: String): ParsedRules {
        return parseRulesWithCustom(raw, emptyList())
    }

    internal fun parseRulesWithCustom(baseRaw: String, customRules: List<String>): ParsedRules {
        val validCustom = customRules.mapNotNull { validateCustomAbpRule(it).first }
        val combinedSequence = if (validCustom.isEmpty()) {
            baseRaw.lineSequence()
        } else {
            baseRaw.lineSequence() + validCustom.asSequence()
        }
        val ruleSet = AbpRuleEngine.build(combinedSequence)

        com.yourbrowser.adblock.AdblockLogger.d(
            TAG,
            "Parsed: block=${ruleSet.blockRules.size} allow=${ruleSet.allowRules.size} domains=${ruleSet.domainOnlyBlock.size} custom=${validCustom.size} skipped=${ruleSet.totalRulesSkipped} cosmetic=${ruleSet.cosmetic.globalSelectors.size}"
        )

        return ParsedRules(
            ruleSet = ruleSet
        )
    }
}

