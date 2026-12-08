package com.example

import com.example.data.firebase.AesGcmCheckpointCipher
import com.example.data.firebase.CheckpointCipher
import com.example.data.firebase.EncryptedPendingRegistrationPersistence
import com.example.data.firebase.FirestoreAcademyMember
import com.example.data.firebase.FirestoreSubAdminPermissions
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
import javax.crypto.KeyGenerator

/**
 * Phase 10 security tests covering:
 * 1. M-NEW-1: AES-256-GCM encrypted checkpoint persistence (never plaintext), fail-closed on
 *    cipher failure or ciphertext tampering, restart-safe decryption, and automatic 72-hour purge.
 * 2. L1: Server-authoritative resume validation against Source.SERVER student fields, rejection of
 *    any tampered financial/identity checkpoint with ZERO Firestore writes, and strict fee schedule
 *    reconstruction from server values (ignoring tampered local amounts or untrusted fee bundles).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Phase10SecurityFindingsTest {

    private fun generateTestAes256Key() =
        KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private fun ownerCaller() = FirestoreAcademyMember(
        uid = "h0e9Ei4q5GRb8hEarHmWhptnlBw1",
        role = "OWNER",
        isActive = true,
        email = "nobix001@gmail.com",
        portalUserId = "adminla000",
        displayName = "Academy Owner",
        accountStatus = "ACTIVE"
    )

    private fun adminCaller() = FirestoreAcademyMember(
        uid = "uid_admin_p10",
        role = "ADMIN",
        isActive = true,
        email = "admin.p10@gmail.com",
        portalUserId = "adminp10",
        displayName = "Admin Phase10",
        accountStatus = "ACTIVE"
    )

    private fun subAdminCaller(uid: String = "uid_sub_p10") = FirestoreAcademyMember(
        uid = uid,
        role = "SUB_ADMIN",
        isActive = true,
        email = "sub.p10@portal.londonacademy.internal",
        portalUserId = "subp10",
        displayName = "Sub Admin Phase10",
        accountStatus = "ACTIVE",
        permissions = FirestoreSubAdminPermissions(
            canCreateStudents = true,
            canViewFees = false
        )
    )

    private fun baseStudent(
        admissionNo: String = "LA/2026/P10",
        installmentCount: Int = 12,
        totalFees: Double = 70000.0,
        paidFees: Double = 10000.0,
        pendingFees: Double = 60000.0,
        paymentPlan: String = "MONTHLY",
        portalUserId: String = "studentp10"
    ) = StudentEntity(
        admissionNo = admissionNo,
        name = "Ananya Verma",
        contactNo = "9876543210",
        address = "Central Delhi",
        courseName = "Data Science",
        branchName = "Main Campus",
        batchName = "Batch P10",
        dateOfJoining = "2026-04-15",
        courseDuration = "12 Months",
        totalFees = totalFees,
        paidFees = paidFees,
        pendingFees = pendingFees,
        paymentPlan = paymentPlan,
        installmentCount = installmentCount,
        assignedTeacherId = "EMP_T1",
        assignedTeacherName = "Teacher One",
        userId = portalUserId,
        nextDueDate = "2026-05-15",
        monthlyFeeAmount = 5000.0,
        status = "ACTIVE"
    )

    private fun serverStateFrom(
        student: StudentEntity,
        createdByUid: String = "uid_sub_p10",
        portalAuthUid: String = "",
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
        assignedTeacherUid = "uid_teacher_1",
        assignedTeacherName = student.assignedTeacherName,
        portalUserId = student.userId,
        portalAuthUid = portalAuthUid,
        createdByUid = createdByUid,
        initialScheduleSyncedCount = syncedCount,
        nextDueDate = student.nextDueDate,
        monthlyFeeAmount = student.monthlyFeeAmount,
        status = student.status
    )

    private class RecordingCloudGateway(
        var studentState: ServerStudentRegistrationState,
        var invitationState: ServerInvitationState,
        val storedInstallments: MutableMap<String, FeeInstallmentEntity> = linkedMapOf()
    ) : StudentRegistrationCloudGateway {
        var commitCount = 0
        val writtenInstallments = mutableListOf<FeeInstallmentEntity>()

        override suspend fun getStudentServerState(studentDocId: String): ServerStudentRegistrationState =
            studentState

        override suspend fun getInvitationServerState(token: String): ServerInvitationState =
            invitationState

        override suspend fun getExistingInstallmentIdsFromServer(installmentIds: List<String>): Set<String> =
            installmentIds.filter { it in storedInstallments }.toSet()

        override suspend fun commitInstallmentChunkWithCheckpoint(
            studentDocId: String,
            installmentsToCreate: List<FeeInstallmentEntity>,
            newSyncedCount: Int
        ) {
            commitCount++
            for (inst in installmentsToCreate) {
                val id = inst.toFirestoreDoc().id
                if (id in storedInstallments) {
                    throw FirebaseFirestoreException("Duplicate doc: $id", FirebaseFirestoreException.Code.PERMISSION_DENIED)
                }
                storedInstallments[id] = inst
                writtenInstallments.add(inst)
            }
            studentState = studentState.copy(initialScheduleSyncedCount = newSyncedCount)
        }
    }

    // -------------------------------------------------------------------------
    // 1. M-NEW-1: Encrypted checkpoint storage, restart recovery, and fail-closed
    // -------------------------------------------------------------------------
    @Test
    fun mNew1_encryptedPersistence_neverStoresPlaintextToken_andSurvivesRestart() {
        val rawStorage = InMemoryPendingRegistrationPersistence()
        val key = generateTestAes256Key()
        val cipher = AesGcmCheckpointCipher(keyProvider = { key })
        val encryptedPersistence = EncryptedPendingRegistrationPersistence(rawStorage, cipher)

        var nowMillis = 1_800_000_000_000L
        val secretToken = "SecretInviteToken_256bit_0123456789ABCDEFGH"
        val student = baseStudent()
        val store1 = PendingStudentRegistrationStore(encryptedPersistence, clockMillis = { nowMillis })

        val saved = store1.saveOrUpdate(
            PendingStudentRegistration(
                studentDocId = "LA_2026_P10",
                student = student,
                portalUserId = "studentp10",
                invitationToken = secretToken,
                invitationCreatedAtMillis = nowMillis,
                invitationExpiresAtMillis = nowMillis + PendingStudentRegistrationStore.MAX_CHECKPOINT_AGE_MILLIS,
                createdByUid = "uid_sub_p10",
                createdByRole = "SUB_ADMIN",
                collectorId = "subp10",
                expectedInstallmentCount = 12,
                lastSyncedInstallmentCount = 6,
                updatedAtMillis = nowMillis
            )
        )
        assertTrue(saved)

        // Raw storage MUST contain encrypted envelope ONLY — never token, username, or JSON fields
        val rawBlob = rawStorage.readRaw()
        assertNotNull(rawBlob)
        assertTrue("Stored blob must use v2gcm envelope", rawBlob!!.startsWith("v2gcm:"))
        assertFalse("Plaintext invitationToken must never be written", rawBlob.contains(secretToken))
        assertFalse("Plaintext username must never be written", rawBlob.contains("studentp10"))
        assertFalse("Plaintext admissionNo must never be written", rawBlob.contains("LA/2026/P10"))
        assertFalse("Plaintext JSON keys must never be written", rawBlob.contains("invitationToken"))

        // Simulate app restart with fresh store using same encrypted backing storage and key
        val store2 = PendingStudentRegistrationStore(
            EncryptedPendingRegistrationPersistence(rawStorage, AesGcmCheckpointCipher(keyProvider = { key })),
            clockMillis = { nowMillis + 60_000L }
        )
        val loaded = store2.findByStudentDocId("LA_2026_P10")
        assertNotNull(loaded)
        assertEquals(secretToken, loaded!!.invitationToken)
        assertEquals("studentp10", loaded.portalUserId)
        assertEquals(12, loaded.expectedInstallmentCount)
    }

    @Test
    fun mNew1_corruptedCiphertextOrFailingCipher_failsClosedAndNeverFallsBackToPlaintext() {
        val rawStorage = InMemoryPendingRegistrationPersistence()
        val failingCipher = object : CheckpointCipher {
            override fun encrypt(plaintext: String): String? = null
            override fun decrypt(envelope: String): String? = null
        }
        val encryptedWithBrokenCipher = EncryptedPendingRegistrationPersistence(rawStorage, failingCipher)
        val nowMillis = 1_800_000_000_000L
        val store = PendingStudentRegistrationStore(encryptedWithBrokenCipher, clockMillis = { nowMillis })

        val saved = store.saveOrUpdate(
            PendingStudentRegistration(
                studentDocId = "LA_2026_FAIL",
                student = baseStudent(admissionNo = "LA/2026/FAIL"),
                portalUserId = "failstu",
                invitationToken = "T".repeat(44),
                invitationCreatedAtMillis = nowMillis,
                invitationExpiresAtMillis = nowMillis + PendingStudentRegistrationStore.MAX_CHECKPOINT_AGE_MILLIS,
                createdByUid = "uid_sub_p10",
                createdByRole = "SUB_ADMIN",
                collectorId = "subp10",
                expectedInstallmentCount = 12,
                lastSyncedInstallmentCount = 6,
                updatedAtMillis = nowMillis
            )
        )
        assertFalse("Cipher failure must fail closed and return false", saved)
        assertNull("Raw storage must remain empty on cipher failure (no plaintext fallback)", rawStorage.readRaw())

        // Inject plaintext or tampered ciphertext directly into backing storage -> must reject & clear
        val key = generateTestAes256Key()
        val encryptedReal = EncryptedPendingRegistrationPersistence(rawStorage, AesGcmCheckpointCipher(keyProvider = { key }))
        rawStorage.writeRaw("""{"items":[{"invitationToken":"PLAINTEXT_INJECTED"}]}""")
        assertNull("Unencrypted plaintext blob must be rejected", encryptedReal.readRaw())
        assertNull("Rejected plaintext blob must be wiped from storage", rawStorage.readRaw())

        rawStorage.writeRaw("v2gcm:deadbeef00112233445566778899aabbccddeeff0011223344556677")
        assertNull("Tampered GCM ciphertext must fail auth tag verification", encryptedReal.readRaw())
        assertNull("Tampered ciphertext must be wiped from storage", rawStorage.readRaw())
    }

    // -------------------------------------------------------------------------
    // 2. M-NEW-1: Automatic 72-hour expiration cleanup
    // -------------------------------------------------------------------------
    @Test
    fun mNew1_expiredCheckpointsOlderThan72Hours_areAutomaticallyPurgedFromMemoryAndStorage() {
        val rawStorage = InMemoryPendingRegistrationPersistence()
        val key = generateTestAes256Key()
        val encryptedPersistence = EncryptedPendingRegistrationPersistence(rawStorage, AesGcmCheckpointCipher(keyProvider = { key }))

        val t0 = 1_800_000_000_000L
        var currentNow = t0
        val store = PendingStudentRegistrationStore(encryptedPersistence, clockMillis = { currentNow })

        val freshCheckpoint = PendingStudentRegistration(
            studentDocId = "LA_2026_FRESH",
            student = baseStudent(admissionNo = "LA/2026/FRESH", portalUserId = "freshstu"),
            portalUserId = "freshstu",
            invitationToken = "F".repeat(44),
            invitationCreatedAtMillis = t0,
            invitationExpiresAtMillis = t0 + (96L * 60L * 60L * 1000L), // Even if expiresAt > 72h, 72h cap applies!
            createdByUid = "uid_sub_p10",
            createdByRole = "SUB_ADMIN",
            collectorId = "subp10",
            expectedInstallmentCount = 12,
            lastSyncedInstallmentCount = 6,
            updatedAtMillis = t0
        )
        assertTrue(store.saveOrUpdate(freshCheckpoint))
        assertEquals(1, store.listForCaller(adminCaller()).size)

        // Advance clock to 71h59m -> still valid
        currentNow = t0 + PendingStudentRegistrationStore.MAX_CHECKPOINT_AGE_MILLIS - 60_000L
        assertNotNull(store.findByStudentDocId("LA_2026_FRESH"))

        // Advance clock past 72h -> automatically purged on read and wiped from encrypted storage!
        currentNow = t0 + PendingStudentRegistrationStore.MAX_CHECKPOINT_AGE_MILLIS + 1_000L
        assertEquals(0, store.listForCaller(adminCaller()).size)
        assertNull(store.findByStudentDocId("LA_2026_FRESH"))
        assertNull("Empty post-purge store must clear backing encrypted storage", rawStorage.readRaw())
    }

    // -------------------------------------------------------------------------
    // 3. L1: Tampered checkpoint rejection with ZERO Firestore writes
    // -------------------------------------------------------------------------
    @Test
    fun l1_tamperedCheckpointFields_rejectSafelyWithoutWritingAnyFeeRecords() = runBlocking {
        val nowMillis = 1_800_000_000_000L
        val authoritativeStudent = baseStudent()
        val authoritativeBundle = StudentInitialFeeSchedulePlanner.build(authoritativeStudent, creatorId = "subp10")
        val token = "K".repeat(44)

        val validCheckpoint = PendingStudentRegistration(
            studentDocId = authoritativeBundle.studentDocId,
            student = authoritativeStudent,
            portalUserId = authoritativeStudent.userId,
            invitationToken = token,
            invitationCreatedAtMillis = nowMillis,
            invitationExpiresAtMillis = nowMillis + PendingStudentRegistrationStore.MAX_CHECKPOINT_AGE_MILLIS,
            createdByUid = "uid_sub_p10",
            createdByRole = "SUB_ADMIN",
            collectorId = "subp10",
            expectedInstallmentCount = 12,
            lastSyncedInstallmentCount = 6,
            updatedAtMillis = nowMillis
        )

        val tamperedCases: List<Pair<String, PendingStudentRegistration>> = listOf(
            "pendingFees" to validCheckpoint.copy(student = authoritativeStudent.copy(pendingFees = 12000.0)),
            "paidFees" to validCheckpoint.copy(student = authoritativeStudent.copy(paidFees = 58000.0)),
            "totalFees" to validCheckpoint.copy(student = authoritativeStudent.copy(totalFees = 99999.0)),
            "installmentCount" to validCheckpoint.copy(
                student = authoritativeStudent.copy(installmentCount = 24),
                expectedInstallmentCount = 24
            ),
            "expectedInstallmentCount" to validCheckpoint.copy(expectedInstallmentCount = 10),
            "paymentPlan" to validCheckpoint.copy(student = authoritativeStudent.copy(paymentPlan = "ONE-TIME")),
            "admissionNo" to validCheckpoint.copy(student = authoritativeStudent.copy(admissionNo = "LA/2026/OTHER")),
            "portalUserId" to validCheckpoint.copy(portalUserId = "hijacked_user"),
            "createdByUid" to validCheckpoint.copy(createdByUid = "uid_other_sub")
        )

        for ((label, tamperedCheckpoint) in tamperedCases) {
            val persistence = InMemoryPendingRegistrationPersistence()
            val store = PendingStudentRegistrationStore(persistence, clockMillis = { nowMillis })
            store.saveOrUpdate(tamperedCheckpoint)

            val stored = linkedMapOf<String, FeeInstallmentEntity>()
            authoritativeBundle.installments.take(6).forEach { stored[it.toFirestoreDoc().id] = it }

            val gateway = RecordingCloudGateway(
                studentState = serverStateFrom(authoritativeStudent, createdByUid = "uid_sub_p10", syncedCount = 6),
                invitationState = ServerInvitationState(
                    exists = true,
                    status = SPARK_INVITE_STATUS_PENDING,
                    portalUserId = authoritativeStudent.userId,
                    linkedEntityId = authoritativeBundle.studentDocId,
                    displayName = authoritativeStudent.name,
                    createdByUid = "uid_sub_p10",
                    createdByRole = "SUB_ADMIN",
                    createdAtMillis = nowMillis,
                    expiresAtMillis = nowMillis + PendingStudentRegistrationStore.MAX_CHECKPOINT_AGE_MILLIS
                ),
                storedInstallments = stored
            )

            val coordinator = StudentRegistrationResumeCoordinator(store)
            for (caller in listOf(ownerCaller(), adminCaller())) {
                // Re-save checkpoint for each caller check
                store.saveOrUpdate(tamperedCheckpoint)
                val result = coordinator.completeAndVerify(
                    caller = caller,
                    checkpoint = tamperedCheckpoint,
                    feeBundle = authoritativeBundle,
                    initialServerState = gateway.studentState,
                    resumedFromPending = true,
                    gateway = gateway
                )
                assertTrue(
                    "Tampered $label must fail for ${caller.role}, got $result",
                    result is SparkInvitationResult.Error
                )
                assertEquals(
                    "Tampered $label must return CHECKPOINT_MISMATCH",
                    StudentRegistrationResumeCoordinator.CODE_CHECKPOINT_MISMATCH,
                    (result as SparkInvitationResult.Error).code
                )
                assertEquals(
                    "Tampered $label must perform ZERO Firestore writes",
                    0,
                    gateway.commitCount
                )
                assertNull(
                    "Tampered $label checkpoint must be removed after mismatch",
                    store.findByStudentDocId(tamperedCheckpoint.studentDocId)
                )
            }
        }

        // Also reject when server portalAuthUid is already linked (student already activated)
        val persistence = InMemoryPendingRegistrationPersistence()
        val store = PendingStudentRegistrationStore(persistence, clockMillis = { nowMillis })
        store.saveOrUpdate(validCheckpoint)
        val alreadyLinkedGateway = RecordingCloudGateway(
            studentState = serverStateFrom(
                authoritativeStudent,
                createdByUid = "uid_sub_p10",
                portalAuthUid = "uid_already_activated",
                syncedCount = 6
            ),
            invitationState = ServerInvitationState(exists = true, status = SPARK_INVITE_STATUS_PENDING)
        )
        val linkedResult = StudentRegistrationResumeCoordinator(store).completeAndVerify(
            caller = adminCaller(),
            checkpoint = validCheckpoint,
            feeBundle = authoritativeBundle,
            initialServerState = alreadyLinkedGateway.studentState,
            resumedFromPending = true,
            gateway = alreadyLinkedGateway
        )
        assertTrue(linkedResult is SparkInvitationResult.Error)
        assertEquals(StudentRegistrationResumeCoordinator.CODE_RESUME_UNAVAILABLE, (linkedResult as SparkInvitationResult.Error).code)
        assertEquals(0, alreadyLinkedGateway.commitCount)
        assertNull(store.findByStudentDocId(validCheckpoint.studentDocId))
    }

    // -------------------------------------------------------------------------
    // 4. L1: Fee schedule reconstructed strictly from Source.SERVER values
    // -------------------------------------------------------------------------
    @Test
    fun l1_resumeReconstructsRemainingInstallmentsStrictlyFromServerState_ignoringUntrustedLocalAmounts() = runBlocking {
        val nowMillis = 1_800_000_000_000L
        val authoritativeStudent = baseStudent(
            totalFees = 70000.0,
            paidFees = 10000.0,
            pendingFees = 60000.0,
            installmentCount = 12
        )
        val serverBundle = StudentInitialFeeSchedulePlanner.build(authoritativeStudent, creatorId = "subp10")

        // Create a deliberately bogus local feeBundle with forged ₹1 installments & altered local metadata
        val bogusLocalStudent = authoritativeStudent.copy(
            name = "TAMPERED LOCAL NAME",
            courseName = "TAMPERED LOCAL COURSE",
            nextDueDate = "2099-01-01"
        )
        val bogusFeeBundle = StudentInitialFeeSchedulePlanner.build(
            authoritativeStudent.copy(totalFees = 10012.0, paidFees = 10000.0, pendingFees = 12.0),
            creatorId = "subp10"
        )
        assertEquals(1.0, bogusFeeBundle.installments.first().installmentAmount, 0.001)

        val token = "S".repeat(44)
        val checkpoint = PendingStudentRegistration(
            studentDocId = serverBundle.studentDocId,
            student = bogusLocalStudent, // Financial/identity fields match server, non-financial metadata altered
            portalUserId = authoritativeStudent.userId,
            invitationToken = token,
            invitationCreatedAtMillis = nowMillis,
            invitationExpiresAtMillis = nowMillis + PendingStudentRegistrationStore.MAX_CHECKPOINT_AGE_MILLIS,
            createdByUid = "uid_sub_p10",
            createdByRole = "SUB_ADMIN",
            collectorId = "subp10",
            expectedInstallmentCount = 12,
            lastSyncedInstallmentCount = 6,
            updatedAtMillis = nowMillis
        )

        val persistence = InMemoryPendingRegistrationPersistence()
        val store = PendingStudentRegistrationStore(persistence, clockMillis = { nowMillis })
        store.saveOrUpdate(checkpoint)

        val stored = linkedMapOf<String, FeeInstallmentEntity>()
        serverBundle.installments.take(6).forEach { stored[it.toFirestoreDoc().id] = it }

        val gateway = RecordingCloudGateway(
            studentState = serverStateFrom(authoritativeStudent, createdByUid = "uid_sub_p10", syncedCount = 6),
            invitationState = ServerInvitationState(
                exists = true,
                status = SPARK_INVITE_STATUS_PENDING,
                portalUserId = authoritativeStudent.userId,
                linkedEntityId = serverBundle.studentDocId,
                displayName = authoritativeStudent.name,
                createdByUid = "uid_sub_p10",
                createdByRole = "SUB_ADMIN",
                createdAtMillis = nowMillis,
                expiresAtMillis = nowMillis + PendingStudentRegistrationStore.MAX_CHECKPOINT_AGE_MILLIS
            ),
            storedInstallments = stored
        )

        val coordinator = StudentRegistrationResumeCoordinator(store)
        val result = coordinator.completeAndVerify(
            caller = adminCaller(),
            checkpoint = checkpoint,
            feeBundle = bogusFeeBundle, // Intentionally pass forged bundle; coordinator MUST ignore it!
            initialServerState = gateway.studentState,
            resumedFromPending = true,
            gateway = gateway
        )
        assertTrue("Resume must succeed using server-authoritative schedule: $result", result is SparkInvitationResult.Success)
        val created = (result as SparkInvitationResult.Success).data

        // All newly written installments (7..12) MUST have server-derived ₹5000 amount, server due dates, & server student name/course!
        assertEquals(6, gateway.writtenInstallments.size)
        val expectedByNumber = serverBundle.installments.associateBy { it.installmentNumber }
        for (inst in gateway.writtenInstallments) {
            val expected = expectedByNumber[inst.installmentNumber]
            assertNotNull("Unexpected installment number ${inst.installmentNumber}", expected)
            assertEquals("Installment amount must come from Source.SERVER pendingFees (60000/12=5000)", 5000.0, inst.installmentAmount, 0.01)
            assertEquals("Student name must come from Source.SERVER", "Ananya Verma", inst.studentName)
            assertEquals("Course name must come from Source.SERVER", "Data Science", inst.courseName)
            assertEquals("Due date must match Source.SERVER schedule, not tampered 2099-01-01", expected!!.dueDate, inst.dueDate)
            assertFalse(inst.dueDate.startsWith("2099"))
        }
        // verifiedStudent returned for Room sync MUST carry authoritative server values!
        assertNotNull(created.verifiedStudent)
        assertEquals("Ananya Verma", created.verifiedStudent!!.name)
        assertEquals("Data Science", created.verifiedStudent!!.courseName)
        assertEquals("2026-05-15", created.verifiedStudent!!.nextDueDate)
        assertEquals(12, gateway.storedInstallments.size)
    }

    // -------------------------------------------------------------------------
    // 5. SUB_ADMIN restriction preservation (cannot resume another user's student)
    // -------------------------------------------------------------------------
    @Test
    fun l1_subAdminCannotResumeAnotherCreatorsStudent() = runBlocking {
        val nowMillis = 1_800_000_000_000L
        val student = baseStudent()
        val bundle = StudentInitialFeeSchedulePlanner.build(student, creatorId = "subp10")
        val checkpoint = PendingStudentRegistration(
            studentDocId = bundle.studentDocId,
            student = student,
            portalUserId = student.userId,
            invitationToken = "Z".repeat(44),
            invitationCreatedAtMillis = nowMillis,
            invitationExpiresAtMillis = nowMillis + PendingStudentRegistrationStore.MAX_CHECKPOINT_AGE_MILLIS,
            createdByUid = "uid_sub_p10",
            createdByRole = "SUB_ADMIN",
            collectorId = "subp10",
            expectedInstallmentCount = 12,
            lastSyncedInstallmentCount = 6,
            updatedAtMillis = nowMillis
        )
        val persistence = InMemoryPendingRegistrationPersistence()
        val store = PendingStudentRegistrationStore(persistence, clockMillis = { nowMillis })
        store.saveOrUpdate(checkpoint)

        val gateway = RecordingCloudGateway(
            studentState = serverStateFrom(student, createdByUid = "uid_sub_p10", syncedCount = 6),
            invitationState = ServerInvitationState(exists = true, status = SPARK_INVITE_STATUS_PENDING)
        )
        val otherSubAdmin = subAdminCaller(uid = "uid_sub_other")
        val result = StudentRegistrationResumeCoordinator(store).completeAndVerify(
            caller = otherSubAdmin,
            checkpoint = checkpoint,
            feeBundle = bundle,
            initialServerState = gateway.studentState,
            resumedFromPending = true,
            gateway = gateway
        )
        assertTrue(result is SparkInvitationResult.Error)
        assertEquals("PERMISSION_DENIED", (result as SparkInvitationResult.Error).code)
        assertEquals(0, gateway.commitCount)
    }
}
