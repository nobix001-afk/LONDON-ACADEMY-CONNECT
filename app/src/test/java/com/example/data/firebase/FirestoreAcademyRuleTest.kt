package com.example.data.firebase

import com.example.base.FirestoreEmulatorTestBase
import com.example.data.model.BranchEntity
import com.example.data.model.CourseEntity
import com.example.data.model.EmployeeEntity
import com.example.data.model.FeePaymentEntity
import com.example.data.model.OfficeSettingsEntity
import com.example.data.model.StudentAttendanceEntity
import com.example.data.model.StudentEntity
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.UUID

/**
 * Android Firestore SDK emulator integration tests aligned with the hardened zero-trust RBAC rules:
 * - Unauthorized ordinary/legacy email accounts (e.g., `alice@test.com`, `bob@test.com`) MUST be
 *   denied all reads and writes to `/academy/main/...` and `/users/{uid}` paths.
 * - Verified Permanent OWNER (`nobix001@gmail.com`) is permitted full academy CRUD.
 * - Unauthenticated callers are denied all reads.
 *
 * Requires both Firebase Auth (127.0.0.1:9099) and Firestore (127.0.0.1:8085) emulators;
 * automatically skipped via JUnit Assume when offline. Comprehensive 23-case role-based rules
 * testing runs directly against the Firestore Emulator in `firestore.test.js`.
 */
class FirestoreAcademyRuleTest : FirestoreEmulatorTestBase() {

