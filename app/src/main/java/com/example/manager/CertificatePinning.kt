package com.example.manager

import com.example.crypto.PostQuantumCryptoEngine
import okhttp3.CertificatePinner
import java.security.cert.X509Certificate

object CertificatePinning {
    val FILTER_LIST_PINS: Map<String, List<String>> = mapOf(
        // Example format (NOT a real pin, do not ship this as-is):
        // "easylist.to" to listOf("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="),
    )

    fun buildPinner(): CertificatePinner? {
        if (FILTER_LIST_PINS.isEmpty()) return null
        val builder = CertificatePinner.Builder()
        for ((host, pins) in FILTER_LIST_PINS) {
            for (pin in pins) {
                if (pin.isNotBlank()) {
                    builder.add(host, "sha256/$pin")
                }
            }
        }
        return builder.build()
    }

    /**
     * Computes a quantum-resistant SHA3-512 fingerprint (256-bit post-quantum collision margin)
     * of an X.509 certificate's SubjectPublicKeyInfo (SPKI) bytes.
     */
    fun computeSpkiSha3_512Hex(certificate: X509Certificate): String {
        return PostQuantumCryptoEngine.sha3_512Hex(certificate.publicKey.encoded)
    }

    /**
     * Constant-time verification of a certificate SPKI against a set of expected SHA3-512 hex pins.
     */
    fun verifyCertificateSpkiSha3_512(
        certificate: X509Certificate,
        expectedSha3HexPins: Set<String>
    ): Boolean {
        if (expectedSha3HexPins.isEmpty()) return false
        val actual = computeSpkiSha3_512Hex(certificate).lowercase().toByteArray(Charsets.UTF_8)
        return expectedSha3HexPins.any { pin ->
            val normalized = pin.trim().lowercase().removePrefix("sha3-512/").toByteArray(Charsets.UTF_8)
            PostQuantumCryptoEngine.constantTimeEquals(actual, normalized)
        }
    }

    fun isSafeFilterListContent(body: String): Boolean {
        val lower = body.lowercase()
        return !lower.contains("<script") &&
            !lower.contains("javascript:") &&
            !lower.contains("data:text/html")
    }
}
