package com.example.data.firebase

import android.util.Log
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit

sealed interface FunctionsCallResult<out T> {
    data class Success<T>(val data: T) : FunctionsCallResult<T>
    data class Error(
        val message: String,
        val errorCode: FirebaseFunctionsException.Code? = null
    ) : FunctionsCallResult<Nothing>
}

data class CreatedMemberResponse(
    val uid: String,
    val role: String,
    val portalUserId: String,
    val email: String,
    val displayName: String,
    val isActive: Boolean,
    val mustChangePassword: Boolean,
    val linkedEntityId: String = ""
)

data class ResetPasswordResponse(
    val uid: String,
    val mustChangePassword: Boolean
)

data class SetMemberActiveResponse(
    val uid: String,
    val isActive: Boolean
)

data class DeleteMemberResponse(
    val uid: String,
    val deleted: Boolean
)

data class UpdatePermissionsResponse(
    val uid: String,
    val role: String
)

data class CompletePasswordChangeResponse(
    val uid: String,
    val mustChangePassword: Boolean
)

/**
 * Thin wrapper around Cloud Functions v2 callables in asia-southeast1.
 * Every call is wrapped in try/catch with a 15-second timeout and never logs or persists passwords.
 */
object FunctionsClient {

    private const val TAG = "FunctionsClient"
    private const val REGION = "asia-southeast1"
    private const val CALL_TIMEOUT_MS = 15_000L

    private fun functions(): FirebaseFunctions =
        FirebaseFunctions.getInstance(REGION)

    /**
     * Provisions a new ADMIN, SUB_ADMIN, TEACHER, STAFF, or STUDENT account on the server.
     * The temporary default password is configured and assigned exclusively on the server
     * (never supplied by, exposed to, or stored on the Android client) and sets
     * mustChangePassword = true.
     */
    suspend fun createMember(
        role: String,
        portalUserId: String,
        displayName: String,
        linkedEntityId: String? = null,
        permissions: Map<String, Boolean>? = null
    ): FunctionsCallResult<CreatedMemberResponse> {
        val cleanRole = role.trim().uppercase()
        val cleanId = normalizeUsername(portalUserId)
        val cleanName = displayName.trim()

        if (cleanRole == "OWNER" ||
            (cleanId.isNotBlank() && isPermanentOwnerIdentifier(cleanId))
        ) {
            return FunctionsCallResult.Error(
                "Admin Main Account ($PERMANENT_OWNER_USERNAME / $PERMANENT_OWNER_EMAIL) is reserved and cannot be created or modified."
            )
        }

        val payload = buildMap<String, Any> {
            put("role", cleanRole)
            put("portalUserId", cleanId)
            put("displayName", cleanName)
            if (!linkedEntityId.isNullOrBlank()) {
                put("linkedEntityId", linkedEntityId.trim())
            }
            if (permissions != null) {
                put("permissions", permissions)
            }
        }

        return callFunction("createMember", payload) { data ->
            CreatedMemberResponse(
                uid = (data["uid"] as? String).orEmpty(),
                role = (data["role"] as? String) ?: cleanRole,
                portalUserId = (data["portalUserId"] as? String) ?: cleanId,
                email = (data["email"] as? String).orEmpty(),
                displayName = (data["displayName"] as? String) ?: cleanName,
                isActive = (data["isActive"] as? Boolean) ?: true,
                mustChangePassword = (data["mustChangePassword"] as? Boolean) ?: true,
                linkedEntityId = (data["linkedEntityId"] as? String) ?: linkedEntityId.orEmpty()
            )
        }
    }

    /**
     * Provisions a Firebase Authentication account and linked /academy/main/members/{uid}
     * record for an existing employee without an authUid, using the server-configured
     * DEFAULT_TEMP_PASSWORD secret and mandatory first-login password change.
     * Allowed roles: SUB_ADMIN, TEACHER, STAFF (explicitly chosen by OWNER or active ADMIN).
     */
    suspend fun provisionEmployeeLoginAccount(
        employeeId: String,
        role: String,
        portalUserId: String,
        displayName: String,
        permissions: Map<String, Boolean>? = null
    ): FunctionsCallResult<CreatedMemberResponse> {
        val cleanEmployeeId = employeeId.trim()
        val cleanRole = role.trim().uppercase()
        val cleanId = normalizeUsername(portalUserId)
        val cleanName = displayName.trim()

        if (cleanEmployeeId.isBlank()) {
            return FunctionsCallResult.Error("Employee ID is required.")
        }
        if (cleanRole == "OWNER" || cleanId.isNotBlank() && isPermanentOwnerIdentifier(cleanId)) {
            return FunctionsCallResult.Error(
                "Admin Main Account ($PERMANENT_OWNER_USERNAME / $PERMANENT_OWNER_EMAIL) is reserved and cannot be created or modified."
            )
        }
        if (cleanRole !in EMPLOYEE_PROVISIONABLE_ROLES) {
            return FunctionsCallResult.Error(
                "Please select an allowed role: SUB_ADMIN, TEACHER, or STAFF."
            )
        }

        val payload = buildMap<String, Any> {
            put("employeeId", cleanEmployeeId)
            put("role", cleanRole)
            put("portalUserId", cleanId)
            put("displayName", cleanName)
            if (permissions != null) {
                put("permissions", permissions)
            }
        }

        return callFunction("provisionEmployeeLoginAccount", payload) { data ->
            CreatedMemberResponse(
                uid = (data["uid"] as? String).orEmpty(),
                role = (data["role"] as? String) ?: cleanRole,
                portalUserId = (data["portalUserId"] as? String) ?: cleanId,
                email = (data["email"] as? String).orEmpty(),
                displayName = (data["displayName"] as? String) ?: cleanName,
                isActive = (data["isActive"] as? Boolean) ?: true,
                mustChangePassword = (data["mustChangePassword"] as? Boolean) ?: true,
                linkedEntityId = (data["linkedEntityId"] as? String) ?: cleanEmployeeId
            )
        }
    }

