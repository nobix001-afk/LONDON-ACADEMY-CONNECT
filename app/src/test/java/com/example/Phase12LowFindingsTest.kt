package com.example

import android.security.keystore.KeyPermanentlyInvalidatedException
import com.example.data.firebase.AesGcmCheckpointCipher
import com.example.data.firebase.AndroidKeystoreCheckpointCipher
import com.example.data.firebase.CheckpointCipher
import com.example.data.firebase.EncryptedPendingRegistrationPersistence
import com.example.data.firebase.FirestoreAcademyMember
import com.example.data.firebase.FirestoreAccountInvitation
import com.example.data.firebase.FirestoreSubAdminPermissions
import com.example.data.firebase.InMemoryPendingRegistrationPersistence
import com.example.data.firebase.KeystoreKeyBackend
import com.example.data.firebase.PERMANENT_OWNER_EMAIL
import com.example.data.firebase.PERMANENT_OWNER_USERNAME
import com.example.data.firebase.PendingStudentRegistration
import com.example.data.firebase.PendingStudentRegistrationStore
import com.example.data.firebase.SPARK_INVITE_STATUS_PENDING
import com.example.data.firebase.SPARK_INVITE_TYPE_NEW_ACCOUNT
import com.example.data.firebase.ServerStudentRegistrationState
import com.example.data.firebase.SparkInvitationPolicy
import com.example.data.firebase.SparkInvitationResult
import com.example.data.firebase.StudentInitialFeeSchedulePlanner
import com.example.data.firebase.StudentRegistrationResumeCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.InvalidKeyException
import java.security.UnrecoverableKeyException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Phase 12 targeted tests verifying all four Low findings from the Phase 11 audit:
 * 1. Android Keystore invalidation detection, stale-alias deletion, fresh key regeneration,
 *    no plaintext fallback, and recoverable error on failed checkpoint save.
 * 2. YEARLY == 1 installment validation symmetry alongside ONE-TIME == 1 and global 1..24 cap.
 * 3. Consistent `isAccountUsable()` pre-checks across invitation creation, revocation,
 *    recovery, member lifecycle actions, and checkpoint resume.
 * 4. Owner protection and role-based security matrix preservation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Phase12LowFindingsTest {

    private fun generateAes256Key(): SecretKey =
        KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private class FakeKeystoreBackend(
        var aliasExists: Boolean = false,
        var currentKey: SecretKey? = null,
        var lookupErrorOnce: Throwable? = null,
        var alwaysFailGenerate: Boolean = false
    ) : KeystoreKeyBackend {
        var deleteCount = 0
        var generateCount = 0

        override fun hasAlias(): Boolean = aliasExists

        override fun getExistingSecretKey(): SecretKey? {
            lookupErrorOnce?.let { err ->
                lookupErrorOnce = null
                throw err
            }
            return currentKey
        }

        override fun deleteAlias() {
            deleteCount++
            aliasExists = false
            currentKey = null
        }

        override fun generateSecretKey(): SecretKey {
            generateCount++
            if (alwaysFailGenerate) {
                throw IllegalStateException("Keystore hardware unavailable")
            }
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            currentKey = key
            aliasExists = true
            return key
        }
    }

    private fun sampleStudent(
        admissionNo: String = "LA/2026/P12",
        paymentPlan: String = "MONTHLY",
        installmentCount: Int = 12
    ) = com.example.data.model.StudentEntity(
        admissionNo = admissionNo,
        name = "Meera Nair",
        contactNo = "9876501234",
        address = "South Delhi",
        courseName = "AI Engineering",
        branchName = "Main Campus",
        batchName = "Batch P12",
        dateOfJoining = "2026-05-01",
        courseDuration = "12 Months",
        totalFees = 70000.0,
        paidFees = 10000.0,
        pendingFees = 60000.0,
        paymentPlan = paymentPlan,
        installmentCount = installmentCount,
        assignedTeacherId = "EMP_T1",
        assignedTeacherName = "Teacher One",
        userId = "meerap12",
        nextDueDate = "2026-06-01",
        monthlyFeeAmount = 5000.0,
        status = "ACTIVE"
    )

    private fun sampleCheckpoint(nowMillis: Long = 1_800_000_000_000L): PendingStudentRegistration =
        PendingStudentRegistration(
            studentDocId = "LA_2026_P12",
            student = sampleStudent(),
            portalUserId = "meerap12",
            invitationToken = "P".repeat(44),
            invitationCreatedAtMillis = nowMillis,
            invitationExpiresAtMillis = nowMillis + PendingStudentRegistrationStore.MAX_CHECKPOINT_AGE_MILLIS,
            createdByUid = "uid_sub_p12",
            createdByRole = "SUB_ADMIN",
            collectorId = "subp12",
            expectedInstallmentCount = 12,
            lastSyncedInstallmentCount = 0,
            updatedAtMillis = nowMillis
        )

    // -------------------------------------------------------------------------
    // Finding 1: Keystore key invalidation recovery & non-silent checkpoint save error
    // -------------------------------------------------------------------------
    @Test
    fun finding1_unrecoverableKeystoreAlias_isDeletedRegeneratedAndEncryptsWithoutPlaintextFallback() {
        val backend = FakeKeystoreBackend(
            aliasExists = true,
            currentKey = null,
            lookupErrorOnce = UnrecoverableKeyException("Key invalidated after OS update")
        )
        val cipher = AndroidKeystoreCheckpointCipher(
            keyAlias = "test_alias",
            backend = backend,
            keyStoreGeneratesIv = false
        )
        val rawStorage = InMemoryPendingRegistrationPersistence()
        val encryptedPersistence = EncryptedPendingRegistrationPersistence(rawStorage, cipher)
        val nowMillis = 1_800_000_000_000L
        val store = PendingStudentRegistrationStore(encryptedPersistence, clockMillis = { nowMillis })

        val saved = store.saveOrUpdate(sampleCheckpoint(nowMillis))
        assertTrue("Regenerated key must allow encrypted checkpoint save to succeed", saved)
        assertEquals("Invalid alias must be deleted exactly once", 1, backend.deleteCount)
        assertEquals("Fresh AES-256 key must be generated", 1, backend.generateCount)

        val storedBlob = rawStorage.readRaw()
        assertNotNull(storedBlob)
        assertTrue(storedBlob!!.startsWith(AesGcmCheckpointCipher.ENVELOPE_PREFIX))
        assertFalse(storedBlob.contains("PPPPPPPP"))

        val loaded = store.findByStudentDocId("LA_2026_P12")
        assertNotNull(loaded)
        assertEquals("P".repeat(44), loaded!!.invitationToken)
    }

    @Test
    fun finding1_invalidatedKeyDuringCipherInit_recoversOnSingleRetry_andTamperedCiphertextPreservesHealthyKey() {
        // Fake key whose algorithm triggers InvalidKeyException inside AES Cipher.init
        val brokenKey = object : SecretKey {
            override fun getAlgorithm(): String = "DES"
            override fun getFormat(): String = "RAW"
            override fun getEncoded(): ByteArray = ByteArray(8)
        }
        val backend = FakeKeystoreBackend(
            aliasExists = true,
            currentKey = brokenKey
        )
        val cipher = AndroidKeystoreCheckpointCipher(
            keyAlias = "test_alias",
            backend = backend,
            keyStoreGeneratesIv = false
        )

        val encrypted = cipher.encrypt("""{"token":"secret"}""")
        assertNotNull("Cipher.init InvalidKeyException must trigger delete + regenerate + retry", encrypted)
        assertEquals(1, backend.deleteCount)
        assertEquals(1, backend.generateCount)

        // Tampered ciphertext (AEADBadTagException) MUST NOT delete the healthy regenerated key!
        val tampered = encrypted!!.dropLast(4) + if (encrypted.endsWith("0000")) "ffff" else "0000"
        assertNull("Tampered ciphertext must fail authentication tag check", cipher.decrypt(tampered))
        assertEquals("Healthy key must NOT be deleted on tampered ciphertext", 1, backend.deleteCount)
        assertEquals("""{"token":"secret"}""", cipher.decrypt(encrypted))

        // Verify KeyPermanentlyInvalidatedException is classified as recoverable invalidation
        assertTrue(
            AndroidKeystoreCheckpointCipher.isRecoverableKeyInvalidation(
                KeyPermanentlyInvalidatedException("Biometric/TEE key invalidated")
            )
        )
        assertTrue(
            AndroidKeystoreCheckpointCipher.isRecoverableKeyInvalidation(
                InvalidKeyException("Invalid key handle")
            )
        )
    }

    @Test
    fun finding1_permanentKeystoreFailure_returnsClearRecoverableCheckpointErrorWithZeroPlaintext() {
        val rawStorage = InMemoryPendingRegistrationPersistence()
        val failingCipher = object : CheckpointCipher {
            override fun encrypt(plaintext: String): String? = null
            override fun decrypt(envelope: String): String? = null
        }
        val store = PendingStudentRegistrationStore(
            persistence = EncryptedPendingRegistrationPersistence(rawStorage, failingCipher),
            clockMillis = { 1_800_000_000_000L }
        )

        val error = StudentRegistrationResumeCoordinator.persistInitialCheckpointOrError(
            pendingStore = store,
            checkpoint = sampleCheckpoint()
        )
        assertNotNull("Failed checkpoint save must NEVER be ignored silently", error)
        assertEquals(
            StudentRegistrationResumeCoordinator.CODE_CHECKPOINT_STORAGE_FAILED,
            error!!.code
        )
        assertTrue(error.message.contains("No cloud student record was created"))
        assertNull("Zero plaintext or partial data may be persisted on failure", rawStorage.readRaw())
    }

    // -------------------------------------------------------------------------
    // Finding 2: YEARLY == 1, ONE-TIME == 1, and global 1..24 validation symmetry
    // -------------------------------------------------------------------------
    @Test
    fun finding2_yearlyAndOneTimeEnforceSingleInstallment_whileMonthlyAndPartPaymentAllow1To24() {
        assertNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("YEARLY", 1))
        assertNotNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("YEARLY", 0))
        assertNotNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("YEARLY", 2))
        assertNotNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("YEARLY", 12))
        assertEquals(1, StudentInitialFeeSchedulePlanner.normalizeInstallmentCount("YEARLY", 12))

        assertNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("ONE-TIME", 1))
        assertNotNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("ONE-TIME", 2))
        assertEquals(1, StudentInitialFeeSchedulePlanner.normalizeInstallmentCount("ONE-TIME", 6))

        assertNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("MONTHLY", 1))
        assertNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("MONTHLY", 24))
        assertNotNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("MONTHLY", 0))
        assertNotNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("MONTHLY", 25))
        assertNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("PART PAYMENT", 24))
        assertNotNull(StudentInitialFeeSchedulePlanner.validateInstallmentCount("PART PAYMENT", 25))

        // Resume coordinator must reject any server/checkpoint YEARLY record with installmentCount > 1
        val nowMillis = 1_800_000_000_000L
        val store = PendingStudentRegistrationStore(InMemoryPendingRegistrationPersistence(), clockMillis = { nowMillis })
        val invalidYearlyStudent = sampleStudent(paymentPlan = "YEARLY", installmentCount = 2)
        val checkpoint = sampleCheckpoint(nowMillis).copy(
            student = invalidYearlyStudent,
            expectedInstallmentCount = 2
        )
        store.saveOrUpdate(checkpoint)

        val serverState = ServerStudentRegistrationState(
            exists = true,
            admissionNo = invalidYearlyStudent.admissionNo,
            name = invalidYearlyStudent.name,
            courseName = invalidYearlyStudent.courseName,
            branchName = invalidYearlyStudent.branchName,
            batchName = invalidYearlyStudent.batchName,
            dateOfJoining = invalidYearlyStudent.dateOfJoining,
            courseDuration = invalidYearlyStudent.courseDuration,
            totalFees = invalidYearlyStudent.totalFees,
            paidFees = invalidYearlyStudent.paidFees,
            pendingFees = invalidYearlyStudent.pendingFees,
            paymentPlan = "YEARLY",
            installmentCount = 2,
            assignedTeacherId = invalidYearlyStudent.assignedTeacherId,
            assignedTeacherName = invalidYearlyStudent.assignedTeacherName,
            portalUserId = invalidYearlyStudent.userId,
            portalAuthUid = "",
            createdByUid = "uid_sub_p12",
            initialScheduleSyncedCount = 1,
            nextDueDate = invalidYearlyStudent.nextDueDate,
            monthlyFeeAmount = invalidYearlyStudent.monthlyFeeAmount,
            status = "ACTIVE"
        )
        val admin = FirestoreAcademyMember(
            uid = "uid_admin_p12",
            role = "ADMIN",
            isActive = true,
            email = "admin.p12@gmail.com",
            portalUserId = "adminp12",
            accountStatus = "ACTIVE"
        )
        val planResult = StudentRegistrationResumeCoordinator(store).validateAndReconstructResumePlan(
            caller = admin,
            checkpoint = checkpoint,
            serverStudent = serverState
        )
        assertTrue("Invalid YEARLY installmentCount=2 must fail resume validation", planResult is SparkInvitationResult.Error)
        assertEquals(
            StudentRegistrationResumeCoordinator.CODE_CHECKPOINT_MISMATCH,
            (planResult as SparkInvitationResult.Error).code
        )
    }

    // -------------------------------------------------------------------------
    // Finding 3 & 4: Consistent isAccountUsable() pre-checks & Owner/Role RBAC matrix
    // -------------------------------------------------------------------------
    @Test
    fun finding3_supersededSuspendedAndInactiveAccounts_areBlockedConsistentlyAcrossAllInvitationAndResumeChecks() {
        val owner = FirestoreAcademyMember(
            uid = "h0e9Ei4q5GRb8hEarHmWhptnlBw1",
            role = "OWNER",
            isActive = true,
            email = PERMANENT_OWNER_EMAIL,
            portalUserId = PERMANENT_OWNER_USERNAME,
            accountStatus = "ACTIVE"
        )
        val activeAdmin = FirestoreAcademyMember(
            uid = "uid_admin_ok",
            role = "ADMIN",
            isActive = true,
            email = "admin.ok@gmail.com",
            portalUserId = "adminok",
            accountStatus = "ACTIVE"
        )
        val activeSubAdmin = FirestoreAcademyMember(
            uid = "uid_sub_p12",
            role = "SUB_ADMIN",
            isActive = true,
            email = "sub.ok@portal.londonacademy.internal",
            portalUserId = "subok",
            accountStatus = "ACTIVE",
            permissions = FirestoreSubAdminPermissions(canCreateStudents = true)
        )
        val targetMember = FirestoreAcademyMember(
            uid = "uid_teacher_target",
            role = "TEACHER",
            isActive = true,
            email = "teacher1@portal.londonacademy.internal",
            portalUserId = "teacher1",
            accountStatus = "ACTIVE"
        )
        val pendingInvite = FirestoreAccountInvitation(
            token = "I".repeat(44),
            inviteType = SPARK_INVITE_TYPE_NEW_ACCOUNT,
            status = SPARK_INVITE_STATUS_PENDING,
            portalUserId = "student1",
            authEmail = "student1.0123456789abcdef0123456789abcdef@portal.londonacademy.internal",
            displayName = "Student One",
            role = "STUDENT",
            createdByUid = "uid_sub_p12",
            createdByRole = "SUB_ADMIN"
        )

        // Edge case: isActive=true locally/stale, but accountStatus=SUPERSEDED or supersededByUid set or SUSPENDED
        val unusableCallers = listOf(
            activeAdmin.copy(accountStatus = "SUPERSEDED", supersededByUid = "uid_admin_new"),
            activeAdmin.copy(supersededByUid = "uid_admin_new"),
            activeAdmin.copy(accountStatus = "SUSPENDED"),
            activeAdmin.copy(isActive = false),
            activeSubAdmin.copy(accountStatus = "SUPERSEDED", supersededByUid = "uid_sub_new"),
            activeSubAdmin.copy(accountStatus = "SUSPENDED"),
            activeSubAdmin.copy(isActive = false)
        )

        val nowMillis = 1_800_000_000_000L
        val store = PendingStudentRegistrationStore(InMemoryPendingRegistrationPersistence(), clockMillis = { nowMillis })
        store.saveOrUpdate(sampleCheckpoint(nowMillis))

        for (caller in unusableCallers) {
            assertFalse("Caller ${caller.uid}/${caller.accountStatus} must not be usable", caller.isAccountUsable())
            assertTrue(SparkInvitationPolicy.allowedInvitationRoles(caller).isEmpty())
            assertFalse(SparkInvitationPolicy.canCreateInvitationForRole(caller, "STUDENT"))
            assertFalse(SparkInvitationPolicy.canRevokeInvitation(caller, pendingInvite))
            assertNotNull(SparkInvitationPolicy.validateRecoveryInvitationPermission(caller, targetMember))
            assertNotNull(SparkInvitationPolicy.validateMemberLifecycleAction(caller, targetMember, "deactivate"))
            assertTrue("Unusable caller must see zero resumable checkpoints", store.listForCaller(caller).isEmpty())
        }

        // Verify valid OWNER, ADMIN, and SUB_ADMIN permissions remain completely intact
        assertTrue(owner.isAccountUsable())
        assertTrue(SparkInvitationPolicy.canCreateInvitationForRole(owner, "ADMIN"))
        assertFalse("Even OWNER cannot invite another OWNER", SparkInvitationPolicy.canCreateInvitationForRole(owner, "OWNER"))
        assertTrue(SparkInvitationPolicy.canCreateInvitationForRole(activeAdmin, "STUDENT"))
        assertNull(SparkInvitationPolicy.validateRecoveryInvitationPermission(activeAdmin, targetMember))
        assertNotNull(
            "ADMIN must never be able to deactivate permanent OWNER",
            SparkInvitationPolicy.validateMemberLifecycleAction(activeAdmin, owner, "deactivate")
        )
        assertTrue(SparkInvitationPolicy.canCreateInvitationForRole(activeSubAdmin, "STUDENT"))
        assertFalse(SparkInvitationPolicy.canCreateInvitationForRole(activeSubAdmin, "TEACHER"))
        assertEquals(1, store.listForCaller(activeSubAdmin).size)
        assertEquals(1, store.listForCaller(activeAdmin).size)
    }
}
