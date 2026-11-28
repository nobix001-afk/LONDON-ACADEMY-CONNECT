package com.example.data.firebase

import android.annotation.SuppressLint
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
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.security.MessageDigest

sealed interface GoogleSignInResult {
    data class Success(val user: FirebaseUser) : GoogleSignInResult
    data object Cancelled : GoogleSignInResult
    data object NoSavedCredential : GoogleSignInResult
    data class Error(val message: String) : GoogleSignInResult
}

object GoogleAuthManager {

    private const val TAG = "GoogleAuthManager"
    private const val REGISTERED_DEBUG_SHA1 = "D1:B5:E2:70:83:DA:15:C4:8B:36:50:4D:BC:8F:3E:84:82:31:40:2F"
    private const val INSTANT_CANCEL_THRESHOLD_MS = 850L

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

    @SuppressLint("DiscouragedApi")
    private fun resolveWebClientId(context: Context): String? {
        val resId = context.resources.getIdentifier(
            "default_web_client_id",
            "string",
            context.packageName
        )
        if (resId == 0) return null
        return runCatching { context.getString(resId).trim() }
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
            lower.contains("no credential")
    }

    private fun buildDiagnosticError(context: Context, rawError: String?): String {
        val installedSha1 = getInstalledSigningSha1(context)
        if (installedSha1 != null && !installedSha1.equals(REGISTERED_DEBUG_SHA1, ignoreCase = true)) {
            return "Google Sign-In blocked: APK signing key mismatch.\n" +
                "This APK SHA-1: $installedSha1\n" +
                "Expected Firebase SHA-1: $REGISTERED_DEBUG_SHA1\n" +
                "Rebuild using the project's debug.keystore.base64 (do not generate a new keystore), or add this SHA-1 to Firebase Console."
        }
        val detail = rawError?.trim().orEmpty()
        return when {
            detail.contains("28436") || detail.contains("blocked", ignoreCase = true) ->
                "Google Sign-In is temporarily rate-limited by Google Play Services after repeated attempts. Please wait a few minutes or clear Google Play Services cache and retry."
            detail.contains("[16]") || detail.contains("reauth", ignoreCase = true) ->
                "Google Play Services rejected sign-in ([16] Account reauth failed). Ensure this APK uses the registered Firebase signing key and your phone has an active Google account with updated Google Play Services."
            detail.isNotEmpty() ->
                "Google Sign-In failed: $detail"
            else ->
                "Google Sign-In could not open on this device. Please ensure Google Play Services is enabled and a Google account is signed in under phone Settings."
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
        } catch (_: GetCredentialCancellationException) {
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

        // Primary flow: explicit Sign in with Google button flow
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
            Log.w(TAG, "Primary Sign-In cancelled in ${elapsed}ms: $msg", e)
            if (!isPlayServicesSystemAbort(msg, elapsed)) {
                return GoogleSignInResult.Cancelled
            }
            msg
        } catch (e: NoCredentialException) {
            Log.w(TAG, "Primary Sign-In returned NoCredentialException; trying fallback picker", e)
            e.errorMessage?.toString() ?: e.message
        } catch (e: GetCredentialException) {
            Log.w(TAG, "Primary Sign-In failed (${e.type}); trying fallback picker", e)
            e.errorMessage?.toString() ?: e.message
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected primary sign-in error", e)
            return GoogleSignInResult.Error(buildDiagnosticError(resolvedContext, e.localizedMessage))
        }

        // Fallback flow: Google ID picker for all Google accounts on device (works around OEM/Play Services bottom-sheet quirks)
        val fallbackStartMs = SystemClock.elapsedRealtime()
        val fallbackOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(webClientId)
            .setAutoSelectEnabled(false)
            .build()
        val fallbackRequest = GetCredentialRequest.Builder()
            .addCredentialOption(fallbackOption)
            .build()

        return try {
            val response = credentialManager.getCredential(
                context = resolvedContext,
                request = fallbackRequest
            )
            exchangeGoogleCredentialForFirebase(response.credential)
        } catch (e: CancellationException) {
            throw e
        } catch (e: GetCredentialCancellationException) {
            val elapsed = SystemClock.elapsedRealtime() - fallbackStartMs
            val msg = e.errorMessage?.toString() ?: e.message.orEmpty()
            Log.w(TAG, "Fallback Sign-In cancelled in ${elapsed}ms: $msg", e)
            if (!isPlayServicesSystemAbort(msg, elapsed)) {
                GoogleSignInResult.Cancelled
            } else {
                GoogleSignInResult.Error(buildDiagnosticError(resolvedContext, msg.ifBlank { primaryFailureReason }))
            }
        } catch (e: NoCredentialException) {
            Log.w(TAG, "No Google accounts available on device", e)
            GoogleSignInResult.Error(
                "No Google account found on this device. Please sign in to a Google account in phone Settings and try again."
            )
        } catch (e: GetCredentialException) {
            Log.e(TAG, "Fallback Credential Manager sign-in failed", e)
            val msg = e.errorMessage?.toString() ?: e.localizedMessage ?: primaryFailureReason
            GoogleSignInResult.Error(buildDiagnosticError(resolvedContext, msg))
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected fallback sign-in error", e)
            GoogleSignInResult.Error(buildDiagnosticError(resolvedContext, e.localizedMessage ?: primaryFailureReason))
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

    suspend fun signOut(context: Context) {
        withContext(NonCancellable) {
            Firebase.auth.signOut()
            try {
                val credentialManager = CredentialManager.create(context)
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            } catch (e: Exception) {
                Log.w(TAG, "Failed to clear credential state on sign-out", e)
            }
        }
    }
}
