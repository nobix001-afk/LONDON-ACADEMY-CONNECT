package com.example

import com.example.data.firebase.FirestoreAcademyMember
import com.example.data.firebase.InMemoryPendingRegistrationPersistence
import com.example.data.firebase.PendingStudentRegistration
import com.example.data.firebase.PendingStudentRegistrationStore
import com.example.data.firebase.SPARK_INVITE_STATUS_PENDING
import com.example.data.firebase.ServerInvitationState
import com.example.data.firebase.ServerStudentRegistrationState
import com.example.data.firebase.SparkInvitationResult
import com.example.data.firebase.StudentInitialFeeSchedulePlanner
import com.example.data.firebase.StudentRegistrationCloudGateway
import com.example.data.firebase.StudentRegistrationResumeCoordinator
import com.example.data.firebase.FirestoreSubAdminPermissions
import com.example.data.firebase.toFirestoreDoc
import com.example.data.model.FeeInstallmentEntity
import com.example.data.model.StudentEntity
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.GregorianCalendar

/**
 * Phase 8 unit tests verifying:
 * 1. Unified 1..24 installment cap (ONE-TIME = 1) and deterministic <studentDocId>_inst_<num> IDs.
 * 2. Stable dateOfJoining anchoring for blank nextDueDate across month boundaries.
 * 3. Restart-safe PendingStudentRegistrationStore persistence & role-scoped visibility.
 * 4. Interrupted continuation -> app restart -> idempotent resume -> server verification ->
 *    zero duplicate installment writes, dropped-ACK handling, and distinct continuation error codes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Phase8M3ReliabilityTest {

    private fun subAdminCaller(
        uid: String = "uid_subadmin_1",
        canCreateStudents: Boolean = true,
        canViewFees: Boolean = false
    ) = FirestoreAcademyMember(
        uid = uid,
        role = "SUB_ADMIN",
        isActive = true,
        email = "sub1@portal.londonacademy.internal",
        portalUserId = "subadmin1",
        displayName = "Sub Admin One",
        accountStatus = "ACTIVE",
        permissions = FirestoreSubAdminPermissions(
            canCreateStudents = canCreateStudents,
            canViewFees = canViewFees
        )
    )

    private fun adminCaller() = FirestoreAcademyMember(
        uid = "uid_admin_1",
        role = "ADMIN",
        isActive = true,
        email = "admin1@gmail.com",
        portalUserId = "admin01",
        displayName = "Admin One",
        accountStatus = "ACTIVE"
    )

    private fun makeStudent(
        admissionNo: String = "LA/2026/18",
        paymentPlan: String = "MONTHLY",
        installmentCount: Int = 18,
        totalFees: Double = 100000.0,
        paidFees: Double = 10000.0,
        pendingFees: Double = 90000.0,
        dateOfJoining: String = "2026-04-30",
        nextDueDate: String = ""
    ) = StudentEntity(
        admissionNo = admissionNo,
        name = "Rohan Verma",
        contactNo = "9876543210",
        address = "Delhi",
        courseName = "Full Stack Dev",
        branchName = "Main Campus",
        batchName = "Batch A",
        dateOfJoining = dateOfJoining,
        courseDuration = "18 Months",
        totalFees = totalFees,
        paidFees = paidFees,
        pendingFees = pendingFees,
        paymentPlan = paymentPlan,
        installmentCount = installmentCount,
        assignedTeacherId = "EMP_T1",
        assignedTeacherName = "Teacher One",
        userId = "rohan18",
        nextDueDate = nextDueDate
    )

    private fun serverStateFor(
        student: StudentEntity,
        portalUserId: String = student.userId,
        portalAuthUid: String = "",
        createdByUid: String = "uid_subadmin_1",
        syncedCount: Int = 6
    ) = ServerStudentRegistrationState(
        exists = true,
        admissionNo = student.admissionNo,
        name = student.name,
        contactNo = student.contactNo,
        address = student.address,
        fatherName = student.fatherName,
        motherName = student.motherName,
        courseName = student.courseName,
        branchName = student.branchName,
        batchName = student.batchName,
        batchTiming = student.batchTiming,
        dateOfJoining = student.dateOfJoining,
        courseDuration = student.courseDuration,
        totalFees = student.totalFees,
        paidFees = student.paidFees,
        pendingFees = student.pendingFees,
        paymentPlan = student.paymentPlan,
        installmentCount = student.installmentCount,
        assignedTeacherId = student.assignedTeacherId,
        assignedTeacherUid = "",
        assignedTeacherName = student.assignedTeacherName,
        portalUserId = portalUserId,
        portalAuthUid = portalAuthUid,
        createdByUid = createdByUid,
        initialScheduleSyncedCount = syncedCount,
        nextDueDate = student.nextDueDate,
        monthlyFeeAmount = student.monthlyFeeAmount,
        status = student.status
    )

    private class FakeStudentCloudGateway(
        var studentState: ServerStudentRegistrationState,
        var invitationState: ServerInvitationState,
        val storedInstallments: MutableMap<String, FeeInstallmentEntity> = linkedMapOf(),
        var failChunkOnSyncedCount: Int? = null,
        var failWithCode: FirebaseFirestoreException.Code = FirebaseFirestoreException.Code.UNAVAILABLE,
        var dropAckAfterCommitOnSyncedCount: Int? = null,
        var simulateMissingDocOnVerifyId: String? = null
    ) : StudentRegistrationCloudGateway {
        var totalBatchCommits = 0
        var totalInstallmentDocsWritten = 0
        val duplicateWriteAttempts = mutableListOf<String>()

        override suspend fun getStudentServerState(studentDocId: String): ServerStudentRegistrationState =
            studentState

        override suspend fun getInvitationServerState(token: String): ServerInvitationState =
            invitationState

        override suspend fun getExistingInstallmentIdsFromServer(installmentIds: List<String>): Set<String> =
            installmentIds.filter { it in storedInstallments && it != simulateMissingDocOnVerifyId }.toSet()

        override suspend fun commitInstallmentChunkWithCheckpoint(
            studentDocId: String,
            installmentsToCreate: List<FeeInstallmentEntity>,
            newSyncedCount: Int
        ) {
            if (failChunkOnSyncedCount == studentState.initialScheduleSyncedCount) {
                throw FirebaseFirestoreException("Simulated failure", failWithCode)
            }
            for (inst in installmentsToCreate) {
                val id = inst.toFirestoreDoc().id
                if (id in storedInstallments) {
                    duplicateWriteAttempts.add(id)
                    throw FirebaseFirestoreException("Duplicate doc create attempted: $id", FirebaseFirestoreException.Code.PERMISSION_DENIED)
                }
                storedInstallments[id] = inst
                totalInstallmentDocsWritten++
            }
            val prevSynced = studentState.initialScheduleSyncedCount
            studentState = studentState.copy(initialScheduleSyncedCount = newSyncedCount)
            totalBatchCommits++
            if (dropAckAfterCommitOnSyncedCount == prevSynced) {
                dropAckAfterCommitOnSyncedCount = null
                throw FirebaseFirestoreException("Simulated dropped ACK after server commit", FirebaseFirestoreException.Code.UNAVAILABLE)
            }
        }
    }

    @Test
    fun m3_installmentValidation_enforcesUnifiedMax24AndOneTimeEqualsOne() {
        assertNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("MONTHLY", 1))
        assertNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("MONTHLY", 24))
        assertNotNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("MONTHLY", 0))
        assertNotNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("MONTHLY", 25))
        assertNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("ONE-TIME", 1))
        assertNotNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("ONE-TIME", 2))
        assertEquals(24, StudentInitialFeeSchedulePlanner.normalizeInstallmentCount("MONTHLY", 36))
        assertEquals(1, StudentInitialFeeSchedulePlanner.normalizeInstallmentCount("ONE-TIME", 5))
    }

    @Test
    fun m3_blankNextDueDate_anchorsToDateOfJoiningAcrossMonthBoundaries_andUsesDeterministicDocIds() {
        val student = makeStudent(
            admissionNo = "LA/2026/18",
            installmentCount = 12,
            dateOfJoining = "2026-04-30",
            nextDueDate = ""
        )
        val aprilClock = { GregorianCalendar(2026, Calendar.APRIL, 30) }
        val mayClock = { GregorianCalendar(2026, Calendar.MAY, 1) }

        val run1 = StudentInitialFeeSchedulePlanner.build(student, creatorId = "subadmin1", baseCalendarProvider = aprilClock)
        val run2 = StudentInitialFeeSchedulePlanner.build(student, creatorId = "subadmin1", baseCalendarProvider = mayClock)

        assertEquals(12, run1.installments.size)
        assertEquals(run1.installments.map { it.dueDate }, run2.installments.map { it.dueDate })
        assertEquals(run1.installments.map { it.monthName }, run2.installments.map { it.monthName })
        assertEquals(
            (1..12).map { "LA_2026_18_inst_$it" },
            run1.installments.map { it.toFirestoreDoc().id }
        )
        assertEquals(
            run1.installments.map { it.toFirestoreDoc().id },
            run2.installments.map { it.toFirestoreDoc().id }
        )
    }

    @Test
    fun m3_interruptedContinuation_survivesAppRestart_resumesWithoutDuplicates_andVerifiesInFirestore() = runBlocking {
        val fixedNow = 1_700_000_010_000L
        val persistence = InMemoryPendingRegistrationPersistence()
        val storeBeforeRestart = PendingStudentRegistrationStore(persistence, clockMillis = { fixedNow })
        val student = makeStudent(admissionNo = "LA/2026/18", installmentCount = 18)
        val feeBundle = StudentInitialFeeSchedulePlanner.build(student, creatorId = "subadmin1")
        val subAdmin = subAdminCaller(uid = "uid_subadmin_1", canCreateStudents = true, canViewFees = false)
        val token = "A".repeat(44)

        val checkpoint = PendingStudentRegistration(
            studentDocId = feeBundle.studentDocId,
            student = student,
            portalUserId = "rohan18",
            invitationToken = token,
            invitationCreatedAtMillis = 1_700_000_000_000L,
            invitationExpiresAtMillis = 1_700_259_200_000L,
            createdByUid = subAdmin.uid,
            createdByRole = "SUB_ADMIN",
            collectorId = "subadmin1",
            expectedInstallmentCount = 18,
            lastSyncedInstallmentCount = 6,
            updatedAtMillis = 1_700_000_001_000L
        )
        storeBeforeRestart.saveOrUpdate(checkpoint)

        // Seed Batch 1 state on fake server (installments 1..6 committed, Batch 2 fails with UNAVAILABLE)
        val initialStored = linkedMapOf<String, FeeInstallmentEntity>()
        feeBundle.installments.take(6).forEach { initialStored[it.toFirestoreDoc().id] = it }

        val gateway = FakeStudentCloudGateway(
            studentState = serverStateFor(
                student = student,
                portalUserId = "rohan18",
                createdByUid = subAdmin.uid,
                syncedCount = 6
            ),
            invitationState = ServerInvitationState(
                exists = true,
                status = SPARK_INVITE_STATUS_PENDING,
                portalUserId = "rohan18",
                linkedEntityId = feeBundle.studentDocId,
                displayName = student.name,
                createdByUid = subAdmin.uid,
                createdByRole = "SUB_ADMIN",
                createdAtMillis = 1_700_000_000_000L,
                expiresAtMillis = 1_700_259_200_000L
            ),
            storedInstallments = initialStored,
            failChunkOnSyncedCount = 6,
            failWithCode = FirebaseFirestoreException.Code.UNAVAILABLE
        )

        val coordinatorBeforeRestart = StudentRegistrationResumeCoordinator(storeBeforeRestart)
        val failedResult = coordinatorBeforeRestart.completeAndVerify(
            caller = subAdmin,
            checkpoint = checkpoint,
            feeBundle = feeBundle,
            initialServerState = gateway.studentState,
            resumedFromPending = false,
            gateway = gateway
        )
        assertTrue(failedResult is SparkInvitationResult.Error)
        val err = failedResult as SparkInvitationResult.Error
        assertEquals(StudentRegistrationResumeCoordinator.CODE_CONTINUATION_FAILED, err.code)
        assertTrue("Error must mention synced count", err.message.contains("6 of 18"))
        // Checkpoint MUST remain persisted so app restart can resume!
        assertNotNull(storeBeforeRestart.findByStudentDocId(feeBundle.studentDocId))

        // --- Simulate full app restart with brand-new store reading raw serialized JSON ---
        val storeAfterRestart = PendingStudentRegistrationStore(persistence, clockMillis = { fixedNow })
        val loadedForCreator = storeAfterRestart.listForCaller(subAdmin)
        val loadedForOtherSubAdmin = storeAfterRestart.listForCaller(subAdminCaller(uid = "uid_subadmin_2"))
        val loadedForAdmin = storeAfterRestart.listForCaller(adminCaller())
        assertEquals(1, loadedForCreator.size)
        assertEquals(0, loadedForOtherSubAdmin.size)
        assertEquals(1, loadedForAdmin.size)

        // Network recovers, AND Batch 2 simulates a dropped ACK right after committing 7..12!
        gateway.failChunkOnSyncedCount = null
        gateway.dropAckAfterCommitOnSyncedCount = 6

        val coordinatorAfterRestart = StudentRegistrationResumeCoordinator(storeAfterRestart)
        val resumedResult = coordinatorAfterRestart.completeAndVerify(
            caller = subAdmin,
            checkpoint = loadedForCreator.first(),
            feeBundle = feeBundle,
            initialServerState = gateway.studentState,
            resumedFromPending = true,
            gateway = gateway
        )
        assertTrue("Resumed registration must succeed: $resumedResult", resumedResult is SparkInvitationResult.Success)
        val success = (resumedResult as SparkInvitationResult.Success).data
        assertTrue(success.resumedFromPending)
        assertEquals(token, success.invitation.invitation.token)
        assertEquals(18, gateway.storedInstallments.size)
        assertEquals(18, gateway.studentState.initialScheduleSyncedCount)
        assertTrue("Zero duplicate write attempts allowed", gateway.duplicateWriteAttempts.isEmpty())
        // Checkpoint MUST be cleared after verified completion
        assertNull(storeAfterRestart.findByStudentDocId(feeBundle.studentDocId))
    }

    @Test
    fun m3_subAdminExpiredWindow_returnsDistinctErrorCode_andAdminCanRecoverAndVerify() = runBlocking {
        val fixedNow = 1_700_000_010_000L
        val persistence = InMemoryPendingRegistrationPersistence()
        val store = PendingStudentRegistrationStore(persistence, clockMillis = { fixedNow })
        val student = makeStudent(admissionNo = "LA/2026/12", installmentCount = 12)
        val feeBundle = StudentInitialFeeSchedulePlanner.build(student, creatorId = "subadmin1")
        val subAdmin = subAdminCaller(uid = "uid_subadmin_1", canCreateStudents = true, canViewFees = false)
        val token = "B".repeat(44)

        val checkpoint = PendingStudentRegistration(
            studentDocId = feeBundle.studentDocId,
            student = student,
            portalUserId = "rohan18",
            invitationToken = token,
            invitationCreatedAtMillis = 1_700_000_000_000L,
            invitationExpiresAtMillis = 1_700_259_200_000L,
            createdByUid = subAdmin.uid,
            createdByRole = "SUB_ADMIN",
            collectorId = "subadmin1",
            expectedInstallmentCount = 12,
            lastSyncedInstallmentCount = 6,
            updatedAtMillis = 1_700_000_001_000L
        )
        store.saveOrUpdate(checkpoint)

        val stored = linkedMapOf<String, FeeInstallmentEntity>()
        feeBundle.installments.take(6).forEach { stored[it.toFirestoreDoc().id] = it }

        val gateway = FakeStudentCloudGateway(
            studentState = serverStateFor(
                student = student,
                portalUserId = "rohan18",
                createdByUid = subAdmin.uid,
                syncedCount = 6
            ),
            invitationState = ServerInvitationState(
                exists = true,
                status = SPARK_INVITE_STATUS_PENDING,
                portalUserId = "rohan18",
                linkedEntityId = feeBundle.studentDocId,
                displayName = student.name,
                createdByUid = subAdmin.uid,
                createdByRole = "SUB_ADMIN",
                createdAtMillis = 1_700_000_000_000L,
                expiresAtMillis = 1_700_259_200_000L
            ),
            storedInstallments = stored,
            failChunkOnSyncedCount = 6,
            failWithCode = FirebaseFirestoreException.Code.PERMISSION_DENIED
        )

        val coordinator = StudentRegistrationResumeCoordinator(store)
        val expiredResult = coordinator.completeAndVerify(
            caller = subAdmin,
            checkpoint = checkpoint,
            feeBundle = feeBundle,
            initialServerState = gateway.studentState,
            resumedFromPending = true,
            gateway = gateway
        )
        assertTrue(expiredResult is SparkInvitationResult.Error)
        assertEquals(
            StudentRegistrationResumeCoordinator.CODE_CONTINUATION_WINDOW_EXPIRED,
            (expiredResult as SparkInvitationResult.Error).code
        )
        assertTrue(expiredResult.message.contains("2-minute", ignoreCase = true))

        // Admin recovers cleanly, AND if server verification finds a missing doc, Success is blocked!
        gateway.failChunkOnSyncedCount = null
        gateway.simulateMissingDocOnVerifyId = "LA_2026_12_inst_12"
        val verifyFailResult = coordinator.completeAndVerify(
            caller = adminCaller(),
            checkpoint = checkpoint,
            feeBundle = feeBundle,
            initialServerState = gateway.studentState,
            resumedFromPending = true,
            gateway = gateway
        )
        assertTrue(verifyFailResult is SparkInvitationResult.Error)
        assertEquals(
            StudentRegistrationResumeCoordinator.CODE_VERIFICATION_FAILED,
            (verifyFailResult as SparkInvitationResult.Error).code
        )
        assertNotNull("Checkpoint must remain until verification succeeds", store.findByStudentDocId(feeBundle.studentDocId))

        // Once missing doc is present, repeated retry succeeds with ZERO duplicate writes!
        gateway.simulateMissingDocOnVerifyId = null
        val commitsBeforeRetry = gateway.totalBatchCommits
        val finalResult = coordinator.completeAndVerify(
            caller = adminCaller(),
            checkpoint = checkpoint,
            feeBundle = feeBundle,
            initialServerState = gateway.studentState,
            resumedFromPending = true,
            gateway = gateway
        )
        assertTrue(finalResult is SparkInvitationResult.Success)
        assertEquals("Repeated retry after server completion must perform 0 extra commits", commitsBeforeRetry, gateway.totalBatchCommits)
        assertEquals(12, gateway.storedInstallments.size)
        assertTrue(gateway.duplicateWriteAttempts.isEmpty())
        assertNull(store.findByStudentDocId(feeBundle.studentDocId))
    }

    @Test
    fun m3_pendingStore_neverPersistsPasswordOrSyntheticAuthEmail() {
        val fixedNow = 1_700_000_010_000L
        val persistence = InMemoryPendingRegistrationPersistence()
        val store = PendingStudentRegistrationStore(persistence, clockMillis = { fixedNow })
        val student = makeStudent(admissionNo = "LA/2026/99", installmentCount = 12)
        store.saveOrUpdate(
            PendingStudentRegistration(
                studentDocId = "LA_2026_99",
                student = student,
                portalUserId = "rohan99",
                invitationToken = "T".repeat(44),
                invitationCreatedAtMillis = 1_700_000_000_000L,
                invitationExpiresAtMillis = 1_700_259_200_000L,
                createdByUid = "uid_subadmin_1",
                createdByRole = "SUB_ADMIN",
                collectorId = "subadmin1",
                expectedInstallmentCount = 12,
                lastSyncedInstallmentCount = 6,
                updatedAtMillis = 1_700_000_001_000L
            )
        )
        val raw = persistence.readRaw().orEmpty()
        assertFalse(raw.contains("password", ignoreCase = true))
        assertFalse(raw.contains("portal.londonacademy.internal", ignoreCase = true))
        assertFalse(raw.contains("authEmail", ignoreCase = true))
    }
}
