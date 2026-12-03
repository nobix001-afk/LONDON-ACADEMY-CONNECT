package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Policy
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.BuildConfig
import com.example.R
import com.example.data.AppUpdateCheckResult
import com.example.data.AppUpdateChecker
import com.example.data.AppUpdateInfo
import com.example.data.firebase.GoogleAuthManager
import com.example.data.firebase.GoogleSignInResult
import com.example.ui.components.AppUpdateDialog
import com.example.ui.theme.Navy900
import com.example.ui.theme.PrimaryBlue
import com.example.ui.theme.RoyalDarkRed
import com.example.ui.theme.RoyalDarkRedDeep
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private const val TAG_LOGIN = "LoginScreen"
private const val MAX_FAILED_LOGIN_ATTEMPTS = 5
private const val LOGIN_LOCKOUT_DURATION_MS = 60_000L
private const val LOGIN_CALL_TIMEOUT_MS = 15_000L

private object LoginLockoutTracker {
    private const val PREFS_NAME = "la_portal_login_lockout"
    private const val KEY_FAILED_ATTEMPTS = "failed_attempts"
    private const val KEY_LOCKOUT_UNTIL_MS = "lockout_until_ms"

    private fun prefs(context: Context) = runCatching {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }.getOrNull()

    fun remainingLockoutSeconds(context: Context): Int {
        val untilMs = prefs(context)?.getLong(KEY_LOCKOUT_UNTIL_MS, 0L) ?: 0L
        val remainingMs = untilMs - System.currentTimeMillis()
        if (remainingMs <= 0L) {
            if (untilMs > 0L) {
                prefs(context)?.edit()?.putLong(KEY_LOCKOUT_UNTIL_MS, 0L)?.putInt(KEY_FAILED_ATTEMPTS, 0)?.apply()
            }
            return 0
        }
        return ((remainingMs + 999L) / 1000L).toInt().coerceAtLeast(1)
    }

    fun recordFailedAttempt(context: Context): Pair<Int, Int> {
        val p = prefs(context) ?: return 1 to 0
        val current = p.getInt(KEY_FAILED_ATTEMPTS, 0) + 1
        return if (current >= MAX_FAILED_LOGIN_ATTEMPTS) {
            val untilMs = System.currentTimeMillis() + LOGIN_LOCKOUT_DURATION_MS
            p.edit().putInt(KEY_FAILED_ATTEMPTS, 0).putLong(KEY_LOCKOUT_UNTIL_MS, untilMs).apply()
            MAX_FAILED_LOGIN_ATTEMPTS to (LOGIN_LOCKOUT_DURATION_MS / 1000L).toInt()
        } else {
            p.edit().putInt(KEY_FAILED_ATTEMPTS, current).apply()
            current to 0
        }
    }

    fun reset(context: Context) {
        prefs(context)?.edit()?.putInt(KEY_FAILED_ATTEMPTS, 0)?.putLong(KEY_LOCKOUT_UNTIL_MS, 0L)?.apply()
    }
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

@Composable
fun LoginScreen(
    externalErrorMessage: String? = null,
    onClearExternalError: () -> Unit = {},
    onSignedIn: () -> Unit = {}
) {
    val context = LocalContext.current
    val activityContext = remember(context) { context.findHostActivity() ?: context }
    val coroutineScope = rememberCoroutineScope()

    val sha1Warning = remember(context) { GoogleAuthManager.getSigningSha1MismatchWarning(context) }
    val installedSha1 = remember(context) { GoogleAuthManager.getInstalledSigningSha1(context) }
    var sha1Copied by remember { mutableStateOf(false) }

    var portalUserId by remember { mutableStateOf("") }
    var portalPassword by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }

    var isGoogleSigningIn by remember { mutableStateOf(false) }
    var isBrowserSigningIn by remember { mutableStateOf(false) }
    var isPasswordSigningIn by remember { mutableStateOf(false) }
    var localErrorMessage by remember { mutableStateOf<String?>(null) }
    var lockoutRemainingSeconds by remember {
        mutableIntStateOf(LoginLockoutTracker.remainingLockoutSeconds(context))
    }

