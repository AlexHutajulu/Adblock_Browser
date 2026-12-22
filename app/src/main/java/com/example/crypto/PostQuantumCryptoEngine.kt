package com.example.crypto

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.digests.SHA3Digest
import org.bouncycastle.crypto.digests.SHAKEDigest
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.generators.MLDSAKeyPairGenerator
import org.bouncycastle.crypto.generators.MLKEMKeyPairGenerator
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.modes.XChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.MLDSAKeyGenerationParameters
import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters
import org.bouncycastle.crypto.params.MLDSAPublicKeyParameters
import org.bouncycastle.crypto.params.MLKEMKeyGenerationParameters
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import org.bouncycastle.crypto.params.ParametersWithRandom
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.crypto.signers.MLDSASigner
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays

/**
 * Post-Quantum Hybrid Cryptographic Engine aligned with NIST FIPS 203 (ML-KEM-1024),
 * NIST FIPS 204 (ML-DSA-87), and CNSA 2.0 Level 5 security margins.
 *
 * Defense-in-depth design:
 * 1. Hybrid KEM: ML-KEM-1024 (quantum-resistant lattice) + X25519 (classical ECC) combined
 *    via domain-separated SHA3-512 + HKDF-SHA3-512. Security holds if EITHER assumption stands.
 * 2. Hybrid Signatures: ML-DSA-87 + Ed25519. Both signatures MUST verify to accept data.
 * 3. Cascade AEAD: Inner AES-256-GCM (128-bit PQ margin against Grover) wrapped in outer
 *    XChaCha20-Poly1305 (independent 256-bit key, 192-bit nonce, 128-bit PQ margin) with AAD.
 * 4. Quantum-Resistant Hashing & KDF: SHA3-512 / SHAKE256 (256-bit PQ preimage/collision margin)
 *    and Argon2id v1.3 memory-hard password derivation.
 * 5. Explicit zeroization of intermediate secrets and constant-time MAC/digest comparison.
 */
object PostQuantumCryptoEngine {

    const val SUITE_ID = "CNSA2-HYBRID-MLKEM1024-X25519-MLDSA87-ED25519-AES256GCM-XCHACHA20-SHA3_512"
    const val KEM_ALGORITHM = "ML-KEM-1024 + X25519"
    const val SIGNATURE_ALGORITHM = "ML-DSA-87 + Ed25519"
    const val AEAD_ALGORITHM = "AES-256-GCM + XChaCha20-Poly1305"
    const val HASH_ALGORITHM = "SHA3-512 / SHAKE256"
    const val KDF_ALGORITHM = "HKDF-SHA3-512 + Argon2id"

    private val MAGIC_CASCADE_AEAD = byteArrayOf('A'.code.toByte(), 'Q'.code.toByte(), 'E'.code.toByte(), '1'.code.toByte())
    private val MAGIC_CONTAINER = byteArrayOf('A'.code.toByte(), 'Q'.code.toByte(), 'C'.code.toByte(), '1'.code.toByte())
    private val MAGIC_PASSWORD_VAULT = byteArrayOf('A'.code.toByte(), 'Q'.code.toByte(), 'P'.code.toByte(), '1'.code.toByte())

    private const val SALT_LEN = 32
    private const val AES_GCM_NONCE_LEN = 12
    private const val XCHACHA_NONCE_LEN = 24
    private const val AEAD_TAG_BITS = 128
    private const val HYBRID_SHARED_SECRET_LEN = 64

    private val KEM_COMBINER_DOMAIN = "ALEX-HYBRID-KEM-MLKEM1024-X25519-v1".toByteArray(Charsets.UTF_8)
    private val SIG_BINDING_DOMAIN = "ALEX-HYBRID-SIG-MLDSA87-ED25519-v1".toByteArray(Charsets.UTF_8)
    private val AEAD_INNER_INFO = "ALEX-CASCADE-INNER-AES256GCM-v1".toByteArray(Charsets.UTF_8)
    private val AEAD_OUTER_INFO = "ALEX-CASCADE-OUTER-XCHACHA20POLY1305-v1".toByteArray(Charsets.UTF_8)

    private val secureRandom = SecureRandom()

    data class HybridKemPublicKey(
        val mlKemPublicKey: ByteArray,
        val x25519PublicKey: ByteArray
    ) {
        fun encode(): ByteArray = packLengthPrefixed(mlKemPublicKey, x25519PublicKey)

        companion object {
            fun decode(bytes: ByteArray): HybridKemPublicKey {
                val parts = unpackLengthPrefixed(bytes, 2)
                require(parts[1].size == X25519PublicKeyParameters.KEY_SIZE) {
                    "Invalid X25519 public key length"
                }
                return HybridKemPublicKey(parts[0], parts[1])
            }
        }
    }

    data class HybridKemPrivateKey(
        val mlKemPrivateKey: ByteArray,
        val x25519PrivateKey: ByteArray,
        val mlKemPublicKey: ByteArray,
        val x25519PublicKey: ByteArray
    ) {
        fun publicKey(): HybridKemPublicKey = HybridKemPublicKey(
            mlKemPublicKey = mlKemPublicKey.copyOf(),
            x25519PublicKey = x25519PublicKey.copyOf()
        )

        fun encode(): ByteArray = packLengthPrefixed(
            mlKemPrivateKey,
            x25519PrivateKey,
            mlKemPublicKey,
            x25519PublicKey
        )

        fun wipe() {
            wipeBytes(mlKemPrivateKey, x25519PrivateKey)
        }

        companion object {
            fun decode(bytes: ByteArray): HybridKemPrivateKey {
                val parts = unpackLengthPrefixed(bytes, 4)
                require(parts[1].size == X25519PrivateKeyParameters.KEY_SIZE) {
                    "Invalid X25519 private key length"
                }
                require(parts[3].size == X25519PublicKeyParameters.KEY_SIZE) {
                    "Invalid X25519 public key length"
                }
                return HybridKemPrivateKey(parts[0], parts[1], parts[2], parts[3])
            }
        }
    }

