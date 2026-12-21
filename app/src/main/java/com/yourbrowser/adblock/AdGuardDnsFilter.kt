package com.yourbrowser.adblock

import android.util.LruCache
import com.example.manager.FilterListManager
import com.example.manager.SecurityGuardEngine
import com.example.manager.SiteDomainPolicy
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Supported DNS-over-HTTPS (DoH) upstream providers.
 * All presets ship pinned bootstrap IPs to avoid leaking resolver lookups over plaintext ISP DNS,
 * while [CUSTOM] enforces HTTPS-only anti-SSRF validation and [FilterListManager.SAFE_PUBLIC_DNS].
 */
enum class DohProvider(
    val defaultUrl: String,
    val bootstrapIps: List<String>
) {
    ADGUARD_DEFAULT(
        defaultUrl = "https://dns.adguard-dns.com/dns-query",
        bootstrapIps = listOf("94.140.14.14", "94.140.15.15")
    ),
    ADGUARD_FAMILY(
        defaultUrl = "https://family.adguard-dns.com/dns-query",
        bootstrapIps = listOf("94.140.14.15", "94.140.15.16")
    ),
    CLOUDFLARE_SECURITY(
        defaultUrl = "https://security.cloudflare-dns.com/dns-query",
        bootstrapIps = listOf("1.1.1.2", "1.0.0.2")
    ),
    QUAD9(
        defaultUrl = "https://dns.quad9.net/dns-query",
        bootstrapIps = listOf("9.9.9.9", "149.112.112.112")
    ),
    MULLVAD_ADBLOCK(
        defaultUrl = "https://adblock.dns.mullvad.net/dns-query",
        bootstrapIps = listOf("194.242.2.3")
    ),
    CUSTOM(
        defaultUrl = "",
        bootstrapIps = emptyList()
    )
}

/**
 * Non-blocking Multi-Provider DNS-over-HTTPS filter backed by an LRU cache.
 * Uncached hosts fail open on the first request and prefetch in the background to avoid blocking WebView.
 * Every DoH connection enforces strict TLS 1.3 via [com.example.crypto.QuantumTlsHardening].
 */
object AdGuardDnsFilter {

    private const val CACHE_SIZE = 4096
    private const val MAX_INFLIGHT_LOOKUPS = 64
    private const val MAX_HOST_LENGTH = 253
    internal const val MAX_CUSTOM_DOH_URL_LENGTH = 512

    private val enabled = AtomicBoolean(true)
    private val configEpochCounter = AtomicInteger(0)

    @Volatile
    private var currentProvider: DohProvider = DohProvider.ADGUARD_DEFAULT

    @Volatile
    private var currentCustomUrl: String = ""

    @Volatile
    private var cachedResolver: DnsOverHttps? = null

    private val resolverLock = Any()

    // Cached verdict: true when upstream DoH returns a sinkhole address (0.0.0.0 / ::), false when allowed.
    private val verdictCache = LruCache<String, Boolean>(CACHE_SIZE)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    private val lookupExecutor = ThreadPoolExecutor(
        2,
        4,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(MAX_INFLIGHT_LOOKUPS),
        { runnable -> Thread(runnable, "AlexBrowser-AdGuardDoH").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()
    ).apply { allowCoreThreadTimeOut(true) }

    /**
     * Validates a user-supplied custom DoH endpoint URL.
     * Enforces HTTPS-only, no embedded credentials, no whitespace/control chars, and anti-SSRF host checks.
     */
    fun isValidCustomDohUrl(rawUrl: String, resolveDns: Boolean = false): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_CUSTOM_DOH_URL_LENGTH) return false
        if (trimmed.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) return false

        val parsed = trimmed.toHttpUrlOrNull() ?: return false
        if (!parsed.isHttps) return false
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false

        val host = parsed.host.lowercase(Locale.US).trim().removeSurrounding("[", "]").trimEnd('.')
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
            addresses.isNotEmpty() && addresses.all { addr -> !FilterListManager.isRestrictedAddress(addr) }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Switches the active DoH upstream provider. Evicts the verdict cache whenever the effective
     * upstream endpoint changes so decisions from the previous provider are never served stale.
     */
    fun configureProvider(provider: DohProvider, customUrl: String = ""): Boolean {
        val normalizedCustom = customUrl.trim()
        if (provider == DohProvider.CUSTOM && !isValidCustomDohUrl(normalizedCustom, resolveDns = false)) {
            return false
        }

        val changed = synchronized(resolverLock) {
            val effectiveCustom = if (provider == DohProvider.CUSTOM) normalizedCustom else ""
            val didChange = currentProvider != provider || currentCustomUrl != effectiveCustom
            currentProvider = provider
            currentCustomUrl = effectiveCustom
            if (didChange) {
                cachedResolver = null
            }
            didChange
        }

        if (changed) {
            clearCache()
        }
        return true
    }

    fun getProvider(): DohProvider = currentProvider

    fun getCustomUrl(): String = currentCustomUrl

    fun getActiveEndpointUrl(): String {
        val provider = currentProvider
        if (provider == DohProvider.CUSTOM) {
            val custom = currentCustomUrl
            if (isValidCustomDohUrl(custom, resolveDns = false)) return custom
            return DohProvider.ADGUARD_DEFAULT.defaultUrl
        }
        return provider.defaultUrl
    }

