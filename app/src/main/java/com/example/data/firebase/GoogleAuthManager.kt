package com.example.data.firebase

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.Credential
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.example.BuildConfig
import com.example.R
import com.example.data.LoginSessionPreferences
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.Firebase
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuthActionCodeException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.OAuthProvider
import com.google.firebase.auth.auth
import com.google.firebase.functions.FirebaseFunctionsException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

sealed interface GoogleSignInResult {
    data class Success(val user: FirebaseUser) : GoogleSignInResult
    data class Cancelled(val detail: String? = null) : GoogleSignInResult
    data object NoSavedCredential : GoogleSignInResult
    data class Error(
        val message: String,
        val isCredentialFailure: Boolean = false
    ) : GoogleSignInResult
}

object GoogleAuthManager {

    private const val TAG = "GoogleAuthManager"
    private const val INSTANT_CANCEL_THRESHOLD_MS = 1800L

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

    private fun resolveWebClientId(context: Context): String? {
        return runCatching { context.getString(R.string.default_web_client_id).trim() }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
    }

    @Suppress("DEPRECATION")
    fun getInstalledSigningSha1(context: Context): String? = runCatching {
        val pm = context.packageManager
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val signingInfo = info.signingInfo
            if (signingInfo == null) {
                emptyArray()
            } else if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
        } else {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures ?: emptyArray()
        }
        val certBytes = signatures.firstOrNull()?.toByteArray() ?: return null
        val digest = MessageDigest.getInstance("SHA-1").digest(certBytes)
        digest.joinToString(":") { "%02X".format(it) }
    }.getOrNull()

    fun getSigningSha1MismatchWarning(context: Context): String? {
        val registeredRaw = BuildConfig.FIREBASE_REGISTERED_SHA1S
            .split(',')
            .map { it.trim().replace(":", "").uppercase() }
            .filter { it.isNotBlank() }
        if (registeredRaw.isEmpty()) return null
        val installedSha1 = getInstalledSigningSha1(context) ?: return null
        val installedNormalized = installedSha1.replace(":", "").uppercase()
        if (installedNormalized in registeredRaw) return null
        return "APK signing key is not in this build's google-services.json.\n" +
            "Installed APK SHA-1: $installedSha1\n" +
            "Add this SHA-1 in Firebase Console -> Project Settings -> Android App and update the GOOGLE_SERVICES_JSON secret before rebuilding."
    }

    private fun isPlayServicesSystemAbort(message: String, elapsedMs: Long): Boolean {
        if (elapsedMs < INSTANT_CANCEL_THRESHOLD_MS) return true
        val lower = message.lowercase()
        return lower.contains("[16]") ||
            lower.contains("reauth") ||
            lower.contains("28436") ||
            lower.contains("blocked") ||
            lower.contains("developer") ||
            lower.contains("12500") ||
            lower.contains("10:") ||
            lower.contains("not whitelisted") ||
            lower.contains("cannot find") ||
            lower.contains("no credential") ||
            lower.contains("failure response") ||
            lower.contains("one tap")
    }

    private fun buildDiagnosticError(context: Context, rawError: String?): String {
        getSigningSha1MismatchWarning(context)?.let { return it }
        val detail = rawError?.trim().orEmpty()
        return when {
            detail.contains("28436") || detail.contains("blocked", ignoreCase = true) ->
                "Google Play Services temporarily rate-limited One-Tap sign-in. Tap 'Sign in with Google (Browser)' below to sign in right away."
            detail.contains("[16]") || detail.contains("reauth", ignoreCase = true) ->
                "Google Play Services aborted sign-in ([16] Account reauth failed). Tap 'Sign in with Google (Browser)' below, or verify this APK's SHA-1 matches Firebase."
            detail.isNotEmpty() ->
                "Google Sign-In failed: $detail\nTry 'Sign in with Google (Browser)' below."
            else ->
                "Google Sign-In could not open via Play Services on this device. Tap 'Sign in with Google (Browser)' below."
        }
    }

    suspend fun checkPendingBrowserSignIn(): GoogleSignInResult {
        val pendingTask = Firebase.auth.pendingAuthResult ?: return GoogleSignInResult.NoSavedCredential
        return try {
            val authResult = pendingTask.await()
            val user = authResult.user
            if (user != null) {
                GoogleSignInResult.Success(user)
            } else {
                GoogleSignInResult.NoSavedCredential
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Pending browser Google sign-in did not complete: ${e.message}", e)
            GoogleSignInResult.Error(e.localizedMessage ?: "Browser Google Sign-In failed.")
        }
    }

    suspend fun attemptSilentSignIn(activityContext: Context): GoogleSignInResult {
        val resolvedContext = activityContext.findActivity() ?: activityContext
        val webClientId = resolveWebClientId(resolvedContext)
            ?: return GoogleSignInResult.NoSavedCredential
        val credentialManager = CredentialManager.create(resolvedContext)
        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(true)
            .setServerClientId(webClientId)
            .setAutoSelectEnabled(true)
            .build()

        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()

        return try {
            val response = credentialManager.getCredential(
                context = resolvedContext,
                request = request
            )
            exchangeGoogleCredentialForFirebase(response.credential)
        } catch (e: CancellationException) {
            throw e
        } catch (_: NoCredentialException) {
            GoogleSignInResult.NoSavedCredential
        } catch (e: GetCredentialCancellationException) {
            Log.w(TAG, "Silent Google sign-in dismissed: ${e.message}")
            GoogleSignInResult.NoSavedCredential
        } catch (e: GetCredentialException) {
            Log.d(TAG, "Silent Google sign-in skipped: ${e.message}")
            GoogleSignInResult.NoSavedCredential
        } catch (e: Exception) {
            Log.w(TAG, "Silent sign-in error", e)
            GoogleSignInResult.NoSavedCredential
        }
    }

    suspend fun signInInteractive(activityContext: Context): GoogleSignInResult {
        val resolvedContext = activityContext.findActivity() ?: activityContext
        val webClientId = resolveWebClientId(resolvedContext)
            ?: return GoogleSignInResult.Error(
                "Google Sign-In is not configured for this build. Include app/google-services.json and rebuild."
            )
        val credentialManager = CredentialManager.create(resolvedContext)

        // Primary flow: explicit Sign in with Google button flow (1 option per request for API 36 safety)
        val primaryStartMs = SystemClock.elapsedRealtime()
        val primaryRequest = GetCredentialRequest.Builder()
            .addCredentialOption(GetSignInWithGoogleOption.Builder(webClientId).build())
            .build()

        val primaryFailureReason: String? = try {
            val response = credentialManager.getCredential(
                context = resolvedContext,
                request = primaryRequest
            )
            return exchangeGoogleCredentialForFirebase(response.credential)
        } catch (e: CancellationException) {
            throw e
        } catch (e: GetCredentialCancellationException) {
            val elapsed = SystemClock.elapsedRealtime() - primaryStartMs
            val msg = e.errorMessage?.toString() ?: e.message.orEmpty()
            Log.w(TAG, "Google Sign-In cancelled or dismissed in ${elapsed}ms: $msg", e)
            getSigningSha1MismatchWarning(resolvedContext)?.let { mismatch ->
                return GoogleSignInResult.Error(mismatch)
            }
            if (!isPlayServicesSystemAbort(msg, elapsed)) {
                return GoogleSignInResult.Cancelled(msg.takeIf { it.isNotBlank() })
            }
            msg
        } catch (e: NoCredentialException) {
            Log.w(TAG, "Primary Sign-In returned NoCredentialException; trying fallback picker", e)
            getSigningSha1MismatchWarning(resolvedContext)?.let { mismatch ->
                return GoogleSignInResult.Error(mismatch)
            }
            e.errorMessage?.toString() ?: e.message
        } catch (e: GetCredentialException) {
            Log.w(TAG, "Primary Sign-In failed (${e.type}); trying fallback picker", e)
            getSigningSha1MismatchWarning(resolvedContext)?.let { mismatch ->
                return GoogleSignInResult.Error(mismatch)
            }
            e.errorMessage?.toString() ?: e.message
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected primary sign-in error", e)
            return GoogleSignInResult.Error(buildDiagnosticError(resolvedContext, e.localizedMessage))
        }

        // Secondary Credential Manager flow: Google ID picker for all Google accounts on device
        val fallbackStartMs = SystemClock.elapsedRealtime()
        val fallbackOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(webClientId)
            .setAutoSelectEnabled(false)
            .build()
        val fallbackRequest = GetCredentialRequest.Builder()
            .addCredentialOption(fallbackOption)
            .build()

        val fallbackFailureReason: String? = try {
            val response = credentialManager.getCredential(
                context = resolvedContext,
                request = fallbackRequest
            )
            return exchangeGoogleCredentialForFirebase(response.credential)
        } catch (e: CancellationException) {
            throw e
        } catch (e: GetCredentialCancellationException) {
            val elapsed = SystemClock.elapsedRealtime() - fallbackStartMs
            val msg = e.errorMessage?.toString() ?: e.message.orEmpty()
            Log.w(TAG, "Fallback Google Sign-In cancelled in ${elapsed}ms: $msg", e)
            getSigningSha1MismatchWarning(resolvedContext)?.let { mismatch ->
                return GoogleSignInResult.Error(mismatch)
            }
            if (!isPlayServicesSystemAbort(msg, elapsed)) {
                return GoogleSignInResult.Cancelled(msg.takeIf { it.isNotBlank() })
            }
            msg.ifBlank { primaryFailureReason }
        } catch (e: NoCredentialException) {
            Log.w(TAG, "No Google credential returned by Credential Manager; falling back to browser Google Sign-In", e)
            e.errorMessage?.toString() ?: primaryFailureReason
        } catch (e: GetCredentialException) {
            Log.w(TAG, "Fallback Credential Manager failed; falling back to browser Google Sign-In", e)
            e.errorMessage?.toString() ?: e.localizedMessage ?: primaryFailureReason
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected fallback sign-in error", e)
            e.localizedMessage ?: primaryFailureReason
        }

        // Automatic Browser OAuth fallback when Credential Manager / Play Services aborts on OEM ROMs
        Log.i(TAG, "Credential Manager aborted ($fallbackFailureReason); launching Google Browser Sign-In fallback")
        return signInWithGoogleBrowser(resolvedContext)
    }

    suspend fun signInWithGoogleBrowser(activityContext: Context): GoogleSignInResult {
        val activity = activityContext.findActivity()
            ?: return GoogleSignInResult.Error("Unable to launch Google Browser Sign-In: no active Activity context.")

        val provider = OAuthProvider.newBuilder("google.com")
            .setScopes(listOf("email", "profile"))
            .addCustomParameter("prompt", "select_account")
            .build()

        return try {
            val pendingTask = Firebase.auth.pendingAuthResult
            val authResult = if (pendingTask != null) {
                pendingTask.await()
            } else {
                Firebase.auth.startActivityForSignInWithProvider(activity, provider).await()
            }
            val user = authResult.user
            if (user != null) {
                GoogleSignInResult.Success(user)
            } else {
                GoogleSignInResult.Error("Google Browser Sign-In returned no user.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseAuthException) {
            Log.w(TAG, "Google Browser Sign-In FirebaseAuthException (${e.errorCode}): ${e.message}", e)
            val msg = e.localizedMessage.orEmpty()
            if (msg.contains("canceled", ignoreCase = true) || msg.contains("cancelled", ignoreCase = true)) {
                GoogleSignInResult.Cancelled("Browser sign-in window was closed.")
            } else {
                GoogleSignInResult.Error("Google Browser Sign-In failed (${e.errorCode}): ${msg.ifBlank { "Please check internet & Firebase configuration." }}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Google Browser Sign-In failed: ${e.message}", e)
            val msg = e.localizedMessage.orEmpty()
            if (msg.contains("canceled", ignoreCase = true) || msg.contains("cancelled", ignoreCase = true)) {
                GoogleSignInResult.Cancelled("Browser sign-in window was closed.")
            } else {
                GoogleSignInResult.Error("Google Browser Sign-In failed: ${msg.ifBlank { "Unable to open browser sign-in." }}")
            }
        }
    }

    private suspend fun exchangeGoogleCredentialForFirebase(credential: Credential): GoogleSignInResult {
        if (credential is CustomCredential &&
            credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
        ) {
            val googleIdTokenCredential = GoogleIdTokenCredential.createFrom(credential.data)
            val firebaseCredential = GoogleAuthProvider.getCredential(googleIdTokenCredential.idToken, null)
            val authResult = Firebase.auth.signInWithCredential(firebaseCredential).await()
            val user = authResult.user
            return if (user != null) {
                GoogleSignInResult.Success(user)
            } else {
                GoogleSignInResult.Error("Firebase sign-in returned no user.")
            }
        }
        return GoogleSignInResult.Error("Unsupported credential type returned.")
    }

    private const val AUTH_NETWORK_TIMEOUT_MS = 15_000L

    suspend fun signInWithPortalIdAndPassword(
        portalUserId: String,
        password: String
    ): GoogleSignInResult {
        val cleanId = normalizeUsername(portalUserId)
        if (cleanId.isEmpty() || password.isEmpty()) {
            return GoogleSignInResult.Error("Please enter both User ID and Password.")
        }
        val authEmail = resolvePortalLoginEmail(cleanId)
        return try {
            val authResult = withTimeout(AUTH_NETWORK_TIMEOUT_MS) {
                Firebase.auth.signInWithEmailAndPassword(authEmail, password).await()
            }
            val user = authResult.user
            if (user != null) {
                GoogleSignInResult.Success(user)
            } else {
                GoogleSignInResult.Error("Wrong ID or password", isCredentialFailure = true)
            }
        } catch (_: TimeoutCancellationException) {
            Log.w(TAG, "ID/Password sign-in timed out after 15s")
            GoogleSignInResult.Error("Sign-in timed out after 15 seconds. Please check your internet connection and try again.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseAuthInvalidUserException) {
            Log.w(TAG, "ID/Password sign-in invalid user (${e.errorCode})")
            mapPortalSignInAuthError(e.errorCode, e.message, password)
        } catch (e: FirebaseAuthInvalidCredentialsException) {
            Log.w(TAG, "ID/Password sign-in invalid credentials (${e.errorCode})")
            mapPortalSignInAuthError(e.errorCode, e.message, password)
        } catch (e: FirebaseAuthException) {
            Log.w(TAG, "ID/Password sign-in failed (${e.errorCode})")
            mapPortalSignInAuthError(e.errorCode, e.message, password)
        } catch (t: Throwable) {
            Log.e(TAG, "ID/Password sign-in error: ${t.javaClass.simpleName}")
            val detail = sanitizeFirebaseErrorDetail(t.message, "", password)
            GoogleSignInResult.Error(
                message = "Sign-in failed (${t.javaClass.simpleName}): $detail",
                isCredentialFailure = false
            )
        }
    }

    internal fun mapPortalSignInAuthError(
        errorCode: String?,
        rawMessage: String?,
        password: String
    ): GoogleSignInResult.Error {
        val code = errorCode?.trim().orEmpty()
        return when (code) {
            "ERROR_USER_DISABLED" ->
                GoogleSignInResult.Error("Access denied. Contact your Admin.", isCredentialFailure = false)
            "ERROR_TOO_MANY_REQUESTS" ->
                GoogleSignInResult.Error(
                    "Too many failed attempts. Please wait 60 seconds and try again.",
                    isCredentialFailure = false
                )
            "ERROR_NETWORK_REQUEST_FAILED" ->
                GoogleSignInResult.Error(
                    "Network error. Please check your internet connection and try again.",
                    isCredentialFailure = false
                )
            "ERROR_WRONG_PASSWORD",
            "ERROR_INVALID_CREDENTIAL",
            "ERROR_INVALID_LOGIN_CREDENTIALS",
            "ERROR_USER_NOT_FOUND",
            "ERROR_INVALID_EMAIL" ->
                GoogleSignInResult.Error("Wrong ID or password", isCredentialFailure = true)
            else -> {
                val displayCode = code.ifBlank { "UNKNOWN_AUTH_ERROR" }
                val details = sanitizeFirebaseErrorDetail(rawMessage, "", password)
                GoogleSignInResult.Error(
                    message = "Sign-in failed ($displayCode): $details",
                    isCredentialFailure = false
                )
            }
        }
    }

    suspend fun hasMustChangePasswordClaim(user: FirebaseUser): Boolean {
        return try {
            val tokenResult = withTimeout(AUTH_NETWORK_TIMEOUT_MS) {
                user.getIdToken(true).await()
            }
            tokenResult.claims["mustChangePassword"] == true
        } catch (_: TimeoutCancellationException) {
            false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Validates the two-field mandatory first-login password change form against
     * Firebase Authentication and academy password policy requirements.
     */
    fun validateFirstLoginNewPassword(
        newPassword: String,
        confirmPassword: String
    ): String? {
        if (newPassword.isEmpty() || confirmPassword.isEmpty()) {
            return "Please enter and confirm your new password."
        }
        if (newPassword != confirmPassword) {
            return "New Password and Confirm New Password do not match."
        }
        if (newPassword.length < 8) {
            return "New password must be at least 8 characters long."
        }
        if (newPassword.length > 128) {
            return "New password must be 128 characters or fewer."
        }
        if (newPassword.any { it.isWhitespace() }) {
            return "New password cannot contain spaces."
        }
        if (!newPassword.any { it.isLetter() } || !newPassword.any { it.isDigit() }) {
            return "New password must include both letters and numbers."
        }
        return null
    }

    /**
     * Updates the freshly authenticated user's Firebase Authentication password during
     * mandatory first-time login (2-field flow: New Password + Confirm New Password).
     * Never logs or persists passwords.
     */
    suspend fun updateFirstLoginPassword(
        newPassword: String,
        confirmPassword: String
    ): Result<Unit> {
        val validationError = validateFirstLoginNewPassword(newPassword, confirmPassword)
        if (validationError != null) {
            return Result.failure(IllegalArgumentException(validationError))
        }

        val user = Firebase.auth.currentUser
            ?: return Result.failure(IllegalStateException("No authenticated user found. Please sign in again."))

        return try {
            withTimeout(AUTH_NETWORK_TIMEOUT_MS) {
                user.updatePassword(newPassword).await()
                runCatching { user.getIdToken(true).await() }
            }
            Result.success(Unit)
        } catch (_: TimeoutCancellationException) {
            Log.w(TAG, "First-login password update timed out after 15s")
            Result.failure(
                IllegalStateException("Password update timed out after 15 seconds. Please check your internet connection and try again.")
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseAuthException) {
            Log.w(TAG, "First-login password update failed (${e.errorCode})")
            val msg = when (e.errorCode) {
                "ERROR_REQUIRES_RECENT_LOGIN" ->
                    "Your sign-in session is no longer recent. Please tap Sign Out and sign in again to set your new password."
                "ERROR_WEAK_PASSWORD" ->
                    "Password does not meet Firebase security requirements. Choose at least 8 characters with letters and numbers."
                "ERROR_NETWORK_REQUEST_FAILED" ->
                    "Network error. Please check your internet connection and try again."
                "ERROR_USER_DISABLED" ->
                    "Your account has been deactivated. Contact your Admin."
                else -> {
                    val detail = sanitizeFirebaseErrorDetail(e.message, "", newPassword)
                    "Could not update password (${e.errorCode}): $detail"
                }
            }
            Result.failure(IllegalStateException(msg))
        } catch (t: Throwable) {
            Log.e(TAG, "First-login password update error: ${t.javaClass.simpleName}")
            Result.failure(IllegalStateException("Could not update password. Please try again."))
        }
    }

    suspend fun updateCurrentUserPassword(
        currentPassword: String,
        newPassword: String
    ): Result<Unit> {
        val user = Firebase.auth.currentUser
            ?: return Result.failure(IllegalStateException("No authenticated user found."))

        if (currentPassword.isEmpty()) {
            return Result.failure(IllegalArgumentException("Please enter your current password."))
        }
        if (newPassword.length < 8) {
            return Result.failure(IllegalArgumentException("New password must be at least 8 characters long."))
        }
        if (!newPassword.any { it.isLetter() } || !newPassword.any { it.isDigit() }) {
            return Result.failure(IllegalArgumentException("New password must include both letters and numbers."))
        }
        if (newPassword == currentPassword) {
            return Result.failure(IllegalArgumentException("New password must be different from your current password."))
        }

        val email = user.email?.trim().orEmpty()
        if (email.isEmpty()) {
            return Result.failure(IllegalStateException("Account email is missing. Please sign out and sign in again."))
        }

        return try {
            withTimeout(AUTH_NETWORK_TIMEOUT_MS) {
                // Re-authenticate first before updating the Firebase Auth password
                val credential = EmailAuthProvider.getCredential(email, currentPassword)
                user.reauthenticate(credential).await()
                user.updatePassword(newPassword).await()
                runCatching { user.getIdToken(true).await() }
            }
            Result.success(Unit)
        } catch (_: TimeoutCancellationException) {
            Log.w(TAG, "Password update timed out after 15s")
            Result.failure(IllegalStateException("Password update timed out after 15 seconds. Please check your internet connection and try again."))
        } catch (e: CancellationException) {
            throw e
        } catch (_: FirebaseAuthInvalidCredentialsException) {
            Result.failure(IllegalArgumentException("Current password is incorrect."))
        } catch (e: FirebaseAuthException) {
            Log.w(TAG, "Password update failed (${e.errorCode})")
            val msg = when (e.errorCode) {
                "ERROR_REQUIRES_RECENT_LOGIN" -> "Please verify your current password and try again."
                "ERROR_WEAK_PASSWORD" -> "Please choose a stronger password (at least 8 characters with letters and numbers)."
                "ERROR_NETWORK_REQUEST_FAILED" -> "Network error. Please check your internet connection."
                else -> "Could not update password. Please verify your current password and try again."
            }
            Result.failure(IllegalStateException(msg))
        } catch (t: Throwable) {
            Log.e(TAG, "Password update error: ${t.javaClass.simpleName}", t)
            Result.failure(IllegalStateException("Could not update password. Please try again."))
        }
    }

    private const val OWNER_RESET_COOLDOWN_MS = 60_000L
    private val ownerPasswordResetInFlight = AtomicBoolean(false)
    private val ownerPasswordConfirmInFlight = AtomicBoolean(false)
    private val lastOwnerResetSentAtElapsedMs = AtomicLong(0L)
    private val ownerResetRequestCounter = AtomicInteger(0)

    fun ownerPasswordResetCooldownRemainingSeconds(): Int {
        val lastSent = lastOwnerResetSentAtElapsedMs.get()
        if (lastSent <= 0L) return 0
        val elapsed = SystemClock.elapsedRealtime() - lastSent
        val remainingMs = OWNER_RESET_COOLDOWN_MS - elapsed
        return if (remainingMs > 0L) ((remainingMs + 999L) / 1000L).toInt() else 0
    }

    fun hasSentOwnerPasswordReset(): Boolean = ownerResetRequestCounter.get() > 0

    fun clearOwnerPasswordResetCooldownForExpiredLink() {
        lastOwnerResetSentAtElapsedMs.set(0L)
    }

    /**
     * Extracts a Firebase Auth `oobCode` from either a full password reset email link
     * or a pasted raw action code without performing any network request or consuming the code.
     */
    fun extractPasswordResetCode(rawInput: String): String? {
        val normalized = rawInput.trim().replace("&amp;", "&")
        if (normalized.isEmpty()) return null
        if (normalized.startsWith("http://", ignoreCase = true) ||
            normalized.startsWith("https://", ignoreCase = true) ||
            normalized.contains("oobCode=", ignoreCase = true)
        ) {
            val uri = runCatching { Uri.parse(normalized) }.getOrNull() ?: return null
            val directCode = uri.getQueryParameter("oobCode")?.trim()?.takeIf { it.isNotBlank() }
            if (directCode != null) {
                val mode = uri.getQueryParameter("mode")?.trim().orEmpty()
                return if (mode.isEmpty() || mode.equals("resetPassword", ignoreCase = true)) {
                    directCode
                } else {
                    null
                }
            }
            // Unwrap Gmail/Google redirect links (e.g., https://www.google.com/url?q=...)
            val wrappedUrl = uri.getQueryParameter("q")?.trim()?.takeIf { it.isNotBlank() }
                ?: uri.getQueryParameter("link")?.trim()?.takeIf { it.isNotBlank() }
            if (wrappedUrl != null && wrappedUrl != normalized) {
                val innerUri = runCatching { Uri.parse(wrappedUrl.replace("&amp;", "&")) }.getOrNull()
                    ?: return null
                val innerMode = innerUri.getQueryParameter("mode")?.trim().orEmpty()
                if (innerMode.isNotEmpty() && !innerMode.equals("resetPassword", ignoreCase = true)) {
                    return null
                }
                return innerUri.getQueryParameter("oobCode")?.trim()?.takeIf { it.isNotBlank() }
            }
            return null
        }
        return normalized.takeIf { it.length >= 16 && !it.any { ch -> ch.isWhitespace() } }
    }

    enum class OwnerPasswordResetStage {
        SEND_EMAIL,
        VERIFY_LINK,
        CONFIRM_PASSWORD
    }

    class OwnerPasswordResetStageException(
        val stage: OwnerPasswordResetStage,
        message: String
    ) : IllegalStateException(message)

    /**
     * Triggers Firebase Authentication's secure email-based password setup/reset flow
     * exclusively for the permanent OWNER email (nobix001@gmail.com).
     *
     * Key guarantees:
     * - Strictly restricted to PERMANENT_OWNER_EMAIL (nobix001@gmail.com).
     * - Calls ONLY sendPasswordResetEmail() — never calls verifyPasswordResetCode() or confirmPasswordReset().
     * - Never hardcodes, stores, caches, or logs any password, reset link, API key, or token.
     * - Enforces a process-wide single-flight lock and shared cooldown across all screens so
     *   duplicate requests cannot accidentally invalidate the freshly issued single-use oobCode.
     */
    suspend fun sendOwnerPasswordResetEmail(
        enteredIdentifier: String? = null,
        allowBypassCooldown: Boolean = false
    ): Result<String> {
        if (enteredIdentifier != null && !isPermanentOwnerIdentifier(enteredIdentifier)) {
            return Result.failure(
                OwnerPasswordResetStageException(
                    OwnerPasswordResetStage.SEND_EMAIL,
                    "SEND EMAIL failure\nDetails: Password reset is restricted exclusively to Admin Main Account ($PERMANENT_OWNER_USERNAME / $PERMANENT_OWNER_EMAIL)."
                )
            )
        }

        val remainingCooldown = ownerPasswordResetCooldownRemainingSeconds()
        if (!allowBypassCooldown && remainingCooldown > 0) {
            return Result.failure(
                OwnerPasswordResetStageException(
                    OwnerPasswordResetStage.SEND_EMAIL,
                    "SEND EMAIL failure\nError: COOLDOWN_ACTIVE\nDetails: A password reset email was just sent to $PERMANENT_OWNER_EMAIL. Please wait ${remainingCooldown}s before requesting another email so the current link stays valid."
                )
            )
        }

        if (!ownerPasswordResetInFlight.compareAndSet(false, true)) {
            return Result.failure(
                OwnerPasswordResetStageException(
                    OwnerPasswordResetStage.SEND_EMAIL,
                    "SEND EMAIL failure\nError: REQUEST_IN_PROGRESS\nDetails: A password reset email request is already running. Please wait."
                )
            )
        }

        return try {
            // Explicitly await and inspect ensureOwnerAccount() BEFORE requesting a Firebase
            // password reset email so first-time setup completes cleanly and nothing mutates
            // the OWNER account after the single-use oobCode is generated.
            when (val ensureResult = FunctionsClient.ensureOwnerAccount()) {
                is FunctionsCallResult.Success -> {
                    Log.i(TAG, "ensureOwnerAccount() verified permanent OWNER account before password reset")
                }
                is FunctionsCallResult.Error -> {
                    val signedInAsOwner = Firebase.auth.currentUser?.email
                        ?.equals(PERMANENT_OWNER_EMAIL, ignoreCase = true) == true
                    val functionNotDeployed =
                        ensureResult.errorCode == FirebaseFunctionsException.Code.NOT_FOUND ||
                            ensureResult.message.contains("was not found", ignoreCase = true)
                    if (signedInAsOwner || functionNotDeployed) {
                        Log.w(
                            TAG,
                            "ensureOwnerAccount() did not complete (${ensureResult.errorCode ?: "UNKNOWN"}); proceeding with Firebase Auth reset email"
                        )
                    } else {
                        val code = ensureResult.errorCode?.name ?: "ENSURE_OWNER_FAILED"
                        Log.w(TAG, "Aborting Owner password reset email because ensureOwnerAccount() failed ($code)")
                        return Result.failure(
                            OwnerPasswordResetStageException(
                                OwnerPasswordResetStage.SEND_EMAIL,
                                "SEND EMAIL failure (ensureOwnerAccount)\nFirebase error code: $code\nDetails: ${sanitizeFirebaseErrorDetail(ensureResult.message, "", "")}"
                            )
                        )
                    }
                }
            }

            withTimeout(AUTH_NETWORK_TIMEOUT_MS) {
                Firebase.auth.useAppLanguage()
                Firebase.auth.sendPasswordResetEmail(PERMANENT_OWNER_EMAIL).await()
            }
            lastOwnerResetSentAtElapsedMs.set(SystemClock.elapsedRealtime())
            ownerResetRequestCounter.incrementAndGet()
            Result.success("New password reset email sent to $PERMANENT_OWNER_EMAIL.")
        } catch (_: TimeoutCancellationException) {
            Log.w(TAG, "Owner password reset SEND EMAIL timed out after 15s")
            Result.failure(
                OwnerPasswordResetStageException(
                    OwnerPasswordResetStage.SEND_EMAIL,
                    "SEND EMAIL failure (sendPasswordResetEmail)\nError: TIMEOUT (15s)\nDetails: Request timed out after 15 seconds. Check your internet connection and try again."
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseAuthException) {
            Log.w(
                TAG,
                "Owner password reset SEND EMAIL failed errorCode=${e.errorCode} type=${e.javaClass.simpleName}"
            )
            val details = sanitizeFirebaseErrorDetail(e.message, "", "")
            Result.failure(
                OwnerPasswordResetStageException(
                    OwnerPasswordResetStage.SEND_EMAIL,
                    "SEND EMAIL failure (sendPasswordResetEmail)\nFirebase error code: ${e.errorCode}\nDetails: $details"
                )
            )
        } catch (t: Throwable) {
            Log.e(TAG, "Owner password reset SEND EMAIL failed type=${t.javaClass.simpleName}")
            val details = sanitizeFirebaseErrorDetail(t.message, "", "")
            Result.failure(
                OwnerPasswordResetStageException(
                    OwnerPasswordResetStage.SEND_EMAIL,
                    "SEND EMAIL failure (sendPasswordResetEmail)\nError: ${t.javaClass.simpleName}\nDetails: $details"
                )
            )
        } finally {
            ownerPasswordResetInFlight.set(false)
        }
    }

    /**
     * Completes an OWNER password reset using a fresh reset link or `oobCode` copied from the
     * newest email sent to nobix001@gmail.com.
     *
     * Never called automatically: runs only when the OWNER explicitly submits a valid new
     * password, verifies the code belongs exclusively to nobix001@gmail.com (read-only), and
     * consumes the code only when applying the new password via confirmPasswordReset().
     */
    suspend fun confirmOwnerPasswordReset(
        resetLinkOrCode: String,
        newPassword: String
    ): Result<String> {
        val oobCode = extractPasswordResetCode(resetLinkOrCode)
            ?: return Result.failure(
                OwnerPasswordResetStageException(
                    OwnerPasswordResetStage.VERIFY_LINK,
                    "VERIFY LINK failure\nDetails: Invalid password reset link format. Copy the complete password reset link from the newest email sent to $PERMANENT_OWNER_EMAIL and paste it here."
                )
            )

        if (newPassword.length < 8) {
            return Result.failure(
                OwnerPasswordResetStageException(
                    OwnerPasswordResetStage.CONFIRM_PASSWORD,
                    "CONFIRM PASSWORD failure\nDetails: New password must be at least 8 characters long."
                )
            )
        }
        if (!newPassword.any { it.isLetter() } || !newPassword.any { it.isDigit() }) {
            return Result.failure(
                OwnerPasswordResetStageException(
                    OwnerPasswordResetStage.CONFIRM_PASSWORD,
                    "CONFIRM PASSWORD failure\nDetails: New password must include both letters and numbers."
                )
            )
        }

        if (!ownerPasswordConfirmInFlight.compareAndSet(false, true)) {
            return Result.failure(
                OwnerPasswordResetStageException(
                    OwnerPasswordResetStage.VERIFY_LINK,
                    "VERIFY LINK failure\nError: REQUEST_IN_PROGRESS\nDetails: Password reset verification is already in progress. Please wait."
                )
            )
        }

        return try {
            // Stage 1 (independent): Firebase.auth.verifyPasswordResetCode(oobCode)
            val verifiedEmail = try {
                withTimeout(AUTH_NETWORK_TIMEOUT_MS) {
                    Firebase.auth.verifyPasswordResetCode(oobCode).await().trim()
                }
            } catch (e: TimeoutCancellationException) {
                return Result.failure(
                    formatResetStageFailure(
                        stage = OwnerPasswordResetStage.VERIFY_LINK,
                        operation = "verifyPasswordResetCode",
                        error = e,
                        oobCode = oobCode,
                        newPassword = newPassword
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                return Result.failure(
                    formatResetStageFailure(
                        stage = OwnerPasswordResetStage.VERIFY_LINK,
                        operation = "verifyPasswordResetCode",
                        error = t,
                        oobCode = oobCode,
                        newPassword = newPassword
                    )
                )
            }

            if (!verifiedEmail.equals(PERMANENT_OWNER_EMAIL, ignoreCase = true)) {
                return Result.failure(
                    OwnerPasswordResetStageException(
                        OwnerPasswordResetStage.VERIFY_LINK,
                        "VERIFY LINK failure (verifyPasswordResetCode)\nDetails: This reset link does not belong to Admin Main Account ($PERMANENT_OWNER_EMAIL)."
                    )
                )
            }

            // Stage 2 (independent): Firebase.auth.confirmPasswordReset(oobCode, newPassword)
            try {
                withTimeout(AUTH_NETWORK_TIMEOUT_MS) {
                    Firebase.auth.confirmPasswordReset(oobCode, newPassword).await()
                }
            } catch (e: TimeoutCancellationException) {
                return Result.failure(
                    formatResetStageFailure(
                        stage = OwnerPasswordResetStage.CONFIRM_PASSWORD,
                        operation = "confirmPasswordReset",
                        error = e,
                        oobCode = oobCode,
                        newPassword = newPassword
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                return Result.failure(
                    formatResetStageFailure(
                        stage = OwnerPasswordResetStage.CONFIRM_PASSWORD,
                        operation = "confirmPasswordReset",
                        error = t,
                        oobCode = oobCode,
                        newPassword = newPassword
                    )
                )
            }

            clearOwnerPasswordResetCooldownForExpiredLink()
            Result.success(
                "Password reset successful! Your Admin Main Account password has been updated. Sign in now using username $PERMANENT_OWNER_USERNAME and your new password."
            )
        } finally {
            ownerPasswordConfirmInFlight.set(false)
        }
    }

    private fun formatResetStageFailure(
        stage: OwnerPasswordResetStage,
        operation: String,
        error: Throwable,
        oobCode: String,
        newPassword: String
    ): OwnerPasswordResetStageException {
        val stageLabel = when (stage) {
            OwnerPasswordResetStage.SEND_EMAIL -> "SEND EMAIL failure"
            OwnerPasswordResetStage.VERIFY_LINK -> "VERIFY LINK failure"
            OwnerPasswordResetStage.CONFIRM_PASSWORD -> "CONFIRM PASSWORD failure"
        }
        return when (error) {
            is TimeoutCancellationException -> {
                Log.w(TAG, "Owner password reset timed out at stage=$stage operation=$operation")
                OwnerPasswordResetStageException(
                    stage,
                    "$stageLabel ($operation)\nError: TIMEOUT (15s)\nDetails: Request timed out after 15 seconds."
                )
            }
            is FirebaseAuthException -> {
                Log.w(
                    TAG,
                    "Owner password reset failed at stage=$stage operation=$operation errorCode=${error.errorCode} type=${error.javaClass.simpleName}"
                )
                if (error is FirebaseAuthActionCodeException ||
                    error.errorCode == "ERROR_EXPIRED_ACTION_CODE" ||
                    error.errorCode == "ERROR_INVALID_ACTION_CODE"
                ) {
                    clearOwnerPasswordResetCooldownForExpiredLink()
                }
                val details = sanitizeFirebaseErrorDetail(error.message, oobCode, newPassword)
                OwnerPasswordResetStageException(
                    stage,
                    "$stageLabel ($operation)\nFirebase error code: ${error.errorCode}\nDetails: $details"
                )
            }
            else -> {
                Log.e(
                    TAG,
                    "Owner password reset failed at stage=$stage operation=$operation type=${error.javaClass.simpleName}"
                )
                val details = sanitizeFirebaseErrorDetail(error.message, oobCode, newPassword)
                OwnerPasswordResetStageException(
                    stage,
                    "$stageLabel ($operation)\nError: ${error.javaClass.simpleName}\nDetails: $details"
                )
            }
        }
    }

    private fun sanitizeFirebaseErrorDetail(
        rawMessage: String?,
        oobCode: String,
        newPassword: String
    ): String {
        var sanitized = rawMessage?.trim().orEmpty()
        if (sanitized.isEmpty()) return "No additional error details returned by Firebase."
        if (oobCode.isNotEmpty()) {
            sanitized = sanitized.replace(oobCode, "[REDACTED]")
        }
        if (newPassword.isNotEmpty()) {
            sanitized = sanitized.replace(newPassword, "[REDACTED]")
        }
        sanitized = sanitized
            .replace(Regex("AIza[0-9A-Za-z_\\-]{20,}"), "[REDACTED]")
            .replace(Regex("(?i)(oobCode|apiKey|idToken|refreshToken|token)=[^&\\s]+"), "$1=[REDACTED]")
        return sanitized
    }

    private val exitCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Synchronously signs out of Firebase Authentication so app-exit paths
     * (Back button exit, Recent Apps removal, Activity finish, cold-start fallback)
     * immediately clear local auth persistence without touching Firestore data or accounts.
     */
    fun signOutFirebaseImmediately() {
        runCatching { Firebase.auth.signOut() }
            .onFailure { Log.w(TAG, "Failed to sign out Firebase Auth immediately", it) }
    }

    /**
     * Best-effort asynchronous Credential Manager state clear for app-exit paths
     * after Firebase Auth has already been signed out synchronously.
     */
    fun clearCredentialStateBestEffort(context: Context) {
        val appContext = context.applicationContext
        exitCleanupScope.launch {
            runCatching {
                val credentialManager = CredentialManager.create(appContext)
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            }.onFailure { e ->
                Log.w(TAG, "Best-effort clearCredentialState on exit skipped", e)
            }
        }
    }

    /**
     * Performs synchronous Firebase sign-out for app exit (Back button / Recent Apps removal),
     * preserving the remembered username ONLY when Remember Me is enabled.
     * Never deletes accounts or clears Firestore data.
     */
    fun signOutForAppExit(context: Context) {
        val appContext = context.applicationContext
        LoginSessionPreferences.onSessionEnded(appContext)
        signOutFirebaseImmediately()
        clearCredentialStateBestEffort(appContext)
    }

    suspend fun signOut(context: Context) {
        withContext(NonCancellable) {
            signOutFirebaseImmediately()
            try {
                val credentialManager = CredentialManager.create(context.applicationContext)
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            } catch (e: Exception) {
                Log.w(TAG, "Failed to clear credential state on sign-out", e)
            }
        }
    }
}
