package com.example.manager

import android.content.Context
import android.util.Log
import com.example.crypto.PostQuantumCryptoEngine
import com.example.crypto.QuantumKeyVault

/**
 * Cryptographic Tamper-Evident Security Audit Logger.
 *
 * Every logged [SecurityEvent] is cryptographically linked to the previous event via a
 * SHA3-512 hash chain (256-bit post-quantum collision/preimage margin against Grover's algorithm).
 * Exporting an audit bundle seals the entire log with the device's Hybrid ML-DSA-87 + Ed25519
 * digital signature via [QuantumKeyVault].
 */
object SecurityLogger {
    private const val TAG = "SecurityAudit"
    private const val GENESIS_HASH =
        "0000000000000000000000000000000000000000000000000000000000000000" +
        "0000000000000000000000000000000000000000000000000000000000000000"
    private const val AUDIT_EXPORT_DOMAIN = "alex-security-audit-log-v1"
    private const val PREF_KEY_CHAIN_HEAD = "audit_chain_head_sha3_v1"
    private const val PREF_KEY_NEXT_SEQ = "audit_chain_next_seq_v1"

    data class AuditExportResult(
        val isSigned: Boolean,
        val report: String,
        val error: String? = null
    )

    enum class EventType {
        PERMISSION_DENIED,
        COOKIE_CLEAR_FAILED,
        DATABASE_ERROR,
        ENCRYPTION_FAILED,
        NETWORK_ERROR,
        WEBVIEW_ERROR,
        FILE_OPERATION_FAILED,
        SERVICE_ERROR,
        AUTHENTICATION_FAILED,
        VALIDATION_ERROR,
        CRYPTO_KEY_INITIALIZED,
        CRYPTO_KEY_ROTATED,
        CRYPTO_SELF_TEST_PASSED,
        TAMPER_DETECTED,
        UNKNOWN_ERROR
    }

    data class SecurityEvent(
        val timestamp: Long = System.currentTimeMillis(),
        val type: EventType,
        val component: String,
        val message: String,
        val exception: Exception? = null,
        val severity: String = "ERROR", // ERROR, WARNING, INFO
        val sequence: Long = 0L,
        val previousHash: String = GENESIS_HASH,
        val entryHash: String = ""
    )

    private val securityEventLog = mutableListOf<SecurityEvent>()
    private var nextSequence: Long = 1L
    private var lastChainHash: String = GENESIS_HASH
    private const val MAX_LOG_SIZE = 1000

    private fun computeEntryHash(
        previousHash: String,
        sequence: Long,
        timestamp: Long,
        type: EventType,
        component: String,
        message: String,
        severity: String
    ): String {
        val canonical = PostQuantumCryptoEngine.packLengthPrefixed(
            previousHash.toByteArray(Charsets.UTF_8),
            sequence.toString().toByteArray(Charsets.UTF_8),
            timestamp.toString().toByteArray(Charsets.UTF_8),
            type.name.toByteArray(Charsets.UTF_8),
            component.toByteArray(Charsets.UTF_8),
            severity.toByteArray(Charsets.UTF_8),
            message.toByteArray(Charsets.UTF_8)
        )
        return PostQuantumCryptoEngine.sha3_512Hex(canonical)
    }

    private fun escapeLogField(value: String): String =
        value.replace("\r", "\\r").replace("\n", "\\n")

    fun persistCheckpoint(context: Context) {
        try {
            val (head, seq) = synchronized(securityEventLog) { lastChainHash to nextSequence }
            EncryptedPreferencesManager.getPreferences(context).edit()
                .putString(PREF_KEY_CHAIN_HEAD, head)
                .putLong(PREF_KEY_NEXT_SEQ, seq)
                .apply()
        } catch (_: Throwable) {}
    }

    fun restoreCheckpointIfEmpty(context: Context) {
        try {
            val prefs = EncryptedPreferencesManager.getPreferences(context)
            val storedHead = prefs.getString(PREF_KEY_CHAIN_HEAD, null)?.trim().orEmpty()
            val storedSeq = prefs.getLong(PREF_KEY_NEXT_SEQ, 1L)
            synchronized(securityEventLog) {
                if (securityEventLog.isEmpty() && storedHead.length == 128 && storedSeq >= 1L) {
                    lastChainHash = storedHead
                    nextSequence = storedSeq
                }
            }
        } catch (_: Throwable) {}
    }