    private fun getOrCreateResolver(): DnsOverHttps {
        cachedResolver?.let { return it }
        return synchronized(resolverLock) {
            cachedResolver?.let { return@synchronized it }

            val provider = currentProvider
            val endpointUrl = getActiveEndpointUrl()
            val isCustom = provider == DohProvider.CUSTOM && endpointUrl == currentCustomUrl

            val clientBuilder = com.example.crypto.QuantumTlsHardening.applyHardenedTls(
                OkHttpClient.Builder()
                    .connectTimeout(1500, TimeUnit.MILLISECONDS)
                    .readTimeout(1500, TimeUnit.MILLISECONDS)
                    .callTimeout(2000, TimeUnit.MILLISECONDS)
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .retryOnConnectionFailure(false),
                forceStrictTls13 = true
            )
            if (isCustom) {
                clientBuilder.dns(FilterListManager.SAFE_PUBLIC_DNS)
            }
            val bootstrapClient = clientBuilder.build()

            val dohBuilder = DnsOverHttps.Builder()
                .client(bootstrapClient)
                .url(endpointUrl.toHttpUrl())
                .includeIPv6(false)

            if (!isCustom && provider.bootstrapIps.isNotEmpty()) {
                val bootstrapHosts = provider.bootstrapIps.mapNotNull { ip ->
                    runCatching { InetAddress.getByName(ip) }.getOrNull()
                }
                if (bootstrapHosts.isNotEmpty()) {
                    dohBuilder.bootstrapDnsHosts(*bootstrapHosts.toTypedArray())
                }
            }

            dohBuilder.build().also { cachedResolver = it }
        }
    }

    fun setEnabled(value: Boolean) {
        if (enabled.getAndSet(value) != value) {
            configEpochCounter.incrementAndGet()
            if (!value) {
                clearCache()
            }
        }
    }

    fun isEnabled(): Boolean = enabled.get()

    fun configEpoch(): Int = configEpochCounter.get()

    /**
     * Returns the cached DoH verdict without triggering network I/O:
     * - `true` if upstream DoH sinkholed the host,
     * - `false` if upstream DoH allowed the host (or filter is disabled / host is local),
     * - `null` if the DoH verdict is not yet cached (lookup pending or never requested).
     */
    fun peekCachedVerdict(rawHost: String): Boolean? {
        if (!enabled.get()) return false
        val host = SiteDomainPolicy.normalizeHost(rawHost)
        if (host.isEmpty() || isLocalOrLiteral(host)) return false
        return synchronized(verdictCache) { verdictCache.get(host) }
    }

    fun clearCache() {
        synchronized(verdictCache) {
            verdictCache.evictAll()
        }
        inFlight.clear()
        configEpochCounter.incrementAndGet()
    }

    internal fun putCachedForTest(rawHost: String, blocked: Boolean) {
        val host = SiteDomainPolicy.normalizeHost(rawHost)
        if (host.isNotEmpty()) {
            synchronized(verdictCache) {
                verdictCache.put(host, blocked)
            }
        }
    }

    internal fun getCachedForTest(rawHost: String): Boolean? {
        val host = SiteDomainPolicy.normalizeHost(rawHost)
        if (host.isEmpty()) return null
        return synchronized(verdictCache) { verdictCache.get(host) }
    }

    /** Returns the cached verdict or schedules a background DoH lookup and fails open. */
    fun isBlockedCached(rawHost: String): Boolean {
        if (!enabled.get()) return false
        val host = SiteDomainPolicy.normalizeHost(rawHost)
        if (host.isEmpty() || isLocalOrLiteral(host)) return false

        val cached = synchronized(verdictCache) { verdictCache.get(host) }
        if (cached != null) return cached

        prefetch(host)
        return false
    }

    fun prefetch(rawHost: String) {
        if (!enabled.get()) return
        val host = SiteDomainPolicy.normalizeHost(rawHost)
        if (host.isEmpty() || host.length > MAX_HOST_LENGTH || isLocalOrLiteral(host)) return
        synchronized(verdictCache) {
            if (verdictCache.get(host) != null) return
        }
        if (inFlight.size >= MAX_INFLIGHT_LOOKUPS) return
        if (!inFlight.add(host)) return

        try {
            lookupExecutor.execute {
                try {
                    val blocked = queryAdGuardDoH(host)
                    if (blocked != null) {
                        synchronized(verdictCache) {
                            verdictCache.put(host, blocked)
                        }
                    }
                } finally {
                    inFlight.remove(host)
                }
            }
        } catch (_: RejectedExecutionException) {
            inFlight.remove(host)
        }
    }

    /** Runs a synchronous DoH lookup and returns true if AdGuard DNS maps the host to a sinkhole address. */
    fun checkBlocking(rawHost: String): Boolean {
        if (!enabled.get()) return false
        val host = SiteDomainPolicy.normalizeHost(rawHost)
        if (host.isEmpty() || isLocalOrLiteral(host)) return false

        synchronized(verdictCache) {
            verdictCache.get(host)?.let { return it }
        }
        val blocked = queryAdGuardDoH(host) ?: return false
        synchronized(verdictCache) {
            verdictCache.put(host, blocked)
        }
        return blocked
    }

    private fun queryAdGuardDoH(host: String): Boolean? {
        return try {
            val addresses = getOrCreateResolver().lookup(host)
            if (addresses.isEmpty()) {
                false
            } else {
                addresses.any { addr -> isSinkholeAddress(addr) }
            }
        } catch (_: UnknownHostException) {
            // Cache NXDOMAIN as allowed to avoid false positives on mistyped domains.
            false
        } catch (_: Exception) {
            // Leave transient network errors uncached so later requests can retry.
            null
        }
    }

    internal fun isSinkholeAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress) return true
        val txt = addr.hostAddress ?: return false
        return txt == "0.0.0.0" || txt == "::" || txt == "0:0:0:0:0:0:0:0" || txt == "127.0.0.1"
    }

    private fun isLocalOrLiteral(host: String): Boolean {
        if (host == "localhost" || host.endsWith(".local") || host.endsWith(".internal")) return true
        if (host.contains(':')) return true
        return host.all { it in '0'..'9' || it == '.' }
    }
}