    data class HybridKemKeyPair(
        val publicKey: HybridKemPublicKey,
        val privateKey: HybridKemPrivateKey
    )

    data class HybridKemEncapsulation(
        val mlKemCiphertext: ByteArray,
        val ephemeralX25519PublicKey: ByteArray,
        val sharedSecret: ByteArray
    ) {
        fun encodeCiphertext(): ByteArray = packLengthPrefixed(mlKemCiphertext, ephemeralX25519PublicKey)

        fun wipeSecret() {
            wipeBytes(sharedSecret)
        }

        companion object {
            fun decodeCiphertext(bytes: ByteArray): Pair<ByteArray, ByteArray> {
                val parts = unpackLengthPrefixed(bytes, 2)
                require(parts[1].size == X25519PublicKeyParameters.KEY_SIZE) {
                    "Invalid ephemeral X25519 public key length"
                }
                return parts[0] to parts[1]
            }
        }
    }

    data class HybridSigningPublicKey(
        val mlDsaPublicKey: ByteArray,
        val ed25519PublicKey: ByteArray
    ) {
        fun encode(): ByteArray = packLengthPrefixed(mlDsaPublicKey, ed25519PublicKey)

        companion object {
            fun decode(bytes: ByteArray): HybridSigningPublicKey {
                val parts = unpackLengthPrefixed(bytes, 2)
                require(parts[1].size == Ed25519PublicKeyParameters.KEY_SIZE) {
                    "Invalid Ed25519 public key length"
                }
                return HybridSigningPublicKey(parts[0], parts[1])
            }
        }
    }

    data class HybridSigningPrivateKey(
        val mlDsaPrivateKey: ByteArray,
        val ed25519PrivateKey: ByteArray,
        val mlDsaPublicKey: ByteArray,
        val ed25519PublicKey: ByteArray
    ) {
        fun publicKey(): HybridSigningPublicKey = HybridSigningPublicKey(
            mlDsaPublicKey = mlDsaPublicKey.copyOf(),
            ed25519PublicKey = ed25519PublicKey.copyOf()
        )

        fun encode(): ByteArray = packLengthPrefixed(
            mlDsaPrivateKey,
            ed25519PrivateKey,
            mlDsaPublicKey,
            ed25519PublicKey
        )

        fun wipe() {
            wipeBytes(mlDsaPrivateKey, ed25519PrivateKey)
        }

        companion object {
            fun decode(bytes: ByteArray): HybridSigningPrivateKey {
                val parts = unpackLengthPrefixed(bytes, 4)
                require(parts[1].size == Ed25519PrivateKeyParameters.KEY_SIZE) {
                    "Invalid Ed25519 private key length"
                }
                require(parts[3].size == Ed25519PublicKeyParameters.KEY_SIZE) {
                    "Invalid Ed25519 public key length"
                }
                return HybridSigningPrivateKey(parts[0], parts[1], parts[2], parts[3])
            }
        }
    }

    data class HybridSigningKeyPair(
        val publicKey: HybridSigningPublicKey,
        val privateKey: HybridSigningPrivateKey
    )

    data class HybridSignature(
        val mlDsaSignature: ByteArray,
        val ed25519Signature: ByteArray
    ) {
        fun encode(): ByteArray = packLengthPrefixed(mlDsaSignature, ed25519Signature)

        companion object {
            fun decode(bytes: ByteArray): HybridSignature {
                val parts = unpackLengthPrefixed(bytes, 2)
                require(parts[1].size == Ed25519PrivateKeyParameters.SIGNATURE_SIZE) {
                    "Invalid Ed25519 signature length"
                }
                return HybridSignature(parts[0], parts[1])
            }
        }
    }

    data class CryptoSelfTestReport(
        val allPassed: Boolean,
        val kemPassed: Boolean,
        val signaturePassed: Boolean,
        val signatureTamperRejected: Boolean,
        val cascadeAeadPassed: Boolean,
        val cascadeTamperRejected: Boolean,
        val hashAndKdfPassed: Boolean,
        val containerPassed: Boolean,
        val durationMs: Long,
        val suiteId: String = SUITE_ID,
        val errorSummary: String? = null
    )

    // -------------------------------------------------------------------------
    // Utility: Randomness, Constant-Time Comparison, Zeroization
    // -------------------------------------------------------------------------

