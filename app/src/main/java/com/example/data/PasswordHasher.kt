package com.example.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Cryptographic password hashing utility using salted PBKDF2-HMAC-SHA256 (OWASP 600,000 iterations).
 * Storage format: pbkdf2_sha256$<iterations>$<base64Salt>$<base64Hash>
 */
object PasswordHasher {
    private const val ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val PREFIX = "pbkdf2_sha256"
    const val ITERATIONS = 600_000
    private const val SALT_BYTES = 16
    private const val KEY_LENGTH_BITS = 256
    private const val MIN_PASSWORD_LENGTH = 8

    private val secureRandom = SecureRandom()

    fun isHashed(stored: String): Boolean {
        val parts = stored.split('$')
        return parts.size == 4 &&
            parts[0] == PREFIX &&
            (parts[1].toIntOrNull() ?: 0) >= 10_000 &&
            parts[2].isNotBlank() &&
            parts[3].isNotBlank()
    }

    fun needsRehash(stored: String): Boolean {
        if (!isHashed(stored)) return true
        val iterations = stored.split('$').getOrNull(1)?.toIntOrNull() ?: return true
        return iterations < ITERATIONS
    }

    fun hash(password: String): String {
        val salt = ByteArray(SALT_BYTES)
        secureRandom.nextBytes(salt)
        val derived = deriveKey(password.toCharArray(), salt, ITERATIONS, KEY_LENGTH_BITS)
        val encoder = Base64.getEncoder()
        return "$PREFIX$$ITERATIONS$${encoder.encodeToString(salt)}$${encoder.encodeToString(derived)}"
    }

    suspend fun hashAsync(password: String): String = withContext(Dispatchers.Default) {
        hash(password)
    }

    /**
     * Generates a high-entropy unguessable hash for cloud-synced profiles that do not yet
     * have an Admin-assigned local password. Accounts initialized with this placeholder
     * are marked inactive until an Admin sets a real password.
     */
    fun createLockedPlaceholder(): String {
        val randomBytes = ByteArray(32)
        secureRandom.nextBytes(randomBytes)
        val randomSecret = Base64.getEncoder().encodeToString(randomBytes)
        return hash(randomSecret)
    }

    suspend fun createLockedPlaceholderAsync(): String = withContext(Dispatchers.Default) {
        createLockedPlaceholder()
    }

    suspend fun verifyAsync(candidatePassword: String, storedValue: String): Boolean =
        withContext(Dispatchers.Default) {
            verify(candidatePassword, storedValue)
        }

    /**
     * Verifies a candidate password against a stored PBKDF2 hash (or a legacy plaintext record
     * from an older installation so existing users can be transparently migrated on login).
     */
    fun verify(candidatePassword: String, storedValue: String): Boolean {
        if (storedValue.isEmpty()) return false
        if (!isHashed(storedValue)) {
            return MessageDigest.isEqual(
                candidatePassword.toByteArray(Charsets.UTF_8),
                storedValue.toByteArray(Charsets.UTF_8)
            )
        }
        val parts = storedValue.split('$')
        if (parts.size != 4 || parts[0] != PREFIX) return false
        val iterations = parts[1].toIntOrNull() ?: return false
        val decoder = Base64.getDecoder()
        val salt = runCatching { decoder.decode(parts[2]) }.getOrNull() ?: return false
        val expectedHash = runCatching { decoder.decode(parts[3]) }.getOrNull() ?: return false
        val actualHash = deriveKey(candidatePassword.toCharArray(), salt, iterations, expectedHash.size * 8)
        return MessageDigest.isEqual(actualHash, expectedHash)
    }

    /**
     * Validates password strength for Admin setup, account creation, and password resets.
     * Returns null when valid, or a user-facing validation error message.
     */
    fun validateStrength(password: String): String? {
        if (password.length < MIN_PASSWORD_LENGTH) {
            return "Password must be at least $MIN_PASSWORD_LENGTH characters long."
        }
        if (password.none { it.isLetter() } || password.none { it.isDigit() }) {
            return "Password must include at least one letter and one number."
        }
        if (password.any { it.isWhitespace() }) {
            return "Password must not contain spaces."
        }
        return null
    }

    private fun deriveKey(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBits: Int
    ): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, keyLengthBits)
        return try {
            SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
