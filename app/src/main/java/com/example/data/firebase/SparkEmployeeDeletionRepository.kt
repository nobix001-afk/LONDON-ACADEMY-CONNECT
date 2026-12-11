package com.example.data.firebase

import android.content.Context
import android.util.Log
import com.example.R
import com.example.data.model.EmployeeEntity
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Firebase Spark-compatible, cloud-first repository for inspecting and atomically deleting
 * an employee together with their linked portal access, pending invitations, username reservations,
 * login directory entries, and teacher assignments on student records.
 *
 * Strictly Spark free-plan compatible:
 * - Uses only Android FirebaseFirestore client SDK + WriteBatch + Source.SERVER.
 * - Zero Cloud Functions, zero Admin SDK, zero billing upgrade.
 * - Never touches `employee_attendance` (historical attendance is strictly preserved).
 * - Never deletes or modifies Permanent Owner (`adminla000` / `ownerla000` / `nobix001@gmail.com`).
 */
class SparkEmployeeDeletionRepository(
    private val db: FirebaseFirestore,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        private const val TAG = "SparkEmployeeDeleteRepo"
    }

    constructor(context: Context) : this(db = resolveNamedFirestore(context))

    private fun academyMainDoc() = db.collection("academy").document("main")
    private fun employeesCollection() = academyMainDoc().collection("employees")
    private fun membersCollection() = academyMainDoc().collection("members")
    private fun invitationsCollection() = academyMainDoc().collection("account_invitations")
    private fun reservationsCollection() = academyMainDoc().collection("username_reservations")
    private fun loginDirectoryCollection() = academyMainDoc().collection("login_directory")
    private fun studentsCollection() = academyMainDoc().collection("students")
    private fun auditLogsCollection() = academyMainDoc().collection("audit_logs")

    private val coordinator = SparkEmployeeDeletionCoordinator(buildGateway())

    suspend fun previewEmployeeDeletion(
        caller: FirestoreAcademyMember?,
        employee: EmployeeEntity
    ): SparkInvitationResult<EmployeeDeletionPreview> =
        coordinator.previewDeletion(caller, employee)

    suspend fun deleteEmployeeSpark(
        caller: FirestoreAcademyMember?,
        employee: EmployeeEntity
    ): SparkInvitationResult<EmployeeDeletionOutcome> =
        coordinator.executeDeletion(caller, employee)

    private suspend fun getDocStrictServer(ref: DocumentReference): DocumentSnapshot =
        ref.get(Source.SERVER).await()

    private fun buildGateway(): SparkEmployeeDeletionGateway = object : SparkEmployeeDeletionGateway {
        override suspend fun inspectServerState(employee: EmployeeEntity): EmployeeDeletionInspectionSnapshot {
            val cleanEmployeeId = employee.employeeId.trim()
            val sanitizedDocId = sanitizeFirestoreId(cleanEmployeeId, "emp")
            val normalizedEmpId = normalizeUsername(cleanEmployeeId)

            // 1. Resolve exact server employee document(s) strictly from SERVER (never assume canonical doc ID)
            val resolvedEmployeeMap = linkedMapOf<String, ServerEmployeeRecord>()
            val directEmpSnap = getDocStrictServer(employeesCollection().document(sanitizedDocId))
            if (directEmpSnap.exists()) {
                resolvedEmployeeMap[directEmpSnap.id] = directEmpSnap.toServerEmployeeRecord()
            }
            val exactQuerySnap = employeesCollection()
                .whereEqualTo("employeeId", cleanEmployeeId)
                .get(Source.SERVER)
                .await()
            exactQuerySnap.documents.forEach { doc ->
                resolvedEmployeeMap[doc.id] = doc.toServerEmployeeRecord()
            }
            if (resolvedEmployeeMap.isEmpty()) {
                // Case-insensitive legacy doc fallback (OWNER/ADMIN has full list access on employees)
                val allEmpSnap = employeesCollection().get(Source.SERVER).await()
                allEmpSnap.documents.forEach { doc ->
                    val rec = doc.toServerEmployeeRecord()
                    if (normalizeUsername(rec.employeeId) == normalizedEmpId ||
                        normalizeUsername(rec.docId) == normalizeUsername(sanitizedDocId)
                    ) {
                        resolvedEmployeeMap[doc.id] = rec
                    }
                }
            }
            val employeeDocs = resolvedEmployeeMap.values.toList()

            val targetEntityIds = buildSet {
                if (cleanEmployeeId.isNotEmpty()) add(cleanEmployeeId)
                if (sanitizedDocId.isNotEmpty()) add(sanitizedDocId)
                employeeDocs.forEach { doc ->
                    if (doc.docId.isNotBlank()) add(doc.docId)
                    if (doc.employeeId.isNotBlank()) add(doc.employeeId)
                }
            }
            val normalizedTargetEntityIds = targetEntityIds.map { normalizeUsername(it) }.toSet()

            val targetAuthUids = buildSet {
                if (employee.authUid.isNotBlank()) add(employee.authUid.trim())
                employeeDocs.forEach { doc ->
                    if (doc.authUid.isNotBlank()) add(doc.authUid.trim())
                }
            }

            // 2. Resolve linked members strictly from SERVER
            val allMembersSnap = membersCollection().get(Source.SERVER).await()
            val candidateMembers = allMembersSnap.documents.mapNotNull { doc ->
                val rec = doc.toServerLinkedMemberRecord()
                val matchesAuthUid = rec.uid in targetAuthUids
                val matchesLinkedEntity = rec.linkedEntityType.equals("EMPLOYEE", ignoreCase = true) &&
                    rec.linkedEntityId.isNotBlank() &&
                    (rec.linkedEntityId in targetEntityIds ||
                        normalizeUsername(rec.linkedEntityId) in normalizedTargetEntityIds)
                val matchesUsername = normalizedEmpId.isNotEmpty() &&
                    normalizeUsername(rec.portalUserId) == normalizedEmpId
                if (matchesAuthUid || matchesLinkedEntity || matchesUsername) rec else null
            }
            val candidateMemberUids = candidateMembers.map { it.uid }.toSet()

            // 3. Resolve PENDING invitations strictly from SERVER
            val pendingInvMap = linkedMapOf<String, ServerPendingInvitationRecord>()
            val pendingQuerySnap = invitationsCollection()
                .whereEqualTo("status", SPARK_INVITE_STATUS_PENDING)
                .get(Source.SERVER)
                .await()
            pendingQuerySnap.documents.forEach { doc ->
                val rec = doc.toServerPendingInvitationRecord()
                val matchesEntity = rec.linkedEntityType.equals("EMPLOYEE", ignoreCase = true) &&
                    rec.linkedEntityId.isNotBlank() &&
                    (rec.linkedEntityId in targetEntityIds ||
                        normalizeUsername(rec.linkedEntityId) in normalizedTargetEntityIds)
                val matchesRecovery = rec.inviteType.equals(SPARK_INVITE_TYPE_RECOVERY, ignoreCase = true) &&
                    rec.targetPreviousUid in candidateMemberUids
                if (matchesEntity || matchesRecovery) {
                    pendingInvMap[rec.token] = rec
                }
            }

            // 4. Inspect candidate username_reservations & login_directory strictly from SERVER
            val candidateUsernames = buildSet {
                if (normalizedEmpId.isNotEmpty()) add(normalizedEmpId)
                candidateMembers.forEach { m ->
                    val u = normalizeUsername(m.portalUserId)
                    if (u.isNotEmpty()) add(u)
                }
                pendingInvMap.values.forEach { inv ->
                    val u = normalizeUsername(inv.portalUserId)
                    if (u.isNotEmpty()) add(u)
                }
            }.filter { username ->
                !isPermanentOwnerIdentifier(username) &&
                    SparkInvitationPolicy.validatePortalUserId(username) == null
            }

            val reservationsMap = linkedMapOf<String, ServerReservationRecord>()
            val loginDirMap = linkedMapOf<String, ServerLoginDirRecord>()
            for (username in candidateUsernames) {
                val resSnap = getDocStrictServer(reservationsCollection().document(username))
                if (resSnap.exists()) {
                    val resRec = resSnap.toServerReservationRecord(username)
                    reservationsMap[username] = resRec

                    // Ensure any PENDING invite referenced by this reservation is also loaded
                    listOf(resRec.invitationToken, resRec.pendingRecoveryToken)
                        .map { it.trim() }
                        .filter {
                            it.isNotEmpty() &&
                                it != LEGACY_BACKFILL_RESERVATION_SENTINEL &&
                                it !in pendingInvMap &&
                                SparkInvitationPolicy.isValidInviteToken(it)
                        }
                        .forEach { token ->
                            val invSnap = getDocStrictServer(invitationsCollection().document(token))
                            if (invSnap.exists()) {
                                val invRec = invSnap.toServerPendingInvitationRecord()
                                if (invRec.status.equals(SPARK_INVITE_STATUS_PENDING, ignoreCase = true)) {
                                    pendingInvMap[invRec.token] = invRec
                                }
                            }
                        }
                }

                val dirSnap = getDocStrictServer(loginDirectoryCollection().document(username))
                if (dirSnap.exists()) {
                    loginDirMap[username] = dirSnap.toServerLoginDirRecord(username)
                }
            }

            // 5. Resolve assigned students strictly from SERVER
            val allStudentsSnap = studentsCollection().get(Source.SERVER).await()
            val assignedStudents = allStudentsSnap.documents.mapNotNull { doc ->
                val assignedId = doc.getString("assignedTeacherId")?.trim().orEmpty()
                val assignedUid = doc.getString("assignedTeacherUid")?.trim().orEmpty()
                val matchesTeacherId = assignedId.isNotEmpty() &&
                    (assignedId in targetEntityIds || normalizeUsername(assignedId) in normalizedTargetEntityIds)
                val matchesTeacherUid = assignedUid.isNotEmpty() &&
                    (assignedUid in targetAuthUids || assignedUid in candidateMemberUids)
                if (matchesTeacherId || matchesTeacherUid) {
                    ServerAssignedStudentRecord(
                        docId = doc.id,
                        admissionNo = doc.getString("admissionNo")?.trim().orEmpty(),
                        name = doc.getString("name")?.trim().orEmpty(),
                        assignedTeacherId = assignedId,
                        assignedTeacherUid = assignedUid
                    )
                } else {
                    null
                }
            }

            return EmployeeDeletionInspectionSnapshot(
                targetEmployee = employee,
                employeeDocs = employeeDocs,
                linkedMembers = candidateMembers,
                pendingInvitations = pendingInvMap.values.toList(),
                reservationsByUsername = reservationsMap,
                loginDirectoriesByUsername = loginDirMap,
                assignedStudents = assignedStudents
            )
        }

        override suspend fun commitDeletion(
            caller: FirestoreAcademyMember,
            employee: EmployeeEntity,
            plan: EmployeeDeletionPlan
        ): EmployeeDeletionOutcome {
            val unassignPayload = mapOf<String, Any>(
                "assignedTeacherId" to UNASSIGNED_TEACHER_ID,
                "assignedTeacherName" to UNASSIGNED_TEACHER_NAME,
                "assignedTeacherUid" to "",
                "updatedAt" to FieldValue.serverTimestamp()
            )
            return executeScheduledDeletionBatches(
                caller = caller,
                employee = employee,
                plan = plan,
                clockMillis = clockMillis,
                executor = object : SparkEmployeeDeletionBatchExecutor {
                    override suspend fun commitOverflowStudentChunk(students: List<ServerAssignedStudentRecord>) {
                        val chunkBatch = db.batch()
                        students.forEach { student ->
                            chunkBatch.update(studentsCollection().document(student.docId), unassignPayload)
                        }
                        chunkBatch.commit().await()
                    }

                    override suspend fun commitFinalAtomicCoreBatch(
                        caller: FirestoreAcademyMember,
                        plan: EmployeeDeletionPlan,
                        finalBatchStudents: List<ServerAssignedStudentRecord>,
                        auditDocId: String,
                        auditPayload: Map<String, Any>
                    ) {
                        val batch = db.batch()

                        // 1. Delete resolved employee document(s)
                        plan.employeeDocIdsToDelete.forEach { docId ->
                            batch.delete(employeesCollection().document(docId))
                        }

                        // 2. Revoke pending invitations (NEW_ACCOUNT and RECOVERY)
                        plan.invitationTokensToRevoke.forEach { token ->
                            batch.update(
                                invitationsCollection().document(token),
                                SparkInvitationPolicy.buildRevokeInvitationPayload(caller.uid)
                            )
                        }

                        // 3. Delete linked non-Owner, non-Admin, non-self member document(s)
                        plan.memberUidsToDelete.forEach { memberUid ->
                            batch.delete(membersCollection().document(memberUid))
                        }

                        // 4. Delete owned username reservation(s) (same batch satisfies existsAfter/getAfter rules)
                        plan.reservationUsernamesToDelete.forEach { username ->
                            batch.delete(reservationsCollection().document(username))
                        }

                        // 5. Delete owned login directory entry(ies) (same batch satisfies !existsAfter(reservation))
                        plan.loginDirectoryUsernamesToDelete.forEach { username ->
                            batch.delete(loginDirectoryCollection().document(username))
                        }

                        // 6. Unassign teacher from remaining linked students fitting within the 500-op cap
                        finalBatchStudents.forEach { student ->
                            batch.update(studentsCollection().document(student.docId), unassignPayload)
                        }

                        // 7. Atomically append exactly ONE immutable verified EMPLOYEE_REMOVED audit log
                        batch.set(auditLogsCollection().document(auditDocId), auditPayload)

                        batch.commit().await()
                    }
                }
            )
        }
    }

    private fun DocumentSnapshot.toServerEmployeeRecord(): ServerEmployeeRecord =
        ServerEmployeeRecord(
            docId = id,
            employeeId = getString("employeeId")?.trim().orEmpty(),
            name = getString("name")?.trim().orEmpty(),
            email = getString("email")?.trim().orEmpty(),
            authUid = getString("authUid")?.trim().orEmpty()
        )

    private fun DocumentSnapshot.toServerLinkedMemberRecord(): ServerLinkedMemberRecord =
        ServerLinkedMemberRecord(
            uid = getString("uid")?.trim().orEmpty().ifBlank { id },
            role = getString("role")?.trim().orEmpty(),
            email = getString("email")?.trim().orEmpty(),
            portalUserId = getString("portalUserId")?.trim().orEmpty(),
            displayName = getString("displayName")?.trim().orEmpty(),
            isActive = getBoolean("isActive") == true,
            accountStatus = getString("accountStatus")?.trim().orEmpty().ifBlank { "ACTIVE" },
            supersededByUid = getString("supersededByUid")?.trim().orEmpty(),
            linkedEntityType = getString("linkedEntityType")?.trim(),
            linkedEntityId = getString("linkedEntityId")?.trim().orEmpty()
        )

    private fun DocumentSnapshot.toServerPendingInvitationRecord(): ServerPendingInvitationRecord =
        ServerPendingInvitationRecord(
            token = getString("token")?.trim().orEmpty().ifBlank { id },
            inviteType = getString("inviteType")?.trim().orEmpty().ifBlank { SPARK_INVITE_TYPE_NEW_ACCOUNT },
            status = getString("status")?.trim().orEmpty(),
            portalUserId = getString("portalUserId")?.trim().orEmpty(),
            role = getString("role")?.trim().orEmpty(),
            linkedEntityType = getString("linkedEntityType")?.trim(),
            linkedEntityId = getString("linkedEntityId")?.trim().orEmpty(),
            targetPreviousUid = getString("targetPreviousUid")?.trim().orEmpty()
        )

    private fun DocumentSnapshot.toServerReservationRecord(fallbackUsername: String): ServerReservationRecord =
        ServerReservationRecord(
            portalUserId = getString("portalUserId")?.trim().orEmpty().ifBlank { fallbackUsername },
            status = getString("status")?.trim().orEmpty(),
            role = getString("role")?.trim().orEmpty(),
            uid = getString("uid")?.trim().orEmpty(),
            invitationToken = getString("invitationToken")?.trim().orEmpty(),
            pendingRecoveryToken = getString("pendingRecoveryToken")?.trim().orEmpty(),
            linkedEntityType = getString("linkedEntityType")?.trim(),
            linkedEntityId = getString("linkedEntityId")?.trim().orEmpty()
        )

    private fun DocumentSnapshot.toServerLoginDirRecord(fallbackUsername: String): ServerLoginDirRecord =
        ServerLoginDirRecord(
            portalUserId = getString("portalUserId")?.trim().orEmpty().ifBlank { fallbackUsername },
            status = getString("status")?.trim().orEmpty(),
            authEmail = getString("authEmail")?.trim().orEmpty()
        )
}

