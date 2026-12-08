package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.firebase.FirestoreAccountInvitation
import com.example.data.firebase.SPARK_INVITE_TYPE_RECOVERY
import com.example.data.firebase.SparkActivationLookupResult
import com.example.data.firebase.SparkActivationOutcome
import com.example.data.firebase.SparkActivationPolicy
import com.example.data.firebase.SparkActivationRepository
import com.example.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private const val ACTIVATION_CALL_TIMEOUT_MS = 20_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SparkActivationScreen(
    initialToken: String?,
    onActivatedContinueToDashboard: () -> Unit,
    onActivatedSignOutToLogin: () -> Unit,
    onCloseToLogin: () -> Unit
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val coroutineScope = rememberCoroutineScope()
    val repo = remember(appContext) { SparkActivationRepository(appContext) }

    var manualInput by remember { mutableStateOf("") }
    var isLookingUp by remember { mutableStateOf(false) }
    var lookupError by remember { mutableStateOf<String?>(null) }
    var loadedInvitation by remember { mutableStateOf<FirestoreAccountInvitation?>(null) }

    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showNewPassword by remember { mutableStateOf(false) }
    var showConfirmPassword by remember { mutableStateOf(false) }
    var isActivating by remember { mutableStateOf(false) }
    var activationError by remember { mutableStateOf<String?>(null) }
    var retryableFailureMessage by remember { mutableStateOf<String?>(null) }
    var activatedOutcome by remember { mutableStateOf<SparkActivationOutcome.Success?>(null) }

    fun performLookup(rawTokenOrUrl: String) {
        if (isLookingUp || isActivating) return
        val extracted = SparkActivationPolicy.extractTokenFromActivationInput(rawTokenOrUrl)
        if (extracted == null) {
            lookupError = "Enter a valid activation link (containing #t=...) or the secret activation code."
            return
        }
        lookupError = null
        activationError = null
        retryableFailureMessage = null
        isLookingUp = true
        coroutineScope.launch {
            try {
                val result = withTimeout(ACTIVATION_CALL_TIMEOUT_MS) {
                    repo.lookupPendingInvitation(extracted)
                }
                when (result) {
                    is SparkActivationLookupResult.Valid -> {
                        loadedInvitation = result.invitation
                        manualInput = ""
                    }
                    is SparkActivationLookupResult.InvalidOrUnavailable -> {
                        loadedInvitation = null
                        lookupError = result.message
                    }
                }
            } catch (_: TimeoutCancellationException) {
                lookupError = "Verification timed out. Check your internet connection and try again."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                lookupError = "This invitation link is invalid, expired, revoked, or has already been used."
            } finally {
                isLookingUp = false
            }
        }
    }

    fun submitActivation() {
        val inv = loadedInvitation ?: return
        if (isActivating) return

        val pwError = SparkActivationPolicy.validateActivationPassword(newPassword, confirmPassword)
        if (pwError != null) {
            activationError = pwError
            return
        }

        activationError = null
        retryableFailureMessage = null
        isActivating = true
        val submittedPassword = newPassword
        val submittedConfirm = confirmPassword

        coroutineScope.launch {
            try {
                val outcome = withTimeout(ACTIVATION_CALL_TIMEOUT_MS) {
                    repo.activateInvitation(inv, submittedPassword, submittedConfirm)
                }
                when (outcome) {
                    is SparkActivationOutcome.Success -> {
                        newPassword = ""
                        confirmPassword = ""
                        retryableFailureMessage = null
                        activatedOutcome = outcome
                    }
                    is SparkActivationOutcome.RetryableFirestoreFailure -> {
                        retryableFailureMessage = outcome.message
                    }
                    is SparkActivationOutcome.Error -> {
                        activationError = outcome.message
                    }
                }
            } catch (_: TimeoutCancellationException) {
                retryableFailureMessage =
                    "Activation timed out before completion. Tap Retry Activation to finish safely without creating a duplicate account."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                activationError = "Unable to complete activation. Please try again."
            } finally {
                isActivating = false
            }
        }
    }

    fun cleanupAndExit() {
        if (isActivating) return
        val inv = loadedInvitation
        val needsCleanup = retryableFailureMessage != null && inv != null && activatedOutcome == null
        if (!needsCleanup) {
            newPassword = ""
            confirmPassword = ""
            onCloseToLogin()
            return
        }
        isActivating = true
        coroutineScope.launch {
            runCatching {
                withTimeout(ACTIVATION_CALL_TIMEOUT_MS) {
                    repo.cancelIncompleteActivation(inv)
                }
            }
            newPassword = ""
            confirmPassword = ""
            retryableFailureMessage = null
            isActivating = false
            onCloseToLogin()
        }
    }

    LaunchedEffect(initialToken) {
        if (!initialToken.isNullOrBlank() &&
            !isActivating &&
            activatedOutcome == null &&
            loadedInvitation?.token != initialToken
        ) {
            performLookup(initialToken)
        }
    }

    BackHandler(enabled = !isActivating) {
        if (activatedOutcome != null) {
            onActivatedSignOutToLogin()
        } else {
            cleanupAndExit()
        }
    }

    Scaffold(
        containerColor = LightGreyBg,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Account Activation",
                        fontFamily = PoppinsFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        color = PureWhite
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            if (activatedOutcome != null) onActivatedSignOutToLogin() else cleanupAndExit()
                        },
                        enabled = !isActivating,
                        modifier = Modifier.testTag("spark_activation_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back to Login",
                            tint = PureWhite
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = RoyalNavy)
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 500.dp)
                    .testTag("spark_activation_card"),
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
                    val success = activatedOutcome
                    val invitation = loadedInvitation

                    when {
                        success != null -> {
                            // Step 3: Activation Succeeded
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFFE8F5E9))
                                    .align(Alignment.CenterHorizontally),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = "Account Activated",
                                    tint = Color(0xFF1B5E20),
                                    modifier = Modifier.size(34.dp)
                                )
                            }

                            Text(
                                text = "Account Activated",
                                style = AcademyTextStyles.SectionHeading,
                                color = RoyalNavy,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )

                            Text(
                                text = "Your personal password is set and your London Academy Connect account is now active.",
                                fontFamily = InterFontFamily,
                                fontSize = 13.sp,
                                color = MutedText,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )

                            Surface(
                                color = LightGreyBg,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, BorderGrey),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "PERMANENT LOGIN USERNAME",
                                        fontFamily = InterFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 10.sp,
                                        color = MutedText
                                    )
                                    Text(
                                        text = success.portalUserId,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 17.sp,
                                        color = RoyalNavy,
                                        modifier = Modifier.testTag("spark_activated_username_text")
                                    )
                                    Text(
                                        text = "${success.displayName} • ${success.role.replace("_", " ")}",
                                        fontFamily = InterFontFamily,
                                        fontSize = 12.sp,
                                        color = MutedText
                                    )
                                }
                            }

                            Button(
                                onClick = onActivatedContinueToDashboard,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .testTag("spark_activation_continue_button"),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = RoyalMaroon,
                                    contentColor = PureWhite
                                )
                            ) {
                                Text(
                                    text = "Continue to Dashboard",
                                    fontFamily = PoppinsFontFamily,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            OutlinedButton(
                                onClick = onActivatedSignOutToLogin,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("spark_activation_go_to_login_button"),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, BorderGrey)
                            ) {
                                Text(
                                    text = "Sign Out & Return to Login",
                                    fontFamily = PoppinsFontFamily,
                                    color = RoyalNavy
                                )
                            }
                        }

                        isLookingUp -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                CircularProgressIndicator(color = RoyalMaroon)
                                Text(
                                    text = "Verifying invitation...",
                                    fontFamily = PoppinsFontFamily,
                                    color = RoyalNavy,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }

                        invitation != null -> {
                            // Step 2: Read-Only Assigned Username + Personal Password Setup
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (invitation.inviteType == SPARK_INVITE_TYPE_RECOVERY) {
                                            "PASSWORD RECOVERY"
                                        } else {
                                            "INVITED MEMBER"
                                        },
                                        fontFamily = InterFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 10.sp,
                                        color = MutedText
                                    )
                                    Text(
                                        text = invitation.displayName,
                                        style = AcademyTextStyles.SectionHeading,
                                        color = RoyalNavy
                                    )
                                }
                                Surface(
                                    color = RoyalNavy.copy(alpha = 0.1f),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text(
                                        text = invitation.role.replace("_", " "),
                                        fontFamily = PoppinsFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp,
                                        color = RoyalNavy,
                                        modifier = Modifier
                                            .padding(horizontal = 10.dp, vertical = 5.dp)
                                            .testTag("spark_activation_role_badge")
                                    )
                                }
                            }

                            // Strictly read-only manually assigned username
                            Surface(
                                color = LightGreyBg,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, BorderGrey),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "ASSIGNED LOGIN USERNAME (PERMANENT • READ-ONLY)",
                                        fontFamily = InterFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 10.sp,
                                        color = MutedText
                                    )
                                    Text(
                                        text = invitation.portalUserId,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 17.sp,
                                        color = RoyalNavy,
                                        modifier = Modifier.testTag("spark_activation_readonly_username")
                                    )
                                    Text(
                                        text = "Expires: ${formatInvitationExpiry(invitation.expiresAtMillis)}",
                                        fontFamily = InterFontFamily,
                                        fontSize = 11.sp,
                                        color = MutedText
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = newPassword,
                                onValueChange = {
                                    newPassword = it
                                    activationError = null
                                },
                                label = { Text("Create Personal Password") },
                                placeholder = { Text("At least 8 characters (letters & numbers)") },
                                leadingIcon = {
                                    Icon(Icons.Default.Lock, contentDescription = null, tint = RoyalNavy)
                                },
                                trailingIcon = {
                                    IconButton(onClick = { showNewPassword = !showNewPassword }) {
                                        Icon(
                                            imageVector = if (showNewPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = if (showNewPassword) "Hide password" else "Show password",
                                            tint = RoyalNavy
                                        )
                                    }
                                },
                                visualTransformation = if (showNewPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                singleLine = true,
                                enabled = !isActivating,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Next
                                ),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("spark_activation_password_input")
                            )

                            OutlinedTextField(
                                value = confirmPassword,
                                onValueChange = {
                                    confirmPassword = it
                                    activationError = null
                                },
                                label = { Text("Confirm Personal Password") },
                                placeholder = { Text("Re-enter your password") },
                                leadingIcon = {
                                    Icon(Icons.Default.Lock, contentDescription = null, tint = RoyalNavy)
                                },
                                trailingIcon = {
                                    IconButton(onClick = { showConfirmPassword = !showConfirmPassword }) {
                                        Icon(
                                            imageVector = if (showConfirmPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = if (showConfirmPassword) "Hide confirm password" else "Show confirm password",
                                            tint = RoyalNavy
                                        )
                                    }
                                },
                                visualTransformation = if (showConfirmPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                singleLine = true,
                                enabled = !isActivating,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Done
                                ),
                                keyboardActions = KeyboardActions(onDone = { submitActivation() }),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("spark_activation_confirm_password_input")
                            )

                            Text(
                                text = "Use 8–128 characters including both letters and numbers, with no spaces.",
                                fontFamily = InterFontFamily,
                                fontSize = 11.sp,
                                color = MutedText
                            )

                            if (activationError != null) {
                                Surface(
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("spark_activation_error_banner")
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
                                            text = activationError.orEmpty(),
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                            }

                            if (retryableFailureMessage != null) {
                                Surface(
                                    color = Color(0xFFFFF3E0),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, Color(0xFFE65100).copy(alpha = 0.35f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("spark_activation_retry_banner")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Text(
                                            text = retryableFailureMessage.orEmpty(),
                                            fontFamily = InterFontFamily,
                                            fontSize = 12.sp,
                                            color = Color(0xFF8C4A00)
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Button(
                                                onClick = { submitActivation() },
                                                enabled = !isActivating,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .heightIn(min = 48.dp)
                                                    .testTag("spark_activation_retry_button"),
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = RoyalMaroon,
                                                    contentColor = PureWhite
                                                ),
                                                shape = RoundedCornerShape(10.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Refresh,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text("Retry", fontSize = 12.sp)
                                            }
                                            OutlinedButton(
                                                onClick = { cleanupAndExit() },
                                                enabled = !isActivating,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .heightIn(min = 48.dp)
                                                    .testTag("spark_activation_cleanup_button"),
                                                shape = RoundedCornerShape(10.dp)
                                            ) {
                                                Text("Cancel & Clean Up", color = RoyalNavy, fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                            }

                            Button(
                                onClick = { submitActivation() },
                                enabled = !isActivating,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(52.dp)
                                    .testTag("spark_activation_submit_button"),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = RoyalMaroon,
                                    contentColor = PureWhite
                                )
                            ) {
                                if (isActivating) {
                                    CircularProgressIndicator(
                                        color = PureWhite,
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text("Activating Account...", fontFamily = PoppinsFontFamily)
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.VerifiedUser,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Activate Account",
                                        fontFamily = PoppinsFontFamily,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }

                        else -> {
                            // Step 1: Manual activation link / token entry fallback
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Link,
                                    contentDescription = null,
                                    tint = RoyalMaroon,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = "Activate With Invitation Link",
                                        style = AcademyTextStyles.SectionHeading,
                                        color = RoyalNavy
                                    )
                                    Text(
                                        text = "Paste the single-use activation link or secret code sent by your administrator.",
                                        fontFamily = InterFontFamily,
                                        fontSize = 12.sp,
                                        color = MutedText
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = manualInput,
                                onValueChange = {
                                    manualInput = it
                                    lookupError = null
                                },
                                label = { Text("Activation Link or Secret Code") },
                                placeholder = { Text("https://.../activate#t=... or code") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Ascii,
                                    imeAction = ImeAction.Done
                                ),
                                keyboardActions = KeyboardActions(onDone = { performLookup(manualInput) }),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("spark_activation_token_input")
                            )

                            if (lookupError != null) {
                                Surface(
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("spark_activation_lookup_error")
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
                                            text = lookupError.orEmpty(),
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                            }

                            Button(
                                onClick = { performLookup(manualInput) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .testTag("spark_activation_verify_button"),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = RoyalNavy,
                                    contentColor = PureWhite
                                )
                            ) {
                                Text(
                                    text = "Verify Invitation",
                                    fontFamily = PoppinsFontFamily,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
