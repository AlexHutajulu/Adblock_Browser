package com.example.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import android.util.Log
import com.example.crypto.PostQuantumCryptoEngine
import com.example.crypto.QuantumKeyVault
import com.example.manager.EncryptedPreferencesManager
import com.example.manager.SecurityLogger

class DatabaseKeyUnavailableException(
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

/**
 * Manages the SQLCipher database passphrase using Multi-Layer Post-Quantum Key Wrapping:
 * - Layer 1: Hardware-backed Android Keystore (StrongBox HSM / TEE) via [EncryptedPreferencesManager]
 * - Layer 2: Hybrid Post-Quantum KEM (ML-KEM-1024 + X25519) + Cascade AEAD (AES-256-GCM + XChaCha20-Poly1305)
 * - Layer 3: Hybrid Post-Quantum Signature (ML-DSA-87 + Ed25519) authentication over the wrapped key envelope
 *
 * [AppDatabase] owns the Room schema.
 */
object AppDatabaseEncrypted {
    private const val TAG = "AppDatabaseEncrypted"
    internal const val ENCRYPTED_DB_NAME = "alex_browser_database_encrypted"
    internal const val KEY_DB_PASSPHRASE = "db_passphrase"
    internal const val KEY_DB_PASSPHRASE_PQ_ENVELOPE = "db_passphrase_pq_envelope_v1"
    private val DB_PASSPHRASE_AAD = "alex-browser-sqlcipher-db-passphrase-v1".toByteArray(Charsets.UTF_8)

    fun isPostQuantumWrapped(context: Context): Boolean {
        return try {
            val appContext = context.applicationContext ?: context
            val prefs = EncryptedPreferencesManager.getPreferences(appContext)
            !prefs.getString(KEY_DB_PASSPHRASE_PQ_ENVELOPE, null).isNullOrBlank()
        } catch (_: Throwable) {
            false
        }
    }

    fun getDatabasePassphrase(
        context: Context,
        encryptedDbExistsOverride: Boolean? = null
    ): String {
        val appContext = context.applicationContext ?: context
        val encryptedFile = appContext.getDatabasePath(ENCRYPTED_DB_NAME)
        val encryptedDbExists = encryptedDbExistsOverride
            ?: (encryptedFile.exists() && encryptedFile.length() > 0L)
        val isRobolectric = android.os.Build.FINGERPRINT?.lowercase()?.contains("robolectric") == true

        val prefs = try {
            val candidate = EncryptedPreferencesManager.getPreferences(appContext)
            if (!EncryptedPreferencesManager.isPersistentBacked(candidate) && !isRobolectric) {
                throw DatabaseKeyUnavailableException(
                    "Penyimpanan kunci terenkripsi persisten tidak tersedia; menolak membuat atau membuka DB dengan kunci sementara."
                )
            }
            candidate
        } catch (e: DatabaseKeyUnavailableException) {
            throw e
        } catch (e: Exception) {
            throw DatabaseKeyUnavailableException("Tidak dapat mengakses penyimpanan kunci terenkripsi", e)
        }

        // 1. Prefer Post-Quantum Hybrid-wrapped passphrase envelope when present.
        val wrappedEnvelope = try {
            prefs.getString(KEY_DB_PASSPHRASE_PQ_ENVELOPE, null)?.trim().orEmpty()
        } catch (e: Exception) {
            throw DatabaseKeyUnavailableException("Gagal membaca amplop kunci pasca-kuantum database", e)
        }

        if (wrappedEnvelope.isNotEmpty()) {
            val unwrappedBytes = try {
                QuantumKeyVault.unwrapSecret(
                    context = appContext,
                    encodedEnvelope = wrappedEnvelope,
                    aad = DB_PASSPHRASE_AAD,
                    requirePersistent = !isRobolectric
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed to unwrap Post-Quantum DB passphrase envelope: ${e.message}")
                SecurityLogger.logEncryptionFailed(TAG, "PQ DB passphrase envelope verification/unwrap failed", e)
                throw DatabaseKeyUnavailableException(
                    "Gagal memverifikasi atau membuka kunci pasca-kuantum database; file lama dipertahankan utuh.",
                    e
                )
            }
            return try {
                val passphrase = String(unwrappedBytes, Charsets.UTF_8).trim()
                if (passphrase.isEmpty()) {
                    throw DatabaseKeyUnavailableException("Passphrase database hasil dekripsi kosong")
                }
                passphrase
            } finally {
                PostQuantumCryptoEngine.wipeBytes(unwrappedBytes)
            }
        }

        // 2. Seamless non-destructive migration from legacy raw key to Post-Quantum wrapped envelope.
        val storedLegacy = try {
            prefs.getString(KEY_DB_PASSPHRASE, null)?.trim().orEmpty()
        } catch (e: Exception) {
            throw DatabaseKeyUnavailableException("Gagal membaca passphrase database dari penyimpanan kunci", e)
        }

        if (storedLegacy.isNotEmpty()) {
            upgradeLegacyPassphraseToPqEnvelope(appContext, prefs, storedLegacy, !isRobolectric)
            return storedLegacy
        }

        // 3. Never regenerate a passphrase if an encrypted database already exists on disk.
        if (encryptedDbExists) {
            Log.e(
                TAG,
                "Passphrase missing while encrypted database file already exists; refusing to overwrite key"
            )
            throw DatabaseKeyUnavailableException(
                "Passphrase untuk database terenkripsi yang sudah ada tidak ditemukan; kunci tidak ditimpa demi mencegah kerusakan data."
            )
        }

        // 4. Fresh install: generate cryptographically secure 256-bit passphrase and wrap with Hybrid PQ KEM+DSA.
        val randomBytes = ByteArray(32)
        java.security.SecureRandom().nextBytes(randomBytes)
        val newPassphrase = randomBytes.joinToString("") { "%02x".format(it) }
        PostQuantumCryptoEngine.wipeBytes(randomBytes)

        val passphraseBytes = newPassphrase.toByteArray(Charsets.UTF_8)
        val envelope = try {
            QuantumKeyVault.wrapSecret(
                context = appContext,
                secret = passphraseBytes,
                aad = DB_PASSPHRASE_AAD,
                requirePersistent = !isRobolectric
            )
        } catch (e: Exception) {
            throw DatabaseKeyUnavailableException("Gagal membungkus kunci database dengan kriptografi pasca-kuantum", e)
        } finally {
            PostQuantumCryptoEngine.wipeBytes(passphraseBytes)
        }

        // Verify round-trip unwrap BEFORE committing so we never persist an unreadable envelope.
        val verifiedBytes = QuantumKeyVault.unwrapSecret(
            context = appContext,
            encodedEnvelope = envelope,
            aad = DB_PASSPHRASE_AAD,
            requirePersistent = !isRobolectric
        )
        val verifiedMatch = try {
            String(verifiedBytes, Charsets.UTF_8) == newPassphrase
        } finally {
            PostQuantumCryptoEngine.wipeBytes(verifiedBytes)
        }
        if (!verifiedMatch) {
            throw DatabaseKeyUnavailableException("Verifikasi round-trip kunci pasca-kuantum database gagal")
        }

        val committed = prefs.edit()
            .putString(KEY_DB_PASSPHRASE_PQ_ENVELOPE, envelope)
            .remove(KEY_DB_PASSPHRASE)
            .commit()
        val storedBack = prefs.getString(KEY_DB_PASSPHRASE_PQ_ENVELOPE, null)
        if (!committed || storedBack != envelope) {
            throw DatabaseKeyUnavailableException("Gagal menyimpan amplop kunci pasca-kuantum database secara persisten")
        }
        return newPassphrase
    }

    private fun upgradeLegacyPassphraseToPqEnvelope(
        appContext: Context,
        prefs: SharedPreferences,
        legacyPassphrase: String,
        requirePersistent: Boolean
    ) {
        val bytes = legacyPassphrase.toByteArray(Charsets.UTF_8)
        try {
            val envelope = QuantumKeyVault.wrapSecret(
                context = appContext,
                secret = bytes,
                aad = DB_PASSPHRASE_AAD,
                requirePersistent = requirePersistent
            )
            val verifyBytes = QuantumKeyVault.unwrapSecret(
                context = appContext,
                encodedEnvelope = envelope,
                aad = DB_PASSPHRASE_AAD,
                requirePersistent = requirePersistent
            )
            val ok = try {
                PostQuantumCryptoEngine.constantTimeEquals(verifyBytes, bytes)
            } finally {
                PostQuantumCryptoEngine.wipeBytes(verifyBytes)
            }
            if (ok) {
                val committed = prefs.edit()
                    .putString(KEY_DB_PASSPHRASE_PQ_ENVELOPE, envelope)
                    .remove(KEY_DB_PASSPHRASE)
                    .commit()
                if (committed) {
                    Log.i(TAG, "Successfully upgraded legacy DB passphrase to Hybrid Post-Quantum envelope")
                }
            }
        } catch (e: Exception) {
            // Preserve legacy key safely if PQ upgrade cannot complete right now.
            Log.w(TAG, "Deferred legacy DB passphrase PQ upgrade (legacy key preserved): ${e.message}")
        } finally {
            PostQuantumCryptoEngine.wipeBytes(bytes)
        }
    }

    /**
     * Prepares a re-wrapped database passphrase envelope during atomic PQ key rotation.
     * Returns null if no PQ-wrapped DB passphrase exists yet.
     */
    internal fun prepareRotatedEnvelopeIfPresent(
        prefs: SharedPreferences,
        oldKemPrivateKey: PostQuantumCryptoEngine.HybridKemPrivateKey,
        oldSigPublicKey: PostQuantumCryptoEngine.HybridSigningPublicKey,
        newKemPublicKey: PostQuantumCryptoEngine.HybridKemPublicKey,
        newSigPrivateKey: PostQuantumCryptoEngine.HybridSigningPrivateKey
    ): String? {
        val existing = prefs.getString(KEY_DB_PASSPHRASE_PQ_ENVELOPE, null)?.trim().orEmpty()
        if (existing.isEmpty()) return null

        val oldContainer = Base64.decode(existing, Base64.NO_WRAP)
        val rawPassphrase = PostQuantumCryptoEngine.openAuthenticatedContainer(
            container = oldContainer,
            recipientKemPrivateKey = oldKemPrivateKey,
            signerPublicKey = oldSigPublicKey,
            aad = DB_PASSPHRASE_AAD
        )
        return try {
            val newContainer = PostQuantumCryptoEngine.sealAuthenticatedContainer(
                plaintext = rawPassphrase,
                recipientKemPublicKey = newKemPublicKey,
                signerPrivateKey = newSigPrivateKey,
                aad = DB_PASSPHRASE_AAD
            )
            Base64.encodeToString(newContainer, Base64.NO_WRAP)
        } finally {
            PostQuantumCryptoEngine.wipeBytes(rawPassphrase)
        }
    }
}
