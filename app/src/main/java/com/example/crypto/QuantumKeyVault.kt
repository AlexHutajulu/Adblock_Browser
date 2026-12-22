package com.example.crypto

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Base64
import android.util.Log
import com.example.manager.EncryptedPreferencesManager
import com.example.manager.SecurityLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hardware-anchored Post-Quantum Key Management Vault.
 *
 * Manages persistent device-bound Hybrid Post-Quantum keypairs:
 * - Hybrid KEM: ML-KEM-1024 (FIPS 203) + X25519 (RFC 7748) for secret/passphrase wrapping.
 * - Hybrid Signing: ML-DSA-87 (FIPS 204) + Ed25519 (RFC 8032) for script/extension/audit integrity.
 *
 * Private key material is encrypted at rest inside Android Keystore-backed
 * [EncryptedPreferencesManager] (StrongBox HSM preferred on API 28+, TEE fallback),
 * ensuring dual hardware + post-quantum cryptographic protection.
 */
object QuantumKeyVault {

    private const val TAG = "QuantumKeyVault"
    internal const val KEY_KEM_PRIVATE = "pq_vault_kem_priv_v1"
    internal const val KEY_SIG_PRIVATE = "pq_vault_sig_priv_v1"
    internal const val KEY_EPOCH = "pq_vault_key_epoch_v1"
    internal const val KEY_CREATED_AT = "pq_vault_key_created_ms_v1"

    data class QuantumSecurityPosture(
        val isInitialized: Boolean = false,
        val isStrongBoxBacked: Boolean = false,
        val isPersistentKeystore: Boolean = false,
        val isDbPqWrapped: Boolean = false,
        val keyEpoch: Int = 0,
        val keyCreatedAtMs: Long = 0L,
        val publicKeyFingerprint: String = "",
        val kemAlgorithm: String = PostQuantumCryptoEngine.KEM_ALGORITHM,
        val signatureAlgorithm: String = PostQuantumCryptoEngine.SIGNATURE_ALGORITHM,
        val aeadAlgorithm: String = PostQuantumCryptoEngine.AEAD_ALGORITHM,
        val hashAlgorithm: String = PostQuantumCryptoEngine.HASH_ALGORITHM,
        val strictTls13Enabled: Boolean = false,
        val webViewPqTlsInfo: QuantumTlsHardening.WebViewPqTlsInfo = QuantumTlsHardening.WebViewPqTlsInfo(
            support = QuantumTlsHardening.WebViewPqTlsSupport.UNKNOWN,
            chromiumMajorVersion = null,
            packageName = null,
            versionName = null
        ),
        val auditChainValid: Boolean = true,
        val auditChainLength: Int = 0,
        val lastSelfTestPassed: Boolean? = null,
        val lastSelfTestDurationMs: Long = 0L
    )

    data class KeyRotationResult(
        val success: Boolean,
        val newEpoch: Int,
        val newFingerprint: String,
        val errorMessage: String? = null
    )

    private val lock = Any()

    @Volatile
    private var cachedKemPrivate: PostQuantumCryptoEngine.HybridKemPrivateKey? = null

    @Volatile
    private var cachedSigPrivate: PostQuantumCryptoEngine.HybridSigningPrivateKey? = null

    @Volatile
    private var cachedKeysPersistent: Boolean = false

    private val _posture = MutableStateFlow(QuantumSecurityPosture())
    val postureFlow: StateFlow<QuantumSecurityPosture> = _posture.asStateFlow()

    private fun isRobolectric(): Boolean =
        Build.FINGERPRINT?.lowercase()?.contains("robolectric") == true

    private fun resolvePrefs(context: Context, requirePersistent: Boolean): SharedPreferences {
        val appContext = context.applicationContext ?: context
        val prefs = EncryptedPreferencesManager.getPreferences(appContext)
        if (requirePersistent && !EncryptedPreferencesManager.isPersistentBacked(prefs) && !isRobolectric()) {
            throw IllegalStateException("Persistent hardware-backed Keystore unavailable for Post-Quantum Key Vault")
        }
        return prefs
    }

