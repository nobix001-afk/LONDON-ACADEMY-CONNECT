package com.example.data.firebase

import android.util.Log
import com.example.data.model.FeeInstallmentEntity
import com.example.data.model.StudentEntity
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import java.util.Locale
import kotlin.math.abs

data class ServerStudentRegistrationState(
    val exists: Boolean,
    val admissionNo: String = "",
    val name: String = "",
    val contactNo: String = "",
    val address: String = "",
    val fatherName: String = "",
    val motherName: String = "",
    val courseName: String = "",
    val branchName: String = "Main Campus (Delhi)",
    val batchName: String = "",
    val batchTiming: String = "",
    val dateOfJoining: String = "",
    val courseDuration: String = "",
    val totalFees: Double = 0.0,
    val paidFees: Double = 0.0,
    val pendingFees: Double = 0.0,
    val paymentPlan: String = "MONTHLY",
    val installmentCount: Int = 1,
    val assignedTeacherId: String = "",
    val assignedTeacherUid: String = "",
    val assignedTeacherName: String = "",
    val nextDueDate: String = "",
    val monthlyFeeAmount: Double = 0.0,
    val status: String = "ACTIVE",
    val portalUserId: String = "",
    val portalAuthUid: String = "",
    val createdByUid: String = "",
    val initialScheduleSyncedCount: Int = 0
) {
    /**
     * Reconstructs an authoritative [StudentEntity] strictly from `Source.SERVER` Firestore fields.
     * Local-only DPDP media URIs (photo / Aadhaar) may optionally be retained from [localMediaSource],
     * while all identity, financial, plan, and scheduling fields come exclusively from the server.
     */
    fun toAuthoritativeStudentEntity(localMediaSource: StudentEntity? = null): StudentEntity {
        val normalizedPlan = paymentPlan.trim().ifBlank { "MONTHLY" }
        val normalizedCount = StudentInitialFeeSchedulePlanner.normalizeInstallmentCount(
            paymentPlan = normalizedPlan,
            installmentCount = installmentCount
        )
        return StudentEntity(
            admissionNo = admissionNo.trim(),
            name = name.trim(),
            contactNo = contactNo.trim(),
            address = address.trim(),
            fatherName = fatherName.trim(),
            motherName = motherName.trim(),
            studentPhotoUri = localMediaSource?.studentPhotoUri.orEmpty(),
            aadhaarCardUri = localMediaSource?.aadhaarCardUri.orEmpty(),
            courseName = courseName.trim(),
            branchName = branchName.trim().ifBlank { "Main Campus (Delhi)" },
            batchName = batchName.trim(),
            batchTiming = batchTiming.trim(),
            dateOfJoining = dateOfJoining.trim(),
            courseDuration = courseDuration.trim(),
            totalFees = totalFees.coerceAtLeast(0.0),
            paidFees = paidFees.coerceAtLeast(0.0),
            pendingFees = pendingFees.coerceAtLeast(0.0),
            paymentPlan = normalizedPlan,
            installmentCount = normalizedCount,
            assignedTeacherId = assignedTeacherId.trim(),
            assignedTeacherName = assignedTeacherName.trim(),
            userId = SparkInvitationPolicy.normalizePortalUserId(portalUserId),
            nextDueDate = nextDueDate.trim(),
            monthlyFeeAmount = monthlyFeeAmount.coerceAtLeast(0.0),
            status = status.trim().ifBlank { "ACTIVE" },
            portalAuthUid = portalAuthUid.trim(),
            assignedTeacherUid = assignedTeacherUid.trim()
        )
    }
}

data class ServerInvitationState(
    val exists: Boolean,
    val status: String = "",
    val portalUserId: String = "",
    val linkedEntityId: String = "",
    val displayName: String = "",
    val createdByUid: String = "",
    val createdByRole: String = "",
    val createdAtMillis: Long = 0L,
    val expiresAtMillis: Long = 0L
)

data class VerifiedServerResumePlan(
    val serverStudentEntity: StudentEntity,
    val feeBundle: InitialStudentFeeBundle
)

