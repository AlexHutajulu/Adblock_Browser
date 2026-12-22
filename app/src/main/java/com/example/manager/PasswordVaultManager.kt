package com.example.manager

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.util.Base64
import com.example.crypto.PostQuantumCryptoEngine
import com.example.crypto.QuantumKeyVault
import com.example.data.PasswordItem
import java.security.SecureRandom
import java.util.UUID
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Post-Quantum Password Vault Manager.
 *
 * Key hierarchy (envelope DEK pattern for O(1) zero-lockout key rotation):
 * 1. A 512-bit CSPRNG Vault Data Encryption Key (DEK) is wrapped inside [QuantumKeyVault]
 *    (ML-KEM-1024 + X25519 + Cascade AEAD + ML-DSA-87 + Ed25519) backed by StrongBox/TEE.
 * 2. Each credential row inside SQLCipher encrypts its password and notes independently with
 *    [PostQuantumCryptoEngine.encryptCascadeAead] (AES-256-GCM inner + XChaCha20-Poly1305 outer),
 *    binding AAD to `(id, normalizedOrigin, username, field)` so ciphertexts cannot be swapped
 *    across origins, rows, or fields.
 * 3. When [QuantumKeyVault.rotateKeys] runs, only the single Vault DEK envelope is atomically
 *    re-wrapped inside the same `commit()` transaction.
 */
object PasswordVaultManager {

    private const val TAG = "PasswordVaultManager"
    internal const val KEY_VAULT_DEK_PQ_ENVELOPE = "pq_password_vault_dek_v1"
    private val VAULT_DEK_AAD = "alex-browser-password-vault-dek-v1".toByteArray(Charsets.UTF_8)
    private const val DEK_BYTES = 64
    private const val CLIPBOARD_CLEAR_DELAY_MS = 30_000L

    private const val UPPER_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private const val LOWER_CHARS = "abcdefghijklmnopqrstuvwxyz"
    private const val DIGIT_CHARS = "0123456789"
    private const val SYMBOL_CHARS = "!@#\$%^&*()-_=+[]{};:,.?"

    enum class PasswordStrengthLevel {
        WEAK,
        FAIR,
        STRONG,
        QUANTUM_GRADE
    }

    data class PasswordStrength(
        val level: PasswordStrengthLevel,
        val entropyBits: Int
    )

    data class DecryptedPasswordEntry(
        val id: String,
        val origin: String,
        val siteName: String,
        val username: String,
        val password: String,
        val notes: String,
        val createdAt: Long,
        val updatedAt: Long
    )

    private val lock = Any()
    private val secureRandom = SecureRandom()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var pendingClipboardClear: Runnable? = null

    private fun isRobolectric(): Boolean =
        Build.FINGERPRINT?.lowercase()?.contains("robolectric") == true

    fun normalizeCredentialOrigin(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return ""
        if (SecurityGuardEngine.isDangerousInternalScheme(trimmed)) return ""
        val colonIdx = trimmed.indexOf(':')
        if (colonIdx > 0 && !trimmed.contains("://")) {
            val maybeScheme = trimmed.substring(0, colonIdx).lowercase()
            if (maybeScheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) {
                val afterColon = trimmed.substring(colonIdx + 1)
                val isPort = afterColon.substringBefore('/').all { it.isDigit() } && afterColon.isNotEmpty()
                if (!isPort && maybeScheme != "http" && maybeScheme != "https") {
                    return ""
                }
            }
        }
        return PermissionManager.normalizePermissionOrigin(trimmed)
            ?: if (!trimmed.contains("://")) {
                PermissionManager.normalizePermissionOrigin("https://$trimmed") ?: ""
            } else {
                ""
            }
    }

    fun deriveDisplaySiteName(originOrUrl: String, explicitName: String = ""): String {
        val cleanExplicit = explicitName.trim()
        if (cleanExplicit.isNotEmpty()) return cleanExplicit
        val normalized = normalizeCredentialOrigin(originOrUrl)
        return normalized
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore('/')
            .substringBefore(':')
            .ifBlank { normalized }
    }

