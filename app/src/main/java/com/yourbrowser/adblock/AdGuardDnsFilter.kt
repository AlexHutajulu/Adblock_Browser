package com.yourbrowser.adblock

import android.util.LruCache
import com.example.manager.SiteDomainPolicy
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Non-blocking AdGuard DNS-over-HTTPS filter backed by an LRU cache.
 * Uncached hosts fail open on the first request and prefetch in the background to avoid blocking WebView.
 */
object AdGuardDnsFilter {

    private const val DOH_URL = "https://dns.adguard-dns.com/dns-query"
    private const val CACHE_SIZE = 4096
    private const val MAX_INFLIGHT_LOOKUPS = 64
    private const val MAX_HOST_LENGTH = 253

    private val enabled = AtomicBoolean(true)

    // Cached verdict: true when AdGuard DNS returns a sinkhole address (0.0.0.0 / ::), false when allowed.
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

    private val dohResolver: DnsOverHttps by lazy {
        val bootstrapClient = com.example.crypto.QuantumTlsHardening.applyHardenedTls(
            OkHttpClient.Builder()
                .connectTimeout(1500, TimeUnit.MILLISECONDS)
                .readTimeout(1500, TimeUnit.MILLISECONDS)
                .callTimeout(2000, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false),
            forceStrictTls13 = true
        ).build()

        DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url(DOH_URL.toHttpUrl())
            .bootstrapDnsHosts(
                InetAddress.getByName("94.140.14.14"),
                InetAddress.getByName("94.140.15.15")
            )
            .includeIPv6(false)
            .build()
    }

    fun setEnabled(value: Boolean) {
        if (enabled.getAndSet(value) != value && !value) {
            clearCache()
        }
    }

    fun isEnabled(): Boolean = enabled.get()

    fun clearCache() {
        synchronized(verdictCache) {
            verdictCache.evictAll()
        }
        inFlight.clear()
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
            val addresses = dohResolver.lookup(host)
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
