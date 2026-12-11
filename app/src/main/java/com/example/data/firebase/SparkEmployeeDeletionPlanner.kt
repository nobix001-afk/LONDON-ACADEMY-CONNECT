package com.example.data.firebase

import com.example.data.model.EmployeeEntity
import kotlinx.coroutines.CancellationException
import java.util.Locale

/**
 * Pure, deterministic planning & coordination layer for Firebase Spark-compatible,
 * cloud-first employee deletion.
 *
 * Security & data-integrity invariants:
 * - Zero Cloud Functions, zero Admin SDK, zero billing upgrade (100% Spark free plan).
 * - Permanent Owner (`adminla000` / `ownerla000` / `nobix001@gmail.com` / `role == OWNER`)
 *   is strictly immutable and undeletable at every layer.
 * - Self-deletion is strictly blocked by UID, portalUserId, and email.
 * - Only active OWNER or active ADMIN (with completed password setup) may delete employees.
 * - Never touches unrelated active users' username reservations or login directory entries.
 * - Preserves all historical `employee_attendance` records and selfies untouched.
 * - Clears teacher assignment on linked students using canonical `"UNASSIGNED"` sentinel
 *   that satisfies Firestore student schema validation (`assignedTeacherId.size() >= 1`).
 */
object SparkEmployeeDeletionCodes {
    const val PERMISSION_DENIED = "PERMISSION_DENIED"
    const val PERMANENT_OWNER_PROTECTED = "PERMANENT_OWNER_PROTECTED"
    const val ADMIN_ACCOUNT_PROTECTED = "ADMIN_ACCOUNT_PROTECTED"
    const val SELF_DELETE_BLOCKED = "SELF_DELETE_BLOCKED"
    const val CLOUD_UNAVAILABLE = "CLOUD_UNAVAILABLE"
    const val FIRESTORE_ERROR = "FIRESTORE_ERROR"
}

const val UNASSIGNED_TEACHER_ID = "UNASSIGNED"
const val UNASSIGNED_TEACHER_NAME = "Unassigned"
const val FIRESTORE_WRITE_BATCH_HARD_LIMIT = 500
const val EMPLOYEE_DELETE_PRIMARY_BATCH_STUDENT_LIMIT = 400
const val EMPLOYEE_DELETE_STUDENT_CHUNK_SIZE = 400

data class ServerEmployeeRecord(
    val docId: String,
    val employeeId: String,
    val name: String = "",
    val email: String = "",
    val authUid: String = ""
)

data class ServerLinkedMemberRecord(
    val uid: String,
    val role: String = "",
    val email: String = "",
    val portalUserId: String = "",
    val displayName: String = "",
    val isActive: Boolean = false,
    val accountStatus: String = "ACTIVE",
    val supersededByUid: String = "",
    val linkedEntityType: String? = null,
    val linkedEntityId: String = ""
) {
    fun isSuperseded(): Boolean =
        accountStatus.equals("SUPERSEDED", ignoreCase = true) || supersededByUid.isNotBlank()
}

data class ServerPendingInvitationRecord(
    val token: String,
    val inviteType: String = "NEW_ACCOUNT",
    val status: String = "PENDING",
    val portalUserId: String = "",
    val role: String = "",
    val linkedEntityType: String? = null,
    val linkedEntityId: String = "",
    val targetPreviousUid: String = ""
)

data class ServerReservationRecord(
    val portalUserId: String,
    val status: String = "",
    val role: String = "",
    val uid: String = "",
    val invitationToken: String = "",
    val pendingRecoveryToken: String = "",
    val linkedEntityType: String? = null,
    val linkedEntityId: String = ""
)

data class ServerLoginDirRecord(
    val portalUserId: String,
    val status: String = "",
    val authEmail: String = ""
)

data class ServerAssignedStudentRecord(
    val docId: String,
    val admissionNo: String,
    val name: String = "",
    val assignedTeacherId: String = "",
    val assignedTeacherUid: String = ""
)

