package com.example

import com.example.data.firebase.FirestoreAcademyMember
import com.example.data.firebase.SparkInvitationPolicy
import com.example.data.firebase.StudentInitialFeeSchedulePlanner
import com.example.data.firebase.toFirestoreDoc
import com.example.data.model.StudentEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.GregorianCalendar

/**
 * Phase 7 unit tests verifying M1 (block SUPERSEDED account reactivation & usability)
 * and M3 (deterministic, retry-safe initial student fee payment & installment planning).
 */
class Phase7MediumFindingsTest {

    private fun ownerCaller() = FirestoreAcademyMember(
        uid = "h0e9Ei4q5GRb8hEarHmWhptnlBw1",
        role = "OWNER",
        isActive = true,
        email = "nobix001@gmail.com",
        portalUserId = "adminla000",
        displayName = "Admin Main Account",
        accountStatus = "ACTIVE"
    )

    private fun adminCaller() = FirestoreAcademyMember(
        uid = "uid_admin_01",
        role = "ADMIN",
        isActive = true,
        email = "admin1@gmail.com",
        portalUserId = "admin01",
        displayName = "Admin One",
        accountStatus = "ACTIVE"
    )

    private fun baseStudent(
        admissionNo: String = "STU-2026-101",
        totalFees: Double = 50000.0,
        paidFees: Double = 10000.0,
        pendingFees: Double = 40000.0,
        paymentPlan: String = "PART PAYMENT",
        installmentCount: Int = 3,
        nextDueDate: String = "2026-05-01"
    ) = StudentEntity(
        admissionNo = admissionNo,
        name = "Aarav Sharma",
        contactNo = "9876543210",
        address = "New Delhi",
        courseName = "Full Stack Development",
        branchName = "Main Campus",
        batchName = "Morning Batch A",
        dateOfJoining = "2026-04-01",
        courseDuration = "6 Months",
        totalFees = totalFees,
        paidFees = paidFees,
        pendingFees = pendingFees,
        paymentPlan = paymentPlan,
        installmentCount = installmentCount,
        assignedTeacherId = "EMP_T1",
        assignedTeacherName = "Teacher One",
        userId = "aarav101",
        nextDueDate = nextDueDate
    )

    // =========================================================================
    // M1: SUPERSEDED ACCOUNT REACTIVATION & ACCESS GUARDS
    // =========================================================================

    @Test
    fun m1_validateMemberLifecycleAction_blocksActivateAndDeactivateOnSupersededMemberForOwnerAndAdmin() {
        val supersededByStatus = FirestoreAcademyMember(
            uid = "uid_old_1",
            role = "TEACHER",
            isActive = false,
            email = "teacher1.0123456789abcdef0123456789abcdef@portal.londonacademy.internal",
            portalUserId = "teacher1",
            displayName = "Old Teacher",
            accountStatus = "SUPERSEDED",
            supersededByUid = "uid_new_1"
        )
        val supersededByUidOnly = supersededByStatus.copy(accountStatus = "INACTIVE")

        listOf(ownerCaller(), adminCaller()).forEach { caller ->
            listOf(supersededByStatus, supersededByUidOnly).forEach { target ->
                val activateErr = SparkInvitationPolicy.validateMemberLifecycleAction(caller, target, "activate")
                assertNotNull("Caller ${caller.role} must be blocked from activating superseded member", activateErr)
                assertTrue(activateErr!!.contains("Superseded", ignoreCase = true))

                val deactivateErr = SparkInvitationPolicy.validateMemberLifecycleAction(caller, target, "deactivate")
                assertNotNull("Caller ${caller.role} must be blocked from deactivating superseded member", deactivateErr)
                assertTrue(deactivateErr!!.contains("Superseded", ignoreCase = true))
            }
        }
    }