    private fun buildFieldAad(id: String, origin: String, username: String, field: String): ByteArray =
        "alex-pw-v1|$id|$origin|$username|$field".toByteArray(Charsets.UTF_8)

    private fun obtainVaultDek(context: Context): ByteArray {
        val appContext = context.applicationContext ?: context
        val requirePersistent = !isRobolectric()
        return synchronized(lock) {
            val prefs = EncryptedPreferencesManager.getPreferences(appContext)
            if (requirePersistent && !EncryptedPreferencesManager.isPersistentBacked(prefs)) {
                throw IllegalStateException("Persistent hardware-backed Keystore unavailable for Password Vault")
            }

            val existingEnvelope = prefs.getString(KEY_VAULT_DEK_PQ_ENVELOPE, null)?.trim().orEmpty()
            if (existingEnvelope.isNotEmpty()) {
                val dek = QuantumKeyVault.unwrapSecret(
                    context = appContext,
                    encodedEnvelope = existingEnvelope,
                    aad = VAULT_DEK_AAD,
                    requirePersistent = requirePersistent
                )
                if (dek.size < 32) {
                    PostQuantumCryptoEngine.wipeBytes(dek)
                    throw SecurityException("Corrupted Password Vault DEK length")
                }
                return@synchronized dek
            }

            // Generate fresh 512-bit Vault DEK and seal inside Hybrid Post-Quantum envelope.
            val freshDek = PostQuantumCryptoEngine.randomBytes(DEK_BYTES)
            val envelope = try {
                QuantumKeyVault.wrapSecret(
                    context = appContext,
                    secret = freshDek,
                    aad = VAULT_DEK_AAD,
                    requirePersistent = requirePersistent
                )
            } catch (t: Throwable) {
                PostQuantumCryptoEngine.wipeBytes(freshDek)
                throw t
            }

            // Verify round-trip unwrap before persisting so we never store an unreadable DEK.
            val verifyDek = QuantumKeyVault.unwrapSecret(
                context = appContext,
                encodedEnvelope = envelope,
                aad = VAULT_DEK_AAD,
                requirePersistent = requirePersistent
            )
            val ok = try {
                PostQuantumCryptoEngine.constantTimeEquals(freshDek, verifyDek)
            } finally {
                PostQuantumCryptoEngine.wipeBytes(verifyDek)
            }
            if (!ok) {
                PostQuantumCryptoEngine.wipeBytes(freshDek)
                throw IllegalStateException("Password Vault DEK round-trip verification failed")
            }

            val committed = prefs.edit().putString(KEY_VAULT_DEK_PQ_ENVELOPE, envelope).commit()
            if (!committed) {
                PostQuantumCryptoEngine.wipeBytes(freshDek)
                throw IllegalStateException("Failed to persist Password Vault DEK envelope")
            }
            freshDek
        }
    }

    /**
     * Encrypts a credential into a [PasswordItem] ready for SQLCipher Room storage.
     */
    fun createEncryptedItem(
        context: Context,
        originInput: String,
        siteName: String,
        username: String,
        password: String,
        notes: String = "",
        existingId: String? = null,
        existingCreatedAt: Long? = null
    ): PasswordItem {
        val normalizedOrigin = normalizeCredentialOrigin(originInput)
        require(normalizedOrigin.isNotBlank()) { "Site origin/URL must not be blank" }
        require(username.trim().isNotEmpty()) { "Username must not be blank" }
        require(password.isNotEmpty()) { "Password must not be blank" }

        val id = existingId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val cleanUser = username.trim()
        val cleanNotes = notes.trim()
        val displaySite = deriveDisplaySiteName(normalizedOrigin, siteName)
        val now = System.currentTimeMillis()

        val dek = obtainVaultDek(context)
        val passwordBytes = password.toByteArray(Charsets.UTF_8)
        val notesBytes = if (cleanNotes.isNotEmpty()) cleanNotes.toByteArray(Charsets.UTF_8) else ByteArray(0)
        return try {
            val encPw = PostQuantumCryptoEngine.encryptCascadeAead(
                plaintext = passwordBytes,
                masterKeyMaterial = dek,
                aad = buildFieldAad(id, normalizedOrigin, cleanUser, "password")
            )
            val encNotesB64 = if (notesBytes.isNotEmpty()) {
                val encNotes = PostQuantumCryptoEngine.encryptCascadeAead(
                    plaintext = notesBytes,
                    masterKeyMaterial = dek,
                    aad = buildFieldAad(id, normalizedOrigin, cleanUser, "notes")
                )
                Base64.encodeToString(encNotes, Base64.NO_WRAP)
            } else {
                ""
            }
            PasswordItem(
                id = id,
                origin = normalizedOrigin,
                siteName = displaySite,
                username = cleanUser,
                encryptedPasswordPq = Base64.encodeToString(encPw, Base64.NO_WRAP),
                encryptedNotesPq = encNotesB64,
                createdAt = existingCreatedAt ?: now,
                updatedAt = now
            )
        } finally {
            PostQuantumCryptoEngine.wipeBytes(dek, passwordBytes, notesBytes)
        }
    }

