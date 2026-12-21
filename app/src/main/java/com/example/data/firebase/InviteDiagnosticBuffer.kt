package com.example.data.firebase

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * TEMPORARY diagnostic entry captured strictly in app memory from sanitized INVITE_DIAG logs.
 * Never persisted to disk, Room, DataStore, or Firestore.
 */
data class InviteDiagnosticEntry(
    val id: Long,
    val timestampMillis: Long,
    val operation: String,
    val username: String,
    val errorCode: String,
    val sanitizedMessage: String
)

/**
 * TEMPORARY process-local, in-memory ring buffer for sanitized INVITE_DIAG entries.
 *
 * Security guarantees:
 * - Strictly in-memory only (cleared on process death or manual Clear).
 * - Defensively re-sanitizes all values via [SecurityLogSanitizer] before storing and formatting.
 * - Read access helper [entriesForOwner] enforces Permanent Owner authorization.
 */
object InviteDiagnosticBuffer {

    private const val MAX_ENTRIES = 50
    private val nextId = AtomicLong(1L)
    private val _entries = MutableStateFlow<List<InviteDiagnosticEntry>>(emptyList())

    /** Internal state stream; UI should only collect/read when authorized as Permanent Owner. */
    val entries: StateFlow<List<InviteDiagnosticEntry>> = _entries.asStateFlow()

    fun record(
        operation: String,
        username: String,
        errorCode: String,
        sanitizedMessage: String,
        explicitSecrets: Collection<String> = emptyList(),
        timestampMillis: Long = System.currentTimeMillis()
    ) {
        val safeOp = SecurityLogSanitizer.sanitizeMessage(operation, explicitSecrets)
            .trim()
            .ifBlank { "unknown" }
            .take(120)
        val safeUsername = if (SecurityLogSanitizer.isSyntheticAuthEmail(username)) {
            "[REDACTED_AUTH_EMAIL]"
        } else {
            SecurityLogSanitizer.sanitizeMessage(username, explicitSecrets)
                .trim()
                .ifBlank { "-" }
                .take(80)
        }
        val safeCode = SecurityLogSanitizer.sanitizeMessage(errorCode, explicitSecrets)
            .trim()
            .ifBlank { "UNKNOWN" }
            .take(60)
        val safeMsg = SecurityLogSanitizer.sanitizeMessage(sanitizedMessage, explicitSecrets)
            .trim()
            .ifBlank { "No message" }
            .take(1000)

        val entry = InviteDiagnosticEntry(
            id = nextId.getAndIncrement(),
            timestampMillis = timestampMillis,
            operation = safeOp,
            username = safeUsername,
            errorCode = safeCode,
            sanitizedMessage = safeMsg
        )

        _entries.update { current ->
            (listOf(entry) + current).take(MAX_ENTRIES)
        }
    }

    fun entriesForOwner(caller: FirestoreAcademyMember?): List<InviteDiagnosticEntry> {
        if (!LegacyUsernameBackfillPlanner.isAuthorizedOwner(caller)) return emptyList()
        return _entries.value
    }

    fun clearForOwner(caller: FirestoreAcademyMember?) {
        if (!LegacyUsernameBackfillPlanner.isAuthorizedOwner(caller)) return
        _entries.value = emptyList()
    }

    fun formatTimestamp(timestampMillis: Long): String {
        return SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(timestampMillis))
    }

    fun formatForClipboard(entries: List<InviteDiagnosticEntry>): String {
        if (entries.isEmpty()) return "No INVITE_DIAG entries captured in this session."
        return buildString {
            appendLine("London Academy Connect - INVITE_DIAG (Owner Temporary Diagnostic Log)")
            appendLine("Entries: ${entries.size} (in-memory only, secrets redacted)")
            appendLine()
            entries.forEachIndexed { index, entry ->
                appendLine("#${index + 1} [${formatTimestamp(entry.timestampMillis)}]")
                appendLine("Operation: ${SecurityLogSanitizer.sanitizeMessage(entry.operation)}")
                appendLine("Username: ${SecurityLogSanitizer.sanitizeMessage(entry.username)}")
                appendLine("Error Code: ${SecurityLogSanitizer.sanitizeMessage(entry.errorCode)}")
                appendLine("Message: ${SecurityLogSanitizer.sanitizeMessage(entry.sanitizedMessage)}")
                if (index < entries.lastIndex) appendLine("---")
            }
        }.trimEnd()
    }
}