    private fun ensureKeysLoadedLocked(
        context: Context,
        requirePersistent: Boolean
    ): Pair<PostQuantumCryptoEngine.HybridKemPrivateKey, PostQuantumCryptoEngine.HybridSigningPrivateKey> {
        val existingKem = cachedKemPrivate
        val existingSig = cachedSigPrivate
        if (existingKem != null && existingSig != null && cachedKeysPersistent) {
            return existingKem to existingSig
        }

        val prefs = resolvePrefs(context, requirePersistent)
        val persistentNow = EncryptedPreferencesManager.isPersistentBacked(prefs) || isRobolectric()

        // If we previously held volatile keys while Keystore was unavailable:
        // - If storage is STILL volatile (and requirePersistent == false), reuse them.
        // - If persistent storage has now recovered, wipe the volatile cache and load/create persistent keys.
        if (existingKem != null && existingSig != null) {
            if (!persistentNow) {
                return existingKem to existingSig
            }
            existingKem.wipe()
            existingSig.wipe()
            cachedKemPrivate = null
            cachedSigPrivate = null
            cachedKeysPersistent = false
        }

        val storedKemB64 = prefs.getString(KEY_KEM_PRIVATE, null)?.trim().orEmpty()
        val storedSigB64 = prefs.getString(KEY_SIG_PRIVATE, null)?.trim().orEmpty()

        if (storedKemB64.isNotEmpty() && storedSigB64.isNotEmpty()) {
            val kemPriv = PostQuantumCryptoEngine.HybridKemPrivateKey.decode(
                Base64.decode(storedKemB64, Base64.NO_WRAP)
            )
            val sigPriv = PostQuantumCryptoEngine.HybridSigningPrivateKey.decode(
                Base64.decode(storedSigB64, Base64.NO_WRAP)
            )
            cachedKemPrivate = kemPriv
            cachedSigPrivate = sigPriv
            cachedKeysPersistent = persistentNow
            return kemPriv to sigPriv
        }

        if (storedKemB64.isNotEmpty() || storedSigB64.isNotEmpty()) {
            throw IllegalStateException("Partial Post-Quantum keypair state detected; refusing silent overwrite")
        }

        val kemPair = PostQuantumCryptoEngine.generateHybridKemKeyPair()
        val sigPair = PostQuantumCryptoEngine.generateHybridSigningKeyPair()
        val kemEncoded = kemPair.privateKey.encode()
        val sigEncoded = sigPair.privateKey.encode()
        val kemB64 = Base64.encodeToString(kemEncoded, Base64.NO_WRAP)
        val sigB64 = Base64.encodeToString(sigEncoded, Base64.NO_WRAP)
        PostQuantumCryptoEngine.wipeBytes(kemEncoded, sigEncoded)

        val now = System.currentTimeMillis()
        val committed = prefs.edit()
            .putString(KEY_KEM_PRIVATE, kemB64)
            .putString(KEY_SIG_PRIVATE, sigB64)
            .putInt(KEY_EPOCH, 1)
            .putLong(KEY_CREATED_AT, now)
            .commit()

        if (!committed) {
            kemPair.privateKey.wipe()
            sigPair.privateKey.wipe()
            throw IllegalStateException("Failed to persist Post-Quantum keypair")
        }

        cachedKemPrivate = kemPair.privateKey
        cachedSigPrivate = sigPair.privateKey
        cachedKeysPersistent = persistentNow
        SecurityLogger.logSecurityEvent(
            type = SecurityLogger.EventType.CRYPTO_KEY_INITIALIZED,
            component = TAG,
            message = "Initialized Hybrid ML-KEM-1024+X25519 & ML-DSA-87+Ed25519 vault (epoch=1, persistent=$persistentNow)",
            severity = "INFO"
        )
        return kemPair.privateKey to sigPair.privateKey
    }

    fun initializeAndRefreshPosture(context: Context): QuantumSecurityPosture {
        val appContext = context.applicationContext ?: context
        return synchronized(lock) {
            try {
                ensureKeysLoadedLocked(appContext, requirePersistent = false)
            } catch (t: Throwable) {
                Log.e(TAG, "QuantumKeyVault initialization warning: ${t.message}", t)
                SecurityLogger.logEncryptionFailed(
                    TAG,
                    "Post-Quantum Vault initialization error",
                    if (t is Exception) t else Exception(t)
                )
            }
            refreshPostureLocked(appContext)
        }
    }

    fun refreshPosture(context: Context): QuantumSecurityPosture {
        val appContext = context.applicationContext ?: context
        return synchronized(lock) {
            refreshPostureLocked(appContext)
        }
    }