    /**
     * Provisions a Firebase Authentication account and linked /academy/main/members/{uid}
     * record (role = STUDENT) for an existing student without a portalAuthUid, using the
     * server-configured DEFAULT_TEMP_PASSWORD secret and mandatory first-login password change.
     */
    suspend fun provisionStudentLoginAccount(
        admissionNo: String,
        portalUserId: String,
        displayName: String
    ): FunctionsCallResult<CreatedMemberResponse> {
        val cleanAdmissionNo = admissionNo.trim()
        val cleanId = normalizeUsername(portalUserId)
        val cleanName = displayName.trim()

        if (cleanAdmissionNo.isBlank()) {
            return FunctionsCallResult.Error("Admission number is required.")
        }
        if (cleanId.isNotBlank() && isPermanentOwnerIdentifier(cleanId)) {
            return FunctionsCallResult.Error(
                "Admin Main Account ($PERMANENT_OWNER_USERNAME / $PERMANENT_OWNER_EMAIL) is reserved and cannot be assigned."
            )
        }

        val payload = mapOf<String, Any>(
            "admissionNo" to cleanAdmissionNo,
            "portalUserId" to cleanId,
            "displayName" to cleanName
        )

        return callFunction("provisionStudentLoginAccount", payload) { data ->
            CreatedMemberResponse(
                uid = (data["uid"] as? String).orEmpty(),
                role = (data["role"] as? String) ?: "STUDENT",
                portalUserId = (data["portalUserId"] as? String) ?: cleanId,
                email = (data["email"] as? String).orEmpty(),
                displayName = (data["displayName"] as? String) ?: cleanName,
                isActive = (data["isActive"] as? Boolean) ?: true,
                mustChangePassword = (data["mustChangePassword"] as? Boolean) ?: true,
                linkedEntityId = (data["linkedEntityId"] as? String) ?: cleanAdmissionNo
            )
        }
    }

    /**
     * Trusted server-side operation invoked ONLY after Firebase Auth updatePassword() succeeds.
     * The server verifies that the Firebase Auth password actually changed before clearing
     * mustChangePassword on both custom claims and Firestore.
     */
    suspend fun completeFirstLoginPasswordChange(): FunctionsCallResult<CompletePasswordChangeResponse> {
        return callFunction("completeFirstLoginPasswordChange", emptyMap()) { data ->
            CompletePasswordChangeResponse(
                uid = (data["uid"] as? String).orEmpty(),
                mustChangePassword = (data["mustChangePassword"] as? Boolean) ?: false
            )
        }
    }

    suspend fun updateMemberPermissions(
        targetUid: String,
        permissions: Map<String, Boolean>
    ): FunctionsCallResult<UpdatePermissionsResponse> {
        val cleanUid = targetUid.trim()
        val payload = mapOf<String, Any>(
            "targetUid" to cleanUid,
            "permissions" to permissions
        )
        return callFunction("updateMemberPermissions", payload) { data ->
            UpdatePermissionsResponse(
                uid = (data["uid"] as? String) ?: cleanUid,
                role = (data["role"] as? String).orEmpty()
            )
        }
    }

    /**
     * Resets a non-Owner member's password to the server-configured temporary default password
     * (when newPassword is null/blank) and forces mandatory password change on next login.
     */
    suspend fun resetMemberPassword(
        targetUid: String,
        newPassword: String? = null
    ): FunctionsCallResult<ResetPasswordResponse> {
        val cleanUid = targetUid.trim()
        val payload = buildMap<String, Any> {
            put("targetUid", cleanUid)
            if (!newPassword.isNullOrBlank()) {
                put("newPassword", newPassword)
            }
        }
        return callFunction("resetMemberPassword", payload) { data ->
            ResetPasswordResponse(
                uid = (data["uid"] as? String) ?: cleanUid,
                mustChangePassword = (data["mustChangePassword"] as? Boolean) ?: true
            )
        }
    }