/**
 * Minimal Firestore boundary for multi-batch student registration continuation and server verification.
 * Enables deterministic JVM testing of interrupted registrations, app restarts, dropped ACKs,
 * tampered checkpoints, and repeated retries without mocking Firebase SDK internals.
 */
interface StudentRegistrationCloudGateway {
    suspend fun getStudentServerState(studentDocId: String): ServerStudentRegistrationState
    suspend fun getInvitationServerState(token: String): ServerInvitationState
    suspend fun getExistingInstallmentIdsFromServer(installmentIds: List<String>): Set<String>
    suspend fun commitInstallmentChunkWithCheckpoint(
        studentDocId: String,
        installmentsToCreate: List<FeeInstallmentEntity>,
        newSyncedCount: Int
    )
}

/**
 * Coordinates idempotent continuation, server-authoritative resume validation, and mandatory
 * server verification for multi-batch initial student installment schedules (>6 installments, up to 24).
 */
class StudentRegistrationResumeCoordinator(
    private val pendingStore: PendingStudentRegistrationStore?,
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        private const val TAG = "StudentRegResume"
        const val CHUNK_SIZE = 6
        const val CODE_CONTINUATION_FAILED = "CONTINUATION_FAILED"
        const val CODE_CONTINUATION_WINDOW_EXPIRED = "CONTINUATION_WINDOW_EXPIRED"
        const val CODE_VERIFICATION_FAILED = "VERIFICATION_FAILED"
        const val CODE_RESUME_UNAVAILABLE = "RESUME_UNAVAILABLE"
        const val CODE_CHECKPOINT_MISMATCH = "CHECKPOINT_MISMATCH"
        const val CODE_CHECKPOINT_STORAGE_FAILED = "CHECKPOINT_STORAGE_FAILED"
        private const val FEE_MATCH_EPSILON = 0.01

        fun buildCheckpointStorageError(admissionNo: String): SparkInvitationResult.Error =
            SparkInvitationResult.Error(
                message = "Could not securely encrypt and save the local registration checkpoint for Admission #$admissionNo. " +
                    "No cloud student record was created. Please retry registration; if device security storage was reset, restart the app and try again.",
                code = CODE_CHECKPOINT_STORAGE_FAILED
            )

        /**
         * Persists the initial encrypted local checkpoint before Batch 1 commits.
         * Never falls back to plaintext and returns a clear recoverable error if encrypted storage fails.
         */
        fun persistInitialCheckpointOrError(
            pendingStore: PendingStudentRegistrationStore?,
            checkpoint: PendingStudentRegistration
        ): SparkInvitationResult.Error? {
            if (pendingStore == null) return null
            val saved = pendingStore.saveOrUpdate(checkpoint)
            if (!saved) {
                Log.w(TAG, "Encrypted local checkpoint save failed before Batch 1; aborting registration safely.")
                return buildCheckpointStorageError(checkpoint.student.admissionNo)
            }
            return null
        }
    }

    /**
     * Validates a local [PendingStudentRegistration] checkpoint against the authoritative
     * `Source.SERVER` [ServerStudentRegistrationState] BEFORE any continuation writes occur,
     * and reconstructs the installment schedule strictly from verified server values.
     *
     * Rejects tampered or mismatched checkpoints safely without writing any Firestore/Room records.
     */
    fun validateAndReconstructResumePlan(
        caller: FirestoreAcademyMember,
        checkpoint: PendingStudentRegistration,
        serverStudent: ServerStudentRegistrationState
    ): SparkInvitationResult<VerifiedServerResumePlan> {
        val callerRole = caller.role.trim().uppercase(Locale.ROOT)
        if (!serverStudent.exists) {
            return SparkInvitationResult.Error(
                message = "Cloud student record #${checkpoint.student.admissionNo} was not found on Firestore server.",
                code = CODE_RESUME_UNAVAILABLE
            )
        }
        if (serverStudent.portalAuthUid.isNotBlank()) {
            pendingStore?.remove(checkpoint.studentDocId)
            return SparkInvitationResult.Error(
                message = "Student #${checkpoint.student.admissionNo} has already activated their account.",
                code = CODE_RESUME_UNAVAILABLE
            )
        }

        val serverAdmissionNo = serverStudent.admissionNo.trim()
        val checkpointAdmissionNo = checkpoint.student.admissionNo.trim()
        if (serverAdmissionNo.isEmpty() || serverAdmissionNo != checkpointAdmissionNo) {
            pendingStore?.remove(checkpoint.studentDocId)
            return SparkInvitationResult.Error(
                message = "Saved checkpoint admission number does not match Firestore server records. Resume aborted safely.",
                code = CODE_CHECKPOINT_MISMATCH
            )
        }

        val serverPortalUserId = SparkInvitationPolicy.normalizePortalUserId(serverStudent.portalUserId)
        val checkpointPortalUserId = SparkInvitationPolicy.normalizePortalUserId(checkpoint.portalUserId)
        if (serverPortalUserId.isEmpty() || serverPortalUserId != checkpointPortalUserId) {
            pendingStore?.remove(checkpoint.studentDocId)
            return SparkInvitationResult.Error(
                message = "Cloud student record #$checkpointAdmissionNo belongs to a different username and cannot be resumed.",
                code = CODE_CHECKPOINT_MISMATCH
            )
        }

        val serverCreatorUid = serverStudent.createdByUid.trim()
        val checkpointCreatorUid = checkpoint.createdByUid.trim()
        if (serverCreatorUid.isEmpty() || serverCreatorUid != checkpointCreatorUid) {
            pendingStore?.remove(checkpoint.studentDocId)
            return SparkInvitationResult.Error(
                message = "Saved checkpoint creator does not match the Firestore student record. Resume aborted safely.",
                code = CODE_CHECKPOINT_MISMATCH
            )
        }
        if (callerRole == "SUB_ADMIN" && serverCreatorUid != caller.uid) {
            return SparkInvitationResult.Error(
                message = "You cannot resume a student registration created by another account.",
                code = "PERMISSION_DENIED"
            )
        }

        val serverPlan = serverStudent.paymentPlan.trim().uppercase(Locale.US)
        val checkpointPlan = checkpoint.student.paymentPlan.trim().uppercase(Locale.US)
        if (serverPlan.isEmpty() || serverPlan != checkpointPlan) {
            pendingStore?.remove(checkpoint.studentDocId)
            return SparkInvitationResult.Error(
                message = "Saved checkpoint payment plan does not match Firestore server records. Resume aborted safely.",
                code = CODE_CHECKPOINT_MISMATCH
            )
        }

        val serverInstValidationError = StudentInitialFeeSchedulePlanner.validateInstallmentCount(
            paymentPlan = serverStudent.paymentPlan,
            installmentCount = serverStudent.installmentCount
        )
        if (serverInstValidationError != null) {
            pendingStore?.remove(checkpoint.studentDocId)
            return SparkInvitationResult.Error(
                message = "Firestore student record has an invalid installment configuration ($serverInstValidationError). Resume aborted safely.",
                code = CODE_CHECKPOINT_MISMATCH
            )
        }

        val normalizedServerInstCount = StudentInitialFeeSchedulePlanner.normalizeInstallmentCount(
            paymentPlan = serverStudent.paymentPlan,
            installmentCount = serverStudent.installmentCount
        )
        val normalizedCheckpointInstCount = StudentInitialFeeSchedulePlanner.normalizeInstallmentCount(
            paymentPlan = checkpoint.student.paymentPlan,
            installmentCount = checkpoint.student.installmentCount
        )
        val expectedServerInstallments = if (serverStudent.pendingFees > 0.0) normalizedServerInstCount else 0
        if (normalizedServerInstCount != normalizedCheckpointInstCount ||
            expectedServerInstallments != checkpoint.expectedInstallmentCount
        ) {
            pendingStore?.remove(checkpoint.studentDocId)
            return SparkInvitationResult.Error(
                message = "Saved checkpoint installment count does not match Firestore server records. Resume aborted safely.",
                code = CODE_CHECKPOINT_MISMATCH
            )
        }

        if (serverStudent.pendingFees < 0.0 ||
            serverStudent.paidFees < 0.0 ||
            serverStudent.totalFees < 0.0 ||
            abs(serverStudent.pendingFees - checkpoint.student.pendingFees) > FEE_MATCH_EPSILON ||
            abs(serverStudent.paidFees - checkpoint.student.paidFees) > FEE_MATCH_EPSILON ||
            abs(serverStudent.totalFees - checkpoint.student.totalFees) > FEE_MATCH_EPSILON
        ) {
            pendingStore?.remove(checkpoint.studentDocId)
            return SparkInvitationResult.Error(
                message = "Saved checkpoint fee amounts do not match Firestore server records. Resume aborted safely.",
                code = CODE_CHECKPOINT_MISMATCH
            )
        }

        // Reconstruct StudentEntity and installment schedule strictly from verified Source.SERVER values.
        val serverStudentEntity = serverStudent.toAuthoritativeStudentEntity(localMediaSource = checkpoint.student)
        val reconstructedBundle = StudentInitialFeeSchedulePlanner.build(
            student = serverStudentEntity,
            creatorId = checkpoint.collectorId
        )
        return SparkInvitationResult.Success(
            VerifiedServerResumePlan(
                serverStudentEntity = serverStudentEntity,
                feeBundle = reconstructedBundle
            )
        )
    }

    /**
     * Completes any missing installments for an already-created student/invitation/reservation
     * in atomic chunks of up to 6 (paired with server-verified `initialScheduleSyncedCount`
     * advancement), then verifies every expected initial installment in Firestore before clearing
     * the local pending checkpoint and returning Success.
     */
    suspend fun completeAndVerify(
        caller: FirestoreAcademyMember,
        checkpoint: PendingStudentRegistration,
        feeBundle: InitialStudentFeeBundle,
        initialServerState: ServerStudentRegistrationState,
        resumedFromPending: Boolean,
        gateway: StudentRegistrationCloudGateway
    ): SparkInvitationResult<CreatedStudentRegistration> {
        val callerRole = caller.role.trim().uppercase(Locale.ROOT)
        val canReadFees = callerRole in setOf("OWNER", "ADMIN") ||
            (callerRole == "SUB_ADMIN" && caller.permissions?.canViewFees == true)

        val effectiveFeeBundle: InitialStudentFeeBundle
        val verifiedStudentEntity: StudentEntity
        if (resumedFromPending) {
            when (val validated = validateAndReconstructResumePlan(caller, checkpoint, initialServerState)) {
                is SparkInvitationResult.Error -> return validated
                is SparkInvitationResult.Success -> {
                    effectiveFeeBundle = validated.data.feeBundle
                    verifiedStudentEntity = validated.data.serverStudentEntity
                }
            }
        } else {
            effectiveFeeBundle = feeBundle
            verifiedStudentEntity = checkpoint.student
        }

        val expectedCount = effectiveFeeBundle.installments.size
        val expectedIds = effectiveFeeBundle.installments.map { it.toFirestoreDoc().id }
        var currentSynced = initialServerState.initialScheduleSyncedCount.coerceIn(0, expectedCount)

        // Batch 1 creates the student with initialScheduleSyncedCount = 0 alongside installments 1..min(6, N).
        // Confirm Batch 1's installments exist on the Firestore server via a zero-write checkpoint advance
        // (0 -> min(6, N)), which Firestore rules only permit if every installment 1..min(6, N) exists.
        if (currentSynced == 0 && expectedCount > 0) {
            val batch1Target = minOf(CHUNK_SIZE, expectedCount)
            var confirmed = false
            var lastConfirmError: Throwable? = null
            var confirmAttempt = 0
            while (confirmAttempt < 2 && !confirmed) {
                confirmAttempt++
                try {
                    gateway.commitInstallmentChunkWithCheckpoint(
                        studentDocId = checkpoint.studentDocId,
                        installmentsToCreate = emptyList(),
                        newSyncedCount = batch1Target
                    )
                    currentSynced = batch1Target
                    pendingStore?.updateSyncedCount(checkpoint.studentDocId, currentSynced, clockMillis())
                    confirmed = true
                    lastConfirmError = null
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    lastConfirmError = t
                    val observed = runCatching { gateway.getStudentServerState(checkpoint.studentDocId) }.getOrNull()
                    if (observed != null && observed.exists && observed.initialScheduleSyncedCount >= batch1Target) {
                        currentSynced = observed.initialScheduleSyncedCount.coerceIn(0, expectedCount)
                        pendingStore?.updateSyncedCount(checkpoint.studentDocId, currentSynced, clockMillis())
                        confirmed = true
                        lastConfirmError = null
                        break
                    }
                    val fsCode = extractFirestoreCode(t)
                    val transient = fsCode == FirebaseFirestoreException.Code.UNAVAILABLE ||
                        fsCode == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED
                    if (!transient || confirmAttempt >= 2) break
                }
            }
            if (!confirmed && !canReadFees) {
                pendingStore?.updateSyncedCount(checkpoint.studentDocId, currentSynced, clockMillis())
                return buildContinuationError(
                    t = lastConfirmError ?: IllegalStateException("Initial installment checkpoint verification failed"),
                    callerRole = callerRole,
                    admissionNo = verifiedStudentEntity.admissionNo,
                    syncedCount = currentSynced,
                    expectedCount = expectedCount
                )
            }
        }

        if (currentSynced < expectedCount) {
            val existingIdsOnServer = if (canReadFees) {
                try {
                    gateway.getExistingInstallmentIdsFromServer(expectedIds).toMutableSet()
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    pendingStore?.updateSyncedCount(checkpoint.studentDocId, currentSynced, clockMillis())
                    return buildContinuationError(
                        t = t,
                        callerRole = callerRole,
                        admissionNo = verifiedStudentEntity.admissionNo,
                        syncedCount = currentSynced,
                        expectedCount = expectedCount
                    )
                }
            } else {
                mutableSetOf()
            }

            while (currentSynced < expectedCount) {
                val nextEnd = minOf(currentSynced + CHUNK_SIZE, expectedCount)
                val slice = effectiveFeeBundle.installments.subList(currentSynced, nextEnd)
                val toCreate = if (canReadFees) {
                    slice.filter { it.toFirestoreDoc().id !in existingIdsOnServer }
                } else {
                    slice
                }

                var attempt = 0
                var chunkCompleted = false
                var lastError: Throwable? = null

                while (attempt < 2 && !chunkCompleted) {
                    attempt++
                    try {
                        gateway.commitInstallmentChunkWithCheckpoint(
                            studentDocId = checkpoint.studentDocId,
                            installmentsToCreate = toCreate,
                            newSyncedCount = nextEnd
                        )
                        chunkCompleted = true
                        lastError = null
                        if (canReadFees) {
                            toCreate.forEach { existingIdsOnServer.add(it.toFirestoreDoc().id) }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        lastError = t
                        // Check if the server actually committed the chunk before a dropped ACK
                        val observedState = runCatching {
                            gateway.getStudentServerState(checkpoint.studentDocId)
                        }.getOrNull()
                        if (observedState != null && observedState.exists && observedState.initialScheduleSyncedCount >= nextEnd) {
                            currentSynced = observedState.initialScheduleSyncedCount.coerceIn(0, expectedCount)
                            chunkCompleted = true
                            lastError = null
                            if (canReadFees) {
                                slice.forEach { existingIdsOnServer.add(it.toFirestoreDoc().id) }
                            }
                            break
                        }

                        val fsCode = extractFirestoreCode(t)
                        val transient = fsCode == FirebaseFirestoreException.Code.UNAVAILABLE ||
                            fsCode == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED
                        if (!transient || attempt >= 2) {
                            break
                        }
                    }
                }

                if (!chunkCompleted) {
                    updateCheckpointProgressSafely(checkpoint.studentDocId, currentSynced)
                    return buildContinuationError(
                        t = lastError ?: IllegalStateException("Installment continuation failed"),
                        callerRole = callerRole,
                        admissionNo = verifiedStudentEntity.admissionNo,
                        syncedCount = currentSynced,
                        expectedCount = expectedCount
                    )
                }

                currentSynced = maxOf(currentSynced, nextEnd).coerceAtMost(expectedCount)
                updateCheckpointProgressSafely(checkpoint.studentDocId, currentSynced)
            }
        }

        // Mandatory server-side verification before ever reporting Success or allowing Room insert.
        val verifiedStudent = try {
            gateway.getStudentServerState(checkpoint.studentDocId)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            updateCheckpointProgressSafely(checkpoint.studentDocId, currentSynced)
            return SparkInvitationResult.Error(
                message = "Student record was created ($currentSynced of $expectedCount installments synced), " +
                    "but final Firestore verification could not complete due to a network error. " +
                    "Tap Resume to verify without creating duplicates.",
                code = CODE_VERIFICATION_FAILED
            )
        }

        if (!verifiedStudent.exists || verifiedStudent.initialScheduleSyncedCount < expectedCount) {
            val verifiedCount = verifiedStudent.initialScheduleSyncedCount.coerceIn(0, expectedCount)
            updateCheckpointProgressSafely(checkpoint.studentDocId, verifiedCount)
            return SparkInvitationResult.Error(
                message = "Could not verify all $expectedCount initial installments in Firestore " +
                    "(verified $verifiedCount of $expectedCount). Tap Resume to complete and verify before sharing the invitation.",
                code = CODE_VERIFICATION_FAILED
            )
        }

        if (canReadFees && expectedIds.isNotEmpty()) {
            val verifiedIds = try {
                gateway.getExistingInstallmentIdsFromServer(expectedIds)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                return SparkInvitationResult.Error(
                    message = "Could not verify all $expectedCount installment documents on Firestore server. " +
                        "Tap Resume to complete verification before sharing the invitation.",
                    code = CODE_VERIFICATION_FAILED
                )
            }
            if (!verifiedIds.containsAll(expectedIds)) {
                val missingCount = expectedIds.count { it !in verifiedIds }
                return SparkInvitationResult.Error(
                    message = "$missingCount of $expectedCount initial installment documents are still missing in Firestore. " +
                        "Tap Resume to complete missing installments before sharing the invitation.",
                    code = CODE_VERIFICATION_FAILED
                )
            }
        }

        // Verify the existing invitation record when resuming so we never return a stale or revoked link.
        val resolvedInvite = if (resumedFromPending) {
            val serverInvite = try {
                gateway.getInvitationServerState(checkpoint.invitationToken)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                return SparkInvitationResult.Error(
                    message = "All $expectedCount installments are synced, but the existing invitation could not be verified due to a connection error. Tap Resume to retry.",
                    code = CODE_VERIFICATION_FAILED
                )
            }
            if (!serverInvite.exists ||
                serverInvite.linkedEntityId != checkpoint.studentDocId ||
                SparkInvitationPolicy.normalizePortalUserId(serverInvite.portalUserId) != checkpoint.portalUserId
            ) {
                pendingStore?.remove(checkpoint.studentDocId)
                return SparkInvitationResult.Error(
                    message = "The saved pending invitation for Admission #${verifiedStudentEntity.admissionNo} no longer matches Firestore records.",
                    code = CODE_RESUME_UNAVAILABLE
                )
            }
            if (serverInvite.status != SPARK_INVITE_STATUS_PENDING) {
                pendingStore?.remove(checkpoint.studentDocId)
                return SparkInvitationResult.Error(
                    message = "All $expectedCount installments are verified, but the original invitation is already ${serverInvite.status}.",
                    code = CODE_RESUME_UNAVAILABLE
                )
            }
            FirestoreAccountInvitation(
                token = checkpoint.invitationToken,
                inviteType = SPARK_INVITE_TYPE_NEW_ACCOUNT,
                status = serverInvite.status,
                portalUserId = checkpoint.portalUserId,
                authEmail = "",
                displayName = serverInvite.displayName.ifBlank { verifiedStudentEntity.name },
                role = "STUDENT",
                permissions = null,
                linkedEntityType = "STUDENT",
                linkedEntityId = checkpoint.studentDocId,
                targetPreviousUid = null,
                createdByUid = serverInvite.createdByUid.ifBlank { checkpoint.createdByUid },
                createdByRole = serverInvite.createdByRole.ifBlank { checkpoint.createdByRole },
                createdAtMillis = if (serverInvite.createdAtMillis > 0L) serverInvite.createdAtMillis else checkpoint.invitationCreatedAtMillis,
                expiresAtMillis = if (serverInvite.expiresAtMillis > 0L) serverInvite.expiresAtMillis else checkpoint.invitationExpiresAtMillis,
                updatedAtMillis = clockMillis()
            )
        } else {
            FirestoreAccountInvitation(
                token = checkpoint.invitationToken,
                inviteType = SPARK_INVITE_TYPE_NEW_ACCOUNT,
                status = SPARK_INVITE_STATUS_PENDING,
                portalUserId = checkpoint.portalUserId,
                authEmail = "",
                displayName = verifiedStudentEntity.name,
                role = "STUDENT",
                permissions = null,
                linkedEntityType = "STUDENT",
                linkedEntityId = checkpoint.studentDocId,
                targetPreviousUid = null,
                createdByUid = checkpoint.createdByUid,
                createdByRole = checkpoint.createdByRole,
                createdAtMillis = checkpoint.invitationCreatedAtMillis,
                expiresAtMillis = checkpoint.invitationExpiresAtMillis,
                updatedAtMillis = clockMillis()
            )
        }

        // Everything verified on server — clear the pending checkpoint and return Success.
        pendingStore?.remove(checkpoint.studentDocId)
        return SparkInvitationResult.Success(
            CreatedStudentRegistration(
                invitation = CreatedSparkInvitation(
                    invitation = resolvedInvite,
                    invitationUrl = SparkInvitationPolicy.buildTokenOnlyInvitationUrl(checkpoint.invitationToken)
                ),
                feeBundle = effectiveFeeBundle,
                resumedFromPending = resumedFromPending,
                verifiedStudent = verifiedStudentEntity
            )
        )
    }

    private fun buildContinuationError(
        t: Throwable,
        callerRole: String,
        admissionNo: String,
        syncedCount: Int,
        expectedCount: Int
    ): SparkInvitationResult.Error {
        val fsCode = extractFirestoreCode(t)
        if (fsCode == FirebaseFirestoreException.Code.PERMISSION_DENIED && callerRole == "SUB_ADMIN") {
            return SparkInvitationResult.Error(
                message = "Student #$admissionNo and first $syncedCount of $expectedCount installments were saved, " +
                    "but the 2-minute Sub-Admin continuation window expired before remaining installments completed. " +
                    "Ask an Admin or Owner to resume and finish the remaining installments.",
                code = CODE_CONTINUATION_WINDOW_EXPIRED
            )
        }
        val reason = when (fsCode) {
            FirebaseFirestoreException.Code.UNAVAILABLE -> "network connection was interrupted"
            FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> "server request timed out"
            FirebaseFirestoreException.Code.UNAUTHENTICATED -> "your sign-in session expired"
            FirebaseFirestoreException.Code.PERMISSION_DENIED -> "Firestore rejected the continuation write"
            else -> "an error occurred while syncing remaining installments"
        }
        return SparkInvitationResult.Error(
            message = "Student #$admissionNo and initial batch were saved ($syncedCount of $expectedCount installments), " +
                "but continuation stopped because $reason. Tap Resume to complete the remaining installments safely without creating duplicates.",
            code = CODE_CONTINUATION_FAILED
        )
    }

    private fun updateCheckpointProgressSafely(studentDocId: String, syncedCount: Int) {
        if (pendingStore == null) return
        val updated = pendingStore.updateSyncedCount(studentDocId, syncedCount, clockMillis())
        if (!updated) {
            Log.w(TAG, "Encrypted checkpoint progress update could not be persisted locally (syncedCount=$syncedCount)")
        }
    }

    private fun extractFirestoreCode(t: Throwable): FirebaseFirestoreException.Code? =
        generateSequence(t) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
            ?.code
}