    @Test
    fun m1_validateMemberLifecycleAction_allowsNormalToggleForNonSupersededMember_andProtectsOwner() {
        val inactiveMember = FirestoreAcademyMember(
            uid = "uid_staff_normal",
            role = "STAFF",
            isActive = false,
            email = "staff1.0123456789abcdef0123456789abcdef@portal.londonacademy.internal",
            portalUserId = "staff1",
            displayName = "Normal Staff",
            accountStatus = "INACTIVE",
            supersededByUid = ""
        )

        assertNull(SparkInvitationPolicy.validateMemberLifecycleAction(ownerCaller(), inactiveMember, "activate"))
        assertNull(SparkInvitationPolicy.validateMemberLifecycleAction(adminCaller(), inactiveMember, "activate"))
        assertNull(SparkInvitationPolicy.validateMemberLifecycleAction(adminCaller(), inactiveMember.copy(isActive = true, accountStatus = "ACTIVE"), "deactivate"))

        // Permanent OWNER remains protected
        assertNotNull(SparkInvitationPolicy.validateMemberLifecycleAction(adminCaller(), ownerCaller(), "deactivate"))
        assertNotNull(SparkInvitationPolicy.validateMemberLifecycleAction(adminCaller(), ownerCaller(), "delete"))
    }

    @Test
    fun m1_isAccountUsable_rejectsSupersededMemberEvenIfIsActiveTrue() {
        val corruptedSupersededStatus = FirestoreAcademyMember(
            uid = "uid_corrupt_1",
            role = "SUB_ADMIN",
            isActive = true,
            email = "sub1.0123456789abcdef0123456789abcdef@portal.londonacademy.internal",
            portalUserId = "sub1",
            accountStatus = "SUPERSEDED",
            supersededByUid = ""
        )
        val corruptedSupersededUid = corruptedSupersededStatus.copy(
            accountStatus = "ACTIVE",
            supersededByUid = "uid_recovered_2"
        )

        assertFalse(corruptedSupersededStatus.isAccountUsable())
        assertFalse(corruptedSupersededUid.isAccountUsable())
    }

    // =========================================================================
    // M3: DETERMINISTIC ATOMIC STUDENT INITIAL FEE & INSTALLMENT PLANNER
    // =========================================================================

    @Test
    fun m3_planner_buildsDeterministicReceiptId_andRetryProducesIdenticalIds() {
        val student = baseStudent(admissionNo = "LA/2026/09")
        val fixedClock = { GregorianCalendar(2026, Calendar.APRIL, 1) }

        val first = StudentInitialFeeSchedulePlanner.build(student, creatorId = "subadmin1", baseCalendarProvider = fixedClock)
        val retry = StudentInitialFeeSchedulePlanner.build(student, creatorId = "subadmin1", baseCalendarProvider = fixedClock)

        assertEquals("LA_2026_09", first.studentDocId)
        assertEquals("REC-INIT-LA_2026_09", first.initialPayment?.receiptNo)
        assertEquals(first.initialPayment?.receiptNo, retry.initialPayment?.receiptNo)
        assertEquals(
            first.installments.map { it.toFirestoreDoc().id },
            retry.installments.map { it.toFirestoreDoc().id }
        )

        // Ensure studentDocId matches across Student, FeePayment, and FeeInstallment Firestore docs
        val studentFsDoc = student.toFirestoreDoc()
        val paymentFsDoc = first.initialPayment!!.toFirestoreDoc()
        assertEquals(studentFsDoc.id, paymentFsDoc.studentDocId)
        assertEquals(paymentFsDoc.receiptNo, paymentFsDoc.id)
        first.installments.forEach { inst ->
            assertEquals(studentFsDoc.id, inst.toFirestoreDoc().studentDocId)
        }
    }