    /**
     * Verifies Cascade AEAD authentication tags and decrypts a stored [PasswordItem].
     */
    fun decryptItem(context: Context, item: PasswordItem): DecryptedPasswordEntry {
        val dek = obtainVaultDek(context)
        var pwBytes: ByteArray? = null
        var notesBytes: ByteArray? = null
        return try {
            val pwEnvelope = Base64.decode(item.encryptedPasswordPq.trim(), Base64.NO_WRAP)
            pwBytes = PostQuantumCryptoEngine.decryptCascadeAead(
                envelope = pwEnvelope,
                masterKeyMaterial = dek,
                aad = buildFieldAad(item.id, item.origin, item.username, "password")
            )
            val notesPlain = if (item.encryptedNotesPq.isNotBlank()) {
                val notesEnvelope = Base64.decode(item.encryptedNotesPq.trim(), Base64.NO_WRAP)
                notesBytes = PostQuantumCryptoEngine.decryptCascadeAead(
                    envelope = notesEnvelope,
                    masterKeyMaterial = dek,
                    aad = buildFieldAad(item.id, item.origin, item.username, "notes")
                )
                String(notesBytes, Charsets.UTF_8)
            } else {
                ""
            }
            DecryptedPasswordEntry(
                id = item.id,
                origin = item.origin,
                siteName = item.siteName,
                username = item.username,
                password = String(pwBytes, Charsets.UTF_8),
                notes = notesPlain,
                createdAt = item.createdAt,
                updatedAt = item.updatedAt
            )
        } catch (t: Throwable) {
            SecurityLogger.logTamperDetected(TAG, "Password Vault record decryption/integrity check failed for id=${item.id}")
            throw SecurityException("Gagal memverifikasi integritas kredensial terenkripsi", t)
        } finally {
            PostQuantumCryptoEngine.wipeBytes(dek, pwBytes, notesBytes)
        }
    }

    /**
     * Atomically re-wraps the Vault DEK envelope during [QuantumKeyVault.rotateKeys] so all stored
     * credentials remain decryptable in O(1) without touching database rows.
     */
    internal fun prepareRotatedDekEnvelopeIfPresent(
        prefs: SharedPreferences,
        oldKemPrivateKey: PostQuantumCryptoEngine.HybridKemPrivateKey,
        oldSigPublicKey: PostQuantumCryptoEngine.HybridSigningPublicKey,
        newKemPublicKey: PostQuantumCryptoEngine.HybridKemPublicKey,
        newSigPrivateKey: PostQuantumCryptoEngine.HybridSigningPrivateKey
    ): String? {
        val existing = prefs.getString(KEY_VAULT_DEK_PQ_ENVELOPE, null)?.trim().orEmpty()
        if (existing.isEmpty()) return null
        val oldContainer = Base64.decode(existing, Base64.NO_WRAP)
        val rawDek = PostQuantumCryptoEngine.openAuthenticatedContainer(
            container = oldContainer,
            recipientKemPrivateKey = oldKemPrivateKey,
            signerPublicKey = oldSigPublicKey,
            aad = VAULT_DEK_AAD
        )
        return try {
            val newContainer = PostQuantumCryptoEngine.sealAuthenticatedContainer(
                plaintext = rawDek,
                recipientKemPublicKey = newKemPublicKey,
                signerPrivateKey = newSigPrivateKey,
                aad = VAULT_DEK_AAD
            )
            Base64.encodeToString(newContainer, Base64.NO_WRAP)
        } finally {
            PostQuantumCryptoEngine.wipeBytes(rawDek)
        }
    }

