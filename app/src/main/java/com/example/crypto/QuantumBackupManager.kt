package com.example.crypto

import android.content.Context
import android.net.Uri
import com.example.data.BookmarkItem
import com.example.data.PasswordItem
import com.example.manager.PasswordVaultManager
import com.example.manager.QuickLink
import com.example.manager.SecurityGuardEngine
import com.example.manager.SecurityLogger
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Post-Quantum Encrypted Backup & Restore Manager (`.alexvault` / `AQP1` container).
 *
 * Security guarantees:
 * 1. Passphrase-derived key via memory-hard **Argon2id v1.3** (32 MiB, 3 iterations, 2 lanes, 512-bit output).
 * 2. Dual-cipher **Cascade AEAD** (`AES-256-GCM` inner + `XChaCha20-Poly1305` outer) with explicit AAD.
 * 3. Explicit memory zeroization of passphrases and plaintext JSON payloads in `finally` blocks.
 * 4. Strict bounded reads (16 MiB cap, bounded item counts) and URL scheme validation on import so
 *    malicious backup files cannot inject `javascript:`/`file:` bookmarks or cause OOM.
 * 5. Cross-device portability: restored passwords are re-encrypted under the target device's own
 *    [PasswordVaultManager] PQ DEK envelope.
 */
object QuantumBackupManager {

    private const val TAG = "QuantumBackupManager"
    const val BACKUP_FORMAT_VERSION = 1
    const val MIN_PASSPHRASE_LENGTH = 10
    const val MAX_BACKUP_BYTES = 16 * 1024 * 1024
    const val MAX_BOOKMARKS = 10_000
    const val MAX_QUICK_LINKS = 100
    const val MAX_WHITELIST_DOMAINS = 5_000
    const val MAX_PASSWORDS = 5_000

    private val BACKUP_AAD = "ALEX-VAULT-BACKUP-v1".toByteArray(Charsets.UTF_8)

    data class BackupBookmark(
        val title: String,
        val url: String,
        val timestamp: Long
    )

    data class BackupPassword(
        val origin: String,
        val siteName: String,
        val username: String,
        val password: String,
        val notes: String,
        val createdAt: Long
    )

    data class BackupPayload(
        val formatVersion: Int = BACKUP_FORMAT_VERSION,
        val exportedAtMs: Long = System.currentTimeMillis(),
        val bookmarks: List<BackupBookmark> = emptyList(),
        val quickLinks: List<QuickLink> = emptyList(),
        val adBlockWhitelist: Set<String> = emptySet(),
        val passwords: List<BackupPassword> = emptyList()
    )

    data class RestoreSummary(
        val bookmarksAdded: Int,
        val quickLinksMerged: Int,
        val whitelistAdded: Int,
        val passwordsRestored: Int
    )

    /**
     * Serializes and seals [payload] into a quantum-resistant `AQP1` encrypted container.
     * The caller's [passphrase] array is wiped in `finally`.
     */
    /**
     * Validates backup passphrase strength: minimum length plus rejection of trivial repeated,
     * sequential, or single-character-class passphrases (e.g. `"1234567890"` or `"aaaaaaaaaa"`).
     */
    fun validateBackupPassphraseStrength(passphrase: CharArray) {
        require(passphrase.size >= MIN_PASSPHRASE_LENGTH) {
            "Backup passphrase must be at least $MIN_PASSPHRASE_LENGTH characters"
        }
        val distinctCount = passphrase.toSet().size
        require(distinctCount >= 4) {
            "Backup passphrase is too repetitive; use a mix of characters"
        }
        var hasLower = false
        var hasUpper = false
        var hasDigit = false
        var hasSymbol = false
        var ascendingRun = 1
        var descendingRun = 1
        var maxRun = 1
        for (i in passphrase.indices) {
            val c = passphrase[i]
            when {
                c in 'a'..'z' -> hasLower = true
                c in 'A'..'Z' -> hasUpper = true
                c in '0'..'9' -> hasDigit = true
                else -> hasSymbol = true
            }
            if (i > 0) {
                val diff = c - passphrase[i - 1]
                ascendingRun = if (diff == 1) ascendingRun + 1 else 1
                descendingRun = if (diff == -1) descendingRun + 1 else 1
                maxRun = maxOf(maxRun, ascendingRun, descendingRun)
            }
        }
        val classCount = listOf(hasLower, hasUpper, hasDigit, hasSymbol).count { it }
        require(classCount >= 2 || passphrase.size >= 16) {
            "Backup passphrase must combine at least two character classes (or be 16+ characters)"
        }
        require(maxRun < passphrase.size - 1) {
            "Backup passphrase must not be a trivial sequential pattern"
        }
    }

