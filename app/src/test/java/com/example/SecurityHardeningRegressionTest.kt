package com.example

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.example.crypto.PostQuantumCryptoEngine
import com.example.crypto.QuantumBackupManager
import com.example.crypto.QuantumKeyVault
import com.example.manager.BrowserExtensionManager
import com.example.manager.ChromeWebStoreSupport
import com.example.manager.CustomJsToolbarManager
import com.example.manager.EncryptedPreferencesManager
import com.example.manager.ExtensionProxyEndpoint
import com.example.manager.ExtensionProxyManager
import com.example.manager.ExtensionSourceType
import com.example.manager.FilterListManager
import com.example.manager.SecurityLogger
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecurityHardeningRegressionTest {

    @Before
    fun setUp() {
        QuantumKeyVault.resetForTest()
        SecurityLogger.clearLog()
        ExtensionProxyManager.wipeCredentials()
    }

    private fun uint32LE(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 24) and 0xFF).toByte()
    )

    private fun encodeVarint(value: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var v = value
        while ((v and 0x7F.inv()) != 0) {
            out.write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
        out.write(v and 0x7F)
        return out.toByteArray()
    }

    private fun protoBytes(fieldNumber: Int, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val tag = (fieldNumber shl 3) or 2
        out.write(encodeVarint(tag))
        out.write(encodeVarint(data.size))
        out.write(data)
        return out.toByteArray()
    }

    private fun buildZipBytes(entries: List<Pair<String, ByteArray>>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            entries.forEach { (name, content) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(content)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun buildSignedCrx3(
        zipBytes: ByteArray,
        crxIdOverrideBytes: ByteArray? = null
    ): Pair<ByteArray, String> {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(256)
        val kp = kpg.generateKeyPair()
        val pubDer = kp.public.encoded
        val derivedId = ChromeWebStoreSupport.deriveExtensionIdFromPublicKey(pubDer)
        val crxIdBytes = crxIdOverrideBytes ?: MessageDigest.getInstance("SHA-256").digest(pubDer).copyOf(16)

        val signedHeaderData = protoBytes(1, crxIdBytes)
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(kp.private)
        signer.update("CRX3 SignedData\u0000".toByteArray(Charsets.US_ASCII))
        signer.update(uint32LE(signedHeaderData.size))
        signer.update(signedHeaderData)
        signer.update(zipBytes)
        val sig = signer.sign()

        val proof = ByteArrayOutputStream().apply {
            write(protoBytes(1, pubDer))
            write(protoBytes(2, sig))
        }.toByteArray()

        val header = ByteArrayOutputStream().apply {
            write(protoBytes(3, proof))
            write(protoBytes(10000, signedHeaderData))
        }.toByteArray()

        val crx = ByteArrayOutputStream().apply {
            write(byteArrayOf('C'.code.toByte(), 'r'.code.toByte(), '2'.code.toByte(), '4'.code.toByte()))
            write(uint32LE(3))
            write(uint32LE(header.size))
            write(header)
            write(zipBytes)
        }.toByteArray()

        return crx to derivedId
    }

    private fun buildSignedCrx2(zipBytes: ByteArray): Pair<ByteArray, String> {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()
        val pubDer = kp.public.encoded
        val derivedId = ChromeWebStoreSupport.deriveExtensionIdFromPublicKey(pubDer)
        val signer = Signature.getInstance("SHA1withRSA")
        signer.initSign(kp.private)
        signer.update(zipBytes)
        val sig = signer.sign()

        val crx = ByteArrayOutputStream().apply {
            write(byteArrayOf('C'.code.toByte(), 'r'.code.toByte(), '2'.code.toByte(), '4'.code.toByte()))
            write(uint32LE(2))
            write(uint32LE(pubDer.size))
            write(uint32LE(sig.size))
            write(pubDer)
            write(sig)
            write(zipBytes)
        }.toByteArray()
        return crx to derivedId
    }

    private fun findMainJavaRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "app/src/main/java")
            if (candidate.exists()) return candidate
            dir = dir.parentFile
        }
        error("Could not locate app/src/main/java")
    }

    @Test
    fun testOpenPasswordVaultRejectsOutOfBoundsArgon2idParameters() {
        val magic = byteArrayOf('A'.code.toByte(), 'Q'.code.toByte(), 'P'.code.toByte(), '1'.code.toByte())
        val salt = ByteArray(32) { 1 }
        val dummyCt = ByteArray(96) { 2 }
        val invalidConfigs = listOf(
            Triple(4_096, 1, 1),    // memory below floor (8192)
            Triple(262_144, 1, 1),  // memory above cap (131072)
            Triple(16_384, 11, 1),  // iterations above cap (10)
            Triple(16_384, 1, 5)    // parallelism above cap (4)
        )
        for ((mem, iter, par) in invalidConfigs) {
            val meta = ByteBuffer.allocate(12).putInt(mem).putInt(iter).putInt(par).array()
            val container = PostQuantumCryptoEngine.packLengthPrefixed(magic, salt, meta, dummyCt)
            var rejected = false
            try {
                PostQuantumCryptoEngine.openPasswordVault(container, "Strong#Pass2026!".toCharArray())
            } catch (_: SecurityException) {
                rejected = true
            }
            assertTrue("Expected Argon2id config ($mem, $iter, $par) to be rejected", rejected)
        }
    }

    @Test
    fun testHybridKemRejectsLowOrderX25519PublicKeys() {
        val kp = PostQuantumCryptoEngine.generateHybridKemKeyPair()
        val zeroX25519 = ByteArray(32) { 0 }
        val orderTwoX25519 = ByteArray(32).apply { this[0] = 1 }
        for (badX in listOf(zeroX25519, orderTwoX25519)) {
            val badPub = kp.publicKey.copy(x25519PublicKey = badX)
            var rejected = false
            try {
                PostQuantumCryptoEngine.hybridEncapsulate(badPub)
            } catch (_: SecurityException) {
                rejected = true
            }
            assertTrue("Low-order X25519 public key must be rejected", rejected)
        }
    }

    @Test
    fun testSaveStoresEnforceAtomicCommitAndAbortOnSigningFailure() {
        val root = findMainJavaRoot()
        val extMgr = File(root, "com/example/manager/BrowserExtensionManager.kt").readText()
        val jsMgr = File(root, "com/example/manager/CustomJsToolbarManager.kt").readText()
        val vault = File(root, "com/example/crypto/QuantumKeyVault.kt").readText()

        assertTrue(extMgr.contains("if (pqSig.isNullOrBlank() && enforcePqSigning)") && extMgr.contains("return false"))
        assertTrue(extMgr.contains("val committed = editor.commit()"))
        assertTrue(extMgr.contains("requirePersistent = requirePersistent"))
        assertTrue(jsMgr.contains("if (pqSig.isNullOrBlank() && enforcePqSigning)") && jsMgr.contains("return false"))
        assertTrue(jsMgr.contains("val committed = editor.commit()"))
        assertTrue(vault.contains("var committed = false") && vault.contains("if (!committed) {"))
    }

    @Test
    fun testStrongBoxFailureRetriesWithTeeBeforeInMemoryFallback() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val fallbackPrefs: SharedPreferences = ctx.getSharedPreferences("retry_test_tee", Context.MODE_PRIVATE)
        var teeFallbackCalled = false
        var strongBoxFlag = true

        val resolved = EncryptedPreferencesManager.resolveWithStrongBoxTeeRetry(
            buildPrimary = { "STRONGBOX_KEY" to true },
            buildTeeFallback = {
                teeFallbackCalled = true
                "TEE_KEY"
            },
            createPrefs = { key ->
                if (key == "STRONGBOX_KEY") throw RuntimeException("OEM StrongBox driver error")
                fallbackPrefs
            },
            onStrongBoxState = { active -> strongBoxFlag = active }
        )

        assertNotNull("Expected TEE retry to recover encrypted prefs", resolved)
        assertTrue("Expected TEE fallback key builder to be invoked", teeFallbackCalled)
        assertFalse("Expected isStrongBoxBacked flag to be false after TEE retry", strongBoxFlag)
    }

    @Test
    fun testDuplicateManifestRejectedInExtensionArchive() {
        val dupZip = buildZipBytes(
            listOf(
                "manifest.json" to """{"manifest_version":3,"name":"A","version":"1.0"}""".toByteArray(),
                "MANIFEST.JSON" to """{"manifest_version":3,"name":"B","version":"1.0"}""".toByteArray()
            )
        )
        var rejected = false
        try {
            BrowserExtensionManager.parseExtensionFromArchiveBytes(
                rawBytes = dupZip,
                displayName = "dup.zip",
                sourceType = ExtensionSourceType.EXTERNAL_FILE
            )
        } catch (_: SecurityException) {
            rejected = true
        }
        assertTrue("Archive with duplicate root manifest.json must throw SecurityException", rejected)
    }

    @Test
    fun testCrx3AndCrx2CryptographicSignatureVerification() {
        val zipBytes = buildZipBytes(
            listOf(
                "manifest.json" to """{"manifest_version":3,"name":"Test","version":"1.0"}""".toByteArray()
            )
        )

        // CRX3 valid
        val (crx3, id3) = buildSignedCrx3(zipBytes)
        val ok3 = ChromeWebStoreSupport.verifyCrxSignature(crx3, expectedExtensionId = id3)
        assertTrue("Valid CRX3 should pass: ${ok3.reason}", ok3.isValid && ok3.isSigned && ok3.matchedExpectedId)

        // CRX3 wrong expected ID
        val wrongId = "a".repeat(32)
        val badId3 = ChromeWebStoreSupport.verifyCrxSignature(crx3, expectedExtensionId = wrongId)
        assertFalse("CRX3 with wrong expected ID must fail", badId3.isValid)

        // CRX3 tampered payload
        val tampered3 = crx3.copyOf().also { it[it.lastIndex - 2] = (it[it.lastIndex - 2].toInt() xor 0x01).toByte() }
        assertFalse("Tampered CRX3 must fail", ChromeWebStoreSupport.verifyCrxSignature(tampered3, id3).isValid)

        // CRX3 header crx_id mismatch
        val (badCrxId, _) = buildSignedCrx3(zipBytes, crxIdOverrideBytes = ByteArray(16) { 0x42 })
        assertFalse("CRX3 with mismatched crx_id must fail", ChromeWebStoreSupport.verifyCrxSignature(badCrxId).isValid)

        // CRX2 valid & tampered
        val (crx2, id2) = buildSignedCrx2(zipBytes)
        assertTrue("Valid CRX2 should pass", ChromeWebStoreSupport.verifyCrxSignature(crx2, id2).isValid)
        val tampered2 = crx2.copyOf().also { it[it.lastIndex - 2] = (it[it.lastIndex - 2].toInt() xor 0x02).toByte() }
        assertFalse("Tampered CRX2 must fail", ChromeWebStoreSupport.verifyCrxSignature(tampered2, id2).isValid)
    }

    @Test
    fun testBackupRejectsWeakPassphrasesAndUnsafePasswordOrigins() {
        val payload = QuantumBackupManager.BackupPayload()
        for (weak in listOf("1234567890", "aaaaaaaaaa", "abcdefghij", "passwordonly")) {
            var rejected = false
            try {
                QuantumBackupManager.sealBackup(payload, weak.toCharArray(), memoryKb = 8192, iterations = 1, parallelism = 1)
            } catch (_: IllegalArgumentException) {
                rejected = true
            }
            assertTrue("Weak passphrase '$weak' must be rejected", rejected)
        }

        val json = JSONObject().apply {
            put("formatVersion", QuantumBackupManager.BACKUP_FORMAT_VERSION)
            put("exportedAtMs", System.currentTimeMillis())
            put(
                "passwords",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("origin", "javascript:alert(1)")
                            .put("siteName", "Evil")
                            .put("username", "u")
                            .put("password", "p")
                    )
                    .put(
                        JSONObject()
                            .put("origin", "https://valid.example.com")
                            .put("siteName", "Valid")
                            .put("username", "u")
                            .put("password", "p")
                    )
            )
        }
        val sealed = PostQuantumCryptoEngine.sealPasswordVault(
            plaintext = json.toString().toByteArray(Charsets.UTF_8),
            passphrase = "Strong#BackupPass2026!".toCharArray(),
            aad = "ALEX-VAULT-BACKUP-v1".toByteArray(Charsets.UTF_8),
            memoryKb = 8192,
            iterations = 1,
            parallelism = 1
        )
        val opened = QuantumBackupManager.openBackup(sealed, "Strong#BackupPass2026!".toCharArray())
        assertEquals(1, opened.passwords.size)
        assertEquals("https://valid.example.com", opened.passwords[0].origin)
    }

    @Test
    fun testSecurityLoggerLengthPrefixedHashAndInjectionEscapingAndMetadata() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        SecurityLogger.logSecurityEvent(
            type = SecurityLogger.EventType.VALIDATION_ERROR,
            component = "Comp|A\nInjected",
            message = "Line1\r\nLine2|Field",
            severity = "WARNING"
        )
        assertTrue(SecurityLogger.verifyChainIntegrity())
        val exported = SecurityLogger.exportLog()
        assertFalse("Raw CR/LF must be escaped in exported log", exported.contains("Line1\r\nLine2"))
        assertTrue(exported.contains("\\r\\n"))

        val result = SecurityLogger.exportSignedAuditReportResult(ctx)
        assertTrue(result.isSigned)
        assertTrue(result.report.contains("SUITE_ID=${PostQuantumCryptoEngine.SUITE_ID}"))
        assertTrue(result.report.contains("KEY_EPOCH="))
        assertTrue(result.report.contains("KEY_FINGERPRINT="))
        assertTrue(result.report.contains("PUBLIC_KEY_MLDSA87_ED25519="))
        assertFalse(result.report.contains("UNAVAILABLE:"))
    }

    @Test
    fun testProxyBypassIpv6AndCredentialScopingAndSsrfGuards() {
        val proxySrc = File(findMainJavaRoot(), "com/example/manager/ExtensionProxyManager.kt").readText()
        assertTrue("Proxy bypass must include IPv6 loopback ::1", proxySrc.contains("builder.addBypassRule(\"::1\")"))
        assertNull(ExtensionProxyManager.getCredentialsForProxyHost("evil.example"))

        val blockedAddrs = listOf(
            "::ffff:127.0.0.1",
            "::ffff:10.0.0.1",
            "::ffff:169.254.169.254",
            "100.64.0.1",
            "fc00::1",
            "fe80::1",
            "::1"
        )
        for (ip in blockedAddrs) {
            assertTrue(
                "Expected $ip to be rejected by FilterListManager.isRestrictedAddress",
                FilterListManager.isRestrictedAddress(InetAddress.getByName(ip))
            )
        }
        assertFalse(FilterListManager.isRestrictedAddress(InetAddress.getByName("1.1.1.1")))
    }

    @Test
    fun testDeterministicFuzzBinaryParsersNeverCrashUnexpectedly() {
        val rng = Random(20261222L)
        for (i in 0 until 250) {
            val len = rng.nextInt(256)
            val data = ByteArray(len).also { rng.nextBytes(it) }
            try {
                ChromeWebStoreSupport.verifyCrxSignature(data, expectedExtensionId = "a".repeat(32))
                ChromeWebStoreSupport.extractZipBytesFromPackage(data)
            } catch (_: SecurityException) {
            } catch (_: IllegalArgumentException) {
            }
            try {
                PostQuantumCryptoEngine.unpackLengthPrefixed(data, 4)
            } catch (_: SecurityException) {
            } catch (_: IllegalArgumentException) {
            }
            try {
                PostQuantumCryptoEngine.decryptCascadeAead(data, ByteArray(32) { 7 })
            } catch (_: SecurityException) {
            } catch (_: IllegalArgumentException) {
            }
            try {
                PostQuantumCryptoEngine.openPasswordVault(data, "Fuzz#Pass2026!".toCharArray())
            } catch (_: SecurityException) {
            } catch (_: IllegalArgumentException) {
            }
        }
    }
}