    /**
     * Generates a cryptographically strong password using [SecureRandom] with unbiased character
     * selection and Fisher-Yates shuffling, guaranteeing at least one character per enabled class.
     */
    fun generateStrongPassword(
        length: Int = 20,
        includeUppercase: Boolean = true,
        includeLowercase: Boolean = true,
        includeDigits: Boolean = true,
        includeSymbols: Boolean = true
    ): String {
        val boundedLength = length.coerceIn(12, 64)
        val enabledPools = mutableListOf<String>()
        if (includeUppercase) enabledPools.add(UPPER_CHARS)
        if (includeLowercase) enabledPools.add(LOWER_CHARS)
        if (includeDigits) enabledPools.add(DIGIT_CHARS)
        if (includeSymbols) enabledPools.add(SYMBOL_CHARS)
        if (enabledPools.isEmpty()) {
            enabledPools.add(LOWER_CHARS)
            enabledPools.add(DIGIT_CHARS)
        }

        val combinedPool = enabledPools.joinToString("")
        val chars = CharArray(boundedLength)
        var idx = 0
        // Guarantee at least one character from each enabled class
        for (pool in enabledPools) {
            if (idx < boundedLength) {
                chars[idx++] = pool[secureRandom.nextInt(pool.length)]
            }
        }
        while (idx < boundedLength) {
            chars[idx++] = combinedPool[secureRandom.nextInt(combinedPool.length)]
        }
        // Unbiased Fisher-Yates shuffle
        for (i in chars.lastIndex downTo 1) {
            val j = secureRandom.nextInt(i + 1)
            val tmp = chars[i]
            chars[i] = chars[j]
            chars[j] = tmp
        }
        return String(chars).also { PostQuantumCryptoEngine.wipeChars(chars) }
    }

    /**
     * Estimates password entropy in bits from active character classes and length.
     */
    fun estimatePasswordStrength(password: String): PasswordStrength {
        if (password.isEmpty()) {
            return PasswordStrength(PasswordStrengthLevel.WEAK, 0)
        }
        var poolSize = 0
        if (password.any { it in 'a'..'z' }) poolSize += 26
        if (password.any { it in 'A'..'Z' }) poolSize += 26
        if (password.any { it in '0'..'9' }) poolSize += 10
        if (password.any { !it.isLetterOrDigit() }) poolSize += 32
        if (poolSize == 0) poolSize = 26

        val entropy = (password.length * (ln(poolSize.toDouble()) / ln(2.0))).roundToInt()
        val level = when {
            entropy >= 110 -> PasswordStrengthLevel.QUANTUM_GRADE
            entropy >= 75 -> PasswordStrengthLevel.STRONG
            entropy >= 50 -> PasswordStrengthLevel.FAIR
            else -> PasswordStrengthLevel.WEAK
        }
        return PasswordStrength(level, entropy)
    }

