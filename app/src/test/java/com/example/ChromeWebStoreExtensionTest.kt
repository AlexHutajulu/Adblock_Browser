package com.example

import com.example.manager.BrowserExtension
import com.example.manager.BrowserExtensionManager
import com.example.manager.ChromeWebStoreSupport
import com.example.manager.ExtensionRunAt
import com.example.manager.ExtensionSourceType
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
}