    suspend fun setMemberActive(
        targetUid: String,
        isActive: Boolean
    ): FunctionsCallResult<SetMemberActiveResponse> {
        val cleanUid = targetUid.trim()
        val payload = mapOf<String, Any>(
            "targetUid" to cleanUid,
            "isActive" to isActive
        )
        return callFunction("setMemberActive", payload) { data ->
            SetMemberActiveResponse(
                uid = (data["uid"] as? String) ?: cleanUid,
                isActive = (data["isActive"] as? Boolean) ?: isActive
            )
        }
    }

    suspend fun deleteMember(
        targetUid: String
    ): FunctionsCallResult<DeleteMemberResponse> {
        val cleanUid = targetUid.trim()
        val payload = mapOf<String, Any>(
            "targetUid" to cleanUid
        )
        return callFunction("deleteMember", payload) { data ->
            DeleteMemberResponse(
                uid = (data["uid"] as? String) ?: cleanUid,
                deleted = (data["deleted"] as? Boolean) ?: true
            )
        }
    }

    /**
     * Idempotently ensures the permanent OWNER Firebase Auth account (nobix001@gmail.com)
     * and Firestore member record (adminla000 / OWNER) exist without ever setting or
     * hardcoding a password. The OWNER sets their password privately via Firebase Auth's
     * email-based password reset link sent to nobix001@gmail.com or via Google Sign-In.
     */
    suspend fun ensureOwnerAccount(): FunctionsCallResult<Unit> {
        return callFunction("ensureOwnerAccount", emptyMap()) { Unit }
    }

    private suspend fun <T> callFunction(
        functionName: String,
        payload: Map<String, Any>,
        parser: (Map<String, Any?>) -> T
    ): FunctionsCallResult<T> {
        return try {
            val rawResult = withTimeout(CALL_TIMEOUT_MS) {
                val callable = functions()
                    .getHttpsCallable(functionName)
                    .apply { setTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
                callable.call(payload).await().getData()
            }
            @Suppress("UNCHECKED_CAST")
            val map = (rawResult as? Map<String, Any?>) ?: emptyMap()
            FunctionsCallResult.Success(parser(map))
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Callable '$functionName' timed out after 15 seconds", e)
            FunctionsCallResult.Error(
                message = "Request timed out after 15 seconds. Please check your internet connection and try again.",
                errorCode = FirebaseFunctionsException.Code.DEADLINE_EXCEEDED
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val fnCode = generateSequence(t) { it.cause }
                .filterIsInstance<FirebaseFunctionsException>()
                .firstOrNull()
                ?.code
            val formatted = formatFunctionsError(functionName, t)
            Log.e(TAG, "Callable '$functionName' failed: $formatted", t)
            FunctionsCallResult.Error(message = formatted, errorCode = fnCode)
        }
    }

    private fun formatFunctionsError(functionName: String, t: Throwable): String {
        val fnEx = generateSequence(t) { it.cause }
            .filterIsInstance<FirebaseFunctionsException>()
            .firstOrNull()

        if (fnEx != null) {
            val serverMessage = fnEx.message
                ?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals(fnEx.code.name, ignoreCase = true) }
            return when (fnEx.code) {
                FirebaseFunctionsException.Code.PERMISSION_DENIED ->
                    serverMessage ?: "Permission denied. You are not authorized to perform this action."
                FirebaseFunctionsException.Code.ALREADY_EXISTS ->
                    serverMessage ?: "That Login ID already exists."
                FirebaseFunctionsException.Code.INVALID_ARGUMENT ->
                    serverMessage ?: "Invalid input. Please check the Login ID, name, and password."
                FirebaseFunctionsException.Code.FAILED_PRECONDITION ->
                    serverMessage ?: "Action could not be completed for this account."
                FirebaseFunctionsException.Code.UNAUTHENTICATED ->
                    serverMessage ?: "Authentication required. Please sign out and sign in again."
                FirebaseFunctionsException.Code.NOT_FOUND ->
                    serverMessage ?: "Member account or server function '$functionName' was not found."
                FirebaseFunctionsException.Code.DEADLINE_EXCEEDED ->
                    "Server request timed out. Please try again."
                FirebaseFunctionsException.Code.UNAVAILABLE ->
                    "Service unavailable. Please check your internet connection and try again."
                else ->
                    serverMessage ?: "Server error (${fnEx.code.name}). Please try again."
            }
        }

        val detail = t.localizedMessage?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
        return "Unable to reach server ($detail). Please check your internet connection and try again."
    }
}