    fun logSecurityEvent(
        type: EventType,
        component: String,
        message: String,
        exception: Exception? = null,
        severity: String = "ERROR"
    ) {
        val now = System.currentTimeMillis()
        synchronized(securityEventLog) {
            val seq = nextSequence++
            val prevHash = lastChainHash
            val entryHash = computeEntryHash(
                previousHash = prevHash,
                sequence = seq,
                timestamp = now,
                type = type,
                component = component,
                message = message,
                severity = severity
            )
            lastChainHash = entryHash
            val event = SecurityEvent(
                timestamp = now,
                type = type,
                component = component,
                message = message,
                exception = exception,
                severity = severity,
                sequence = seq,
                previousHash = prevHash,
                entryHash = entryHash
            )
            securityEventLog.add(event)
            if (securityEventLog.size > MAX_LOG_SIZE) {
                securityEventLog.removeAt(0)
            }
        }

        val fullMessage = "[$component] $message"
        when (severity) {
            "ERROR" -> Log.e(TAG, fullMessage, exception)
            "WARNING" -> Log.w(TAG, fullMessage, exception)
            "INFO" -> Log.i(TAG, fullMessage)
            else -> Log.d(TAG, fullMessage)
        }
    }

    /**
     * Cryptographically verifies the SHA3-512 hash chain across every retained audit entry.
     * Detects any in-memory tampering, deletion, reordering, or mutation of logged events.
     */
    fun verifyChainIntegrity(): Boolean {
        synchronized(securityEventLog) {
            if (securityEventLog.isEmpty()) return true
            for (i in securityEventLog.indices) {
                val entry = securityEventLog[i]
                if (i == 0 && entry.sequence == 1L && entry.previousHash != GENESIS_HASH) {
                    return false
                }
                if (i > 0) {
                    val prev = securityEventLog[i - 1]
                    if (entry.sequence != prev.sequence + 1L) return false
                    if (entry.previousHash != prev.entryHash) return false
                }
                val expectedHash = computeEntryHash(
                    previousHash = entry.previousHash,
                    sequence = entry.sequence,
                    timestamp = entry.timestamp,
                    type = entry.type,
                    component = entry.component,
                    message = entry.message,
                    severity = entry.severity
                )
                if (!PostQuantumCryptoEngine.constantTimeEquals(
                        expectedHash.toByteArray(Charsets.UTF_8),
                        entry.entryHash.toByteArray(Charsets.UTF_8)
                    )
                ) {
                    return false
                }
            }
            return securityEventLog.last().entryHash == lastChainHash
        }
    }

    fun getAuditChainLength(): Int {
        synchronized(securityEventLog) {
            return securityEventLog.size
        }
    }

    fun getLatestChainHeadHash(): String {
        synchronized(securityEventLog) {
            return lastChainHash
        }
    }

    fun logPermissionDenied(component: String, permission: String) {
        logSecurityEvent(
            type = EventType.PERMISSION_DENIED,
            component = component,
            message = "Permission denied: $permission",
            severity = "WARNING"
        )
    }

    fun logCookieClearFailed(component: String, exception: Exception) {
        logSecurityEvent(
            type = EventType.COOKIE_CLEAR_FAILED,
            component = component,
            message = "Failed to clear cookies",
            exception = exception
        )
    }

    fun logDatabaseError(component: String, operation: String, exception: Exception) {
        logSecurityEvent(
            type = EventType.DATABASE_ERROR,
            component = component,
            message = "Database operation failed: $operation",
            exception = exception
        )
    }

    fun logEncryptionFailed(component: String, reason: String, exception: Exception) {
        logSecurityEvent(
            type = EventType.ENCRYPTION_FAILED,
            component = component,
            message = "Encryption failed: $reason",
            exception = exception
        )
    }

    fun logTamperDetected(component: String, details: String) {
        logSecurityEvent(
            type = EventType.TAMPER_DETECTED,
            component = component,
            message = "Cryptographic integrity violation: $details",
            severity = "ERROR"
        )
    }

