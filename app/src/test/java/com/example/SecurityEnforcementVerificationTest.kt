package com.example

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.example.crypto.QuantumKeyVault
import com.example.manager.AdBlockMode
import com.example.manager.BrowserExtension
import com.example.manager.BrowserExtensionManager
import com.example.manager.CustomJsToolbarManager
import com.example.manager.CustomToolbarScript
import com.example.manager.EncryptedPreferencesManager
import com.example.manager.ExtensionRunAt
import com.example.manager.ExtensionSourceType
import com.example.manager.JsAutoRunMode
import com.example.manager.PrivacyShieldMode
import com.example.manager.SecurityGuardEngine
import com.example.manager.SiteDomainPolicy
import com.example.manager.SitePermissionType
import com.example.manager.ThreatSeverity
import com.example.ui.viewmodel.BrowserViewModel
import com.yourbrowser.adblock.AdBlockWebViewClient
import com.yourbrowser.adblock.AdGuardDnsFilter
import com.yourbrowser.adblock.DohProvider
import com.yourbrowser.adblock.PrivacyMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecurityEnforcementVerificationTest {

    private fun findJavaRoot(): File {
        val candidates = listOf(
            File("src/main/java"),
            File("app/src/main/java"),
            File("../app/src/main/java")
        )
        return candidates.firstOrNull { it.exists() } ?: File("app/src/main/java")
    }

    private fun createRequest(url: String, forMainFrame: Boolean = false): WebResourceRequest {
        return object : WebResourceRequest {
            override fun getUrl(): Uri = Uri.parse(url)
            override fun isForMainFrame(): Boolean = forMainFrame
            override fun isRedirect(): Boolean = false
            override fun hasGesture(): Boolean = false
            override fun getMethod(): String = "GET"
            override fun getRequestHeaders(): Map<String, String> = emptyMap()
        }
    }

    @Before
    fun setUp() {
        QuantumKeyVault.resetForTest()
        AdGuardDnsFilter.setEnabled(true)
        AdGuardDnsFilter.clearCache()
        SecurityGuardEngine.clearTemporaryBypasses()
    }

    @After
    fun tearDown() {
        AdGuardDnsFilter.setEnabled(true)
        AdGuardDnsFilter.clearCache()
        SecurityGuardEngine.clearTemporaryBypasses()
    }

    @Test
    fun clientSecurityScriptSupportsLiveTogglesAndCameraMicStrictKillSwitch() {
        val enabledScript = SecurityGuardEngine.buildClientSecurityScript(
            blockClipboardHijack = true,
            blockHiddenPopups = true,
            blockCameraMicStrict = true
        )
        assertTrue(enabledScript.contains("window.__alexBlockClipboardHijack = true;"))
        assertTrue(enabledScript.contains("window.__alexBlockHiddenPopups = true;"))
        assertTrue(enabledScript.contains("window.__alexBlockCamMicStrict = true;"))
        assertTrue(enabledScript.contains("getUserMedia"))
        assertTrue(enabledScript.contains("__alexStopActiveMediaTracks"))
        assertTrue(enabledScript.contains("!hasRecentUserGesture()"))
        assertTrue(enabledScript.contains("noopener,noreferrer"))

        val disabledScript = SecurityGuardEngine.buildClientSecurityScript(
            blockClipboardHijack = false,
            blockHiddenPopups = false,
            blockCameraMicStrict = false
        )
        assertTrue(disabledScript.contains("window.__alexBlockClipboardHijack = false;"))
        assertTrue(disabledScript.contains("window.__alexBlockHiddenPopups = false;"))
        assertTrue(disabledScript.contains("window.__alexBlockCamMicStrict = false;"))
    }

    @Test
    fun webRtcScriptSupportsLiveSwitchingBetweenStrictCompatAndOff() {
        val strictScript = SecurityGuardEngine.buildWebRtcProtectionScript(
            preventWebRtcLeak = true,
            strictWebRtcMode = true
        )
        assertTrue(strictScript.contains("window.__alexWebRtcMode = 'STRICT';"))
        assertTrue(strictScript.contains("__alexOrigRTCPeerConnection"))
        assertTrue(strictScript.contains("configurable: true"))

        val compatScript = SecurityGuardEngine.buildWebRtcProtectionScript(
            preventWebRtcLeak = true,
            strictWebRtcMode = false
        )
        assertTrue(compatScript.contains("window.__alexWebRtcMode = 'COMPAT';"))
        assertTrue(compatScript.contains("onicecandidate"))

        val syncOff = SecurityGuardEngine.buildWebRtcSyncScript(
            preventWebRtcLeak = false,
            strictWebRtcMode = false
        )
        assertTrue(syncOff.contains("window.__alexWebRtcMode = 'OFF';"))
        assertTrue(syncOff.contains("window.__alexOrigRTCPeerConnection"))
    }

    @Test
    fun antiFingerprintingScriptUpdatesRuntimeFlagsWithoutBreakingStandardInvariant() {
        val standard = SecurityGuardEngine.buildAntiFingerprintingScript(
            isDesktopMode = false,
            isStrictMode = false
        )
        assertTrue(standard.contains("window.__alexAfpStrict = false;"))
        assertFalse(standard.contains("__asStrictAfpInstalled"))

        val strict = SecurityGuardEngine.buildAntiFingerprintingScript(
            isDesktopMode = true,
            isStrictMode = true
        )
        assertTrue(strict.contains("window.__alexAfpStrict = true;"))
        assertTrue(strict.contains("__asStrictAfpInstalled"))
        assertTrue(strict.contains("Linux x86_64"))
    }

    @Test
    fun dohFilterDoesNotPoisonAllowCacheWhilePendingAndEnforcesWhenAdBlockOff() {
        val host = "doh-malware-test.invalid"
        val url = "https://$host/script.js"

        // Epoch bumps when DoH state/provider changes
        val epochBefore = AdGuardDnsFilter.configEpoch()
        AdGuardDnsFilter.configureProvider(DohProvider.QUAD9)
        assertNotEquals(epochBefore, AdGuardDnsFilter.configEpoch())

        AdGuardDnsFilter.clearCache()
        assertNull(AdGuardDnsFilter.peekCachedVerdict(host))

        val client = AdBlockWebViewClient(PrivacyMode.OFF)
        client.setDnsActiveWhenAdBlockOff(true)
        client.updateCurrentPageUrl("https://news-site.example")
        val webView = WebView(ApplicationProvider.getApplicationContext())

        // First request while verdict is uncached fails open without poisoning ALLOW cache
        assertNull(client.shouldInterceptRequest(webView, createRequest(url)))

        // Once DoH verdict arrives in cache, subsequent request MUST be blocked even when PrivacyMode.OFF
        AdGuardDnsFilter.putCachedForTest(host, true)
        assertEquals(true, AdGuardDnsFilter.peekCachedVerdict(host))
        val blocked = client.shouldInterceptRequest(webView, createRequest(url))
        assertNotNull("Cached DoH block verdict must enforce even when AdBlock is OFF", blocked)

        // Turning DoH OFF immediately stops blocking via epoch/enabled cache key invalidation
        AdGuardDnsFilter.setEnabled(false)
        assertNull(client.shouldInterceptRequest(webView, createRequest(url)))
    }

    @Test
    fun tamperedExtensionAndScriptQuarantineFlagsAreTrackedAndClearedOnCleanSave() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = EncryptedPreferencesManager.getPreferences(context)
        prefs.edit().clear().commit()

        val ext = BrowserExtension(
            id = "ext_verify_q_1",
            name = "Verify Ext",
            jsCode = "console.log('clean');",
            runAt = ExtensionRunAt.DOCUMENT_END,
            isEnabled = true,
            sourceType = ExtensionSourceType.CUSTOM_CODE
        )
        BrowserExtensionManager.saveExtensions(context, BrowserExtensionManager.BUILT_IN_EXTENSIONS + ext)
        assertFalse(BrowserExtensionManager.isStoreTampered)
        assertFalse(BrowserExtensionManager.isExtensionQuarantined(ext.id))

        val tampered = prefs.getString("installed_extensions_json_v1", "")!!
            .replace("clean", "tampered")
        prefs.edit().putString("installed_extensions_json_v1", tampered).commit()

        val loadedExt = BrowserExtensionManager.loadExtensions(context)
        assertTrue(BrowserExtensionManager.isStoreTampered)
        assertTrue(BrowserExtensionManager.isExtensionQuarantined(ext.id))
        assertFalse(loadedExt.first { it.id == ext.id }.isEnabled)

        val script = CustomToolbarScript(
            id = "usr_verify_q_1",
            name = "Verify Script",
            jsCode = "console.log('ok');",
            autoRunMode = JsAutoRunMode.ALL_SITES,
            isEnabled = true,
            isBuiltInTemplate = false
        )
        CustomJsToolbarManager.saveScripts(context, CustomJsToolbarManager.TEMPLATE_GALLERY + script)
        assertFalse(CustomJsToolbarManager.isStoreTampered)

        val tamperedScriptJson = prefs.getString("custom_js_scripts_v1", "")!!
            .replace("ok", "evil")
        prefs.edit().putString("custom_js_scripts_v1", tamperedScriptJson).commit()

        val loadedScripts = CustomJsToolbarManager.loadScripts(context)
        assertTrue(CustomJsToolbarManager.isStoreTampered)
        assertTrue(CustomJsToolbarManager.isScriptQuarantined(script.id))
        assertFalse(loadedScripts.first { it.id == script.id }.isEnabled)
    }

    @Test
    fun viewModelLiveSecurityTogglesAndResetEnforceImmediately() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val viewModel = ViewModelProvider(activity)[BrowserViewModel::class.java]

        // 1. Turning HTTPS-Only ON immediately upgrades open http:// tabs
        viewModel.setHttpsOnlyMode(false)
        viewModel.navigateTo("http://example.com/page")
        val activeTabId = viewModel.activeTabId.value
        assertEquals("http://example.com/page", viewModel.tabs.value.first { it.id == activeTabId }.url)

        viewModel.setHttpsOnlyMode(true)
        assertEquals("https://example.com/page", viewModel.tabs.value.first { it.id == activeTabId }.url)
        val upgradeAction = viewModel.navigationActions.value[activeTabId]
        assertTrue(upgradeAction is BrowserViewModel.NavigationAction.LoadUrl)
        assertEquals("https://example.com/page", (upgradeAction as BrowserViewModel.NavigationAction.LoadUrl).url)

        // 2. Turning Phishing Protection ON immediately scans and flags open phishing tabs
        viewModel.setPhishingProtectionEnabled(false)
        viewModel.navigateTo("https://paypal-login-verify.xyz/auth")
        assertNull(viewModel.tabSecurityThreats.value[activeTabId])

        viewModel.setPhishingProtectionEnabled(true)
        val flagged = viewModel.tabSecurityThreats.value[activeTabId]
        assertNotNull("Enabling phishing protection must scan and flag open phishing tabs", flagged)
        assertEquals(ThreatSeverity.SUSPICIOUS_PHISHING, flagged?.severity)

        // 3. Turning strict Camera/Mic block ON revokes active camera/mic permissions immediately
        viewModel.addActivePermission(activeTabId, SitePermissionType.CAMERA)
        viewModel.addActivePermission(activeTabId, SitePermissionType.MICROPHONE)
        viewModel.addActivePermission(activeTabId, SitePermissionType.LOCATION)
        viewModel.setBlockCameraMicStrict(true)
        val remainingPerms = viewModel.activePermissions.value[activeTabId].orEmpty()
        assertFalse(remainingPerms.contains(SitePermissionType.CAMERA))
        assertFalse(remainingPerms.contains(SitePermissionType.MICROPHONE))
        assertTrue(remainingPerms.contains(SitePermissionType.LOCATION))

        // 4. Emergency privacy reset clears threats, active permissions, and switches to fresh private tab
        viewModel.emergencyPrivacyReset()
        assertTrue(viewModel.tabSecurityThreats.value.isEmpty())
        assertTrue(viewModel.activePermissions.value.isEmpty())
        assertEquals(1, viewModel.tabs.value.size)
        assertTrue(viewModel.tabs.value.first().isPrivate)

        // 5. Reset to defaults restores all security/privacy protections to safe defaults
        viewModel.setAdBlockMode(AdBlockMode.OFF)
        viewModel.setPrivacyShieldMode(PrivacyShieldMode.STANDARD)
        viewModel.setPreventWebRtcLeak(false)
        viewModel.setStrictWebRtcMode(true)
        viewModel.setHttpsOnlyMode(false)
        viewModel.setPhishingProtectionEnabled(false)
        viewModel.setBlockClipboardHijack(false)
        viewModel.setBlockHiddenPopups(false)
        viewModel.setAllowScreenRecording(true)
        viewModel.setAdguardDnsLayerEnabled(false)

        viewModel.resetToDefaults()
        assertEquals(AdBlockMode.BALANCED, viewModel.adBlockMode.value)
        assertTrue(viewModel.preventWebRtcLeak.value)
        assertFalse(viewModel.strictWebRtcMode.value)
        assertTrue(viewModel.httpsOnlyMode.value)
        assertTrue(viewModel.phishingProtectionEnabled.value)
        assertTrue(viewModel.blockClipboardHijack.value)
        assertTrue(viewModel.blockHiddenPopups.value)
        assertFalse(viewModel.allowScreenRecording.value)
        assertTrue(viewModel.adguardDnsLayerEnabled.value)
        assertTrue(viewModel.pqScriptSigningEnforced.value)

        controller.pause().stop().destroy()
    }

    @Test
    fun multiTenantDownloadCookieIsolationAndCustomWebViewFreshStateGuards() {
        // Multi-tenant hosting platforms must not be treated as same-site across subdomains
        assertFalse(SiteDomainPolicy.isSameSite("attacker.github.io", "github.io"))
        assertFalse(SiteDomainPolicy.isSameSite("attacker.github.io", "victim.github.io"))
        assertTrue(SiteDomainPolicy.isSameSite("cdn.example.com", "example.com"))

        val javaRoot = findJavaRoot()
        val downloadSource = File(javaRoot, "com/example/manager/AppDownloadManager.kt").readText()
        assertTrue(
            "AppDownloadManager.isSameOrSubdomainHost must enforce SiteDomainPolicy.isSameSite",
            downloadSource.contains("SiteDomainPolicy.isSameSite(cleanCurrent, cleanInitial)")
        )

        val customWebViewSource = File(javaRoot, "com/example/ui/components/CustomWebView.kt").readText()
        assertTrue(
            "CustomWebView onPageStarted must read live viewModel.preventWebRtcLeak.value",
            customWebViewSource.contains("val currentPreventWebRtc = viewModel.preventWebRtcLeak.value")
        )
        assertTrue(
            "CustomWebView onPageStarted must read live viewModel.privacyShieldMode.value",
            customWebViewSource.contains("val currentPrivacyShield = viewModel.privacyShieldMode.value")
        )
        assertTrue(
            "CustomWebView must dynamically manage WebRTC document-start ScriptHandler",
            customWebViewSource.contains("updateWebRtcDocStartScript(")
        )
        assertTrue(
            "CustomWebView must dynamically manage client security document-start ScriptHandler",
            customWebViewSource.contains("updateClientSecurityDocStartScript(")
        )
    }
}