    @Test
    fun verifiedPermanentOwner_crudForAcademyRecords_succeeds_andUnauthorizedUserIsDenied() = runBlocking {
        val ownerUid = signInVerifiedPermanentOwner(PERMANENT_OWNER_EMAIL)
        val ownerRepo = FirestoreAcademyRepository(firestore)

        val branchName = "Branch_${UUID.randomUUID().toString().take(8)}"
        val branchRes = withTimeout(DEFAULT_TIMEOUT_MS) {
            ownerRepo.saveBranch(
                ownerUid,
                BranchEntity(
                    branchName = branchName,
                    address = "Sector 5, New Delhi",
                    contactNo = "9876543210",
                    addedBy = "OWNER"
                )
            )
        }
        assertTrue("Verified Permanent Owner must be allowed to save branch", branchRes.isSuccess)

        val observedBranches = withTimeout(FLOW_TIMEOUT_MS) {
            ownerRepo.observeBranches(ownerUid).first { list -> list.any { it.branchName == branchName } }
        }
        assertTrue(observedBranches.any { it.branchName == branchName })

        val courseName = "Course_${UUID.randomUUID().toString().take(8)}"
        val courseRes = withTimeout(DEFAULT_TIMEOUT_MS) {
            ownerRepo.saveCourse(
                ownerUid,
                CourseEntity(
                    courseName = courseName,
                    defaultDuration = "12 Months",
                    defaultFees = 45000.0,
                    addedBy = "OWNER"
                )
            )
        }
        assertTrue(courseRes.isSuccess)

        val empId = "emp_${UUID.randomUUID().toString().take(8)}"
        val empRes = withTimeout(DEFAULT_TIMEOUT_MS) {
            ownerRepo.saveEmployee(
                ownerUid,
                EmployeeEntity(
                    employeeId = empId,
                    name = "Rahul Sharma",
                    contactNo = "9876543212",
                    email = "rahul@londonacademy.edu",
                    department = "Teaching Staff",
                    branchName = branchName,
                    dateOfJoining = "2026-01-10"
                )
            )
        }
        assertTrue(empRes.isSuccess)

        val admNo = "LA_${UUID.randomUUID().toString().take(8)}"
        val stuRes = withTimeout(DEFAULT_TIMEOUT_MS) {
            ownerRepo.saveStudent(
                ownerUid,
                StudentEntity(
                    admissionNo = admNo,
                    name = "Aman Gupta",
                    contactNo = "9876543216",
                    address = "Green Park",
                    courseName = courseName,
                    branchName = branchName,
                    batchName = "Morning Batch A",
                    dateOfJoining = "2026-11-01",
                    courseDuration = "6 Months",
                    totalFees = 45000.0,
                    paidFees = 15000.0,
                    pendingFees = 30000.0,
                    paymentPlan = "PART PAYMENT",
                    installmentCount = 3,
                    assignedTeacherId = empId,
                    assignedTeacherName = "Rahul Sharma",
                    userId = "stu_${admNo.lowercase()}"
                )
            )
        }
        assertTrue(stuRes.isSuccess)

        val attRes = withTimeout(DEFAULT_TIMEOUT_MS) {
            ownerRepo.saveStudentAttendance(
                ownerUid,
                StudentAttendanceEntity(
                    admissionNo = admNo,
                    studentName = "Aman Gupta",
                    courseName = courseName,
                    batchName = "Morning Batch A",
                    date = "2026-11-15",
                    status = "PRESENT",
                    markedByUserId = empId,
                    checkInTime = "10:00:00",
                    checkOutTime = "12:00:00",
                    workedMinutes = 120,
                    requiredMinutes = 120,
                    notes = "Sunday Weekly Off • Attendance Open"
                )
            )
        }
        assertTrue(attRes.isSuccess)

        val payRes = withTimeout(DEFAULT_TIMEOUT_MS) {
            ownerRepo.saveFeePayment(
                ownerUid,
                FeePaymentEntity(
                    receiptNo = "REC-${UUID.randomUUID().toString().take(8)}",
                    admissionNo = admNo,
                    studentName = "Aman Gupta",
                    amount = 15000.0,
                    paymentDate = "2026-11-15",
                    paymentMode = "UPI",
                    paymentPlan = "PART PAYMENT",
                    collectedBy = "OWNER"
                )
            )
        }
        assertTrue(payRes.isSuccess)

        val settingsRes = withTimeout(DEFAULT_TIMEOUT_MS) {
            ownerRepo.saveOfficeSettings(ownerUid, OfficeSettingsEntity())
        }
        assertTrue(settingsRes.isSuccess)

        val auditRes = withTimeout(DEFAULT_TIMEOUT_MS) {
            ownerRepo.logAudit(
                userId = ownerUid,
                actorId = "adminla000",
                role = "OWNER",
                action = "TEST_LOG",
                details = "Rule verification audit entry",
                date = "2026-11-15",
                time = "10:00:00"
            )
        }
        assertTrue(auditRes.isSuccess)

        // Switch to an unauthorized ordinary account and verify academy student read is DENIED
        signInTestUser(UNAUTHORIZED_OTHER_EMAIL)
        val unauthorizedRepo = FirestoreAcademyRepository(firestore)
        val crossReadResult = withTimeout(DEFAULT_TIMEOUT_MS) {
            unauthorizedRepo.getStudentByAdmissionNo(ownerUid, admNo)
        }
        assertTrue("Unauthorized user must be denied reading Owner-created student", crossReadResult.isFailure)
        val firestoreEx = crossReadResult.exceptionOrNull()?.unwrapFirestoreException()
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreEx?.code)
    }

    @Test
    fun unauthorizedLegacyEmailAccount_isDeniedAllAcademyWritesAndReads() = runBlocking {
        val unauthorizedUid = signInTestUser(UNAUTHORIZED_LEGACY_EMAIL)
        val repo = FirestoreAcademyRepository(firestore)

        val branchRes = withTimeout(DEFAULT_TIMEOUT_MS) {
            repo.saveBranch(
                unauthorizedUid,
                BranchEntity(
                    branchName = "RogueBranch_${UUID.randomUUID().toString().take(6)}",
                    address = "Unauthorized",
                    contactNo = "9999999999",
                    addedBy = "ROGUE"
                )
            )
        }
        assertTrue("Unauthorized legacy account must NOT write academy branches", branchRes.isFailure)
        assertEquals(
            FirebaseFirestoreException.Code.PERMISSION_DENIED,
            branchRes.exceptionOrNull()?.unwrapFirestoreException()?.code
        )

        val stuRes = withTimeout(DEFAULT_TIMEOUT_MS) {
            repo.saveStudent(
                unauthorizedUid,
                StudentEntity(
                    admissionNo = "ROGUE_${UUID.randomUUID().toString().take(6)}",
                    name = "Unauthorized Student",
                    contactNo = "9876543216",
                    address = "Delhi",
                    courseName = "Full Stack",
                    branchName = "Main Campus (Delhi)",
                    batchName = "Batch A",
                    dateOfJoining = "2026-11-01",
                    courseDuration = "6 Months",
                    totalFees = 50000.0,
                    paidFees = 10000.0,
                    pendingFees = 40000.0,
                    paymentPlan = "MONTHLY",
                    installmentCount = 6,
                    assignedTeacherId = "trainer1",
                    assignedTeacherName = "Rahul Sharma",
                    userId = "stu_rogue"
                )
            )
        }
        assertTrue("Unauthorized legacy account must NOT write academy students", stuRes.isFailure)
        assertEquals(
            FirebaseFirestoreException.Code.PERMISSION_DENIED,
            stuRes.exceptionOrNull()?.unwrapFirestoreException()?.code
        )

        try {
            withTimeout(FLOW_TIMEOUT_MS) {
                repo.observeStudents(unauthorizedUid).first()
            }
            fail("Expected PERMISSION_DENIED when unauthorized legacy user observes academy students")
        } catch (e: Exception) {
            val firestoreEx = e.unwrapFirestoreException()
                ?: throw AssertionError("Expected nested FirebaseFirestoreException, got $e", e)
            assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreEx.code)
        }
    }

    @Test
    fun observeStudents_unauthenticatedUser_failsWithPermissionDenied() = runBlocking {
        auth.signOut()
        val repo = FirestoreAcademyRepository(firestore)
        try {
            withTimeout(FLOW_TIMEOUT_MS) {
                repo.observeStudents("some_user_uid").first()
            }
            fail("Expected PERMISSION_DENIED when observing students while signed out")
        } catch (e: Exception) {
            val firestoreEx = e.unwrapFirestoreException()
                ?: throw AssertionError("Expected nested FirebaseFirestoreException, got $e", e)
            assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreEx.code)
        }
    }

    private companion object {
        const val UNAUTHORIZED_LEGACY_EMAIL = "alice@test.com"
        const val UNAUTHORIZED_OTHER_EMAIL = "bob@test.com"
        const val DEFAULT_TIMEOUT_MS = 5000L
        const val FLOW_TIMEOUT_MS = 3000L
    }
}
