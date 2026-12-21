package com.example.data.firebase

import android.content.Context
import android.util.Log
import com.example.R
import com.example.data.model.EmployeeEntity
import com.example.data.model.StudentEntity
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.security.SecureRandom
import java.util.Locale

/**
 * Spark-compatible repository for Admin/Sub-Admin account invitation creation and revocation.
 *
 * Strictly Spark free-plan compatible:
 * - Zero Cloud Functions, Secret Manager, Admin SDK, or default/shared passwords.
 * - Does NOT create Firebase Auth users in Phase 2.
 * - Atomically writes `/academy/main/account_invitations/{token}` and
 *   `/academy/main/username_reservations/{portalUserId}` in a single Firestore WriteBatch.
 * - Atomically revokes PENDING invitations and releases the username reservation.
 */
class SparkInvitationRepository(
    private val db: FirebaseFirestore,
    private val secureRandom: SecureRandom = SecureRandom(),
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val pendingRegistrationStore: PendingStudentRegistrationStore? = null
) {
    companion object {
        private const val TAG = "SparkInvitationRepo"
        // Keeps every Firestore WriteBatch well within Firestore Security Rules' 20-call and 1000-expression limits.
        private const val INITIAL_INSTALLMENT_BATCH_CHUNK_SIZE = StudentRegistrationResumeCoordinator.CHUNK_SIZE
    }

    private val resumeCoordinator = StudentRegistrationResumeCoordinator(
        pendingStore = pendingRegistrationStore,
        clockMillis = clockMillis
    )

    constructor(context: Context) : this(
        db = resolveFirestore(context),
        pendingRegistrationStore = PendingStudentRegistrationStore.fromContext(context)
    )

    private fun academyMainDoc() = db.collection("academy").document("main")

    private fun accountInvitationsCollection() = academyMainDoc().collection("account_invitations")

    private fun accountInvitationDoc(token: String) = accountInvitationsCollection().document(token)

    private fun usernameReservationDoc(portalUserId: String) =
        academyMainDoc().collection("username_reservations").document(portalUserId)

    private fun loginDirectoryDoc(portalUserId: String) =
        academyMainDoc().collection("login_directory").document(portalUserId)

    private fun memberDoc(uid: String) =
        academyMainDoc().collection("members").document(uid)

    private fun employeeDoc(employeeId: String) =
        academyMainDoc().collection("employees").document(employeeId)

    private fun studentDoc(studentId: String) =
        academyMainDoc().collection("students").document(studentId)

    private fun feePaymentDoc(paymentId: String) =
        academyMainDoc().collection("fee_payments").document(paymentId)

    private fun feeInstallmentDoc(installmentId: String) =
        academyMainDoc().collection("fee_installments").document(installmentId)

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
     * Reads strictly from Firestore SERVER with zero offline-cache fallback so mandatory
     * post-write verification can never falsely succeed from local cache.
     */
    private suspend fun getDocumentStrictServer(docRef: DocumentReference): DocumentSnapshot =
        docRef.get(Source.SERVER).await()

    private fun buildCloudGateway(): StudentRegistrationCloudGateway = object : StudentRegistrationCloudGateway {
        override suspend fun getStudentServerState(studentDocId: String): ServerStudentRegistrationState {
            val snap = getDocumentStrictServer(studentDoc(studentDocId))
            if (!snap.exists()) return ServerStudentRegistrationState(exists = false)
            return ServerStudentRegistrationState(
                exists = true,
                admissionNo = snap.getString("admissionNo")?.trim().orEmpty(),
                name = snap.getString("name")?.trim().orEmpty(),
                contactNo = snap.getString("contactNo")?.trim().orEmpty(),
                address = snap.getString("address")?.trim().orEmpty(),
                fatherName = snap.getString("fatherName")?.trim().orEmpty(),
                motherName = snap.getString("motherName")?.trim().orEmpty(),
                courseName = snap.getString("courseName")?.trim().orEmpty(),
                branchName = snap.getString("branchName")?.trim().orEmpty().ifBlank { "Main Campus (Delhi)" },
                batchName = snap.getString("batchName")?.trim().orEmpty(),
                batchTiming = snap.getString("batchTiming")?.trim().orEmpty(),
                dateOfJoining = snap.getString("dateOfJoining")?.trim().orEmpty(),
                courseDuration = snap.getString("courseDuration")?.trim().orEmpty(),
                totalFees = snap.getDouble("totalFees") ?: 0.0,
                paidFees = snap.getDouble("paidFees") ?: 0.0,
                pendingFees = snap.getDouble("pendingFees") ?: 0.0,
                paymentPlan = snap.getString("paymentPlan")?.trim().orEmpty().ifBlank { "MONTHLY" },
                installmentCount = (snap.getLong("installmentCount") ?: 1L).toInt(),
                assignedTeacherId = snap.getString("assignedTeacherId")?.trim().orEmpty(),
                assignedTeacherUid = snap.getString("assignedTeacherUid")?.trim().orEmpty(),
                assignedTeacherName = snap.getString("assignedTeacherName")?.trim().orEmpty(),
                nextDueDate = snap.getString("nextDueDate")?.trim().orEmpty(),
                monthlyFeeAmount = snap.getDouble("monthlyFeeAmount") ?: 0.0,
                status = snap.getString("status")?.trim().orEmpty().ifBlank { "ACTIVE" },
                portalUserId = SparkInvitationPolicy.normalizePortalUserId(snap.getString("portalUserId").orEmpty()),
                portalAuthUid = snap.getString("portalAuthUid")?.trim().orEmpty(),
                createdByUid = snap.getString("createdByUid")?.trim().orEmpty(),
                initialScheduleSyncedCount = (snap.getLong("initialScheduleSyncedCount") ?: 0L).toInt().coerceAtLeast(0)
            )
        }

        override suspend fun getInvitationServerState(token: String): ServerInvitationState {
            val snap = getDocumentStrictServer(accountInvitationDoc(token))
            if (!snap.exists()) return ServerInvitationState(exists = false)
            return ServerInvitationState(
                exists = true,
                status = snap.getString("status")?.trim()?.uppercase(Locale.ROOT).orEmpty(),
                portalUserId = SparkInvitationPolicy.normalizePortalUserId(snap.getString("portalUserId").orEmpty()),
                linkedEntityId = snap.getString("linkedEntityId")?.trim().orEmpty(),
                displayName = snap.getString("displayName")?.trim().orEmpty(),
                createdByUid = snap.getString("createdByUid")?.trim().orEmpty(),
                createdByRole = snap.getString("createdByRole")?.trim()?.uppercase(Locale.ROOT).orEmpty(),
                createdAtMillis = snap.getTimestamp("createdAt")?.toDate()?.time ?: 0L,
                expiresAtMillis = snap.getTimestamp("expiresAt")?.toDate()?.time ?: 0L
            )
        }

        override suspend fun getExistingInstallmentIdsFromServer(installmentIds: List<String>): Set<String> {
            val found = mutableSetOf<String>()
            for (id in installmentIds) {
                val snap = getDocumentStrictServer(feeInstallmentDoc(id))
                if (snap.exists()) {
                    found.add(id)
                }
            }
            return found
        }

        override suspend fun commitInstallmentChunkWithCheckpoint(
            studentDocId: String,
            installmentsToCreate: List<com.example.data.model.FeeInstallmentEntity>,
            newSyncedCount: Int
        ) {
            val extraBatch = db.batch()
            installmentsToCreate.forEach { installment ->
                val installmentDoc = installment.toFirestoreDoc()
                extraBatch.set(feeInstallmentDoc(installmentDoc.id), installmentDoc.toCreateMap())
            }
            extraBatch.update(
                studentDoc(studentDocId),
                mapOf(
                    "initialScheduleSyncedCount" to newSyncedCount.toLong(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )
            extraBatch.commit().await()
        }
    }

    /**
     * Observes account invitations strictly aligned with Phase 1 Firestore Security Rules:
     * - OWNER / ADMIN: observes all `/academy/main/account_invitations`.
     * - SUB_ADMIN: observes ONLY invitations where `createdByUid == caller.uid`.
     * - Any other role or inactive member: returns an empty flow without querying Firestore.
     */
    fun observeInvitations(caller: FirestoreAcademyMember?): Flow<List<FirestoreAccountInvitation>> {
        if (caller == null || !caller.isAccountUsable()) return flowOf(emptyList())
        val role = caller.role.trim().uppercase(Locale.ROOT)
        if (role != "OWNER" && caller.mustChangePassword) return flowOf(emptyList())

        val query = when (role) {
            "OWNER", "ADMIN" -> accountInvitationsCollection()
            "SUB_ADMIN" -> accountInvitationsCollection().whereEqualTo("createdByUid", caller.uid)
            else -> return flowOf(emptyList())
        }

        return query.snapshots().map { snapshot ->
            snapshot.documents
                .mapNotNull { FirestoreAccountInvitation.fromSnapshot(it) }
                .sortedByDescending { it.createdAtMillis }
        }
    }

    /**
     * Performs a one-shot fetch of invitations matching [observeInvitations] access scope.
     */
    suspend fun fetchInvitationsOnce(
        caller: FirestoreAcademyMember?
    ): Result<List<FirestoreAccountInvitation>> {
        if (caller == null || !caller.isAccountUsable()) return Result.success(emptyList())
        val role = caller.role.trim().uppercase(Locale.ROOT)
        if (role != "OWNER" && caller.mustChangePassword) return Result.success(emptyList())

        val query = when (role) {
            "OWNER", "ADMIN" -> accountInvitationsCollection()
            "SUB_ADMIN" -> accountInvitationsCollection().whereEqualTo("createdByUid", caller.uid)
            else -> return Result.success(emptyList())
        }

        return try {
            val snap = try {
                query.get(Source.SERVER).await()
            } catch (e: FirebaseFirestoreException) {
                if (e.code == FirebaseFirestoreException.Code.UNAVAILABLE) {
                    query.get().await()
                } else {
                    throw e
                }
            }
            val list = snap.documents
                .mapNotNull { FirestoreAccountInvitation.fromSnapshot(it) }
                .sortedByDescending { it.createdAtMillis }
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to fetch account invitations: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}")
            Result.failure(t)
        }
    }

    private fun buildExistingEmployeeGateway(): ExistingEmployeeInvitationGateway =
        object : ExistingEmployeeInvitationGateway {
            override suspend fun inspectForInvitation(
                normalizedUsername: String,
                targetRole: String,
                explicitEmployeeId: String?,
                explicitEmployeeDocId: String?,
                requireExistingEmployee: Boolean
            ): UsernameLinkInspectionSnapshot {
                // 1. Inspect username_reservations/{normalizedUsername} from SERVER
                val resSnap = runWithDiagnosticLog(
                    operation = "inspectForInvitation.username_reservation",
                    username = normalizedUsername
                ) {
                    getDocumentStrictServer(usernameReservationDoc(normalizedUsername))
                }
                val reservationState = if (resSnap.exists()) {
                    ServerUsernameReservationState(
                        exists = true,
                        status = resSnap.getString("status")?.trim()?.uppercase(Locale.ROOT).orEmpty(),
                        invitationToken = resSnap.getString("invitationToken")?.trim().orEmpty(),
                        uid = resSnap.getString("uid")?.trim().orEmpty(),
                        role = resSnap.getString("role")?.trim()?.uppercase(Locale.ROOT).orEmpty(),
                        linkedEntityType = resSnap.getString("linkedEntityType")?.trim()?.takeIf { it.isNotEmpty() },
                        linkedEntityId = resSnap.getString("linkedEntityId")?.trim()?.takeIf { it.isNotEmpty() }
                    )
                } else {
                    ServerUsernameReservationState(exists = false)
                }

                // 2. If RESERVED with a non-sentinel token, inspect referenced account_invitations/{token}
                val referencedInvitationState = if (
                    reservationState.exists &&
                    reservationState.status == "RESERVED" &&
                    reservationState.invitationToken.isNotBlank() &&
                    reservationState.invitationToken != LEGACY_BACKFILL_RESERVATION_SENTINEL
                ) {
                    val invSnap = runWithDiagnosticLog(
                        operation = "inspectForInvitation.account_invitation",
                        username = normalizedUsername,
                        explicitSecrets = listOf(reservationState.invitationToken)
                    ) {
                        getDocumentStrictServer(accountInvitationDoc(reservationState.invitationToken))
                    }
                    if (invSnap.exists()) {
                        ServerReferencedInvitationState(
                            exists = true,
                            token = invSnap.id,
                            status = invSnap.getString("status")?.trim()?.uppercase(Locale.ROOT).orEmpty(),
                            expiresAtMillis = invSnap.getTimestamp("expiresAt")?.toDate()?.time ?: 0L,
                            role = invSnap.getString("role")?.trim()?.uppercase(Locale.ROOT).orEmpty(),
                            linkedEntityType = invSnap.getString("linkedEntityType")?.trim()?.takeIf { it.isNotEmpty() },
                            linkedEntityId = invSnap.getString("linkedEntityId")?.trim()?.takeIf { it.isNotEmpty() }
                        )
                    } else {
                        ServerReferencedInvitationState(exists = false, token = reservationState.invitationToken)
                    }
                } else {
                    ServerReferencedInvitationState(exists = false)
                }

                // 3. If CLAIMED with a UID, inspect members/{uid}
                val reservationMemberState = if (
                    reservationState.exists &&
                    reservationState.status == "CLAIMED" &&
                    reservationState.uid.isNotBlank()
                ) {
                    runWithDiagnosticLog(
                        operation = "inspectForInvitation.reservation_member",
                        username = normalizedUsername
                    ) {
                        parseMemberSnapshot(getDocumentStrictServer(memberDoc(reservationState.uid)))
                    }
                } else {
                    ServerMemberSnapshotState(exists = false)
                }

                // 4. Inspect login_directory/{normalizedUsername}
                val dirSnap = runWithDiagnosticLog(
                    operation = "inspectForInvitation.login_directory",
                    username = normalizedUsername
                ) {
                    getDocumentStrictServer(loginDirectoryDoc(normalizedUsername))
                }
                val loginDirState = if (dirSnap.exists()) {
                    ServerLoginDirectoryState(
                        exists = true,
                        status = dirSnap.getString("status")?.trim()?.uppercase(Locale.ROOT).orEmpty(),
                        authEmail = dirSnap.getString("authEmail")?.trim().orEmpty()
                    )
                } else {
                    ServerLoginDirectoryState(exists = false)
                }

                // 5. Inspect academy/main/members for any member owning this normalized username
                val allMembersSnap = runWithDiagnosticLog(
                    operation = "inspectForInvitation.members_list",
                    username = normalizedUsername
                ) {
                    academyMainDoc().collection("members").get(Source.SERVER).await()
                }
                val matchingMembers = allMembersSnap.documents
                    .map { parseMemberSnapshot(it) }
                    .filter {
                        it.exists &&
                            SparkInvitationPolicy.normalizePortalUserId(it.portalUserId) == normalizedUsername
                    }

                // 6. Resolve exact existing employee document when linking an employee or matching
                // an employee-role invitation (preserves exact doc ID, never creates duplicates).
                val shouldCheckEmployee = requireExistingEmployee ||
                    targetRole.trim().uppercase(Locale.ROOT) in EMPLOYEE_PROVISIONABLE_ROLES
                val employeeState: ServerEmployeeLinkState? = if (shouldCheckEmployee) {
                    runWithDiagnosticLog(
                        operation = "inspectForInvitation.resolve_employee",
                        username = normalizedUsername
                    ) {
                        resolveExistingEmployeeState(
                            explicitEmployeeId = explicitEmployeeId,
                            explicitEmployeeDocId = explicitEmployeeDocId,
                            normalizedUsername = normalizedUsername,
                            requireExistingEmployee = requireExistingEmployee
                        )
                    }
                } else {
                    null
                }

                return UsernameLinkInspectionSnapshot(
                    normalizedUsername = normalizedUsername,
                    reservation = reservationState,
                    referencedInvitation = referencedInvitationState,
                    reservationMember = reservationMemberState,
                    loginDirectory = loginDirState,
                    matchingMembersByUsername = matchingMembers,
                    targetEmployee = employeeState,
                    requireExistingEmployee = requireExistingEmployee
                )
            }

            override suspend fun executeStaleCleanup(
                callerUid: String,
                cleanupPlan: StaleReservationCleanupPlan
            ) {
                if (cleanupPlan.isEmpty) return
                val batch = db.batch()
                cleanupPlan.revokeExpiredInvitationToken?.let { expiredToken ->
                    batch.update(
                        accountInvitationDoc(expiredToken),
                        SparkInvitationPolicy.buildRevokeInvitationPayload(callerUid)
                    )
                }
                cleanupPlan.deleteReservationUsername?.let { username ->
                    batch.delete(usernameReservationDoc(username))
                }
                cleanupPlan.deleteOrphanedLoginDirectoryUsername?.let { username ->
                    batch.delete(loginDirectoryDoc(username))
                }
                cleanupPlan.clearDanglingEmployeeDocId?.let { empDocId ->
                    batch.update(
                        employeeDoc(empDocId),
                        mapOf(
                            "authUid" to "",
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
                runWithDiagnosticLog(
                    operation = "executeStaleCleanup.batchCommit",
                    username = cleanupPlan.deleteReservationUsername ?: cleanupPlan.deleteOrphanedLoginDirectoryUsername,
                    explicitSecrets = listOfNotNull(cleanupPlan.revokeExpiredInvitationToken)
                ) {
                    batch.commit().await()
                }
            }

            override suspend fun commitNewInvitation(
                caller: FirestoreAcademyMember,
                targetRole: String,
                normalizedUsername: String,
                displayName: String,
                linkedEntityType: String?,
                linkedEntityId: String?
            ): CreatedSparkInvitation {
                val callerRole = caller.role.trim().uppercase(Locale.ROOT)
                val normalizedRole = targetRole.trim().uppercase(Locale.ROOT)
                val nowMillis = clockMillis()
                val expiresAtMillis = SparkInvitationPolicy.computeExpiryMillis(nowMillis)
                val token = SparkInvitationPolicy.generateSecretToken(secureRandom)
                val syntheticAuthEmail = SparkInvitationPolicy.generateSyntheticAuthEmail(
                    rawPortalUserId = normalizedUsername,
                    random = secureRandom
                )
                val permissions = SparkInvitationPolicy.defaultPermissionsForRole(normalizedRole)

                val invitationPayload = SparkInvitationPolicy.buildCreateInvitationPayload(
                    token = token,
                    portalUserId = normalizedUsername,
                    authEmail = syntheticAuthEmail,
                    displayName = displayName,
                    role = normalizedRole,
                    permissions = permissions,
                    linkedEntityType = linkedEntityType,
                    linkedEntityId = linkedEntityId,
                    createdByUid = caller.uid,
                    createdByRole = callerRole,
                    expiresAtMillis = expiresAtMillis
                )

                val reservationPayload = SparkInvitationPolicy.buildCreateUsernameReservationPayload(
                    portalUserId = normalizedUsername,
                    role = normalizedRole,
                    invitationToken = token,
                    linkedEntityType = linkedEntityType,
                    linkedEntityId = linkedEntityId,
                    createdByUid = caller.uid
                )

                val batch = db.batch()
                batch.set(accountInvitationDoc(token), invitationPayload)
                batch.set(usernameReservationDoc(normalizedUsername), reservationPayload)
                runWithDiagnosticLog(
                    operation = "commitNewInvitation.batchCommit",
                    username = normalizedUsername,
                    explicitSecrets = listOf(token, syntheticAuthEmail)
                ) {
                    batch.commit().await()
                }

                val createdInvite = FirestoreAccountInvitation(
                    token = token,
                    inviteType = SPARK_INVITE_TYPE_NEW_ACCOUNT,
                    status = SPARK_INVITE_STATUS_PENDING,
                    portalUserId = normalizedUsername,
                    authEmail = syntheticAuthEmail,
                    displayName = displayName,
                    role = normalizedRole,
                    permissions = permissions,
                    linkedEntityType = linkedEntityType,
                    linkedEntityId = linkedEntityId,
                    targetPreviousUid = null,
                    createdByUid = caller.uid,
                    createdByRole = callerRole,
                    createdAtMillis = nowMillis,
                    expiresAtMillis = expiresAtMillis,
                    updatedAtMillis = nowMillis
                )
                val invitationUrl = SparkInvitationPolicy.buildTokenOnlyInvitationUrl(token)
                return CreatedSparkInvitation(
                    invitation = createdInvite,
                    invitationUrl = invitationUrl
                )
            }
        }

    private fun parseMemberSnapshot(snap: DocumentSnapshot): ServerMemberSnapshotState {
        if (!snap.exists()) return ServerMemberSnapshotState(exists = false)
        return ServerMemberSnapshotState(
            exists = true,
            uid = snap.id,
            role = snap.getString("role")?.trim()?.uppercase(Locale.ROOT).orEmpty(),
            portalUserId = snap.getString("portalUserId")?.trim().orEmpty(),
            isActive = snap.getBoolean("isActive") ?: false,
            accountStatus = snap.getString("accountStatus")?.trim().orEmpty().ifBlank { "ACTIVE" },
            supersededByUid = snap.getString("supersededByUid")?.trim().orEmpty(),
            linkedEntityId = snap.getString("linkedEntityId")?.trim().orEmpty()
        )
    }

    private suspend fun resolveExistingEmployeeState(
        explicitEmployeeId: String?,
        explicitEmployeeDocId: String?,
        normalizedUsername: String,
        requireExistingEmployee: Boolean
    ): ServerEmployeeLinkState? {
        val cleanExplicitEmpId = explicitEmployeeId?.trim().orEmpty()
        val cleanExplicitDocId = explicitEmployeeDocId?.trim().orEmpty()
        val normalizedExplicitId = SparkInvitationPolicy.normalizePortalUserId(cleanExplicitEmpId)

        // Query all employees from SERVER (OWNER/ADMIN has allow list) so we detect both exact
        // doc IDs, legacy/case-variant doc IDs, and accidental duplicate employee records safely.
        val allEmployeesSnap = academyMainDoc().collection("employees").get(Source.SERVER).await()
        val matchingDocs = allEmployeesSnap.documents.filter { doc ->
            val docEmpId = doc.getString("employeeId")?.trim().orEmpty()
            val normalizedDocEmpId = SparkInvitationPolicy.normalizePortalUserId(docEmpId)
            val normalizedDocId = SparkInvitationPolicy.normalizePortalUserId(doc.id)
            if (requireExistingEmployee) {
                (cleanExplicitDocId.isNotEmpty() && doc.id == cleanExplicitDocId) ||
                    (cleanExplicitEmpId.isNotEmpty() &&
                        (docEmpId.equals(cleanExplicitEmpId, ignoreCase = true) ||
                            doc.id.equals(cleanExplicitEmpId, ignoreCase = true) ||
                            normalizedDocEmpId == normalizedExplicitId ||
                            normalizedDocId == normalizedExplicitId))
            } else {
                normalizedDocEmpId == normalizedUsername || normalizedDocId == normalizedUsername
            }
        }

        if (matchingDocs.isEmpty()) {
            return if (requireExistingEmployee) {
                ServerEmployeeLinkState(
                    exists = false,
                    employeeId = cleanExplicitEmpId.ifBlank { cleanExplicitDocId }
                )
            } else {
                null
            }
        }

        if (matchingDocs.size > 1) {
            return ServerEmployeeLinkState(
                exists = true,
                docId = matchingDocs.first().id,
                employeeId = cleanExplicitEmpId.ifBlank {
                    matchingDocs.first().getString("employeeId")?.trim().orEmpty().ifBlank { normalizedUsername }
                },
                duplicateCount = matchingDocs.size
            )
        }

        val empSnap = matchingDocs.single()
        val empAuthUid = empSnap.getString("authUid")?.trim().orEmpty()
        val authUidMember = if (empAuthUid.isNotBlank()) {
            parseMemberSnapshot(getDocumentStrictServer(memberDoc(empAuthUid)))
        } else {
            null
        }
        return ServerEmployeeLinkState(
            exists = true,
            docId = empSnap.id,
            employeeId = empSnap.getString("employeeId")?.trim().orEmpty().ifBlank { empSnap.id },
            authUid = empAuthUid,
            authUidMember = authUidMember,
            duplicateCount = 1
        )
    }

    /**
     * Creates a single-use Spark invitation explicitly linked to an existing Firestore employee
     * record (preserving its exact document ID, profile fields, and all attendance/historical data).
     *
     * Strictly limited to OWNER and active ADMIN; role must be explicitly chosen
     * (`SUB_ADMIN`, `TEACHER`, or `STAFF` — never inferred from department).
     *
     * When a stale username reservation, orphaned login directory entry, or dangling employee
     * `authUid` is detected:
     * - If `recoverStaleReservation == false`: returns [SparkUsernameConflictCodes.STALE_RESERVATION_RECOVERABLE]
     *   without modifying any Firestore data.
     * - If `recoverStaleReservation == true`: safely clears only the verified stale records in an
     *   atomic WriteBatch and issues the fresh linked invitation.
     * - Never steals or overwrites any active invitation or active member account.
     */
    suspend fun createInvitationForExistingEmployee(
        caller: FirestoreAcademyMember?,
        employee: EmployeeEntity,
        targetRole: String,
        rawPortalUserId: String,
        recoverStaleReservation: Boolean = false
    ): SparkInvitationResult<CreatedSparkInvitation> {
        val normalizedUsername = SparkInvitationPolicy.normalizePortalUserId(rawPortalUserId)
        val candidateDocId = sanitizeFirestoreId(employee.employeeId, "emp")
        return try {
            val coordinator = ExistingEmployeeInvitationCoordinator(
                gateway = buildExistingEmployeeGateway(),
                clockMillis = clockMillis
            )
            coordinator.createOrRecoverInvitation(
                caller = caller,
                targetRole = targetRole,
                rawPortalUserId = rawPortalUserId,
                rawDisplayName = employee.name,
                linkedEntityType = "EMPLOYEE",
                linkedEntityId = candidateDocId,
                explicitEmployeeId = employee.employeeId.trim(),
                recoverStaleReservation = recoverStaleReservation
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(
                TAG,
                "Failed to create existing-employee Spark invitation for role=$targetRole: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}"
            )
            mapCreateFailure(t, normalizedUsername)
        }
    }

    /**
     * Creates a Spark single-use account invitation and permanently reserves the manually assigned
     * username in a single atomic Firestore WriteBatch.
     *
     * Does NOT create a Firebase Auth user or assign any password.
     */
    suspend fun createInvitation(
        caller: FirestoreAcademyMember?,
        targetRole: String,
        rawPortalUserId: String,
        rawDisplayName: String,
        linkedEntityType: String? = null,
        linkedEntityId: String? = null,
        existingMemberUsernames: Set<String> = emptySet(),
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
            val msg = when (callerRole) {
                "SUB_ADMIN" -> "Sub-Admin accounts can create STUDENT invitations only."
                else -> "You do not have permission to create $normalizedRole invitations."
            }
            return SparkInvitationResult.Error(message = msg, code = "PERMISSION_DENIED")
        }

        // OWNER and active ADMIN use the full conflict-checked server inspection & safe stale
        // recovery coordinator (also auto-linking to an existing unlinked employee if username
        // matches an employeeId for SUB_ADMIN/TEACHER/STAFF roles).
        if (callerRole == "OWNER" || callerRole == "ADMIN") {
            val normalizedUsername = SparkInvitationPolicy.normalizePortalUserId(rawPortalUserId)
            return try {
                val coordinator = ExistingEmployeeInvitationCoordinator(
                    gateway = buildExistingEmployeeGateway(),
                    clockMillis = clockMillis
                )
                coordinator.createOrRecoverInvitation(
                    caller = caller,
                    targetRole = normalizedRole,
                    rawPortalUserId = rawPortalUserId,
                    rawDisplayName = rawDisplayName,
                    linkedEntityType = linkedEntityType,
                    linkedEntityId = linkedEntityId,
                    explicitEmployeeId = null,
                    recoverStaleReservation = recoverStaleReservation
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(
                    TAG,
                    "Failed to create Spark invitation for role=$normalizedRole: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}"
                )
                mapCreateFailure(t, normalizedUsername)
            }
        }

        // SUB_ADMIN path: strictly STUDENT invitations only; stale reservation recovery is
        // restricted to OWNER/ADMIN so SUB_ADMIN can never inspect or delete global reservations.
        if (recoverStaleReservation) {
            return SparkInvitationResult.Error(
                message = "Only Admin Main Account or an active Admin can recover stale username reservations.",
                code = SparkUsernameConflictCodes.PERMISSION_DENIED
            )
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
        val linkError = SparkInvitationPolicy.validateLinkedEntity(
            callerRole = callerRole,
            targetRole = normalizedRole,
            linkedEntityType = cleanLinkedType,
            linkedEntityId = cleanLinkedId
        )
        if (linkError != null) {
            return SparkInvitationResult.Error(message = linkError, code = "INVALID_LINK")
        }

        // Fast client-side check against already-known active member usernames
        if (existingMemberUsernames.any { SparkInvitationPolicy.normalizePortalUserId(it) == normalizedUsername }) {
            return SparkInvitationResult.Error(
                message = "Username '$normalizedUsername' is already assigned to an existing academy member.",
                code = "DUPLICATE_USERNAME"
            )
        }

        return try {
            val nowMillis = clockMillis()
            val expiresAtMillis = SparkInvitationPolicy.computeExpiryMillis(nowMillis)
            val token = SparkInvitationPolicy.generateSecretToken(secureRandom)
            val syntheticAuthEmail = SparkInvitationPolicy.generateSyntheticAuthEmail(
                rawPortalUserId = normalizedUsername,
                random = secureRandom
            )
            val permissions = SparkInvitationPolicy.defaultPermissionsForRole(normalizedRole)

            val invitationPayload = SparkInvitationPolicy.buildCreateInvitationPayload(
                token = token,
                portalUserId = normalizedUsername,
                authEmail = syntheticAuthEmail,
                displayName = cleanDisplayName,
                role = normalizedRole,
                permissions = permissions,
                linkedEntityType = cleanLinkedType,
                linkedEntityId = cleanLinkedId,
                createdByUid = caller.uid,
                createdByRole = callerRole,
                expiresAtMillis = expiresAtMillis
            )

            val reservationPayload = SparkInvitationPolicy.buildCreateUsernameReservationPayload(
                portalUserId = normalizedUsername,
                role = normalizedRole,
                invitationToken = token,
                linkedEntityType = cleanLinkedType,
                linkedEntityId = cleanLinkedId,
                createdByUid = caller.uid
            )

            val batch = db.batch()
            batch.set(accountInvitationDoc(token), invitationPayload)
            batch.set(usernameReservationDoc(normalizedUsername), reservationPayload)
            runWithDiagnosticLog(
                operation = "createInvitation.subAdminBatchCommit",
                username = normalizedUsername,
                explicitSecrets = listOf(token, syntheticAuthEmail)
            ) {
                batch.commit().await()
            }

            val createdInvite = FirestoreAccountInvitation(
                token = token,
                inviteType = SPARK_INVITE_TYPE_NEW_ACCOUNT,
                status = SPARK_INVITE_STATUS_PENDING,
                portalUserId = normalizedUsername,
                authEmail = syntheticAuthEmail,
                displayName = cleanDisplayName,
                role = normalizedRole,
                permissions = permissions,
                linkedEntityType = cleanLinkedType,
                linkedEntityId = cleanLinkedId,
                targetPreviousUid = null,
                createdByUid = caller.uid,
                createdByRole = callerRole,
                createdAtMillis = nowMillis,
                expiresAtMillis = expiresAtMillis,
                updatedAtMillis = nowMillis
            )
            val invitationUrl = SparkInvitationPolicy.buildTokenOnlyInvitationUrl(token)

            SparkInvitationResult.Success(
                CreatedSparkInvitation(
                    invitation = createdInvite,
                    invitationUrl = invitationUrl
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to create Spark invitation for role=$normalizedRole: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}")
            mapCreateFailure(t, normalizedUsername)
        }
    }

    /**
     * Atomically creates a new unlinked `/academy/main/students/{docId}` record alongside its
     * single-use Spark STUDENT invitation, username reservation, and any initial admission
     * `fee_payments` and `fee_installments` in ONE Firestore WriteBatch.
     *
     * Matches Phase 1 & Phase 7 `firestore.rules`:
     * - If the username is taken, admissionNo exists, or caller lacks permission, NOTHING is written.
     * - Uses deterministic initial receipt ID (`REC-INIT-<studentDocId>`) and deterministic installment
     *   IDs so retries never create duplicate fee records.
     * - Works for OWNER, ADMIN, and permitted SUB_ADMIN (`canCreateStudents == true`) without
     *   granting SUB_ADMIN read/update/delete access to fee collections.
     */
    suspend fun createStudentRecordAndInvitation(
        caller: FirestoreAcademyMember?,
        student: StudentEntity,
        rawPortalUserId: String,
        existingMemberUsernames: Set<String> = emptySet(),
        collectedBy: String? = null
    ): SparkInvitationResult<CreatedStudentRegistration> {
        if (caller == null || !caller.isAccountUsable()) {
            return SparkInvitationResult.Error(
                message = "Your account is not active or verified to register students.",
                code = "UNAUTHORIZED"
            )
        }
        val callerRole = caller.role.trim().uppercase(Locale.ROOT)
        val subAdminAllowed = callerRole != "SUB_ADMIN" || (caller.permissions?.canCreateStudents == true)
        if (!SparkInvitationPolicy.canCreateInvitationForRole(caller, "STUDENT") ||
            !caller.canCreateRole("STUDENT") ||
            !subAdminAllowed
        ) {
            return SparkInvitationResult.Error(
                message = "You do not have permission to register students and issue student invitations.",
                code = "PERMISSION_DENIED"
            )
        }

        val installmentCountError = StudentInitialFeeSchedulePlanner.validateInstallmentCount(
            paymentPlan = student.paymentPlan,
            installmentCount = student.installmentCount
        )
        if (installmentCountError != null) {
            return SparkInvitationResult.Error(
                message = installmentCountError,
                code = "INVALID_INSTALLMENT_COUNT"
            )
        }

        val usernameError = SparkInvitationPolicy.validatePortalUserId(rawPortalUserId)
        if (usernameError != null) {
            return SparkInvitationResult.Error(message = usernameError, code = "INVALID_USERNAME")
        }
        val normalizedUsername = SparkInvitationPolicy.normalizePortalUserId(rawPortalUserId)

        val displayNameError = SparkInvitationPolicy.validateDisplayName(student.name)
        if (displayNameError != null) {
            return SparkInvitationResult.Error(message = displayNameError, code = "INVALID_NAME")
        }
        val cleanDisplayName = student.name.trim()
        val normalizedInstCount = StudentInitialFeeSchedulePlanner.normalizeInstallmentCount(
            paymentPlan = student.paymentPlan,
            installmentCount = student.installmentCount
        )

        val unlinkedStudent = student.copy(
            admissionNo = student.admissionNo.trim(),
            name = cleanDisplayName,
            installmentCount = normalizedInstCount,
            userId = normalizedUsername,
            portalAuthUid = ""
        )
        val firestoreStudentDoc = unlinkedStudent.toFirestoreDoc()
        val studentDocId = firestoreStudentDoc.id

        val linkError = SparkInvitationPolicy.validateLinkedEntity(
            callerRole = callerRole,
            targetRole = "STUDENT",
            linkedEntityType = "STUDENT",
            linkedEntityId = studentDocId
        )
        if (linkError != null) {
            return SparkInvitationResult.Error(message = linkError, code = "INVALID_LINK")
        }

        // If a matching local checkpoint exists for this exact student + username, route directly to
        // idempotent resume instead of blocking on duplicate username/admission checks.
        val existingCheckpoint = pendingRegistrationStore?.findMatching(
            admissionNo = unlinkedStudent.admissionNo,
            rawPortalUserId = normalizedUsername
        )
        if (existingCheckpoint != null &&
            (callerRole in setOf("OWNER", "ADMIN") || existingCheckpoint.createdByUid == caller.uid)
        ) {
            return resumePendingStudentRegistration(caller = caller, studentDocId = existingCheckpoint.studentDocId)
        }

        if (existingMemberUsernames.any { SparkInvitationPolicy.normalizePortalUserId(it) == normalizedUsername }) {
            return SparkInvitationResult.Error(
                message = "Username '$normalizedUsername' is already assigned to an existing academy member.",
                code = "DUPLICATE_USERNAME"
            )
        }

        val effectiveCollector = collectedBy?.trim()?.takeIf { it.isNotBlank() }
            ?: caller.portalUserId.trim().takeIf { it.isNotBlank() }
            ?: callerRole
        val feeBundle = StudentInitialFeeSchedulePlanner.build(
            student = unlinkedStudent,
            creatorId = effectiveCollector
        )

        return try {
            val gateway = buildCloudGateway()
            val existingStudentState = gateway.getStudentServerState(studentDocId)
            if (existingStudentState.exists) {
                return SparkInvitationResult.Error(
                    message = "Admission number '${unlinkedStudent.admissionNo}' already exists in cloud records.",
                    code = "DUPLICATE_ADMISSION"
                )
            }

            if (callerRole == "OWNER" || callerRole == "ADMIN") {
                val existingReservation = getDocumentPreferServer(usernameReservationDoc(normalizedUsername))
                if (existingReservation.exists()) {
                    val status = existingReservation.getString("status")?.uppercase(Locale.ROOT) ?: "RESERVED"
                    val detail = if (status == "CLAIMED") {
                        "Username '$normalizedUsername' is already assigned to an active account."
                    } else {
                        "Username '$normalizedUsername' already has a pending invitation. Revoke the existing invitation first to reuse it."
                    }
                    return SparkInvitationResult.Error(message = detail, code = "DUPLICATE_USERNAME")
                }
            }

            val nowMillis = clockMillis()
            val expiresAtMillis = SparkInvitationPolicy.computeExpiryMillis(nowMillis)
            val token = SparkInvitationPolicy.generateSecretToken(secureRandom)
            val syntheticAuthEmail = SparkInvitationPolicy.generateSyntheticAuthEmail(
                rawPortalUserId = normalizedUsername,
                random = secureRandom
            )

            val invitationPayload = SparkInvitationPolicy.buildCreateInvitationPayload(
                token = token,
                portalUserId = normalizedUsername,
                authEmail = syntheticAuthEmail,
                displayName = cleanDisplayName,
                role = "STUDENT",
                permissions = null,
                linkedEntityType = "STUDENT",
                linkedEntityId = studentDocId,
                createdByUid = caller.uid,
                createdByRole = callerRole,
                expiresAtMillis = expiresAtMillis
            )

            val reservationPayload = SparkInvitationPolicy.buildCreateUsernameReservationPayload(
                portalUserId = normalizedUsername,
                role = "STUDENT",
                invitationToken = token,
                linkedEntityType = "STUDENT",
                linkedEntityId = studentDocId,
                createdByUid = caller.uid
            )

            val firstInstallmentChunk = feeBundle.installments.take(INITIAL_INSTALLMENT_BATCH_CHUNK_SIZE)
            val checkpoint = PendingStudentRegistration(
                studentDocId = studentDocId,
                student = unlinkedStudent,
                portalUserId = normalizedUsername,
                invitationToken = token,
                invitationCreatedAtMillis = nowMillis,
                invitationExpiresAtMillis = expiresAtMillis,
                createdByUid = caller.uid,
                createdByRole = callerRole,
                collectorId = effectiveCollector,
                expectedInstallmentCount = feeBundle.installments.size,
                lastSyncedInstallmentCount = 0,
                updatedAtMillis = nowMillis
            )

            // Flush restart-safe encrypted checkpoint synchronously BEFORE Batch 1 hits the network
            // so process death or dropped ACK between Batch 1 and continuation batches can always be
            // resumed. Never fall back to plaintext and never silently ignore a failed checkpoint save.
            StudentRegistrationResumeCoordinator.persistInitialCheckpointOrError(
                pendingStore = pendingRegistrationStore,
                checkpoint = checkpoint
            )?.let { checkpointErr ->
                return checkpointErr
            }

            val batch = db.batch()
            batch.set(
                studentDoc(studentDocId),
                firestoreStudentDoc.copy(
                    createdByUid = caller.uid,
                    initialScheduleSyncedCount = 0L
                ).toCreateMap()
            )
            batch.set(accountInvitationDoc(token), invitationPayload)
            batch.set(usernameReservationDoc(normalizedUsername), reservationPayload)
            feeBundle.initialPayment?.let { payment ->
                val paymentDoc = payment.toFirestoreDoc()
                batch.set(feePaymentDoc(paymentDoc.id), paymentDoc.toCreateMap())
            }
            firstInstallmentChunk.forEach { installment ->
                val installmentDoc = installment.toFirestoreDoc()
                batch.set(feeInstallmentDoc(installmentDoc.id), installmentDoc.toCreateMap())
            }

            val postBatch1State: ServerStudentRegistrationState = try {
                batch.commit().await()
                if (pendingRegistrationStore != null &&
                    !pendingRegistrationStore.updateSyncedCount(studentDocId, firstInstallmentChunk.size, clockMillis())
                ) {
                    Log.w(TAG, "Encrypted checkpoint progress update could not be persisted locally after Batch 1.")
                }
                ServerStudentRegistrationState(
                    exists = true,
                    admissionNo = unlinkedStudent.admissionNo,
                    portalUserId = normalizedUsername,
                    portalAuthUid = "",
                    createdByUid = caller.uid,
                    initialScheduleSyncedCount = 0
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // Verify whether Batch 1 actually committed on server before a dropped ACK
                val observed = runCatching { gateway.getStudentServerState(studentDocId) }.getOrNull()
                if (observed != null &&
                    observed.exists &&
                    observed.portalUserId == normalizedUsername &&
                    observed.createdByUid == caller.uid
                ) {
                    if (pendingRegistrationStore != null &&
                        !pendingRegistrationStore.updateSyncedCount(
                            studentDocId,
                            observed.initialScheduleSyncedCount,
                            clockMillis()
                        )
                    ) {
                        Log.w(TAG, "Encrypted checkpoint progress update could not be persisted locally after Batch 1 recovery.")
                    }
                    observed
                } else {
                    if (observed != null && !observed.exists) {
                        pendingRegistrationStore?.remove(studentDocId)
                    }
                    Log.e(TAG, "Failed Batch 1 student registration+invitation: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}")
                    return mapCreateFailure(t, normalizedUsername)
                }
            }

            resumeCoordinator.completeAndVerify(
                caller = caller,
                checkpoint = checkpoint.copy(lastSyncedInstallmentCount = postBatch1State.initialScheduleSyncedCount),
                feeBundle = feeBundle,
                initialServerState = postBatch1State,
                resumedFromPending = false,
                gateway = gateway
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Failed atomic student registration+invitation: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}")
            mapCreateFailure(t, normalizedUsername)
        }
    }

    /**
     * Resumes an interrupted multi-batch student registration from its persistent local checkpoint
     * (even after full app restart). Completes only missing installments for the EXACT same student,
     * invitation, and username reservation, verifies every expected initial installment in Firestore,
     * and only then clears the checkpoint and returns Success.
     */
    suspend fun resumePendingStudentRegistration(
        caller: FirestoreAcademyMember?,
        studentDocId: String
    ): SparkInvitationResult<CreatedStudentRegistration> {
        if (caller == null || !caller.isAccountUsable()) {
            return SparkInvitationResult.Error(
                message = "Your account is not active or verified to resume student registrations.",
                code = "UNAUTHORIZED"
            )
        }
        val callerRole = caller.role.trim().uppercase(Locale.ROOT)
        val subAdminAllowed = callerRole != "SUB_ADMIN" || (caller.permissions?.canCreateStudents == true)
        if (!SparkInvitationPolicy.canCreateInvitationForRole(caller, "STUDENT") ||
            !caller.canCreateRole("STUDENT") ||
            !subAdminAllowed
        ) {
            return SparkInvitationResult.Error(
                message = "You do not have permission to resume student registrations.",
                code = "PERMISSION_DENIED"
            )
        }

        val checkpoint = pendingRegistrationStore?.findByStudentDocId(studentDocId)
            ?: return SparkInvitationResult.Error(
                message = "No pending interrupted registration was found to resume.",
                code = StudentRegistrationResumeCoordinator.CODE_RESUME_UNAVAILABLE
            )

        if (callerRole == "SUB_ADMIN" && checkpoint.createdByUid != caller.uid) {
            return SparkInvitationResult.Error(
                message = "Only the original creator Sub-Admin or an Admin/Owner can resume this student registration.",
                code = "PERMISSION_DENIED"
            )
        }

        return try {
            val gateway = buildCloudGateway()
            val serverStudent = gateway.getStudentServerState(checkpoint.studentDocId)
            if (!serverStudent.exists) {
                // Batch 1 never committed before the crash — clear stale checkpoint and run fresh registration cleanly.
                pendingRegistrationStore.remove(checkpoint.studentDocId)
                return createStudentRecordAndInvitation(
                    caller = caller,
                    student = checkpoint.student,
                    rawPortalUserId = checkpoint.portalUserId,
                    existingMemberUsernames = emptySet(),
                    collectedBy = checkpoint.collectorId
                )
            }

            // Strictly validate checkpoint against Source.SERVER student record and rebuild schedule
            // exclusively from verified server values before any continuation write is attempted.
            val verifiedPlan = when (
                val validation = resumeCoordinator.validateAndReconstructResumePlan(
                    caller = caller,
                    checkpoint = checkpoint,
                    serverStudent = serverStudent
                )
            ) {
                is SparkInvitationResult.Error -> return validation
                is SparkInvitationResult.Success -> validation.data
            }

            resumeCoordinator.completeAndVerify(
                caller = caller,
                checkpoint = checkpoint,
                feeBundle = verifiedPlan.feeBundle,
                initialServerState = serverStudent,
                resumedFromPending = true,
                gateway = gateway
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to resume pending student registration: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}")
            SparkInvitationResult.Error(
                message = "Could not resume registration for Admission #${checkpoint.student.admissionNo}: ${formatError("resuming registration", t)}",
                code = StudentRegistrationResumeCoordinator.CODE_CONTINUATION_FAILED
            )
        }
    }

    /**
     * Creates a single-use Spark `RECOVERY` invitation for an existing non-Owner academy member.
     *
     * Strictly enforces Phase 1 recovery rules:
     * - Only OWNER and active ADMIN may issue recovery invitations.
     * - Reads the authoritative `/academy/main/members/{targetUid}` document to match exact
     *   `role`, `permissions`, `portalUserId`, and `linkedEntityId` without inference or drift.
     * - Generates a fresh 256-bit token and a new 128-bit-nonce synthetic Auth email guaranteed
     *   different from the member's previous email.
     * - Atomically attaches `pendingRecoveryToken` to the existing `CLAIMED` username reservation,
     *   or creates the Phase 1 legacy-recovery backfill reservation if none exists yet.
     * - Never overwrites another UID's reservation or active pending recovery token.
     */
    suspend fun createRecoveryInvitation(
        caller: FirestoreAcademyMember?,
        targetMember: FirestoreAcademyMember
    ): SparkInvitationResult<CreatedSparkInvitation> {
        val permError = SparkInvitationPolicy.validateRecoveryInvitationPermission(caller, targetMember)
        if (permError != null) {
            return SparkInvitationResult.Error(message = permError, code = "PERMISSION_DENIED")
        }
        val actor = caller!!
        val callerRole = actor.role.trim().uppercase(Locale.ROOT)

        return try {
            val memberSnap = getDocumentPreferServer(memberDoc(targetMember.uid))
            if (!memberSnap.exists()) {
                return SparkInvitationResult.Error(
                    message = "Member record no longer exists in Firestore.",
                    code = "NOT_FOUND"
                )
            }
            val freshMember = FirestoreAcademyMember.fromSnapshot(memberSnap)
                ?: return SparkInvitationResult.Error(
                    message = "Member document could not be parsed safely.",
                    code = "INVALID_MEMBER"
                )

            val freshCheckError = SparkInvitationPolicy.validateRecoveryInvitationPermission(actor, freshMember)
            if (freshCheckError != null) {
                return SparkInvitationResult.Error(message = freshCheckError, code = "PERMISSION_DENIED")
            }

            val normalizedUsername = SparkInvitationPolicy.normalizePortalUserId(freshMember.portalUserId)
            val normalizedRole = freshMember.role.trim().uppercase(Locale.ROOT)
            val cleanDisplayName = freshMember.displayName.trim().ifBlank { normalizedUsername }

            // Preserve the exact stored permissions map (or null) so checkInvitePermissionsMatch() passes verbatim
            val rawPermissionsField = memberSnap.get("permissions") as? Map<*, *>
            val exactPermissions: Map<String, Boolean>? = rawPermissionsField?.entries?.mapNotNull { (k, v) ->
                val key = k as? String ?: return@mapNotNull null
                val boolVal = v as? Boolean ?: return@mapNotNull null
                key to boolVal
            }?.toMap()

            // Determine linkedEntityType/linkedEntityId strictly from the authoritative member document
            val cleanLinkedId = freshMember.linkedEntityId.trim().takeIf { it.isNotEmpty() }
            val resolvedLinkedType: String? = if (cleanLinkedId != null) {
                val explicit = freshMember.linkedEntityType?.trim()?.uppercase(Locale.ROOT)
                when {
                    explicit == "EMPLOYEE" || explicit == "STUDENT" -> explicit
                    normalizedRole == "STUDENT" -> "STUDENT"
                    normalizedRole in setOf("SUB_ADMIN", "TEACHER", "STAFF") -> "EMPLOYEE"
                    else -> null
                }
            } else {
                null
            }
            val effectiveLinkedId = if (resolvedLinkedType != null) cleanLinkedId else null

            // Validate linked entity consistency before creating recovery invitation so activation succeeds cleanly
            if (resolvedLinkedType == "EMPLOYEE" && effectiveLinkedId != null) {
                val empSnap = getDocumentPreferServer(employeeDoc(effectiveLinkedId))
                val existingAuthUid = empSnap.getString("authUid")?.trim().orEmpty()
                if (!empSnap.exists() || existingAuthUid != freshMember.uid) {
                    return SparkInvitationResult.Error(
                        message = "Linked employee record '$effectiveLinkedId' does not match this member's UID. Refresh and verify records before recovery.",
                        code = "LINK_MISMATCH"
                    )
                }
            } else if (resolvedLinkedType == "STUDENT" && effectiveLinkedId != null) {
                val stuSnap = getDocumentPreferServer(studentDoc(effectiveLinkedId))
                val existingPortalAuthUid = stuSnap.getString("portalAuthUid")?.trim().orEmpty()
                if (!stuSnap.exists() || existingPortalAuthUid != freshMember.uid) {
                    return SparkInvitationResult.Error(
                        message = "Linked student record '$effectiveLinkedId' does not match this member's UID. Refresh and verify records before recovery.",
                        code = "LINK_MISMATCH"
                    )
                }
            }

            // Inspect username_reservations/{portalUserId} to verify ownership and prevent overwrites
            val resRef = usernameReservationDoc(normalizedUsername)
            val resSnap = getDocumentPreferServer(resRef)
            val reservationExists = resSnap.exists()
            if (reservationExists) {
                val resStatus = resSnap.getString("status")?.trim()?.uppercase(Locale.ROOT) ?: ""
                val resUid = resSnap.getString("uid")?.trim().orEmpty()
                val existingPendingRecovery = resSnap.getString("pendingRecoveryToken")?.trim()
                if (resStatus != "CLAIMED" || resUid != freshMember.uid) {
                    return SparkInvitationResult.Error(
                        message = "Username reservation for '$normalizedUsername' does not match this member's UID. Recovery blocked to protect username ownership.",
                        code = "RESERVATION_MISMATCH"
                    )
                }
                if (!existingPendingRecovery.isNullOrBlank()) {
                    return SparkInvitationResult.Error(
                        message = "A recovery invitation is already pending for '$normalizedUsername'. Revoke the existing pending recovery invitation first.",
                        code = "RECOVERY_ALREADY_PENDING"
                    )
                }
            }

            val nowMillis = clockMillis()
            val expiresAtMillis = SparkInvitationPolicy.computeExpiryMillis(nowMillis)
            val token = SparkInvitationPolicy.generateSecretToken(secureRandom)
            var syntheticAuthEmail = SparkInvitationPolicy.generateSyntheticAuthEmail(
                rawPortalUserId = normalizedUsername,
                random = secureRandom
            )
            // Guarantee new synthetic email differs from previous email (required by matchesRecoveryTargetMember)
            if (syntheticAuthEmail.equals(freshMember.email, ignoreCase = true)) {
                syntheticAuthEmail = SparkInvitationPolicy.generateSyntheticAuthEmail(
                    rawPortalUserId = normalizedUsername,
                    random = secureRandom
                )
            }

            val invitationPayload = SparkInvitationPolicy.buildCreateRecoveryInvitationPayload(
                token = token,
                portalUserId = normalizedUsername,
                authEmail = syntheticAuthEmail,
                displayName = cleanDisplayName,
                role = normalizedRole,
                permissions = exactPermissions,
                linkedEntityType = resolvedLinkedType,
                linkedEntityId = effectiveLinkedId,
                targetPreviousUid = freshMember.uid,
                createdByUid = actor.uid,
                createdByRole = callerRole,
                expiresAtMillis = expiresAtMillis
            )

            val batch = db.batch()
            batch.set(accountInvitationDoc(token), invitationPayload)
            if (reservationExists) {
                batch.update(
                    resRef,
                    mapOf(
                        "pendingRecoveryToken" to token,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            } else {
                val backfillResPayload = SparkInvitationPolicy.buildLegacyRecoveryBackfillReservationPayload(
                    portalUserId = normalizedUsername,
                    role = normalizedRole,
                    recoveryToken = token,
                    targetPreviousUid = freshMember.uid,
                    linkedEntityType = resolvedLinkedType,
                    linkedEntityId = effectiveLinkedId,
                    createdByUid = actor.uid
                )
                batch.set(resRef, backfillResPayload)
            }
            batch.commit().await()

            val createdInvite = FirestoreAccountInvitation(
                token = token,
                inviteType = SPARK_INVITE_TYPE_RECOVERY,
                status = SPARK_INVITE_STATUS_PENDING,
                portalUserId = normalizedUsername,
                authEmail = syntheticAuthEmail,
                displayName = cleanDisplayName,
                role = normalizedRole,
                permissions = exactPermissions,
                linkedEntityType = resolvedLinkedType,
                linkedEntityId = effectiveLinkedId,
                targetPreviousUid = freshMember.uid,
                createdByUid = actor.uid,
                createdByRole = callerRole,
                createdAtMillis = nowMillis,
                expiresAtMillis = expiresAtMillis,
                updatedAtMillis = nowMillis
            )
            SparkInvitationResult.Success(
                CreatedSparkInvitation(
                    invitation = createdInvite,
                    invitationUrl = SparkInvitationPolicy.buildTokenOnlyInvitationUrl(token)
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to create Spark recovery invitation: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}")
            SparkInvitationResult.Error(
                message = formatError("creating recovery invitation", t),
                code = extractFirestoreCode(t)
            )
        }
    }

    /**
     * Spark-compatible member Activate / Deactivate using direct Firestore rules:
     * - Updates `/academy/main/members/{uid}` (`isActive`, `accountStatus`, `updatedAt`).
     * - If `/academy/main/login_directory/{portalUserId}` exists, updates its `status` (`ACTIVE`/`INACTIVE`)
     *   in the same atomic WriteBatch while leaving `authEmail` immutable.
     * - Rejects modifying permanent OWNER, self, or SUPERSEDED recovery accounts.
     */
    suspend fun setMemberActiveSpark(
        caller: FirestoreAcademyMember?,
        targetMember: FirestoreAcademyMember,
        targetActive: Boolean
    ): SparkInvitationResult<Boolean> {
        val actionLabel = if (targetActive) "activate" else "deactivate"
        val permError = SparkInvitationPolicy.validateMemberLifecycleAction(caller, targetMember, actionLabel)
        if (permError != null) {
            val code = if (targetMember.accountStatus.equals("SUPERSEDED", ignoreCase = true) ||
                targetMember.supersededByUid.isNotBlank()
            ) "SUPERSEDED" else "PERMISSION_DENIED"
            return SparkInvitationResult.Error(message = permError, code = code)
        }
        if (targetMember.accountStatus.equals("SUPERSEDED", ignoreCase = true) ||
            targetMember.supersededByUid.isNotBlank()
        ) {
            return SparkInvitationResult.Error(
                message = "Superseded accounts have been permanently replaced by a newer recovery account and cannot be reactivated or modified.",
                code = "SUPERSEDED"
            )
        }

        return try {
            // Re-verify live server member status before mutating so stale client snapshots
            // can never attempt to reactivate or alter a SUPERSEDED account.
            val freshMemberSnap = getDocumentPreferServer(memberDoc(targetMember.uid))
            if (!freshMemberSnap.exists()) {
                return SparkInvitationResult.Error(
                    message = "Member account no longer exists.",
                    code = "NOT_FOUND"
                )
            }
            val liveStatus = freshMemberSnap.getString("accountStatus").orEmpty()
            val liveSupersededBy = freshMemberSnap.getString("supersededByUid").orEmpty()
            if (liveStatus.equals("SUPERSEDED", ignoreCase = true) || liveSupersededBy.isNotBlank()) {
                return SparkInvitationResult.Error(
                    message = "Superseded accounts have been permanently replaced by a newer recovery account and cannot be reactivated or modified.",
                    code = "SUPERSEDED"
                )
            }

            val normalizedUsername = SparkInvitationPolicy.normalizePortalUserId(targetMember.portalUserId)
            val canCheckDir = SparkInvitationPolicy.validatePortalUserId(normalizedUsername) == null
            val dirSnap = if (canCheckDir) {
                getDocumentPreferServer(loginDirectoryDoc(normalizedUsername))
            } else {
                null
            }
            val shouldUpdateDir = dirSnap != null &&
                dirSnap.exists() &&
                dirSnap.getString("authEmail")?.equals(targetMember.email, ignoreCase = true) == true

            val batch = db.batch()
            batch.update(
                memberDoc(targetMember.uid),
                SparkInvitationPolicy.buildMemberActiveTogglePayload(targetActive)
            )
            if (shouldUpdateDir) {
                batch.update(
                    loginDirectoryDoc(normalizedUsername),
                    SparkInvitationPolicy.buildLoginDirectoryStatusPayload(targetActive)
                )
            }
            batch.commit().await()
            SparkInvitationResult.Success(targetActive)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to $actionLabel member on Spark: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}")
            SparkInvitationResult.Error(
                message = formatError("${actionLabel}ing member", t),
                code = extractFirestoreCode(t)
            )
        }
    }

    /**
     * Spark-compatible member removal using direct Firestore rules:
     * - Deletes `/academy/main/members/{uid}` so the account immediately loses all academy data access.
     * - Atomically deletes `/academy/main/username_reservations/{portalUserId}` (when CLAIMED for `target.uid`)
     *   and `/academy/main/login_directory/{portalUserId}` (when present and reservation is released).
     * - Preserves all linked employee/student historical records (attendance, fees, interviews),
     *   clearing only `authUid`/`portalAuthUid` when linked to `target.uid` so records can be re-linked later.
     * - Note: On Firebase Spark (no Admin SDK), the underlying Firebase Auth UID remains auth-only
     *   with zero Firestore access until optionally deleted in Firebase Console.
     */
    suspend fun deleteMemberSpark(
        caller: FirestoreAcademyMember?,
        targetMember: FirestoreAcademyMember
    ): SparkInvitationResult<Unit> {
        val permError = SparkInvitationPolicy.validateMemberLifecycleAction(caller, targetMember, "delete")
        if (permError != null) {
            return SparkInvitationResult.Error(message = permError, code = "PERMISSION_DENIED")
        }

        return try {
            val normalizedUsername = SparkInvitationPolicy.normalizePortalUserId(targetMember.portalUserId)
            val validUsername = SparkInvitationPolicy.validatePortalUserId(normalizedUsername) == null

            val resSnap = if (validUsername) {
                getDocumentPreferServer(usernameReservationDoc(normalizedUsername))
            } else {
                null
            }
            val ownsClaimedReservation = resSnap != null &&
                resSnap.exists() &&
                resSnap.getString("status")?.equals("CLAIMED", ignoreCase = true) == true &&
                resSnap.getString("uid")?.trim() == targetMember.uid

            val dirSnap = if (validUsername) {
                getDocumentPreferServer(loginDirectoryDoc(normalizedUsername))
            } else {
                null
            }
            val shouldDeleteDir = dirSnap != null &&
                dirSnap.exists() &&
                (ownsClaimedReservation || resSnap == null || !resSnap.exists())

            // Check if target is linked to an employee or student record to unlink cleanly without deleting history
            val cleanLinkedId = targetMember.linkedEntityId.trim().takeIf { it.isNotEmpty() }
            val normalizedRole = targetMember.role.trim().uppercase(Locale.ROOT)
            val resolvedLinkedType = if (cleanLinkedId != null) {
                val explicit = targetMember.linkedEntityType?.trim()?.uppercase(Locale.ROOT)
                when {
                    explicit == "EMPLOYEE" || explicit == "STUDENT" -> explicit
                    normalizedRole == "STUDENT" -> "STUDENT"
                    normalizedRole in setOf("SUB_ADMIN", "TEACHER", "STAFF") -> "EMPLOYEE"
                    else -> null
                }
            } else {
                null
            }

            var unlinkEmployeeId: String? = null
            var unlinkStudentId: String? = null
            if (resolvedLinkedType == "EMPLOYEE" && cleanLinkedId != null) {
                val empSnap = getDocumentPreferServer(employeeDoc(cleanLinkedId))
                if (empSnap.exists() && empSnap.getString("authUid")?.trim() == targetMember.uid) {
                    unlinkEmployeeId = cleanLinkedId
                }
            } else if (resolvedLinkedType == "STUDENT" && cleanLinkedId != null) {
                val stuSnap = getDocumentPreferServer(studentDoc(cleanLinkedId))
                if (stuSnap.exists() && stuSnap.getString("portalAuthUid")?.trim() == targetMember.uid) {
                    unlinkStudentId = cleanLinkedId
                }
            }

            val batch = db.batch()
            batch.delete(memberDoc(targetMember.uid))
            if (ownsClaimedReservation) {
                batch.delete(usernameReservationDoc(normalizedUsername))
            }
            if (shouldDeleteDir) {
                batch.delete(loginDirectoryDoc(normalizedUsername))
            }
            if (unlinkEmployeeId != null) {
                batch.update(
                    employeeDoc(unlinkEmployeeId),
                    mapOf(
                        "authUid" to "",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            if (unlinkStudentId != null) {
                batch.update(
                    studentDoc(unlinkStudentId),
                    mapOf(
                        "portalAuthUid" to "",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            batch.commit().await()
            SparkInvitationResult.Success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to delete member on Spark: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}")
            SparkInvitationResult.Error(
                message = formatError("deleting member", t),
                code = extractFirestoreCode(t)
            )
        }
    }

    /**
     * Atomically revokes a PENDING invitation and releases its username reservation (or clears
     * `pendingRecoveryToken` for RECOVERY invitations) in a single Firestore WriteBatch.
     */
    suspend fun revokeInvitation(
        caller: FirestoreAcademyMember?,
        invitation: FirestoreAccountInvitation
    ): SparkInvitationResult<Unit> {
        if (!SparkInvitationPolicy.canRevokeInvitation(caller, invitation)) {
            return SparkInvitationResult.Error(
                message = "You do not have permission to revoke this invitation.",
                code = "PERMISSION_DENIED"
            )
        }
        val callerUid = caller!!.uid

        return try {
            val batch = db.batch()
            batch.update(
                accountInvitationDoc(invitation.token),
                SparkInvitationPolicy.buildRevokeInvitationPayload(callerUid)
            )
            if (invitation.inviteType == SPARK_INVITE_TYPE_NEW_ACCOUNT) {
                batch.delete(usernameReservationDoc(invitation.portalUserId))
            } else if (invitation.inviteType == SPARK_INVITE_TYPE_RECOVERY) {
                batch.update(
                    usernameReservationDoc(invitation.portalUserId),
                    mapOf(
                        "pendingRecoveryToken" to null,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            batch.commit().await()
            SparkInvitationResult.Success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to revoke Spark invitation: ${SecurityLogSanitizer.sanitizeThrowableSummary(t)}")
            SparkInvitationResult.Error(
                message = formatError("revoking invitation", t),
                code = extractFirestoreCode(t)
            )
        }
    }

    private inline fun <T> runWithDiagnosticLog(
        operation: String,
        username: String? = null,
        explicitSecrets: Collection<String> = emptyList(),
        block: () -> T
    ): T {
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            logDiagnosticFailure(
                operation = operation,
                t = t,
                username = username,
                explicitSecrets = explicitSecrets
            )
            throw t
        }
    }

    private fun logDiagnosticFailure(
        operation: String,
        t: Throwable,
        username: String? = null,
        explicitSecrets: Collection<String> = emptyList()
    ) {
        val fsEx = generateSequence(t) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        val errorCode = fsEx?.code?.name ?: SecurityLogSanitizer.extractSafeErrorCode(t)
        val rawMsg = fsEx?.message ?: t.message
        val sanitizedMsg = SecurityLogSanitizer.sanitizeMessage(rawMsg, explicitSecrets)
            .ifBlank { "No message" }
        val userLabel = username?.takeIf { it.isNotBlank() } ?: "-"
        InviteDiagnosticBuffer.record(
            operation = operation,
            username = userLabel,
            errorCode = errorCode,
            sanitizedMessage = sanitizedMsg,
            explicitSecrets = explicitSecrets
        )
        Log.e(
            TAG,
            "INVITE_DIAG op=$operation username=$userLabel code=$errorCode message=$sanitizedMsg"
        )
    }

    private fun mapCreateFailure(
        t: Throwable,
        normalizedUsername: String
    ): SparkInvitationResult.Error {
        logDiagnosticFailure(
            operation = "mapCreateFailure",
            t = t,
            username = normalizedUsername
        )
        val fsEx = generateSequence(t) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (fsEx != null && fsEx.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
            return SparkInvitationResult.Error(
                message = "Could not create invitation for '$normalizedUsername'. " +
                    "This username may already be reserved/taken, or your role does not permit this invitation.",
                code = fsEx.code.name
            )
        }
        return SparkInvitationResult.Error(
            message = formatError("creating invitation", t),
            code = extractFirestoreCode(t)
        )
    }

    private fun extractFirestoreCode(t: Throwable): String? {
        return generateSequence(t) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
            ?.code
            ?.name
    }

    private fun formatError(operation: String, t: Throwable): String {
        val fsEx = generateSequence(t) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (fsEx != null) {
            return when (fsEx.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                    "Permission denied while $operation."
                FirebaseFirestoreException.Code.UNAVAILABLE ->
                    "Network unavailable while $operation. Please check your internet connection and try again."
                FirebaseFirestoreException.Code.UNAUTHENTICATED ->
                    "Your sign-in session expired. Please sign out and sign in again."
                FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
                    "Server request timed out while $operation. Please try again."
                else ->
                    "Unable to complete $operation (${fsEx.code.name})."
            }
        }
        val safeMsg = SecurityLogSanitizer.sanitizeMessage(t.localizedMessage)
        return safeMsg.takeIf { it.isNotBlank() }
            ?: "Unexpected error while $operation."
    }
}

private fun resolveFirestore(context: Context): FirebaseFirestore {
    val dbId = runCatching {
        context.applicationContext.getString(R.string.firestore_database_id).trim()
    }.getOrDefault("")
    return if (dbId.isNotEmpty()) {
        FirebaseFirestore.getInstance(dbId)
    } else {
        FirebaseFirestore.getInstance()
    }
}
