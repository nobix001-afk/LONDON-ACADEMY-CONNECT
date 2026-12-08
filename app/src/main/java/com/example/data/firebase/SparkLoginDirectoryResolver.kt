package com.example.data.firebase

import android.content.Context
import android.util.Log
import com.example.R
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import java.util.Locale

data class LoginDirectoryEntry(
    val portalUserId: String,
    val authEmail: String,
    val status: String
)

data class UsernameReservationLink(
    val portalUserId: String,
    val uid: String,
    val status: String,
    val activeAuthEmail: String?
)

sealed interface LoginDirectoryLookupResult {
    data class Found(val entry: LoginDirectoryEntry) : LoginDirectoryLookupResult
    data object NotFound : LoginDirectoryLookupResult
    data object PermissionDenied : LoginDirectoryLookupResult
    data class TransientFailure(val code: String) : LoginDirectoryLookupResult
}

data class PortalAuthSession(
    val uid: String,
    val email: String?,
    val isEmailVerified: Boolean = false
)

sealed interface PortalLoginOutcome {
    data class Success(
        val uid: String,
        val normalizedUsername: String,
        val usedLoginDirectory: Boolean,
        val isPermanentOwner: Boolean
    ) : PortalLoginOutcome

    data class Error(
        val message: String,
        val isCredentialFailure: Boolean = false
    ) : PortalLoginOutcome
}

class PortalAuthPortException(
    val errorCode: String,
    message: String = errorCode
) : Exception(message)

/**
 * Abstraction over Firestore exact-document lookups needed for Spark portal login.
 * Never lists or queries collections; never reads or writes passwords.
 */
interface PortalLoginDirectoryPort {
    suspend fun getLoginDirectoryEntry(portalUserId: String): LoginDirectoryLookupResult
    suspend fun getMemberByUid(uid: String): FirestoreAcademyMember?
    suspend fun getUsernameReservation(portalUserId: String): UsernameReservationLink?
}

/**
 * Abstraction over Firebase Auth email/password sign-in and sign-out for deterministic unit testing.
 */
interface PortalLoginAuthPort {
    suspend fun signInWithEmailAndPassword(email: String, password: String): PortalAuthSession
    suspend fun signOut()
}

private enum class ResolvedLoginSource {
    PERMANENT_OWNER,
    SPARK_DIRECTORY,
    LEGACY_FALLBACK
}

/**
 * Resolves a manually assigned portal username via `/academy/main/login_directory/{portalUserId}`
 * (with permanent OWNER protection and legacy fallback only when no directory document exists),
 * authenticates via Firebase Email/Password, and verifies active member + UID + directory binding
 * before allowing login to succeed.
 *
 * Security invariants:
 * - Normalizes username via trim + lowercase.
 * - Permanent Owner (`adminla000` / `nobix001@gmail.com`) never reads `login_directory`;
 *   legacy alias `ownerla000` is strictly rejected to prevent hijacking.
 * - Never displays or logs the private synthetic Auth email or password.
 * - Rejects inactive, suspended, superseded, or missing member accounts even if Auth succeeds,
 *   and signs out immediately on any verification failure.
 * - Trusts only server-stored `members/{uid}.role` (never infers role from department or profile).
 */
