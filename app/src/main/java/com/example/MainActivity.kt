package com.example

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.AppDatabase
import com.example.data.AppMediaStorage
import com.example.data.AppUpdateCheckResult
import com.example.data.AppUpdateChecker
import com.example.data.AppUpdateInfo
import com.example.data.LoginSessionPreferences
import com.example.data.firebase.FirestoreAcademyMember
import com.example.data.firebase.FirestoreAcademyRepository
import com.example.data.firebase.FunctionsCallResult
import com.example.data.firebase.FunctionsClient
import com.example.data.firebase.GoogleAuthManager
import com.example.data.firebase.MemberVerificationOutcome
import com.example.data.firebase.SessionCleanupService
import com.example.data.firebase.authStateFlow
import java.util.concurrent.atomic.AtomicInteger
import com.example.data.repository.EduRepository
import kotlinx.coroutines.tasks.await
import com.example.ui.components.AppUpdateDialog
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import com.example.ui.screens.AdminDashboardScreen
import com.example.ui.screens.EmployeeDashboardScreen
import com.example.ui.screens.ForceChangePasswordScreen
import com.example.ui.screens.LoginScreen
import com.example.ui.screens.SplashScreen
import com.example.ui.screens.StudentDashboardScreen
import com.example.ui.screens.SubAdminDashboardScreen
import com.example.ui.theme.BorderGrey
import com.example.ui.theme.DarkText
import com.example.ui.theme.InterFontFamily
import com.example.ui.theme.LightGreyBg
import com.example.ui.theme.MutedText
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.PoppinsFontFamily
import com.example.ui.theme.PureWhite
import com.example.ui.theme.RoyalMaroon
import com.example.ui.theme.RoyalMaroonSoft
import com.example.ui.theme.RoyalNavy
import com.example.ui.viewmodel.AppDestination
import com.example.ui.viewmodel.EduViewModel
import com.google.android.gms.location.LocationServices
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private const val TAG_ACCESS_VERIFY = "MemberAccessVerify"
private const val ACCESS_VERIFICATION_TIMEOUT_MS = 15_000L

private sealed interface MemberGateState {
    data object Loading : MemberGateState
    data class Error(val title: String, val reason: String) : MemberGateState
    data class RequirePasswordChange(val member: FirestoreAcademyMember) : MemberGateState
    data class Authorized(val member: FirestoreAcademyMember) : MemberGateState
}

private fun createAcademyFirestore(appContext: Context): FirebaseFirestore {
    val databaseId = runCatching {
        appContext.getString(R.string.firestore_database_id).trim()
    }.getOrDefault("")
    return if (databaseId.isNotEmpty()) {
        FirebaseFirestore.getInstance(databaseId)
    } else {
        FirebaseFirestore.getInstance()
    }
}

internal object ColdStartSessionGate {
    private val activeActivityCount = AtomicInteger(0)

    /**
     * Enforces session logout on every fresh app launch (cold start or relaunch after exit/task removal).
     *
     * Why this fallback is required alongside SessionCleanupService.onTaskRemoved():
     * Android cannot guarantee onTaskRemoved() delivery in every case (for example, once a
     * non-foreground service is stopped after the background window expires, under aggressive OEM
     * task killers, force-stop, or device reboot). Signing out any leftover Firebase session when a
     * fresh launch begins guarantees no prior authenticated session is restored, while keeping the
     * user signed in across Home/app-switch, configuration changes, and OS-restored backgrounded tasks.
     */
    fun onActivityCreated(
        appContext: Context,
        isRestoringSavedInstanceState: Boolean,
        hasActiveUser: () -> Boolean,
        signOutNow: () -> Unit
    ): Boolean {
        val previousCount = activeActivityCount.getAndIncrement()
        if (isRestoringSavedInstanceState || previousCount > 0) {
            return false
        }
        return enforceImmediate(appContext, hasActiveUser, signOutNow)
    }

    fun onActivityDestroyed() {
        activeActivityCount.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
    }

