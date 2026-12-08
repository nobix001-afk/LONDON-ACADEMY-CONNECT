package com.example.data.firebase

import com.example.data.model.FeeInstallmentEntity
import com.example.data.model.FeePaymentEntity
import com.example.data.model.StudentEntity
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Deterministic bundle of initial admission fee records derived for a newly registered student.
 * Written atomically (and resumed idempotently for >6-installment schedules) so initial fees
 * and installments can never be silently lost, mismatched, or duplicated.
 */
data class InitialStudentFeeBundle(
    val studentDocId: String,
    val normalizedInstallmentCount: Int,
    val initialPayment: FeePaymentEntity?,
    val installments: List<FeeInstallmentEntity>
)

/**
 * Result of a verified student + invitation + username reservation + initial fee/installment registration.
 */
data class CreatedStudentRegistration(
    val invitation: CreatedSparkInvitation,
    val feeBundle: InitialStudentFeeBundle,
    val resumedFromPending: Boolean = false,
    val verifiedStudent: StudentEntity? = null
)

object StudentInitialFeeSchedulePlanner {

    const val INITIAL_RECEIPT_PREFIX = "REC-INIT-"
    const val MAX_INITIAL_INSTALLMENTS = 24
    private const val FALLBACK_ANCHOR_DATE = "2026-01-01"

    /**
     * Validates the requested [installmentCount] for [paymentPlan] against the unified 1..24 cap
     * (and ONE-TIME = 1). Returns a user-facing error message or `null` if valid.
     */
    fun validateInstallmentCount(paymentPlan: String, installmentCount: Int): String? {
        val cleanPlan = paymentPlan.trim().uppercase(Locale.US)
        if (cleanPlan == "ONE-TIME") {
            return if (installmentCount == 1) null
            else "ONE-TIME payment plan must have exactly 1 installment."
        }
        if (cleanPlan == "YEARLY") {
            return if (installmentCount == 1) null
            else "YEARLY payment plan must have exactly 1 installment."
        }
        if (installmentCount < 1 || installmentCount > MAX_INITIAL_INSTALLMENTS) {
            return "Installment count must be between 1 and $MAX_INITIAL_INSTALLMENTS."
        }
        return null
    }

    /**
     * Normalizes [installmentCount] for [paymentPlan] to the unified range (ONE-TIME/YEARLY = 1,
     * otherwise 1..24) so the student record, planner, UI, and Firestore rules always agree.
     */
    fun normalizeInstallmentCount(paymentPlan: String, installmentCount: Int): Int {
        val cleanPlan = paymentPlan.trim().uppercase(Locale.US)
        return when (cleanPlan) {
            "ONE-TIME", "YEARLY" -> 1
            else -> installmentCount.coerceIn(1, MAX_INITIAL_INSTALLMENTS)
        }
    }

    /**
     * Builds the deterministic initial admission receipt number for [admissionNo].
     * Strictly matches `firestore.rules`: `'REC-INIT-' + stuDocId[0:50]` so retries never create
     * duplicate initial fee receipts and rules can enforce at-most-one initial payment per new student.
     */
    fun buildInitialReceiptNo(admissionNo: String): String {
        val studentDocId = sanitizeFirestoreId(admissionNo, "stu")
        val suffix = if (studentDocId.length > 50) studentDocId.substring(0, 50) else studentDocId
        return "$INITIAL_RECEIPT_PREFIX$suffix"
    }

    /**
     * Builds the exact deterministic Firestore document ID for a student's initial fee installment.
     * Strictly matches `firestore.rules` `expectedInstallmentDocId(stuDocId, instNum)`:
     * `stuDocId[0:100] + '_inst_' + installmentNumber`.
     */
    fun buildDeterministicInstallmentId(admissionNo: String, installmentNumber: Int): String {
        val studentDocId = sanitizeFirestoreId(admissionNo, "stu")
        val prefix = if (studentDocId.length > 100) studentDocId.substring(0, 100) else studentDocId
        val safeNum = installmentNumber.coerceIn(1, MAX_INITIAL_INSTALLMENTS)
        return "${prefix}_inst_${safeNum}"
    }

