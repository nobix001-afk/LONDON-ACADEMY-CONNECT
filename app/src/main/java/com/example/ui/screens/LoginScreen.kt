package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockReset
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.ContentScale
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
import com.example.data.firebase.PERMANENT_OWNER_EMAIL
import com.example.data.firebase.PERMANENT_OWNER_USERNAME
import com.example.data.firebase.isPermanentOwnerIdentifier
import com.example.data.firebase.normalizeUsername
import com.example.ui.components.AppUpdateDialog
import com.example.ui.theme.*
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
    var showOwnerRecoveryDialog by remember { mutableStateOf(false) }
    var ownerRecoveryCooldownSeconds by remember {
        mutableIntStateOf(GoogleAuthManager.ownerPasswordResetCooldownRemainingSeconds())
    }
    var ownerResetSentOnce by remember {
        mutableStateOf(GoogleAuthManager.hasSentOwnerPasswordReset())
    }
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var updateStatusText by remember { mutableStateOf<String?>(null) }
    var updateStatusIsError by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf<AppUpdateInfo?>(null) }

    val isBusy = isGoogleSigningIn || isBrowserSigningIn || isPasswordSigningIn
    val isLockedOut = lockoutRemainingSeconds > 0

    LaunchedEffect(ownerRecoveryCooldownSeconds, showOwnerRecoveryDialog) {
        val actualRemaining = GoogleAuthManager.ownerPasswordResetCooldownRemainingSeconds()
        if (actualRemaining != ownerRecoveryCooldownSeconds) {
            ownerRecoveryCooldownSeconds = actualRemaining
        }
        if (ownerRecoveryCooldownSeconds > 0) {
            delay(1_000L)
            ownerRecoveryCooldownSeconds = GoogleAuthManager.ownerPasswordResetCooldownRemainingSeconds()
        }
    }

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
        val cleanId = normalizeUsername(portalUserId)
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(LightGreyBg)
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Curved Royal Navy header container wrapping logo + white titles (never overlaps light background)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(RoyalNavy, DeepNavy)
                    )
                )
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val w = size.width
                val h = size.height

                // Top-right Royal Maroon architectural curve
                val topAccent = Path().apply {
                    moveTo(w * 0.62f, 0f)
                    quadraticTo(w * 0.80f, h * 0.34f, w, h * 0.26f)
                    lineTo(w, 0f)
                    close()
                }
                drawPath(path = topAccent, color = RoyalMaroon.copy(alpha = 0.82f))

                // Bottom curved transition into LightGreyBg with Royal Maroon contour
                val maroonContour = Path().apply {
                    moveTo(0f, h - 30.dp.toPx())
                    quadraticTo(w * 0.50f, h + 10.dp.toPx(), w, h - 30.dp.toPx())
                    lineTo(w, h)
                    lineTo(0f, h)
                    close()
                }
                drawPath(path = maroonContour, color = RoyalMaroon)

                val lightCutout = Path().apply {
                    moveTo(0f, h - 22.dp.toPx())
                    quadraticTo(w * 0.50f, h + 16.dp.toPx(), w, h - 22.dp.toPx())
                    lineTo(w, h)
                    lineTo(0f, h)
                    close()
                }
                drawPath(path = lightCutout, color = LightGreyBg)
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 46.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Brand Crest Logo with focus halo ring
                Box(
                    modifier = Modifier.size(152.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        PureWhite.copy(alpha = 0.22f),
                                        PureWhite.copy(alpha = 0.06f),
                                        Color.Transparent
                                    )
                                ),
                                shape = CircleShape
                            )
                    )
                    Surface(
                        modifier = Modifier.size(140.dp),
                        shape = CircleShape,
                        color = PureWhite.copy(alpha = 0.14f),
                        border = BorderStroke(1.5.dp, PureWhite.copy(alpha = 0.28f))
                    ) {}
                    Surface(
                        modifier = Modifier
                            .size(126.dp)
                            .clip(CircleShape),
                        shape = CircleShape,
                        color = PureWhite,
                        border = BorderStroke(3.5.dp, RoyalMaroon),
                        shadowElevation = 12.dp
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_london_academy_logo),
                                contentDescription = "London Academy Connect Logo",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("login_logo_image")
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "London Academy Connect",
                    fontFamily = PoppinsFontFamily,
                    fontSize = 23.sp,
                    fontWeight = FontWeight.Bold,
                    color = PureWhite,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = "Learn • Grow • Excel",
                    fontFamily = PoppinsFontFamily,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 1.sp,
                    color = PureWhite.copy(alpha = 0.92f),
                    textAlign = TextAlign.Center
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Main White Login Card
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 500.dp)
                    .testTag("login_main_card"),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = PureWhite),
                border = BorderStroke(1.dp, BorderGrey),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
            ) {
                Column(
                    modifier = Modifier
                        .padding(22.dp)
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val displayedError = externalErrorMessage ?: localErrorMessage ?: sha1Warning
                    if (displayedError != null) {
                        Surface(
                            color = RoyalMaroonSoft,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, RoyalMaroon.copy(alpha = 0.25f)),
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
                                    tint = RoyalMaroon,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = displayedError,
                                    color = RoyalMaroon,
                                    fontFamily = InterFontFamily,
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
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(NavyTintSurface),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.VerifiedUser,
                                contentDescription = null,
                                tint = RoyalNavy,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Administrator Access",
                                fontFamily = PoppinsFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                color = RoyalNavy
                            )
                            Text(
                                text = "Sign in with your verified Google account.",
                                fontFamily = InterFontFamily,
                                fontSize = 12.sp,
                                color = MutedText
                            )
                        }
                    }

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
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RoyalNavy,
                            contentColor = PureWhite
                        )
                    ) {
                        if (isGoogleSigningIn) {
                            CircularProgressIndicator(
                                color = PureWhite,
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Signing in...",
                                fontFamily = PoppinsFontFamily,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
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
                                fontFamily = PoppinsFontFamily,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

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
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, BorderGrey),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = RoyalNavy)
                    ) {
                        if (isBrowserSigningIn) {
                            CircularProgressIndicator(
                                color = RoyalNavy,
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Opening Browser Sign-In...",
                                fontFamily = PoppinsFontFamily,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Language,
                                contentDescription = null,
                                tint = RoyalNavy,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Sign in with Google (Browser)",
                                fontFamily = PoppinsFontFamily,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(22.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        HorizontalDivider(modifier = Modifier.weight(1f), color = BorderGrey)
                        Text(
                            text = "  OR  ",
                            fontFamily = PoppinsFontFamily,
                            fontSize = 11.sp,
                            color = MutedText,
                            fontWeight = FontWeight.SemiBold
                        )
                        HorizontalDivider(modifier = Modifier.weight(1f), color = BorderGrey)
                    }

                    Spacer(modifier = Modifier.height(20.dp))

                    // Section 2: Login with ID and Password (Sub-Admin, Teacher, Staff, Student)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(RoyalMaroonSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Badge,
                                contentDescription = null,
                                tint = RoyalMaroon,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Login with ID and Password",
                                fontFamily = PoppinsFontFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                color = RoyalNavy
                            )
                            Text(
                                text = "Owner, Sub-Admin, Teacher, Staff & Student Portal",
                                fontFamily = InterFontFamily,
                                fontSize = 12.sp,
                                color = MutedText
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    OutlinedTextField(
                        value = portalUserId,
                        onValueChange = {
                            portalUserId = it
                            if (localErrorMessage != null) localErrorMessage = null
                            if (externalErrorMessage != null) onClearExternalError()
                        },
                        label = { Text("Username / User ID", fontFamily = InterFontFamily) },
                        placeholder = { Text("e.g. ownerla000, trainer1 or student101", fontFamily = InterFontFamily) },
                        singleLine = true,
                        enabled = !isBusy,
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
                        label = { Text("Password", fontFamily = InterFontFamily) },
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
                                    contentDescription = if (passwordVisible) "Hide password" else "Show password",
                                    tint = RoyalNavy
                                )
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
                            cursorColor = RoyalNavy
                        ),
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
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RoyalMaroon,
                            contentColor = PureWhite
                        )
                    ) {
                        if (isPasswordSigningIn) {
                            CircularProgressIndicator(
                                color = PureWhite,
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Signing in...",
                                fontFamily = PoppinsFontFamily,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                        } else if (isLockedOut) {
                            Text(
                                text = "Try again in ${lockoutRemainingSeconds}s",
                                fontFamily = PoppinsFontFamily,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                        } else {
                            Text(
                                text = "Login with ID and Password",
                                fontFamily = PoppinsFontFamily,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = "Ask your Admin or Sub-Admin to reset your password.",
                        fontFamily = InterFontFamily,
                        fontSize = 12.sp,
                        color = MutedText,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("forgot_password_admin_notice")
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    TextButton(
                        onClick = { showOwnerRecoveryDialog = true },
                        enabled = !isBusy,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("owner_password_recovery_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.LockReset,
                            contentDescription = null,
                            tint = RoyalNavy,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Owner Password Setup / Recovery ($PERMANENT_OWNER_USERNAME)",
                            fontFamily = PoppinsFontFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 12.sp,
                            color = RoyalNavy,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            TextButton(
                onClick = { showPrivacyPolicy = true },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("login_privacy_policy_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Policy,
                    contentDescription = null,
                    tint = RoyalNavy,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Privacy Policy & Data Protection",
                    fontFamily = PoppinsFontFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = 12.sp,
                    color = RoyalNavy
                )
            }

            if (BuildConfig.APK_UPDATE_URL.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedButton(
                    onClick = {
                        if (isCheckingUpdate) return@OutlinedButton
                        isCheckingUpdate = true
                        updateStatusText = null
                        updateStatusIsError = false
                        coroutineScope.launch {
                            when (val res = AppUpdateChecker.checkForUpdate()) {
                                is AppUpdateCheckResult.UpdateAvailable -> {
                                    updateStatusIsError = false
                                    availableUpdate = res.info
                                }
                                is AppUpdateCheckResult.UpToDate -> {
                                    updateStatusIsError = false
                                    updateStatusText = "You are on the latest version (v${res.currentVersionName})."
                                }
                                is AppUpdateCheckResult.Error -> {
                                    updateStatusIsError = true
                                    updateStatusText = res.message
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
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = RoyalNavy),
                    border = BorderStroke(1.dp, BorderGrey)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, tint = RoyalNavy, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isCheckingUpdate) "Checking for Updates..." else "Check for App Update",
                        fontFamily = PoppinsFontFamily,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                if (updateStatusText != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = updateStatusText.orEmpty(),
                        fontFamily = InterFontFamily,
                        fontSize = 11.sp,
                        color = if (updateStatusIsError) RoyalMaroon else SuccessGreen,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("login_update_status_text")
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Version ${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                    fontFamily = InterFontFamily,
                    fontSize = 11.sp,
                    color = MutedText,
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
                        fontFamily = InterFontFamily,
                        fontSize = 10.sp,
                        color = MutedText,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }

    if (showOwnerRecoveryDialog) {
        OwnerPasswordRecoveryDialog(
            initialIdentifier = if (isPermanentOwnerIdentifier(portalUserId)) {
                normalizeUsername(portalUserId)
            } else {
                ""
            },
            cooldownSeconds = ownerRecoveryCooldownSeconds,
            hasSentResetBefore = ownerResetSentOnce,
            onResetSent = {
                ownerResetSentOnce = true
                ownerRecoveryCooldownSeconds = GoogleAuthManager.ownerPasswordResetCooldownRemainingSeconds()
            },
            onCooldownCleared = {
                ownerRecoveryCooldownSeconds = GoogleAuthManager.ownerPasswordResetCooldownRemainingSeconds()
            },
            onPasswordChanged = {
                portalUserId = PERMANENT_OWNER_USERNAME
                portalPassword = ""
                localErrorMessage = null
                ownerRecoveryCooldownSeconds = 0
            },
            onDismiss = { showOwnerRecoveryDialog = false }
        )
    }

    if (showPrivacyPolicy) {
        PrivacyPolicyDialog(onDismiss = { showPrivacyPolicy = false })
    }

    availableUpdate?.let { updateInfo ->
        AppUpdateDialog(
            updateInfo = updateInfo,
            onUpdateNow = {
                val opened = AppUpdateChecker.openUpdateLink(context, updateInfo.downloadUrl)
                if (!opened) {
                    updateStatusIsError = true
                    updateStatusText = "Unable to start APK download. Please check your browser and try again."
                }
                availableUpdate = null
            },
            onDismiss = { availableUpdate = null }
        )
    }
}

@Composable
private fun OwnerPasswordRecoveryDialog(
    initialIdentifier: String,
    cooldownSeconds: Int,
    hasSentResetBefore: Boolean,
    onResetSent: () -> Unit,
    onCooldownCleared: () -> Unit,
    onPasswordChanged: () -> Unit,
    onDismiss: () -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    var identifierInput by remember { mutableStateOf(initialIdentifier) }
    var isSending by remember { mutableStateOf(false) }
    var isConfirmingReset by remember { mutableStateOf(false) }
    var showCodeResetSection by remember { mutableStateOf(false) }
    var resetLinkInput by remember { mutableStateOf("") }
    var newPasswordInput by remember { mutableStateOf("") }
    var confirmPasswordInput by remember { mutableStateOf("") }
    var showNewPassword by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var successMessage by remember { mutableStateOf<String?>(null) }

    val isDialogBusy = isSending || isConfirmingReset

    fun triggerResetRequest(allowBypassCooldown: Boolean) {
        if (isDialogBusy) return
        if (!allowBypassCooldown && cooldownSeconds > 0) return
        val normalized = normalizeUsername(identifierInput)
        if (!isPermanentOwnerIdentifier(normalized)) {
            errorMessage = "Enter $PERMANENT_OWNER_USERNAME or $PERMANENT_OWNER_EMAIL. Other accounts must contact an Admin."
            return
        }
        errorMessage = null
        successMessage = null
        isSending = true
        coroutineScope.launch {
            val result = GoogleAuthManager.sendOwnerPasswordResetEmail(
                enteredIdentifier = normalized,
                allowBypassCooldown = allowBypassCooldown
            )
            result.onSuccess { msg ->
                successMessage = msg
                resetLinkInput = ""
                onResetSent()
            }.onFailure { err ->
                errorMessage = err.message ?: "Unable to send password reset email."
                onCooldownCleared()
            }
            isSending = false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isDialogBusy) onDismiss() },
        containerColor = PureWhite,
        icon = {
            Icon(
                imageVector = Icons.Default.LockReset,
                contentDescription = "Owner Password Recovery",
                tint = RoyalNavy,
                modifier = Modifier.size(30.dp)
            )
        },
        title = {
            Text(
                text = "Owner Password Setup / Reset",
                fontFamily = PoppinsFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                color = RoyalNavy
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Enter the permanent Owner username ($PERMANENT_OWNER_USERNAME, case-insensitive) or registered email to send a fresh Firebase Authentication reset link to $PERMANENT_OWNER_EMAIL.",
                    fontFamily = InterFontFamily,
                    fontSize = 13.sp,
                    color = DarkText
                )

                Surface(
                    color = LightGreyBg,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, BorderGrey),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "• Reset links are single-use and expire after about 1 hour.\n" +
                            "• Requesting a new link immediately invalidates all earlier reset emails. In Gmail, expand the thread and open ONLY the newest email at the bottom.\n" +
                            "• If the browser shows 'expired or already used', tap 'Link Expired? Request Fresh Link' below or paste the newest link into the in-app section.",
                        fontFamily = InterFontFamily,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = DarkText,
                        modifier = Modifier.padding(10.dp)
                    )
                }

                OutlinedTextField(
                    value = identifierInput,
                    onValueChange = {
                        identifierInput = it
                        errorMessage = null
                    },
                    label = { Text("Owner Username or Email", fontFamily = InterFontFamily) },
                    placeholder = { Text(PERMANENT_OWNER_USERNAME, fontFamily = InterFontFamily) },
                    singleLine = true,
                    enabled = !isDialogBusy,
                    shape = RoundedCornerShape(12.dp),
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
                        .testTag("owner_recovery_identifier_input")
                )

                if (hasSentResetBefore && cooldownSeconds > 0) {
                    OutlinedButton(
                        onClick = { triggerResetRequest(allowBypassCooldown = true) },
                        enabled = !isDialogBusy,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, RoyalMaroon),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = RoyalMaroon),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("owner_recovery_expired_request_fresh_button")
                    ) {
                        Text(
                            text = "Link Expired or Already Used? Request Fresh Link",
                            fontFamily = PoppinsFontFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                HorizontalDivider(color = BorderGrey)

                TextButton(
                    onClick = {
                        showCodeResetSection = !showCodeResetSection
                        errorMessage = null
                    },
                    enabled = !isDialogBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("owner_recovery_toggle_code_section_button")
                ) {
                    Text(
                        text = if (showCodeResetSection) {
                            "Hide In-App Reset Link / Code Form"
                        } else {
                            "Have the Newest Reset Link? Set Password In App"
                        },
                        fontFamily = PoppinsFontFamily,
                        fontWeight = FontWeight.Medium,
                        fontSize = 12.sp,
                        color = RoyalNavy,
                        textAlign = TextAlign.Center
                    )
                }

                if (showCodeResetSection) {
                    Surface(
                        color = LightGreyBg,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, BorderGrey),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Copy the reset link from the newest email in $PERMANENT_OWNER_EMAIL and paste it below. The code is never used until you tap Confirm New Password.",
                                fontFamily = InterFontFamily,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                color = DarkText
                            )

                            OutlinedTextField(
                                value = resetLinkInput,
                                onValueChange = {
                                    resetLinkInput = it
                                    errorMessage = null
                                },
                                label = { Text("Reset Link or oobCode", fontFamily = InterFontFamily) },
                                placeholder = { Text("Paste full reset link from email", fontFamily = InterFontFamily) },
                                singleLine = true,
                                enabled = !isDialogBusy,
                                shape = RoundedCornerShape(12.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = DarkText,
                                    unfocusedTextColor = DarkText,
                                    focusedBorderColor = RoyalNavy,
                                    unfocusedBorderColor = MutedText.copy(alpha = 0.45f),
                                    focusedLabelColor = RoyalNavy,
                                    unfocusedLabelColor = DarkText,
                                    cursorColor = RoyalNavy
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("owner_recovery_reset_link_input")
                            )

                            OutlinedTextField(
                                value = newPasswordInput,
                                onValueChange = {
                                    newPasswordInput = it
                                    errorMessage = null
                                },
                                label = { Text("New Password (8+ chars, letters & numbers)", fontFamily = InterFontFamily) },
                                singleLine = true,
                                enabled = !isDialogBusy,
                                visualTransformation = if (showNewPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Next
                                ),
                                trailingIcon = {
                                    IconButton(onClick = { showNewPassword = !showNewPassword }) {
                                        Icon(
                                            imageVector = if (showNewPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = if (showNewPassword) "Hide password" else "Show password",
                                            tint = RoyalNavy
                                        )
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = DarkText,
                                    unfocusedTextColor = DarkText,
                                    focusedBorderColor = RoyalNavy,
                                    unfocusedBorderColor = MutedText.copy(alpha = 0.45f),
                                    focusedLabelColor = RoyalNavy,
                                    unfocusedLabelColor = DarkText,
                                    cursorColor = RoyalNavy
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("owner_recovery_new_password_input")
                            )

                            OutlinedTextField(
                                value = confirmPasswordInput,
                                onValueChange = {
                                    confirmPasswordInput = it
                                    errorMessage = null
                                },
                                label = { Text("Confirm New Password", fontFamily = InterFontFamily) },
                                singleLine = true,
                                enabled = !isDialogBusy,
                                visualTransformation = if (showNewPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Done
                                ),
                                shape = RoundedCornerShape(12.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = DarkText,
                                    unfocusedTextColor = DarkText,
                                    focusedBorderColor = RoyalNavy,
                                    unfocusedBorderColor = MutedText.copy(alpha = 0.45f),
                                    focusedLabelColor = RoyalNavy,
                                    unfocusedLabelColor = DarkText,
                                    cursorColor = RoyalNavy
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("owner_recovery_confirm_password_input")
                            )

                            Button(
                                onClick = {
                                    if (isDialogBusy) return@Button
                                    if (resetLinkInput.isBlank()) {
                                        errorMessage = "Paste the reset link or code from the newest email sent to $PERMANENT_OWNER_EMAIL."
                                        return@Button
                                    }
                                    if (newPasswordInput != confirmPasswordInput) {
                                        errorMessage = "New password and confirmation do not match."
                                        return@Button
                                    }
                                    errorMessage = null
                                    successMessage = null
                                    isConfirmingReset = true
                                    coroutineScope.launch {
                                        val result = GoogleAuthManager.confirmOwnerPasswordReset(
                                            resetLinkOrCode = resetLinkInput,
                                            newPassword = newPasswordInput
                                        )
                                        result.onSuccess { msg ->
                                            successMessage = msg
                                            resetLinkInput = ""
                                            newPasswordInput = ""
                                            confirmPasswordInput = ""
                                            showCodeResetSection = false
                                            onPasswordChanged()
                                        }.onFailure { err ->
                                            errorMessage = err.message ?: "Unable to complete password reset."
                                            onCooldownCleared()
                                        }
                                        isConfirmingReset = false
                                    }
                                },
                                enabled = !isDialogBusy,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = RoyalNavy,
                                    contentColor = PureWhite
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("owner_recovery_confirm_new_password_button")
                            ) {
                                if (isConfirmingReset) {
                                    CircularProgressIndicator(
                                        color = PureWhite,
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Updating Password...", fontFamily = PoppinsFontFamily, fontWeight = FontWeight.Medium)
                                } else {
                                    Text("Confirm New Password", fontFamily = PoppinsFontFamily, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                    }
                }

                if (errorMessage != null) {
                    Surface(
                        color = RoyalMaroonSoft,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, RoyalMaroon.copy(alpha = 0.25f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("owner_recovery_error_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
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
                                fontFamily = InterFontFamily,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = RoyalMaroon
                            )
                        }
                    }
                }

                if (successMessage != null) {
                    Surface(
                        color = SuccessGreenTint,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, SuccessGreen.copy(alpha = 0.3f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("owner_recovery_success_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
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
                                text = successMessage.orEmpty(),
                                fontFamily = InterFontFamily,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = DarkText
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { triggerResetRequest(allowBypassCooldown = false) },
                enabled = !isDialogBusy && cooldownSeconds == 0,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RoyalMaroon,
                    contentColor = PureWhite
                ),
                modifier = Modifier.testTag("owner_recovery_send_button")
            ) {
                if (isSending) {
                    CircularProgressIndicator(
                        color = PureWhite,
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Sending...", fontFamily = PoppinsFontFamily, fontWeight = FontWeight.Medium)
                } else if (cooldownSeconds > 0) {
                    Text(
                        text = "Wait ${cooldownSeconds}s",
                        fontFamily = PoppinsFontFamily,
                        fontWeight = FontWeight.Medium
                    )
                } else {
                    Text(
                        text = if (hasSentResetBefore) "Request New Reset Link" else "Send Reset Link",
                        fontFamily = PoppinsFontFamily,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isDialogBusy,
                modifier = Modifier.testTag("owner_recovery_close_button")
            ) {
                Text(
                    text = "Close",
                    fontFamily = PoppinsFontFamily,
                    fontWeight = FontWeight.Medium,
                    color = RoyalNavy
                )
            }
        }
    )
}