    var showPrivacyPolicy by remember { mutableStateOf(false) }
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var updateStatusText by remember { mutableStateOf<String?>(null) }
    var availableUpdate by remember { mutableStateOf<AppUpdateInfo?>(null) }

    val isBusy = isGoogleSigningIn || isBrowserSigningIn || isPasswordSigningIn
    val isLockedOut = lockoutRemainingSeconds > 0

    LaunchedEffect(lockoutRemainingSeconds) {
        if (lockoutRemainingSeconds > 0) {
            delay(1_000L)
            lockoutRemainingSeconds = LoginLockoutTracker.remainingLockoutSeconds(context)
        }
    }

    LaunchedEffect(Unit) {
        try {
            val pendingResult = withTimeout(LOGIN_CALL_TIMEOUT_MS) {
                GoogleAuthManager.checkPendingBrowserSignIn()
            }
            when (pendingResult) {
                is GoogleSignInResult.Success -> onSignedIn()
                is GoogleSignInResult.Error -> localErrorMessage = pendingResult.message
                is GoogleSignInResult.Cancelled,
                GoogleSignInResult.NoSavedCredential -> Unit
            }
        } catch (_: TimeoutCancellationException) {
            Log.w(TAG_LOGIN, "Checking pending browser sign-in timed out")
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG_LOGIN, "Unexpected error checking pending browser sign-in", t)
        }
    }

    fun submitIdPasswordLogin() {
        if (isBusy) return
        val remaining = LoginLockoutTracker.remainingLockoutSeconds(context)
        if (remaining > 0) {
            lockoutRemainingSeconds = remaining
            localErrorMessage = "Too many failed attempts. Try again in ${remaining}s."
            return
        }
        val cleanId = portalUserId.trim()
        if (cleanId.isEmpty() || portalPassword.isEmpty()) {
            localErrorMessage = "Please enter your User ID and Password."
            return
        }
        onClearExternalError()
        localErrorMessage = null
        isPasswordSigningIn = true
        coroutineScope.launch {
            try {
                val result = withTimeout(LOGIN_CALL_TIMEOUT_MS) {
                    GoogleAuthManager.signInWithPortalIdAndPassword(cleanId, portalPassword)
                }
                when (result) {
                    is GoogleSignInResult.Success -> {
                        LoginLockoutTracker.reset(context)
                        lockoutRemainingSeconds = 0
                        portalPassword = ""
                        onSignedIn()
                    }
                    is GoogleSignInResult.Error -> {
                        if (result.isCredentialFailure) {
                            val (_, lockedSec) = LoginLockoutTracker.recordFailedAttempt(context)
                            if (lockedSec > 0) {
                                lockoutRemainingSeconds = lockedSec
                                localErrorMessage = "Wrong ID or password. Login disabled for ${lockedSec}s."
                            } else {
                                localErrorMessage = result.message
                            }
                        } else {
                            localErrorMessage = result.message
                        }
                    }
                    is GoogleSignInResult.Cancelled -> localErrorMessage = result.detail ?: "Sign-in cancelled."
                    GoogleSignInResult.NoSavedCredential -> Unit
                }
            } catch (_: TimeoutCancellationException) {
                localErrorMessage = "Sign-in timed out after 15 seconds. Please check your internet connection and try again."
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG_LOGIN, "Unexpected error during ID/Password login", t)
                localErrorMessage = "Unable to sign in. Please try again."
            } finally {
                isPasswordSigningIn = false
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Navy900,
                        PrimaryBlue,
                        RoyalDarkRed,
                        RoyalDarkRedDeep
                    )
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Surface(
                modifier = Modifier
                    .size(104.dp)
                    .clip(CircleShape),
                color = Color.White,
                shadowElevation = 10.dp
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_london_academy_logo),
                        contentDescription = "London Academy Connect Logo",
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("login_logo_image")
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "London Academy Connect",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                textAlign = TextAlign.Center
            )

            Text(
                text = "Verified Portal Access",
                fontSize = 13.sp,
                color = Color.White.copy(alpha = 0.85f),
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(24.dp))

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 500.dp)
                    .testTag("login_main_card"),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
            ) {
                Column(
                    modifier = Modifier
                        .padding(24.dp)
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val displayedError = externalErrorMessage ?: localErrorMessage ?: sha1Warning
                    if (displayedError != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("login_error_banner")
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ErrorOutline,
                                    contentDescription = "Error",
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = displayedError,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                    }

                    // Section 1: Admin Google Sign-In
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.VerifiedUser,
                            contentDescription = null,
                            tint = PrimaryBlue,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Administrator Access",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = "Authorized administrators sign in with their verified Google account.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    Button(
                        onClick = {
                            if (isBusy) return@Button
                            onClearExternalError()
                            localErrorMessage = null
                            isGoogleSigningIn = true
                            coroutineScope.launch {
                                try {
                                    when (val result = GoogleAuthManager.signInInteractive(activityContext)) {
                                        is GoogleSignInResult.Success -> onSignedIn()
                                        is GoogleSignInResult.Error -> localErrorMessage = result.message
                                        is GoogleSignInResult.Cancelled -> {
                                            val suffix = result.detail?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                                            localErrorMessage = "Google Sign-In did not complete$suffix. Try 'Sign in with Google (Browser)' below."
                                        }
                                        GoogleSignInResult.NoSavedCredential -> Unit
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (t: Throwable) {
                                    Log.e(TAG_LOGIN, "Unexpected error during Google Sign-In", t)
                                    localErrorMessage = "Google Sign-In failed: ${t.localizedMessage ?: "Please try again."}"
                                } finally {
                                    isGoogleSigningIn = false
                                }
                            }
                        },
                        enabled = !isBusy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("google_admin_signin_button"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue)
                    ) {
                        if (isGoogleSigningIn) {
                            CircularProgressIndicator(
                                color = Color.White,
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Signing in...",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Sign in with Google (Admin)",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedButton(
                        onClick = {
                            if (isBusy) return@OutlinedButton
                            onClearExternalError()
                            localErrorMessage = null
                            isBrowserSigningIn = true
                            coroutineScope.launch {
                                try {
                                    when (val result = GoogleAuthManager.signInWithGoogleBrowser(activityContext)) {
                                        is GoogleSignInResult.Success -> onSignedIn()
                                        is GoogleSignInResult.Error -> localErrorMessage = result.message
                                        is GoogleSignInResult.Cancelled -> {
                                            localErrorMessage = result.detail ?: "Browser Google Sign-In was closed."
                                        }
                                        GoogleSignInResult.NoSavedCredential -> Unit
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (t: Throwable) {
                                    Log.e(TAG_LOGIN, "Unexpected error during Browser Google Sign-In", t)
                                    localErrorMessage = "Google Browser Sign-In failed: ${t.localizedMessage ?: "Please try again."}"
                                } finally {
                                    isBrowserSigningIn = false
                                }
                            }
                        },
                        enabled = !isBusy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("google_browser_signin_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        if (isBrowserSigningIn) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Opening Browser Sign-In...",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Language,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Sign in with Google (Browser)",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        HorizontalDivider(modifier = Modifier.weight(1f))
                        Text(
                            text = "  OR  ",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.SemiBold
                        )
                        HorizontalDivider(modifier = Modifier.weight(1f))
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    // Section 2: Login with ID and Password (Sub-Admin, Teacher, Staff, Student)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Badge,
                            contentDescription = null,
                            tint = RoyalDarkRed,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Login with ID and Password",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = "For Sub-Admin, Teacher, Staff, and Student portal accounts.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    OutlinedTextField(
                        value = portalUserId,
                        onValueChange = {
                            portalUserId = it
                            if (localErrorMessage != null) localErrorMessage = null
                            if (externalErrorMessage != null) onClearExternalError()
                        },
                        label = { Text("User ID") },
                        placeholder = { Text("e.g. trainer1 or student101") },
                        singleLine = true,
                        enabled = !isBusy,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Ascii,
                            imeAction = ImeAction.Next
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("portal_user_id_input")
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = portalPassword,
                        onValueChange = {
                            portalPassword = it
                            if (localErrorMessage != null) localErrorMessage = null
                            if (externalErrorMessage != null) onClearExternalError()
                        },
                        label = { Text("Password") },
                        singleLine = true,
                        enabled = !isBusy,
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = { submitIdPasswordLogin() }
                        ),
                        trailingIcon = {
                            IconButton(
                                onClick = { passwordVisible = !passwordVisible },
                                modifier = Modifier.testTag("portal_password_visibility_toggle")
                            ) {
                                Icon(
                                    imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (passwordVisible) "Hide password" else "Show password"
                                )
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("portal_password_input")
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    Button(
                        onClick = { submitIdPasswordLogin() },
                        enabled = !isBusy && !isLockedOut,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("id_password_login_button"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = RoyalDarkRed)
                    ) {
                        if (isPasswordSigningIn) {
                            CircularProgressIndicator(
                                color = Color.White,
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Signing in...",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                        } else if (isLockedOut) {
                            Text(
                                text = "Try again in ${lockoutRemainingSeconds}s",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                        } else {
                            Text(
                                text = "Login with ID and Password",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = "Ask your Admin or Sub-Admin to reset your password.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("forgot_password_admin_notice")
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            TextButton(
                onClick = { showPrivacyPolicy = true },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("login_privacy_policy_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Policy,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.9f),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Privacy Policy & Data Protection",
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.9f)
                )
            }

            if (BuildConfig.APK_UPDATE_URL.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedButton(
                    onClick = {
                        if (isCheckingUpdate) return@OutlinedButton
                        isCheckingUpdate = true
                        updateStatusText = null
                        coroutineScope.launch {
                            when (val res = AppUpdateChecker.checkForUpdate()) {
                                is AppUpdateCheckResult.UpdateAvailable -> {
                                    availableUpdate = res.info
                                }
                                is AppUpdateCheckResult.UpToDate -> {
                                    updateStatusText = "You are on the latest version (v${res.currentVersionName})."
                                }
                                is AppUpdateCheckResult.Error -> {
                                    AppUpdateChecker.openUpdateLink(context)
                                }
                            }
                            isCheckingUpdate = false
                        }
                    },
                    enabled = !isCheckingUpdate,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("login_check_update_button"),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.6f))
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isCheckingUpdate) "Checking for Updates..." else "Check for App Update",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (updateStatusText != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = updateStatusText.orEmpty(),
                        fontSize = 11.sp,
                        color = Color(0xFFB9F6CA),
                        textAlign = TextAlign.Center
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Version ${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                    fontSize = 11.sp,
                    color = Color.White.copy(alpha = 0.75f),
                    textAlign = TextAlign.Center
                )
            }

            if (!installedSha1.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                TextButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("APK SHA-1", installedSha1))
                        sha1Copied = true
                    },
                    modifier = Modifier.testTag("copy_apk_sha1_button")
                ) {
                    Text(
                        text = if (sha1Copied) "Copied APK SHA-1 to clipboard" else "APK SHA-1: $installedSha1 (Tap to copy)",
                        fontSize = 10.sp,
                        color = Color.White.copy(alpha = 0.75f),
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }

    if (showPrivacyPolicy) {
        PrivacyPolicyDialog(onDismiss = { showPrivacyPolicy = false })
    }

    availableUpdate?.let { updateInfo ->
        AppUpdateDialog(
            updateInfo = updateInfo,
            onUpdateNow = {
                AppUpdateChecker.openUpdateLink(context, updateInfo.downloadUrl)
                availableUpdate = null
            },
            onDismiss = { availableUpdate = null }
        )
    }
}
