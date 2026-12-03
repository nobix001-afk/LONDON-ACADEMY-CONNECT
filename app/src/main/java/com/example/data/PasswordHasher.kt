package com.example.data

/**
 * Client-side password input strength validator.
 * Authentication and password storage are handled exclusively by Firebase Auth —
 * no passwords or password hashes are ever computed, verified, or stored locally.
 */
object PasswordHasher {
    private const val MIN_PASSWORD_LENGTH = 8

    /**
     * Validates password strength for form input before sending to Firebase Auth / Cloud Functions.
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
}
