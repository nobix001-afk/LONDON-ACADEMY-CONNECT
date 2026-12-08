package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.firebase.CreatedSparkInvitation
import com.example.data.firebase.FirestoreAccountInvitation
import com.example.data.firebase.SecurityLogSanitizer
import com.example.data.firebase.SparkInvitationPolicy
import com.example.data.firebase.SparkInvitationRepository
import com.example.data.firebase.SparkInvitationResult
import com.example.ui.components.AcademyDashboardHeader
import com.example.ui.components.SectionHeader
import com.example.ui.theme.*
import com.example.ui.viewmodel.EduViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

@Composable
fun SubAdminDashboardScreen(viewModel: EduViewModel) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val coroutineScope = rememberCoroutineScope()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val allStudents by viewModel.allStudents.collectAsStateWithLifecycle()
    val authenticatedMember = viewModel.authenticatedMember

    // Fail-closed: SUB_ADMIN may create STUDENT invitations ONLY (never TEACHER, STAFF, ADMIN, SUB_ADMIN, or OWNER)
    val allowedRoles = remember(authenticatedMember) {
        SparkInvitationPolicy.allowedInvitationRoles(authenticatedMember)
            .filter { it == "STUDENT" }
    }
    val unlinkedStudents = remember(allStudents, authenticatedMember) {
        if (SparkInvitationPolicy.canCreateInvitationForRole(authenticatedMember, "STUDENT")) {
            allStudents.filter { it.portalAuthUid.isBlank() }
        } else {
            emptyList()
        }
    }

    var loginId by remember { mutableStateOf("") }
    var fullName by remember { mutableStateOf("") }
    var isCreating by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var createdInvitation by remember { mutableStateOf<CreatedSparkInvitation?>(null) }
    var studentToProvisionLogin by remember { mutableStateOf<com.example.data.model.StudentEntity?>(null) }

    // Sub-Admin's own created STUDENT invitations
    var invitations by remember { mutableStateOf<List<FirestoreAccountInvitation>>(emptyList()) }
    var isLoadingInvitations by remember { mutableStateOf(true) }
    var invitationsError by remember { mutableStateOf<String?>(null) }
    var busyInvitationToken by remember { mutableStateOf<String?>(null) }
    var revokeTarget by remember { mutableStateOf<FirestoreAccountInvitation?>(null) }

    fun createInvitationRepo(): SparkInvitationRepository = SparkInvitationRepository(appContext)

    LaunchedEffect(authenticatedMember?.uid, authenticatedMember?.role, authenticatedMember?.isActive) {
        val caller = authenticatedMember
        if (caller == null || !caller.isActive || allowedRoles.isEmpty()) {
            invitations = emptyList()
            isLoadingInvitations = false
            return@LaunchedEffect
        }
        isLoadingInvitations = true
        try {
            createInvitationRepo().observeInvitations(caller)
                .catch { t ->
                    invitationsError = SecurityLogSanitizer.sanitizeMessage(t.localizedMessage)
                        .takeIf { it.isNotBlank() }
                        ?: "Unable to load your student invitations."
                    isLoadingInvitations = false
                }
                .collect { loaded ->
                    invitations = loaded
                    invitationsError = null
                    isLoadingInvitations = false
                }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            invitationsError = SecurityLogSanitizer.sanitizeMessage(t.localizedMessage)
                .takeIf { it.isNotBlank() }
                ?: "Unable to load your student invitations."
            isLoadingInvitations = false
        }
    }

    fun submitCreateStudentInvitation() {
        if (isCreating) return
        if (!SparkInvitationPolicy.canCreateInvitationForRole(authenticatedMember, "STUDENT")) {
            errorMessage = "Sub-Admin accounts can create STUDENT invitations only."
            return
        }
        val usernameErr = SparkInvitationPolicy.validatePortalUserId(loginId)
        if (usernameErr != null) {
            errorMessage = usernameErr
            return
        }
        val nameErr = SparkInvitationPolicy.validateDisplayName(fullName)
        if (nameErr != null) {
            errorMessage = nameErr
            return
        }

        errorMessage = null
        statusMessage = null
        isCreating = true
        coroutineScope.launch {
            val result = createInvitationRepo().createInvitation(
                caller = authenticatedMember,
                targetRole = "STUDENT",
                rawPortalUserId = loginId,
                rawDisplayName = fullName
            )
            when (result) {
                is SparkInvitationResult.Success -> {
                    loginId = ""
                    fullName = ""
                    createdInvitation = result.data
                    statusMessage = "Student invitation created for '${result.data.invitation.portalUserId}'."
                }
                is SparkInvitationResult.Error -> {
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
                subtitle = "Student Account Invitations • Single-Use Link",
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
                            text = "Invitation Creation Restricted",
                            style = AcademyTextStyles.SectionHeading,
                            color = RoyalNavy
                        )
                        Text(
                            text = "Your account does not have permission to create student invitations.",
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
                        title = "Student Invitations",
                        subtitle = "Sub-Admin accounts may invite STUDENT accounts only"
                    )

                    SparkCreateInvitationCard(
                        title = "Create Student Invitation",
                        subtitle = "Assign a permanent student username and generate a single-use activation link (72h expiry)",
                        allowedRoles = allowedRoles,
                        selectedRole = "STUDENT",
                        onRoleSelected = { errorMessage = null },
                        usernameInput = loginId,
                        onUsernameChange = {
                            loginId = it
                            errorMessage = null
                        },
                        displayNameInput = fullName,
                        onDisplayNameChange = {
                            fullName = it
                            errorMessage = null
                        },
                        isCreating = isCreating,
                        errorMessage = errorMessage,
                        onSubmit = { submitCreateStudentInvitation() },
                        cardTestTag = "subadmin_create_student_card",
                        usernameInputTestTag = "subadmin_student_login_id_input",
                        nameInputTestTag = "subadmin_student_name_input",
                        submitButtonTestTag = "subadmin_create_student_button",
                        errorTestTag = "subadmin_create_student_error"
                    )

                    if (statusMessage != null) {
                        Surface(
                            color = SuccessGreen.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("subadmin_invitation_status_banner")
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = "Success",
                                    tint = SuccessGreen,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = statusMessage.orEmpty(),
                                    fontFamily = InterFontFamily,
                                    fontSize = 12.sp,
                                    color = DarkText
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    SectionHeader(
                        title = "My Student Invitations (${invitations.size})",
                        subtitle = "Copy or share the token-only link, or revoke pending invitations"
                    )

                    if (invitationsError != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ErrorOutline,
                                    contentDescription = "Error",
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = invitationsError.orEmpty(),
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    } else if (isLoadingInvitations) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                color = RoyalMaroon,
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Loading invitations...", fontSize = 12.sp, color = MutedText)
                        }
                    } else if (invitations.isEmpty()) {
                        Surface(
                            color = PureWhite,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, BorderGrey),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "You have not created any student invitations yet.",
                                fontFamily = InterFontFamily,
                                fontSize = 12.sp,
                                color = MutedText,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    } else {
                        invitations.forEach { invitation ->
                            val canRevoke = SparkInvitationPolicy.canRevokeInvitation(authenticatedMember, invitation)
                            SparkInvitationRowCard(
                                invitation = invitation,
                                canRevoke = canRevoke,
                                isBusy = busyInvitationToken == invitation.token,
                                onCopyLink = {
                                    copyTextToClipboard(
                                        context = context,
                                        label = "Activation Link",
                                        text = invitation.tokenOnlyInvitationUrl()
                                    )
                                    errorMessage = null
                                    statusMessage = "Token-only activation link copied for '${invitation.portalUserId}'."
                                },
                                onShareLink = {
                                    shareTokenOnlyInvitationLink(context, invitation.tokenOnlyInvitationUrl())
                                },
                                onCopyUsername = {
                                    copyTextToClipboard(
                                        context = context,
                                        label = "Assigned Username",
                                        text = invitation.portalUserId
                                    )
                                    errorMessage = null
                                    statusMessage = "Assigned username '${invitation.portalUserId}' copied."
                                },
                                onRevokeClick = {
                                    errorMessage = null
                                    statusMessage = null
                                    revokeTarget = invitation
                                }
                            )
                        }
                    }

                    if (unlinkedStudents.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        SectionHeader(
                            title = "Students Without Login (${unlinkedStudents.size})",
                            subtitle = "Link existing enrolled students to STUDENT accounts"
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

    createdInvitation?.let { created ->
        SparkInvitationCreatedDialog(
            created = created,
            onDismiss = { createdInvitation = null }
        )
    }

    revokeTarget?.let { target ->
        SparkRevokeInvitationDialog(
            invitation = target,
            isBusy = busyInvitationToken == target.token,
            onConfirm = {
                if (busyInvitationToken != null) return@SparkRevokeInvitationDialog
                busyInvitationToken = target.token
                coroutineScope.launch {
                    when (val res = createInvitationRepo().revokeInvitation(authenticatedMember, target)) {
                        is SparkInvitationResult.Success -> {
                            errorMessage = null
                            statusMessage = "Invitation revoked and username '${target.portalUserId}' released."
                            revokeTarget = null
                        }
                        is SparkInvitationResult.Error -> {
                            errorMessage = res.message
                            revokeTarget = null
                        }
                    }
                    busyInvitationToken = null
                }
            },
            onDismiss = { revokeTarget = null }
        )
    }

    studentToProvisionLogin?.let { stu ->
        ProvisionStudentLoginDialog(
            student = stu,
            viewModel = viewModel,
            onInvitationCreated = { created ->
                studentToProvisionLogin = null
                errorMessage = null
                statusMessage = "Student activation link created for '${created.invitation.portalUserId}' (linked to ${stu.admissionNo})."
                createdInvitation = created
            },
            onDismiss = { studentToProvisionLogin = null }
        )
    }
}
