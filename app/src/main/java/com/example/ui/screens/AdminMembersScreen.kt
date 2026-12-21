package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LockReset
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.firebase.CreatedSparkInvitation
import com.example.data.firebase.FirestoreAcademyMember
import com.example.data.firebase.FirestoreAcademyRepository
import com.example.data.firebase.FirestoreAccountInvitation
import com.example.data.firebase.GoogleAuthManager
import com.example.data.firebase.InviteDiagnosticBuffer
import com.example.data.firebase.LegacyBackfillExecutionReport
import com.example.data.firebase.LegacyUsernameBackfillPlanner
import com.example.data.firebase.LegacyUsernameBackfillRunner
import com.example.data.firebase.PERMANENT_OWNER_EMAIL
import com.example.data.firebase.PERMANENT_OWNER_USERNAME
import com.example.data.firebase.SPARK_INVITATION_EXPIRY_HOURS
import com.example.data.firebase.SecurityLogSanitizer
import com.example.data.firebase.SparkInvitationPolicy
import com.example.data.firebase.SparkInvitationRepository
import com.example.data.firebase.SparkInvitationResult
import com.example.data.firebase.SparkUsernameConflictCodes
import com.example.data.firebase.isPermanentOwnerIdentifier
import com.example.ui.components.InviteDiagnosticViewerDialog
import com.example.ui.components.OwnerPasswordResetDialog
import com.example.ui.components.RoleBadge
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusPill
import com.example.ui.theme.*
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.security.SecureRandom

private const val TAG_ADMIN_MEMBERS = "AdminMembersScreen"
private val PASSWORD_RESETTABLE_ROLES = setOf("ADMIN", "SUB_ADMIN", "TEACHER", "STAFF", "STUDENT")

internal fun copyTextToClipboard(context: Context, label: String, text: String): Boolean {
    return runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        cm != null
    }.getOrDefault(false)
}

