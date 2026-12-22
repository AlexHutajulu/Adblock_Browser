package com.example

import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.test.core.app.ApplicationProvider
import com.example.crypto.QuantumKeyVault
import com.example.manager.BiometricLockManager
import com.example.manager.EncryptedPreferencesManager
import com.example.manager.PasswordVaultManager
import com.example.manager.SecurityLogger
import com.example.manager.SettingsManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PasswordVaultTest {

    @Before
    fun setUp() {
        QuantumKeyVault.resetForTest()
        SecurityLogger.clearLog()
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        EncryptedPreferencesManager.getPreferences(ctx).edit().clear().commit()
    }

    @Test
    fun testPasswordVaultEncryptDecryptAndAadBinding() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val secretPw = "Qu4ntum#Safe!Pass2026"
        val secretNotes = "Recovery codes: 4829-1920"

        val item = PasswordVaultManager.createEncryptedItem(
            context = ctx,
            originInput = "https://www.github.com/login",
            siteName = "GitHub",
            username = "alex@example.com",
            password = secretPw,
            notes = secretNotes
        )

        assertEquals("https://github.com", item.origin)
        assertFalse("Encrypted password must not contain plaintext", item.encryptedPasswordPq.contains(secretPw))
        assertFalse("Encrypted notes must not contain plaintext", item.encryptedNotesPq.contains(secretNotes))

        val decrypted = PasswordVaultManager.decryptItem(ctx, item)
        assertEquals("GitHub", decrypted.siteName)
        assertEquals("https://github.com", decrypted.origin)
        assertEquals("alex@example.com", decrypted.username)
        assertEquals(secretPw, decrypted.password)
        assertEquals(secretNotes, decrypted.notes)

        // Cross-origin substitution (row-swap) MUST fail AAD authentication
        val originSwapped = item.copy(origin = "https://evil.example")
        var originSwapRejected = false
        try {
            PasswordVaultManager.decryptItem(ctx, originSwapped)
        } catch (_: SecurityException) {
            originSwapRejected = true
        }
        assertTrue("Origin-swapped credential must be rejected by Cascade AEAD AAD", originSwapRejected)

        // Cross-field swap (notes ciphertext copied into password field) MUST fail AAD authentication
        val fieldSwapped = item.copy(encryptedPasswordPq = item.encryptedNotesPq)
        var fieldSwapRejected = false
        try {
            PasswordVaultManager.decryptItem(ctx, fieldSwapped)
        } catch (_: SecurityException) {
            fieldSwapRejected = true
        }
        assertTrue("Field-swapped ciphertext must be rejected by AAD domain separation", fieldSwapRejected)
    }

    @Test
    fun testPasswordVaultSurvivesPostQuantumKeyRotation() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val secretPw = "Rotate-Proof-Quantum-Key!99"

        val item = PasswordVaultManager.createEncryptedItem(
            context = ctx,
            originInput = "mail.proton.me",
            siteName = "Proton Mail",
            username = "alex",
            password = secretPw,
            notes = "2FA enabled"
        )

        val rotation = QuantumKeyVault.rotateKeys(ctx)
        assertTrue("Key rotation must succeed: ${rotation.errorMessage}", rotation.success)
        assertEquals(2, rotation.newEpoch)

        // Previously encrypted PasswordItem must decrypt cleanly under the atomically re-wrapped DEK
        val afterRotation = PasswordVaultManager.decryptItem(ctx, item)
        assertEquals(secretPw, afterRotation.password)
        assertEquals("2FA enabled", afterRotation.notes)
    }

    @Test
    fun testCsprngPasswordGeneratorAndEntropyScoring() {
        val pw1 = PasswordVaultManager.generateStrongPassword(
            length = 24,
            includeUppercase = true,
            includeLowercase = true,
            includeDigits = true,
            includeSymbols = true
        )
        val pw2 = PasswordVaultManager.generateStrongPassword(
            length = 24,
            includeUppercase = true,
            includeLowercase = true,
            includeDigits = true,
            includeSymbols = true
        )

        assertEquals(24, pw1.length)
        assertNotEquals("CSPRNG generator must produce distinct passwords", pw1, pw2)
        assertTrue(pw1.any { it in 'A'..'Z' })
        assertTrue(pw1.any { it in 'a'..'z' })
        assertTrue(pw1.any { it in '0'..'9' })
        assertTrue(pw1.any { !it.isLetterOrDigit() })

        val quantumStrength = PasswordVaultManager.estimatePasswordStrength(pw1)
        assertEquals(PasswordVaultManager.PasswordStrengthLevel.QUANTUM_GRADE, quantumStrength.level)
        assertTrue("24-char full-charset password should exceed 110 bits", quantumStrength.entropyBits >= 110)

        val weakStrength = PasswordVaultManager.estimatePasswordStrength("123456")
        assertEquals(PasswordVaultManager.PasswordStrengthLevel.WEAK, weakStrength.level)
    }

    @Test
    fun testBiometricLockSdkAuthenticatorCompatibilityAndDefaultEnabled() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertTrue("Password Vault biometric lock should default to enabled", SettingsManager(ctx).vaultBiometricLockEnabled)

        assertEquals(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            BiometricLockManager.allowedAuthenticatorsForSdk(Build.VERSION_CODES.R)
        )
        assertEquals(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            BiometricLockManager.allowedAuthenticatorsForSdk(Build.VERSION_CODES.Q)
        )
    }

    @Test
    fun testQuantumBackupSealOpenRoundTripAndPassphraseProtection() {
        val payload = com.example.crypto.QuantumBackupManager.BackupPayload(
            bookmarks = listOf(
                com.example.crypto.QuantumBackupManager.BackupBookmark("GitHub", "https://github.com", 1000L),
                com.example.crypto.QuantumBackupManager.BackupBookmark("EvilJS", "javascript:alert(1)", 1001L)
            ),
            quickLinks = listOf(
                com.example.manager.QuickLink("q1", "Docs", "https://developer.android.com", true, 0),
                com.example.manager.QuickLink("q2", "BadFile", "file:///etc/passwd", true, 1)
            ),
            adBlockWhitelist = setOf("example.com", "trusted.org"),
            passwords = listOf(
                com.example.crypto.QuantumBackupManager.BackupPassword(
                    origin = "https://github.com",
                    siteName = "GitHub",
                    username = "alex@example.com",
                    password = "SuperStrong#Backup2026",
                    notes = "Primary account",
                    createdAt = 2000L
                )
            )
        )

        // Short passphrase (< 10 chars) must be rejected
        var shortRejected = false
        try {
            com.example.crypto.QuantumBackupManager.sealBackup(
                payload = payload,
                passphrase = "short".toCharArray(),
                memoryKb = 8192,
                iterations = 1,
                parallelism = 1
            )
        } catch (_: IllegalArgumentException) {
            shortRejected = true
        }
        assertTrue("Short backup passphrase must be rejected", shortRejected)

        val exportPass = "My-Quantum-Backup-Passphrase!2026".toCharArray()
        val sealed = com.example.crypto.QuantumBackupManager.sealBackup(
            payload = payload,
            passphrase = exportPass,
            memoryKb = 8192,
            iterations = 1,
            parallelism = 1
        )
        assertTrue("Caller passphrase array must be wiped after seal", exportPass.all { it == '\u0000' })

        // Wrong passphrase must fail authentication
        var wrongPassRejected = false
        try {
            com.example.crypto.QuantumBackupManager.openBackup(sealed, "Wrong-Passphrase-12345".toCharArray())
        } catch (_: SecurityException) {
            wrongPassRejected = true
        }
        assertTrue("Wrong passphrase must throw SecurityException", wrongPassRejected)

        // 1-bit tamper must fail Cascade AEAD verification
        val tampered = sealed.copyOf().also { it[it.lastIndex - 3] = (it[it.lastIndex - 3].toInt() xor 0x20).toByte() }
        var tamperRejected = false
        try {
            com.example.crypto.QuantumBackupManager.openBackup(tampered, "My-Quantum-Backup-Passphrase!2026".toCharArray())
        } catch (_: SecurityException) {
            tamperRejected = true
        }
        assertTrue("Tampered .alexvault must throw SecurityException", tamperRejected)

        // Valid open recovers safe data and strips unsafe javascript:/file: URLs
        val opened = com.example.crypto.QuantumBackupManager.openBackup(
            sealed,
            "My-Quantum-Backup-Passphrase!2026".toCharArray()
        )
        assertEquals(1, opened.bookmarks.size)
        assertEquals("https://github.com", opened.bookmarks[0].url)
        assertEquals(1, opened.quickLinks.size)
        assertEquals("https://developer.android.com", opened.quickLinks[0].url)
        assertEquals(setOf("example.com", "trusted.org"), opened.adBlockWhitelist)
        assertEquals(1, opened.passwords.size)
        assertEquals("SuperStrong#Backup2026", opened.passwords[0].password)
    }

    @Test
    fun testSignedAuditReportContainsSha3ChainAndMlDsa87Signature() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        SecurityLogger.logSecurityEvent(
            type = SecurityLogger.EventType.CRYPTO_SELF_TEST_PASSED,
            component = "AuditTest",
            message = "Self-test verified",
            severity = "INFO"
        )
        val report = SecurityLogger.exportSignedAuditReport(ctx)
        assertTrue(report.contains("CHAIN_VALID=true"))
        assertTrue(report.contains("HEAD_SHA3_512="))
        assertTrue(report.contains("---BEGIN ML-DSA-87+ED25519 SIGNATURE---"))
        assertFalse(report.contains("UNAVAILABLE:"))
    }
}
