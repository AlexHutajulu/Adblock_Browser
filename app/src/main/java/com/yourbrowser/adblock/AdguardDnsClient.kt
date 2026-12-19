package com.yourbrowser.adblock

import android.content.Context

/** Facade delegating to [AdGuardDnsFilter] so all callers share one DoH client and cache. */
object AdguardDnsClient {
    const val ADGUARD_DOH_URL = "https://dns.adguard-dns.com/dns-query"

    @Volatile
    private var initialized = false

    fun isInitialized(): Boolean = initialized

    fun init(@Suppress("UNUSED_PARAMETER") context: Context) {
        initialized = true
        AdguardDnsResolver.init(context)
    }
}
