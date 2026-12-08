package com.example.data.firebase

import java.util.Locale

/**
 * Result codes returned by [SparkUsernameConflictResolver] and [SparkInvitationRepository]
 * so the UI can distinguish recoverable stale reservations from active conflicts without
 * silently overwriting any active account or invitation.
 */
object SparkUsernameConflictCodes {
    const val STALE_RESERVATION_RECOVERABLE = "STALE_RESERVATION_RECOVERABLE"
    const val ACTIVE_INVITATION_EXISTS = "ACTIVE_INVITATION_EXISTS"
    const val EXISTING_MEMBER_ACCOUNT = "EXISTING_MEMBER_ACCOUNT"
    const val LEGACY_RESERVATION_ACTIVE = "LEGACY_RESERVATION_ACTIVE"
    const val LOGIN_DIRECTORY_CONFLICT = "LOGIN_DIRECTORY_CONFLICT"
    const val EMPLOYEE_ALREADY_LINKED = "EMPLOYEE_ALREADY_LINKED"
    const val EMPLOYEE_NOT_FOUND = "EMPLOYEE_NOT_FOUND"
    const val DUPLICATE_EMPLOYEE_CONFLICT = "DUPLICATE_EMPLOYEE_CONFLICT"
    const val PERMISSION_DENIED = "PERMISSION_DENIED"
}

enum class StaleReservationKind {
    EXPIRED_INVITATION,
    REVOKED_INVITATION_RESERVATION,
    ORPHANED_RESERVED_RESERVATION,
    ORPHANED_CLAIMED_RESERVATION,
    ORPHANED_LOGIN_DIRECTORY,
    DANGLING_EMPLOYEE_AUTH_UID
}

data class ServerUsernameReservationState(
    val exists: Boolean,
    val status: String = "",
    val invitationToken: String = "",
    val uid: String = "",
    val role: String = "",
    val linkedEntityType: String? = null,
    val linkedEntityId: String? = null
)

data class ServerReferencedInvitationState(
    val exists: Boolean,
    val token: String = "",
    val status: String = "",
    val expiresAtMillis: Long = 0L,
    val role: String = "",
    val linkedEntityType: String? = null,
    val linkedEntityId: String? = null
)

data class ServerMemberSnapshotState(
    val exists: Boolean,
    val uid: String = "",
    val role: String = "",
    val portalUserId: String = "",
    val isActive: Boolean = false,
    val accountStatus: String = "ACTIVE",
    val supersededByUid: String = "",
    val linkedEntityId: String = ""
) {
    fun isSuperseded(): Boolean =
        accountStatus.equals("SUPERSEDED", ignoreCase = true) || supersededByUid.isNotBlank()
}

data class ServerLoginDirectoryState(
    val exists: Boolean,
    val status: String = "",
    val authEmail: String = ""
)

data class ServerEmployeeLinkState(
    val exists: Boolean,
    val docId: String = "",
    val employeeId: String = "",
    val authUid: String = "",
    val authUidMember: ServerMemberSnapshotState? = null,
    val duplicateCount: Int = 0
)

/**
 * Exact, auditable server-side snapshot bundle for a normalized username and optional existing employee.
 */
data class UsernameLinkInspectionSnapshot(
    val normalizedUsername: String,
    val reservation: ServerUsernameReservationState = ServerUsernameReservationState(exists = false),
    val referencedInvitation: ServerReferencedInvitationState = ServerReferencedInvitationState(exists = false),
    val reservationMember: ServerMemberSnapshotState = ServerMemberSnapshotState(exists = false),
    val loginDirectory: ServerLoginDirectoryState = ServerLoginDirectoryState(exists = false),
    val matchingMembersByUsername: List<ServerMemberSnapshotState> = emptyList(),
    val targetEmployee: ServerEmployeeLinkState? = null,
    val requireExistingEmployee: Boolean = false
)

/**
 * Minimal, strictly bounded cleanup actions permitted ONLY for OWNER/ADMIN when a reservation,
 * login directory entry, or dangling employee authUid is verified stale on Firestore SERVER.
 *
 * Never deletes or modifies employee profile fields, employee doc ID, or historical attendance.
 */
