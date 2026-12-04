package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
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

@Composable
fun SubAdminDashboardScreen(viewModel: EduViewModel) {
    val coroutineScope = rememberCoroutineScope()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()

    var loginId by remember { mutableStateOf("") }
    var studentName by remember { mutableStateOf("") }
    var tempPassword by remember { mutableStateOf("") }
    var showTempPassword by remember { mutableStateOf(false) }
    var isCreating by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var oneTimeCredentials by remember { mutableStateOf<OneTimeCredentialsPayload?>(null) }

    fun submitCreateStudent() {
        if (isCreating) return
        val cleanId = normalizeUsername(loginId)
        val cleanName = studentName.trim()
        val submittedPassword = tempPassword

        if (cleanId.isBlank() || cleanName.isBlank() || submittedPassword.isBlank()) {
            errorMessage = "Please enter Student Login ID, Name, and Temporary Password."
            return
        }
        if (isPermanentOwnerIdentifier(cleanId)) {
            errorMessage = "Username '$PERMANENT_OWNER_USERNAME' is reserved for the permanent Owner account."
            return
        }

        errorMessage = null
        isCreating = true
        coroutineScope.launch {
            when (
                val result = FunctionsClient.createMember(
                    role = "STUDENT",
                    portalUserId = cleanId,
                    displayName = cleanName,
                    password = submittedPassword
                )
            ) {
                is FunctionsCallResult.Success -> {
                    val created = result.data
                    loginId = ""
                    studentName = ""
                    tempPassword = ""
                    showTempPassword = false
                    oneTimeCredentials = OneTimeCredentialsPayload(
                        title = "Student Created",
                        displayName = created.displayName,
                        role = "STUDENT",
                        loginId = created.portalUserId,
                        temporaryPassword = submittedPassword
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
        ?: viewModel.authenticatedMember?.displayName?.ifBlank { "Sub-Admin" }
        ?: "Sub-Admin"

    Scaffold(
        containerColor = LightGreyBg,
        topBar = {
            AcademyDashboardHeader(
                userName = displayName,
                roleLabel = "SUB_ADMIN",
                subtitle = "Student Onboarding Desk • Create Student Only",
                onLogoutClick = { viewModel.logout() },
                logoutTestTag = "subadmin_logout_button"
            )
        }
    ) { paddingValues ->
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
                    title = "Student Portal Provisioning",
                    subtitle = "Create new student login credentials securely"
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
                                    text = "Create Student",
                                    style = AcademyTextStyles.SectionHeading,
                                    fontSize = 18.sp,
                                    color = RoyalNavy
                                )
                                Text(
                                    text = "Creates a new STUDENT portal account with a one-time temporary password.",
                                    fontFamily = InterFontFamily,
                                    fontSize = 12.sp,
                                    color = MutedText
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
                            label = { Text("Student Login ID", fontFamily = InterFontFamily) },
                            placeholder = { Text("e.g. student101", fontFamily = InterFontFamily) },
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
                            value = studentName,
                            onValueChange = {
                                studentName = it
                                errorMessage = null
                            },
                            label = { Text("Student Full Name", fontFamily = InterFontFamily) },
                            placeholder = { Text("Enter student name", fontFamily = InterFontFamily) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Person,
                                    contentDescription = null,
                                    tint = RoyalNavy
                                )
                            },
                            singleLine = true,
                            enabled = !isCreating,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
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

                        OutlinedTextField(
                            value = tempPassword,
                            onValueChange = {
                                tempPassword = it
                                errorMessage = null
                            },
                            label = { Text("Temporary Password", fontFamily = InterFontFamily) },
                            supportingText = {
                                Text(
                                    "Min 8 characters with letters and numbers",
                                    fontFamily = InterFontFamily,
                                    color = MutedText
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Key,
                                    contentDescription = null,
                                    tint = RoyalNavy
                                )
                            },
                            singleLine = true,
                            enabled = !isCreating,
                            visualTransformation = if (showTempPassword) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done
                            ),
                            trailingIcon = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(
                                        onClick = {
                                            tempPassword = generateTemporaryPassword()
                                            showTempPassword = true
                                            errorMessage = null
                                        },
                                        enabled = !isCreating,
                                        modifier = Modifier.testTag("subadmin_generate_password_button")
                                    ) {
                                        Text(
                                            "Generate",
                                            fontFamily = PoppinsFontFamily,
                                            fontWeight = FontWeight.Medium,
                                            fontSize = 12.sp,
                                            color = RoyalMaroon
                                        )
                                    }
                                    IconButton(onClick = { showTempPassword = !showTempPassword }) {
                                        Icon(
                                            imageVector = if (showTempPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = if (showTempPassword) "Hide password" else "Show password",
                                            tint = RoyalNavy
                                        )
                                    }
                                }
                            },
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
                                .testTag("subadmin_student_password_input")
                        )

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
                            onClick = { submitCreateStudent() },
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
                                    text = "Creating Student...",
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
                                    text = "Create Student",
                                    fontFamily = PoppinsFontFamily,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    oneTimeCredentials?.let { payload ->
        OneTimePasswordDialog(
            payload = payload,
            onDismiss = { oneTimeCredentials = null }
        )
    }
}