class SparkPortalLoginCoordinator(
    private val directoryPort: PortalLoginDirectoryPort,
    private val authPort: PortalLoginAuthPort,
    private val timeoutMs: Long = 15_000L
) {
    suspend fun signIn(
        rawPortalUserId: String,
        password: String
    ): PortalLoginOutcome {
        val cleanId = normalizeUsername(rawPortalUserId)
        if (cleanId.isEmpty() || password.isEmpty()) {
            return PortalLoginOutcome.Error(
                message = "Please enter both User ID and Password.",
                isCredentialFailure = false
            )
        }

        // 1. Permanent Admin Main Account protection:
        //    - adminla000 & nobix001@gmail.com authenticate directly against nobix001@gmail.com.
        //    - Legacy alias ownerla000 is strictly blocked from directory lookup and hijacking.
        if (cleanId == LEGACY_OWNER_USERNAME) {
            return PortalLoginOutcome.Error(
                message = "Wrong ID or password",
                isCredentialFailure = true
            )
        }

        val loginSource: ResolvedLoginSource
        val resolvedDirectoryEntry: LoginDirectoryEntry?
        val authEmail: String

        if (cleanId == PERMANENT_OWNER_USERNAME || cleanId == PERMANENT_OWNER_EMAIL) {
            loginSource = ResolvedLoginSource.PERMANENT_OWNER
            resolvedDirectoryEntry = null
            authEmail = PERMANENT_OWNER_EMAIL
        } else if (SparkInvitationPolicy.validatePortalUserId(cleanId) == null) {
            val lookup = try {
                withTimeout(timeoutMs) {
                    directoryPort.getLoginDirectoryEntry(cleanId)
                }
            } catch (_: TimeoutCancellationException) {
                return PortalLoginOutcome.Error(
                    message = "Sign-in timed out after 15 seconds. Please check your internet connection and try again.",
                    isCredentialFailure = false
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                return PortalLoginOutcome.Error(
                    message = "Network error. Please check your internet connection and try again.",
                    isCredentialFailure = false
                )
            }

            when (lookup) {
                is LoginDirectoryLookupResult.Found -> {
                    val entry = lookup.entry
                    if (entry.portalUserId != cleanId ||
                        !SparkInvitationPolicy.isValidSyntheticAuthEmail(entry.authEmail, cleanId)
                    ) {
                        return PortalLoginOutcome.Error(
                            message = "Access denied. Contact your Admin.",
                            isCredentialFailure = false
                        )
                    }
                    if (!entry.status.equals("ACTIVE", ignoreCase = true)) {
                        return PortalLoginOutcome.Error(
                            message = "Access denied. Contact your Admin.",
                            isCredentialFailure = false
                        )
                    }
                    loginSource = ResolvedLoginSource.SPARK_DIRECTORY
                    resolvedDirectoryEntry = entry
                    authEmail = entry.authEmail
                }
                LoginDirectoryLookupResult.NotFound,
                LoginDirectoryLookupResult.PermissionDenied -> {
                    // Legacy fallback ONLY when no login_directory document exists
                    loginSource = ResolvedLoginSource.LEGACY_FALLBACK
                    resolvedDirectoryEntry = null
                    authEmail = resolvePortalLoginEmail(cleanId)
                }
                is LoginDirectoryLookupResult.TransientFailure -> {
                    return PortalLoginOutcome.Error(
                        message = "Network error. Please check your internet connection and try again.",
                        isCredentialFailure = false
                    )
                }
            }
        } else {
            // Non-directory legacy identifier format (e.g. direct email) -> legacy fallback only
            loginSource = ResolvedLoginSource.LEGACY_FALLBACK
            resolvedDirectoryEntry = null
            authEmail = resolvePortalLoginEmail(cleanId)
        }

        // 2. Firebase Authentication sign-in with resolved email and user's personal password
        val authSession = try {
            withTimeout(timeoutMs) {
                authPort.signInWithEmailAndPassword(authEmail, password)
            }
        } catch (_: TimeoutCancellationException) {
            return PortalLoginOutcome.Error(
                message = "Sign-in timed out after 15 seconds. Please check your internet connection and try again.",
                isCredentialFailure = false
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: PortalAuthPortException) {
            val mapped = GoogleAuthManager.mapPortalSignInAuthError(
                errorCode = e.errorCode,
                rawMessage = e.message,
                password = password,
                authEmail = authEmail
            )
            return PortalLoginOutcome.Error(mapped.message, mapped.isCredentialFailure)
        } catch (e: FirebaseAuthInvalidUserException) {
            val mapped = GoogleAuthManager.mapPortalSignInAuthError(
                errorCode = e.errorCode,
                rawMessage = e.message,
                password = password,
                authEmail = authEmail
            )
            return PortalLoginOutcome.Error(mapped.message, mapped.isCredentialFailure)
        } catch (e: FirebaseAuthInvalidCredentialsException) {
            val mapped = GoogleAuthManager.mapPortalSignInAuthError(
                errorCode = e.errorCode,
                rawMessage = e.message,
                password = password,
                authEmail = authEmail
            )
            return PortalLoginOutcome.Error(mapped.message, mapped.isCredentialFailure)
        } catch (e: FirebaseAuthException) {
            val mapped = GoogleAuthManager.mapPortalSignInAuthError(
                errorCode = e.errorCode,
                rawMessage = e.message,
                password = password,
                authEmail = authEmail
            )
            return PortalLoginOutcome.Error(mapped.message, mapped.isCredentialFailure)
        } catch (_: Throwable) {
            return PortalLoginOutcome.Error(
                message = "Sign-in failed. Please check your connection and try again.",
                isCredentialFailure = false
            )
        }

        // 3. Post-Auth Server-Verified Member + UID + Directory Binding
        val member = try {
            withTimeout(timeoutMs) {
                directoryPort.getMemberByUid(authSession.uid)
            }
        } catch (_: TimeoutCancellationException) {
            runCatching { authPort.signOut() }
            return PortalLoginOutcome.Error(
                message = "Account verification timed out. Please check your internet connection and try again.",
                isCredentialFailure = false
            )
        } catch (e: CancellationException) {
            runCatching { authPort.signOut() }
            throw e
        } catch (_: Throwable) {
            runCatching { authPort.signOut() }
            return PortalLoginOutcome.Error(
                message = "Unable to verify account status. Please try again.",
                isCredentialFailure = false
            )
        }

        val sessionEmailLower = normalizeUsername(authSession.email.orEmpty())

        if (member == null) {
            // Permanent Owner first-sign-in bootstrap is allowed ONLY for verified nobix001@gmail.com
            if (loginSource == ResolvedLoginSource.PERMANENT_OWNER &&
                sessionEmailLower == PERMANENT_OWNER_EMAIL &&
                authSession.isEmailVerified
            ) {
                return PortalLoginOutcome.Success(
                    uid = authSession.uid,
                    normalizedUsername = PERMANENT_OWNER_USERNAME,
                    usedLoginDirectory = false,
                    isPermanentOwner = true
                )
            }
            return rejectAndSignOut()
        }

        // Verify UID matches exact authenticated Firebase Auth UID
        if (member.uid != authSession.uid) {
            return rejectAndSignOut()
        }

        // Verify role is strictly one of the trusted server roles (never inferred from department)
        if (member.role !in FirestoreAcademyMember.VALID_ROLES) {
            return rejectAndSignOut()
        }

        // Verify permanent Owner isolation
        if (loginSource == ResolvedLoginSource.PERMANENT_OWNER) {
            if (!member.isPermanentOwnerAccount ||
                member.role != "OWNER" ||
                sessionEmailLower != PERMANENT_OWNER_EMAIL
            ) {
                return rejectAndSignOut()
            }
            return PortalLoginOutcome.Success(
                uid = authSession.uid,
                normalizedUsername = PERMANENT_OWNER_USERNAME,
                usedLoginDirectory = false,
                isPermanentOwner = true
            )
        }

        // Non-owner username can NEVER land on the permanent Owner member document
        if (member.isPermanentOwnerAccount || member.role == "OWNER") {
            return rejectAndSignOut()
        }

        // Reject inactive, suspended, or superseded member accounts even if Auth succeeded
        if (!member.isAccountUsable()) {
            return rejectAndSignOut()
        }

        if (loginSource == ResolvedLoginSource.SPARK_DIRECTORY) {
            val entry = resolvedDirectoryEntry ?: return rejectAndSignOut()
            // Verify authenticated user & active member match the login_directory mapping exactly
            if (member.portalUserId != cleanId ||
                member.email != entry.authEmail ||
                sessionEmailLower != entry.authEmail
            ) {
                return rejectAndSignOut()
            }

            // Double-check username_reservations/{portalUserId} UID binding (only readable when uid matches!)
            val reservation = try {
                withTimeout(timeoutMs) {
                    directoryPort.getUsernameReservation(cleanId)
                }
            } catch (e: CancellationException) {
                runCatching { authPort.signOut() }
                throw e
            } catch (_: Throwable) {
                null
            }

            if (reservation == null ||
                reservation.portalUserId != cleanId ||
                reservation.uid != authSession.uid ||
                !reservation.status.equals("CLAIMED", ignoreCase = true) ||
                reservation.activeAuthEmail != entry.authEmail
            ) {
                return rejectAndSignOut()
            }

            return PortalLoginOutcome.Success(
                uid = authSession.uid,
                normalizedUsername = cleanId,
                usedLoginDirectory = true,
                isPermanentOwner = false
            )
        }

        // Legacy fallback verification: reject mismatched portalUserId/email or migrated accounts
        if (member.portalUserId.isNotBlank() && member.portalUserId != cleanId) {
            return rejectAndSignOut()
        }
        if (member.email.isNotBlank() && sessionEmailLower.isNotBlank() && member.email != sessionEmailLower) {
            return rejectAndSignOut()
        }

        return PortalLoginOutcome.Success(
            uid = authSession.uid,
            normalizedUsername = cleanId,
            usedLoginDirectory = false,
            isPermanentOwner = false
        )
    }

    private suspend fun rejectAndSignOut(): PortalLoginOutcome.Error {
        runCatching { authPort.signOut() }
        return PortalLoginOutcome.Error(
            message = "Access denied. Contact your Admin.",
            isCredentialFailure = false
        )
    }
}

/**
 * Production Firestore/Auth ports for [SparkPortalLoginCoordinator].
 * Uses exact document reads on the named academy Firestore database. Never logs synthetic emails.
 */
internal class FirebasePortalLoginDirectoryPort(
    private val db: FirebaseFirestore
) : PortalLoginDirectoryPort {

    companion object {
        private const val TAG = "SparkLoginDirectory"
    }

    private fun academyMainDoc() = db.collection("academy").document("main")
    private fun loginDirectoryDoc(portalUserId: String) =
        academyMainDoc().collection("login_directory").document(portalUserId)
    private fun memberDoc(uid: String) =
        academyMainDoc().collection("members").document(uid)
    private fun reservationDoc(portalUserId: String) =
        academyMainDoc().collection("username_reservations").document(portalUserId)

    private suspend fun getPreferServer(ref: DocumentReference): DocumentSnapshot {
        return try {
            ref.get(Source.SERVER).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseFirestoreException) {
            if (e.code == FirebaseFirestoreException.Code.UNAVAILABLE) {
                ref.get().await()
            } else {
                throw e
            }
        }
    }

    override suspend fun getLoginDirectoryEntry(portalUserId: String): LoginDirectoryLookupResult {
        return try {
            val snap = getPreferServer(loginDirectoryDoc(portalUserId))
            if (!snap.exists()) {
                return LoginDirectoryLookupResult.NotFound
            }
            val docUsername = normalizeUsername((snap.get("portalUserId") as? String).orEmpty())
            val authEmail = normalizeUsername((snap.get("authEmail") as? String).orEmpty())
            val status = (snap.get("status") as? String)?.trim()?.uppercase(Locale.ROOT).orEmpty()
            LoginDirectoryLookupResult.Found(
                LoginDirectoryEntry(
                    portalUserId = docUsername,
                    authEmail = authEmail,
                    status = status
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseFirestoreException) {
            Log.w(TAG, "Login directory lookup failed (code=${e.code.name})")
            when (e.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                    LoginDirectoryLookupResult.PermissionDenied
                else ->
                    LoginDirectoryLookupResult.TransientFailure(e.code.name)
            }
        }
    }

    override suspend fun getMemberByUid(uid: String): FirestoreAcademyMember? {
        val snap = getPreferServer(memberDoc(uid))
        return FirestoreAcademyMember.fromSnapshot(snap)
    }

    override suspend fun getUsernameReservation(portalUserId: String): UsernameReservationLink? {
        return try {
            val snap = getPreferServer(reservationDoc(portalUserId))
            if (!snap.exists()) return null
            UsernameReservationLink(
                portalUserId = normalizeUsername((snap.get("portalUserId") as? String).orEmpty()),
                uid = (snap.get("uid") as? String)?.trim().orEmpty(),
                status = (snap.get("status") as? String)?.trim()?.uppercase(Locale.ROOT).orEmpty(),
                activeAuthEmail = (snap.get("activeAuthEmail") as? String)?.let { normalizeUsername(it) }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseFirestoreException) {
            Log.w(TAG, "Username reservation verification denied/failed (code=${e.code.name})")
            null
        }
    }
}

internal class FirebasePortalLoginAuthPort(
    private val auth: FirebaseAuth = Firebase.auth
) : PortalLoginAuthPort {
    override suspend fun signInWithEmailAndPassword(email: String, password: String): PortalAuthSession {
        val result = auth.signInWithEmailAndPassword(email, password).await()
        val user = result.user ?: throw PortalAuthPortException("ERROR_INVALID_CREDENTIAL")
        return PortalAuthSession(
            uid = user.uid,
            email = user.email,
            isEmailVerified = user.isEmailVerified
        )
    }

    override suspend fun signOut() {
        auth.signOut()
    }
}

internal fun resolvePortalFirestore(context: Context?): FirebaseFirestore {
    val dbId = if (context != null) {
        runCatching {
            context.applicationContext.getString(R.string.firestore_database_id).trim()
        }.getOrDefault("")
    } else {
        ""
    }
    return if (dbId.isNotEmpty()) {
        FirebaseFirestore.getInstance(dbId)
    } else {
        FirebaseFirestore.getInstance()
    }
}