    fun sealBackup(
        payload: BackupPayload,
        passphrase: CharArray,
        memoryKb: Int = 32_768,
        iterations: Int = 3,
        parallelism: Int = 2
    ): ByteArray {
        var jsonBytes: ByteArray? = null
        return try {
            validateBackupPassphraseStrength(passphrase)
            val root = JSONObject().apply {
                put("formatVersion", payload.formatVersion)
                put("exportedAtMs", payload.exportedAtMs)
                put("suiteId", PostQuantumCryptoEngine.SUITE_ID)

                val bmArr = JSONArray()
                payload.bookmarks.take(MAX_BOOKMARKS).forEach { bm ->
                    bmArr.put(
                        JSONObject()
                            .put("title", bm.title)
                            .put("url", bm.url)
                            .put("timestamp", bm.timestamp)
                    )
                }
                put("bookmarks", bmArr)

                val qlArr = JSONArray()
                payload.quickLinks.take(MAX_QUICK_LINKS).forEach { ql ->
                    qlArr.put(
                        JSONObject()
                            .put("id", ql.id)
                            .put("title", ql.title)
                            .put("url", ql.url)
                            .put("enabled", ql.enabled)
                            .put("position", ql.position)
                    )
                }
                put("quickLinks", qlArr)

                val wlArr = JSONArray()
                payload.adBlockWhitelist.take(MAX_WHITELIST_DOMAINS).forEach { d -> wlArr.put(d) }
                put("adBlockWhitelist", wlArr)

                val pwArr = JSONArray()
                payload.passwords.take(MAX_PASSWORDS).forEach { pw ->
                    pwArr.put(
                        JSONObject()
                            .put("origin", pw.origin)
                            .put("siteName", pw.siteName)
                            .put("username", pw.username)
                            .put("password", pw.password)
                            .put("notes", pw.notes)
                            .put("createdAt", pw.createdAt)
                    )
                }
                put("passwords", pwArr)
            }

            jsonBytes = root.toString().toByteArray(Charsets.UTF_8)
            PostQuantumCryptoEngine.sealPasswordVault(
                plaintext = jsonBytes,
                passphrase = passphrase,
                aad = BACKUP_AAD,
                memoryKb = memoryKb,
                iterations = iterations,
                parallelism = parallelism
            )
        } finally {
            PostQuantumCryptoEngine.wipeBytes(jsonBytes)
            PostQuantumCryptoEngine.wipeChars(passphrase)
        }
    }

