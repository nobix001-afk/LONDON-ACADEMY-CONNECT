package com.example.data.firebase

import com.google.firebase.FirebaseException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.firestore.FirebaseFirestoreException

/**
 * Centralized secret redaction utility for logs, crash reports, and error messages.
 *
 * Strictly prevents leakage of:
 * - Synthetic Firebase Auth emails (`@portal.londonacademy.internal`, `@academy.local`)
 * - Invitation tokens (`#t=...`, `?t=...`, `&t=...`, `/account_invitations/{token}`)
 * - Password reset links and OOB codes (`/__/auth/action...`, `oobCode=...`)
 * - Passwords, API keys (`AIza...`), bearer tokens, JWTs, and explicit secret strings
 *
 * Preserves safe diagnostic details such as Firebase error codes, exception types,
 * operation types, and sanitized Firestore collection/document paths.
 */
object SecurityLogSanitizer {

    private const val REDACTED_AUTH_EMAIL = "[REDACTED_AUTH_EMAIL]"
    private const val REDACTED_TOKEN = "[REDACTED_TOKEN]"
    private const val REDACTED_RESET_LINK = "[REDACTED_RESET_LINK]"
    private const val REDACTED_SECRET = "[REDACTED]"

    private val SYNTHETIC_EMAIL_REGEX = Regex(
        """[^\s"'<>@,;()]+@(?:portal\.londonacademy\.internal|academy\.local)""",
        RegexOption.IGNORE_CASE
    )
    private val SYNTHETIC_DOMAIN_REGEX = Regex(
        """(?:portal\.londonacademy\.internal|academy\.local)""",
        RegexOption.IGNORE_CASE
    )
    private val INVITATION_PATH_TOKEN_REGEX = Regex(
        """(account_invitations/)([A-Za-z0-9_-]{16,128})"""
    )
    private val ACTIVATION_URL_TOKEN_REGEX = Regex(
        """((?:#|\?|&)t=)([A-Za-z0-9_-]{16,128})""",
        RegexOption.IGNORE_CASE
    )
    private val AUTH_ACTION_LINK_REGEX = Regex(
        """https?://[^\s"'<>]+/__/auth/action[^\s"'<>]*""",
        RegexOption.IGNORE_CASE
    )
    private val GOOGLE_API_KEY_REGEX = Regex("""AIza[0-9A-Za-z_-]{20,}""")
    private val JWT_REGEX = Regex("""eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}""")
    private val BEARER_TOKEN_REGEX = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]{12,}""")
    private val QUERY_OR_KV_SECRET_REGEX = Regex(
        """(?i)\b(oobCode|apiKey|api_key|idToken|id_token|refreshToken|refresh_token|access_token|password|passwd|pwd|invitationToken|pendingRecoveryToken|token|secret)\s*([=:])\s*([^\s&,"'}\]]+)"""
    )

    /**
     * Returns true if [email] is a private synthetic Firebase Auth email that must never be logged or displayed.
     */
    fun isSyntheticAuthEmail(email: String?): Boolean {
        val clean = email?.trim().orEmpty()
        if (clean.isEmpty()) return false
        return clean.endsWith("@$SYNTHETIC_EMAIL_DOMAIN", ignoreCase = true) ||
            clean.endsWith("@academy.local", ignoreCase = true)
    }

    /**
     * Sanitizes a Firestore document/collection path by redacting any invitation token segment
     * while preserving collection names and safe document identifiers.
     */
    fun sanitizePath(path: String?): String? {
        if (path == null) return null
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return ""
        return trimmed
            .replace(INVITATION_PATH_TOKEN_REGEX, "$1$REDACTED_TOKEN")
            .replace(SYNTHETIC_EMAIL_REGEX, REDACTED_AUTH_EMAIL)
            .replace(SYNTHETIC_DOMAIN_REGEX, REDACTED_AUTH_EMAIL)
    }

    /**
     * Redacts all private authentication identifiers, synthetic emails, invitation tokens,
     * reset links, OOB codes, API keys, JWTs, and passwords from [raw].
     */
    fun sanitizeMessage(
        raw: String?,
        explicitSecrets: Collection<String> = emptyList()
    ): String {
        if (raw.isNullOrBlank()) return ""
        var out: String = raw

        // Redact caller-provided explicit secrets first (longest first to avoid partial remnants)
        explicitSecrets
            .asSequence()
            .map { it.trim() }
            .filter { it.length >= 4 }
            .sortedByDescending { it.length }
            .forEach { secret ->
                out = out.replace(secret, REDACTED_SECRET, ignoreCase = false)
                if (secret.contains("@")) {
                    out = out.replace(secret, REDACTED_SECRET, ignoreCase = true)
                }
            }

        out = out
            .replace(AUTH_ACTION_LINK_REGEX, REDACTED_RESET_LINK)
            .replace(ACTIVATION_URL_TOKEN_REGEX, "$1$REDACTED_TOKEN")
            .replace(INVITATION_PATH_TOKEN_REGEX, "$1$REDACTED_TOKEN")
            .replace(SYNTHETIC_EMAIL_REGEX, REDACTED_AUTH_EMAIL)
            .replace(SYNTHETIC_DOMAIN_REGEX, REDACTED_AUTH_EMAIL)
            .replace(GOOGLE_API_KEY_REGEX, REDACTED_SECRET)
            .replace(JWT_REGEX, REDACTED_SECRET)
            .replace(BEARER_TOKEN_REGEX, "Bearer $REDACTED_SECRET")
            .replace(QUERY_OR_KV_SECRET_REGEX) { match ->
                val key = match.groupValues[1]
                val sep = match.groupValues[2]
                "$key$sep$REDACTED_SECRET"
            }

        return out
    }

    /**
     * Extracts a safe Firebase error code name (if present) without exposing private values.
     */
    fun extractSafeErrorCode(error: Throwable?): String {
        if (error == null) return "UNKNOWN"
        val chain = generateSequence(error) { it.cause }
        chain.filterIsInstance<FirebaseFirestoreException>().firstOrNull()?.let {
            return it.code.name
        }
        chain.filterIsInstance<FirebaseAuthException>().firstOrNull()?.let {
            return it.errorCode.ifBlank { "AUTH_ERROR" }
        }
        chain.filterIsInstance<FirebaseException>().firstOrNull()?.let {
            return it.javaClass.simpleName
        }
        return error.javaClass.simpleName.ifBlank { "UNKNOWN" }
    }

    /**
     * Formats a concise, secret-free diagnostic summary for logging.
     */
    fun sanitizeThrowableSummary(
        error: Throwable?,
        explicitSecrets: Collection<String> = emptyList()
    ): String {
        if (error == null) return "Unknown error"
        val type = error.javaClass.simpleName.ifBlank { "Throwable" }
        val code = extractSafeErrorCode(error)
        val sanitizedMsg = sanitizeMessage(error.message, explicitSecrets)
        return if (sanitizedMsg.isNotBlank()) {
            "$type [$code]: $sanitizedMsg"
        } else {
            "$type [$code]"
        }
    }
}