data class EmployeeDeletionInspectionSnapshot(
    val targetEmployee: EmployeeEntity,
    val employeeDocs: List<ServerEmployeeRecord> = emptyList(),
    val linkedMembers: List<ServerLinkedMemberRecord> = emptyList(),
    val pendingInvitations: List<ServerPendingInvitationRecord> = emptyList(),
    val reservationsByUsername: Map<String, ServerReservationRecord> = emptyMap(),
    val loginDirectoriesByUsername: Map<String, ServerLoginDirRecord> = emptyMap(),
    val assignedStudents: List<ServerAssignedStudentRecord> = emptyList()
)

data class EmployeeDeletionPlan(
    val employeeDocIdsToDelete: List<String>,
    val memberUidsToDelete: List<String>,
    val revokedUsernames: List<String>,
    val invitationTokensToRevoke: List<String>,
    val reservationUsernamesToDelete: List<String>,
    val loginDirectoryUsernamesToDelete: List<String>,
    val assignedStudentsToUnassign: List<ServerAssignedStudentRecord>,
    val linkedAuthUids: List<String>,
    val employeeExistsInCloud: Boolean,
    val auditDetails: String
) {
    val hasPortalAccessToRevoke: Boolean
        get() = memberUidsToDelete.isNotEmpty() ||
            invitationTokensToRevoke.isNotEmpty() ||
            reservationUsernamesToDelete.isNotEmpty() ||
            loginDirectoryUsernamesToDelete.isNotEmpty()
}

data class EmployeeDeletionPreview(
    val employee: EmployeeEntity,
    val plan: EmployeeDeletionPlan
)

data class EmployeeDeletionOutcome(
    val employee: EmployeeEntity,
    val plan: EmployeeDeletionPlan,
    val auditDate: String,
    val auditTime: String,
    val actorId: String,
    val actorRole: String
) {
    fun toUserSummaryMessage(): String {
        val parts = mutableListOf<String>()
        if (plan.memberUidsToDelete.isNotEmpty() || plan.reservationUsernamesToDelete.isNotEmpty()) {
            parts.add("portal access revoked & username released")
        } else if (plan.invitationTokensToRevoke.isNotEmpty()) {
            parts.add("${plan.invitationTokensToRevoke.size} pending invite(s) revoked")
        }
        if (plan.assignedStudentsToUnassign.isNotEmpty()) {
            parts.add("${plan.assignedStudentsToUnassign.size} student(s) unassigned")
        }
        parts.add("attendance history preserved")
        return "Removed ${employee.name}: ${parts.joinToString(", ")}."
    }
}

sealed interface EmployeeDeletionDecision {
    data class Ready(val plan: EmployeeDeletionPlan) : EmployeeDeletionDecision
    data class Blocked(val code: String, val message: String) : EmployeeDeletionDecision
}

object SparkEmployeeDeletionPlanner {

    fun isProtectedOwnerEmployee(employee: EmployeeEntity): Boolean =
        isPermanentOwnerIdentifier(employee.employeeId) ||
            (employee.email.isNotBlank() && isPermanentOwnerIdentifier(employee.email))

    fun isSelfEmployee(caller: FirestoreAcademyMember?, employee: EmployeeEntity): Boolean {
        if (caller == null) return false
        val empAuthUid = employee.authUid.trim()
        if (empAuthUid.isNotEmpty() && empAuthUid == caller.uid.trim()) return true
        val callerPortalId = normalizeUsername(caller.portalUserId)
        val empId = normalizeUsername(employee.employeeId)
        if (callerPortalId.isNotEmpty() && callerPortalId == empId) return true
        val callerEmail = normalizeUsername(caller.email)
        val empEmail = normalizeUsername(employee.email)
        if (callerEmail.isNotEmpty() && empEmail.isNotEmpty() && callerEmail == empEmail) return true
        return false
    }