data class StaleReservationCleanupPlan(
    val revokeExpiredInvitationToken: String? = null,
    val deleteReservationUsername: String? = null,
    val deleteOrphanedLoginDirectoryUsername: String? = null,
    val clearDanglingEmployeeDocId: String? = null
) {
    val isEmpty: Boolean
        get() = revokeExpiredInvitationToken == null &&
            deleteReservationUsername == null &&
            deleteOrphanedLoginDirectoryUsername == null &&
            clearDanglingEmployeeDocId == null
}

sealed interface UsernameLinkDecision {
    data class Ready(
        val resolvedEmployeeDocId: String? = null
    ) : UsernameLinkDecision

    data class RecoverableStale(
        val kinds: Set<StaleReservationKind>,
        val message: String,
        val cleanupPlan: StaleReservationCleanupPlan,
        val resolvedEmployeeDocId: String? = null
    ) : UsernameLinkDecision

    data class BlockedConflict(
        val code: String,
        val message: String
    ) : UsernameLinkDecision
}

/**
 * Pure, deterministic conflict & stale-reservation classifier for Spark invitations and existing
 * employee linking (e.g., HARSHLA004).
 *
 * Security invariants:
 * - Only active OWNER/ADMIN may link existing employees or recover stale reservations.
 * - SUB_ADMIN is strictly limited to STUDENT invitations and can never create employee invitations
 *   or recover reservations.
 * - Never infers SUB_ADMIN (or any other role) from employee department.
 * - Never releases another active/non-superseded user's username reservation or unexpired invitation.
 * - Reports exact conflict diagnostics instead of silently overwriting conflicts.
 */
object SparkUsernameConflictResolver {

