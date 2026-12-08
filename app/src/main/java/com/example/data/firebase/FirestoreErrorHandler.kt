package com.example.data.firebase

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

enum class OperationType(val value: String) {
    CREATE("create"),
    UPDATE("update"),
    DELETE("delete"),
    LIST("list"),
    GET("get"),
    WRITE("write"),
}

/**
 * Builds a sanitized JSON diagnostic payload for Firestore failures.
 *
 * Security invariants:
 * - NEVER includes `currentUser.email`, `provider.email`, synthetic Auth emails,
 *   passwords, invitation tokens, reset links, OOB codes, or API keys.
 * - Retains safe diagnostic metadata: Firebase error code, exception class, operation type,
 *   sanitized Firestore path, auth provider IDs, and UID.
 */
internal fun buildSanitizedFirestoreErrorReport(
    exception: Throwable,
    operationType: OperationType,
    path: String?,
    userId: String?,
    userEmail: String?,
    emailVerified: Boolean?,
    providerIds: List<String>,
    explicitSecrets: Collection<String> = emptyList()
): String {
    val causes = generateSequence(exception) { it.cause }
    val rootError = causes.firstOrNull { it is FirebaseFirestoreException }
        ?: causes.firstOrNull { it !is CancellationException }
        ?: exception

    val secretsToScrub = buildList {
        addAll(explicitSecrets)
        if (!userEmail.isNullOrBlank()) {
            add(userEmail)
        }
    }

    val safeErrorCode = SecurityLogSanitizer.extractSafeErrorCode(rootError)
    val sanitizedMessage = SecurityLogSanitizer.sanitizeMessage(
        raw = rootError.message ?: rootError.javaClass.simpleName,
        explicitSecrets = secretsToScrub
    ).ifBlank { rootError.javaClass.simpleName }

    val sanitizedPath = SecurityLogSanitizer.sanitizePath(path)
    val pathJson = sanitizedPath?.let { jsonQuote(it) } ?: "null"
    val providersJson = providerIds.joinToString(prefix = "[", postfix = "]") { jsonQuote(it) }
    val userIdJson = userId?.let { jsonQuote(it) } ?: "null"
    val emailVerifiedJson = emailVerified?.toString() ?: "null"
    val isSynthetic = SecurityLogSanitizer.isSyntheticAuthEmail(userEmail)

    return buildString {
        append('{')
        append("\"errorCode\":").append(jsonQuote(safeErrorCode)).append(',')
        append("\"errorType\":").append(jsonQuote(rootError.javaClass.simpleName)).append(',')
        append("\"error\":").append(jsonQuote(sanitizedMessage)).append(',')
        append("\"operationType\":").append(jsonQuote(operationType.value)).append(',')
        append("\"path\":").append(pathJson).append(',')
        append("\"authInfo\":{")
        append("\"isSignedIn\":").append(!userId.isNullOrBlank()).append(',')
        append("\"userId\":").append(userIdJson).append(',')
        append("\"isSyntheticAuthAccount\":").append(isSynthetic).append(',')
        append("\"emailVerified\":").append(emailVerifiedJson).append(',')
        append("\"providerIds\":").append(providersJson)
        append("}}")
    }
}

private fun jsonQuote(value: String): String {
    val sb = StringBuilder(value.length + 2)
    sb.append('"')
    for (ch in value) {
        when (ch) {
            '\\' -> sb.append("\\\\")
            '"' -> sb.append("\\\"")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            else -> if (ch.code < 0x20) {
                sb.append("\\u%04x".format(ch.code))
            } else {
                sb.append(ch)
            }
        }
    }
    sb.append('"')
    return sb.toString()
}

fun handleFirestoreError(
    exception: Throwable,
    operationType: OperationType,
    path: String?,
    auth: FirebaseAuth = Firebase.auth
): String {
    val currentUser = auth.currentUser
    val providerIds = currentUser?.providerData
        ?.mapNotNull { it.providerId?.takeIf(String::isNotBlank) }
        ?: emptyList()

    val jsonString = buildSanitizedFirestoreErrorReport(
        exception = exception,
        operationType = operationType,
        path = path,
        userId = currentUser?.uid,
        userEmail = currentUser?.email,
        emailVerified = currentUser?.isEmailVerified,
        providerIds = providerIds
    )
    Log.e("FirestoreError", "Firestore Error: $jsonString")
    return jsonString
}

internal fun FirebaseAuth.authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
    val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
        trySend(firebaseAuth.currentUser)
    }
    addAuthStateListener(listener)
    awaitClose { removeAuthStateListener(listener) }
}
