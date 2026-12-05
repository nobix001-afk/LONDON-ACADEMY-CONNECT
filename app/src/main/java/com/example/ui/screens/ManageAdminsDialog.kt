package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.PasswordHasher
import com.example.data.firebase.PERMANENT_OWNER_USERNAME
import com.example.data.firebase.isPermanentOwnerIdentifier
import com.example.data.firebase.normalizeUsername
import com.example.data.model.UserEntity
import com.example.ui.theme.*
import com.example.ui.viewmodel.EduViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ManageAdminsDialog(
    viewModel: EduViewModel,
    onResetPassword: (userId: String, name: String) -> Unit,
    onDismiss: () -> Unit
) {
    val admins by viewModel.allAdmins.collectAsState()
    val currentUser by viewModel.currentUser.collectAsState()
    val allAttendance by viewModel.allEmployeeAttendance.collectAsState()

    val canCreateAdmin = viewModel.authenticatedMember?.canCreateRole("ADMIN") == true
    val todayStr = remember { SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date()) }

    var showCreateForm by remember { mutableStateOf(false) }
    var fullName by remember { mutableStateOf("") }
    var userId by remember { mutableStateOf("") }
    var contactNo by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var formError by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }
    var adminToRemove by remember { mutableStateOf<UserEntity?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .widthIn(max = 560.dp)
                .testTag("manage_admins_dialog"),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.AdminPanelSettings,
                                contentDescription = "Administrator Accounts",
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Administrator Accounts",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "${admins.size} active admin${if (admins.size == 1) "" else "s"} • All admins mark daily attendance",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("close_manage_admins_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close Manage Admins"
                        )
                    }
                }

                // Toggle Create New Admin Button (Owner or Admin with canCreateAdmins only)
                if (canCreateAdmin) {
                    Button(
                        onClick = {
                            showCreateForm = !showCreateForm
                            formError = null
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("toggle_create_admin_form_button"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (showCreateForm) MaterialTheme.colorScheme.secondaryContainer else RoyalMaroon,
                            contentColor = if (showCreateForm) MaterialTheme.colorScheme.onSecondaryContainer else PureWhite
                        )
                    ) {
                        Icon(
                            imageVector = if (showCreateForm) Icons.Default.ExpandLess else Icons.Default.PersonAddAlt1,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (showCreateForm) "Hide Create Admin Form" else "+ Create New Administrator",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                } else {
                    Surface(
                        color = LightGreyBg,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Only Admin Main Account or an Admin with 'Create Admins' permission can create or remove Administrators.",
                            fontSize = 12.sp,
                            color = DarkText,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                // Collapsible Create New Admin Form
                AnimatedVisibility(visible = canCreateAdmin && showCreateForm) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "New Administrator Credentials",
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Each Administrator gets their own login, full dashboard access, and daily GPS + photo attendance record.",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            OutlinedTextField(
                                value = fullName,
                                onValueChange = {
                                    fullName = it
                                    formError = null
                                },
                                label = { Text("Full Name *") },
                                leadingIcon = { Icon(Icons.Default.Person, contentDescription = null) },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("create_admin_name_input")
                            )

                            OutlinedTextField(
                                value = userId,
                                onValueChange = {
                                    userId = it.trim()
                                    formError = null
                                },
                                label = { Text("Admin User ID * (e.g. admin_rahul)") },
                                leadingIcon = { Icon(Icons.Default.Badge, contentDescription = null) },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("create_admin_userid_input")
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = contactNo,
                                    onValueChange = { contactNo = it },
                                    label = { Text("Phone (Optional)") },
                                    singleLine = true,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("create_admin_contact_input")
                                )
                                OutlinedTextField(
                                    value = email,
                                    onValueChange = { email = it },
                                    label = { Text("Email (Optional)") },
                                    singleLine = true,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("create_admin_email_input")
                                )
                            }

                            OutlinedTextField(
                                value = password,
                                onValueChange = {
                                    password = it
                                    formError = null
                                },
                                label = { Text("Strong Password *") },
                                leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
                                trailingIcon = {
                                    IconButton(
                                        onClick = { passwordVisible = !passwordVisible },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = if (passwordVisible) "Hide password" else "Show password"
                                        )
                                    }
                                },
                                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                supportingText = { Text("Min 8 chars, include letters & numbers, no spaces") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("create_admin_password_input")
                            )

                            OutlinedTextField(
                                value = confirmPassword,
                                onValueChange = {
                                    confirmPassword = it
                                    formError = null
                                },
                                label = { Text("Confirm Password *") },
                                leadingIcon = { Icon(Icons.Default.VerifiedUser, contentDescription = null) },
                                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("create_admin_confirm_password_input")
                            )

                            if (formError != null) {
                                Surface(
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = formError!!,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(10.dp)
                                    )
                                }
                            }

                            Button(
                                onClick = {
                                    val cleanName = fullName.trim()
                                    val cleanId = normalizeUsername(userId)
                                    val cleanEmail = normalizeUsername(email)
                                    if (cleanName.isBlank()) {
                                        formError = "Please enter the Administrator's full name."
                                        return@Button
                                    }
                                    if (cleanId.length < 3 || cleanId.any { it.isWhitespace() }) {
                                        formError = "Admin User ID must be at least 3 characters with no spaces."
                                        return@Button
                                    }
                                    if (isPermanentOwnerIdentifier(cleanId) || isPermanentOwnerIdentifier(cleanEmail)) {
                                        formError = "Username '$PERMANENT_OWNER_USERNAME' is reserved for Admin Main Account."
                                        return@Button
                                    }
                                    val strengthErr = PasswordHasher.validateStrength(password)
                                    if (strengthErr != null) {
                                        formError = strengthErr
                                        return@Button
                                    }
                                    if (password != confirmPassword) {
                                        formError = "Passwords do not match."
                                        return@Button
                                    }
                                    isSaving = true
                                    formError = null
                                    viewModel.createAdditionalAdmin(
                                        userId = cleanId,
                                        password = password,
                                        name = cleanName,
                                        contactNo = contactNo,
                                        email = email
                                    ) { ok, msg ->
                                        isSaving = false
                                        if (ok) {
                                            fullName = ""
                                            userId = ""
                                            contactNo = ""
                                            email = ""
                                            password = ""
                                            confirmPassword = ""
                                            showCreateForm = false
                                        } else {
                                            formError = msg
                                        }
                                    }
                                },
                                enabled = !isSaving,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("confirm_create_admin_button"),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = SuccessGreen,
                                    contentColor = Color.White
                                )
                            ) {
                                if (isSaving) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                        color = Color.White
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Securing & Creating...", fontWeight = FontWeight.Bold)
                                } else {
                                    Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Create Administrator", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Text(
                    text = "Registered Administrators (${admins.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                if (admins.isEmpty()) {
                    Text(
                        text = "No administrator accounts found.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    admins.forEach { admin ->
                        val isProtectedOwner = isPermanentOwnerIdentifier(admin.userId) ||
                            isPermanentOwnerIdentifier(admin.email)
                        val isCurrentAdmin = normalizeUsername(admin.userId) == normalizeUsername(currentUser?.userId.orEmpty())
                        val todayRecord = allAttendance.firstOrNull {
                            it.employeeId.equals(admin.userId, ignoreCase = true) && it.date == todayStr
                        }
                        val canRemove = canCreateAdmin && !isProtectedOwner && !isCurrentAdmin && admins.size > 1

                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("admin_account_card_${admin.userId}"),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isCurrentAdmin) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                }
                            )
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(CircleShape)
                                            .background(if (isCurrentAdmin) PrimaryBlue else SecondaryTeal),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = admin.name.trim().take(1).uppercase(Locale.getDefault()).ifBlank { "A" },
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 16.sp
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = admin.name,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 14.sp,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                            if (isCurrentAdmin) {
                                                Surface(
                                                    color = PrimaryBlue,
                                                    shape = RoundedCornerShape(6.dp)
                                                ) {
                                                    Text(
                                                        text = "YOU",
                                                        color = Color.White,
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                        }
                                        Text(
                                            text = "ID: ${admin.userId}" +
                                                (if (admin.contactNo.isNotBlank()) " • ${admin.contactNo}" else ""),
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (admin.email.isNotBlank()) {
                                            Text(
                                                text = admin.email,
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }

                                // Today's attendance status chip for this Admin
                                Surface(
                                    color = if (todayRecord != null) {
                                        SuccessGreen.copy(alpha = 0.14f)
                                    } else {
                                        TertiaryAmber.copy(alpha = 0.16f)
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = if (todayRecord != null) Icons.Default.CheckCircle else Icons.Default.Schedule,
                                            contentDescription = null,
                                            tint = if (todayRecord != null) SuccessGreen else TertiaryAmber,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = if (todayRecord != null) {
                                                val outText = if (todayRecord.checkOutTime.isNotBlank()) {
                                                    " • Out ${todayRecord.checkOutTime.take(5)}"
                                                } else ""
                                                "Today: ${todayRecord.status} • In ${todayRecord.time.take(5)}$outText"
                                            } else {
                                                "Today: Attendance Not Marked Yet"
                                            },
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (todayRecord != null) SuccessGreen else MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }

                                // Per-Admin Action Row
                                if (isProtectedOwner) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(top = 4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Shield,
                                            contentDescription = "Protected Admin Main Account",
                                            tint = RoyalNavy,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Admin Main Account — protected from removal or downgrade",
                                            fontSize = 11.sp,
                                            color = DarkText
                                        )
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = { onResetPassword(admin.userId, admin.name) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(48.dp)
                                                .testTag("reset_admin_password_${admin.userId}"),
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Icon(Icons.Default.LockReset, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Reset Password", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                        }

                                        if (canRemove) {
                                            OutlinedButton(
                                                onClick = { adminToRemove = admin },
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .height(48.dp)
                                                    .testTag("remove_admin_button_${admin.userId}"),
                                                shape = RoundedCornerShape(10.dp),
                                                colors = ButtonDefaults.outlinedButtonColors(contentColor = ErrorRed)
                                            ) {
                                                Icon(Icons.Default.PersonRemove, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text("Remove", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    adminToRemove?.let { target ->
        AlertDialog(
            onDismissRequest = { adminToRemove = null },
            icon = { Icon(Icons.Default.PersonRemove, contentDescription = null, tint = ErrorRed) },
            title = { Text("Remove Administrator?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Remove ${target.name} (ID: ${target.userId}) from Administrator access?\n\nTheir historical attendance records will be preserved, but they will no longer be able to sign in as Admin.",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.removeSecondaryAdmin(target.userId) { ok, _ ->
                            if (ok) {
                                adminToRemove = null
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ErrorRed,
                        contentColor = Color.White
                    ),
                    modifier = Modifier.testTag("confirm_remove_admin_button")
                ) {
                    Text("Remove Admin", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { adminToRemove = null },
                    modifier = Modifier.testTag("cancel_remove_admin_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}
