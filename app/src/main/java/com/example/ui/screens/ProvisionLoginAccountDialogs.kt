package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.firebase.CreatedSparkInvitation
import com.example.data.firebase.EMPLOYEE_PROVISIONABLE_ROLES
import com.example.data.firebase.SPARK_INVITATION_EXPIRY_HOURS
import com.example.data.firebase.SparkInvitationPolicy
import com.example.data.firebase.SparkInvitationResult
import com.example.data.firebase.SparkUsernameConflictCodes
import com.example.data.model.EmployeeEntity
import com.example.data.model.StudentEntity
import com.example.ui.theme.*
import com.example.ui.viewmodel.EduViewModel

/**
 * Spark-compatible dialog allowing Admin Main Account (OWNER) or an active ADMIN to create
 * a single-use activation invitation linked to ANY existing employee record without an authUid
 * (including HARSHLA004).
 *
 * Security invariants:
 * - Requires explicit role selection (SUB_ADMIN, TEACHER, or STAFF) — never inferred from department.
 * - Manually entered permanent username (trim + lowercase); blocks reserved OWNER IDs.
 * - Generates a token-only activation link (72h expiry); zero Cloud Functions or shared passwords.
 * - Preserves all existing employee profile and attendance history.
 */
@Composable
internal fun ProvisionEmployeeLoginDialog(
    employee: EmployeeEntity,
    viewModel: EduViewModel,
    onInvitationCreated: (CreatedSparkInvitation) -> Unit,
    onDismiss: () -> Unit
) {
    // Explicit role selection required: starts unselected so role is never guessed from department
    var selectedRole by remember(employee.employeeId) { mutableStateOf<String?>(null) }
    var portalUserId by remember(employee.employeeId) {
        mutableStateOf(SparkInvitationPolicy.normalizePortalUserId(employee.employeeId))
    }
    var isSubmitting by remember(employee.employeeId) { mutableStateOf(false) }
    var errorMessage by remember(employee.employeeId) { mutableStateOf<String?>(null) }
    var canRecoverStaleReservation by remember(employee.employeeId) { mutableStateOf(false) }

    fun submitProvision(recoverStale: Boolean) {
        val roleChoice = selectedRole
        if (roleChoice == null || roleChoice !in EMPLOYEE_PROVISIONABLE_ROLES) {
            errorMessage = "Please explicitly select a role: SUB_ADMIN, TEACHER, or STAFF."
            canRecoverStaleReservation = false
            return
        }
        val usernameErr = SparkInvitationPolicy.validatePortalUserId(portalUserId)
        if (usernameErr != null) {
            errorMessage = usernameErr
            canRecoverStaleReservation = false
            return
        }
        errorMessage = null
        canRecoverStaleReservation = false
        isSubmitting = true
        viewModel.provisionEmployeeLoginAccount(
            employee = employee,
            role = roleChoice,
            portalUserId = portalUserId,
            recoverStaleReservation = recoverStale
        ) { result ->
            isSubmitting = false
            when (result) {
                is SparkInvitationResult.Success -> onInvitationCreated(result.data)
                is SparkInvitationResult.Error -> {
                    errorMessage = result.message
                    canRecoverStaleReservation =
                        result.code == SparkUsernameConflictCodes.STALE_RESERVATION_RECOVERABLE
                }
            }
        }
    }

    Dialog(onDismissRequest = { if (!isSubmitting) onDismiss() }) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .testTag("provision_employee_login_dialog"),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = PureWhite),
            border = BorderStroke(1.dp, BorderGrey)
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PersonAdd,
                        contentDescription = "Create Employee Login Invitation",
                        tint = RoyalMaroon,
                        modifier = Modifier.size(24.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Create Login Invitation",
                            style = AcademyTextStyles.SectionHeading,
                            fontSize = 18.sp,
                            color = RoyalNavy
                        )
                        Text(
                            text = "Link existing employee via single-use Spark activation link",
                            fontFamily = InterFontFamily,
                            fontSize = 12.sp,
                            color = MutedText
                        )
                    }
                }

                // Read-only existing employee summary
                Surface(
                    color = LightGreyBg,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, BorderGrey),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = employee.name,
                            fontFamily = PoppinsFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            color = RoyalNavy
                        )
                        Text(
                            text = "Employee ID: ${employee.employeeId} • Dept: ${employee.department}",
                            fontFamily = InterFontFamily,
                            fontSize = 12.sp,
                            color = DarkText
                        )
                        Text(
                            text = "Branch: ${employee.branchName} • All existing profile & attendance records will be preserved.",
                            fontFamily = InterFontFamily,
                            fontSize = 11.sp,
                            color = MutedText
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Select Account Role (Required) *",
                        fontFamily = PoppinsFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        color = RoyalNavy
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        EMPLOYEE_PROVISIONABLE_ROLES.forEach { role ->
                            FilterChip(
                                selected = selectedRole == role,
                                onClick = {
                                    if (!isSubmitting) {
                                        selectedRole = role
                                        errorMessage = null
                                        canRecoverStaleReservation = false
                                    }
                                },
                                label = {
                                    Text(
                                        text = role,
                                        fontFamily = PoppinsFontFamily,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = RoyalMaroon,
                                    selectedLabelColor = PureWhite,
                                    containerColor = LightGreyBg,
                                    labelColor = RoyalNavy
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = !isSubmitting,
                                    selected = selectedRole == role,
                                    borderColor = BorderGrey,
                                    selectedBorderColor = RoyalMaroon
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("provision_emp_role_chip_${role.lowercase()}")
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = portalUserId,
                    onValueChange = {
                        portalUserId = it
                        errorMessage = null
                        canRecoverStaleReservation = false
                    },
                    label = { Text("Permanent Login Username *", fontFamily = InterFontFamily) },
                    placeholder = { Text("e.g. ${SparkInvitationPolicy.normalizePortalUserId(employee.employeeId)}", fontFamily = InterFontFamily) },
                    supportingText = {
                        val normalized = SparkInvitationPolicy.normalizePortalUserId(portalUserId)
                        Text(
                            text = if (normalized.isNotBlank()) "Permanent login ID: $normalized" else "3-40 characters (letters, numbers, '.', '_', '-')",
                            fontFamily = InterFontFamily,
                            fontSize = 11.sp
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Badge,
                            contentDescription = null,
                            tint = RoyalNavy
                        )
                    },
                    singleLine = true,
                    enabled = !isSubmitting,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        imeAction = ImeAction.Done
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("provision_emp_username_input")
                )

                Surface(
                    color = LightGreyBg,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, BorderGrey),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Link,
                            contentDescription = "Single-use activation link",
                            tint = RoyalNavy,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Generates a token-only activation link (valid ${SPARK_INVITATION_EXPIRY_HOURS}h). When ${employee.name} activates it and chooses their own personal password, their Firebase Auth UID is linked automatically to employee ${employee.employeeId}.",
                            fontFamily = InterFontFamily,
                            fontSize = 12.sp,
                            color = DarkText
                        )
                    }
                }

                if (errorMessage != null) {
                    Surface(
                        color = RoyalMaroonSoft,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, RoyalMaroon.copy(alpha = 0.25f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("provision_emp_error")
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ErrorOutline,
                                contentDescription = "Error",
                                tint = RoyalMaroon,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = errorMessage.orEmpty(),
                                color = RoyalMaroon,
                                fontFamily = InterFontFamily,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                if (canRecoverStaleReservation) {
                    OutlinedButton(
                        onClick = { submitProvision(recoverStale = true) },
                        enabled = !isSubmitting,
                        border = BorderStroke(1.dp, RoyalNavy),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = RoyalNavy),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("recover_stale_emp_reservation_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Release stale reservation and create invite",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Release Stale & Create Invite",
                            fontFamily = PoppinsFontFamily,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        enabled = !isSubmitting,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("cancel_provision_employee_login_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Cancel", fontFamily = PoppinsFontFamily, fontWeight = FontWeight.Medium)
                    }
                    Button(
                        onClick = { submitProvision(recoverStale = false) },
                        enabled = !isSubmitting,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RoyalMaroon,
                            contentColor = PureWhite
                        ),
                        modifier = Modifier
                            .weight(1.4f)
                            .height(48.dp)
                            .testTag("confirm_provision_employee_login_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        if (isSubmitting) {
                            CircularProgressIndicator(
                                color = PureWhite,
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Creating...", fontFamily = PoppinsFontFamily, fontSize = 13.sp)
                        } else {
                            Text("Create Invite Link", fontFamily = PoppinsFontFamily, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Spark-compatible dialog allowing Admin Main Account (OWNER), active ADMIN, or active SUB_ADMIN
 * to create a single-use STUDENT activation invitation linked to ANY existing student record
 * without a portalAuthUid.
 * - Preserves all existing student fees, attendance, admission details, interviews, and assigned teacher.
 * - Zero Cloud Functions or shared passwords.
 */
@Composable
internal fun ProvisionStudentLoginDialog(
    student: StudentEntity,
    viewModel: EduViewModel,
    onInvitationCreated: (CreatedSparkInvitation) -> Unit,
    onDismiss: () -> Unit
) {
    val defaultUsername = remember(student.admissionNo, student.userId) {
        SparkInvitationPolicy.normalizePortalUserId(student.userId.ifBlank { student.admissionNo.replace("-", "") })
    }
    var portalUserId by remember(student.admissionNo) { mutableStateOf(defaultUsername) }
    var isSubmitting by remember(student.admissionNo) { mutableStateOf(false) }
    var errorMessage by remember(student.admissionNo) { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = { if (!isSubmitting) onDismiss() }) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .testTag("provision_student_login_dialog"),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = PureWhite),
            border = BorderStroke(1.dp, BorderGrey)
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.School,
                        contentDescription = "Create Student Login Invitation",
                        tint = RoyalMaroon,
                        modifier = Modifier.size(24.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Create Student Invite",
                            style = AcademyTextStyles.SectionHeading,
                            fontSize = 18.sp,
                            color = RoyalNavy
                        )
                        Text(
                            text = "Link existing student via single-use Spark activation link",
                            fontFamily = InterFontFamily,
                            fontSize = 12.sp,
                            color = MutedText
                        )
                    }
                }

                // Read-only existing student summary
                Surface(
                    color = LightGreyBg,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, BorderGrey),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = student.name,
                            fontFamily = PoppinsFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            color = RoyalNavy
                        )
                        Text(
                            text = "Admission #: ${student.admissionNo} • ${student.courseName}",
                            fontFamily = InterFontFamily,
                            fontSize = 12.sp,
                            color = DarkText
                        )
                        Text(
                            text = "Existing fees (₹${student.paidFees.toInt()} paid / ₹${student.totalFees.toInt()} total), attendance, interviews, and admission details will be preserved.",
                            fontFamily = InterFontFamily,
                            fontSize = 11.sp,
                            color = MutedText
                        )
                    }
                }

                OutlinedTextField(
                    value = portalUserId,
                    onValueChange = {
                        portalUserId = it
                        errorMessage = null
                    },
                    label = { Text("Permanent Student Username *", fontFamily = InterFontFamily) },
                    placeholder = { Text("e.g. $defaultUsername", fontFamily = InterFontFamily) },
                    supportingText = {
                        val normalized = SparkInvitationPolicy.normalizePortalUserId(portalUserId)
                        Text(
                            text = if (normalized.isNotBlank()) "Permanent login ID: $normalized" else "3-40 characters (letters, numbers, '.', '_', '-')",
                            fontFamily = InterFontFamily,
                            fontSize = 11.sp
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Badge,
                            contentDescription = null,
                            tint = RoyalNavy
                        )
                    },
                    singleLine = true,
                    enabled = !isSubmitting,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        imeAction = ImeAction.Done
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("provision_stu_username_input")
                )

                Surface(
                    color = LightGreyBg,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, BorderGrey),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Link,
                            contentDescription = "Single-use activation link",
                            tint = RoyalNavy,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Creates a token-only STUDENT activation link (valid ${SPARK_INVITATION_EXPIRY_HOURS}h). The student sets their own personal password and links automatically to Admission #${student.admissionNo}.",
                            fontFamily = InterFontFamily,
                            fontSize = 12.sp,
                            color = DarkText
                        )
                    }
                }

                if (errorMessage != null) {
                    Surface(
                        color = RoyalMaroonSoft,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, RoyalMaroon.copy(alpha = 0.25f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("provision_stu_error")
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ErrorOutline,
                                contentDescription = "Error",
                                tint = RoyalMaroon,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = errorMessage.orEmpty(),
                                color = RoyalMaroon,
                                fontFamily = InterFontFamily,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        enabled = !isSubmitting,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("cancel_provision_student_login_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Cancel", fontFamily = PoppinsFontFamily, fontWeight = FontWeight.Medium)
                    }
                    Button(
                        onClick = {
                            val usernameErr = SparkInvitationPolicy.validatePortalUserId(portalUserId)
                            if (usernameErr != null) {
                                errorMessage = usernameErr
                                return@Button
                            }
                            errorMessage = null
                            isSubmitting = true
                            viewModel.provisionStudentLoginAccount(
                                student = student,
                                portalUserId = portalUserId
                            ) { result ->
                                isSubmitting = false
                                when (result) {
                                    is SparkInvitationResult.Success -> onInvitationCreated(result.data)
                                    is SparkInvitationResult.Error -> errorMessage = result.message
                                }
                            }
                        },
                        enabled = !isSubmitting,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RoyalMaroon,
                            contentColor = PureWhite
                        ),
                        modifier = Modifier
                            .weight(1.4f)
                            .height(48.dp)
                            .testTag("confirm_provision_student_login_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        if (isSubmitting) {
                            CircularProgressIndicator(
                                color = PureWhite,
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Creating...", fontFamily = PoppinsFontFamily, fontSize = 13.sp)
                        } else {
                            Text("Create Invite Link", fontFamily = PoppinsFontFamily, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}
