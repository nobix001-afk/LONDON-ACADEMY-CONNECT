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
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.PersonAdd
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
import com.example.data.firebase.CreatedMemberResponse
import com.example.data.firebase.EMPLOYEE_PROVISIONABLE_ROLES
import com.example.data.firebase.FunctionsCallResult
import com.example.data.firebase.PERMANENT_OWNER_USERNAME
import com.example.data.firebase.isPermanentOwnerIdentifier
import com.example.data.firebase.normalizeUsername
import com.example.data.model.EmployeeEntity
import com.example.data.model.StudentEntity
import com.example.ui.theme.*
import com.example.ui.viewmodel.EduViewModel

/**
 * Reusable dialog allowing Admin Main Account (OWNER) or an active ADMIN to provision
 * a Firebase Authentication login account for ANY existing employee record without an authUid.
 * - Requires explicit role selection (SUB_ADMIN, TEACHER, or STAFF) — never inferred from department.
 * - Preserves all existing employee details without creating duplicate records.
 * - Uses the server-configured DEFAULT_TEMP_PASSWORD secret + mustChangePassword = true.
 */
@Composable
internal fun ProvisionEmployeeLoginDialog(
    employee: EmployeeEntity,
    viewModel: EduViewModel,
    onProvisioned: (CreatedMemberResponse) -> Unit,
    onDismiss: () -> Unit
) {
    // Explicit role selection required: starts unselected so role is never guessed from department
    var selectedRole by remember(employee.employeeId) { mutableStateOf<String?>(null) }
    var portalUserId by remember(employee.employeeId) {
        mutableStateOf(normalizeUsername(employee.employeeId))
    }
    var isSubmitting by remember(employee.employeeId) { mutableStateOf(false) }
    var errorMessage by remember(employee.employeeId) { mutableStateOf<String?>(null) }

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
                        contentDescription = "Create Employee Login Account",
                        tint = RoyalMaroon,
                        modifier = Modifier.size(24.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Create Login Account",
                            style = AcademyTextStyles.SectionHeading,
                            fontSize = 18.sp,
                            color = RoyalNavy
                        )
                        Text(
                            text = "Link existing employee to Firebase Authentication",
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
                            text = "Branch: ${employee.branchName} • All existing profile & attendance data will be preserved.",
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
                    },
                    label = { Text("Login Username *", fontFamily = InterFontFamily) },
                    placeholder = { Text("e.g. ${normalizeUsername(employee.employeeId)}", fontFamily = InterFontFamily) },
                    supportingText = {
                        val normalized = normalizeUsername(portalUserId)
                        Text(
                            text = if (normalized.isNotBlank()) "Normalized login ID: $normalized" else "3-60 characters (letters, numbers, '.', '_', '-')",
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
                            imageVector = Icons.Default.Key,
                            contentDescription = "Server temporary password",
                            tint = RoyalNavy,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "The academy's server-configured temporary password will be assigned automatically. On first sign-in, this employee must set a new personal password.",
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
                        onClick = {
                            val roleChoice = selectedRole
                            val normalized = normalizeUsername(portalUserId)
                            if (roleChoice == null || roleChoice !in EMPLOYEE_PROVISIONABLE_ROLES) {
                                errorMessage = "Please explicitly select a role: SUB_ADMIN, TEACHER, or STAFF."
                                return@Button
                            }
                            if (normalized.length < 3) {
                                errorMessage = "Login username must be at least 3 characters."
                                return@Button
                            }
                            if (isPermanentOwnerIdentifier(normalized)) {
                                errorMessage = "Username '$PERMANENT_OWNER_USERNAME' is reserved for Admin Main Account."
                                return@Button
                            }
                            errorMessage = null
                            isSubmitting = true
                            viewModel.provisionEmployeeLoginAccount(
                                employee = employee,
                                role = roleChoice,
                                portalUserId = normalized
                            ) { result ->
                                isSubmitting = false
                                when (result) {
                                    is FunctionsCallResult.Success -> onProvisioned(result.data)
                                    is FunctionsCallResult.Error -> errorMessage = result.message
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
                            Text("Create Login", fontFamily = PoppinsFontFamily, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Reusable dialog allowing Admin Main Account (OWNER), active ADMIN, or active SUB_ADMIN
 * to provision a Firebase Authentication STUDENT login account for ANY existing student
 * record without a portalAuthUid.
 * - Preserves all existing student fees, attendance, admission details, and assigned teacher.
 * - Uses the server-configured DEFAULT_TEMP_PASSWORD secret + mustChangePassword = true.
 */
@Composable
internal fun ProvisionStudentLoginDialog(
    student: StudentEntity,
    viewModel: EduViewModel,
    onProvisioned: (CreatedMemberResponse) -> Unit,
    onDismiss: () -> Unit
) {
    val defaultUsername = remember(student.admissionNo, student.userId) {
        normalizeUsername(student.userId.ifBlank { student.admissionNo.replace("-", "") })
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
                        contentDescription = "Create Student Login Account",
                        tint = RoyalMaroon,
                        modifier = Modifier.size(24.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Create Student Login",
                            style = AcademyTextStyles.SectionHeading,
                            fontSize = 18.sp,
                            color = RoyalNavy
                        )
                        Text(
                            text = "Link existing student to Firebase Authentication (STUDENT)",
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
                            text = "Existing fees (₹${student.paidFees.toInt()} paid / ₹${student.totalFees.toInt()} total), attendance, and admission details will be preserved.",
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
                    label = { Text("Student Login Username *", fontFamily = InterFontFamily) },
                    placeholder = { Text("e.g. $defaultUsername", fontFamily = InterFontFamily) },
                    supportingText = {
                        val normalized = normalizeUsername(portalUserId)
                        Text(
                            text = if (normalized.isNotBlank()) "Normalized login ID: $normalized" else "3-60 characters (letters, numbers, '.', '_', '-')",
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
                            imageVector = Icons.Default.Key,
                            contentDescription = "Server temporary password",
                            tint = RoyalNavy,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Assigns role STUDENT with the server-configured temporary password. The student must set a personal password on first sign-in.",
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
                            val normalized = normalizeUsername(portalUserId)
                            if (normalized.length < 3) {
                                errorMessage = "Student username must be at least 3 characters."
                                return@Button
                            }
                            if (isPermanentOwnerIdentifier(normalized)) {
                                errorMessage = "Username '$PERMANENT_OWNER_USERNAME' is reserved for Admin Main Account."
                                return@Button
                            }
                            errorMessage = null
                            isSubmitting = true
                            viewModel.provisionStudentLoginAccount(
                                student = student,
                                portalUserId = normalized
                            ) { result ->
                                isSubmitting = false
                                when (result) {
                                    is FunctionsCallResult.Success -> onProvisioned(result.data)
                                    is FunctionsCallResult.Error -> errorMessage = result.message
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
                            Text("Create Login", fontFamily = PoppinsFontFamily, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}