    fun evaluate(
        caller: FirestoreAcademyMember?,
        snapshot: EmployeeDeletionInspectionSnapshot
    ): EmployeeDeletionDecision {
        // 1. Caller authorization (OWNER / active ADMIN only)
        if (caller == null || !caller.isAccountUsable()) {
            return EmployeeDeletionDecision.Blocked(
                code = SparkEmployeeDeletionCodes.PERMISSION_DENIED,
                message = "Your account is not active or verified to remove employees."
            )
        }
        val callerRole = caller.role.trim().uppercase(Locale.ROOT)
        if (callerRole != "OWNER" && caller.mustChangePassword) {
            return EmployeeDeletionDecision.Blocked(
                code = SparkEmployeeDeletionCodes.PERMISSION_DENIED,
                message = "Complete your pending password update before removing staff accounts."
            )
        }
        if (callerRole !in setOf("OWNER", "ADMIN")) {
            return EmployeeDeletionDecision.Blocked(
                code = SparkEmployeeDeletionCodes.PERMISSION_DENIED,
                message = "Only Admin Main Account or an active Admin can remove teachers or staff."
            )
        }

        val target = snapshot.targetEmployee

        // 2. Permanent Owner protection (zero-exception across local target, server employee docs, and linked members)
        if (isProtectedOwnerEmployee(target)) {
            return EmployeeDeletionDecision.Blocked(
                code = SparkEmployeeDeletionCodes.PERMANENT_OWNER_PROTECTED,
                message = "Admin Main Account ($PERMANENT_OWNER_USERNAME / $PERMANENT_OWNER_EMAIL) cannot be deleted or modified."
            )
        }
        for (doc in snapshot.employeeDocs) {
            if (isPermanentOwnerIdentifier(doc.docId) ||
                isPermanentOwnerIdentifier(doc.employeeId) ||
                (doc.email.isNotBlank() && isPermanentOwnerIdentifier(doc.email))
            ) {
                return EmployeeDeletionDecision.Blocked(
                    code = SparkEmployeeDeletionCodes.PERMANENT_OWNER_PROTECTED,
                    message = "Admin Main Account ($PERMANENT_OWNER_USERNAME / $PERMANENT_OWNER_EMAIL) cannot be deleted or modified."
                )
            }
        }

        // Collect all valid employee identifiers belonging to this target
        val resolvedDocIds = snapshot.employeeDocs
            .map { it.docId.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val targetEntityIdSet = buildSet {
            add(target.employeeId.trim())
            add(sanitizeFirestoreId(target.employeeId, "emp"))
            resolvedDocIds.forEach { add(it) }
            snapshot.employeeDocs.forEach { doc ->
                if (doc.employeeId.isNotBlank()) add(doc.employeeId.trim())
            }
        }.filter { it.isNotEmpty() }.toSet()
        val normalizedTargetEntityIds = targetEntityIdSet.map { normalizeUsername(it) }.toSet()

        val targetAuthUids = buildSet {
            if (target.authUid.isNotBlank()) add(target.authUid.trim())
            snapshot.employeeDocs.forEach { doc ->
                if (doc.authUid.isNotBlank()) add(doc.authUid.trim())
            }
        }

        // 3. Self-deletion guard on target & server docs
        if (isSelfEmployee(caller, target) || caller.uid.trim() in targetAuthUids) {
            return EmployeeDeletionDecision.Blocked(
                code = SparkEmployeeDeletionCodes.SELF_DELETE_BLOCKED,
                message = "You cannot remove your own currently signed-in account."
            )
        }

        // 4. Filter verifiably linked members and check Owner / Self guards on them
        val eligibleLinkedMembers = snapshot.linkedMembers.filter { member ->
            val cleanUid = member.uid.trim()
            if (cleanUid.isEmpty()) return@filter false
            val linkedMatch = member.linkedEntityType.equals("EMPLOYEE", ignoreCase = true) &&
                member.linkedEntityId.trim().let { id ->
                    id.isNotEmpty() && (id in targetEntityIdSet || normalizeUsername(id) in normalizedTargetEntityIds)
                }
            val authUidMatch = cleanUid in targetAuthUids
            val normalizedPortal = normalizeUsername(member.portalUserId)
            val normalizedEmpId = normalizeUsername(target.employeeId)
            val unlinkedSameUsernameEmployeeRole = normalizedPortal.isNotEmpty() &&
                normalizedPortal == normalizedEmpId &&
                (member.linkedEntityId.isBlank() || normalizeUsername(member.linkedEntityId) in normalizedTargetEntityIds) &&
                member.role.trim().uppercase(Locale.ROOT) in setOf("SUB_ADMIN", "TEACHER", "STAFF")
            linkedMatch || authUidMatch || unlinkedSameUsernameEmployeeRole
        }.distinctBy { it.uid.trim() }

        for (member in eligibleLinkedMembers) {
            if (member.role.equals("OWNER", ignoreCase = true) ||
                isPermanentOwnerIdentifier(member.email) ||
                isPermanentOwnerIdentifier(member.portalUserId)
            ) {
                return EmployeeDeletionDecision.Blocked(
                    code = SparkEmployeeDeletionCodes.PERMANENT_OWNER_PROTECTED,
                    message = "Admin Main Account ($PERMANENT_OWNER_USERNAME / $PERMANENT_OWNER_EMAIL) cannot be deleted or modified."
                )
            }
            if (member.uid.trim() == caller.uid.trim()) {
                return EmployeeDeletionDecision.Blocked(
                    code = SparkEmployeeDeletionCodes.SELF_DELETE_BLOCKED,
                    message = "You cannot remove your own currently signed-in account."
                )
            }
            if (member.role.equals("ADMIN", ignoreCase = true)) {
                return EmployeeDeletionDecision.Blocked(
                    code = SparkEmployeeDeletionCodes.ADMIN_ACCOUNT_PROTECTED,
                    message = "This employee record is linked to an Admin account and cannot be removed from Staff Management. Manage Admin accounts separately."
                )
            }
        }

        // Defense-in-depth: never include OWNER, ADMIN, Permanent Owner, or self in memberUidsToDelete
        val memberUidsToDelete = eligibleLinkedMembers
            .filterNot { member ->
                member.role.equals("OWNER", ignoreCase = true) ||
                    member.role.equals("ADMIN", ignoreCase = true) ||
                    isPermanentOwnerIdentifier(member.email) ||
                    isPermanentOwnerIdentifier(member.portalUserId) ||
                    member.uid.trim() == caller.uid.trim()
            }
            .map { it.uid.trim() }
            .distinct()
        val memberUidSet = memberUidsToDelete.toSet()

        // 5. Select PENDING invitations owned by this employee or its linked non-Owner/non-Admin members
        val invitationsToRevoke = snapshot.pendingInvitations.filter { inv ->
            if (!inv.status.equals("PENDING", ignoreCase = true)) return@filter false
            if (inv.token.isBlank()) return@filter false
            if (isPermanentOwnerIdentifier(inv.portalUserId)) return@filter false
            if (inv.role.equals("OWNER", ignoreCase = true) || inv.role.equals("ADMIN", ignoreCase = true)) {
                return@filter false
            }
            val linkedToTarget = inv.linkedEntityType.equals("EMPLOYEE", ignoreCase = true) &&
                inv.linkedEntityId.trim().let { id ->
                    id.isNotEmpty() && (id in targetEntityIdSet || normalizeUsername(id) in normalizedTargetEntityIds)
                }
            val recoveryForDeletedMember = inv.inviteType.equals("RECOVERY", ignoreCase = true) &&
                inv.targetPreviousUid.trim() in memberUidSet
            linkedToTarget || recoveryForDeletedMember
        }.distinctBy { it.token.trim() }

        val invitationTokensToRevoke = invitationsToRevoke.map { it.token.trim() }.distinct()
        val revokedTokenSet = invitationTokensToRevoke.toSet()

        // 6. Select owned username_reservations safe to delete (never release OWNER, ADMIN, or another active user's username)
        val reservationUsernamesToDelete = mutableListOf<String>()
        for ((rawKey, res) in snapshot.reservationsByUsername) {
            val username = normalizeUsername(res.portalUserId.ifBlank { rawKey })
            if (username.isEmpty() || isPermanentOwnerIdentifier(username)) continue
            if (res.role.equals("OWNER", ignoreCase = true) || res.role.equals("ADMIN", ignoreCase = true)) {
                continue
            }
            val statusUpper = res.status.trim().uppercase(Locale.ROOT)
            val canDelete = when (statusUpper) {
                "CLAIMED" -> res.uid.trim().isNotEmpty() && res.uid.trim() in memberUidSet
                "RESERVED" -> res.uid.isBlank() && (
                    res.invitationToken.trim() in revokedTokenSet ||
                        (res.linkedEntityType.equals("EMPLOYEE", ignoreCase = true) &&
                            res.linkedEntityId.trim().let { id ->
                                id.isNotEmpty() && (id in targetEntityIdSet || normalizeUsername(id) in normalizedTargetEntityIds)
                            })
                    )
                else -> false
            }
            if (canDelete) {
                reservationUsernamesToDelete.add(username)
            }
        }
        val distinctReservationsToDelete = reservationUsernamesToDelete.distinct()
        val reservationDeleteSet = distinctReservationsToDelete.toSet()

        // 7. Select owned login_directory entries safe to delete
        //    Firestore rule requires `!existsAfter(usernameReservationPath(portalUserId))`.
        val memberUsernames = eligibleLinkedMembers
            .map { normalizeUsername(it.portalUserId) }
            .filter { it.isNotEmpty() && !isPermanentOwnerIdentifier(it) }
            .toSet()

        val loginDirectoryUsernamesToDelete = snapshot.loginDirectoriesByUsername.keys
            .map { normalizeUsername(it) }
            .filter { username ->
                if (username.isEmpty() || isPermanentOwnerIdentifier(username)) return@filter false
                val reservationExistsAfter = snapshot.reservationsByUsername.keys
                    .any { normalizeUsername(it) == username } && username !in reservationDeleteSet
                !reservationExistsAfter && (username in reservationDeleteSet || username in memberUsernames)
            }
            .distinct()

        // 8. Deduplicate assigned students to unassign
        val studentsToUnassign = snapshot.assignedStudents
            .filter { it.docId.isNotBlank() }
            .distinctBy { it.docId.trim() }

        // 9. Collect revoked usernames (for local Room user cleanup) & linked Auth UIDs (for Spark notice)
        val revokedUsernames = buildSet {
            addAll(memberUsernames)
            addAll(distinctReservationsToDelete)
            addAll(loginDirectoryUsernamesToDelete)
            invitationsToRevoke.forEach { inv ->
                val u = normalizeUsername(inv.portalUserId)
                if (u.isNotEmpty() && !isPermanentOwnerIdentifier(u)) add(u)
            }
        }.toList()

        val linkedAuthUids = (targetAuthUids + memberUidSet).filter { it.isNotBlank() }.toList()

        // 10. Build concise, accurate <= 500-char audit log details
        val auditDetails = buildString {
            append("Removed employee ${target.name} (${target.employeeId})")
            if (resolvedDocIds.isNotEmpty()) {
                append("; docs=${resolvedDocIds.joinToString(",")}")
            } else {
                append("; cloudDoc=already_absent")
            }
            append("; membersRevoked=${memberUidsToDelete.size}")
            append("; invitesRevoked=${invitationTokensToRevoke.size}")
            append("; reservationsReleased=${distinctReservationsToDelete.size}")
            append("; loginDirsDeleted=${loginDirectoryUsernamesToDelete.size}")
            append("; studentsUnassigned=${studentsToUnassign.size}")
            append("; attendancePreserved=true")
        }.take(500)

        return EmployeeDeletionDecision.Ready(
            EmployeeDeletionPlan(
                employeeDocIdsToDelete = resolvedDocIds,
                memberUidsToDelete = memberUidsToDelete,
                revokedUsernames = revokedUsernames,
                invitationTokensToRevoke = invitationTokensToRevoke,
                reservationUsernamesToDelete = distinctReservationsToDelete,
                loginDirectoryUsernamesToDelete = loginDirectoryUsernamesToDelete,
                assignedStudentsToUnassign = studentsToUnassign,
                linkedAuthUids = linkedAuthUids,
                employeeExistsInCloud = resolvedDocIds.isNotEmpty(),
                auditDetails = auditDetails
            )
        )
    }

    /**
     * Exact count of non-student core write operations in the final atomic Firestore batch:
     * employee deletes + invitation revocations + member deletes + reservation deletes +
     * login directory deletes + exactly ONE immutable EMPLOYEE_REMOVED audit log create.
     */
    fun calculateCoreBatchOpCount(plan: EmployeeDeletionPlan): Int =
        plan.employeeDocIdsToDelete.size +
            plan.invitationTokensToRevoke.size +
            plan.memberUidsToDelete.size +
            plan.reservationUsernamesToDelete.size +
            plan.loginDirectoryUsernamesToDelete.size +
            1

    /**
     * Builds a safe Spark-compatible batch schedule that:
     * 1. Dynamically computes final-batch student capacity so the final atomic batch NEVER exceeds
     *    Firestore's 500-operation WriteBatch hard limit.
     * 2. Schedules all overflow student-unassignment chunks FIRST (idempotent student updates only).
     * 3. Schedules all core deletions, invitation revocations, remaining student unassignments,
     *    and the single EMPLOYEE_REMOVED audit log in the FINAL atomic batch.
     */
    fun buildBatchSchedule(plan: EmployeeDeletionPlan): EmployeeDeletionBatchSchedule {
        val coreOps = calculateCoreBatchOpCount(plan)
        require(coreOps <= FIRESTORE_WRITE_BATCH_HARD_LIMIT) {
            "Core employee deletion operations ($coreOps) exceed Firestore 500-op WriteBatch limit."
        }
        val dynamicFinalStudentCap = minOf(
            EMPLOYEE_DELETE_PRIMARY_BATCH_STUDENT_LIMIT,
            FIRESTORE_WRITE_BATCH_HARD_LIMIT - coreOps
        ).coerceAtLeast(0)

        val students = plan.assignedStudentsToUnassign
        return if (students.size <= dynamicFinalStudentCap) {
            EmployeeDeletionBatchSchedule(
                overflowStudentChunks = emptyList(),
                finalBatchStudents = students,
                coreOperationCount = coreOps,
                finalBatchOperationCount = coreOps + students.size
            )
        } else {
            val overflowCount = students.size - dynamicFinalStudentCap
            val overflowStudents = students.take(overflowCount)
            val finalStudents = students.drop(overflowCount)
            EmployeeDeletionBatchSchedule(
                overflowStudentChunks = overflowStudents.chunked(EMPLOYEE_DELETE_STUDENT_CHUNK_SIZE),
                finalBatchStudents = finalStudents,
                coreOperationCount = coreOps,
                finalBatchOperationCount = coreOps + finalStudents.size
            )
        }
    }
}

data class EmployeeDeletionBatchSchedule(
    val overflowStudentChunks: List<List<ServerAssignedStudentRecord>>,
    val finalBatchStudents: List<ServerAssignedStudentRecord>,
    val coreOperationCount: Int,
    val finalBatchOperationCount: Int
) {
    init {
        require(finalBatchOperationCount <= FIRESTORE_WRITE_BATCH_HARD_LIMIT) {
            "Final Firestore batch operation count ($finalBatchOperationCount) exceeds $FIRESTORE_WRITE_BATCH_HARD_LIMIT-op limit."
        }
        overflowStudentChunks.forEach { chunk ->
            require(chunk.size in 1..FIRESTORE_WRITE_BATCH_HARD_LIMIT) {
                "Overflow student chunk size (${chunk.size}) out of valid 1..$FIRESTORE_WRITE_BATCH_HARD_LIMIT bounds."
            }
        }
    }
}

interface SparkEmployeeDeletionGateway {
    suspend fun inspectServerState(employee: EmployeeEntity): EmployeeDeletionInspectionSnapshot
    suspend fun commitDeletion(
        caller: FirestoreAcademyMember,
        employee: EmployeeEntity,
        plan: EmployeeDeletionPlan
    ): EmployeeDeletionOutcome
}

class SparkEmployeeDeletionCoordinator(
    private val gateway: SparkEmployeeDeletionGateway
) {
    suspend fun previewDeletion(
        caller: FirestoreAcademyMember?,
        employee: EmployeeEntity
    ): SparkInvitationResult<EmployeeDeletionPreview> {
        return try {
            // Fast-fail client-side guard before any network round-trip
            val preCheck = SparkEmployeeDeletionPlanner.evaluate(
                caller = caller,
                snapshot = EmployeeDeletionInspectionSnapshot(targetEmployee = employee)
            )
            if (preCheck is EmployeeDeletionDecision.Blocked) {
                return SparkInvitationResult.Error(message = preCheck.message, code = preCheck.code)
            }
            val snapshot = gateway.inspectServerState(employee)
            when (val decision = SparkEmployeeDeletionPlanner.evaluate(caller, snapshot)) {
                is EmployeeDeletionDecision.Blocked ->
                    SparkInvitationResult.Error(message = decision.message, code = decision.code)
                is EmployeeDeletionDecision.Ready ->
                    SparkInvitationResult.Success(EmployeeDeletionPreview(employee = employee, plan = decision.plan))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            SparkInvitationResult.Error(
                message = formatDeletionFailure(t, isPreview = true),
                code = SparkEmployeeDeletionCodes.CLOUD_UNAVAILABLE
            )
        }
    }

    suspend fun executeDeletion(
        caller: FirestoreAcademyMember?,
        employee: EmployeeEntity
    ): SparkInvitationResult<EmployeeDeletionOutcome> {
        return try {
            val preCheck = SparkEmployeeDeletionPlanner.evaluate(
                caller = caller,
                snapshot = EmployeeDeletionInspectionSnapshot(targetEmployee = employee)
            )
            if (preCheck is EmployeeDeletionDecision.Blocked) {
                return SparkInvitationResult.Error(message = preCheck.message, code = preCheck.code)
            }
            val snapshot = gateway.inspectServerState(employee)
            when (val decision = SparkEmployeeDeletionPlanner.evaluate(caller, snapshot)) {
                is EmployeeDeletionDecision.Blocked ->
                    SparkInvitationResult.Error(message = decision.message, code = decision.code)
                is EmployeeDeletionDecision.Ready -> {
                    val outcome = gateway.commitDeletion(
                        caller = requireNotNull(caller),
                        employee = employee,
                        plan = decision.plan
                    )
                    SparkInvitationResult.Success(outcome)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            SparkInvitationResult.Error(
                message = formatDeletionFailure(t, isPreview = false),
                code = SparkEmployeeDeletionCodes.FIRESTORE_ERROR
            )
        }
    }

    private fun formatDeletionFailure(t: Throwable, isPreview: Boolean): String {
        val raw = t.message.orEmpty()
        return when {
            raw.contains("UNAVAILABLE", ignoreCase = true) ||
                raw.contains("offline", ignoreCase = true) ||
                raw.contains("Failed to get document from server", ignoreCase = true) ->
                if (isPreview) {
                    "Unable to reach Firebase server to inspect this employee. Check your internet connection and retry."
                } else {
                    "Device is offline or Firebase is unreachable. Deletion aborted safely — no local or cloud data was removed."
                }
            raw.contains("PERMISSION_DENIED", ignoreCase = true) ->
                "Permission denied by Firebase security rules. Only Admin Main Account or an active Admin can remove staff."
            else ->
                if (isPreview) {
                    "Could not inspect employee records on Firebase: ${raw.ifBlank { "unexpected server error" }}"
                } else {
                    "Could not complete employee removal on Firebase: ${raw.ifBlank { "unexpected server error" }}. No local data was deleted."
                }
        }
    }
}