    /**
     * Handles Back-button exit from an authenticated root screen:
     * preserves remembered username only if Remember Me is enabled, stops the task cleanup service,
     * marks the session ended, signs out synchronously from Firebase Auth, and finishes the Activity.
     */
    fun handleBackExit(
        appContext: Context,
        hasActiveUser: () -> Boolean,
        signOutNow: () -> Unit,
        stopCleanupService: () -> Unit,
        markSessionEnded: () -> Unit,
        finishActivity: () -> Unit
    ): Boolean {
        LoginSessionPreferences.onSessionEnded(appContext)
        stopCleanupService()
        markSessionEnded()
        val signedOut = if (hasActiveUser()) {
            runCatching { signOutNow() }
            true
        } else {
            false
        }
        finishActivity()
        return signedOut
    }

    /**
     * Secondary safety net during Activity.onDestroy(): only signs out when the Activity is
     * genuinely finishing (never on configuration changes, and never when backgrounded via Home).
     */
    fun onActivityFinishingDestroy(
        appContext: Context,
        isFinishing: Boolean,
        isChangingConfigurations: Boolean,
        hasActiveUser: () -> Boolean,
        signOutNow: () -> Unit,
        stopCleanupService: () -> Unit
    ): Boolean {
        if (!isFinishing || isChangingConfigurations) {
            return false
        }
        stopCleanupService()
        LoginSessionPreferences.onSessionEnded(appContext)
        if (hasActiveUser()) {
            runCatching { signOutNow() }
            return true
        }
        return false
    }

    internal fun enforceImmediate(
        appContext: Context,
        hasActiveUser: () -> Boolean,
        signOutNow: () -> Unit
    ): Boolean {
        LoginSessionPreferences.onSessionEnded(appContext)
        if (hasActiveUser()) {
            runCatching { signOutNow() }
            return true
        }
        return false
    }

    internal fun resetForTesting() {
        activeActivityCount.set(0)
    }
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        CrashLogger.install(this)
        CrashLogger.showIfAny(this)

        // Never restore a prior Firebase Auth session on a fresh/cold app launch.
        // Preserves active sessions during configuration changes or OS restoration of backgrounded tasks.
        val firebaseInitialized = FirebaseApp.getApps(applicationContext).isNotEmpty() ||
            runCatching { FirebaseApp.initializeApp(applicationContext) != null }.getOrDefault(false)
        ColdStartSessionGate.onActivityCreated(
            appContext = applicationContext,
            isRestoringSavedInstanceState = savedInstanceState != null,
            hasActiveUser = { firebaseInitialized && Firebase.auth.currentUser != null },
            signOutNow = { GoogleAuthManager.signOutForAppExit(applicationContext) }
        )

