package com.example.data.firebase

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.R
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import java.util.Locale

private val ALLOWED_ACTIVATION_ROLES = setOf("ADMIN", "SUB_ADMIN", "TEACHER", "STAFF", "STUDENT")

/**
 * Pure policy, fragment-only token parser, password validator, error sanitizer, and
 * Phase 1 Firestore payload builders for Spark invitation activation.
 */
object SparkActivationPolicy {

    /**
     * Extracts and validates the secret invitation token strictly from a URL fragment (`#t=TOKEN`).
     * Never accepts tokens placed in URL query strings (`?t=...`).
     */
    fun extractTokenFromFragment(rawFragment: String?): String? {
        if (rawFragment.isNullOrBlank()) return null
        val cleaned = rawFragment.trim().removePrefix("#")
        if (cleaned.isEmpty()) return null
        val pairs = cleaned.split("&")
        for (pair in pairs) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val key = pair.substring(0, eq).trim()
            if (key == "t") {
                val candidate = pair.substring(eq + 1).trim()
                return candidate.takeIf { SparkInvitationPolicy.isValidInviteToken(it) }
            }
        }
        return null
    }

    /**
     * Extracts a valid token from an Android deep-link [Uri] strictly from its fragment (`#t=TOKEN`).
     * Ignores query parameters completely.
     */
    fun extractTokenFromUri(uri: Uri?): String? {
        if (uri == null) return null
        return extractTokenFromFragment(uri.encodedFragment ?: uri.fragment)
    }

    /**
     * Extracts a valid token from user-pasted activation input:
     * - Full activation URL with `#t=TOKEN` fragment (rejects `?t=...` query-only URLs)
     * - Or a raw pasted secret token (`^[A-Za-z0-9_-]{32,128}$`)
     */
    fun extractTokenFromActivationInput(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        val hashIdx = trimmed.indexOf('#')
        if (hashIdx >= 0) {
            return extractTokenFromFragment(trimmed.substring(hashIdx + 1))
        }

        // Explicitly reject URLs without a fragment (e.g., query-string ?t=...)
        if (trimmed.contains("://") || trimmed.contains("?") || trimmed.contains("/")) {
            return null
        }

        return trimmed.takeIf { SparkInvitationPolicy.isValidInviteToken(it) }
    }

    /**
     * Enforces Firebase Auth and academy strong password requirements.
     * Never permits a shared/default password.
     */
    fun validateActivationPassword(newPassword: String, confirmPassword: String): String? {
        return GoogleAuthManager.validateFirstLoginNewPassword(newPassword, confirmPassword)
    }

    /**
     * Validates that a loaded invitation document is eligible for activation.
     * Returns an error message or `null` if valid.
     */
    fun validateInvitationForActivation(
        invitation: FirestoreAccountInvitation?,
        expectedToken: String,
        nowMillis: Long = System.currentTimeMillis()
    ): String? {
        if (invitation == null) {
            return "This invitation link is invalid, expired, revoked, or has already been used."
        }
        if (!SparkInvitationPolicy.isValidInviteToken(expectedToken) || invitation.token != expectedToken) {
            return "This invitation link is invalid."
        }
        when (invitation.status) {
            SPARK_INVITE_STATUS_CLAIMED -> return "This invitation has already been used."
            SPARK_INVITE_STATUS_REVOKED -> return "This invitation has been revoked by an administrator."
            SPARK_INVITE_STATUS_PENDING -> Unit
            else -> return "This invitation is no longer active."
        }
        if (invitation.expiresAtMillis <= 0L || nowMillis >= invitation.expiresAtMillis) {
            return "This invitation has expired. Ask your administrator for a new invitation."
        }
        if (invitation.role !in ALLOWED_ACTIVATION_ROLES) {
            return "This invitation contains an unsupported role."
        }
        if (SparkInvitationPolicy.validatePortalUserId(invitation.portalUserId) != null) {
            return "This invitation contains an invalid or reserved username."
        }
        if (!SparkInvitationPolicy.isValidSyntheticAuthEmail(invitation.authEmail, invitation.portalUserId)) {
            return "This invitation is malformed and cannot be activated."
        }
        if (invitation.displayName.isBlank()) {
            return "This invitation is missing member details."
        }
        if (invitation.inviteType != SPARK_INVITE_TYPE_NEW_ACCOUNT &&
            invitation.inviteType != SPARK_INVITE_TYPE_RECOVERY
        ) {
            return "Unsupported invitation type."
        }
        if (invitation.inviteType == SPARK_INVITE_TYPE_RECOVERY &&
            invitation.targetPreviousUid.isNullOrBlank()
        ) {
            return "This recovery invitation is malformed and cannot be activated."
        }
        return null
    }

    /**
     * Returns true for transient Firestore errors where keeping the newly created Auth session
     * for a safe retry (without duplicate Auth creation) is appropriate.
     */
    fun isTransientFirestoreCode(code: String?): Boolean {
        return when (code?.trim()?.uppercase(Locale.ROOT)) {
            "UNAVAILABLE",
            "DEADLINE_EXCEEDED",
            "ABORTED",
            "RESOURCE_EXHAUSTED",
            "INTERNAL" -> true
            else -> false
        }
    }

    /**
     * Maps Firebase Auth / Firestore error codes to safe, non-leaky messages.
     * Guarantees synthetic Auth email, token, and internal domain never appear in output.
     */
    fun sanitizeErrorMessage(
        errorCode: String?,
        fallback: String = "Unable to activate account. Please try again."
    ): String {
        val normalized = errorCode?.trim()?.uppercase(Locale.ROOT).orEmpty()
        return when (normalized) {
            "ERROR_WEAK_PASSWORD", "AUTH/WEAK-PASSWORD" ->
                "Password is too weak. Choose at least 8 characters with letters and numbers."
            "ERROR_OPERATION_NOT_ALLOWED", "AUTH/OPERATION-NOT-ALLOWED" ->
                "Account activation is currently disabled on the authentication server. Ask your administrator to enable Email/Password sign-up in Firebase Console."
            "ERROR_NETWORK_REQUEST_FAILED", "AUTH/NETWORK-REQUEST-FAILED", "UNAVAILABLE" ->
                "Network error while contacting the server. Check your connection and try again."
            "DEADLINE_EXCEEDED" ->
                "The server request timed out. Tap Retry Activation to complete setup."
            "ERROR_TOO_MANY_REQUESTS", "AUTH/TOO-MANY-REQUESTS" ->
                "Too many attempts. Please wait a moment and try again."
            "ERROR_EMAIL_ALREADY_IN_USE", "AUTH/EMAIL-ALREADY-IN-USE" ->
                "This invitation has already been used or is being activated in another session."
            "PERMISSION_DENIED", "FAILED_PRECONDITION" ->
                "This invitation is invalid, expired, revoked, or has already been claimed."
            else -> fallback
        }
    }

    /**
     * Strips any accidental secret strings from text before display or logging.
     */
    fun scrubSensitiveStrings(
        text: String,
        secrets: Collection<String>
    ): String {
        var sanitized = text
        for (secret in secrets) {
            if (secret.length >= 6) {
                sanitized = sanitized.replace(secret, "[REDACTED]", ignoreCase = true)
            }
        }
        sanitized = sanitized.replace(SYNTHETIC_EMAIL_DOMAIN, "[REDACTED]", ignoreCase = true)
        return sanitized
    }

    /**
     * Builds the exact `/academy/main/account_invitations/{token}` claim payload matching Phase 1 rules.
     */
    fun buildClaimInvitationPayload(uid: String): Map<String, Any> = linkedMapOf(
        "status" to SPARK_INVITE_STATUS_CLAIMED,
        "claimedByUid" to uid,
        "claimedAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp()
    )

    /**
     * Builds the exact `/academy/main/members/{uid}` creation payload strictly from the Firestore
     * invitation document (never allowing invitee role, permission, or username overrides).
     */
    fun buildActivationMemberPayload(
        invitation: FirestoreAccountInvitation,
        uid: String
    ): Map<String, Any?> {
        val map = linkedMapOf<String, Any?>(
            "uid" to uid,
            "role" to invitation.role,
            "isActive" to true,
            "accountStatus" to "ACTIVE",
            "mustChangePassword" to false,
            "email" to invitation.authEmail,
            "portalUserId" to invitation.portalUserId,
            "displayName" to invitation.displayName,
            "linkedEntityType" to invitation.linkedEntityType,
            "linkedEntityId" to invitation.linkedEntityId,
            "permissions" to invitation.permissions,
            "invitationToken" to invitation.token,
            "createdByUid" to invitation.createdByUid,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        if (invitation.inviteType == SPARK_INVITE_TYPE_RECOVERY && !invitation.targetPreviousUid.isNullOrBlank()) {
            map["recoveredFromUid"] = invitation.targetPreviousUid
        }
        return map
    }

    /**
     * Builds the exact `/academy/main/username_reservations/{portalUserId}` claim update payload.
     */
    fun buildClaimReservationPayload(
        invitation: FirestoreAccountInvitation,
        uid: String
    ): Map<String, Any?> {
        return if (invitation.inviteType == SPARK_INVITE_TYPE_RECOVERY) {
            linkedMapOf(
                "uid" to uid,
                "previousUid" to invitation.targetPreviousUid,
                "activeAuthEmail" to invitation.authEmail,
                "invitationToken" to invitation.token,
                "pendingRecoveryToken" to null,
                "claimedAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
        } else {
            linkedMapOf(
                "status" to SPARK_INVITE_STATUS_CLAIMED,
                "uid" to uid,
                "activeAuthEmail" to invitation.authEmail,
                "claimedAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
        }
    }

    /**
     * Builds the exact `/academy/main/login_directory/{portalUserId}` payload.
     */
    fun buildLoginDirectoryPayload(invitation: FirestoreAccountInvitation): Map<String, Any> = linkedMapOf(
        "portalUserId" to invitation.portalUserId,
        "authEmail" to invitation.authEmail,
        "status" to "ACTIVE",
        "updatedAt" to FieldValue.serverTimestamp()
    )

    /**
     * Builds the exact `/academy/main/employees/{employeeId}` atomic link update payload.
     */
    fun buildLinkedEmployeePayload(uid: String): Map<String, Any> = linkedMapOf(
        "authUid" to uid,
        "updatedAt" to FieldValue.serverTimestamp()
    )

    /**
     * Builds the exact `/academy/main/students/{studentId}` atomic link update payload.
     */
    fun buildLinkedStudentPayload(
        uid: String,
        portalUserId: String
    ): Map<String, Any> = linkedMapOf(
        "portalAuthUid" to uid,
        "portalUserId" to portalUserId,
        "updatedAt" to FieldValue.serverTimestamp()
    )

    /**
     * Builds the exact `/academy/main/members/{previousUid}` supersede update payload for RECOVERY.
     */
    fun buildSupersedeOldMemberPayload(newUid: String): Map<String, Any> = linkedMapOf(
        "isActive" to false,
        "accountStatus" to "SUPERSEDED",
        "supersededByUid" to newUid,
        "updatedAt" to FieldValue.serverTimestamp()
    )
}

sealed interface SparkActivationLookupResult {
    data class Valid(val invitation: FirestoreAccountInvitation) : SparkActivationLookupResult
    data class InvalidOrUnavailable(val message: String) : SparkActivationLookupResult
}

sealed interface SparkActivationOutcome {
    data class Success(
        val portalUserId: String,
        val displayName: String,
        val role: String,
        val idempotent: Boolean = false
    ) : SparkActivationOutcome

    data class RetryableFirestoreFailure(
        val message: String
    ) : SparkActivationOutcome

    data class Error(
        val message: String,
        val compensated: Boolean = false
    ) : SparkActivationOutcome
}

data class ActivationAuthUser(
    val uid: String,
    val email: String?
)

class ActivationPortException(
    val code: String,
    message: String = code
) : Exception(message)

/**
 * Abstraction over Firebase Auth operations for deterministic unit testing of
 * idempotent retry, concurrent claim, and Auth-created-but-Firestore-failed compensation.
 */
interface SparkActivationAuthPort {
    fun currentUser(): ActivationAuthUser?
    suspend fun signOut()
    suspend fun createUserWithEmailAndPassword(email: String, password: String): ActivationAuthUser
    suspend fun signInWithEmailAndPassword(email: String, password: String): ActivationAuthUser
    suspend fun deleteCurrentUser()
}

/**
 * Abstraction over Firestore activation batch & member existence check.
 */
interface SparkActivationFirestorePort {
    suspend fun hasActiveMemberDoc(uid: String, expectedPortalUserId: String): Boolean
    suspend fun commitActivationBatch(invitation: FirestoreAccountInvitation, uid: String)
}

/**
 * Coordinates the idempotent, compensation-safe Spark invitation activation state machine.
 */
class SparkActivationCoordinator(
    private val authPort: SparkActivationAuthPort,
    private val firestorePort: SparkActivationFirestorePort,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) {
    suspend fun activate(
        invitation: FirestoreAccountInvitation,
        newPassword: String,
        confirmPassword: String
    ): SparkActivationOutcome {
        val invError = SparkActivationPolicy.validateInvitationForActivation(
            invitation = invitation,
            expectedToken = invitation.token,
            nowMillis = clockMillis()
        )
        if (invError != null) {
            return SparkActivationOutcome.Error(message = invError)
        }

        val passwordError = SparkActivationPolicy.validateActivationPassword(newPassword, confirmPassword)
        if (passwordError != null) {
            return SparkActivationOutcome.Error(message = passwordError)
        }

        var uid: String
        var ownsUnactivatedAuthUser = false

        val existingUser = authPort.currentUser()
        if (existingUser != null &&
            existingUser.email?.trim()?.equals(invitation.authEmail, ignoreCase = true) == true
        ) {
            // Reusing Auth user created on an earlier attempt whose Firestore commit failed transiently
            uid = existingUser.uid
            val alreadyActive = runCatching {
                firestorePort.hasActiveMemberDoc(uid, invitation.portalUserId)
            }.getOrDefault(false)
            if (alreadyActive) {
                return SparkActivationOutcome.Success(
                    portalUserId = invitation.portalUserId,
                    displayName = invitation.displayName.trim(),
                    role = invitation.role,
                    idempotent = true
                )
            }
            ownsUnactivatedAuthUser = true
        } else {
            if (existingUser != null) {
                runCatching { authPort.signOut() }
            }
            try {
                val created = authPort.createUserWithEmailAndPassword(invitation.authEmail, newPassword)
                uid = created.uid
                ownsUnactivatedAuthUser = true
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val code = extractCode(t)
                if (code == "ERROR_EMAIL_ALREADY_IN_USE" || code == "AUTH/EMAIL-ALREADY-IN-USE") {
                    try {
                        val signedIn = authPort.signInWithEmailAndPassword(invitation.authEmail, newPassword)
                        uid = signedIn.uid
                        if (firestorePort.hasActiveMemberDoc(uid, invitation.portalUserId)) {
                            return SparkActivationOutcome.Success(
                                portalUserId = invitation.portalUserId,
                                displayName = invitation.displayName.trim(),
                                role = invitation.role,
                                idempotent = true
                            )
                        }
                        ownsUnactivatedAuthUser = true
                    } catch (signInCancel: CancellationException) {
                        throw signInCancel
                    } catch (_: Throwable) {
                        return SparkActivationOutcome.Error(
                            message = "This invitation has already been used or is being activated in another session. Contact your administrator if you need a new invitation."
                        )
                    }
                } else {
                    return SparkActivationOutcome.Error(
                        message = SparkActivationPolicy.sanitizeErrorMessage(code)
                    )
                }
            }
        }

        var lastCommitError: Throwable? = null
        for (attempt in 0..1) {
            try {
                firestorePort.commitActivationBatch(invitation, uid)
                return SparkActivationOutcome.Success(
                    portalUserId = invitation.portalUserId,
                    displayName = invitation.displayName.trim(),
                    role = invitation.role,
                    idempotent = false
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                lastCommitError = t
                val alreadyActive = runCatching {
                    firestorePort.hasActiveMemberDoc(uid, invitation.portalUserId)
                }.getOrDefault(false)
                if (alreadyActive) {
                    return SparkActivationOutcome.Success(
                        portalUserId = invitation.portalUserId,
                        displayName = invitation.displayName.trim(),
                        role = invitation.role,
                        idempotent = true
                    )
                }
                val code = extractCode(t)
                if (SparkActivationPolicy.isTransientFirestoreCode(code) && attempt == 0) {
                    continue
                }
                break
            }
        }

        val finalCode = extractCode(lastCommitError)
        if (SparkActivationPolicy.isTransientFirestoreCode(finalCode)) {
            return SparkActivationOutcome.RetryableFirestoreFailure(
                message = "Your credentials were prepared, but the network dropped before activation finished. Tap Retry Activation to finish without creating a duplicate account, or Cancel to clean up."
            )
        }

        var compensated = false
        if (ownsUnactivatedAuthUser) {
            val confirmedActiveMember = runCatching {
                firestorePort.hasActiveMemberDoc(uid, invitation.portalUserId)
            }.getOrDefault(false)
            if (!confirmedActiveMember) {
                compensated = runCatching {
                    authPort.deleteCurrentUser()
                    true
                }.getOrDefault(false)
            }
        }
        runCatching { authPort.signOut() }

        return SparkActivationOutcome.Error(
            message = SparkActivationPolicy.sanitizeErrorMessage(
                errorCode = finalCode,
                fallback = "This invitation could not be activated. It may have expired, been revoked, or already been claimed."
            ),
            compensated = compensated
        )
    }

    /**
     * Safely cleans up an incomplete activation if the invitee cancels after a transient Firestore failure.
     * Only deletes the Auth user if it matches this invitation's synthetic email and has no active member doc.
     */
    suspend fun cancelIncompleteActivation(invitation: FirestoreAccountInvitation): Boolean {
        val current = authPort.currentUser() ?: return false
        if (!current.email.equals(invitation.authEmail, ignoreCase = true)) {
            return false
        }
        val alreadyMember = runCatching {
            firestorePort.hasActiveMemberDoc(current.uid, invitation.portalUserId)
        }.getOrDefault(false)
        if (alreadyMember) {
            return false
        }
        val deleted = runCatching {
            authPort.deleteCurrentUser()
            true
        }.getOrDefault(false)
        runCatching { authPort.signOut() }
        return deleted
    }

    private fun extractCode(t: Throwable?): String? {
        if (t == null) return null
        val seq = generateSequence(t) { it.cause }
        seq.filterIsInstance<ActivationPortException>().firstOrNull()?.let { return it.code }
        seq.filterIsInstance<FirebaseAuthException>().firstOrNull()?.let { return it.errorCode }
        seq.filterIsInstance<FirebaseFirestoreException>().firstOrNull()?.let { return it.code.name }
        return null
    }
}

/**
 * Production Android repository implementing exact-token Spark invitation lookup and atomic activation.
 */
class SparkActivationRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        private const val TAG = "SparkActivationRepo"
    }

    constructor(context: Context) : this(
        db = resolveActivationFirestore(context)
    )

    private fun academyMainDoc() = db.collection("academy").document("main")
    private fun invitationDoc(token: String) = academyMainDoc().collection("account_invitations").document(token)
    private fun memberDoc(uid: String) = academyMainDoc().collection("members").document(uid)
    private fun reservationDoc(portalUserId: String) =
        academyMainDoc().collection("username_reservations").document(portalUserId)
    private fun loginDirectoryDoc(portalUserId: String) =
        academyMainDoc().collection("login_directory").document(portalUserId)
    private fun employeeDoc(employeeId: String) = academyMainDoc().collection("employees").document(employeeId)
    private fun studentDoc(studentId: String) = academyMainDoc().collection("students").document(studentId)

    private val coordinator = SparkActivationCoordinator(
        authPort = object : SparkActivationAuthPort {
            override fun currentUser(): ActivationAuthUser? {
                val u = auth.currentUser ?: return null
                return ActivationAuthUser(uid = u.uid, email = u.email)
            }

            override suspend fun signOut() {
                auth.signOut()
            }

            override suspend fun createUserWithEmailAndPassword(
                email: String,
                password: String
            ): ActivationAuthUser {
                val result = auth.createUserWithEmailAndPassword(email, password).await()
                val user = result.user ?: throw ActivationPortException("UNKNOWN", "Auth user missing")
                return ActivationAuthUser(uid = user.uid, email = user.email)
            }

            override suspend fun signInWithEmailAndPassword(
                email: String,
                password: String
            ): ActivationAuthUser {
                val result = auth.signInWithEmailAndPassword(email, password).await()
                val user = result.user ?: throw ActivationPortException("UNKNOWN", "Auth user missing")
                return ActivationAuthUser(uid = user.uid, email = user.email)
            }

            override suspend fun deleteCurrentUser() {
                auth.currentUser?.delete()?.await()
            }
        },
        firestorePort = object : SparkActivationFirestorePort {
            override suspend fun hasActiveMemberDoc(uid: String, expectedPortalUserId: String): Boolean {
                val snap = getDocumentPreferServer(memberDoc(uid))
                if (!snap.exists()) return false
                val portalUserId = snap.getString("portalUserId")?.trim()?.lowercase(Locale.ROOT)
                val isActive = snap.getBoolean("isActive") == true
                return isActive && portalUserId == expectedPortalUserId
            }

            override suspend fun commitActivationBatch(invitation: FirestoreAccountInvitation, uid: String) {
                val batch = db.batch()
                batch.update(
                    invitationDoc(invitation.token),
                    SparkActivationPolicy.buildClaimInvitationPayload(uid)
                )
                batch.set(
                    memberDoc(uid),
                    SparkActivationPolicy.buildActivationMemberPayload(invitation, uid)
                )
                batch.update(
                    reservationDoc(invitation.portalUserId),
                    SparkActivationPolicy.buildClaimReservationPayload(invitation, uid)
                )
                // Use `set` for both NEW_ACCOUNT and RECOVERY: triggers `create` if missing (including legacy recovery)
                // and `update` if already present, matching Phase 1 login_directory rules in both cases.
                batch.set(
                    loginDirectoryDoc(invitation.portalUserId),
                    SparkActivationPolicy.buildLoginDirectoryPayload(invitation)
                )

                if (invitation.linkedEntityType == "EMPLOYEE" && !invitation.linkedEntityId.isNullOrBlank()) {
                    batch.update(
                        employeeDoc(invitation.linkedEntityId),
                        SparkActivationPolicy.buildLinkedEmployeePayload(uid)
                    )
                } else if (invitation.linkedEntityType == "STUDENT" && !invitation.linkedEntityId.isNullOrBlank()) {
                    batch.update(
                        studentDoc(invitation.linkedEntityId),
                        SparkActivationPolicy.buildLinkedStudentPayload(uid, invitation.portalUserId)
                    )
                }

                if (invitation.inviteType == SPARK_INVITE_TYPE_RECOVERY &&
                    !invitation.targetPreviousUid.isNullOrBlank()
                ) {
                    batch.update(
                        memberDoc(invitation.targetPreviousUid),
                        SparkActivationPolicy.buildSupersedeOldMemberPayload(uid)
                    )
                }

                batch.commit().await()
            }
        },
        clockMillis = clockMillis
    )

    private suspend fun getDocumentPreferServer(docRef: DocumentReference): DocumentSnapshot {
        return try {
            docRef.get(Source.SERVER).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseFirestoreException) {
            if (e.code == FirebaseFirestoreException.Code.UNAVAILABLE) {
                docRef.get().await()
            } else {
                throw e
            }
        }
    }

    /**
     * Performs an exact-document bearer-token lookup on `academy/main/account_invitations/{token}`.
     * Never lists or queries the collection. Never logs the token or synthetic email.
     */
    suspend fun lookupPendingInvitation(rawToken: String): SparkActivationLookupResult {
        val token = rawToken.trim()
        if (!SparkInvitationPolicy.isValidInviteToken(token)) {
            return SparkActivationLookupResult.InvalidOrUnavailable(
                "This activation link or code is invalid. Please paste the full single-use link sent by your administrator."
            )
        }

        return try {
            val snap = getDocumentPreferServer(invitationDoc(token))
            val invitation = FirestoreAccountInvitation.fromSnapshot(snap)
            val validationError = SparkActivationPolicy.validateInvitationForActivation(
                invitation = invitation,
                expectedToken = token,
                nowMillis = clockMillis()
            )
            if (validationError != null || invitation == null) {
                SparkActivationLookupResult.InvalidOrUnavailable(
                    validationError ?: "This invitation link is invalid, expired, revoked, or has already been used."
                )
            } else {
                SparkActivationLookupResult.Valid(invitation)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val fsCode = generateSequence(t) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()?.code?.name
            Log.w(TAG, "Invitation lookup failed (code=${fsCode ?: t.javaClass.simpleName})")
            SparkActivationLookupResult.InvalidOrUnavailable(
                SparkActivationPolicy.sanitizeErrorMessage(
                    errorCode = fsCode,
                    fallback = "This invitation link is invalid, expired, revoked, or has already been used."
                )
            )
        }
    }

    suspend fun activateInvitation(
        invitation: FirestoreAccountInvitation,
        newPassword: String,
        confirmPassword: String
    ): SparkActivationOutcome {
        return coordinator.activate(invitation, newPassword, confirmPassword)
    }

    suspend fun cancelIncompleteActivation(invitation: FirestoreAccountInvitation): Boolean {
        return coordinator.cancelIncompleteActivation(invitation)
    }
}

private fun resolveActivationFirestore(context: Context): FirebaseFirestore {
    val dbId = runCatching {
        context.applicationContext.getString(R.string.firestore_database_id).trim()
    }.getOrDefault("")
    return if (dbId.isNotEmpty()) {
        FirebaseFirestore.getInstance(dbId)
    } else {
        FirebaseFirestore.getInstance()
    }
}