    private fun refreshPostureLocked(appContext: Context): QuantumSecurityPosture {
        val prefs = EncryptedPreferencesManager.getPreferences(appContext)
        val persistent = EncryptedPreferencesManager.isPersistentBacked(prefs)
        val epoch = prefs.getInt(KEY_EPOCH, if (cachedKemPrivate != null) 1 else 0)
        val createdAt = prefs.getLong(KEY_CREATED_AT, 0L)
        val fp = computeFingerprintLocked()
        val webViewInfo = QuantumTlsHardening.inspectWebViewPostQuantumTls(appContext)
        val dbPqWrapped = com.example.data.AppDatabaseEncrypted.isPostQuantumWrapped(appContext)
        val chainValid = SecurityLogger.verifyChainIntegrity()
        val chainLen = SecurityLogger.getAuditChainLength()
        val prev = _posture.value

        val updated = prev.copy(
            isInitialized = cachedKemPrivate != null && cachedSigPrivate != null,
            isStrongBoxBacked = EncryptedPreferencesManager.isStrongBoxBacked,
            isPersistentKeystore = persistent,
            isDbPqWrapped = dbPqWrapped,
            keyEpoch = epoch,
            keyCreatedAtMs = createdAt,
            publicKeyFingerprint = fp,
            strictTls13Enabled = QuantumTlsHardening.isStrictTls13Mode(),
            webViewPqTlsInfo = webViewInfo,
            auditChainValid = chainValid,
            auditChainLength = chainLen
        )
        _posture.value = updated
        return updated
    }

    private fun computeFingerprintLocked(): String {
        val kem = cachedKemPrivate ?: return ""
        val sig = cachedSigPrivate ?: return ""
        val digestHex = PostQuantumCryptoEngine.sha3_512Hex(
            kem.mlKemPublicKey,
            kem.x25519PublicKey,
            sig.mlDsaPublicKey,
            sig.ed25519PublicKey
        )
        return digestHex.take(32).uppercase().chunked(4).joinToString("-")
    }

    fun getPublicKeyFingerprint(context: Context): String {
        val appContext = context.applicationContext ?: context
        return synchronized(lock) {
            ensureKeysLoadedLocked(appContext, requirePersistent = false)
            computeFingerprintLocked()
        }
    }

    /**
     * Returns metadata (epoch, fingerprint, encoded ML-DSA-87+Ed25519 public key) for externally
     * verifiable signed audit reports.
     */
    fun getSigningPublicKeyMetadata(context: Context): Triple<Int, String, String> {
        val appContext = context.applicationContext ?: context
        return synchronized(lock) {
            val (_, sigPriv) = ensureKeysLoadedLocked(appContext, requirePersistent = false)
            val prefs = EncryptedPreferencesManager.getPreferences(appContext)
            val epoch = prefs.getInt(KEY_EPOCH, 1)
            val fp = computeFingerprintLocked()
            val pubB64 = Base64.encodeToString(sigPriv.publicKey().encode(), Base64.NO_WRAP)
            Triple(epoch, fp, pubB64)
        }
    }

    /**
     * Wraps sensitive bytes inside an authenticated post-quantum container
     * (ML-KEM-1024+X25519 + Cascade AES-256-GCM/XChaCha20-Poly1305 + ML-DSA-87+Ed25519).
     */
    fun wrapSecret(
        context: Context,
        secret: ByteArray,
        aad: ByteArray,
        requirePersistent: Boolean = false
    ): String {
        val appContext = context.applicationContext ?: context
        return synchronized(lock) {
            val (kemPriv, sigPriv) = ensureKeysLoadedLocked(appContext, requirePersistent)
            val container = PostQuantumCryptoEngine.sealAuthenticatedContainer(
                plaintext = secret,
                recipientKemPublicKey = kemPriv.publicKey(),
                signerPrivateKey = sigPriv,
                aad = aad
            )
            Base64.encodeToString(container, Base64.NO_WRAP)
        }
    }

    /**
     * Verifies Hybrid ML-DSA-87+Ed25519 signature and decapsulates/decrypts a wrapped secret.
     */
    fun unwrapSecret(
        context: Context,
        encodedEnvelope: String,
        aad: ByteArray,
        requirePersistent: Boolean = false
    ): ByteArray {
        val appContext = context.applicationContext ?: context
        return synchronized(lock) {
            val (kemPriv, sigPriv) = ensureKeysLoadedLocked(appContext, requirePersistent)
            val container = Base64.decode(encodedEnvelope.trim(), Base64.NO_WRAP)
            PostQuantumCryptoEngine.openAuthenticatedContainer(
                container = container,
                recipientKemPrivateKey = kemPriv,
                signerPublicKey = sigPriv.publicKey(),
                aad = aad
            )
        }
    }