    fun logNetworkError(component: String, url: String, exception: Exception) {
        val sanitizedUrl = url.substringBefore('?').take(256)
        logSecurityEvent(
            type = EventType.NETWORK_ERROR,
            component = component,
            message = "Network error accessing: $sanitizedUrl",
            exception = exception
        )
    }

    fun logWebViewError(component: String, message: String, exception: Exception) {
        logSecurityEvent(
            type = EventType.WEBVIEW_ERROR,
            component = component,
            message = message,
            exception = exception
        )
    }

    fun logFileOperationFailed(component: String, operation: String, exception: Exception) {
        logSecurityEvent(
            type = EventType.FILE_OPERATION_FAILED,
            component = component,
            message = "File operation failed: $operation",
            exception = exception
        )
    }

    fun logServiceError(component: String, serviceName: String, exception: Exception) {
        logSecurityEvent(
            type = EventType.SERVICE_ERROR,
            component = component,
            message = "Service error: $serviceName",
            exception = exception
        )
    }

    fun logValidationError(component: String, message: String) {
        logSecurityEvent(
            type = EventType.VALIDATION_ERROR,
            component = component,
            message = message,
            severity = "WARNING"
        )
    }

    fun getSecurityEventLog(): List<SecurityEvent> {
        synchronized(securityEventLog) {
            return securityEventLog.toList()
        }
    }

    fun clearLog() {
        synchronized(securityEventLog) {
            securityEventLog.clear()
            nextSequence = 1L
            lastChainHash = GENESIS_HASH
        }
    }

    fun exportLog(): String {
        synchronized(securityEventLog) {
            return securityEventLog.joinToString("\n") { event ->
                val safeComponent = escapeLogField(event.component)
                val safeMessage = escapeLogField(event.message)
                "#${event.sequence} ${event.timestamp} [${event.type}] $safeComponent: $safeMessage (sha3=${event.entryHash.take(16)})"
            }
        }
    }

    /**
     * Exports the hash-chained audit log signed with Hybrid ML-DSA-87 + Ed25519 as a structured
     * result. Never writes error strings into the cryptographic signature slot.
     */
    fun exportSignedAuditReportResult(context: Context): AuditExportResult {
        val body = exportLog()
        val headHash = getLatestChainHeadHash()
        val chainOk = verifyChainIntegrity()
        return try {
            val (keyEpoch, fingerprint, pubKeyB64) = QuantumKeyVault.getSigningPublicKeyMetadata(context)
            val reportPayload = buildString {
                appendLine("SUITE_ID=${PostQuantumCryptoEngine.SUITE_ID}")
                appendLine("KEY_EPOCH=$keyEpoch")
                appendLine("KEY_FINGERPRINT=$fingerprint")
                appendLine("PUBLIC_KEY_MLDSA87_ED25519=$pubKeyB64")
                appendLine("CHAIN_VALID=$chainOk")
                appendLine("HEAD_SHA3_512=$headHash")
                append(body)
            }
            val signature = QuantumKeyVault.signPayload(
                context = context,
                payload = reportPayload.toByteArray(Charsets.UTF_8),
                domain = AUDIT_EXPORT_DOMAIN,
                requirePersistent = false
            )
            val signedReport = "$reportPayload\n---BEGIN ML-DSA-87+ED25519 SIGNATURE---\n$signature\n---END SIGNATURE---"
            AuditExportResult(isSigned = true, report = signedReport)
        } catch (t: Throwable) {
            AuditExportResult(
                isSigned = false,
                report = "",
                error = t.message ?: t.javaClass.simpleName
            )
        }
    }

    /**
     * Exports the hash-chained audit log signed with Hybrid ML-DSA-87 + Ed25519.
     * Throws [IllegalStateException] if signing fails rather than embedding an error string in
     * the signature block.
     */
    fun exportSignedAuditReport(context: Context): String {
        val res = exportSignedAuditReportResult(context)
        if (!res.isSigned) {
            throw IllegalStateException("Failed to sign audit report: ${res.error}")
        }
        return res.report
    }
}