    /**
     * Authenticates, decrypts, and safely parses an `.alexvault` (`AQP1`) backup container.
     * Rejects wrong passphrases, tampered bytes, unsupported versions, and unsafe URL schemes.
     */
    fun openBackup(
        encryptedBytes: ByteArray,
        passphrase: CharArray
    ): BackupPayload {
        var plainBytes: ByteArray? = null
        return try {
            if (encryptedBytes.isEmpty() || encryptedBytes.size > MAX_BACKUP_BYTES) {
                throw SecurityException("Backup file exceeds maximum safe size limit")
            }
            if (passphrase.isEmpty()) {
                throw SecurityException("Passphrase must not be empty")
            }
            plainBytes = PostQuantumCryptoEngine.openPasswordVault(
                vaultBytes = encryptedBytes,
                passphrase = passphrase,
                aad = BACKUP_AAD
            )
            val root = JSONObject(String(plainBytes, Charsets.UTF_8))
            val version = root.optInt("formatVersion", -1)
            if (version != BACKUP_FORMAT_VERSION) {
                throw SecurityException("Unsupported backup format version: $version")
            }

            val bookmarks = mutableListOf<BackupBookmark>()
            val bmArr = root.optJSONArray("bookmarks")
            if (bmArr != null) {
                val limit = minOf(bmArr.length(), MAX_BOOKMARKS)
                for (i in 0 until limit) {
                    val obj = bmArr.optJSONObject(i) ?: continue
                    val url = obj.optString("url", "").trim()
                    if (url.isEmpty() || !SecurityGuardEngine.isSafeWebNavigationUrl(url)) continue
                    val title = obj.optString("title", url).trim().ifBlank { url }.take(256)
                    val ts = obj.optLong("timestamp", System.currentTimeMillis())
                    bookmarks.add(BackupBookmark(title = title, url = url, timestamp = ts))
                }
            }

            val quickLinks = mutableListOf<QuickLink>()
            val qlArr = root.optJSONArray("quickLinks")
            if (qlArr != null) {
                val limit = minOf(qlArr.length(), MAX_QUICK_LINKS)
                for (i in 0 until limit) {
                    val obj = qlArr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    val url = obj.optString("url", "").trim()
                    if (id.isEmpty() || url.isEmpty() || !SecurityGuardEngine.isSafeWebNavigationUrl(url)) continue
                    val title = obj.optString("title", url).trim().ifBlank { url }.take(128)
                    val enabled = obj.optBoolean("enabled", true)
                    val pos = obj.optInt("position", i)
                    quickLinks.add(QuickLink(id = id, title = title, url = url, enabled = enabled, position = pos))
                }
            }

            val whitelist = mutableSetOf<String>()
            val wlArr = root.optJSONArray("adBlockWhitelist")
            if (wlArr != null) {
                val limit = minOf(wlArr.length(), MAX_WHITELIST_DOMAINS)
                for (i in 0 until limit) {
                    val domain = wlArr.optString(i, "").trim().lowercase().removePrefix("www.")
                    if (domain.isNotEmpty() && domain.length <= 253 && !domain.contains(' ') && !domain.any { it.isISOControl() }) {
                        whitelist.add(domain)
                    }
                }
            }

            val passwords = mutableListOf<BackupPassword>()
            val pwArr = root.optJSONArray("passwords")
            if (pwArr != null) {
                val limit = minOf(pwArr.length(), MAX_PASSWORDS)
                for (i in 0 until limit) {
                    val obj = pwArr.optJSONObject(i) ?: continue
                    val rawOrigin = obj.optString("origin", "").trim()
                    if (SecurityGuardEngine.isDangerousInternalScheme(rawOrigin)) continue
                    val origin = PasswordVaultManager.normalizeCredentialOrigin(rawOrigin)
                    val username = obj.optString("username", "").trim()
                    val password = obj.optString("password", "")
                    if (origin.isBlank() || !SecurityGuardEngine.isSafeWebNavigationUrl(origin) || username.isBlank() || password.isEmpty()) continue
                    val siteName = PasswordVaultManager.deriveDisplaySiteName(origin, obj.optString("siteName", ""))
                    val notes = obj.optString("notes", "").take(4096)
                    val createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                    passwords.add(
                        BackupPassword(
                            origin = origin,
                            siteName = siteName,
                            username = username,
                            password = password,
                            notes = notes,
                            createdAt = createdAt
                        )
                    )
                }
            }

            BackupPayload(
                formatVersion = version,
                exportedAtMs = root.optLong("exportedAtMs", System.currentTimeMillis()),
                bookmarks = bookmarks,
                quickLinks = quickLinks,
                adBlockWhitelist = whitelist,
                passwords = passwords
            )
        } finally {
            PostQuantumCryptoEngine.wipeBytes(plainBytes)
            PostQuantumCryptoEngine.wipeChars(passphrase)
        }
    }

    /**
     * Collects live browser data (optionally decrypting saved passwords) into a [BackupPayload].
     */
    fun collectPayload(
        context: Context,
        bookmarks: List<BookmarkItem>,
        quickLinks: List<QuickLink>,
        adBlockWhitelist: Set<String>,
        encryptedPasswords: List<PasswordItem>,
        includePasswords: Boolean
    ): BackupPayload {
        val decryptedPasswords = if (includePasswords) {
            encryptedPasswords.mapNotNull { item ->
                try {
                    val dec = PasswordVaultManager.decryptItem(context, item)
                    BackupPassword(
                        origin = dec.origin,
                        siteName = dec.siteName,
                        username = dec.username,
                        password = dec.password,
                        notes = dec.notes,
                        createdAt = dec.createdAt
                    )
                } catch (_: Throwable) {
                    null
                }
            }
        } else {
            emptyList()
        }

        return BackupPayload(
            formatVersion = BACKUP_FORMAT_VERSION,
            exportedAtMs = System.currentTimeMillis(),
            bookmarks = bookmarks.map { BackupBookmark(it.title, it.url, it.timestamp) },
            quickLinks = quickLinks,
            adBlockWhitelist = adBlockWhitelist,
            passwords = decryptedPasswords
        )
    }

    fun writeBytesToUri(context: Context, uri: Uri, bytes: ByteArray) {
        context.contentResolver.openOutputStream(uri)?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: throw IllegalStateException("Unable to open destination file stream")
    }

    fun readBoundedBytesFromUri(context: Context, uri: Uri, maxBytes: Int = MAX_BACKUP_BYTES): ByteArray {
        val input: InputStream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Unable to open backup source stream")
        return input.use { stream ->
            val baos = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            var read: Int
            while (stream.read(buf).also { read = it } != -1) {
                total += read
                if (total > maxBytes) {
                    SecurityLogger.logValidationError(TAG, "Rejected oversized backup file (> $maxBytes bytes)")
                    throw SecurityException("Backup file exceeds maximum safe size limit ($maxBytes bytes)")
                }
                baos.write(buf, 0, read)
            }
            baos.toByteArray()
        }
    }
}