    @Test
    fun m3_planner_generatesExactInitialPaymentAndInstallmentsForPartPaymentAndOneTime() {
        val partStudent = baseStudent(
            totalFees = 50000.0,
            paidFees = 10000.0,
            pendingFees = 40000.0,
            paymentPlan = "PART PAYMENT",
            installmentCount = 3
        )
        val partBundle = StudentInitialFeeSchedulePlanner.build(partStudent, creatorId = "subadmin1")
        assertNotNull(partBundle.initialPayment)
        assertEquals(10000.0, partBundle.initialPayment!!.amount, 0.001)
        assertEquals("subadmin1", partBundle.initialPayment!!.collectedBy)
        assertEquals(3, partBundle.installments.size)
        assertEquals(40000.0, partBundle.installments.sumOf { it.installmentAmount }, 0.001)
        partBundle.installments.forEachIndexed { idx, inst ->
            assertEquals(idx + 1, inst.installmentNumber)
            assertEquals(0.0, inst.amountPaid, 0.001)
            assertEquals(inst.installmentAmount, inst.remainingAmount, 0.001)
            assertEquals("PENDING", inst.status)
        }

        val oneTimeStudent = baseStudent(
            admissionNo = "STU-ONETIME",
            totalFees = 30000.0,
            paidFees = 0.0,
            pendingFees = 30000.0,
            paymentPlan = "ONE-TIME",
            installmentCount = 1
        )
        val oneTimeBundle = StudentInitialFeeSchedulePlanner.build(oneTimeStudent, creatorId = "admin1")
        assertNull("paidFees == 0 must not generate an initial fee payment", oneTimeBundle.initialPayment)
        assertEquals(1, oneTimeBundle.installments.size)
        assertEquals(30000.0, oneTimeBundle.installments.first().installmentAmount, 0.001)
    }

    @Test
    fun m3_planner_handlesFullPaymentZeroPending_capsInstallmentsAt24_andNeverProducesNegativeAmounts() {
        val fullyPaid = baseStudent(
            admissionNo = "STU-PAIDFULL",
            totalFees = 25000.0,
            paidFees = 25000.0,
            pendingFees = 0.0
        )
        val paidBundle = StudentInitialFeeSchedulePlanner.build(fullyPaid, creatorId = "owner")
        assertNotNull(paidBundle.initialPayment)
        assertEquals(25000.0, paidBundle.initialPayment!!.amount, 0.001)
        assertTrue(paidBundle.installments.isEmpty())

        val cappedStudent = baseStudent(
            admissionNo = "STU-CAP48",
            totalFees = 50000.0,
            paidFees = 2000.0,
            pendingFees = 48000.0,
            paymentPlan = "MONTHLY",
            installmentCount = 48
        )
        val cappedBundle = StudentInitialFeeSchedulePlanner.build(cappedStudent, creatorId = "subadmin1")
        assertEquals(24, cappedBundle.installments.size)
        assertEquals(48000.0, cappedBundle.installments.sumOf { it.installmentAmount }, 0.001)

        // Tiny odd balance rounding safety (never negative!)
        val tinyOdd = baseStudent(
            admissionNo = "STU-TINY",
            totalFees = 4.0,
            paidFees = 0.0,
            pendingFees = 4.0,
            paymentPlan = "MONTHLY",
            installmentCount = 6
        )
        val tinyBundle = StudentInitialFeeSchedulePlanner.build(tinyOdd, creatorId = "subadmin1")
        assertEquals(6, tinyBundle.installments.size)
        tinyBundle.installments.forEach { inst ->
            assertTrue("Installment amount must never be negative", inst.installmentAmount >= 0.0)
            assertTrue("Installment amount must not exceed pendingFees", inst.installmentAmount <= 4.0)
            assertEquals(inst.installmentAmount, inst.remainingAmount, 0.001)
        }
        assertEquals(4.0, tinyBundle.installments.sumOf { it.installmentAmount }, 0.01)
    }

    @Test
    fun m3_planner_capsLongAdmissionReceiptNoToMatchFirestoreRules60CharLimit() {
        val longAdm = "A".repeat(60)
        val receiptNo = StudentInitialFeeSchedulePlanner.buildInitialReceiptNo(longAdm)
        assertEquals(59, receiptNo.length)
        assertTrue(receiptNo.startsWith("REC-INIT-"))
    }
}
