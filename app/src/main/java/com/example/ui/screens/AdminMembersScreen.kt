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
import com.example.R
import com.example.data.firebase.FirestoreAcademyMember
import com.example.data.firebase.FirestoreAcademyRepository
import com.example.data.firebase.FirestoreSubAdminPermissions
import com.example.data.firebase.FunctionsCallResult
import com.example.data.firebase.FunctionsClient
import com.example.data.firebase.GoogleAuthManager
import com.example.data.firebase.PERMANENT_OWNER_EMAIL
import com.example.data.firebase.PERMANENT_OWNER_USERNAME
import com.example.data.firebase.isPermanentOwnerIdentifier
import com.example.data.firebase.normalizeUsername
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
private val CREATABLE_PORTAL_ROLES = listOf("SUB_ADMIN", "TEACHER", "STAFF", "STUDENT")
private val PASSWORD_RESETTABLE_ROLES = setOf("SUB_ADMIN", "TEACHER", "STAFF", "STUDENT")

internal data class OneTimeCredentialsPayload(
    val title: String,
    val displayName: String,
    val role: String,
    val loginId: String,
    val temporaryPassword: String
)

internal fun generateTemporaryPassword(): String {
    val letters = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz"
    val digits = "23456789"
    val all = letters + digits
    val random = SecureRandom()
    val chars = mutableListOf<Char>()
    chars.add(letters[random.nextInt(letters.length)])
    chars.add(digits[random.nextInt(digits.length)])
    repeat(8) {
        chars.add(all[random.nextInt(all.length)])
    }
    for (i in chars.lastIndex downTo 1) {
        val j = random.nextInt(i + 1)
        val tmp = chars[i]
        chars[i] = chars[j]
        chars[j] = tmp
    }
    return chars.joinToString("")
}

internal fun copyTextToClipboard(context: Context, label: String, text: String): Boolean {
    return runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        cm != null
    }.getOrDefault(false)
}