    /**
     * Deterministically generates the initial fee payment (when `paidFees > 0`) and initial
     * installment schedule (when `pendingFees > 0`) for a newly registered [student].
     *
     * When `student.nextDueDate` is blank, due dates anchor deterministically to `student.dateOfJoining`
     * (+ 1 month) rather than the current wall-clock date, so retries across month boundaries always
     * generate identical installment due dates, labels, and document IDs.
     */
    fun build(
        student: StudentEntity,
        creatorId: String = "ADMIN",
        baseCalendarProvider: () -> Calendar = { GregorianCalendar(2026, Calendar.JANUARY, 1) }
    ): InitialStudentFeeBundle {
        val cleanAdmissionNo = student.admissionNo.trim().take(60)
        val cleanName = student.name.trim().take(100)
        val cleanCourse = student.courseName.trim().ifBlank { "Course" }.take(120)
        val cleanPlan = student.paymentPlan.trim().ifBlank { "MONTHLY" }.take(40)
        val cleanDoj = student.dateOfJoining.trim().ifBlank { FALLBACK_ANCHOR_DATE }.take(20)
        val cleanNextDue = student.nextDueDate.trim().take(20)
        val cleanCreator = creatorId.trim().ifBlank { "ADMIN" }.take(80)
        val studentDocId = sanitizeFirestoreId(cleanAdmissionNo, "stu")

        val paidFees = student.paidFees.coerceAtLeast(0.0)
        val pendingFees = student.pendingFees.coerceAtLeast(0.0)
        val normalizedInstCount = normalizeInstallmentCount(
            paymentPlan = cleanPlan,
            installmentCount = if (student.installmentCount > 0) student.installmentCount else 1
        )

        val initialPayment = if (paidFees > 0.0) {
            FeePaymentEntity(
                receiptNo = buildInitialReceiptNo(cleanAdmissionNo),
                admissionNo = cleanAdmissionNo,
                studentName = cleanName,
                courseName = cleanCourse,
                amount = paidFees,
                paymentDate = cleanDoj,
                paymentMode = "Cash / Initial",
                paymentPlan = cleanPlan,
                installmentMonth = "Initial Admission Fee",
                nextDueDate = cleanNextDue,
                collectedBy = cleanCreator,
                remarks = "Initial fee payment at admission"
            )
        } else {
            null
        }

        val installments = if (pendingFees > 0.0) {
            if (cleanPlan.equals("ONE-TIME", ignoreCase = true)) {
                listOf(
                    FeeInstallmentEntity(
                        admissionNo = cleanAdmissionNo,
                        studentName = cleanName,
                        courseName = cleanCourse,
                        installmentNumber = 1,
                        monthName = "Full Payment Balance",
                        dueDate = cleanNextDue.ifBlank { cleanDoj },
                        installmentAmount = pendingFees,
                        amountPaid = 0.0,
                        remainingAmount = pendingFees,
                        status = "PENDING"
                    )
                )
            } else {
                val instCount = normalizedInstCount
                val sdfDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
                val sdfMonth = SimpleDateFormat("MMMM yyyy", Locale.US)

                val parsedNextDue = parseDateOrNull(sdfDate, cleanNextDue)
                val parsedDoj = parseDateOrNull(sdfDate, cleanDoj)
                val baseCal = Calendar.getInstance(Locale.US).apply {
                    when {
                        parsedNextDue != null -> time = parsedNextDue
                        parsedDoj != null -> {
                            time = parsedDoj
                            add(Calendar.MONTH, 1)
                        }
                        else -> {
                            time = baseCalendarProvider().time
                            add(Calendar.MONTH, 1)
                        }
                    }
                }

                val perInst = if (pendingFees >= instCount) {
                    (pendingFees / instCount).roundToLong().toDouble()
                } else {
                    ((pendingFees / instCount) * 100.0).roundToLong() / 100.0
                }

                buildList(instCount) {
                    var allocated = 0.0
                    for (i in 0 until instCount) {
                        val instCal = (baseCal.clone() as Calendar).apply { add(Calendar.MONTH, i) }
                        val mName = "${sdfMonth.format(instCal.time)} (Inst. ${i + 1}/$instCount)"
                        val dDate = sdfDate.format(instCal.time)
                        val rawAmt = if (i == instCount - 1) {
                            max(0.0, pendingFees - allocated)
                        } else {
                            minOf(perInst, max(0.0, pendingFees - allocated))
                        }
                        val amt = rawAmt.coerceIn(0.0, pendingFees)
                        allocated += amt
                        add(
                            FeeInstallmentEntity(
                                admissionNo = cleanAdmissionNo,
                                studentName = cleanName,
                                courseName = cleanCourse,
                                installmentNumber = i + 1,
                                monthName = mName,
                                dueDate = dDate,
                                installmentAmount = amt,
                                amountPaid = 0.0,
                                remainingAmount = amt,
                                status = "PENDING"
                            )
                        )
                    }
                }
            }
        } else {
            emptyList()
        }

        return InitialStudentFeeBundle(
            studentDocId = studentDocId,
            normalizedInstallmentCount = normalizedInstCount,
            initialPayment = initialPayment,
            installments = installments
        )
    }

    private fun parseDateOrNull(sdf: SimpleDateFormat, raw: String): java.util.Date? {
        if (raw.isBlank()) return null
        return try {
            sdf.parse(raw)
        } catch (_: Exception) {
            null
        }
    }
}
