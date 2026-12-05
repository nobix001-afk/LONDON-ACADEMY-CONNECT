package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.firebase.FunctionsCallResult
import com.example.data.firebase.FunctionsClient
import com.example.data.firebase.PERMANENT_OWNER_USERNAME
import com.example.data.firebase.isPermanentOwnerIdentifier
import com.example.data.firebase.normalizeUsername
import com.example.ui.components.AcademyDashboardHeader
import com.example.ui.components.SectionHeader
import com.example.ui.theme.*
import com.example.ui.viewmodel.EduViewModel
import kotlinx.coroutines.launch

private val SUB_ADMIN_CREATABLE_ROLES = listOf("TEACHER", "STAFF", "STUDENT")

@Composable
fun SubAdminDashboardScreen(viewModel: EduViewModel) {
    val coroutineScope = rememberCoroutineScope()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val allStudents by viewModel.allStudents.collectAsStateWithLifecycle()
    val authenticatedMember = viewModel.authenticatedMember

    // Fail-closed: SUB_ADMIN may create ONLY TEACHER, STAFF, and STUDENT (never ADMIN, SUB_ADMIN, or OWNER)
    val allowedRoles = remember(authenticatedMember) {
        val memberRoles = authenticatedMember?.allowedCreatableRoles().orEmpty()
        memberRoles.filter { it in SUB_ADMIN_CREATABLE_ROLES }
    }
    val unlinkedStudents = remember(allStudents, authenticatedMember) {
        if (authenticatedMember?.canCreateRole("STUDENT") == true) {
            allStudents.filter { it.portalAuthUid.isBlank() }
        } else {
            emptyList()
        }
    }

    var selectedRole by remember(allowedRoles) {
        mutableStateOf(
            when {
                "STUDENT" in allowedRoles -> "STUDENT"
                allowedRoles.isNotEmpty() -> allowedRoles.first()
                else -> "STUDENT"
            }
        )
    }
    var loginId by remember { mutableStateOf("") }
    var fullName by remember { mutableStateOf("") }
    var isCreating by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var createdConfirmation by remember { mutableStateOf<AccountCreatedConfirmationPayload?>(null) }
    var studentToProvisionLogin by remember { mutableStateOf<com.example.data.model.StudentEntity?>(null) }

    val roleDisplayLabel = when (selectedRole) {
        "TEACHER" -> "Teacher"
        "STAFF" -> "Staff"
        else -> "Student"
    }

    fun submitCreateMember() {
        if (isCreating) return
        if (selectedRole !in allowedRoles || selectedRole !in SUB_ADMIN_CREATABLE_ROLES) {
            errorMessage = "Sub-Admin accounts can only create TEACHER, STAFF, or STUDENT accounts."
            return
        }
        val cleanId = normalizeUsername(loginId)
        val cleanName = fullName.trim()

        if (cleanId.isBlank() || cleanName.isBlank()) {
            errorMessage = "Please enter $roleDisplayLabel Login ID and Full Name."
            return
        }
        if (isPermanentOwnerIdentifier(cleanId)) {
            errorMessage = "Username '$PERMANENT_OWNER_USERNAME' is reserved for Admin Main Account."
            return
        }

        errorMessage = null
        isCreating = true
        val targetRole = selectedRole
        coroutineScope.launch {
            when (
                val result = FunctionsClient.createMember(
                    role = targetRole,
                    portalUserId = cleanId,
                    displayName = cleanName
                )
            ) {
                is FunctionsCallResult.Success -> {
                    val created = result.data
                    loginId = ""
                    fullName = ""
                    createdConfirmation = AccountCreatedConfirmationPayload(
                        title = "$roleDisplayLabel Account Created",
                        displayName = created.displayName,
                        role = created.role,
                        loginId = created.portalUserId,
                        notice = "Share the Login ID below with the new member. They must sign in with the academy temporary password and set their own personal password on first login."
                    )
                }
                is FunctionsCallResult.Error -> {
                    errorMessage = result.message
                }
            }
            isCreating = false
        }
    }

    val displayName = currentUser?.name?.ifBlank { "Sub-Admin" }
        ?: authenticatedMember?.displayName?.ifBlank { "Sub-Admin" }
        ?: "Sub-Admin"

    Scaffold(
        containerColor = LightGreyBg,
        topBar = {
            AcademyDashboardHeader(
                userName = displayName,
                roleLabel = "SUB_ADMIN",
                subtitle = "Account Provisioning • Teacher, Staff & Student",
                onLogoutClick = { viewModel.logout() },
                logoutTestTag = "subadmin_logout_button"
            )
        }
    ) { paddingValues ->
        if (allowedRoles.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 460.dp)
                        .testTag("subadmin_access_denied_card"),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = PureWhite),
                    border = BorderStroke(1.dp, BorderGrey)
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = "Access Restricted",
                            tint = RoyalMaroon,
                            modifier = Modifier.size(32.dp)
                        )
                        Text(
                            text = "Account Creation Restricted",
                            style = AcademyTextStyles.SectionHeading,
                            color = RoyalNavy
                        )
                        Text(
                            text = "Your account does not have permission to create portal accounts.",
                            fontFamily = InterFontFamily,
                            fontSize = 13.sp,
                            color = MutedText
                        )
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 560.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SectionHeader(
                        title = "Account Provisioning",
                        subtitle = "Create TEACHER, STAFF, and STUDENT portal accounts securely"
                    )

                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("subadmin_create_student_card"),
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = PureWhite),
                        border = BorderStroke(1.dp, BorderGrey),
                        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(RoyalMaroonSoft),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PersonAdd,
                                        contentDescription = null,
                                        tint = RoyalMaroon,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Create $roleDisplayLabel Account",
                                        style = AcademyTextStyles.SectionHeading,
                                        fontSize = 18.sp,
                                        color = RoyalNavy
                                    )
                                    Text(
                                        text = "Creates a new $selectedRole account with the server-configured temporary password. Admin accounts cannot be created here.",
                                        fontFamily = InterFontFamily,
                                        fontSize = 12.sp,
                                        color = MutedText
                                    )
                                }
                            }

                            // Allowed Role Selector (strictly TEACHER, STAFF, STUDENT)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                allowedRoles.forEach { role ->
                                    FilterChip(
                                        selected = selectedRole == role,
                                        onClick = {
                                            selectedRole = role
                                            errorMessage = null
                                        },
                                        label = {
                                            Text(
                                                text = role,
                                                fontFamily = PoppinsFontFamily,
                                                fontSize = 11.sp,
                                                maxLines = 1
                                            )
                                        },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = RoyalMaroon,
                                            selectedLabelColor = PureWhite,
                                            containerColor = LightGreyBg,
                                            labelColor = RoyalNavy
                                        ),
                                        border = FilterChipDefaults.filterChipBorder(
                                            enabled = true,
                                            selected = selectedRole == role,
                                            borderColor = BorderGrey,
                                            selectedBorderColor = RoyalMaroon
                                        ),
                                        modifier = Modifier.testTag("subadmin_role_chip_${role.lowercase()}")
                                    )
                                }
                            }

                            HorizontalDivider(color = BorderGrey)

                            OutlinedTextField(
                                value = loginId,
                                onValueChange = {
                                    loginId = it
                                    errorMessage = null
                                },
                                label = { Text("$roleDisplayLabel Login ID", fontFamily = InterFontFamily) },
                                placeholder = {
                                    Text(
                                        text = when (selectedRole) {
                                            "TEACHER" -> "e.g. teacher101"
                                            "STAFF" -> "e.g. staff101"
                                            else -> "e.g. student101"
                                        },
                                        fontFamily = InterFontFamily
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
                                enabled = !isCreating,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Ascii,
                                    imeAction = ImeAction.Next
                                ),
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = DarkText,
                                    unfocusedTextColor = DarkText,
                                    focusedBorderColor = RoyalNavy,
                                    unfocusedBorderColor = MutedText.copy(alpha = 0.45f),
                                    focusedLabelColor = RoyalNavy,
                                    unfocusedLabelColor = DarkText,
                                    focusedPlaceholderColor = MutedText,
                                    unfocusedPlaceholderColor = MutedText,
                                    cursorColor = RoyalNavy
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("subadmin_student_login_id_input")
                            )

                            OutlinedTextField(
                                value = fullName,
                                onValueChange = {
                                    fullName = it
                                    errorMessage = null
                                },
                                label = { Text("$roleDisplayLabel Full Name", fontFamily = InterFontFamily) },
                                placeholder = { Text("Enter full name", fontFamily = InterFontFamily) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Person,
                                        contentDescription = null,
                                        tint = RoyalNavy
                                    )
                                },
                                singleLine = true,
                                enabled = !isCreating,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                shape = RoundedCornerShape(14.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = DarkText,
                                    unfocusedTextColor = DarkText,
                                    focusedBorderColor = RoyalNavy,
                                    unfocusedBorderColor = MutedText.copy(alpha = 0.45f),
                                    focusedLabelColor = RoyalNavy,
                                    unfocusedLabelColor = DarkText,
                                    focusedPlaceholderColor = MutedText,
                                    unfocusedPlaceholderColor = MutedText,
                                    cursorColor = RoyalNavy
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("subadmin_student_name_input")
                            )

                            Surface(
                                color = LightGreyBg,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, BorderGrey),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Key,
                                        contentDescription = "Server-managed temporary password",
                                        tint = RoyalNavy,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "A server-configured temporary password is assigned automatically. The new member will be required to change it on first sign-in.",
                                        fontFamily = InterFontFamily,
                                        fontSize = 12.sp,
                                        color = DarkText
                                    )
                                }
                            }

                            if (errorMessage != null) {
                                Surface(
                                    color = RoyalMaroonSoft,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, RoyalMaroon.copy(alpha = 0.25f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("subadmin_create_student_error")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ErrorOutline,
                                            contentDescription = "Error",
                                            tint = RoyalMaroon,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = errorMessage.orEmpty(),
                                            color = RoyalMaroon,
                                            fontFamily = InterFontFamily,
                                            fontWeight = FontWeight.Medium,
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                            }

                            Button(
                                onClick = { submitCreateMember() },
                                enabled = !isCreating,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .testTag("subadmin_create_student_button"),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = RoyalMaroon,
                                    contentColor = PureWhite
                                )
                            ) {
                                if (isCreating) {
                                    CircularProgressIndicator(
                                        color = PureWhite,
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = "Creating $roleDisplayLabel...",
                                        fontFamily = PoppinsFontFamily,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.PersonAdd,
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = "Create $roleDisplayLabel",
                                        fontFamily = PoppinsFontFamily,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }

                    if (unlinkedStudents.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        SectionHeader(
                            title = "Students Without Login (${unlinkedStudents.size})",
                            subtitle = "Link existing enrolled students to Firebase STUDENT accounts"
                        )
                        unlinkedStudents.forEach { stu ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(containerColor = PureWhite),
                                border = BorderStroke(1.dp, BorderGrey)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = stu.name,
                                            fontFamily = PoppinsFontFamily,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 14.sp,
                                            color = RoyalNavy
                                        )
                                        Text(
                                            text = "Adm #: ${stu.admissionNo} • ${stu.courseName}",
                                            fontFamily = InterFontFamily,
                                            fontSize = 12.sp,
                                            color = MutedText
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    OutlinedButton(
                                        onClick = { studentToProvisionLogin = stu },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("subadmin_create_login_student_${stu.admissionNo}"),
                                        shape = RoundedCornerShape(10.dp),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = RoyalMaroon),
                                        border = BorderStroke(1.dp, RoyalMaroon.copy(alpha = 0.5f))
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.PersonAdd,
                                            contentDescription = "Create Login Account for ${stu.name}",
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Create Login", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    studentToProvisionLogin?.let { stu ->
        ProvisionStudentLoginDialog(
            student = stu,
            viewModel = viewModel,
            onProvisioned = { created ->
                studentToProvisionLogin = null
                createdConfirmation = AccountCreatedConfirmationPayload(
                    title = "Student Login Account Created",
                    displayName = created.displayName,
                    role = created.role,
                    loginId = created.portalUserId,
                    notice = "Firebase login account linked to existing student ${stu.admissionNo} while preserving all fee and attendance records. Share the Login ID below; they must sign in with the academy temporary password and set a personal password on first login."
                )
            },
            onDismiss = { studentToProvisionLogin = null }
        )
    }

    createdConfirmation?.let { payload ->
        AccountCreatedConfirmationDialog(
            payload = payload,
            onDismiss = { createdConfirmation = null }
        )
    }
}