    /**
     * Produces a Hybrid ML-DSA-87 + Ed25519 signature for persisted integrity-sensitive data
     * (extensions, custom JS toolbar scripts, security audit reports).
     */
    fun signPayload(
        context: Context,
        payload: ByteArray,
        domain: String,
        requirePersistent: Boolean = false
    ): String {
        val appContext = context.applicationContext ?: context
        return synchronized(lock) {
            val (_, sigPriv) = ensureKeysLoadedLocked(appContext, requirePersistent = requirePersistent)
            val sig = PostQuantumCryptoEngine.hybridSign(
                privateKey = sigPriv,
                message = payload,
                domainContext = domain.toByteArray(Charsets.UTF_8)
            )
            Base64.encodeToString(sig.encode(), Base64.NO_WRAP)
        }
    }

    /**
     * Verifies a Hybrid ML-DSA-87 + Ed25519 signature. Returns false on any mismatch or corruption.
     */
    fun verifyPayload(
        context: Context,
        payload: ByteArray,
        signatureBase64: String,
        domain: String,
        requirePersistent: Boolean = false
    ): Boolean {
        val appContext = context.applicationContext ?: context
        return synchronized(lock) {
            try {
                val (_, sigPriv) = ensureKeysLoadedLocked(appContext, requirePersistent = requirePersistent)
                val sigBytes = Base64.decode(signatureBase64.trim(), Base64.NO_WRAP)
                val sig = PostQuantumCryptoEngine.HybridSignature.decode(sigBytes)
                PostQuantumCryptoEngine.hybridVerify(
                    publicKey = sigPriv.publicKey(),
                    message = payload,
                    signature = sig,
                    domainContext = domain.toByteArray(Charsets.UTF_8)
                )
            } catch (_: Throwable) {
                false
            }
        }
    }

    /**
     * Runs a real-time cryptographic self-test and updates [postureFlow].
     */
    fun runSelfTest(context: Context): PostQuantumCryptoEngine.CryptoSelfTestReport {
        val report = PostQuantumCryptoEngine.runCryptographicSelfTest()
        val appContext = context.applicationContext ?: context
        synchronized(lock) {
            val current = refreshPostureLocked(appContext)
            _posture.value = current.copy(
                lastSelfTestPassed = report.allPassed,
                lastSelfTestDurationMs = report.durationMs
            )
        }
        SecurityLogger.logSecurityEvent(
            type = if (report.allPassed) SecurityLogger.EventType.CRYPTO_SELF_TEST_PASSED else SecurityLogger.EventType.ENCRYPTION_FAILED,
            component = TAG,
            message = if (report.allPassed) {
                "Post-Quantum cryptographic self-test PASSED in ${report.durationMs}ms"
            } else {
                "Post-Quantum cryptographic self-test FAILED: ${report.errorSummary}"
            },
            severity = if (report.allPassed) "INFO" else "ERROR"
        )
        return report
    }