    /**
     * Copies a sensitive credential to the system clipboard, marking it sensitive on Android 13+
     * (suppressing visual preview) and scheduling automatic cleanup after [autoClearDelayMs].
     *
     * Note: auto-clear runs on [mainHandler] and is best-effort if the OS terminates the process
     * before [autoClearDelayMs] elapses.
     */
    fun copySensitiveToClipboard(
        context: Context,
        label: String,
        secret: String,
        autoClearDelayMs: Long = CLIPBOARD_CLEAR_DELAY_MS
    ) {
        val appContext = context.applicationContext ?: context
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = ClipData.newPlainText(label, secret)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        clipboard.setPrimaryClip(clip)

        pendingClipboardClear?.let { mainHandler.removeCallbacks(it) }
        val secretDigest = PostQuantumCryptoEngine.sha3_512(secret.toByteArray(Charsets.UTF_8))
        val clearTask = Runnable {
            try {
                val currentText = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                if (currentText != null) {
                    val currentDigest = PostQuantumCryptoEngine.sha3_512(currentText.toByteArray(Charsets.UTF_8))
                    if (PostQuantumCryptoEngine.constantTimeEquals(currentDigest, secretDigest)) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            clipboard.clearPrimaryClip()
                        } else {
                            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                PostQuantumCryptoEngine.wipeBytes(secretDigest)
            }
        }
        pendingClipboardClear = clearTask
        mainHandler.postDelayed(clearTask, autoClearDelayMs)
    }

    /**
     * Strictly verifies whether a stored credential origin matches the active browser page URL
     * before allowing user-initiated credential fill. Prevents cross-origin or HTTPS->HTTP
     * credential leakage.
     */
    fun isOriginMatchForAutofill(credentialOrigin: String, pageUrl: String): Boolean {
        val normCred = PermissionManager.normalizePermissionOrigin(credentialOrigin)
            ?: normalizeCredentialOrigin(credentialOrigin)
        val normPage = PermissionManager.normalizePermissionOrigin(pageUrl) ?: return false
        if (normCred.isBlank() || normPage.isBlank()) return false
        return normCred.equals(normPage, ignoreCase = true)
    }

    /**
     * Builds a self-contained, injection-safe JavaScript snippet that fills visible login fields
     * on the active document using native HTMLInputElement value setters so framework-controlled
     * forms (React/Vue/Angular/Next.js) receive proper input and change events.
     */
    fun buildSafeCredentialFillScript(username: String, password: String): String {
        val quotedUser = org.json.JSONObject.quote(username)
        val quotedPass = org.json.JSONObject.quote(password)
        return """
            (function() {
                try {
                    var u = $quotedUser;
                    var p = $quotedPass;
                    function isVisible(el) {
                        if (!el || el.disabled || el.readOnly) return false;
                        var style = window.getComputedStyle(el);
                        if (!style || style.display === 'none' || style.visibility === 'hidden') return false;
                        var rect = el.getBoundingClientRect();
                        return rect.width > 0 && rect.height > 0;
                    }
                    function setNativeValue(el, value) {
                        var proto = window.HTMLInputElement && window.HTMLInputElement.prototype;
                        var desc = proto ? Object.getOwnPropertyDescriptor(proto, 'value') : null;
                        if (desc && typeof desc.set === 'function') {
                            desc.set.call(el, value);
                        } else {
                            el.value = value;
                        }
                        el.dispatchEvent(new Event('input', { bubbles: true }));
                        el.dispatchEvent(new Event('change', { bubbles: true }));
                    }
                    var inputs = Array.prototype.slice.call(document.querySelectorAll('input'));
                    var passInput = null;
                    for (var i = 0; i < inputs.length; i++) {
                        var t = (inputs[i].type || '').toLowerCase();
                        if (t === 'password' && isVisible(inputs[i])) {
                            passInput = inputs[i];
                            break;
                        }
                    }
                    var userInput = null;
                    var searchPool = (passInput && passInput.form)
                        ? Array.prototype.slice.call(passInput.form.querySelectorAll('input'))
                        : inputs;
                    var limitIdx = passInput ? searchPool.indexOf(passInput) : searchPool.length;
                    if (limitIdx < 0) limitIdx = searchPool.length;
                    for (var j = limitIdx - 1; j >= 0; j--) {
                        var cand = searchPool[j];
                        var ct = (cand.type || 'text').toLowerCase();
                        if ((ct === 'text' || ct === 'email' || ct === 'tel' || ct === '') && isVisible(cand)) {
                            userInput = cand;
                            break;
                        }
                    }
                    var filled = 0;
                    if (userInput && u) {
                        setNativeValue(userInput, u);
                        filled++;
                    }
                    if (passInput && p) {
                        setNativeValue(passInput, p);
                        filled++;
                    }
                    return filled > 0 ? 'filled:' + filled : 'no_form';
                } catch (e) {
                    return 'error';
                }
            })();
        """.trimIndent()
    }
}
