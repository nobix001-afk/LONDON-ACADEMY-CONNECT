package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.firebase.FirestoreAcademyMember
import com.example.data.firebase.InviteDiagnosticBuffer
import com.example.data.firebase.InviteDiagnosticEntry
import com.example.data.firebase.LegacyUsernameBackfillPlanner
import com.example.ui.theme.BorderGrey
import com.example.ui.theme.InterFontFamily
import com.example.ui.theme.MutedText
import com.example.ui.theme.PoppinsFontFamily
import com.example.ui.theme.PureWhite
import com.example.ui.theme.RoyalDarkRed
import com.example.ui.theme.RoyalNavy

/**
 * TEMPORARY Owner-only diagnostic dialog displaying sanitized in-memory INVITE_DIAG entries.
 * Never displays passwords, invitation tokens, synthetic auth emails, or other secrets.
 */
@Composable
fun InviteDiagnosticViewerDialog(
    caller: FirestoreAcademyMember?,
    entries: List<InviteDiagnosticEntry>,
    onCopyLogs: (String) -> Boolean,
    onClearLogs: () -> Unit,
    onDismiss: () -> Unit
) {
    // Defense-in-depth: never render diagnostics for any non-Owner caller.
    if (!LegacyUsernameBackfillPlanner.isAuthorizedOwner(caller)) {
        return
    }

    var copiedFeedback by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("invite_diag_viewer_dialog"),
        containerColor = PureWhite,
        icon = {
            Icon(
                imageVector = Icons.Default.Shield,
                contentDescription = "Owner-only diagnostic logs",
                tint = RoyalNavy,
                modifier = Modifier.size(28.dp)
            )
        },
        title = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "Invitation Diagnostic Logs",
                    fontFamily = PoppinsFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    color = RoyalNavy
                )
                Text(
                    text = "Temporary • Owner Only • In-Memory",
                    fontFamily = InterFontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = MutedText
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, BorderGrey),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Shows sanitized INVITE_DIAG failures from this app session only. " +
                            "Secrets, tokens, passwords, and synthetic auth emails are redacted and cleared when the app closes.",
                        fontFamily = InterFontFamily,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = MutedText,
                        modifier = Modifier.padding(10.dp)
                    )
                }

                if (entries.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = "No diagnostic errors captured",
                                tint = RoyalNavy.copy(alpha = 0.55f),
                                modifier = Modifier.size(28.dp)
                            )
                            Text(
                                text = "No invitation errors captured yet.",
                                fontFamily = InterFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                color = RoyalNavy
                            )
                            Text(
                                text = "Try creating the invitation once, then reopen this viewer.",
                                fontFamily = InterFontFamily,
                                fontSize = 11.sp,
                                color = MutedText
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(items = entries, key = { it.id }) { entry ->
                            InviteDiagnosticEntryCard(entry = entry)
                        }
                    }
                }

                if (copiedFeedback != null) {
                    Text(
                        text = copiedFeedback.orEmpty(),
                        fontFamily = InterFontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = RoyalNavy
                    )
                }

                Button(
                    onClick = {
                        val payload = InviteDiagnosticBuffer.formatForClipboard(entries)
                        val ok = onCopyLogs(payload)
                        copiedFeedback = if (ok) {
                            "Copied ${entries.size} diagnostic log(s) to clipboard."
                        } else {
                            "Could not copy diagnostic logs to clipboard."
                        }
                    },
                    enabled = entries.isNotEmpty(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = RoyalNavy),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("copy_invite_diag_logs_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Copy diagnostic logs",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Copy Diagnostic Logs",
                        fontFamily = InterFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                }
            }
        },
        dismissButton = {
            if (entries.isNotEmpty()) {
                OutlinedButton(
                    onClick = {
                        onClearLogs()
                        copiedFeedback = "Cleared in-memory diagnostic logs."
                    },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, RoyalDarkRed.copy(alpha = 0.5f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = RoyalDarkRed),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("clear_invite_diag_logs_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Clear diagnostic logs",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Clear", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("close_invite_diag_viewer_button")
            ) {
                Text("Close", fontWeight = FontWeight.SemiBold, color = RoyalNavy)
            }
        }
    )
}

@Composable
private fun InviteDiagnosticEntryCard(entry: InviteDiagnosticEntry) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.28f),
        border = BorderStroke(1.dp, RoyalDarkRed.copy(alpha = 0.25f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ErrorOutline,
                        contentDescription = "Error code",
                        tint = RoyalDarkRed,
                        modifier = Modifier.size(14.dp)
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = RoyalDarkRed.copy(alpha = 0.12f)
                    ) {
                        Text(
                            text = entry.errorCode,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp,
                            color = RoyalDarkRed,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    text = InviteDiagnosticBuffer.formatTimestamp(entry.timestampMillis),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = MutedText
                )
            }
            Text(
                text = "op: ${entry.operation}",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp,
                color = RoyalNavy
            )
            Text(
                text = "username: ${entry.username}",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "message: ${entry.sanitizedMessage}",
                fontFamily = InterFontFamily,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