        enableEdgeToEdge()
        setContent {
            MyApplicationTheme(dynamicColor = false) {
                val context = LocalContext.current
                val coroutineScope = rememberCoroutineScope()
                var showSplash by remember { mutableStateOf(true) }
                var pendingUpdate by remember { mutableStateOf<AppUpdateInfo?>(null) }
                var accessDeniedMessage by remember { mutableStateOf<String?>(null) }

                LaunchedEffect(Unit) {
                    if (BuildConfig.APK_VERSION_INFO_URL.isNotBlank()) {
                        val result = AppUpdateChecker.checkForUpdate()
                        if (result is AppUpdateCheckResult.UpdateAvailable) {
                            pendingUpdate = result.info
                        }
                    }
                }

                val isFirebaseReady = remember(context) {
                    FirebaseApp.getApps(context).isNotEmpty() ||
                        runCatching { FirebaseApp.initializeApp(context) != null }.getOrDefault(false)
                }

                if (showSplash) {
                    SplashScreen(onFinished = { showSplash = false })
                } else if (!isFirebaseReady) {
                    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding)
                                .padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(20.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "Firebase Configuration Missing",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "This APK was built without app/google-services.json. Upload app/google-services.json to your GitHub repo or add the GOOGLE_SERVICES_JSON secret and rebuild.",
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            }
                        }
                    }
                } else {
                    val authFlow = remember { Firebase.auth.authStateFlow() }
                    val firebaseUser by authFlow
                        .collectAsStateWithLifecycle(initialValue = Firebase.auth.currentUser)

                    val activeUser = firebaseUser
                    var loginSessionNonce by remember { mutableIntStateOf(0) }
                    var wasSignedIn by remember { mutableStateOf(activeUser != null) }

                    fun markSessionEnded() {
                        if (wasSignedIn) {
                            loginSessionNonce += 1
                            wasSignedIn = false
                        }
                    }

                    LaunchedEffect(activeUser?.uid) {
                        if (activeUser == null) {
                            markSessionEnded()
                        } else {
                            wasSignedIn = true
                        }
                    }

                    val lifecycleOwner = LocalLifecycleOwner.current
                    DisposableEffect(lifecycleOwner, activeUser?.uid) {
                        if (activeUser != null) {
                            SessionCleanupService.startIfAllowed(context)
                        } else {
                            SessionCleanupService.stop(context)
                        }
                        val observer = LifecycleEventObserver { _, event ->
                            if (event == Lifecycle.Event.ON_START && activeUser != null) {
                                SessionCleanupService.startIfAllowed(context)
                            }
                        }
                        lifecycleOwner.lifecycle.addObserver(observer)
                        onDispose {
                            lifecycleOwner.lifecycle.removeObserver(observer)
                        }
                    }

                    if (activeUser == null) {
                        LoginScreen(
                            externalErrorMessage = accessDeniedMessage,
                            onClearExternalError = { accessDeniedMessage = null }
                        )
                    } else {
                        // Exiting the app with Back from an authenticated root screen automatically
                        // signs out from Firebase Auth while preserving remembered username if checked.
                        // Inner dialogs and sub-screen BackHandlers compose deeper and run first.
                        BackHandler(enabled = true) {
                            accessDeniedMessage = null
                            ColdStartSessionGate.handleBackExit(
                                appContext = context.applicationContext,
                                hasActiveUser = { Firebase.auth.currentUser != null },
                                signOutNow = { GoogleAuthManager.signOutForAppExit(context.applicationContext) },
                                stopCleanupService = { SessionCleanupService.stop(context.applicationContext) },
                                markSessionEnded = ::markSessionEnded,
                                finishActivity = { finish() }
                            )
                        }

                        MemberVerifiedHost(
                            firebaseUser = activeUser,
                            sessionNonce = loginSessionNonce,
                            onAccessDenied = { message ->
                                accessDeniedMessage = message
                                SessionCleanupService.stop(context)
                                LoginSessionPreferences.onSessionEnded(context)
                                markSessionEnded()
                                coroutineScope.launch {
                                    try {
                                        GoogleAuthManager.signOut(context)
                                    } catch (t: Throwable) {
                                        Log.e(TAG_ACCESS_VERIFY, "Error during access-denied sign out", t)
                                        GoogleAuthManager.signOutFirebaseImmediately()
                                    }
                                }
                            },
                            onSignOut = {
                                accessDeniedMessage = null
                                SessionCleanupService.stop(context)
                                LoginSessionPreferences.onExplicitLogout(context)
                                markSessionEnded()
                                coroutineScope.launch {
                                    try {
                                        GoogleAuthManager.signOut(context)
                                    } catch (t: Throwable) {
                                        Log.e(TAG_ACCESS_VERIFY, "Error during sign out", t)
                                        GoogleAuthManager.signOutFirebaseImmediately()
                                    }
                                }
                            }
                        )
                    }
                }

                pendingUpdate?.let { updateInfo ->
                    AppUpdateDialog(
                        updateInfo = updateInfo,
                        onUpdateNow = {
                            AppUpdateChecker.openUpdateLink(context, updateInfo.downloadUrl)
                            pendingUpdate = null
                        },
                        onDismiss = { pendingUpdate = null }
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        val firebaseInitialized = FirebaseApp.getApps(applicationContext).isNotEmpty()
        ColdStartSessionGate.onActivityFinishingDestroy(
            appContext = applicationContext,
            isFinishing = isFinishing,
            isChangingConfigurations = isChangingConfigurations,
            hasActiveUser = { firebaseInitialized && Firebase.auth.currentUser != null },
            signOutNow = { GoogleAuthManager.signOutForAppExit(applicationContext) },
            stopCleanupService = { SessionCleanupService.stop(applicationContext) }
        )
        ColdStartSessionGate.onActivityDestroyed()
        super.onDestroy()
    }
}