    fun randomBytes(length: Int): ByteArray {
        require(length > 0) { "length must be positive" }
        return ByteArray(length).also { secureRandom.nextBytes(it) }
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    fun wipeBytes(vararg arrays: ByteArray?) {
        for (arr in arrays) {
            if (arr != null) {
                Arrays.fill(arr, 0.toByte())
            }
        }
    }

    fun wipeChars(vararg arrays: CharArray?) {
        for (arr in arrays) {
            if (arr != null) {
                Arrays.fill(arr, '\u0000')
            }
        }
    }

    private fun isAllZero(bytes: ByteArray): Boolean {
        var acc = 0
        for (b in bytes) {
            acc = acc or (b.toInt() and 0xFF)
        }
        return acc == 0
    }

    // -------------------------------------------------------------------------
    // Quantum-Resistant Hash, XOF, MAC, and KDF (256-bit PQ margin)
    // -------------------------------------------------------------------------

    fun sha3_512(vararg inputs: ByteArray): ByteArray {
        val digest = SHA3Digest(512)
        for (chunk in inputs) {
            digest.update(chunk, 0, chunk.size)
        }
        val out = ByteArray(digest.digestSize)
        digest.doFinal(out, 0)
        return out
    }

    fun sha3_512Hex(vararg inputs: ByteArray): String =
        sha3_512(*inputs).joinToString("") { "%02x".format(it) }

    fun shake256(input: ByteArray, outputLength: Int): ByteArray {
        require(outputLength > 0) { "outputLength must be positive" }
        val xof = SHAKEDigest(256)
        xof.update(input, 0, input.size)
        val out = ByteArray(outputLength)
        xof.doFinal(out, 0, outputLength)
        return out
    }

    fun hmacSha3_512(key: ByteArray, data: ByteArray): ByteArray {
        val hmac = HMac(SHA3Digest(512))
        hmac.init(KeyParameter(key))
        hmac.update(data, 0, data.size)
        val out = ByteArray(hmac.macSize)
        hmac.doFinal(out, 0)
        return out
    }

    fun hkdfSha3_512(
        ikm: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        outputLength: Int
    ): ByteArray {
        require(outputLength > 0) { "outputLength must be positive" }
        val hkdf = HKDFBytesGenerator(SHA3Digest(512))
        hkdf.init(HKDFParameters(ikm, salt, info))
        val out = ByteArray(outputLength)
        hkdf.generateBytes(out, 0, outputLength)
        return out
    }

    /**
     * Memory-hard Argon2id v1.3 KDF resistant to GPU/ASIC brute-force and Grover speedups.
     */
    fun deriveKeyArgon2id(
        passphrase: CharArray,
        salt: ByteArray,
        memoryKb: Int = 32_768,
        iterations: Int = 3,
        parallelism: Int = 2,
        outputLength: Int = HYBRID_SHARED_SECRET_LEN
    ): ByteArray {
        require(salt.size >= 16) { "Argon2id salt must be at least 16 bytes" }
        require(outputLength >= 32) { "Argon2id output must be at least 32 bytes for PQ margin" }
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withMemoryAsKB(memoryKb)
            .withIterations(iterations)
            .withParallelism(parallelism)
            .build()
        val generator = Argon2BytesGenerator()
        generator.init(params)
        val output = ByteArray(outputLength)
        try {
            generator.generateBytes(passphrase, output)
            return output
        } finally {
            params.clear()
        }
    }

    // -------------------------------------------------------------------------
    // Hybrid Post-Quantum KEM: ML-KEM-1024 (FIPS 203) + X25519 (RFC 7748)
    // -------------------------------------------------------------------------

    fun generateHybridKemKeyPair(): HybridKemKeyPair {
        val mlKemGen = MLKEMKeyPairGenerator()
        mlKemGen.init(MLKEMKeyGenerationParameters(secureRandom, MLKEMParameters.ml_kem_1024))
        val mlKemPair = mlKemGen.generateKeyPair()
        val mlKemPub = mlKemPair.public as MLKEMPublicKeyParameters
        val mlKemPriv = mlKemPair.private as MLKEMPrivateKeyParameters

        val x25519Priv = X25519PrivateKeyParameters(secureRandom)
        val x25519Pub = x25519Priv.generatePublicKey()

        val mlKemPubBytes = mlKemPub.encoded
        val mlKemPrivBytes = mlKemPriv.encoded
        val x25519PubBytes = x25519Pub.encoded
        val x25519PrivBytes = x25519Priv.encoded

        try {
            mlKemPriv.destroy()
        } catch (_: Throwable) {}

        val publicKey = HybridKemPublicKey(mlKemPubBytes, x25519PubBytes)
        val privateKey = HybridKemPrivateKey(
            mlKemPrivateKey = mlKemPrivBytes,
            x25519PrivateKey = x25519PrivBytes,
            mlKemPublicKey = mlKemPubBytes.copyOf(),
            x25519PublicKey = x25519PubBytes.copyOf()
        )
        return HybridKemKeyPair(publicKey, privateKey)
    }

    private const val ML_KEM_1024_PUBKEY_BYTES = 1568
    private const val ML_KEM_1024_PRIVKEY_BYTES = 3168
    private const val ML_DSA_87_PUBKEY_BYTES = 2592
    private const val ML_DSA_87_PRIVKEY_BYTES = 4896

    private fun validateKemPublicKeyLengths(pub: HybridKemPublicKey) {
        if (pub.mlKemPublicKey.size != ML_KEM_1024_PUBKEY_BYTES) {
            throw SecurityException("Invalid ML-KEM-1024 public key length: ${pub.mlKemPublicKey.size}")
        }
        if (pub.x25519PublicKey.size != X25519PublicKeyParameters.KEY_SIZE) {
            throw SecurityException("Invalid X25519 public key length: ${pub.x25519PublicKey.size}")
        }
    }

    private fun validateKemPrivateKeyLengths(priv: HybridKemPrivateKey) {
        if (priv.mlKemPrivateKey.size != ML_KEM_1024_PRIVKEY_BYTES) {
            throw SecurityException("Invalid ML-KEM-1024 private key length: ${priv.mlKemPrivateKey.size}")
        }
        if (priv.x25519PrivateKey.size != X25519PrivateKeyParameters.KEY_SIZE) {
            throw SecurityException("Invalid X25519 private key length: ${priv.x25519PrivateKey.size}")
        }
        if (priv.x25519PublicKey.size != X25519PublicKeyParameters.KEY_SIZE) {
            throw SecurityException("Invalid X25519 public key length: ${priv.x25519PublicKey.size}")
        }
    }

    private fun validateSigningPublicKeyLengths(pub: HybridSigningPublicKey) {
        if (pub.mlDsaPublicKey.size != ML_DSA_87_PUBKEY_BYTES) {
            throw SecurityException("Invalid ML-DSA-87 public key length: ${pub.mlDsaPublicKey.size}")
        }
        if (pub.ed25519PublicKey.size != Ed25519PublicKeyParameters.KEY_SIZE) {
            throw SecurityException("Invalid Ed25519 public key length: ${pub.ed25519PublicKey.size}")
        }
    }

    private fun validateSigningPrivateKeyLengths(priv: HybridSigningPrivateKey) {
        if (priv.mlDsaPrivateKey.size != ML_DSA_87_PRIVKEY_BYTES) {
            throw SecurityException("Invalid ML-DSA-87 private key length: ${priv.mlDsaPrivateKey.size}")
        }
        if (priv.ed25519PrivateKey.size != Ed25519PrivateKeyParameters.KEY_SIZE) {
            throw SecurityException("Invalid Ed25519 private key length: ${priv.ed25519PrivateKey.size}")
        }
    }

    fun hybridEncapsulate(
        recipientPublicKey: HybridKemPublicKey,
        domainContext: ByteArray = ByteArray(0)
    ): HybridKemEncapsulation {
        validateKemPublicKeyLengths(recipientPublicKey)
        val mlKemPubParams = MLKEMPublicKeyParameters(
            MLKEMParameters.ml_kem_1024,
            recipientPublicKey.mlKemPublicKey
        )
        val recipientX25519Pub = X25519PublicKeyParameters(recipientPublicKey.x25519PublicKey)

        val mlKemGenerator = MLKEMGenerator(secureRandom)
        val encapsulated = mlKemGenerator.generateEncapsulated(mlKemPubParams)

        val ephemeralX25519Priv = X25519PrivateKeyParameters(secureRandom)
        val ephemeralX25519PubBytes = ephemeralX25519Priv.generatePublicKey().encoded
        val ssX25519 = ByteArray(X25519PrivateKeyParameters.SECRET_SIZE)
        var ssMlkem: ByteArray? = null

        try {
            ssMlkem = encapsulated.secret.copyOf()
            val ctMlkem = encapsulated.encapsulation.copyOf()

            try {
                ephemeralX25519Priv.generateSecret(recipientX25519Pub, ssX25519, 0)
            } catch (e: IllegalStateException) {
                throw SecurityException("Rejected degenerate all-zero X25519 shared secret", e)
            }
            if (isAllZero(ssX25519)) {
                throw SecurityException("Rejected degenerate all-zero X25519 shared secret")
            }

            val combinedSecret = combineHybridKemSecrets(
                ssMlkem = ssMlkem,
                ssX25519 = ssX25519,
                ctMlkem = ctMlkem,
                ephemeralX25519Pub = ephemeralX25519PubBytes,
                recipientX25519Pub = recipientPublicKey.x25519PublicKey,
                domainContext = domainContext
            )

            return HybridKemEncapsulation(
                mlKemCiphertext = ctMlkem,
                ephemeralX25519PublicKey = ephemeralX25519PubBytes,
                sharedSecret = combinedSecret
            )
        } finally {
            wipeBytes(ssMlkem, ssX25519)
            try {
                encapsulated.destroy()
            } catch (_: Throwable) {}
        }
    }

    fun hybridDecapsulate(
        recipientPrivateKey: HybridKemPrivateKey,
        mlKemCiphertext: ByteArray,
        ephemeralX25519PublicKey: ByteArray,
        domainContext: ByteArray = ByteArray(0)
    ): ByteArray {
        validateKemPrivateKeyLengths(recipientPrivateKey)
        if (ephemeralX25519PublicKey.size != X25519PublicKeyParameters.KEY_SIZE) {
            throw SecurityException("Invalid ephemeral X25519 public key length: ${ephemeralX25519PublicKey.size}")
        }
        val mlKemPrivParams = MLKEMPrivateKeyParameters(
            MLKEMParameters.ml_kem_1024,
            recipientPrivateKey.mlKemPrivateKey
        )
        val x25519PrivParams = X25519PrivateKeyParameters(recipientPrivateKey.x25519PrivateKey)
        val ephemeralPubParams = X25519PublicKeyParameters(ephemeralX25519PublicKey)

        var ssMlkem: ByteArray? = null
        val ssX25519 = ByteArray(X25519PrivateKeyParameters.SECRET_SIZE)

        try {
            val extractor = MLKEMExtractor(mlKemPrivParams)
            ssMlkem = extractor.extractSecret(mlKemCiphertext)

            try {
                x25519PrivParams.generateSecret(ephemeralPubParams, ssX25519, 0)
            } catch (e: IllegalStateException) {
                throw SecurityException("Rejected degenerate all-zero X25519 shared secret", e)
            }
            if (isAllZero(ssX25519)) {
                throw SecurityException("Rejected degenerate all-zero X25519 shared secret")
            }

            return combineHybridKemSecrets(
                ssMlkem = ssMlkem,
                ssX25519 = ssX25519,
                ctMlkem = mlKemCiphertext,
                ephemeralX25519Pub = ephemeralX25519PublicKey,
                recipientX25519Pub = recipientPrivateKey.x25519PublicKey,
                domainContext = domainContext
            )
        } finally {
            wipeBytes(ssMlkem, ssX25519)
            try {
                mlKemPrivParams.destroy()
            } catch (_: Throwable) {}
        }
    }

    private fun combineHybridKemSecrets(
        ssMlkem: ByteArray,
        ssX25519: ByteArray,
        ctMlkem: ByteArray,
        ephemeralX25519Pub: ByteArray,
        recipientX25519Pub: ByteArray,
        domainContext: ByteArray
    ): ByteArray {
        val transcript = packLengthPrefixed(
            KEM_COMBINER_DOMAIN,
            ssMlkem,
            ssX25519,
            ctMlkem,
            ephemeralX25519Pub,
            recipientX25519Pub,
            domainContext
        )
        val salt = sha3_512(KEM_COMBINER_DOMAIN, ctMlkem, ephemeralX25519Pub)
        return try {
            hkdfSha3_512(
                ikm = transcript,
                salt = salt,
                info = KEM_COMBINER_DOMAIN + domainContext,
                outputLength = HYBRID_SHARED_SECRET_LEN
            )
        } finally {
            wipeBytes(transcript, salt)
        }
    }

    // -------------------------------------------------------------------------
    // Hybrid Post-Quantum Signatures: ML-DSA-87 (FIPS 204) + Ed25519 (RFC 8032)
    // -------------------------------------------------------------------------

    fun generateHybridSigningKeyPair(): HybridSigningKeyPair {
        val mlDsaGen = MLDSAKeyPairGenerator()
        mlDsaGen.init(MLDSAKeyGenerationParameters(secureRandom, MLDSAParameters.ml_dsa_87))
        val mlDsaPair = mlDsaGen.generateKeyPair()
        val mlDsaPub = mlDsaPair.public as MLDSAPublicKeyParameters
        val mlDsaPriv = mlDsaPair.private as MLDSAPrivateKeyParameters

        val edPriv = Ed25519PrivateKeyParameters(secureRandom)
        val edPub = edPriv.generatePublicKey()

        val mlDsaPubBytes = mlDsaPub.encoded
        val mlDsaPrivBytes = mlDsaPriv.encoded
        val edPubBytes = edPub.encoded
        val edPrivBytes = edPriv.encoded

        try {
            mlDsaPriv.destroy()
        } catch (_: Throwable) {}

        val publicKey = HybridSigningPublicKey(mlDsaPubBytes, edPubBytes)
        val privateKey = HybridSigningPrivateKey(
            mlDsaPrivateKey = mlDsaPrivBytes,
            ed25519PrivateKey = edPrivBytes,
            mlDsaPublicKey = mlDsaPubBytes.copyOf(),
            ed25519PublicKey = edPubBytes.copyOf()
        )
        return HybridSigningKeyPair(publicKey, privateKey)
    }

    fun hybridSign(
        privateKey: HybridSigningPrivateKey,
        message: ByteArray,
        domainContext: ByteArray = ByteArray(0)
    ): HybridSignature {
        validateSigningPrivateKeyLengths(privateKey)
        val boundInput = buildSignatureBinding(message, domainContext)
        val mlDsaPriv = MLDSAPrivateKeyParameters(MLDSAParameters.ml_dsa_87, privateKey.mlDsaPrivateKey)
        val edPriv = Ed25519PrivateKeyParameters(privateKey.ed25519PrivateKey)

        try {
            val mlDsaSigner = MLDSASigner()
            mlDsaSigner.init(true, ParametersWithRandom(mlDsaPriv, secureRandom))
            mlDsaSigner.update(boundInput, 0, boundInput.size)
            val mlDsaSig = mlDsaSigner.generateSignature()

            val edSigner = Ed25519Signer()
            edSigner.init(true, edPriv)
            edSigner.update(boundInput, 0, boundInput.size)
            val edSig = edSigner.generateSignature()

            return HybridSignature(mlDsaSig, edSig)
        } finally {
            wipeBytes(boundInput)
            try {
                mlDsaPriv.destroy()
            } catch (_: Throwable) {}
        }
    }

    fun hybridVerify(
        publicKey: HybridSigningPublicKey,
        message: ByteArray,
        signature: HybridSignature,
        domainContext: ByteArray = ByteArray(0)
    ): Boolean {
        val boundInput = buildSignatureBinding(message, domainContext)
        return try {
            validateSigningPublicKeyLengths(publicKey)
            val mlDsaPub = MLDSAPublicKeyParameters(MLDSAParameters.ml_dsa_87, publicKey.mlDsaPublicKey)
            val edPub = Ed25519PublicKeyParameters(publicKey.ed25519PublicKey)

            val mlDsaVerifier = MLDSASigner()
            mlDsaVerifier.init(false, mlDsaPub)
            mlDsaVerifier.update(boundInput, 0, boundInput.size)
            val mlDsaOk = mlDsaVerifier.verifySignature(signature.mlDsaSignature)

            val edVerifier = Ed25519Signer()
            edVerifier.init(false, edPub)
            edVerifier.update(boundInput, 0, boundInput.size)
            val edOk = edVerifier.verifySignature(signature.ed25519Signature)

            // Both classical and post-quantum signatures MUST validate.
            mlDsaOk and edOk
        } catch (_: Throwable) {
            false
        } finally {
            wipeBytes(boundInput)
        }
    }

    private fun buildSignatureBinding(message: ByteArray, domainContext: ByteArray): ByteArray {
        val digest = sha3_512(message)
        return packLengthPrefixed(SIG_BINDING_DOMAIN, domainContext, digest)
    }

    // -------------------------------------------------------------------------
    // Dual-Cipher Cascade AEAD: AES-256-GCM (inner) + XChaCha20-Poly1305 (outer)
    // -------------------------------------------------------------------------

    fun encryptCascadeAead(
        plaintext: ByteArray,
        masterKeyMaterial: ByteArray,
        aad: ByteArray = ByteArray(0)
    ): ByteArray {
        require(masterKeyMaterial.size >= 32) {
            "Master key material must be at least 256 bits (32 bytes)"
        }
        val salt = randomBytes(SALT_LEN)
        val aesNonce = randomBytes(AES_GCM_NONCE_LEN)
        val xchachaNonce = randomBytes(XCHACHA_NONCE_LEN)

        val aesKey = hkdfSha3_512(masterKeyMaterial, salt, AEAD_INNER_INFO + aad, 32)
        val xchachaKey = hkdfSha3_512(masterKeyMaterial, salt, AEAD_OUTER_INFO + aad, 32)
        var innerOut: ByteArray? = null
        var innerCiphertext: ByteArray? = null
        var outerOut: ByteArray? = null

        try {
            // Layer 1 (Inner): AES-256-GCM
            val gcm = GCMBlockCipher.newInstance(AESEngine.newInstance())
            gcm.init(true, AEADParameters(KeyParameter(aesKey), AEAD_TAG_BITS, aesNonce, aad))
            innerOut = ByteArray(gcm.getOutputSize(plaintext.size))
            val innerLen = gcm.processBytes(plaintext, 0, plaintext.size, innerOut, 0)
            val innerFinal = gcm.doFinal(innerOut, innerLen)
            innerCiphertext = innerOut.copyOf(innerLen + innerFinal)

            // Layer 2 (Outer): XChaCha20-Poly1305 binding AAD + header metadata
            val outerAad = packLengthPrefixed(MAGIC_CASCADE_AEAD, aad, salt, aesNonce)
            val xchacha = XChaCha20Poly1305()
            xchacha.init(true, AEADParameters(KeyParameter(xchachaKey), AEAD_TAG_BITS, xchachaNonce, outerAad))
            outerOut = ByteArray(xchacha.getOutputSize(innerCiphertext.size))
            val outerLen = xchacha.processBytes(innerCiphertext, 0, innerCiphertext.size, outerOut, 0)
            val outerFinal = xchacha.doFinal(outerOut, outerLen)
            val outerCiphertext = outerOut.copyOf(outerLen + outerFinal)

            val result = ByteArray(MAGIC_CASCADE_AEAD.size + SALT_LEN + AES_GCM_NONCE_LEN + XCHACHA_NONCE_LEN + outerCiphertext.size)
            var offset = 0
            System.arraycopy(MAGIC_CASCADE_AEAD, 0, result, offset, MAGIC_CASCADE_AEAD.size); offset += MAGIC_CASCADE_AEAD.size
            System.arraycopy(salt, 0, result, offset, SALT_LEN); offset += SALT_LEN
            System.arraycopy(aesNonce, 0, result, offset, AES_GCM_NONCE_LEN); offset += AES_GCM_NONCE_LEN
            System.arraycopy(xchachaNonce, 0, result, offset, XCHACHA_NONCE_LEN); offset += XCHACHA_NONCE_LEN
            System.arraycopy(outerCiphertext, 0, result, offset, outerCiphertext.size)
            return result
        } finally {
            wipeBytes(aesKey, xchachaKey, innerOut, innerCiphertext, outerOut)
        }
    }

    fun decryptCascadeAead(
        envelope: ByteArray,
        masterKeyMaterial: ByteArray,
        aad: ByteArray = ByteArray(0)
    ): ByteArray {
        require(masterKeyMaterial.size >= 32) {
            "Master key material must be at least 256 bits (32 bytes)"
        }
        val headerSize = MAGIC_CASCADE_AEAD.size + SALT_LEN + AES_GCM_NONCE_LEN + XCHACHA_NONCE_LEN
        if (envelope.size < headerSize + 32) {
            throw SecurityException("Truncated cascade AEAD ciphertext")
        }
        val magic = envelope.copyOfRange(0, MAGIC_CASCADE_AEAD.size)
        if (!constantTimeEquals(magic, MAGIC_CASCADE_AEAD)) {
            throw SecurityException("Invalid cascade AEAD header magic")
        }

        var offset = MAGIC_CASCADE_AEAD.size
        val salt = envelope.copyOfRange(offset, offset + SALT_LEN); offset += SALT_LEN
        val aesNonce = envelope.copyOfRange(offset, offset + AES_GCM_NONCE_LEN); offset += AES_GCM_NONCE_LEN
        val xchachaNonce = envelope.copyOfRange(offset, offset + XCHACHA_NONCE_LEN); offset += XCHACHA_NONCE_LEN
        val outerCiphertext = envelope.copyOfRange(offset, envelope.size)

        val aesKey = hkdfSha3_512(masterKeyMaterial, salt, AEAD_INNER_INFO + aad, 32)
        val xchachaKey = hkdfSha3_512(masterKeyMaterial, salt, AEAD_OUTER_INFO + aad, 32)
        var innerBuf: ByteArray? = null
        var innerCiphertext: ByteArray? = null
        var plainBuf: ByteArray? = null

        try {
            // Verify & decrypt outer XChaCha20-Poly1305 first
            val outerAad = packLengthPrefixed(MAGIC_CASCADE_AEAD, aad, salt, aesNonce)
            val xchacha = XChaCha20Poly1305()
            xchacha.init(false, AEADParameters(KeyParameter(xchachaKey), AEAD_TAG_BITS, xchachaNonce, outerAad))
            innerBuf = ByteArray(xchacha.getOutputSize(outerCiphertext.size))
            val innerLen = xchacha.processBytes(outerCiphertext, 0, outerCiphertext.size, innerBuf, 0)
            val innerFinal = xchacha.doFinal(innerBuf, innerLen)
            innerCiphertext = innerBuf.copyOf(innerLen + innerFinal)

            // Verify & decrypt inner AES-256-GCM
            val gcm = GCMBlockCipher.newInstance(AESEngine.newInstance())
            gcm.init(false, AEADParameters(KeyParameter(aesKey), AEAD_TAG_BITS, aesNonce, aad))
            plainBuf = ByteArray(gcm.getOutputSize(innerCiphertext.size))
            val plainLen = gcm.processBytes(innerCiphertext, 0, innerCiphertext.size, plainBuf, 0)
            val plainFinal = gcm.doFinal(plainBuf, plainLen)
            return plainBuf.copyOf(plainLen + plainFinal)
        } catch (e: InvalidCipherTextException) {
            throw SecurityException("Cascade AEAD authentication tag verification failed (tampered data)", e)
        } finally {
            wipeBytes(aesKey, xchachaKey, innerBuf, innerCiphertext, plainBuf)
        }
    }

    // -------------------------------------------------------------------------
    // High-Level Authenticated Post-Quantum Containers (ALEXQ1 / AQP1)
    // -------------------------------------------------------------------------

    /**
     * Encrypts and signs arbitrary payload using Hybrid ML-KEM-1024+X25519,
     * Cascade AES-256-GCM/XChaCha20-Poly1305, and Hybrid ML-DSA-87+Ed25519.
     */
    fun sealAuthenticatedContainer(
        plaintext: ByteArray,
        recipientKemPublicKey: HybridKemPublicKey,
        signerPrivateKey: HybridSigningPrivateKey,
        aad: ByteArray = ByteArray(0)
    ): ByteArray {
        val encapsulation = hybridEncapsulate(recipientKemPublicKey, aad)
        try {
            val kemCtEncoded = encapsulation.encodeCiphertext()
            val ciphertext = encryptCascadeAead(
                plaintext = plaintext,
                masterKeyMaterial = encapsulation.sharedSecret,
                aad = aad + kemCtEncoded
            )
            val payloadToSign = packLengthPrefixed(MAGIC_CONTAINER, kemCtEncoded, ciphertext, aad)
            val signature = hybridSign(signerPrivateKey, payloadToSign, MAGIC_CONTAINER)
            return packLengthPrefixed(MAGIC_CONTAINER, kemCtEncoded, ciphertext, signature.encode())
        } finally {
            encapsulation.wipeSecret()
        }
    }

    fun openAuthenticatedContainer(
        container: ByteArray,
        recipientKemPrivateKey: HybridKemPrivateKey,
        signerPublicKey: HybridSigningPublicKey,
        aad: ByteArray = ByteArray(0)
    ): ByteArray {
        val parts = unpackLengthPrefixed(container, 4)
        if (!constantTimeEquals(parts[0], MAGIC_CONTAINER)) {
            throw SecurityException("Invalid post-quantum container magic")
        }
        val kemCtEncoded = parts[1]
        val ciphertext = parts[2]
        val signature = HybridSignature.decode(parts[3])

        val payloadToVerify = packLengthPrefixed(MAGIC_CONTAINER, kemCtEncoded, ciphertext, aad)
        if (!hybridVerify(signerPublicKey, payloadToVerify, signature, MAGIC_CONTAINER)) {
            throw SecurityException("Post-quantum hybrid signature verification failed")
        }

        val (mlKemCt, ephX25519Pub) = HybridKemEncapsulation.decodeCiphertext(kemCtEncoded)
        val sharedSecret = hybridDecapsulate(recipientKemPrivateKey, mlKemCt, ephX25519Pub, aad)
        return try {
            decryptCascadeAead(
                envelope = ciphertext,
                masterKeyMaterial = sharedSecret,
                aad = aad + kemCtEncoded
            )
        } finally {
            wipeBytes(sharedSecret)
        }
    }

    /**
     * Password-protected quantum-resistant vault container (Argon2id + Cascade AEAD).
     */
    fun sealPasswordVault(
        plaintext: ByteArray,
        passphrase: CharArray,
        aad: ByteArray = ByteArray(0),
        memoryKb: Int = 32_768,
        iterations: Int = 3,
        parallelism: Int = 2
    ): ByteArray {
        val salt = randomBytes(SALT_LEN)
        val derivedKey = deriveKeyArgon2id(passphrase, salt, memoryKb, iterations, parallelism)
        return try {
            val kdfMeta = ByteBuffer.allocate(12)
                .putInt(memoryKb)
                .putInt(iterations)
                .putInt(parallelism)
                .array()
            val ciphertext = encryptCascadeAead(plaintext, derivedKey, aad + MAGIC_PASSWORD_VAULT + salt + kdfMeta)
            packLengthPrefixed(MAGIC_PASSWORD_VAULT, salt, kdfMeta, ciphertext)
        } finally {
            wipeBytes(derivedKey)
        }
    }

    fun openPasswordVault(
        vaultBytes: ByteArray,
        passphrase: CharArray,
        aad: ByteArray = ByteArray(0)
    ): ByteArray {
        val parts = unpackLengthPrefixed(vaultBytes, 4)
        if (!constantTimeEquals(parts[0], MAGIC_PASSWORD_VAULT) || parts[2].size != 12) {
            throw SecurityException("Invalid password vault container format")
        }
        val salt = parts[1]
        val kdfBuf = ByteBuffer.wrap(parts[2])
        val memoryKb = kdfBuf.int
        val iterations = kdfBuf.int
        val parallelism = kdfBuf.int
        if (memoryKb !in 8_192..131_072 || iterations !in 1..10 || parallelism !in 1..4) {
            throw SecurityException("Rejected unsafe Argon2id parameters in vault header")
        }
        val derivedKey = deriveKeyArgon2id(passphrase, salt, memoryKb, iterations, parallelism)
        return try {
            decryptCascadeAead(parts[3], derivedKey, aad + MAGIC_PASSWORD_VAULT + salt + parts[2])
        } finally {
            wipeBytes(derivedKey)
        }
    }

    // -------------------------------------------------------------------------
    // Real-Time Cryptographic Self-Test (Power-On / On-Demand Verification)
    // -------------------------------------------------------------------------

    fun runCryptographicSelfTest(): CryptoSelfTestReport {
        val startMs = System.currentTimeMillis()
        var kemPassed = false
        var sigPassed = false
        var sigTamperRejected = false
        var aeadPassed = false
        var aeadTamperRejected = false
        var hashKdfPassed = false
        var containerPassed = false

        return try {
            val context = "ALEX-SELF-TEST-CTX".toByteArray(Charsets.UTF_8)
            val testPayload = "Alex Browser Post-Quantum Cryptographic Integrity Verification Payload".toByteArray(Charsets.UTF_8)

            // 1. ML-KEM-1024 + X25519 Hybrid KEM round-trip
            val kemPair = generateHybridKemKeyPair()
            val enc = hybridEncapsulate(kemPair.publicKey, context)
            val decSecret = hybridDecapsulate(
                kemPair.privateKey,
                enc.mlKemCiphertext,
                enc.ephemeralX25519PublicKey,
                context
            )
            kemPassed = decSecret.size == HYBRID_SHARED_SECRET_LEN &&
                constantTimeEquals(enc.sharedSecret, decSecret)

            // 2. ML-DSA-87 + Ed25519 Hybrid Sign/Verify + Tamper Rejection
            val sigPair = generateHybridSigningKeyPair()
            val sig = hybridSign(sigPair.privateKey, testPayload, context)
            sigPassed = hybridVerify(sigPair.publicKey, testPayload, sig, context)
            val tamperedPayload = testPayload.copyOf().also { it[0] = (it[0].toInt() xor 0x01).toByte() }
            sigTamperRejected = !hybridVerify(sigPair.publicKey, tamperedPayload, sig, context)

            // 3. Cascade AEAD (AES-256-GCM + XChaCha20-Poly1305) + Tamper Rejection
            val sealed = encryptCascadeAead(testPayload, decSecret, context)
            val opened = decryptCascadeAead(sealed, decSecret, context)
            aeadPassed = constantTimeEquals(testPayload, opened)
            val tamperedSealed = sealed.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x80).toByte() }
            aeadTamperRejected = try {
                decryptCascadeAead(tamperedSealed, decSecret, context)
                false
            } catch (_: SecurityException) {
                true
            }

            // 4. SHA3-512 + SHAKE256 + HKDF-SHA3-512 + Argon2id
            val h1 = sha3_512(testPayload)
            val h2 = sha3_512(testPayload)
            val xof = shake256(testPayload, 64)
            val salt = randomBytes(16)
            val pass = "quantum-self-test".toCharArray()
            val argonOut = deriveKeyArgon2id(pass, salt, memoryKb = 4096, iterations = 1, parallelism = 1, outputLength = 32)
            wipeChars(pass)
            hashKdfPassed = h1.size == 64 && constantTimeEquals(h1, h2) && xof.size == 64 && argonOut.size == 32 && !isAllZero(argonOut)

            // 5. Full Authenticated Container (ML-KEM + X25519 + Cascade AEAD + ML-DSA + Ed25519)
            val container = sealAuthenticatedContainer(testPayload, kemPair.publicKey, sigPair.privateKey, context)
            val recovered = openAuthenticatedContainer(container, kemPair.privateKey, sigPair.publicKey, context)
            containerPassed = constantTimeEquals(testPayload, recovered)

            enc.wipeSecret()
            wipeBytes(decSecret, argonOut)
            kemPair.privateKey.wipe()
            sigPair.privateKey.wipe()

            val allOk = kemPassed && sigPassed && sigTamperRejected &&
                aeadPassed && aeadTamperRejected && hashKdfPassed && containerPassed

            CryptoSelfTestReport(
                allPassed = allOk,
                kemPassed = kemPassed,
                signaturePassed = sigPassed,
                signatureTamperRejected = sigTamperRejected,
                cascadeAeadPassed = aeadPassed,
                cascadeTamperRejected = aeadTamperRejected,
                hashAndKdfPassed = hashKdfPassed,
                containerPassed = containerPassed,
                durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            )
        } catch (t: Throwable) {
            CryptoSelfTestReport(
                allPassed = false,
                kemPassed = kemPassed,
                signaturePassed = sigPassed,
                signatureTamperRejected = sigTamperRejected,
                cascadeAeadPassed = aeadPassed,
                cascadeTamperRejected = aeadTamperRejected,
                hashAndKdfPassed = hashKdfPassed,
                containerPassed = containerPassed,
                durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                errorSummary = t.message ?: t.javaClass.simpleName
            )
        }
    }

    // -------------------------------------------------------------------------
    // Deterministic Length-Prefixed Framing (Prevents Ambiguous Concatenation)
    // -------------------------------------------------------------------------

    internal fun packLengthPrefixed(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val lenBuf = ByteArray(4)
        for (part in parts) {
            val len = part.size
            lenBuf[0] = (len ushr 24).toByte()
            lenBuf[1] = (len ushr 16).toByte()
            lenBuf[2] = (len ushr 8).toByte()
            lenBuf[3] = len.toByte()
            out.write(lenBuf)
            out.write(part)
        }
        return out.toByteArray()
    }

    internal fun unpackLengthPrefixed(data: ByteArray, expectedCount: Int): List<ByteArray> {
        val result = ArrayList<ByteArray>(expectedCount)
        var offset = 0
        for (i in 0 until expectedCount) {
            if (offset + 4 > data.size) {
                throw SecurityException("Malformed cryptographic frame: truncated length prefix")
            }
            val len = ((data[offset].toInt() and 0xFF) shl 24) or
                ((data[offset + 1].toInt() and 0xFF) shl 16) or
                ((data[offset + 2].toInt() and 0xFF) shl 8) or
                (data[offset + 3].toInt() and 0xFF)
            offset += 4
            if (len < 0 || len > data.size - offset) {
                throw SecurityException("Malformed cryptographic frame: invalid field length $len")
            }
            result.add(data.copyOfRange(offset, offset + len))
            offset += len
        }
        if (offset != data.size) {
            throw SecurityException("Malformed cryptographic frame: unexpected trailing bytes")
        }
        return result
    }
}