@Composable
internal fun OneTimePasswordDialog(
    payload: OneTimeCredentialsPayload,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var copied by remember(payload) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = "Success",
                tint = SuccessGreen,
                modifier = Modifier.size(32.dp)
            )
        },
        title = {
            Text(
                text = payload.title,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Copy and share this temporary password now. It is shown only once and will not be displayed again.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "${payload.displayName} (${payload.role})",
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                        Text(
                            text = "Login ID: ${payload.loginId}",
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        Text(
                            text = "Temporary Password:",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = payload.temporaryPassword,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = PrimaryBlue,
                            modifier = Modifier.testTag("one_time_temp_password_text")
                        )
                    }
                }

                Text(
                    text = "The member will be forced to set a new password on their next sign-in.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedButton(
                    onClick = {
                        val copyBlock = "Login ID: ${payload.loginId}\nTemporary Password: ${payload.temporaryPassword}"
                        copied = copyTextToClipboard(context, "Temporary Credentials", copyBlock)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("copy_temp_password_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Copy temporary password",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (copied) "Copied Credentials" else "Copy ID & Password",
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                modifier = Modifier.testTag("one_time_password_done_button")
            ) {
                Text("Done", fontWeight = FontWeight.Bold)
            }
        }
    )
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
        effectiveMember?.allowedCreatableRoles() ?: CREATABLE_PORTAL_ROLES
    }

    // Create Member form state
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
    var adminEmail by remember { mutableStateOf("") }
    var fullName by remember { mutableStateOf("") }
    var tempPassword by remember { mutableStateOf("") }
    var showTempPassword by remember { mutableStateOf(false) }
    var isCreating by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf<String?>(null) }

    // Dialog states
    var oneTimeCredentials by remember { mutableStateOf<OneTimeCredentialsPayload?>(null) }
    var resetTarget by remember { mutableStateOf<FirestoreAcademyMember?>(null) }
    var deleteTarget by remember { mutableStateOf<FirestoreAcademyMember?>(null) }
    var showOwnerCodeResetDialog by remember { mutableStateOf(false) }

    fun createRepo(): FirestoreAcademyRepository {
        val dbId = runCatching { appContext.getString(R.string.firestore_database_id).trim() }.getOrDefault("")
        val firestore = if (dbId.isNotEmpty()) FirebaseFirestore.getInstance(dbId) else FirebaseFirestore.getInstance()
        return FirestoreAcademyRepository(firestore)
    }

    fun refreshMembersManually() {
        coroutineScope.launch {
            isLoadingMembers = true
            listError = null
            try {
                val result = withTimeout(15_000L) {
                    createRepo().fetchAcademyMembersOnce()
                }
                result.onSuccess { loaded ->
                    members = loaded
                }.onFailure { err ->
                    listError = err.localizedMessage?.takeIf { it.isNotBlank() }
                        ?: "Unable to load members from academy/main/members."
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG_ADMIN_MEMBERS, "Loading members timed out after 15s", e)
                listError = "Loading members timed out after 15 seconds. Tap Refresh to try again."
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG_ADMIN_MEMBERS, "Unexpected error loading members", t)
                listError = t.localizedMessage?.takeIf { it.isNotBlank() } ?: "Unable to load members."
            }
            isLoadingMembers = false
        }
    }

    LaunchedEffect(Unit) {
        try {
            val repo = createRepo()
            repo.observeAcademyMembers()
                .catch { t ->
                    Log.e(TAG_ADMIN_MEMBERS, "Snapshot error observing academy/main/members", t)
                    listError = t.localizedMessage?.takeIf { it.isNotBlank() }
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
            Log.e(TAG_ADMIN_MEMBERS, "Failed to start observing academy/main/members", t)
            listError = t.localizedMessage?.takeIf { it.isNotBlank() } ?: "Unable to load members."
            isLoadingMembers = false
        }
    }

    fun submitCreateMember() {
        if (isCreating) return
        if (selectedRole !in allowedRoles) {
            createError = "You do not have permission to create $selectedRole accounts."
            return
        }
        val cleanName = fullName.trim()
        val isCreatingGoogleAdmin = selectedRole == "ADMIN"

        if (isCreatingGoogleAdmin) {
            val cleanEmail = normalizeUsername(adminEmail)
            if (cleanEmail.isBlank() || !cleanEmail.contains("@") || cleanName.isBlank()) {
                createError = "Please enter a valid Google Email and Full Name for the Admin account."
                return
            }
            if (isPermanentOwnerIdentifier(cleanEmail)) {
                createError = "Account '$PERMANENT_OWNER_EMAIL' is reserved for the permanent Owner."
                return
            }

            createError = null
            actionError = null
            actionStatus = null
            isCreating = true

            coroutineScope.launch {
                val defaultAdminPerms = FirestoreSubAdminPermissions.defaultForAdmin().toServerMap("ADMIN")
                when (
                    val result = FunctionsClient.createMember(
                        role = "ADMIN",
                        displayName = cleanName,
                        email = cleanEmail,
                        permissions = defaultAdminPerms
                    )
                ) {
                    is FunctionsCallResult.Success -> {
                        adminEmail = ""
                        fullName = ""
                        actionStatus = "Admin invite created for $cleanEmail. They can now sign in with Google."
                    }
                    is FunctionsCallResult.Error -> {
                        createError = result.message
                    }
                }
                isCreating = false
            }
            return
        }

        val cleanId = normalizeUsername(loginId)
        val submittedPassword = tempPassword

        if (cleanId.isBlank() || cleanName.isBlank() || submittedPassword.isBlank()) {
            createError = "Please enter Login ID, Full Name, and Temporary Password."
            return
        }
        if (isPermanentOwnerIdentifier(cleanId)) {
            createError = "Username '$PERMANENT_OWNER_USERNAME' is reserved for the permanent Owner account."
            return
        }

        createError = null
        actionError = null
        actionStatus = null
        isCreating = true

        coroutineScope.launch {
            val permissions = if (selectedRole == "SUB_ADMIN") {
                FirestoreSubAdminPermissions.defaultForSubAdmin().toServerMap("SUB_ADMIN")
            } else {
                null
            }

            when (
                val result = FunctionsClient.createMember(
                    role = selectedRole,
                    portalUserId = cleanId,
                    displayName = cleanName,
                    password = submittedPassword,
                    permissions = permissions
                )
            ) {
                is FunctionsCallResult.Success -> {
                    val created = result.data
                    loginId = ""
                    fullName = ""
                    tempPassword = ""
                    showTempPassword = false
                    oneTimeCredentials = OneTimeCredentialsPayload(
                        title = "Member Created",
                        displayName = created.displayName,
                        role = created.role,
                        loginId = created.portalUserId,
                        temporaryPassword = submittedPassword
                    )
                }
                is FunctionsCallResult.Error -> {
                    createError = result.message
                }
            }
            isCreating = false
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Create Member Form Card (shown only if caller has at least one creatable role)
        if (allowedRoles.isNotEmpty()) {
            item {
                val isGoogleAdminRole = selectedRole == "ADMIN"
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("admin_create_member_card"),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = PureWhite),
                    border = BorderStroke(1.dp, BorderGrey),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.PersonAdd,
                                contentDescription = null,
                                tint = RoyalNavy,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = "Create Academy Member",
                                    style = AcademyTextStyles.SectionHeading,
                                    color = RoyalNavy
                                )
                                Text(
                                    text = "Provision authorized accounts via Cloud Functions",
                                    fontFamily = InterFontFamily,
                                    fontSize = 12.sp,
                                    color = MutedText
                                )
                            }
                        }

                        // Role Selector Chips (horizontally scrollable for up to 5 roles)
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
                                        createError = null
                                    },
                                    label = {
                                        Text(
                                            text = role.replace("_", " "),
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
                                    modifier = Modifier.testTag("member_role_chip_${role.lowercase()}")
                                )
                            }
                        }

                        if (isGoogleAdminRole) {
                            OutlinedTextField(
                                value = adminEmail,
                                onValueChange = {
                                    adminEmail = it
                                    createError = null
                                },
                                label = { Text("Admin Google Email") },
                                placeholder = { Text("e.g. principal@gmail.com") },
                                singleLine = true,
                                enabled = !isCreating,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Email,
                                    imeAction = ImeAction.Next
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("create_member_admin_email_input")
                            )
                        } else {
                            OutlinedTextField(
                                value = loginId,
                                onValueChange = {
                                    loginId = it
                                    createError = null
                                },
                                label = { Text("Login ID") },
                                placeholder = { Text("e.g. student101 or teacher1") },
                                singleLine = true,
                                enabled = !isCreating,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Ascii,
                                    imeAction = ImeAction.Next
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("create_member_login_id_input")
                            )
                        }

                        OutlinedTextField(
                            value = fullName,
                            onValueChange = {
                                fullName = it
                                createError = null
                            },
                            label = { Text("Full Name") },
                            placeholder = { Text("Member display name") },
                            singleLine = true,
                            enabled = !isCreating,
                            keyboardOptions = KeyboardOptions(
                                imeAction = if (isGoogleAdminRole) ImeAction.Done else ImeAction.Next
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("create_member_name_input")
                        )

                        if (!isGoogleAdminRole) {
                            OutlinedTextField(
                                value = tempPassword,
                                onValueChange = {
                                    tempPassword = it
                                    createError = null
                                },
                                label = { Text("Temporary Password") },
                                supportingText = { Text("Min 8 characters with letters and numbers") },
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
                                                createError = null
                                            },
                                            enabled = !isCreating,
                                            modifier = Modifier.testTag("generate_temp_password_button")
                                        ) {
                                            Text("Generate", fontSize = 12.sp)
                                        }
                                        IconButton(onClick = { showTempPassword = !showTempPassword }) {
                                            Icon(
                                                imageVector = if (showTempPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                contentDescription = if (showTempPassword) "Hide password" else "Show password"
                                            )
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("create_member_password_input")
                            )
                        }

                        if (createError != null) {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("create_member_error_banner")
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
                                        text = createError.orEmpty(),
                                        color = MaterialTheme.colorScheme.onErrorContainer,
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
                                .height(50.dp)
                                .testTag("admin_create_member_submit_button"),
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
                                Text("Creating Member...", fontFamily = PoppinsFontFamily, fontWeight = FontWeight.Medium)
                            } else {
                                Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Create ${selectedRole.replace("_", " ")}", fontFamily = PoppinsFontFamily, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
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
                val isRowBusy = busyMemberUid == member.uid
                val canResetPassword = !isProtectedOwner && member.role.uppercase() in PASSWORD_RESETTABLE_ROLES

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
                                Text(
                                    text = member.displayName.ifBlank { member.portalUserId.ifBlank { member.email } },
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
                                    } else if (member.email.isNotBlank()) {
                                        append(member.email)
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
                                StatusPill(if (member.isActive) "ACTIVE" else "INACTIVE")
                            }
                        }

                        if (isProtectedOwner) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(top = 2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Shield,
                                    contentDescription = "Protected Owner",
                                    tint = RoyalNavy,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Permanent Owner account — cannot be deleted, deactivated, or downgraded",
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
                                                actionError = err.message ?: "Unable to send Owner password reset email."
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
                                        contentDescription = "Send Owner Password Email",
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = when {
                                            isRowBusy -> "Sending Fresh Reset Link..."
                                            ownerResetCooldownSeconds > 0 -> "Wait ${ownerResetCooldownSeconds}s to Request New Link"
                                            ownerResetSentOnce -> "Request New Reset Link ($PERMANENT_OWNER_EMAIL)"
                                            else -> "Email Password Setup / Reset ($PERMANENT_OWNER_EMAIL)"
                                        },
                                        fontFamily = PoppinsFontFamily,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 12.sp
                                    )
                                }
                                if (ownerResetSentOnce && ownerResetCooldownSeconds > 0) {
                                    TextButton(
                                        onClick = {
                                            if (isRowBusy) return@TextButton
                                            actionError = null
                                            actionStatus = null
                                            busyMemberUid = member.uid
                                            coroutineScope.launch {
                                                val resetResult = GoogleAuthManager.sendOwnerPasswordResetEmail(
                                                    enteredIdentifier = PERMANENT_OWNER_USERNAME,
                                                    allowBypassCooldown = true
                                                )
                                                resetResult.onSuccess { msg ->
                                                    ownerResetSentOnce = true
                                                    ownerResetCooldownSeconds = GoogleAuthManager.ownerPasswordResetCooldownRemainingSeconds()
                                                    actionStatus = msg
                                                }.onFailure { err ->
                                                    ownerResetCooldownSeconds = GoogleAuthManager.ownerPasswordResetCooldownRemainingSeconds()
                                                    actionError = err.message ?: "Unable to send Owner password reset email."
                                                }
                                                busyMemberUid = null
                                            }
                                        },
                                        enabled = !isRowBusy,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("owner_expired_link_request_fresh_button")
                                    ) {
                                        Text(
                                            text = "Link Expired or Already Used? Request Fresh Link",
                                            fontFamily = PoppinsFontFamily,
                                            fontWeight = FontWeight.Medium,
                                            fontSize = 12.sp,
                                            color = RoyalMaroon
                                        )
                                    }
                                }
                                TextButton(
                                    onClick = {
                                        actionError = null
                                        actionStatus = null
                                        showOwnerCodeResetDialog = true
                                    },
                                    enabled = !isRowBusy,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("owner_complete_reset_in_app_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.LockReset,
                                        contentDescription = "Complete Reset With Link",
                                        tint = RoyalNavy,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Have the Newest Reset Link? Set Password In App",
                                        fontFamily = PoppinsFontFamily,
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 12.sp,
                                        color = RoyalNavy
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
                                            contentDescription = "Reset Password",
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Reset PW", fontSize = 12.sp)
                                    }
                                }

                                OutlinedButton(
                                    onClick = {
                                        if (isRowBusy) return@OutlinedButton
                                        actionError = null
                                        actionStatus = null
                                        busyMemberUid = member.uid
                                        val targetActive = !member.isActive
                                        coroutineScope.launch {
                                            when (val res = FunctionsClient.setMemberActive(member.uid, targetActive)) {
                                                is FunctionsCallResult.Success -> {
                                                    actionStatus = if (res.data.isActive) {
                                                        "Activated ${member.displayName.ifBlank { member.portalUserId }}."
                                                    } else {
                                                        "Deactivated ${member.displayName.ifBlank { member.portalUserId }}."
                                                    }
                                                }
                                                is FunctionsCallResult.Error -> {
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

        item { Spacer(modifier = Modifier.height(72.dp)) }
    }

    // One-time temporary password success dialog
    oneTimeCredentials?.let { payload ->
        OneTimePasswordDialog(
            payload = payload,
            onDismiss = { oneTimeCredentials = null }
        )
    }

    // Reset password dialog
    resetTarget?.let { member ->
        ResetMemberPasswordDialog(
            member = member,
            onDismiss = { resetTarget = null },
            onPasswordResetSuccess = { newTempPassword ->
                resetTarget = null
                oneTimeCredentials = OneTimeCredentialsPayload(
                    title = "Password Reset",
                    displayName = member.displayName.ifBlank { member.portalUserId },
                    role = member.role,
                    loginId = member.portalUserId.ifBlank { member.email },
                    temporaryPassword = newTempPassword
                )
            }
        )
    }

    // Delete member confirmation dialog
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
            title = { Text("Delete Member?", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Permanently remove ${member.displayName.ifBlank { member.portalUserId }} (${member.role})? They will immediately lose login access."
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
                            when (val res = FunctionsClient.deleteMember(member.uid)) {
                                is FunctionsCallResult.Success -> {
                                    actionStatus = "Deleted ${member.displayName.ifBlank { member.portalUserId }}."
                                    deleteTarget = null
                                }
                                is FunctionsCallResult.Error -> {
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
                    Text(if (isDeleting) "Deleting..." else "Delete", fontWeight = FontWeight.Bold)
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
        var resetLinkInput by remember { mutableStateOf("") }
        var newPasswordInput by remember { mutableStateOf("") }
        var confirmPasswordInput by remember { mutableStateOf("") }
        var showPassword by remember { mutableStateOf(false) }
        var isConfirming by remember { mutableStateOf(false) }
        var dialogError by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { if (!isConfirming) showOwnerCodeResetDialog = false },
            containerColor = PureWhite,
            icon = {
                Icon(
                    imageVector = Icons.Default.LockReset,
                    contentDescription = "Complete Owner Password Reset",
                    tint = RoyalNavy,
                    modifier = Modifier.size(30.dp)
                )
            },
            title = {
                Text(
                    text = "Set Owner Password With Link",
                    fontFamily = PoppinsFontFamily,
                    fontWeight = FontWeight.Bold,
                    color = RoyalNavy
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Paste the reset link from the newest email sent to $PERMANENT_OWNER_EMAIL and choose your new password. The link is verified strictly for $PERMANENT_OWNER_EMAIL and is only consumed when you tap Confirm.",
                        fontFamily = InterFontFamily,
                        fontSize = 12.sp,
                        color = DarkText
                    )
                    OutlinedTextField(
                        value = resetLinkInput,
                        onValueChange = {
                            resetLinkInput = it
                            dialogError = null
                        },
                        label = { Text("Reset Link or oobCode") },
                        singleLine = true,
                        enabled = !isConfirming,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("admin_owner_reset_link_input")
                    )
                    OutlinedTextField(
                        value = newPasswordInput,
                        onValueChange = {
                            newPasswordInput = it
                            dialogError = null
                        },
                        label = { Text("New Password") },
                        supportingText = { Text("Min 8 characters with letters and numbers") },
                        singleLine = true,
                        enabled = !isConfirming,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            IconButton(onClick = { showPassword = !showPassword }) {
                                Icon(
                                    imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (showPassword) "Hide password" else "Show password"
                                )
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("admin_owner_new_password_input")
                    )
                    OutlinedTextField(
                        value = confirmPasswordInput,
                        onValueChange = {
                            confirmPasswordInput = it
                            dialogError = null
                        },
                        label = { Text("Confirm New Password") },
                        singleLine = true,
                        enabled = !isConfirming,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("admin_owner_confirm_password_input")
                    )
                    if (dialogError != null) {
                        Text(
                            text = dialogError.orEmpty(),
                            fontFamily = InterFontFamily,
                            fontWeight = FontWeight.SemiBold,
                            color = RoyalMaroon,
                            fontSize = 12.sp
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isConfirming) return@Button
                        if (resetLinkInput.isBlank()) {
                            dialogError = "Paste the reset link or code from the newest email sent to $PERMANENT_OWNER_EMAIL."
                            return@Button
                        }
                        if (newPasswordInput != confirmPasswordInput) {
                            dialogError = "New password and confirmation do not match."
                            return@Button
                        }
                        isConfirming = true
                        dialogError = null
                        coroutineScope.launch {
                            val result = GoogleAuthManager.confirmOwnerPasswordReset(
                                resetLinkOrCode = resetLinkInput,
                                newPassword = newPasswordInput
                            )
                            result.onSuccess { msg ->
                                actionStatus = msg
                                actionError = null
                                ownerResetCooldownSeconds = 0
                                showOwnerCodeResetDialog = false
                            }.onFailure { err ->
                                ownerResetCooldownSeconds = GoogleAuthManager.ownerPasswordResetCooldownRemainingSeconds()
                                dialogError = err.message ?: "Unable to complete password reset."
                            }
                            isConfirming = false
                        }
                    },
                    enabled = !isConfirming,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = RoyalMaroon,
                        contentColor = PureWhite
                    ),
                    modifier = Modifier.testTag("admin_owner_confirm_reset_button")
                ) {
                    Text(
                        text = if (isConfirming) "Updating..." else "Confirm New Password",
                        fontFamily = PoppinsFontFamily,
                        fontWeight = FontWeight.Medium
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showOwnerCodeResetDialog = false },
                    enabled = !isConfirming
                ) {
                    Text("Cancel", color = RoyalNavy, fontFamily = PoppinsFontFamily)
                }
            }
        )
    }
}

@Composable
private fun ResetMemberPasswordDialog(
    member: FirestoreAcademyMember,
    onDismiss: () -> Unit,
    onPasswordResetSuccess: (String) -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    var newTempPassword by remember(member.uid) { mutableStateOf("") }
    var showPassword by remember(member.uid) { mutableStateOf(false) }
    var isResetting by remember(member.uid) { mutableStateOf(false) }
    var dialogError by remember(member.uid) { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!isResetting) onDismiss() },
        icon = {
            Icon(
                imageVector = Icons.Default.Key,
                contentDescription = "Reset password",
                tint = PrimaryBlue
            )
        },
        title = { Text("Reset Password", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Set a new temporary password for ${member.displayName.ifBlank { member.portalUserId }} (${member.role}). They will be forced to change it on next login.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = newTempPassword,
                    onValueChange = {
                        newTempPassword = it
                        dialogError = null
                    },
                    label = { Text("New Temporary Password") },
                    supportingText = { Text("Min 8 characters with letters and numbers") },
                    singleLine = true,
                    enabled = !isResetting,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = {
                                    newTempPassword = generateTemporaryPassword()
                                    showPassword = true
                                    dialogError = null
                                },
                                enabled = !isResetting
                            ) {
                                Text("Generate", fontSize = 11.sp)
                            }
                            IconButton(onClick = { showPassword = !showPassword }) {
                                Icon(
                                    imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (showPassword) "Hide password" else "Show password"
                                )
                            }
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("reset_member_password_input")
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
                    if (isResetting) return@Button
                    val submitted = newTempPassword
                    if (submitted.isBlank()) {
                        dialogError = "Please enter a temporary password."
                        return@Button
                    }
                    isResetting = true
                    dialogError = null
                    coroutineScope.launch {
                        when (val res = FunctionsClient.resetMemberPassword(member.uid, submitted)) {
                            is FunctionsCallResult.Success -> {
                                newTempPassword = ""
                                onPasswordResetSuccess(submitted)
                            }
                            is FunctionsCallResult.Error -> {
                                dialogError = res.message
                            }
                        }
                        isResetting = false
                    }
                },
                enabled = !isResetting,
                modifier = Modifier.testTag("confirm_reset_member_password_button")
            ) {
                Text(if (isResetting) "Resetting..." else "Reset Password", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isResetting
            ) {
                Text("Cancel")
            }
        }
    )
}
