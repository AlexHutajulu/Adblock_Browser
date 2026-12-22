package com.example

import com.example.manager.BrowserExtension
import com.example.manager.BrowserExtensionManager
import com.example.manager.ChromeWebStoreSupport
import com.example.manager.ExtensionProxyManager
import com.example.manager.ExtensionRunAt
import com.example.manager.ExtensionSourceType
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ChromeWebStoreExtensionTest {

    private fun buildZipArchive(entries: Map<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            entries.forEach { (name, content) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun wrapAsCrx3(zipBytes: ByteArray, headerBytes: ByteArray = ByteArray(24) { 0x11 }): ByteArray {
        val buf = ByteBuffer.allocate(12 + headerBytes.size + zipBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("Cr24".toByteArray(Charsets.US_ASCII))
        buf.putInt(3)
        buf.putInt(headerBytes.size)
        buf.put(headerBytes)
        buf.put(zipBytes)
        return buf.array()
    }

    private fun wrapAsCrx2(zipBytes: ByteArray, pubKey: ByteArray = ByteArray(16) { 0x22 }, sig: ByteArray = ByteArray(32) { 0x33 }): ByteArray {
        val buf = ByteBuffer.allocate(16 + pubKey.size + sig.size + zipBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("Cr24".toByteArray(Charsets.US_ASCII))
        buf.putInt(2)
        buf.putInt(pubKey.size)
        buf.putInt(sig.size)
        buf.put(pubKey)
        buf.put(sig)
        buf.put(zipBytes)
        return buf.array()
    }

    @Test
    fun testExtractChromeWebStoreIdAndDownloadUrl() {
        val sampleId = "eimadpbcbfnmbkopoojfekhnkhdbieeh"
        assertEquals(
            sampleId,
            ChromeWebStoreSupport.extractChromeExtensionId(
                "https://chromewebstore.google.com/detail/dark-reader/$sampleId?hl=en"
            )
        )
        assertEquals(
            sampleId,
            ChromeWebStoreSupport.extractChromeExtensionId(
                "https://chrome.google.com/webstore/detail/dark-reader/$sampleId"
            )
        )
        assertEquals(
            sampleId,
            ChromeWebStoreSupport.extractChromeExtensionId(sampleId.uppercase())
        )
        assertNull(ChromeWebStoreSupport.extractChromeExtensionId("https://evil.example.com/detail/$sampleId"))
        assertNull(ChromeWebStoreSupport.extractChromeExtensionId("zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz"))
        assertNull(ChromeWebStoreSupport.extractChromeExtensionId("not-an-id"))

        val crxUrl = ChromeWebStoreSupport.buildChromeWebStoreCrxUrl(sampleId)
        assertNotNull(crxUrl)
        assertTrue(crxUrl!!.startsWith("https://clients2.google.com/service/update2/crx"))
        assertTrue(crxUrl.contains(sampleId))
        assertTrue(BrowserExtensionManager.isSafeRemoteExtensionUrl(crxUrl, resolveDns = false))
    }

    @Test
    fun testCrx3AndCrx2UnpackingWithI18nPopupAndExcludeMatches() {
        val storeId = "eimadpbcbfnmbkopoojfekhnkhdbieeh"
        val manifest = """
            {
              "manifest_version": 3,
              "name": "__MSG_extName__",
              "version": "4.9.100",
              "description": "__MSG_extDesc__",
              "default_locale": "en",
              "permissions": ["storage", "activeTab"],
              "host_permissions": ["https://*.example.com/*"],
              "action": { "default_popup": "popup/index.html" },
              "content_scripts": [
                {
                  "matches": ["https://*.example.com/*"],
                  "exclude_matches": ["https://admin.example.com/*"],
                  "run_at": "document_start",
                  "js": ["content/main.js"],
                  "css": ["content/style.css"]
                }
              ]
            }
        """.trimIndent()

        val zipBytes = buildZipArchive(
            mapOf(
                "manifest.json" to manifest,
                "_locales/en/messages.json" to """
                    {
                      "extName": { "message": "Sample Chrome MV3" },
                      "extDesc": { "message": "Localized MV3 extension description" }
                    }
                """.trimIndent(),
                "content/main.js" to "chrome.storage.local.set({ enabled: true });",
                "content/style.css" to ".banner { display: none !important; }",
                "popup/index.html" to "<html><head><link rel=\"stylesheet\" href=\"popup.css\"></head><body><h1>Popup</h1><script src=\"popup.js\"></script></body></html>",
                "popup/popup.css" to "body { font-family: sans-serif; }",
                "popup/popup.js" to "console.log('popup ready');"
            )
        )

        // Test CRX3 unpacking
        val crx3 = wrapAsCrx3(zipBytes)
        assertTrue(ChromeWebStoreSupport.isCrxMagic(crx3))
        val parsedCrx3 = BrowserExtensionManager.parseExtensionFromArchiveBytes(
            rawBytes = crx3,
            displayName = "sample.crx",
            sourceType = ExtensionSourceType.EXTERNAL_URL,
            sourceUrl = "https://chromewebstore.google.com/detail/$storeId",
            chromeStoreId = storeId
        )
        assertEquals(1, parsedCrx3.size)
        val ext = parsedCrx3.first()
        assertEquals("ext_cws_$storeId", ext.id)
        assertEquals(storeId, ext.chromeStoreId)
        assertEquals(3, ext.manifestVersion)
        assertEquals("Sample Chrome MV3", ext.name)
        assertEquals("Localized MV3 extension description", ext.description)
        assertEquals(ExtensionRunAt.DOCUMENT_START, ext.runAt)
        assertFalse("External CRX imports must default to OFF for safety", ext.isEnabled)
        assertFalse("External CRX imports must never auto-enable in Private mode", ext.allowInPrivate)
        assertTrue(ext.permissions.contains("storage"))
        assertTrue(ext.popupHtml.contains("font-family: sans-serif"))
        assertTrue(ext.popupHtml.contains("console.log('popup ready')"))

        // Verify exclude_matches respected
        val enabledExt = ext.copy(isEnabled = true)
        assertTrue(BrowserExtensionManager.doesExtensionMatchUrl(enabledExt, "https://docs.example.com/page"))
        assertFalse(BrowserExtensionManager.doesExtensionMatchUrl(enabledExt, "https://admin.example.com/panel"))

        // Test CRX2 unpacking
        val crx2 = wrapAsCrx2(zipBytes)
        val parsedCrx2 = BrowserExtensionManager.parseExtensionFromArchiveBytes(
            rawBytes = crx2,
            displayName = "legacy.crx",
            sourceType = ExtensionSourceType.EXTERNAL_FILE
        )
        assertEquals(1, parsedCrx2.size)
        assertEquals("Sample Chrome MV3", parsedCrx2.first().name)

        // Malformed / oversized header CRX must be rejected cleanly
        val badCrx = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .put("Cr24".toByteArray(Charsets.US_ASCII))
            .putInt(3)
            .putInt(99_999_999)
            .putInt(0)
            .array()
        assertNull(ChromeWebStoreSupport.extractZipBytesFromPackage(badCrx))
    }

    @Test
    fun testWebExtensionApiShimAndJsonPersistenceRoundTrip() {
        val ext = BrowserExtension(
            id = "ext_cws_eimadpbcbfnmbkopoojfekhnkhdbieeh",
            name = "MV3 Helper",
            version = "2.1.0",
            description = "Test MV3 extension",
            jsCode = "chrome.runtime.getManifest();",
            matches = listOf("example.com"),
            excludeMatches = listOf("secure.example.com"),
            permissions = listOf("storage", "tabs"),
            chromeStoreId = "eimadpbcbfnmbkopoojfekhnkhdbieeh",
            manifestVersion = 3,
            popupHtml = "<div>Hello Popup</div>",
            sourceType = ExtensionSourceType.EXTERNAL_URL
        )

        val shim = ChromeWebStoreSupport.buildWebExtensionApiShim(
            extension = ext,
            localeMessages = mapOf("greeting" to "Hello $1")
        )
        assertTrue(shim.contains("var chrome ="))
        assertTrue(shim.contains("var browser = chrome;"))
        assertTrue(shim.contains("getManifest"))
        assertTrue(shim.contains("Promise.resolve"))
        assertFalse("WebExtension storage shim must never write to host localStorage", shim.contains("localStorage"))

        val json = BrowserExtensionManager.serializeExtensionsJson(listOf(ext))
        val restored = BrowserExtensionManager.parseExtensionsJson(json)
        assertEquals(1, restored.size)
        val r = restored.first()
        assertEquals(ext.chromeStoreId, r.chromeStoreId)
        assertEquals(3, r.manifestVersion)
        assertEquals(listOf("secure.example.com"), r.excludeMatches)
        assertEquals(listOf("storage", "tabs"), r.permissions)
        assertEquals("<div>Hello Popup</div>", r.popupHtml)
    }

    private fun buildBinaryZipArchive(
        textEntries: Map<String, String>,
        binaryEntries: Map<String, ByteArray> = emptyMap()
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            textEntries.forEach { (name, content) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            binaryEntries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    @Test
    fun testChromeWebStorePromptDetectionAndDirectInstallInterception() {
        assertTrue(ChromeWebStoreSupport.isChromeWebStoreUrl("https://chromewebstore.google.com/detail/dark-reader/eimadpbcbfnmbkopoojfekhnkhdbieeh"))
        assertTrue(ChromeWebStoreSupport.isChromeWebStoreUrl("https://chrome.google.com/webstore/category/extensions"))
        assertFalse(ChromeWebStoreSupport.isChromeWebStoreUrl("https://www.google.com/search?q=chrome"))

        assertTrue(ChromeWebStoreSupport.isChromeInstallPromptUrl("https://www.google.com/chrome/"))
        assertTrue(ChromeWebStoreSupport.isChromeInstallPromptUrl("https://google.com/chrome/browser/desktop/index.html"))
        assertTrue(ChromeWebStoreSupport.isChromeInstallPromptUrl("https://play.google.com/store/apps/details?id=com.android.chrome"))
        assertTrue(ChromeWebStoreSupport.isChromeInstallPromptUrl("market://details?id=com.android.chrome"))
        assertTrue(ChromeWebStoreSupport.isChromeInstallPromptUrl("intent://chromewebstore.google.com/#Intent;package=com.android.chrome;end"))
        assertFalse(ChromeWebStoreSupport.isChromeInstallPromptUrl("https://chromewebstore.google.com/detail/test/eimadpbcbfnmbkopoojfekhnkhdbieeh"))

        val script = com.example.ui.components.buildDesktopCompatDocStartScript(
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36"
        )
        assertTrue(script.contains("switch to chrome"))
        assertTrue(script.contains("beralih ke chrome"))
        assertTrue(script.contains("dapatkan chrome"))
        assertTrue(script.contains("google.com/chrome"))
        assertTrue(script.contains("webstorePrivate"))
        assertTrue(script.contains("__alexPatchCwsPage"))
    }

    @Test
    fun testChromeThemeAndNewTabOverrideCrxUnpackingAndPersistence() {
        val fakePng = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
        )

        // 1) Chrome Theme package (no JS/CSS/popup, only theme colors + wallpaper)
        val themeManifest = """
            {
              "manifest_version": 3,
              "name": "Midnight Ocean Theme",
              "version": "1.2",
              "description": "Deep ocean homepage theme",
              "icons": { "128": "icon.png" },
              "theme": {
                "colors": {
                  "frame": [15, 23, 42],
                  "toolbar": [30, 41, 59],
                  "ntp_background": [12, 18, 34],
                  "ntp_text": [248, 250, 252],
                  "ntp_link": [56, 189, 248]
                },
                "images": {
                  "theme_ntp_background": "images/bg.png"
                }
              }
            }
        """.trimIndent()
        val themeCrx = wrapAsCrx3(
            buildBinaryZipArchive(
                textEntries = mapOf("manifest.json" to themeManifest),
                binaryEntries = mapOf("icon.png" to fakePng, "images/bg.png" to fakePng)
            )
        )
        val parsedTheme = BrowserExtensionManager.parseExtensionFromArchiveBytes(
            rawBytes = themeCrx,
            displayName = "theme.crx",
            sourceType = ExtensionSourceType.EXTERNAL_URL,
            chromeStoreId = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        )
        assertEquals(1, parsedTheme.size)
        val themeExt = parsedTheme.first()
        assertTrue(themeExt.hasTheme)
        assertEquals("#0C1222", themeExt.themeNtpBgColor)
        assertEquals("#F8FAFC", themeExt.themeNtpTextColor)
        assertEquals("#1E293B", themeExt.themeToolbarColor)
        assertEquals("#38BDF8", themeExt.themeAccentColor)
        assertTrue(themeExt.themeBgImageDataUri.startsWith("data:image/png;base64,"))
        assertTrue(themeExt.iconDataUri.startsWith("data:image/png;base64,"))

        // Verify persistence round-trip does NOT drop theme-only extensions
        val restoredTheme = BrowserExtensionManager.parseExtensionsJson(
            BrowserExtensionManager.serializeExtensionsJson(listOf(themeExt))
        )
        assertEquals(1, restoredTheme.size)
        assertTrue(restoredTheme.first().hasTheme)
        assertEquals("#0C1222", restoredTheme.first().themeNtpBgColor)

        // 2) New Tab Override package (chrome_url_overrides.newtab)
        val newTabManifest = """
            {
              "manifest_version": 3,
              "name": "Aesthetic New Tab",
              "version": "2.0.0",
              "chrome_url_overrides": { "newtab": "newtab.html" }
            }
        """.trimIndent()
        val newTabCrx = wrapAsCrx3(
            buildBinaryZipArchive(
                textEntries = mapOf(
                    "manifest.json" to newTabManifest,
                    "newtab.html" to "<html><head><link rel=\"stylesheet\" href=\"nt.css\"></head><body><main>Hello NewTab</main></body></html>",
                    "nt.css" to "body { background: #101010; }"
                )
            )
        )
        val parsedNewTab = BrowserExtensionManager.parseExtensionFromArchiveBytes(
            rawBytes = newTabCrx,
            displayName = "newtab.crx",
            sourceType = ExtensionSourceType.EXTERNAL_URL,
            chromeStoreId = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        )
        assertEquals(1, parsedNewTab.size)
        assertTrue(parsedNewTab.first().hasNewTabOverride)
        assertTrue(parsedNewTab.first().newTabHtml.contains("background: #101010"))

        val restoredNewTab = BrowserExtensionManager.parseExtensionsJson(
            BrowserExtensionManager.serializeExtensionsJson(parsedNewTab)
        )
        assertEquals(1, restoredNewTab.size)
        assertTrue(restoredNewTab.first().hasNewTabOverride)
    }

    @Test
    fun testVpnProxyExtensionUnpackingAndProxyConfigParsing() {
        val vpnManifest = """
            {
              "manifest_version": 3,
              "name": "Sample VPN Shield",
              "version": "3.1.0",
              "permissions": ["proxy", "storage", "tabs"],
              "action": {
                "default_title": "Sample VPN Toggle",
                "default_popup": "popup.html"
              },
              "background": {
                "service_worker": "bg.js"
              }
            }
        """.trimIndent()
        val vpnCrx = wrapAsCrx3(
            buildZipArchive(
                mapOf(
                    "manifest.json" to vpnManifest,
                    "popup.html" to "<html><body><button id='btn'>Connect</button></body></html>",
                    "bg.js" to "chrome.runtime.onMessage.addListener(function(m, s, send) { send({ ok: true }); });"
                )
            )
        )
        val parsedVpn = BrowserExtensionManager.parseExtensionFromArchiveBytes(
            rawBytes = vpnCrx,
            displayName = "vpn.crx",
            sourceType = ExtensionSourceType.EXTERNAL_URL,
            chromeStoreId = "cccccccccccccccccccccccccccccccc"
        )
        assertEquals(1, parsedVpn.size)
        val vpnExt = parsedVpn.first()
        assertTrue(vpnExt.hasProxyPermission)
        assertTrue(vpnExt.hasPopupUi)
        assertEquals("Sample VPN Toggle", vpnExt.defaultTitle)
        assertTrue(vpnExt.backgroundJs.contains("chrome.runtime.onMessage"))

        val restoredVpn = BrowserExtensionManager.parseExtensionsJson(
            BrowserExtensionManager.serializeExtensionsJson(listOf(vpnExt))
        )
        assertEquals(1, restoredVpn.size)
        assertTrue(restoredVpn.first().hasProxyPermission)

        // Verify fixed_servers & pac_script parsing for real WebView ProxyController routing
        val fixedJson = JSONObject(
            """
            {
              "value": {
                "mode": "fixed_servers",
                "rules": {
                  "singleProxy": { "scheme": "https", "host": "sg1.vpn.example.com", "port": 443 },
                  "bypassList": ["*.local"]
                }
              }
            }
            """.trimIndent()
        )
        val fixedParsed = ExtensionProxyManager.parseChromeProxyConfig(fixedJson)
        assertNotNull(fixedParsed)
        assertEquals("fixed_servers", fixedParsed!!.mode)
        assertEquals(1, fixedParsed.endpoints.size)
        assertEquals("https://sg1.vpn.example.com:443", fixedParsed.endpoints.first().toProxyRuleUrl())

        val pacJson = JSONObject(
            """
            {
              "value": {
                "mode": "pac_script",
                "pacScript": {
                  "data": "function FindProxyForURL(url, host) { return 'HTTPS nl2.vpn.example.com:8443; SOCKS5 us1.vpn.example.com:1080; DIRECT'; }"
                }
              }
            }
            """.trimIndent()
        )
        val pacParsed = ExtensionProxyManager.parseChromeProxyConfig(pacJson)
        assertNotNull(pacParsed)
        assertEquals(2, pacParsed!!.endpoints.size)
        assertEquals("https://nl2.vpn.example.com:8443", pacParsed.endpoints[0].toProxyRuleUrl())
        assertEquals("socks5://us1.vpn.example.com:1080", pacParsed.endpoints[1].toProxyRuleUrl())

        val manual = ExtensionProxyManager.parseManualProxyEndpoint("socks5://proxy.example.org:1080")
        assertNotNull(manual)
        assertEquals("socks5://proxy.example.org:1080", manual!!.toProxyRuleUrl())
        assertNull(ExtensionProxyManager.parseManualProxyEndpoint("javascript://evil:80"))

        // Verify chrome.proxy + chrome.scripting + chrome.tabs shim never touches host localStorage
        val shim = ChromeWebStoreSupport.buildWebExtensionApiShim(
            extension = vpnExt,
            activeTabUrl = "https://example.org",
            activeTabTitle = "Example"
        )
        assertTrue(shim.contains("proxy:"))
        assertTrue(shim.contains("scripting:"))
        assertTrue(shim.contains("action:"))
        assertFalse("Shim must never access host localStorage", shim.contains("localStorage"))
    }

    @Test
    fun testLargeRealWorldCrxWithHugeUnreferencedRulesetsAndSidePanelInstallsCleanly() {
        val manifest = """
            {
              "manifest_version": 3,
              "name": "Large Real-World Extension",
              "version": "5.0.0",
              "default_locale": "en",
              "permissions": ["storage", "sidePanel"],
              "side_panel": { "default_path": "panel/index.html" },
              "content_scripts": [
                {
                  "matches": ["<all_urls>"],
                  "js": ["content/inject.js"]
                }
              ]
            }
        """.trimIndent()
        // Simulate huge unreferenced 3.5 MB DNR JSON rulesets + 2.5 MB source maps that previously
        // triggered "Ukuran ekstraksi ekstensi melebihi batas memori aman".
        val hugeUnusedRuleset = "[" + "{\"id\":1,\"action\":{\"type\":\"block\"}},".repeat(90_000) + "{}]"
        val hugeSourceMap = "{\"mappings\":\"" + "AAAA;".repeat(400_000) + "\"}"
        val crx = wrapAsCrx3(
            buildZipArchive(
                mapOf(
                    "manifest.json" to manifest,
                    "_locales/en/messages.json" to """{"app":{"message":"OK"}}""",
                    "rulesets/easylist.json" to hugeUnusedRuleset,
                    "rulesets/privacy.json" to hugeUnusedRuleset,
                    "dist/vendor.js.map" to hugeSourceMap,
                    "content/inject.js" to "console.log('loaded');",
                    "panel/index.html" to "<html><head><link rel=\"stylesheet\" href=\"panel.css\"></head><body><h1>Side Panel</h1><script src=\"panel.js\"></script></body></html>",
                    "panel/panel.css" to "h1 { color: #0ea5e9; }",
                    "panel/panel.js" to "console.log('panel ready');"
                )
            )
        )
        val parsed = BrowserExtensionManager.parseExtensionFromArchiveBytes(
            rawBytes = crx,
            displayName = "large.crx",
            sourceType = ExtensionSourceType.EXTERNAL_URL,
            chromeStoreId = "dddddddddddddddddddddddddddddddd"
        )
        assertEquals(1, parsed.size)
        val ext = parsed.first()
        assertEquals("Large Real-World Extension", ext.name)
        assertTrue(ext.jsCode.contains("console.log('loaded')"))
        assertTrue(ext.popupHtml.contains("color: #0ea5e9"))
        assertTrue(ext.popupHtml.contains("console.log('panel ready')"))
    }
}