@Composable
fun AdminMembersSection(
    currentUid: String,
    currentMember: FirestoreAcademyMember? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val coroutineScope = rememberCoroutineScope()

    var members by remember { mutableStateOf<List<FirestoreAcademyMember>>(emptyList()) }
    var isLoadingMembers by remember { mutableStateOf(true) }
    var listError by remember { mutableStateOf<String?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var actionStatus by remember { mutableStateOf<String?>(null) }
    var busyMemberUid by remember { mutableStateOf<String?>(null) }
    var ownerResetCooldownSeconds by remember {
        mutableIntStateOf(GoogleAuthManager.ownerPasswordResetCooldownRemainingSeconds())
    }
    var ownerResetSentOnce by remember {
        mutableStateOf(GoogleAuthManager.hasSentOwnerPasswordReset())
    }

    LaunchedEffect(ownerResetCooldownSeconds) {
        if (ownerResetCooldownSeconds > 0) {
            delay(1_000L)
            ownerResetCooldownSeconds = GoogleAuthManager.ownerPasswordResetCooldownRemainingSeconds()
        }
    }

    val effectiveMember = remember(currentMember, members, currentUid) {
        members.firstOrNull { it.uid == currentUid } ?: currentMember
    }
    val allowedRoles = remember(effectiveMember) {
        SparkInvitationPolicy.allowedInvitationRoles(effectiveMember)
    }
    val canManageMembers = effectiveMember?.canManageAdminMember() == true

    // Spark Invitation state
    var invitations by remember { mutableStateOf<List<FirestoreAccountInvitation>>(emptyList()) }
    var isLoadingInvitations by remember { mutableStateOf(true) }
    var invitationListError by remember { mutableStateOf<String?>(null) }
    var busyInvitationToken by remember { mutableStateOf<String?>(null) }
    var revokeTarget by remember { mutableStateOf<FirestoreAccountInvitation?>(null) }
    var createdInvitation by remember { mutableStateOf<CreatedSparkInvitation?>(null) }

    // Create Invitation form state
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
    var createError by remember { mutableStateOf<String?>(null) }
    var canRecoverStaleReservation by remember { mutableStateOf(false) }

    // Dialog states
    var resetTarget by remember { mutableStateOf<FirestoreAcademyMember?>(null) }
    var deleteTarget by remember { mutableStateOf<FirestoreAcademyMember?>(null) }
    var showOwnerCodeResetDialog by remember { mutableStateOf(false) }

    // Owner-only manual legacy username reservation backfill state (never auto-run)
    val isPermanentOwnerCaller = remember(effectiveMember) {
        LegacyUsernameBackfillPlanner.isAuthorizedOwner(effectiveMember)
    }
    var isRunningLegacyBackfill by remember { mutableStateOf(false) }
    var legacyBackfillReport by remember { mutableStateOf<LegacyBackfillExecutionReport?>(null) }
    var legacyBackfillError by remember { mutableStateOf<String?>(null) }

    // TEMPORARY Owner-only in-memory INVITE_DIAG viewer state
    var showInviteDiagDialog by remember { mutableStateOf(false) }
    val rawInviteDiagEntries by InviteDiagnosticBuffer.entries.collectAsStateWithLifecycle()
    val visibleInviteDiagEntries = remember(isPermanentOwnerCaller, rawInviteDiagEntries) {
        if (isPermanentOwnerCaller) rawInviteDiagEntries else emptyList()
    }

    fun createRepo(): FirestoreAcademyRepository {
        val dbId = runCatching { appContext.getString(R.string.firestore_database_id).trim() }.getOrDefault("")
        val firestore = if (dbId.isNotEmpty()) FirebaseFirestore.getInstance(dbId) else FirebaseFirestore.getInstance()
        return FirestoreAcademyRepository(firestore)
    }

    fun createInvitationRepo(): SparkInvitationRepository = SparkInvitationRepository(appContext)

    fun refreshMembersManually() {
        coroutineScope.launch {
            isLoadingMembers = true
            isLoadingInvitations = true
            listError = null
            invitationListError = null
            try {
                val result = withTimeout(15_000L) {
                    createRepo().fetchAcademyMembersOnce()
                }
                result.onSuccess { loaded ->
                    members = loaded
                }.onFailure { err ->
                    listError = SecurityLogSanitizer.sanitizeMessage(err.localizedMessage)
                        .takeIf { it.isNotBlank() }
                        ?: "Unable to load members from academy/main/members."
                }
            } catch (_: TimeoutCancellationException) {
                Log.e(TAG_ADMIN_MEMBERS, "Loading members timed out after 15s")
                listError = "Loading members timed out after 15 seconds. Tap Refresh to try again."
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG_ADMIN_MEMBERS, "Unexpected error loading members: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}")
                listError = SecurityLogSanitizer.sanitizeMessage(t.localizedMessage)
                    .takeIf { it.isNotBlank() } ?: "Unable to load members."
            }
            try {
                val invResult = withTimeout(15_000L) {
                    createInvitationRepo().fetchInvitationsOnce(effectiveMember)
                }
                invResult.onSuccess { loaded ->
                    invitations = loaded
                }.onFailure { err ->
                    invitationListError = SecurityLogSanitizer.sanitizeMessage(err.localizedMessage)
                        .takeIf { it.isNotBlank() }
                        ?: "Unable to load account invitations."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                invitationListError = SecurityLogSanitizer.sanitizeMessage(t.localizedMessage)
                    .takeIf { it.isNotBlank() }
                    ?: "Unable to load account invitations."
            }
            isLoadingMembers = false
            isLoadingInvitations = false
        }
    }

    LaunchedEffect(Unit) {
        try {
            val repo = createRepo()
            repo.observeAcademyMembers()
                .catch { t ->
                    Log.e(
                        TAG_ADMIN_MEMBERS,
                        "Snapshot error observing academy/main/members: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}"
                    )
                    listError = SecurityLogSanitizer.sanitizeMessage(t.localizedMessage)
                        .takeIf { it.isNotBlank() }
                        ?: "Permission denied or network error reading academy/main/members."
                    isLoadingMembers = false
                }
                .collect { loaded ->
                    members = loaded
                    listError = null
                    isLoadingMembers = false
                }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(
                TAG_ADMIN_MEMBERS,
                "Failed to start observing academy/main/members: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}"
            )
            listError = SecurityLogSanitizer.sanitizeMessage(t.localizedMessage)
                .takeIf { it.isNotBlank() } ?: "Unable to load members."
            isLoadingMembers = false
        }
    }

    LaunchedEffect(effectiveMember?.uid, effectiveMember?.role, effectiveMember?.isActive) {
        val caller = effectiveMember
        if (caller == null || !caller.isActive) {
            invitations = emptyList()
            isLoadingInvitations = false
            return@LaunchedEffect
        }
        isLoadingInvitations = true
        try {
            createInvitationRepo().observeInvitations(caller)
                .catch { t ->
                    Log.e(
                        TAG_ADMIN_MEMBERS,
                        "Snapshot error observing account_invitations: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}"
                    )
                    invitationListError = SecurityLogSanitizer.sanitizeMessage(t.localizedMessage)
                        .takeIf { it.isNotBlank() }
                        ?: "Unable to load account invitations."
                    isLoadingInvitations = false
                }
                .collect { loaded ->
                    invitations = loaded
                    invitationListError = null
                    isLoadingInvitations = false
                }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            invitationListError = SecurityLogSanitizer.sanitizeMessage(t.localizedMessage)
                .takeIf { it.isNotBlank() }
                ?: "Unable to load account invitations."
            isLoadingInvitations = false
        }
    }

    fun submitCreateInvitation(recoverStaleReservation: Boolean = false) {
        if (isCreating) return
        val caller = effectiveMember
        if (!SparkInvitationPolicy.canCreateInvitationForRole(caller, selectedRole)) {
            createError = "You do not have permission to create $selectedRole invitations."
            canRecoverStaleReservation = false
            return
        }
        val usernameErr = SparkInvitationPolicy.validatePortalUserId(loginId)
        if (usernameErr != null) {
            createError = usernameErr
            canRecoverStaleReservation = false
            return
        }
        val nameErr = SparkInvitationPolicy.validateDisplayName(fullName)
        if (nameErr != null) {
            createError = nameErr
            canRecoverStaleReservation = false
            return
        }
        val cleanId = SparkInvitationPolicy.normalizePortalUserId(loginId)
        val activeMatchingMember = members.firstOrNull {
            !it.accountStatus.equals("SUPERSEDED", ignoreCase = true) &&
                it.supersededByUid.isBlank() &&
                SparkInvitationPolicy.normalizePortalUserId(it.portalUserId) == cleanId
        }
        if (activeMatchingMember != null) {
            createError = "Username '$cleanId' is already owned by an existing ${activeMatchingMember.role} member. Use Password Recovery below instead."
            canRecoverStaleReservation = false
            return
        }

        createError = null
        canRecoverStaleReservation = false
        actionError = null
        actionStatus = null
        isCreating = true

        coroutineScope.launch {
            val result = createInvitationRepo().createInvitation(
                caller = caller,
                targetRole = selectedRole,
                rawPortalUserId = loginId,
                rawDisplayName = fullName,
                existingMemberUsernames = members
                    .filter {
                        !it.accountStatus.equals("SUPERSEDED", ignoreCase = true) &&
                            it.supersededByUid.isBlank()
                    }
                    .map { it.portalUserId }
                    .toSet(),
                recoverStaleReservation = recoverStaleReservation
            )
            when (result) {
                is SparkInvitationResult.Success -> {
                    loginId = ""
                    fullName = ""
                    canRecoverStaleReservation = false
                    createdInvitation = result.data
                    actionStatus = "Invitation created for '${result.data.invitation.portalUserId}'."
                }
                is SparkInvitationResult.Error -> {
                    createError = result.message
                    canRecoverStaleReservation =
                        result.code == SparkUsernameConflictCodes.STALE_RESERVATION_RECOVERABLE
                }
            }
            isCreating = false
        }
    }

    if (effectiveMember != null && !canManageMembers) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 460.dp)
                    .testTag("members_access_denied_card"),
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
                        text = "Account Management Restricted",
                        style = AcademyTextStyles.SectionHeading,
                        color = RoyalNavy
                    )
                    Text(
                        text = "Only Admin Main Account and active Admin accounts can access full member management.",
                        fontFamily = InterFontFamily,
                        fontSize = 13.sp,
                        color = MutedText
                    )
                }
            }
        }
        return
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Create Spark Invitation Form Card (shown only if caller has at least one invitable role)
        if (allowedRoles.isNotEmpty()) {
            item {
                SparkCreateInvitationCard(
                    title = "Create Account Invitation",
                    subtitle = "Assign a permanent username and generate a single-use token-only link (72h expiry)",
                    allowedRoles = allowedRoles,
                    selectedRole = selectedRole,
                    onRoleSelected = { role ->
                        selectedRole = role
                        createError = null
                        canRecoverStaleReservation = false
                    },
                    usernameInput = loginId,
                    onUsernameChange = {
                        loginId = it
                        createError = null
                        canRecoverStaleReservation = false
                    },
                    displayNameInput = fullName,
                    onDisplayNameChange = {
                        fullName = it
                        createError = null
                        canRecoverStaleReservation = false
                    },
                    isCreating = isCreating,
                    errorMessage = createError,
                    onSubmit = { submitCreateInvitation(recoverStaleReservation = false) },
                    cardTestTag = "admin_create_member_card",
                    usernameInputTestTag = "create_member_login_id_input",
                    nameInputTestTag = "create_member_name_input",
                    submitButtonTestTag = "admin_create_member_submit_button",
                    errorTestTag = "create_member_error_banner",
                    showRecoverStaleAction = canRecoverStaleReservation,
                    onRecoverStaleSubmit = { submitCreateInvitation(recoverStaleReservation = true) },
                    recoverButtonTestTag = "admin_recover_stale_reservation_button"
                )
            }
        }

        // TEMPORARY Owner-only in-memory INVITE_DIAG viewer card
        if (isPermanentOwnerCaller) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("owner_invite_diag_card"),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = PureWhite),
                    border = BorderStroke(1.dp, BorderGrey),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Shield,
                                    contentDescription = "Temporary Owner-only diagnostic logs",
                                    tint = RoyalNavy,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Invitation Diagnostics (Owner Only)",
                                    fontFamily = PoppinsFontFamily,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    color = RoyalNavy
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (visibleInviteDiagEntries.isEmpty()) {
                                    MaterialTheme.colorScheme.surfaceVariant
                                } else {
                                    RoyalDarkRed.copy(alpha = 0.12f)
                                }
                            ) {
                                Text(
                                    text = "${visibleInviteDiagEntries.size} log(s)",
                                    fontFamily = InterFontFamily,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (visibleInviteDiagEntries.isEmpty()) MutedText else RoyalDarkRed,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                        Text(
                            text = "Temporary in-memory viewer for sanitized INVITE_DIAG errors from this session. Cleared when the app closes.",
                            fontFamily = InterFontFamily,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = MutedText
                        )
                        OutlinedButton(
                            onClick = { showInviteDiagDialog = true },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, RoyalNavy),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = RoyalNavy),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("open_invite_diag_viewer_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.ErrorOutline,
                                contentDescription = "Open diagnostic logs",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "View Diagnostic Logs",
                                fontFamily = InterFontFamily,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }

        // Pending & Recent Account Invitations Section
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Account Invitations (${invitations.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Single-use activation links • username never embedded in URL",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (invitationListError != null) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = invitationListError.orEmpty(),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        } else if (isLoadingInvitations) {
            item {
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
                    Text(
                        text = "Loading invitations...",
                        fontSize = 12.sp,
                        color = MutedText
                    )
                }
            }
        } else if (invitations.isEmpty()) {
            item {
                Surface(
                    color = PureWhite,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, BorderGrey),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "No account invitations yet. Create one above to reserve a username and share an activation link.",
                        fontFamily = InterFontFamily,
                        fontSize = 12.sp,
                        color = MutedText,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        } else {
            items(invitations, key = { "inv_${it.token}" }) { invitation ->
                val canRevoke = SparkInvitationPolicy.canRevokeInvitation(effectiveMember, invitation)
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
                        actionError = null
                        actionStatus = "Token-only activation link copied for '${invitation.portalUserId}'."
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
                        actionError = null
                        actionStatus = "Assigned username '${invitation.portalUserId}' copied."
                    },
                    onRevokeClick = {
                        actionError = null
                        actionStatus = null
                        revokeTarget = invitation
                    }
                )
            }
        }

        // Members Header + Refresh
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Academy Members (${members.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Live from academy/main/members",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = { refreshMembersManually() },
                    modifier = Modifier.testTag("refresh_members_button")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh members")
                }
            }
        }

        if (actionError != null) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("members_action_error_banner")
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
                            text = actionError.orEmpty(),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }

        if (actionStatus != null) {
            item {
                Surface(
                    color = SuccessGreen.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("members_action_status_banner")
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
                            text = actionStatus.orEmpty(),
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        if (isPermanentOwnerCaller) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("owner_legacy_username_backfill_card"),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = PureWhite),
                    border = BorderStroke(1.dp, BorderGrey),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = "Legacy Username Protection",
                                tint = RoyalNavy,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Legacy Username Protection (Owner Only)",
                                fontFamily = PoppinsFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                color = RoyalNavy
                            )
                        }
                        Text(
                            text = "Reserves pre-Spark legacy member usernames in username_reservations so Sub-Admins cannot create shadowing invitations. Safe, idempotent, and never overwrites existing reservations.",
                            fontFamily = InterFontFamily,
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = MutedText
                        )
                        OutlinedButton(
                            onClick = {
                                if (isRunningLegacyBackfill) return@OutlinedButton
                                isRunningLegacyBackfill = true
                                legacyBackfillError = null
                                legacyBackfillReport = null
                                coroutineScope.launch {
                                    when (val res = LegacyUsernameBackfillRunner(appContext).runOwnerBackfill(effectiveMember)) {
                                        is SparkInvitationResult.Success -> {
                                            legacyBackfillReport = res.data
                                            actionStatus = res.data.summaryMessage()
                                            actionError = null
                                        }
                                        is SparkInvitationResult.Error -> {
                                            legacyBackfillError = res.message
                                        }
                                    }
                                    isRunningLegacyBackfill = false
                                }
                            },
                            enabled = !isRunningLegacyBackfill,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, RoyalNavy),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = RoyalNavy),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("run_legacy_username_backfill_button")
                        ) {
                            if (isRunningLegacyBackfill) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = RoyalNavy
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Reserving Legacy Usernames...", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            } else {
                                Text("Reserve Legacy Member Usernames", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        if (legacyBackfillError != null) {
                            Text(
                                text = legacyBackfillError.orEmpty(),
                                color = MaterialTheme.colorScheme.error,
                                fontSize = 11.sp
                            )
                        }
                        legacyBackfillReport?.let { report ->
                            Text(
                                text = report.summaryMessage(),
                                color = RoyalNavy,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                            if (report.conflicts.isNotEmpty()) {
                                report.conflicts.take(5).forEach { conflict ->
                                    Text(
                                        text = "• ${conflict.portalUserId}: ${conflict.reason}",
                                        color = RoyalDarkRed,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (listError != null) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("members_list_error_banner")
                ) {
                    Text(
                        text = listError.orEmpty(),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }

        if (isLoadingMembers && members.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(32.dp))
                }
            }
        } else if (members.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        text = "No member accounts found in academy/main/members yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(18.dp)
                    )
                }
            }
        } else {
            items(members, key = { it.uid }) { member ->
                val isProtectedOwner = member.role.equals("OWNER", ignoreCase = true) ||
                    isPermanentOwnerIdentifier(member.email) ||
                    isPermanentOwnerIdentifier(member.portalUserId)
                val isSelf = member.uid == currentUid
                val isSuperseded = member.accountStatus.equals("SUPERSEDED", ignoreCase = true) ||
                    !member.supersededByUid.isNullOrBlank()
                val isRowBusy = busyMemberUid == member.uid
                val canResetPassword = !isProtectedOwner && !isSuperseded &&
                    member.role.uppercase() in PASSWORD_RESETTABLE_ROLES

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("member_card_${member.uid}"),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = PureWhite),
                    border = BorderStroke(1.dp, BorderGrey),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                val safeEmailForDisplay = member.email.takeIf {
                                    it.isNotBlank() && !SecurityLogSanitizer.isSyntheticAuthEmail(it)
                                }
                                val resolvedDisplayName = if (isProtectedOwner && com.example.data.firebase.isLegacyOwnerDisplayName(member.displayName)) {
                                    com.example.data.firebase.PERMANENT_OWNER_DISPLAY_NAME
                                } else {
                                    member.displayName.ifBlank {
                                        member.portalUserId.ifBlank {
                                            safeEmailForDisplay ?: "Member (${member.uid.take(6)})"
                                        }
                                    }
                                }
                                Text(
                                    text = resolvedDisplayName,
                                    fontFamily = PoppinsFontFamily,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp,
                                    color = RoyalNavy
                                )
                                val subtitle = buildString {
                                    if (isProtectedOwner) {
                                        append("ID: $PERMANENT_OWNER_USERNAME • $PERMANENT_OWNER_EMAIL")
                                    } else if (member.portalUserId.isNotBlank()) {
                                        append("ID: ${member.portalUserId}")
                                    } else if (safeEmailForDisplay != null) {
                                        append(safeEmailForDisplay)
                                    }
                                    if (isSelf) {
                                        if (isNotEmpty()) append(" • ")
                                        append("You")
                                    }
                                }
                                if (subtitle.isNotBlank()) {
                                    Text(
                                        text = subtitle,
                                        fontFamily = InterFontFamily,
                                        fontSize = 12.sp,
                                        color = MutedText
                                    )
                                }
                            }

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RoleBadge(role = member.role)
                                StatusPill(
                                    when {
                                        isSuperseded -> "SUPERSEDED"
                                        member.isActive -> "ACTIVE"
                                        else -> "INACTIVE"
                                    }
                                )
                            }
                        }

                        if (isProtectedOwner) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(top = 2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Shield,
                                    contentDescription = "Protected Admin Main Account",
                                    tint = RoyalNavy,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Admin Main Account — cannot be deleted, deactivated, or downgraded",
                                    fontFamily = InterFontFamily,
                                    fontSize = 12.sp,
                                    color = DarkText
                                )
                            }
                            if (isSelf) {
                                OutlinedButton(
                                    onClick = {
                                        if (isRowBusy || ownerResetCooldownSeconds > 0) return@OutlinedButton
                                        actionError = null
                                        actionStatus = null
                                        busyMemberUid = member.uid
                                        coroutineScope.launch {
                                            val resetResult = GoogleAuthManager.sendOwnerPasswordResetEmail(
                                                enteredIdentifier = PERMANENT_OWNER_USERNAME,
                                                allowBypassCooldown = false
                                            )
                                            resetResult.onSuccess { msg ->
                                                ownerResetSentOnce = true
                                                ownerResetCooldownSeconds = GoogleAuthManager.ownerPasswordResetCooldownRemainingSeconds()
                                                actionStatus = msg
                                            }.onFailure { err ->
                                                ownerResetCooldownSeconds = GoogleAuthManager.ownerPasswordResetCooldownRemainingSeconds()
                                                actionError = err.message ?: "Unable to send Admin Main Account password reset email."
                                            }
                                            busyMemberUid = null
                                        }
                                    },
                                    enabled = !isRowBusy && ownerResetCooldownSeconds == 0,
                                    border = BorderStroke(1.dp, RoyalNavy),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = RoyalNavy),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("owner_email_password_reset_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Email,
                                        contentDescription = "Send Admin Main Account Password Email",
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = when {
                                            isRowBusy -> "Sending Reset Email..."
                                            ownerResetCooldownSeconds > 0 -> "Request New Reset Link (Wait ${ownerResetCooldownSeconds}s)"
                                            else -> "Request New Reset Link ($PERMANENT_OWNER_EMAIL)"
                                        },
                                        fontFamily = PoppinsFontFamily,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 12.sp
                                    )
                                }
                                Button(
                                    onClick = {
                                        actionError = null
                                        actionStatus = null
                                        showOwnerCodeResetDialog = true
                                    },
                                    enabled = !isRowBusy,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = RoyalNavy,
                                        contentColor = PureWhite
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("owner_complete_reset_in_app_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.LockReset,
                                        contentDescription = "Verify Link and Reset Password",
                                        tint = PureWhite,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Verify Link and Reset Password",
                                        fontFamily = PoppinsFontFamily,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 13.sp
                                    )
                                }
                                Text(
                                    text = "Links sent to $PERMANENT_OWNER_EMAIL are single-use and expire after ~1 hour. Each new request invalidates older links—expand the Gmail thread and open ONLY the newest email at the bottom in your browser.",
                                    fontFamily = InterFontFamily,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    color = MutedText
                                )
                            }
                        } else {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (canResetPassword) {
                                    OutlinedButton(
                                        onClick = {
                                            actionError = null
                                            actionStatus = null
                                            resetTarget = member
                                        },
                                        enabled = !isRowBusy,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("member_reset_pw_${member.uid}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.LockReset,
                                            contentDescription = "Recover Password",
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Recover PW", fontSize = 12.sp)
                                    }
                                }

                                if (!isSelf && !isSuperseded) {
                                    OutlinedButton(
                                        onClick = {
                                            if (isRowBusy) return@OutlinedButton
                                            actionError = null
                                            actionStatus = null
                                            busyMemberUid = member.uid
                                            val targetActive = !member.isActive
                                            coroutineScope.launch {
                                                when (val res = createInvitationRepo().setMemberActiveSpark(effectiveMember, member, targetActive)) {
                                                    is SparkInvitationResult.Success -> {
                                                        val label = member.displayName.ifBlank { member.portalUserId }
                                                        actionStatus = if (targetActive) {
                                                            "Activated $label."
                                                        } else {
                                                            "Deactivated $label — academy Firestore access and login directory sign-in are revoked immediately."
                                                        }
                                                    }
                                                    is SparkInvitationResult.Error -> {
                                                        actionError = res.message
                                                    }
                                                }
                                                busyMemberUid = null
                                            }
                                        },
                                        enabled = !isRowBusy,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("member_toggle_active_${member.uid}")
                                    ) {
                                        Icon(
                                            imageVector = if (member.isActive) Icons.Default.Block else Icons.Default.CheckCircle,
                                            contentDescription = if (member.isActive) "Deactivate" else "Activate",
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = if (member.isActive) "Deactivate" else "Activate",
                                            fontSize = 12.sp
                                        )
                                    }
                                }

                                if (!isSelf) {
                                    OutlinedButton(
                                        onClick = {
                                            actionError = null
                                            actionStatus = null
                                            deleteTarget = member
                                        },
                                        enabled = !isRowBusy,
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = RoyalDarkRed),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("member_delete_${member.uid}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = "Delete",
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Delete", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(72.dp)) }
    }

    // Spark invitation created dialog (token-only URL + separately displayed assigned username)
    createdInvitation?.let { created ->
        SparkInvitationCreatedDialog(
            created = created,
            onDismiss = { createdInvitation = null }
        )
    }

    // Spark invitation revoke confirmation dialog
    revokeTarget?.let { target ->
        SparkRevokeInvitationDialog(
            invitation = target,
            isBusy = busyInvitationToken == target.token,
            onConfirm = {
                if (busyInvitationToken != null) return@SparkRevokeInvitationDialog
                busyInvitationToken = target.token
                coroutineScope.launch {
                    when (val res = createInvitationRepo().revokeInvitation(effectiveMember, target)) {
                        is SparkInvitationResult.Success -> {
                            actionError = null
                            actionStatus = "Invitation revoked and username '${target.portalUserId}' released."
                            revokeTarget = null
                        }
                        is SparkInvitationResult.Error -> {
                            actionError = res.message
                            revokeTarget = null
                        }
                    }
                    busyInvitationToken = null
                }
            },
            onDismiss = { revokeTarget = null }
        )
    }

    // Spark Account Recovery Invitation dialog (replaces Cloud Functions temporary password reset)
    resetTarget?.let { member ->
        SparkRecoveryInvitationDialog(
            caller = effectiveMember,
            member = member,
            repository = createInvitationRepo(),
            onDismiss = { resetTarget = null },
            onRecoveryInvitationCreated = { created ->
                resetTarget = null
                actionError = null
                actionStatus = "Spark recovery invitation created for '${created.invitation.portalUserId}'."
                createdInvitation = created
            }
        )
    }

    // Delete member confirmation dialog (Spark Firestore atomic revocation)
    deleteTarget?.let { member ->
        var isDeleting by remember(member.uid) { mutableStateOf(false) }
        var deleteDialogError by remember(member.uid) { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { if (!isDeleting) deleteTarget = null },
            icon = {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Delete member",
                    tint = RoyalDarkRed
                )
            },
            title = { Text("Remove Member Access?", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Remove ${member.displayName.ifBlank { member.portalUserId }} (${member.role}) from London Academy Connect? Their Firestore member record, login directory entry, and username reservation will be deleted immediately so they cannot access academy data."
                    )
                    Text(
                        text = "Historical employee/student records (attendance, fees, interviews) are preserved. Note: on Firebase Spark, the old Firebase Auth UID cannot be deleted client-side and remains an auth-only account with zero academy access unless optionally removed in Firebase Console.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (deleteDialogError != null) {
                        Text(
                            text = deleteDialogError.orEmpty(),
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 12.sp
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isDeleting) return@Button
                        isDeleting = true
                        deleteDialogError = null
                        coroutineScope.launch {
                            when (val res = createInvitationRepo().deleteMemberSpark(effectiveMember, member)) {
                                is SparkInvitationResult.Success -> {
                                    actionStatus = "Removed academy access for ${member.displayName.ifBlank { member.portalUserId }} (historical records preserved)."
                                    deleteTarget = null
                                }
                                is SparkInvitationResult.Error -> {
                                    deleteDialogError = res.message
                                }
                            }
                            isDeleting = false
                        }
                    },
                    enabled = !isDeleting,
                    colors = ButtonDefaults.buttonColors(containerColor = RoyalDarkRed),
                    modifier = Modifier.testTag("confirm_delete_member_button")
                ) {
                    Text(if (isDeleting) "Removing..." else "Remove Access", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { deleteTarget = null },
                    enabled = !isDeleting
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showOwnerCodeResetDialog) {
        OwnerPasswordResetDialog(
            initialIdentifier = PERMANENT_OWNER_USERNAME,
            cooldownSeconds = ownerResetCooldownSeconds,
            hasSentResetBefore = ownerResetSentOnce,
            onResetSent = {
                ownerResetSentOnce = true
                ownerResetCooldownSeconds = GoogleAuthManager.ownerPasswordResetCooldownRemainingSeconds()
            },
            onCooldownCleared = {
                ownerResetCooldownSeconds = GoogleAuthManager.ownerPasswordResetCooldownRemainingSeconds()
            },
            onPasswordChanged = { msg ->
                actionStatus = msg
                actionError = null
                ownerResetCooldownSeconds = 0
            },
            onDismiss = { showOwnerCodeResetDialog = false }
        )
    }

    if (showInviteDiagDialog && isPermanentOwnerCaller) {
        InviteDiagnosticViewerDialog(
            caller = effectiveMember,
            entries = visibleInviteDiagEntries,
            onCopyLogs = { text ->
                copyTextToClipboard(context, "INVITE_DIAG Logs", text)
            },
            onClearLogs = {
                InviteDiagnosticBuffer.clearForOwner(effectiveMember)
            },
            onDismiss = { showInviteDiagDialog = false }
        )
    }
}

@Composable
private fun SparkRecoveryInvitationDialog(
    caller: FirestoreAcademyMember?,
    member: FirestoreAcademyMember,
    repository: SparkInvitationRepository,
    onDismiss: () -> Unit,
    onRecoveryInvitationCreated: (CreatedSparkInvitation) -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    var isCreating by remember(member.uid) { mutableStateOf(false) }
    var dialogError by remember(member.uid) { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!isCreating) onDismiss() },
        icon = {
            Icon(
                imageVector = Icons.Default.Key,
                contentDescription = "Create Spark recovery link",
                tint = PrimaryBlue
            )
        },
        title = { Text("Create Password Recovery Link?", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Generate a single-use Spark Account Recovery Link (valid $SPARK_INVITATION_EXPIRY_HOURS hours) for ${member.displayName.ifBlank { member.portalUserId }} (${member.role}, username '${member.portalUserId}')?",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "When activated, the user sets a new personal password with a rotated Firebase Auth UID. Their permanent username, role, permissions, and linked employee/student records are preserved, and the previous UID is atomically marked SUPERSEDED.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (dialogError != null) {
                    Text(
                        text = dialogError.orEmpty(),
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (isCreating) return@Button
                    isCreating = true
                    dialogError = null
                    coroutineScope.launch {
                        when (val res = repository.createRecoveryInvitation(caller = caller, targetMember = member)) {
                            is SparkInvitationResult.Success -> {
                                onRecoveryInvitationCreated(res.data)
                            }
                            is SparkInvitationResult.Error -> {
                                dialogError = res.message
                            }
                        }
                        isCreating = false
                    }
                },
                enabled = !isCreating,
                modifier = Modifier.testTag("confirm_reset_member_password_button")
            ) {
                Text(if (isCreating) "Creating Link..." else "Create Recovery Link", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isCreating
            ) {
                Text("Cancel")
            }
        }
    )
}