    fun evaluate(
        caller: FirestoreAcademyMember?,
        targetRole: String,
        snapshot: UsernameLinkInspectionSnapshot,
        nowMillis: Long
    ): UsernameLinkDecision {
        if (caller == null || !caller.isAccountUsable()) {
            return UsernameLinkDecision.BlockedConflict(
                code = SparkUsernameConflictCodes.PERMISSION_DENIED,
                message = "Your account is not active or verified to create invitations."
            )
        }

        val callerRole = caller.role.trim().uppercase(Locale.ROOT)
        val normalizedRole = targetRole.trim().uppercase(Locale.ROOT)
        if (!SparkInvitationPolicy.canCreateInvitationForRole(caller, normalizedRole)) {
            val msg = if (callerRole == "SUB_ADMIN") {
                "Sub-Admin accounts can create STUDENT invitations only."
            } else {
                "You do not have permission to create $normalizedRole invitations."
            }
            return UsernameLinkDecision.BlockedConflict(
                code = SparkUsernameConflictCodes.PERMISSION_DENIED,
                message = msg
            )
        }

        if (snapshot.requireExistingEmployee || snapshot.targetEmployee != null) {
            if (callerRole !in setOf("OWNER", "ADMIN")) {
                return UsernameLinkDecision.BlockedConflict(
                    code = SparkUsernameConflictCodes.PERMISSION_DENIED,
                    message = "Only Admin Main Account or an active Admin can link invitations to employee records."
                )
            }
            if (normalizedRole !in EMPLOYEE_PROVISIONABLE_ROLES) {
                return UsernameLinkDecision.BlockedConflict(
                    code = "INVALID_LINK",
                    message = "Employee records can only be linked to SUB_ADMIN, TEACHER, or STAFF invitations."
                )
            }
        }

        val username = SparkInvitationPolicy.normalizePortalUserId(snapshot.normalizedUsername)
        val staleKinds = linkedSetOf<StaleReservationKind>()
        var revokeExpiredToken: String? = null
        var deleteReservation: String? = null
        var deleteOrphanDir: String? = null
        var clearDanglingEmpDocId: String? = null
        val staleDescriptions = mutableListOf<String>()

        // 1. Validate existing employee record (preserve doc ID; never create duplicate employees)
        var resolvedEmployeeDocId: String? = null
        val emp = snapshot.targetEmployee
        if (snapshot.requireExistingEmployee || emp != null) {
            if (emp == null || !emp.exists) {
                if (emp != null && emp.duplicateCount > 1) {
                    return UsernameLinkDecision.BlockedConflict(
                        code = SparkUsernameConflictCodes.DUPLICATE_EMPLOYEE_CONFLICT,
                        message = "Multiple employee records match ID '${emp.employeeId}'. Resolve the duplicate record before creating a login invitation."
                    )
                }
                return UsernameLinkDecision.BlockedConflict(
                    code = SparkUsernameConflictCodes.EMPLOYEE_NOT_FOUND,
                    message = "Existing employee record was not found in Firestore. Refresh employee data before creating an invitation."
                )
            }
            if (emp.duplicateCount > 1) {
                return UsernameLinkDecision.BlockedConflict(
                    code = SparkUsernameConflictCodes.DUPLICATE_EMPLOYEE_CONFLICT,
                    message = "Multiple employee records match ID '${emp.employeeId}'. Resolve the duplicate record before creating a login invitation."
                )
            }
            resolvedEmployeeDocId = emp.docId.trim().takeIf { it.isNotEmpty() }
            if (resolvedEmployeeDocId == null) {
                return UsernameLinkDecision.BlockedConflict(
                    code = SparkUsernameConflictCodes.EMPLOYEE_NOT_FOUND,
                    message = "Existing employee document ID is missing in Firestore."
                )
            }

            if (emp.authUid.isNotBlank()) {
                val linkedMember = emp.authUidMember
                if (linkedMember == null || (linkedMember.exists && !linkedMember.isSuperseded())) {
                    val linkedRole = linkedMember?.role?.takeIf { it.isNotBlank() } ?: "member"
                    val linkedUser = linkedMember?.portalUserId?.takeIf { it.isNotBlank() } ?: emp.employeeId
                    return UsernameLinkDecision.BlockedConflict(
                        code = SparkUsernameConflictCodes.EMPLOYEE_ALREADY_LINKED,
                        message = "Employee '${emp.employeeId}' is already linked to an existing $linkedRole account ('$linkedUser'). Use Password Recovery in the Members tab instead."
                    )
                }
                // authUid points to a deleted or superseded member doc (dangling link on employee doc)
                staleKinds += StaleReservationKind.DANGLING_EMPLOYEE_AUTH_UID
                clearDanglingEmpDocId = resolvedEmployeeDocId
                staleDescriptions += "employee '${emp.employeeId}' has a dangling login link to a deleted/superseded account"
            }
        }

        // 2. Check authoritative non-superseded member docs owning this username
        val activeOrInactiveMembers = snapshot.matchingMembersByUsername.filter { it.exists && !it.isSuperseded() }
        if (activeOrInactiveMembers.isNotEmpty()) {
            val ownerMember = activeOrInactiveMembers.first()
            val statusLabel = if (ownerMember.isActive) "active" else "inactive"
            val roleLabel = ownerMember.role.ifBlank { "MEMBER" }
            return UsernameLinkDecision.BlockedConflict(
                code = SparkUsernameConflictCodes.EXISTING_MEMBER_ACCOUNT,
                message = "Username '$username' is already owned by an existing $statusLabel $roleLabel account. Use Password Recovery (or manage that member) in the Members tab instead."
            )
        }

        // 3. Check username_reservations/{portalUserId}
        val res = snapshot.reservation
        if (res.exists) {
            val resStatus = res.status.trim().uppercase(Locale.ROOT)
            if (resStatus == "CLAIMED") {
                val isLegacyBackfill = res.invitationToken == LEGACY_BACKFILL_RESERVATION_SENTINEL
                val resMember = snapshot.reservationMember
                if (res.uid.isBlank() || (resMember.exists && !resMember.isSuperseded())) {
                    return if (isLegacyBackfill) {
                        UsernameLinkDecision.BlockedConflict(
                            code = SparkUsernameConflictCodes.LEGACY_RESERVATION_ACTIVE,
                            message = "Username '$username' is protected by a legacy member reservation (${res.role.ifBlank { "MEMBER" }}). Use Password Recovery in the Members tab instead."
                        )
                    } else {
                        UsernameLinkDecision.BlockedConflict(
                            code = SparkUsernameConflictCodes.EXISTING_MEMBER_ACCOUNT,
                            message = "Username '$username' is already claimed by an active ${res.role.ifBlank { "MEMBER" }} account. Use Password Recovery in the Members tab instead."
                        )
                    }
                }
                if (resMember.exists && resMember.isSuperseded()) {
                    // Superseded member doc still exists on Firestore — rules block deleting a CLAIMED
                    // reservation while memberPath(prev.uid) still exists. Report exact conflict cleanly.
                    return UsernameLinkDecision.BlockedConflict(
                        code = SparkUsernameConflictCodes.EXISTING_MEMBER_ACCOUNT,
                        message = "Username '$username' is still tied to a superseded member record in Firestore. Review that member in the Members tab before reusing this username."
                    )
                }
                // members/{res.uid} does NOT exist on Firestore -> safe orphaned CLAIMED reservation
                staleKinds += StaleReservationKind.ORPHANED_CLAIMED_RESERVATION
                deleteReservation = username
                staleDescriptions += "orphaned claimed reservation (previous member record was removed)"
                if (snapshot.loginDirectory.exists) {
                    staleKinds += StaleReservationKind.ORPHANED_LOGIN_DIRECTORY
                    deleteOrphanDir = username
                    staleDescriptions += "orphaned login directory entry"
                }
            } else {
                // Status == RESERVED
                val refInv = snapshot.referencedInvitation
                if (!refInv.exists) {
                    staleKinds += StaleReservationKind.ORPHANED_RESERVED_RESERVATION
                    deleteReservation = username
                    staleDescriptions += "orphaned username reservation (invitation document missing)"
                } else {
                    val invStatus = refInv.status.trim().uppercase(Locale.ROOT)
                    when {
                        invStatus == SPARK_INVITE_STATUS_PENDING && refInv.expiresAtMillis > nowMillis -> {
                            val roleLabel = refInv.role.ifBlank { res.role }.ifBlank { "account" }
                            return UsernameLinkDecision.BlockedConflict(
                                code = SparkUsernameConflictCodes.ACTIVE_INVITATION_EXISTS,
                                message = "Username '$username' already has an active pending $roleLabel invitation. Copy/share that invitation or revoke it in the Members tab first."
                            )
                        }
                        invStatus == SPARK_INVITE_STATUS_PENDING && refInv.expiresAtMillis <= nowMillis -> {
                            staleKinds += StaleReservationKind.EXPIRED_INVITATION
                            revokeExpiredToken = refInv.token.ifBlank { res.invitationToken }
                            deleteReservation = username
                            staleDescriptions += "expired pending invitation"
                        }
                        invStatus == SPARK_INVITE_STATUS_REVOKED -> {
                            staleKinds += StaleReservationKind.REVOKED_INVITATION_RESERVATION
                            deleteReservation = username
                            staleDescriptions += "stale reservation from an already-revoked invitation"
                        }
                        invStatus == SPARK_INVITE_STATUS_CLAIMED -> {
                            return UsernameLinkDecision.BlockedConflict(
                                code = SparkUsernameConflictCodes.EXISTING_MEMBER_ACCOUNT,
                                message = "Username '$username' was already claimed by an existing invitation."
                            )
                        }
                        else -> {
                            return UsernameLinkDecision.BlockedConflict(
                                code = SparkUsernameConflictCodes.ACTIVE_INVITATION_EXISTS,
                                message = "Username '$username' is currently reserved (invitation status: $invStatus)."
                            )
                        }
                    }
                }
            }
        }

        // 4. Check login_directory/{portalUserId} when not already queued for orphan cleanup
        if (snapshot.loginDirectory.exists && deleteOrphanDir == null) {
            if (res.exists && deleteReservation == null) {
                return UsernameLinkDecision.BlockedConflict(
                    code = SparkUsernameConflictCodes.LOGIN_DIRECTORY_CONFLICT,
                    message = "Username '$username' already exists in the active login directory."
                )
            }
            // No active/inactive member and no active reservation exist -> orphaned login_directory entry
            staleKinds += StaleReservationKind.ORPHANED_LOGIN_DIRECTORY
            deleteOrphanDir = username
            staleDescriptions += "orphaned login directory entry without an active member"
        }

        if (staleKinds.isNotEmpty()) {
            // Only OWNER/ADMIN may perform stale cleanup
            if (callerRole !in setOf("OWNER", "ADMIN")) {
                return UsernameLinkDecision.BlockedConflict(
                    code = SparkUsernameConflictCodes.PERMISSION_DENIED,
                    message = "Username '$username' has a stale reservation that only Admin Main Account or an Admin can clear."
                )
            }
            val detailSummary = staleDescriptions.distinct().joinToString("; ")
            return UsernameLinkDecision.RecoverableStale(
                kinds = staleKinds,
                message = "Username '$username' is blocked by a stale record ($detailSummary). Tap 'Release Stale & Create Invite' to safely clear it and issue a new invitation without modifying historical records.",
                cleanupPlan = StaleReservationCleanupPlan(
                    revokeExpiredInvitationToken = revokeExpiredToken,
                    deleteReservationUsername = deleteReservation,
                    deleteOrphanedLoginDirectoryUsername = deleteOrphanDir,
                    clearDanglingEmployeeDocId = clearDanglingEmpDocId
                ),
                resolvedEmployeeDocId = resolvedEmployeeDocId
            )
        }

        return UsernameLinkDecision.Ready(resolvedEmployeeDocId = resolvedEmployeeDocId)
    }
}

