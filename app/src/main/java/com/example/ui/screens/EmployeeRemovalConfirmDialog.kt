package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.firebase.EmployeeDeletionOutcome
import com.example.data.firebase.EmployeeDeletionPreview
import com.example.data.firebase.SparkEmployeeDeletionCodes
import com.example.data.firebase.SparkInvitationResult
import com.example.data.model.EmployeeEntity
import com.example.ui.viewmodel.EduViewModel

/**
 * Cloud-first, Spark-compatible confirmation dialog for removing an employee.
 *
 * - Runs a read-only `Source.SERVER` impact preview before enabling removal.
 * - Shows exact impact: staff profile deletion, linked portal login revocation & username release,
 *   assigned student unassignment count, historical attendance preservation, and Spark Auth note.
 * - Keeps the dialog open with an inline error card if Firestore fails or device is offline
 *   (zero local deletions occur on failure).
 */
@Composable
fun EmployeeRemovalConfirmDialog(
    employee: EmployeeEntity,
    viewModel: EduViewModel,
    onRemoved: (EmployeeDeletionOutcome) -> Unit,
    onDismiss: () -> Unit
) {
    var previewAttempt by remember(employee.employeeId) { mutableIntStateOf(0) }
    var isLoadingPreview by remember(employee.employeeId) { mutableStateOf(true) }
    var preview by remember(employee.employeeId) { mutableStateOf<EmployeeDeletionPreview?>(null) }
    var previewError by remember(employee.employeeId) { mutableStateOf<String?>(null) }
    var previewErrorCode by remember(employee.employeeId) { mutableStateOf<String?>(null) }
    var isDeleting by remember(employee.employeeId) { mutableStateOf(false) }
    var deleteError by remember(employee.employeeId) { mutableStateOf<String?>(null) }

    LaunchedEffect(employee.employeeId, previewAttempt) {
        isLoadingPreview = true
        previewError = null
        previewErrorCode = null
        viewModel.previewEmployeeDeletion(employee) { result ->
            isLoadingPreview = false
            when (result) {
                is SparkInvitationResult.Success -> {
                    preview = result.data
                    previewError = null
                    previewErrorCode = null
                }
                is SparkInvitationResult.Error -> {
                    preview = null
                    previewError = result.message
                    previewErrorCode = result.code
                }
            }
        }
    }

    val isHardBlocked = previewErrorCode in setOf(
        SparkEmployeeDeletionCodes.PERMANENT_OWNER_PROTECTED,
        SparkEmployeeDeletionCodes.SELF_DELETE_BLOCKED,
        SparkEmployeeDeletionCodes.PERMISSION_DENIED
    )
    val canConfirmDelete = !isLoadingPreview && !isDeleting && preview != null && !isHardBlocked

    AlertDialog(
        onDismissRequest = { if (!isDeleting) onDismiss() },
        icon = {
            Icon(
                imageVector = Icons.Default.PersonRemove,
                contentDescription = "Remove staff member",
                tint = MaterialTheme.colorScheme.error
            )
        },
        title = {
            Text(
                text = "Remove Teacher / Staff?",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "${employee.name} (${employee.department}, ID: ${employee.employeeId})",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                if (isLoadingPreview) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("employee_delete_preview_loading")
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Text(
                                text = "Checking linked login access and assigned students on Firebase...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = preview != null) {
                    val plan = preview?.plan
                    if (plan != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("employee_delete_impact_card")
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    ImpactChecklistRow(
                                        icon = Icons.Default.PersonRemove,
                                        tint = MaterialTheme.colorScheme.error,
                                        text = if (plan.employeeExistsInCloud) {
                                            "Active staff profile will be removed from London Academy."
                                        } else {
                                            "Staff profile is already absent in Firebase; remaining local/linked records will be cleaned up."
                                        }
                                    )

                                    val portalText = when {
                                        plan.memberUidsToDelete.isNotEmpty() || plan.reservationUsernamesToDelete.isNotEmpty() -> {
                                            val usernamesLabel = plan.revokedUsernames
                                                .takeIf { it.isNotEmpty() }
                                                ?.joinToString(", ")
                                                ?.let { " ($it)" }
                                                .orEmpty()
                                            val inviteSuffix = if (plan.invitationTokensToRevoke.isNotEmpty()) {
                                                " and ${plan.invitationTokensToRevoke.size} pending invite(s) revoked"
                                            } else {
                                                ""
                                            }
                                            "Portal login access will be revoked, username released$usernamesLabel$inviteSuffix."
                                        }
                                        plan.invitationTokensToRevoke.isNotEmpty() ->
                                            "${plan.invitationTokensToRevoke.size} pending invitation(s) will be revoked and username released."
                                        else ->
                                            "No active portal login or pending invitations linked."
                                    }
                                    ImpactChecklistRow(
                                        icon = Icons.Default.LockOpen,
                                        tint = if (plan.hasPortalAccessToRevoke) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        text = portalText
                                    )

                                    val studentCount = plan.assignedStudentsToUnassign.size
                                    ImpactChecklistRow(
                                        icon = Icons.Default.School,
                                        tint = if (studentCount > 0) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        text = if (studentCount > 0) {
                                            "$studentCount assigned student(s) will be updated to Unassigned."
                                        } else {
                                            "No students currently assigned to this staff member."
                                        }
                                    )

                                    ImpactChecklistRow(
                                        icon = Icons.Default.History,
                                        tint = MaterialTheme.colorScheme.primary,
                                        text = "Historical employee attendance records will be preserved."
                                    )
                                }
                            }

                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Info,
                                        contentDescription = "Firebase Spark note",
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Spark plan note: All London Academy access ends immediately in Firestore. The old Firebase Auth login credential cannot be deleted from the app and remains auth-only with zero data access until optionally deleted in Firebase Console.",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                        }
                    }
                }

                val activeError = deleteError ?: previewError
                AnimatedVisibility(visible = activeError != null) {
                    if (activeError != null) {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("employee_delete_error_banner")
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ErrorOutline,
                                        contentDescription = "Removal error",
                                        tint = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = activeError,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                                if (preview == null && !isHardBlocked && !isLoadingPreview) {
                                    TextButton(
                                        onClick = { previewAttempt += 1 },
                                        modifier = Modifier
                                            .align(Alignment.End)
                                            .heightIn(min = 48.dp)
                                            .testTag("retry_employee_delete_preview_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Refresh,
                                            contentDescription = "Retry server check",
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Retry Check", fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (!canConfirmDelete) return@Button
                    isDeleting = true
                    deleteError = null
                    viewModel.removeEmployee(employee) { result ->
                        isDeleting = false
                        when (result) {
                            is SparkInvitationResult.Success -> {
                                onRemoved(result.data)
                            }
                            is SparkInvitationResult.Error -> {
                                deleteError = result.message
                            }
                        }
                    }
                },
                enabled = canConfirmDelete,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("confirm_remove_employee_button")
            ) {
                if (isDeleting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onError
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Removing...", fontWeight = FontWeight.Bold)
                } else {
                    Text(
                        text = if (deleteError != null) "Retry Remove" else "Remove Staff",
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = { if (!isDeleting) onDismiss() },
                enabled = !isDeleting,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("cancel_remove_employee_button")
            ) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun ImpactChecklistRow(
    icon: ImageVector,
    tint: Color,
    text: String
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(16.dp)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