interface SparkEmployeeDeletionBatchExecutor {
    suspend fun commitOverflowStudentChunk(students: List<ServerAssignedStudentRecord>)
    suspend fun commitFinalAtomicCoreBatch(
        caller: FirestoreAcademyMember,
        plan: EmployeeDeletionPlan,
        finalBatchStudents: List<ServerAssignedStudentRecord>,
        auditDocId: String,
        auditPayload: Map<String, Any>
    )
}

/**
 * Executes Spark employee deletion with overflow-first safe batch ordering:
 * 1. Computes dynamic final-batch capacity so the final WriteBatch never exceeds 500 operations.
 * 2. Commits all overflow student-unassignment chunks FIRST (safe, idempotent student updates only).
 *    If any overflow chunk fails, employee, member, reservation, login directory, invitations,
 *    and audit_logs remain completely untouched in Firestore (preventing partial deletion and
 *    preventing realtime Room listeners from pruning the employee prematurely).
 * 3. Only after every overflow chunk succeeds, commits the final atomic batch containing core
 *    deletions, pending invite revocations, remaining student unassignments, and ONE audit log.
 */
internal suspend fun executeScheduledDeletionBatches(
    caller: FirestoreAcademyMember,
    employee: EmployeeEntity,
    plan: EmployeeDeletionPlan,
    clockMillis: () -> Long,
    executor: SparkEmployeeDeletionBatchExecutor
): EmployeeDeletionOutcome {
    val now = Date(clockMillis())
    val dateStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)
    val timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(now)
    val actorId = caller.portalUserId.trim().ifBlank { caller.displayName.trim().ifBlank { caller.uid } }
    val actorRole = caller.role.trim().uppercase(Locale.ROOT).ifBlank { "ADMIN" }

    val schedule = SparkEmployeeDeletionPlanner.buildBatchSchedule(plan)

    val auditDocId = sanitizeFirestoreId(
        "log_${UUID.randomUUID().toString().replace("-", "").take(16)}",
        "log"
    )
    val auditPayload = mapOf<String, Any>(
        "actorId" to actorId.take(80),
        "actorUid" to caller.uid.take(128),
        "role" to actorRole.take(40),
        "action" to "EMPLOYEE_REMOVED",
        "details" to plan.auditDetails.take(500),
        "date" to dateStr.take(20),
        "time" to timeStr.take(20),
        "deviceInfo" to "Android Device",
        "createdAt" to FieldValue.serverTimestamp()
    )

    try {
        // Step 1: Commit overflow student-unassignment chunks FIRST (idempotent updates only)
        schedule.overflowStudentChunks.forEach { chunk ->
            executor.commitOverflowStudentChunk(chunk)
        }

        // Step 2: Commit final atomic batch LAST (core deletions + revocations + remaining students + ONE audit log)
        executor.commitFinalAtomicCoreBatch(
            caller = caller,
            plan = plan,
            finalBatchStudents = schedule.finalBatchStudents,
            auditDocId = auditDocId,
            auditPayload = auditPayload
        )
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Log.e("SparkEmployeeDeleteRepo", "Cloud-first employee deletion failed: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}")
        throw t
    }

    return EmployeeDeletionOutcome(
        employee = employee,
        plan = plan,
        auditDate = dateStr,
        auditTime = timeStr,
        actorId = actorId,
        actorRole = actorRole
    )
}

private fun resolveNamedFirestore(context: Context): FirebaseFirestore {
    val dbId = runCatching {
        context.applicationContext.getString(R.string.firestore_database_id).trim()
    }.getOrDefault("")
    return if (dbId.isNotEmpty()) {
        FirebaseFirestore.getInstance(dbId)
    } else {
        FirebaseFirestore.getInstance()
    }
}