/**
 * Gateway abstraction enabling deterministic JVM unit testing of the full existing-employee
 * invitation creation and stale-reservation recovery flow without mocking Firebase internals.
 */
interface ExistingEmployeeInvitationGateway {
    suspend fun inspectForInvitation(
        normalizedUsername: String,
        targetRole: String,
        explicitEmployeeId: String?,
        explicitEmployeeDocId: String?,
        requireExistingEmployee: Boolean
    ): UsernameLinkInspectionSnapshot

    suspend fun executeStaleCleanup(
        callerUid: String,
        cleanupPlan: StaleReservationCleanupPlan
    )

    suspend fun commitNewInvitation(
        caller: FirestoreAcademyMember,
        targetRole: String,
        normalizedUsername: String,
        displayName: String,
        linkedEntityType: String?,
        linkedEntityId: String?
    ): CreatedSparkInvitation
}

/**
 * Coordinates conflict-checked invitation creation & safe stale-reservation recovery for
 * existing employees and standard OWNER/ADMIN invitations.
 */
class ExistingEmployeeInvitationCoordinator(
    private val gateway: ExistingEmployeeInvitationGateway,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) {
    suspend fun createOrRecoverInvitation(
        caller: FirestoreAcademyMember?,
        targetRole: String,
        rawPortalUserId: String,
        rawDisplayName: String,
        linkedEntityType: String?,
        linkedEntityId: String?,
        explicitEmployeeId: String? = null,
        recoverStaleReservation: Boolean = false
    ): SparkInvitationResult<CreatedSparkInvitation> {
        if (caller == null || !caller.isAccountUsable()) {
            return SparkInvitationResult.Error(
                message = "Your account is not active or verified to create invitations.",
                code = "UNAUTHORIZED"
            )
        }
        val callerRole = caller.role.trim().uppercase(Locale.ROOT)
        val normalizedRole = targetRole.trim().uppercase(Locale.ROOT)
        if (!SparkInvitationPolicy.canCreateInvitationForRole(caller, normalizedRole)) {
            val msg = if (callerRole == "SUB_ADMIN") {
                "Sub-Admin accounts can create STUDENT invitations only."
            } else {
                "You do not have permission to create $normalizedRole invitations."
            }
            return SparkInvitationResult.Error(message = msg, code = SparkUsernameConflictCodes.PERMISSION_DENIED)
        }

        val usernameError = SparkInvitationPolicy.validatePortalUserId(rawPortalUserId)
        if (usernameError != null) {
            return SparkInvitationResult.Error(message = usernameError, code = "INVALID_USERNAME")
        }
        val normalizedUsername = SparkInvitationPolicy.normalizePortalUserId(rawPortalUserId)

        val displayNameError = SparkInvitationPolicy.validateDisplayName(rawDisplayName)
        if (displayNameError != null) {
            return SparkInvitationResult.Error(message = displayNameError, code = "INVALID_NAME")
        }
        val cleanDisplayName = rawDisplayName.trim()

        val cleanLinkedType = linkedEntityType?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val cleanLinkedId = linkedEntityId?.trim()?.takeIf { it.isNotEmpty() }
        val requireExistingEmployee = cleanLinkedType == "EMPLOYEE" || !explicitEmployeeId.isNullOrBlank()
        if (requireExistingEmployee && normalizedRole !in EMPLOYEE_PROVISIONABLE_ROLES) {
            return SparkInvitationResult.Error(
                message = "Employee records can only be linked to SUB_ADMIN, TEACHER, or STAFF invitations.",
                code = "INVALID_LINK"
            )
        }
        if (cleanLinkedType != null && !requireExistingEmployee) {
            val linkError = SparkInvitationPolicy.validateLinkedEntity(
                callerRole = callerRole,
                targetRole = normalizedRole,
                linkedEntityType = cleanLinkedType,
                linkedEntityId = cleanLinkedId
            )
            if (linkError != null) {
                return SparkInvitationResult.Error(message = linkError, code = "INVALID_LINK")
            }
        }

        val snapshot = gateway.inspectForInvitation(
            normalizedUsername = normalizedUsername,
            targetRole = normalizedRole,
            explicitEmployeeId = explicitEmployeeId,
            explicitEmployeeDocId = if (cleanLinkedType == "EMPLOYEE") cleanLinkedId else null,
            requireExistingEmployee = requireExistingEmployee
        )

        val decision = SparkUsernameConflictResolver.evaluate(
            caller = caller,
            targetRole = normalizedRole,
            snapshot = snapshot,
            nowMillis = clockMillis()
        )

        val resolvedEmployeeDocId = when (decision) {
            is UsernameLinkDecision.BlockedConflict -> {
                return SparkInvitationResult.Error(message = decision.message, code = decision.code)
            }
            is UsernameLinkDecision.RecoverableStale -> {
                if (!recoverStaleReservation) {
                    return SparkInvitationResult.Error(
                        message = decision.message,
                        code = SparkUsernameConflictCodes.STALE_RESERVATION_RECOVERABLE
                    )
                }
                if (!decision.cleanupPlan.isEmpty) {
                    gateway.executeStaleCleanup(caller.uid, decision.cleanupPlan)
                }
                decision.resolvedEmployeeDocId
            }
            is UsernameLinkDecision.Ready -> decision.resolvedEmployeeDocId
        }

        val finalLinkedType = if (resolvedEmployeeDocId != null) "EMPLOYEE" else cleanLinkedType
        val finalLinkedId = resolvedEmployeeDocId ?: cleanLinkedId

        val finalLinkError = SparkInvitationPolicy.validateLinkedEntity(
            callerRole = callerRole,
            targetRole = normalizedRole,
            linkedEntityType = finalLinkedType,
            linkedEntityId = finalLinkedId
        )
        if (finalLinkError != null) {
            return SparkInvitationResult.Error(message = finalLinkError, code = "INVALID_LINK")
        }

        val created = gateway.commitNewInvitation(
            caller = caller,
            targetRole = normalizedRole,
            normalizedUsername = normalizedUsername,
            displayName = cleanDisplayName,
            linkedEntityType = finalLinkedType,
            linkedEntityId = finalLinkedId
        )
        return SparkInvitationResult.Success(created)
    }
}
