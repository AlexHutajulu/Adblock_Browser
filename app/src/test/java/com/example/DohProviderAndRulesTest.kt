package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.manager.FilterListManager
import com.example.manager.SettingsManager
import com.example.ui.viewmodel.BrowserViewModel
import com.yourbrowser.adblock.AdGuardDnsFilter
import com.yourbrowser.adblock.DohProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DohProviderAndRulesTest {

    @After
    fun tearDown() {
        AdGuardDnsFilter.configureProvider(DohProvider.ADGUARD_DEFAULT)
        AdGuardDnsFilter.setEnabled(true)
        AdGuardDnsFilter.clearCache()
    }

    @Test
    fun testDohProviderPresetsSwitchAndEvictStaleCache() {
        AdGuardDnsFilter.configureProvider(DohProvider.ADGUARD_DEFAULT)
        AdGuardDnsFilter.putCachedForTest("ads.example.org", true)
        assertEquals(true, AdGuardDnsFilter.getCachedForTest("ads.example.org"))
        assertEquals("https://dns.adguard-dns.com/dns-query", AdGuardDnsFilter.getActiveEndpointUrl())

        // Switching provider must immediately evict previous provider's cached verdict.
        assertTrue(AdGuardDnsFilter.configureProvider(DohProvider.CLOUDFLARE_SECURITY))
        assertEquals(DohProvider.CLOUDFLARE_SECURITY, AdGuardDnsFilter.getProvider())
        assertEquals("https://security.cloudflare-dns.com/dns-query", AdGuardDnsFilter.getActiveEndpointUrl())
        assertNull(AdGuardDnsFilter.getCachedForTest("ads.example.org"))

        assertTrue(AdGuardDnsFilter.configureProvider(DohProvider.QUAD9))
        assertEquals("https://dns.quad9.net/dns-query", AdGuardDnsFilter.getActiveEndpointUrl())

        assertTrue(AdGuardDnsFilter.configureProvider(DohProvider.MULLVAD_ADBLOCK))
        assertEquals("https://adblock.dns.mullvad.net/dns-query", AdGuardDnsFilter.getActiveEndpointUrl())

        assertTrue(AdGuardDnsFilter.configureProvider(DohProvider.ADGUARD_FAMILY))
        assertEquals("https://family.adguard-dns.com/dns-query", AdGuardDnsFilter.getActiveEndpointUrl())
    }

    @Test
    fun testCustomDohUrlValidationBlocksSsrfAndInsecureUrls() {
        assertTrue(AdGuardDnsFilter.isValidCustomDohUrl("https://dns.nextdns.io/abc123", resolveDns = false))
        assertTrue(AdGuardDnsFilter.isValidCustomDohUrl("https://doh.mullvad.net/dns-query", resolveDns = false))

        // Must reject plaintext HTTP, credentials, local/private hosts, and malformed inputs.
        assertFalse(AdGuardDnsFilter.isValidCustomDohUrl("http://dns.adguard-dns.com/dns-query", resolveDns = false))
        assertFalse(AdGuardDnsFilter.isValidCustomDohUrl("https://user:pass@dns.nextdns.io/abc", resolveDns = false))
        assertFalse(AdGuardDnsFilter.isValidCustomDohUrl("https://localhost/dns-query", resolveDns = false))
        assertFalse(AdGuardDnsFilter.isValidCustomDohUrl("https://127.0.0.1/dns-query", resolveDns = false))
        assertFalse(AdGuardDnsFilter.isValidCustomDohUrl("https://192.168.1.1/dns-query", resolveDns = false))
        assertFalse(AdGuardDnsFilter.isValidCustomDohUrl("https://10.0.0.1/dns-query", resolveDns = false))
        assertFalse(AdGuardDnsFilter.isValidCustomDohUrl("https://169.254.169.254/latest/meta-data", resolveDns = false))
        assertFalse(AdGuardDnsFilter.isValidCustomDohUrl("https://[::1]/dns-query", resolveDns = false))
        assertFalse(AdGuardDnsFilter.isValidCustomDohUrl("https://router.local/dns-query", resolveDns = false))
        assertFalse(AdGuardDnsFilter.isValidCustomDohUrl("https://dns.nextdns.io/a b", resolveDns = false))
        assertFalse(AdGuardDnsFilter.isValidCustomDohUrl("", resolveDns = false))

        // Invalid custom URL must fail cleanly without mutating the active provider.
        assertTrue(AdGuardDnsFilter.configureProvider(DohProvider.QUAD9))
        assertFalse(AdGuardDnsFilter.configureProvider(DohProvider.CUSTOM, "http://192.168.1.1/dns-query"))
        assertEquals(DohProvider.QUAD9, AdGuardDnsFilter.getProvider())

        // Valid custom URL activates cleanly.
        assertTrue(AdGuardDnsFilter.configureProvider(DohProvider.CUSTOM, "https://dns.nextdns.io/abc123"))
        assertEquals(DohProvider.CUSTOM, AdGuardDnsFilter.getProvider())
        assertEquals("https://dns.nextdns.io/abc123", AdGuardDnsFilter.getActiveEndpointUrl())
    }

    @Test
    fun testCustomAbpRuleValidationAndLiveParsing() {
        val (netRule, netErr) = FilterListManager.validateCustomAbpRule("||ads.custom-tracker.example^")
        assertEquals("||ads.custom-tracker.example^", netRule)
        assertNull(netErr)

        val (allowRule, allowErr) = FilterListManager.validateCustomAbpRule("@@||safe.custom-tracker.example^")
        assertEquals("@@||safe.custom-tracker.example^", allowRule)
        assertNull(allowErr)

        val (cosmeticRule, cosmeticErr) = FilterListManager.validateCustomAbpRule("example.org##.promo-banner")
        assertEquals("example.org##.promo-banner", cosmeticRule)
        assertNull(cosmeticErr)

        // Reject unsafe scriptlets, active JS, broad/dangerous CSS selectors, comments, and regexes.
        assertEquals(
            FilterListManager.CustomRuleValidationError.UNSAFE_SYNTAX,
            FilterListManager.validateCustomAbpRule("example.org##+js(abort-on-property-read, ads)").second
        )
        assertEquals(
            FilterListManager.CustomRuleValidationError.UNSAFE_SYNTAX,
            FilterListManager.validateCustomAbpRule("javascript:alert(1)").second
        )
        assertEquals(
            FilterListManager.CustomRuleValidationError.UNSAFE_COSMETIC_SELECTOR,
            FilterListManager.validateCustomAbpRule("example.org##body").second
        )
        assertEquals(
            FilterListManager.CustomRuleValidationError.UNSAFE_COSMETIC_SELECTOR,
            FilterListManager.validateCustomAbpRule("example.org##div{background:url(https://evil)}").second
        )
        assertEquals(
            FilterListManager.CustomRuleValidationError.UNPARSEABLE,
            FilterListManager.validateCustomAbpRule("! comment line").second
        )
        assertEquals(
            FilterListManager.CustomRuleValidationError.UNPARSEABLE,
            FilterListManager.validateCustomAbpRule("/ads[0-9]+/").second
        )
        assertEquals(
            FilterListManager.CustomRuleValidationError.EMPTY,
            FilterListManager.validateCustomAbpRule("   ").second
        )

        // End-to-end merge into AbpRuleEngine.RuleSet.
        val parsed = FilterListManager.parseRulesWithCustom(
            baseRaw = "",
            customRules = listOf(
                "||ads.custom-tracker.example^",
                "@@||safe.custom-tracker.example^",
                "example.org##.promo-banner",
                "example.org##+js(should-be-filtered-out)"
            )
        )
        assertTrue(parsed.ruleSet.isDomainBlocked("ads.custom-tracker.example"))
        assertFalse(parsed.ruleSet.isDomainBlocked("safe.custom-tracker.example"))
        val cosmetics = parsed.ruleSet.cosmetic.selectorsFor("example.org")
        assertTrue(cosmetics.contains(".promo-banner"))
    }

    @Test
    fun testWhitelistDomainNormalizationAndSettingsPersistence() {
        assertEquals("example.com", BrowserViewModel.normalizeWhitelistDomainInput("https://www.Example.COM/path?x=1"))
        assertEquals("sub.news.org", BrowserViewModel.normalizeWhitelistDomainInput("http://sub.news.org:8443/article"))
        assertEquals("", BrowserViewModel.normalizeWhitelistDomainInput("localhost"))
        assertEquals("", BrowserViewModel.normalizeWhitelistDomainInput("not a domain"))
        assertEquals("", BrowserViewModel.normalizeWhitelistDomainInput("..bad.com"))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsManager(context)

        settings.customDohUrl = "https://dns.nextdns.io/test42"
        settings.dohProvider = DohProvider.CUSTOM
        assertEquals(DohProvider.CUSTOM, settings.dohProvider)
        assertEquals("https://dns.nextdns.io/test42", settings.customDohUrl)

        settings.clearAllCustomZapperRules()
        settings.saveCustomZapperRules("news.example.com", listOf(".sticky-ad", "#newsletter-popup"))
        settings.saveCustomZapperRules("blog.example.org", listOf(".promo-bar"))
        val allZapper = settings.getAllCustomZapperRules()
        assertEquals(2, allZapper.size)
        assertEquals(listOf(".sticky-ad", "#newsletter-popup"), allZapper["news.example.com"])
        assertEquals(listOf(".promo-bar"), allZapper["blog.example.org"])

        settings.clearAllCustomZapperRules()
        assertTrue(settings.getAllCustomZapperRules().isEmpty())

        settings.saveCustomAbpRules(listOf("||ads.one.example^", "||ads.one.example^", "example.com##.ad-box"))
        val savedAbp = settings.getCustomAbpRules()
        assertEquals(listOf("||ads.one.example^", "example.com##.ad-box"), savedAbp)

        settings.saveCustomAbpRules(emptyList())
        assertTrue(settings.getCustomAbpRules().isEmpty())
    }
}