@Composable
private fun MemberVerifiedHost(
    firebaseUser: FirebaseUser,
    sessionNonce: Int,
    onAccessDenied: (String) -> Unit,
    onSignOut: () -> Unit
) {
    val context = LocalContext.current
    val appContext = context.applicationContext

    var retryNonce by remember(firebaseUser.uid, sessionNonce) { mutableIntStateOf(0) }
    var gateState by remember(firebaseUser.uid, sessionNonce) { mutableStateOf<MemberGateState>(MemberGateState.Loading) }

    LaunchedEffect(firebaseUser.uid, sessionNonce, retryNonce) {
        gateState = MemberGateState.Loading
        try {
            val (outcome, claimMustChange) = withTimeout(ACCESS_VERIFICATION_TIMEOUT_MS) {
                val firestore = createAcademyFirestore(appContext)
                val firestoreRepo = FirestoreAcademyRepository(firestore)
                val verification = firestoreRepo.verifyOrBootstrapAcademyMember(firebaseUser)
                val mustChangeClaim = if (verification is MemberVerificationOutcome.Active) {
                    runCatching { GoogleAuthManager.hasMustChangePasswordClaim(firebaseUser) }
                        .onFailure { t ->
                            Log.e(TAG_ACCESS_VERIFY, "Failed to read ID token claims for uid=${firebaseUser.uid}", t)
                        }
                        .getOrDefault(false)
                } else {
                    false
                }
                verification to mustChangeClaim
            }

            when (outcome) {
                is MemberVerificationOutcome.Active -> {
                    val member = outcome.member
                    // Strictly check trusted server-controlled mustChangePassword flag.
                    // Applies to ADMIN, SUB_ADMIN, TEACHER, STAFF, STUDENT; exempts permanent OWNER.
                    gateState = if (member.requiresMandatoryPasswordChange(claimMustChange)) {
                        MemberGateState.RequirePasswordChange(member)
                    } else {
                        MemberGateState.Authorized(member.copy(mustChangePassword = false))
                    }
                }
                is MemberVerificationOutcome.Missing -> {
                    Log.e(TAG_ACCESS_VERIFY, "Missing member document: ${outcome.message}")
                    onAccessDenied("Access denied. Contact your Admin.")
                }
                is MemberVerificationOutcome.Inactive -> {
                    Log.e(TAG_ACCESS_VERIFY, "Inactive member account at ${outcome.path} (role=${outcome.role})")
                    onAccessDenied("Access denied. Contact your Admin.")
                }
                is MemberVerificationOutcome.InvalidRole -> {
                    Log.e(TAG_ACCESS_VERIFY, "Invalid member role '${outcome.role}' at ${outcome.path}")
                    onAccessDenied("Access denied. Contact your Admin.")
                }
                is MemberVerificationOutcome.Failure -> {
                    if (outcome.throwable != null) {
                        Log.e(TAG_ACCESS_VERIFY, "Member verification failed: ${outcome.reason}", outcome.throwable)
                    } else {
                        Log.e(TAG_ACCESS_VERIFY, "Member verification failed: ${outcome.reason}")
                    }
                    gateState = MemberGateState.Error(
                        title = "Access Verification Failed",
                        reason = outcome.reason
                    )
                }
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG_ACCESS_VERIFY, "Account access verification timed out after 15 seconds for uid=${firebaseUser.uid}", e)
            gateState = MemberGateState.Error(
                title = "Verification Timed Out",
                reason = "Verifying account access timed out after 15 seconds. Please check your internet connection and tap Retry."
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG_ACCESS_VERIFY, "Unexpected exception during account access verification for uid=${firebaseUser.uid}", t)
            val detail = t.localizedMessage?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
            gateState = MemberGateState.Error(
                title = "Access Verification Failed",
                reason = "Unable to verify account access: $detail"
            )
        }
    }

    when (val state = gateState) {
        MemberGateState.Loading -> {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = LightGreyBg
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = PureWhite),
                        border = BorderStroke(1.dp, BorderGrey),
                        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 32.dp, vertical = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            CircularProgressIndicator(
                                color = RoyalMaroon,
                                trackColor = BorderGrey,
                                modifier = Modifier.size(40.dp)
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "Verifying account access...",
                                fontFamily = PoppinsFontFamily,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = RoyalNavy
                            )
                        }
                    }
                }
            }
        }
        is MemberGateState.Error -> {
            AccessVerificationErrorScreen(
                title = state.title,
                reason = state.reason,
                accountEmail = firebaseUser.email.orEmpty(),
                accountUid = firebaseUser.uid,
                onRetry = { retryNonce += 1 },
                onSignOut = onSignOut
            )
        }
        is MemberGateState.RequirePasswordChange -> {
            ForceChangePasswordScreen(
                member = state.member,
                onPasswordUpdated = {
                    try {
                        withTimeout(ACCESS_VERIFICATION_TIMEOUT_MS) {
                            // Trusted server-side operation verifies Firebase Auth password changed
                            // and clears mustChangePassword on custom claims & Firestore.
                            when (val serverResult = FunctionsClient.completeFirstLoginPasswordChange()) {
                                is FunctionsCallResult.Error -> {
                                    Result.failure(IllegalStateException(serverResult.message))
                                }
                                is FunctionsCallResult.Success -> {
                                    // Refresh ID token so cleared custom claim takes effect immediately
                                    firebaseUser.getIdToken(true).await()
                                    val firestoreRepo = FirestoreAcademyRepository(createAcademyFirestore(appContext))
                                    when (val refreshed = firestoreRepo.verifyOrBootstrapAcademyMember(firebaseUser)) {
                                        is MemberVerificationOutcome.Active -> {
                                            val claimStillPending = GoogleAuthManager.hasMustChangePasswordClaim(firebaseUser)
                                            if (refreshed.member.requiresMandatoryPasswordChange(claimStillPending)) {
                                                Result.failure(
                                                    IllegalStateException("Server still requires a password change before dashboard access. Please try again.")
                                                )
                                            } else {
                                                gateState = MemberGateState.Authorized(
                                                    refreshed.member.copy(mustChangePassword = false)
                                                )
                                                Result.success(Unit)
                                            }
                                        }
                                        is MemberVerificationOutcome.Failure -> {
                                            Result.failure(IllegalStateException(refreshed.reason))
                                        }
                                        else -> {
                                            onAccessDenied("Access denied. Contact your Admin.")
                                            Result.failure(IllegalStateException("Access denied. Contact your Admin."))
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: TimeoutCancellationException) {
                        Log.e(TAG_ACCESS_VERIFY, "Server password-change completion timed out after 15s", e)
                        Result.failure(
                            IllegalStateException("Confirming password update with server timed out after 15 seconds. Please try again.")
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        Log.e(TAG_ACCESS_VERIFY, "Trusted completeFirstLoginPasswordChange failed", t)
                        Result.failure(
                            IllegalStateException(t.localizedMessage ?: "Unable to verify password update with server. Please try again.")
                        )
                    }
                },
                onSignOut = onSignOut
            )
        }
        is MemberGateState.Authorized -> {
            AuthenticatedAcademyApp(
                firebaseUser = firebaseUser,
                member = state.member,
                sessionNonce = sessionNonce,
                onSignOut = onSignOut
            )
        }
    }
}

@Composable
private fun AccessVerificationErrorScreen(
    title: String,
    reason: String,
    accountEmail: String,
    accountUid: String,
    onRetry: () -> Unit,
    onSignOut: () -> Unit
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = LightGreyBg
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 500.dp)
                    .testTag("access_verification_error_card"),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = PureWhite),
                border = BorderStroke(1.dp, BorderGrey),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Default.ErrorOutline,
                        contentDescription = "Access verification error",
                        tint = RoyalMaroon,
                        modifier = Modifier.size(48.dp)
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    Text(
                        text = title,
                        fontFamily = PoppinsFontFamily,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = RoyalNavy,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Surface(
                        color = RoyalMaroonSoft,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, RoyalMaroon.copy(alpha = 0.25f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("access_verification_error_reason")
                    ) {
                        Text(
                            text = reason,
                            color = RoyalMaroon,
                            fontFamily = InterFontFamily,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(14.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = buildString {
                            if (accountEmail.isNotBlank()) {
                                append("Signed-in email: ")
                                append(accountEmail)
                                append("\n")
                            }
                            append("User UID: ")
                            append(accountUid)
                        },
                        fontFamily = InterFontFamily,
                        style = MaterialTheme.typography.bodySmall,
                        color = MutedText,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(22.dp))

                    Button(
                        onClick = onRetry,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("verify_access_retry_button"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = RoyalMaroon,
                            contentColor = PureWhite
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Retry",
                            fontFamily = PoppinsFontFamily,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedButton(
                        onClick = onSignOut,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("verify_access_signout_button"),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, BorderGrey),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = RoyalNavy)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Logout,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Sign out",
                            fontFamily = PoppinsFontFamily,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AuthenticatedAcademyApp(
    firebaseUser: FirebaseUser,
    member: FirestoreAcademyMember,
    sessionNonce: Int,
    onSignOut: () -> Unit
) {
    val appContext = LocalContext.current.applicationContext
    val viewModelKey = "${firebaseUser.uid}_${member.role}_$sessionNonce"
    val viewModel: EduViewModel = viewModel(
        key = viewModelKey,
        factory = viewModelFactory {
            initializer {
                val firestore = createAcademyFirestore(appContext)
                val firestoreRepo = FirestoreAcademyRepository(firestore)
                val db = AppDatabase.getDatabase(appContext)
                val repository = EduRepository(
                    dao = db.appDao(),
                    firestoreRepo = firestoreRepo,
                    firebaseUid = firebaseUser.uid
                )
                val mediaStorage = AppMediaStorage(appContext)
                val fusedLocationClient = LocationServices.getFusedLocationProviderClient(appContext)
                EduViewModel(
                    repository = repository,
                    firestoreRepo = firestoreRepo,
                    mediaStorage = mediaStorage,
                    fusedLocationClient = fusedLocationClient,
                    firebaseUserId = firebaseUser.uid,
                    firebaseDisplayName = member.displayName.ifBlank { firebaseUser.displayName ?: "Academy User" },
                    firebaseEmail = member.email.ifBlank { firebaseUser.email.orEmpty() },
                    firebasePhotoUrl = firebaseUser.photoUrl?.toString(),
                    authenticatedMember = member,
                    onSignOutRequested = onSignOut
                )
            }
        }
    )

    // Rebind authenticated member whenever an authorized session is restored or updated.
    LaunchedEffect(firebaseUser.uid, member.role, member.isActive, sessionNonce) {
        viewModel.ensureAuthenticatedMemberBound(member)
    }

    val currentDest by viewModel.currentDestination.collectAsStateWithLifecycle()
    val uiMessage by viewModel.uiMessage.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiMessage) {
        uiMessage?.let {
            snackbarHostState.showSnackbar(
                message = it.message,
                duration = SnackbarDuration.Short
            )
            viewModel.clearUiMessage()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = LightGreyBg,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .navigationBarsPadding()
                    .padding(16.dp)
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (currentDest) {
                AppDestination.LOGIN -> {
                    // Never render an unwired LoginScreen inside an authenticated session.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(LightGreyBg),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                color = RoyalMaroon,
                                trackColor = BorderGrey,
                                modifier = Modifier.size(36.dp)
                            )
                            Text(
                                text = "Updating session...",
                                fontFamily = PoppinsFontFamily,
                                style = MaterialTheme.typography.bodyMedium,
                                color = RoyalNavy
                            )
                        }
                    }
                }
                AppDestination.ADMIN_DASHBOARD -> AdminDashboardScreen(viewModel = viewModel)
                AppDestination.SUB_ADMIN_DASHBOARD -> SubAdminDashboardScreen(viewModel = viewModel)
                AppDestination.EMPLOYEE_DASHBOARD -> EmployeeDashboardScreen(viewModel = viewModel)
                AppDestination.STUDENT_DASHBOARD -> StudentDashboardScreen(viewModel = viewModel)
            }
        }
    }
}
