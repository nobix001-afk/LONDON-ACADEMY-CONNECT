package com.example.data.firebase

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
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
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.Firebase
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.OAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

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
            if (e.errorCode == "ERROR_USER_DISABLED") {
                GoogleSignInResult.Error("Access denied. Contact your Admin.")
            } else {
                GoogleSignInResult.Error("Wrong ID or password", isCredentialFailure = true)
            }
        } catch (_: FirebaseAuthInvalidCredentialsException) {
            GoogleSignInResult.Error("Wrong ID or password", isCredentialFailure = true)
        } catch (e: FirebaseAuthException) {
            Log.w(TAG, "ID/Password sign-in failed (${e.errorCode})")
            when (e.errorCode) {
                "ERROR_USER_DISABLED" ->
                    GoogleSignInResult.Error("Access denied. Contact your Admin.")
                "ERROR_TOO_MANY_REQUESTS" ->
                    GoogleSignInResult.Error("Too many failed attempts. Please wait 60 seconds and try again.")
                "ERROR_NETWORK_REQUEST_FAILED" ->
                    GoogleSignInResult.Error("Network error. Please check your internet connection and try again.")
                else ->
                    GoogleSignInResult.Error("Wrong ID or password", isCredentialFailure = true)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "ID/Password sign-in error: ${t.javaClass.simpleName}", t)
            GoogleSignInResult.Error("Unable to sign in. Please check your internet connection and try again.")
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

    private val ownerPasswordResetInFlight = AtomicBoolean(false)

    /**
     * Triggers Firebase Authentication's secure email-based password setup/reset flow
     * exclusively for the permanent OWNER email (nobix001@gmail.com).
     *
     * Key guarantees:
     * - Strictly restricted to PERMANENT_OWNER_EMAIL (nobix001@gmail.com).
     * - Never hardcodes, stores, caches, or logs any password or reset link.
     * - Prevents overlapping/duplicate requests so a second call cannot immediately invalidate
     *   the freshly issued single-use Firebase oobCode.
     * - Uses Firebase's default browser-hosted action handler (handleCodeInApp = false, no
     *   deprecated Dynamic Links) so every call generates a fresh, single-use reset link.
     */
    suspend fun sendOwnerPasswordResetEmail(
        enteredIdentifier: String? = null
    ): Result<String> {
        if (enteredIdentifier != null && !isPermanentOwnerIdentifier(enteredIdentifier)) {
            return Result.failure(
                IllegalArgumentException(
                    "Email password recovery is available only for the permanent Owner account ($PERMANENT_OWNER_USERNAME / $PERMANENT_OWNER_EMAIL). Other users should ask their Admin or Sub-Admin to reset their password."
                )
            )
        }

        if (!ownerPasswordResetInFlight.compareAndSet(false, true)) {
            return Result.failure(
                IllegalStateException(
                    "A password reset email request is already in progress. Please wait a moment and check $PERMANENT_OWNER_EMAIL for the latest email."
                )
            )
        }

        return try {
            // Best-effort idempotent provisioning of the passwordless OWNER Auth/Firestore record
            // BEFORE requesting a fresh reset code so first-time setup works and no user mutation
            // happens after the oobCode is issued.
            runCatching { FunctionsClient.ensureOwnerAccount() }

            withTimeout(AUTH_NETWORK_TIMEOUT_MS) {
                Firebase.auth.useAppLanguage()
                Firebase.auth.sendPasswordResetEmail(PERMANENT_OWNER_EMAIL).await()
            }
            val sentAt = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
            Result.success(
                "Fresh password reset link sent to $PERMANENT_OWNER_EMAIL at $sentAt. " +
                    "Reset links are single-use and expire after about 1 hour—open only this newest email directly in your browser (any earlier reset link is now invalid). " +
                    "After setting your password, sign in with username $PERMANENT_OWNER_USERNAME."
            )
        } catch (_: TimeoutCancellationException) {
            Log.w(TAG, "Owner password reset email request timed out after 15s")
            Result.failure(
                IllegalStateException("Request timed out after 15 seconds. Please check your internet connection and request a new reset link.")
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseAuthInvalidUserException) {
            Result.failure(
                IllegalStateException(
                    "Owner account ($PERMANENT_OWNER_EMAIL) is not initialized in Firebase Auth yet. Sign in once with 'Sign in with Google (Admin)' using $PERMANENT_OWNER_EMAIL, then request a new reset link."
                )
            )
        } catch (e: FirebaseAuthException) {
            Log.w(TAG, "Owner password reset email failed (${e.errorCode})")
            val msg = when (e.errorCode) {
                "ERROR_OPERATION_NOT_ALLOWED" ->
                    "Email/Password sign-in is not enabled in Firebase Authentication Console. Enable Email/Password in Firebase Console, then request a new reset link."
                "ERROR_EXPIRED_ACTION_CODE", "ERROR_INVALID_ACTION_CODE" ->
                    "Previous reset link expired or was already used. Tap Request New Reset Link to send a fresh link to $PERMANENT_OWNER_EMAIL."
                "ERROR_UNAUTHORIZED_CONTINUE_URI" ->
                    "Password reset redirect domain is not authorized in Firebase Console. Check Authentication > Settings > Authorized domains."
                "ERROR_TOO_MANY_REQUESTS" ->
                    "Too many password reset requests. Please wait a few minutes, then request a single fresh link and open only the newest email in $PERMANENT_OWNER_EMAIL."
                "ERROR_NETWORK_REQUEST_FAILED" ->
                    "Network error. Please check your internet connection and try again."
                else ->
                    "Could not send password reset email (${e.errorCode}). Please try again."
            }
            Result.failure(IllegalStateException(msg))
        } catch (t: Throwable) {
            Log.e(TAG, "Owner password reset error: ${t.javaClass.simpleName}", t)
            Result.failure(IllegalStateException("Unable to send password reset email. Please try again."))
        } finally {
            ownerPasswordResetInFlight.set(false)
        }
    }

    suspend fun signOut(context: Context) {
        withContext(NonCancellable) {
            try {
                val credentialManager = CredentialManager.create(context)
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            } catch (e: Exception) {
                Log.w(TAG, "Failed to clear credential state on sign-out", e)
            } finally {
                Firebase.auth.signOut()
            }
        }
    }
}