    /**
     * Rotates both the Hybrid KEM (ML-KEM-1024+X25519) and Hybrid Signing (ML-DSA-87+Ed25519)
     * keypairs atomically while re-wrapping the encrypted SQLCipher database passphrase and
     * re-signing persisted extensions and custom JS scripts without losing user data.
     */
    fun rotateKeys(context: Context): KeyRotationResult {
        val appContext = context.applicationContext ?: context
        return synchronized(lock) {
            var newKemPair: PostQuantumCryptoEngine.HybridKemKeyPair? = null
            var newSigPair: PostQuantumCryptoEngine.HybridSigningKeyPair? = null
            var committed = false
            try {
                val prefs = resolvePrefs(appContext, requirePersistent = !isRobolectric())
                val (oldKemPriv, oldSigPriv) = ensureKeysLoadedLocked(appContext, requirePersistent = !isRobolectric())

                val generatedKem = PostQuantumCryptoEngine.generateHybridKemKeyPair()
                newKemPair = generatedKem
                val generatedSig = PostQuantumCryptoEngine.generateHybridSigningKeyPair()
                newSigPair = generatedSig

                // 1. Re-wrap existing PQ database passphrase envelope and Password Vault DEK BEFORE committing new keys
                val newDbEnvelope: String? = com.example.data.AppDatabaseEncrypted.prepareRotatedEnvelopeIfPresent(
                    prefs = prefs,
                    oldKemPrivateKey = oldKemPriv,
                    oldSigPublicKey = oldSigPriv.publicKey(),
                    newKemPublicKey = generatedKem.publicKey,
                    newSigPrivateKey = generatedSig.privateKey
                )
                val newVaultDekEnvelope: String? = com.example.manager.PasswordVaultManager.prepareRotatedDekEnvelopeIfPresent(
                    prefs = prefs,
                    oldKemPrivateKey = oldKemPriv,
                    oldSigPublicKey = oldSigPriv.publicKey(),
                    newKemPublicKey = generatedKem.publicKey,
                    newSigPrivateKey = generatedSig.privateKey
                )

                val newKemEncoded = generatedKem.privateKey.encode()
                val newSigEncoded = generatedSig.privateKey.encode()
                val newKemB64 = Base64.encodeToString(newKemEncoded, Base64.NO_WRAP)
                val newSigB64 = Base64.encodeToString(newSigEncoded, Base64.NO_WRAP)
                PostQuantumCryptoEngine.wipeBytes(newKemEncoded, newSigEncoded)

                val nextEpoch = prefs.getInt(KEY_EPOCH, 1) + 1
                val now = System.currentTimeMillis()
                val editor = prefs.edit()
                    .putString(KEY_KEM_PRIVATE, newKemB64)
                    .putString(KEY_SIG_PRIVATE, newSigB64)
                    .putInt(KEY_EPOCH, nextEpoch)
                    .putLong(KEY_CREATED_AT, now)
                if (newDbEnvelope != null) {
                    editor.putString(com.example.data.AppDatabaseEncrypted.KEY_DB_PASSPHRASE_PQ_ENVELOPE, newDbEnvelope)
                }
                if (newVaultDekEnvelope != null) {
                    editor.putString(com.example.manager.PasswordVaultManager.KEY_VAULT_DEK_PQ_ENVELOPE, newVaultDekEnvelope)
                }

                // Atomically re-sign persisted extensions and custom JS stores inside the SAME commit()
                // so a crash mid-rotation can never leave stores signed under the retired epoch key.
                val extResign = com.example.manager.BrowserExtensionManager.prepareRotatedSignature(
                    prefs = prefs,
                    oldSigPublicKey = oldSigPriv.publicKey(),
                    newSigPrivateKey = generatedSig.privateKey
                )
                if (extResign != null) {
                    editor.putString(extResign.first, extResign.second)
                }
                val scriptsResign = com.example.manager.CustomJsToolbarManager.prepareRotatedSignature(
                    prefs = prefs,
                    oldSigPublicKey = oldSigPriv.publicKey(),
                    newSigPrivateKey = generatedSig.privateKey
                )
                if (scriptsResign != null) {
                    editor.putString(scriptsResign.first, scriptsResign.second)
                }

                if (!editor.commit()) {
                    return@synchronized KeyRotationResult(
                        success = false,
                        newEpoch = nextEpoch - 1,
                        newFingerprint = computeFingerprintLocked(),
                        errorMessage = "Atomic preference commit failed during key rotation"
                    )
                }

                // Mark committed before promoting to in-memory cache so finally never wipes live keys.
                committed = true
                cachedKemPrivate = generatedKem.privateKey
                cachedSigPrivate = generatedSig.privateKey
                cachedKeysPersistent = EncryptedPreferencesManager.isPersistentBacked(prefs) || isRobolectric()
                oldKemPriv.wipe()
                oldSigPriv.wipe()

                val newFp = computeFingerprintLocked()
                SecurityLogger.logSecurityEvent(
                    type = SecurityLogger.EventType.CRYPTO_KEY_ROTATED,
                    component = TAG,
                    message = "Rotated Post-Quantum Hybrid keys to epoch=$nextEpoch (fp=$newFp)",
                    severity = "INFO"
                )
                refreshPostureLocked(appContext)

                KeyRotationResult(
                    success = true,
                    newEpoch = nextEpoch,
                    newFingerprint = newFp
                )
            } catch (t: Throwable) {
                Log.e(TAG, "Key rotation failed: ${t.message}", t)
                SecurityLogger.logEncryptionFailed(
                    TAG,
                    "Post-Quantum key rotation failed",
                    if (t is Exception) t else Exception(t)
                )
                KeyRotationResult(
                    success = false,
                    newEpoch = _posture.value.keyEpoch,
                    newFingerprint = _posture.value.publicKeyFingerprint,
                    errorMessage = t.message ?: t.javaClass.simpleName
                )
            } finally {
                if (!committed) {
                    newKemPair?.privateKey?.wipe()
                    newSigPair?.privateKey?.wipe()
                }
            }
        }
    }

    /** Clears cached keys in memory (for unit tests only). */
    internal fun resetForTest() {
        synchronized(lock) {
            cachedKemPrivate?.wipe()
            cachedSigPrivate?.wipe()
            cachedKemPrivate = null
            cachedSigPrivate = null
            cachedKeysPersistent = false
            _posture.value = QuantumSecurityPosture()
        }
    }

    internal fun isCachedKeyPersistentForTest(): Boolean = synchronized(lock) { cachedKeysPersistent }
}
