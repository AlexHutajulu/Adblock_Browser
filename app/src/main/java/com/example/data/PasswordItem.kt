package com.example.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Persisted credential entry stored inside the encrypted SQLCipher [AppDatabase].
 *
 * Sensitive fields ([encryptedPasswordPq] and [encryptedNotesPq]) carry a second independent
 * layer of Cascade AEAD encryption (AES-256-GCM + XChaCha20-Poly1305) keyed by a 512-bit Vault
 * DEK wrapped inside [com.example.crypto.QuantumKeyVault] (ML-KEM-1024 + X25519 + ML-DSA-87 + Ed25519),
 * with AAD bound to (id, origin, username) to prevent cross-row/cross-origin substitution.
 */
@Entity(
    tableName = "passwords",
    indices = [Index(value = ["origin"])]
)
data class PasswordItem(
    @PrimaryKey val id: String,
    val origin: String,
    val siteName: String,
    val username: String,
    val encryptedPasswordPq: String,
    val encryptedNotesPq: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)
