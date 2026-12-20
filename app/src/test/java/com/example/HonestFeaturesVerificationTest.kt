package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.DownloadRepository
import com.example.manager.AbpRuleEngine
import com.example.manager.AppDownloadManager
import com.example.manager.DownloadHelper
import com.example.manager.PasswordVaultManager
import com.example.manager.SettingsManager
import com.example.ui.components.buildNavigationHeaders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HonestFeaturesVerificationTest {

    @Test
    fun downloadAccelerationResolvesHonestBoundedThreadCounts() {
        assertEquals(1, DownloadHelper.resolveParallelConnections("1"))
        assertEquals(1, DownloadHelper.resolveParallelConnections("1x"))
        assertEquals(1, DownloadHelper.resolveParallelConnections("Normal"))
        assertEquals(2, DownloadHelper.resolveParallelConnections("2"))
        assertEquals(4, DownloadHelper.resolveParallelConnections("4"))
        assertEquals(4, DownloadHelper.resolveParallelConnections("Fast"))
        assertEquals(4, DownloadHelper.resolveParallelConnections("Balanced"))
        assertEquals(8, DownloadHelper.resolveParallelConnections("8"))
        assertEquals(8, DownloadHelper.resolveParallelConnections("16"))
        assertEquals(1, DownloadHelper.resolveParallelConnections("0"))
        assertEquals(4, DownloadHelper.resolveParallelConnections("unknown"))
        assertEquals(4, DownloadHelper.resolveParallelConnections(null))
    }

    @Test
    fun downloadHelperPropagatesParallelConnectionsToDownloadManager() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = AppDatabase.getDatabase(context)
        val repo = DownloadRepository(db.downloadDao())
        val adm = AppDownloadManager(context, repo, CoroutineScope(Dispatchers.IO))

        DownloadHelper.downloadFile(
            context = context,
            url = "https://example.com/single-stream.bin",
            userAgent = "AlexBrowserTest",
            contentDisposition = "attachment; filename=\"single-stream.bin\"",
            mimeType = "application/octet-stream",
            downloadAcceleration = "1",
            isIncognito = true,
            appDownloadManager = adm
        )
        DownloadHelper.downloadFile(
            context = context,
            url = "https://example.com/parallel-8x.bin",
            userAgent = "AlexBrowserTest",
            contentDisposition = "attachment; filename=\"parallel-8x.bin\"",
            mimeType = "application/octet-stream",
            downloadAcceleration = "8",
            isIncognito = true,
            appDownloadManager = adm
        )

        val entries = adm.activeDownloads.value.values
        val singleEntry = entries.firstOrNull { it.url == "https://example.com/single-stream.bin" }
        val parallelEntry = entries.firstOrNull { it.url == "https://example.com/parallel-8x.bin" }

        assertEquals(1, singleEntry?.parallelConnections)
        assertEquals(8, parallelEntry?.parallelConnections)
        adm.clearIncognitoEntries()
    }

    @Test
    fun settingsManagerNormalizesDownloadAccelerationDefaultAndWrites() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = SettingsManager(context)
        settings.downloadAcceleration = "Balanced"
        assertEquals("4", settings.downloadAcceleration)
        settings.downloadAcceleration = "16"
        assertEquals("8", settings.downloadAcceleration)
        settings.downloadAcceleration = "1"
        assertEquals("1", settings.downloadAcceleration)
    }

    @Test
    fun dataSaverSendsStandardSaveDataHeaderWhenEnabled() {
        val offHeaders = buildNavigationHeaders(dataSaverEnabled = false)
        assertEquals("1", offHeaders["DNT"])
        assertFalse("Save-Data must not be sent when Data Saver is off", offHeaders.containsKey("Save-Data"))

        val onHeaders = buildNavigationHeaders(dataSaverEnabled = true)
        assertEquals("1", onHeaders["DNT"])
        assertEquals("on", onHeaders["Save-Data"])
    }

    @Test
    fun passwordVaultAutofillEnforcesStrictOriginMatching() {
        assertTrue(
            PasswordVaultManager.isOriginMatchForAutofill(
                credentialOrigin = "https://github.com",
                pageUrl = "https://github.com/login?return_to=%2Fsettings"
            )
        )
        assertFalse(
            "Must reject HTTPS->HTTP scheme downgrade",
            PasswordVaultManager.isOriginMatchForAutofill(
                credentialOrigin = "https://github.com",
                pageUrl = "http://github.com/login"
            )
        )
        assertFalse(
            "Must reject lookalike domain",
            PasswordVaultManager.isOriginMatchForAutofill(
                credentialOrigin = "https://github.com",
                pageUrl = "https://evil-github.com/login"
            )
        )
        assertFalse(
            "Must reject subdomain mismatch",
            PasswordVaultManager.isOriginMatchForAutofill(
                credentialOrigin = "https://github.com",
                pageUrl = "https://gist.github.com/login"
            )
        )
        assertFalse(
            "Must reject blank URL",
            PasswordVaultManager.isOriginMatchForAutofill(
                credentialOrigin = "https://github.com",
                pageUrl = ""
            )
        )
    }

    @Test
    fun passwordVaultFillScriptSafelyEscapesSpecialCharacters() {
        val script = PasswordVaultManager.buildSafeCredentialFillScript(
            username = "user'\"\\<script>@example.com",
            password = "p@ss\nline2\"'\\;"
        )
        assertTrue(script.contains("HTMLInputElement.prototype"))
        assertTrue(script.contains("dispatchEvent(new Event('input'"))
        assertTrue(script.contains("dispatchEvent(new Event('change'"))
        assertFalse("Raw unescaped newline must not break JS string literal", script.contains("p@ss\nline2"))
    }

    @Test
    fun thirdPartyCheckDistinguishesFirstPartyAndThirdPartyHosts() {
        assertFalse(AbpRuleEngine.isThirdParty("cdn.example.com", "www.example.com"))
        assertTrue(AbpRuleEngine.isThirdParty("tracker.adnetwork.net", "www.example.com"))
    }
}
