package com.example.data.repository

import android.location.Location
import com.example.data.dao.AppDao
import com.example.data.firebase.FirestoreAcademyRepository
import com.example.data.firebase.PERMANENT_OWNER_EMAIL
import com.example.data.firebase.PERMANENT_OWNER_USERNAME
import com.example.data.firebase.isPermanentOwnerIdentifier
import com.example.data.firebase.normalizeUsername
import com.example.data.model.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.*

class EduRepository(
    private val dao: AppDao,
    private val firestoreRepo: FirestoreAcademyRepository? = null,
    private val firebaseUid: String? = null
) {

    private suspend inline fun syncCloud(block: suspend (FirestoreAcademyRepository, String) -> Unit) {
        val fs = firestoreRepo ?: return
        val uid = firebaseUid ?: return
        if (uid.isBlank()) return
        try {
            block(fs, uid)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Keep app usable offline; FirestoreAcademyRepository already logs details
        }
    }

    val allUsers: Flow<List<UserEntity>> = dao.getAllUsersFlow()
    val allAdmins: Flow<List<UserEntity>> = dao.getAllAdminsFlow()
    val hasAdminAccount: Flow<Boolean> = dao.getAdminCountFlow().map { it > 0 }
    val allEmployees: Flow<List<EmployeeEntity>> = dao.getAllEmployeesFlow()
    val allStudents: Flow<List<StudentEntity>> = dao.getAllStudentsFlow()
    val allEmployeeAttendance: Flow<List<EmployeeAttendanceEntity>> = dao.getAllEmployeeAttendanceFlow()
    val allStudentAttendance: Flow<List<StudentAttendanceEntity>> = dao.getAllStudentAttendanceFlow()
    val allPayments: Flow<List<FeePaymentEntity>> = dao.getAllPaymentsFlow()
    val allInstallments: Flow<List<FeeInstallmentEntity>> = dao.getAllInstallmentsFlow()
    val allNotifications: Flow<List<AppNotificationEntity>> = dao.getAllNotificationsFlow()
    val allHolidays: Flow<List<HolidayEntity>> = dao.getAllHolidaysFlow()
    val officeSettings: Flow<OfficeSettingsEntity?> = dao.getOfficeSettingsFlow()
    val allCategories: Flow<List<EmployeeCategoryEntity>> = dao.getAllCategoriesFlow()
    val allAuditLogs: Flow<List<AuditLogEntity>> = dao.getAllAuditLogsFlow()
    val allCourses: Flow<List<CourseEntity>> = dao.getAllCoursesFlow()
    val allBranches: Flow<List<BranchEntity>> = dao.getAllBranchesFlow()
    val allStudentInterviews: Flow<List<StudentInterviewEntity>> = dao.getAllStudentInterviewsFlow()

    fun getInterviewsForStudent(admissionNo: String): Flow<List<StudentInterviewEntity>> =
        dao.getInterviewsForStudentFlow(admissionNo)

    suspend fun hasAdminAccountOnce(): Boolean = dao.getAdminCount() > 0

    suspend fun getActiveAdmins(): List<UserEntity> = dao.getActiveAdmins()

    suspend fun getUserById(userId: String): UserEntity? = dao.getUserById(normalizeUsername(userId))

    /**
     * Caches a non-secret Administrator profile record locally (no password stored locally).
     * Actual authentication and roles are governed by Firebase Auth + Firestore academy/main/members.
     */
    suspend fun createAdditionalAdmin(
        actorAdminId: String,
        userId: String,
        name: String,
        contactNo: String,
        email: String
    ): Result<UserEntity> {
        val cleanId = normalizeUsername(userId)
        val cleanName = name.trim()
        val cleanContact = contactNo.trim()
        val cleanEmail = normalizeUsername(email)
        if (cleanId.length < 3 || cleanId.length > 80 || cleanId.any { it.isWhitespace() }) {
            return Result.failure(IllegalArgumentException("Admin User ID must be 3–80 characters without spaces."))
        }
        if (!cleanId.matches(Regex("^[a-z0-9_.-]+$"))) {
            return Result.failure(IllegalArgumentException("Admin User ID may only contain letters, numbers, '.', '_' or '-'."))
        }
        if (isPermanentOwnerIdentifier(cleanId) || isPermanentOwnerIdentifier(cleanEmail)) {
            return Result.failure(
                IllegalArgumentException("Account '$PERMANENT_OWNER_USERNAME' ($PERMANENT_OWNER_EMAIL) is reserved for Admin Main Account.")
            )
        }
        if (cleanName.isBlank() || cleanName.length > 100) {
            return Result.failure(IllegalArgumentException("Administrator full name is required (max 100 characters)."))
        }
        if (dao.getUserById(cleanId) != null) {
            return Result.failure(IllegalArgumentException("User ID '$cleanId' is already in use."))
        }
        val newAdmin = UserEntity(
            userId = cleanId,
            name = cleanName,
            role = UserRole.ADMIN,
            contactNo = cleanContact,
            email = cleanEmail,
            isActive = true
        )
        dao.insertUser(newAdmin)
        logAudit(
            actorAdminId.ifBlank { "ADMIN" },
            UserRole.ADMIN.name,
            "ADMIN_CREATED",
            "Cached administrator profile: ${newAdmin.name} (${newAdmin.userId})"
        )
        return Result.success(newAdmin)
    }

    /**
     * Removes a secondary Administrator profile from the local cache.
     */
    suspend fun removeSecondaryAdmin(
        targetAdminId: String,
        actorAdminId: String
    ): Result<Unit> {
        val cleanTarget = normalizeUsername(targetAdminId)
        if (isPermanentOwnerIdentifier(cleanTarget)) {
            return Result.failure(IllegalArgumentException("Admin Main Account cannot be deleted, deactivated, or downgraded."))
        }
        if (cleanTarget == normalizeUsername(actorAdminId)) {
            return Result.failure(IllegalArgumentException("You cannot remove your own currently signed-in Administrator account."))
        }
        val target = dao.getUserById(cleanTarget)
            ?: return Result.failure(IllegalArgumentException("Administrator account '$cleanTarget' not found."))
        if (isPermanentOwnerIdentifier(target.userId) || isPermanentOwnerIdentifier(target.email)) {
            return Result.failure(IllegalArgumentException("Admin Main Account cannot be deleted, deactivated, or downgraded."))
        }
        if (target.role != UserRole.ADMIN) {
            return Result.failure(IllegalArgumentException("Account '$cleanTarget' is not an Administrator."))
        }
        if (dao.getAdminCount() <= 1) {
            return Result.failure(IllegalStateException("At least one active Administrator account must remain."))
        }
        dao.deleteAdminUser(target.userId)
        logAudit(
            actorAdminId.ifBlank { "ADMIN" },
            UserRole.ADMIN.name,
            "ADMIN_REMOVED",
            "Removed cached administrator profile: ${target.name} (${target.userId})"
        )
        return Result.success(Unit)
    }

    suspend fun insertUser(user: UserEntity) {
        dao.insertUser(
            user.copy(
                userId = normalizeUsername(user.userId),
                email = normalizeUsername(user.email)
            )
        )
    }

    suspend fun insertEmployee(employee: EmployeeEntity, initialPass: String = "") {
        if (isPermanentOwnerIdentifier(employee.employeeId) ||
            (employee.email.isNotBlank() && isPermanentOwnerIdentifier(employee.email))
        ) {
            throw IllegalArgumentException(
                "Account '$PERMANENT_OWNER_USERNAME' ($PERMANENT_OWNER_EMAIL) is reserved exclusively for Admin Main Account."
            )
        }
        dao.insertEmployee(employee)
        // Never infer privileged roles (e.g., SUB_ADMIN) from department strings.
        // Real login roles are assigned exclusively via Firebase Auth + /academy/main/members/{uid}.
        val user = UserEntity(
            userId = normalizeUsername(employee.employeeId),
            name = employee.name,
            role = UserRole.EMPLOYEE,
            contactNo = employee.contactNo,
            email = normalizeUsername(employee.email),
            isActive = true
        )
        dao.insertUser(user)
        syncCloud { fs, uid -> fs.saveEmployee(uid, employee) }
        logAudit("ADMIN", "ADMIN", "EMPLOYEE_CREATED", "Created employee: ${employee.name} (${employee.employeeId})")
    }

    suspend fun updateEmployee(employee: EmployeeEntity) {
        dao.updateEmployee(employee)
        syncCloud { fs, uid -> fs.saveEmployee(uid, employee) }
        logAudit("ADMIN", "ADMIN", "EMPLOYEE_UPDATED", "Updated employee: ${employee.employeeId}")
    }

    suspend fun updateEmployeeAuthUidLocal(employeeId: String, authUid: String) {
        val existing = dao.getEmployeeById(employeeId) ?: return
        dao.updateEmployee(existing.copy(authUid = authUid.trim()))
    }

    suspend fun updateStudentPortalAuthLocal(
        admissionNo: String,
        portalAuthUid: String,
        portalUserId: String
    ) {
        val existing = dao.getStudentByAdmissionNo(admissionNo) ?: return
        val normalizedUserId = normalizeUsername(portalUserId).ifBlank { existing.userId }
        dao.updateStudent(
            existing.copy(
                portalAuthUid = portalAuthUid.trim(),
                userId = normalizedUserId
            )
        )
    }

    /**
     * Cloud-first employee removal for legacy/repository callers:
     * - Blocks Permanent Owner identifiers (`adminla000` / `ownerla000` / `nobix001@gmail.com`).
     * - When cloud Firestore is attached (`firestoreRepo != null`), requires verified cloud deletion
     *   BEFORE removing local Room records or logging `EMPLOYEE_REMOVED`.
     * - Unassigns linked local students (`UNASSIGNED`) and strictly preserves `employee_attendance`.
     */
    suspend fun deleteEmployee(employeeId: String, actorId: String = "ADMIN"): Result<Unit> {
        val emp = dao.getEmployeeById(employeeId)
        if (isPermanentOwnerIdentifier(employeeId) ||
            (emp != null && (isPermanentOwnerIdentifier(emp.employeeId) ||
                (emp.email.isNotBlank() && isPermanentOwnerIdentifier(emp.email))))
        ) {
            return Result.failure(
                IllegalArgumentException(
                    "Admin Main Account ($PERMANENT_OWNER_USERNAME / $PERMANENT_OWNER_EMAIL) cannot be deleted or modified."
                )
            )
        }
        val fs = firestoreRepo
        if (fs != null) {
            val uid = firebaseUid?.trim().orEmpty()
            if (uid.isEmpty()) {
                return Result.failure(
                    IllegalStateException("Not signed in to Firebase. Employee removal aborted safely.")
                )
            }
            val cloudResult = fs.deleteEmployee(uid, employeeId)
            if (cloudResult.isFailure) {
                return Result.failure(
                    cloudResult.exceptionOrNull()
                        ?: IllegalStateException("Cloud employee deletion failed. No local records were removed.")
                )
            }
        }
        dao.deleteEmployee(employeeId)
        dao.deleteNonAdminUser(normalizeUsername(employeeId))
        dao.unassignTeacherFromStudents(employeeId.trim(), emp?.authUid?.trim().orEmpty())
        logAudit(
            actorId,
            "ADMIN",
            "EMPLOYEE_REMOVED",
            "Removed staff/teacher who left institute: ${emp?.name ?: employeeId} ($employeeId); attendance preserved"
        )
        return Result.success(Unit)
    }

    /**
     * Applies local Room synchronization strictly AFTER [com.example.data.firebase.SparkEmployeeDeletionRepository]
     * has committed the atomic Firestore deletion batch (which already appended the cloud audit log).
     * Strictly preserves all local `employee_attendance` rows and selfies.
     */
    suspend fun applyVerifiedEmployeeDeletionLocal(
        employee: EmployeeEntity,
        outcome: com.example.data.firebase.EmployeeDeletionOutcome
    ) {
        dao.deleteEmployee(employee.employeeId)
        dao.deleteNonAdminUser(normalizeUsername(employee.employeeId))
        outcome.plan.revokedUsernames.forEach { username ->
            dao.deleteNonAdminUser(normalizeUsername(username))
        }
        dao.unassignTeacherFromStudents(employee.employeeId.trim(), employee.authUid.trim())
        outcome.plan.linkedAuthUids.forEach { linkedUid ->
            if (linkedUid.isNotBlank()) {
                dao.unassignTeacherFromStudents(employee.employeeId.trim(), linkedUid.trim())
            }
        }
        dao.insertAuditLog(
            AuditLogEntity(
                userId = outcome.actorId,
                role = outcome.actorRole,
                action = "EMPLOYEE_REMOVED",
                details = outcome.plan.auditDetails,
                date = outcome.auditDate,
                time = outcome.auditTime
            )
        )
    }

    suspend fun insertStudent(student: StudentEntity, initialPass: String = "", creatorId: String = "ADMIN") {
        val normalizedStudent = student.copy(userId = normalizeUsername(student.userId))
        val feeBundle = com.example.data.firebase.StudentInitialFeeSchedulePlanner.build(
            student = normalizedStudent,
            creatorId = creatorId
        )
        insertStudentLocalRecords(normalizedStudent, feeBundle)

        syncCloud { fs, uid ->
            fs.saveStudent(uid, normalizedStudent)
            feeBundle.initialPayment?.let { pay ->
                fs.saveFeePayment(uid, pay)
            }
            feeBundle.installments.forEach { inst ->
                fs.saveFeeInstallment(uid, inst)
            }
        }
        logAudit(creatorId, "STAFF", "STUDENT_ADDED", "Registered student: ${normalizedStudent.name} (${normalizedStudent.admissionNo})")
    }

    /**
     * Persists a student + exact initial fee payment and installments into local Room cache AFTER
     * `SparkInvitationRepository.createStudentRecordAndInvitation` has already atomically committed
     * `students`, `account_invitations`, `username_reservations`, `fee_payments`, and
     * `fee_installments` to Firestore. Avoids redundant or unauthorized post-registration cloud writes.
     */
    suspend fun insertStudentFromAtomicRegistration(
        student: StudentEntity,
        feeBundle: com.example.data.firebase.InitialStudentFeeBundle,
        creatorId: String = "ADMIN"
    ) {
        val normalizedStudent = student.copy(userId = normalizeUsername(student.userId))
        insertStudentLocalRecords(normalizedStudent, feeBundle)
        logAudit(creatorId, "STAFF", "STUDENT_ADDED", "Registered student: ${normalizedStudent.name} (${normalizedStudent.admissionNo})")
    }

    private suspend fun insertStudentLocalRecords(
        normalizedStudent: StudentEntity,
        feeBundle: com.example.data.firebase.InitialStudentFeeBundle
    ) {
        dao.insertStudent(normalizedStudent)
        val user = UserEntity(
            userId = normalizedStudent.userId,
            name = normalizedStudent.name,
            role = UserRole.STUDENT,
            contactNo = normalizedStudent.contactNo,
            isActive = true
        )
        dao.insertUser(user)
        feeBundle.initialPayment?.let { payment ->
            upsertFeePaymentFromCloud(payment)
        }
        feeBundle.installments.forEach { installment ->
            upsertFeeInstallmentFromCloud(installment)
        }
    }

    suspend fun updateStudent(student: StudentEntity, modifierId: String = "ADMIN") {
        val normalizedStudent = student.copy(userId = normalizeUsername(student.userId))
        dao.updateStudent(normalizedStudent)
        syncCloud { fs, uid -> fs.saveStudent(uid, normalizedStudent) }
        logAudit(modifierId, "STAFF", "STUDENT_UPDATED", "Updated student: ${normalizedStudent.admissionNo}")
    }

    suspend fun deleteStudent(admissionNo: String, actorId: String = "ADMIN") {
        val student = dao.getStudentByAdmissionNo(admissionNo)
        dao.deleteStudent(admissionNo)
        dao.deleteInstallmentsForStudent(admissionNo)
        dao.deleteInterviewsForStudent(admissionNo)
        student?.userId?.takeIf { it.isNotBlank() }?.let { portalUserId ->
            dao.deleteNonAdminUser(portalUserId)
        }
        syncCloud { fs, uid -> fs.deleteStudent(uid, admissionNo) }
        logAudit(
            actorId,
            "ADMIN",
            "STUDENT_REMOVED",
            "Removed student who left institute: ${student?.name ?: admissionNo} ($admissionNo)"
        )
    }

    suspend fun saveStudentInterview(interview: StudentInterviewEntity, actorId: String = "ADMIN") {
        val existing = dao.getStudentInterviewById(interview.interviewId)
        if (existing != null) {
            dao.updateStudentInterview(interview.copy(createdAt = existing.createdAt))
        } else {
            dao.insertStudentInterview(interview)
        }
        syncCloud { fs, uid -> fs.saveStudentInterview(uid, interview) }
        logAudit(
            actorId,
            "STAFF",
            if (existing != null) "STUDENT_INTERVIEW_UPDATED" else "STUDENT_INTERVIEW_ADDED",
            "Interview for ${interview.studentName} (${interview.admissionNo}) at ${interview.companyName} [${interview.status}]"
        )
    }

    suspend fun deleteStudentInterview(interviewId: String, actorId: String = "ADMIN") {
        val existing = dao.getStudentInterviewById(interviewId)
        dao.deleteStudentInterview(interviewId)
        syncCloud { fs, uid -> fs.deleteStudentInterview(uid, interviewId) }
        logAudit(
            actorId,
            "STAFF",
            "STUDENT_INTERVIEW_DELETED",
            "Removed interview record ${existing?.companyName ?: interviewId} for ${existing?.admissionNo ?: ""}"
        )
    }

    suspend fun recordFeePayment(payment: FeePaymentEntity, collectorId: String): Boolean {
        val student = dao.getStudentByAdmissionNo(payment.admissionNo) ?: return false
        val newPaid = student.paidFees + payment.amount
        val newPending = max(0.0, student.totalFees - newPaid)
        dao.insertPayment(payment)
        dao.updateStudentFees(student.admissionNo, newPaid, newPending)
        syncCloud { fs, uid ->
            fs.saveFeePayment(uid, payment)
            fs.saveStudent(uid, student.copy(paidFees = newPaid, pendingFees = newPending))
        }
        logAudit(collectorId, "STAFF", "FEE_PAYMENT_ADDED", "Recorded payment of ₹${payment.amount} for ${student.name}")
        return true
    }

    suspend fun recordInstallmentPayment(
        installmentId: Long,
        amount: Double,
        paymentDate: String,
        paymentMode: String,
        remarks: String,
        collectorId: String
    ): FeePaymentEntity? {
        val inst = dao.getInstallmentById(installmentId) ?: return null
        val student = dao.getStudentByAdmissionNo(inst.admissionNo) ?: return null

        val newInstPaid = inst.amountPaid + amount
        val newInstRemaining = max(0.0, inst.installmentAmount - newInstPaid)
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val todayStr = sdf.format(Date())
        val newInstStatus = when {
            newInstRemaining <= 0.0 -> "PAID"
            newInstPaid > 0.0 && inst.dueDate < todayStr -> "OVERDUE"
            newInstPaid > 0.0 -> "PARTIAL"
            inst.dueDate < todayStr -> "OVERDUE"
            else -> "PENDING"
        }

        val updatedInst = inst.copy(
            amountPaid = newInstPaid,
            remainingAmount = newInstRemaining,
            status = newInstStatus,
            paymentMode = paymentMode,
            lastPaymentDate = paymentDate,
            remarks = if (remarks.isNotBlank()) remarks else inst.remarks
        )
        dao.updateInstallment(updatedInst)

        val newStudentPaid = student.paidFees + amount
        val newStudentPending = max(0.0, student.totalFees - newStudentPaid)
        dao.updateStudentFees(student.admissionNo, newStudentPaid, newStudentPending)

        val receiptNo = "REC-${System.currentTimeMillis().toString().takeLast(6)}"
        val payment = FeePaymentEntity(
            receiptNo = receiptNo,
            admissionNo = student.admissionNo,
            studentName = student.name,
            amount = amount,
            paymentDate = paymentDate,
            paymentMode = paymentMode,
            paymentPlan = student.paymentPlan,
            installmentMonth = inst.monthName,
            courseName = student.courseName,
            nextDueDate = student.nextDueDate,
            collectedBy = collectorId,
            remarks = remarks.ifEmpty { "Installment for ${inst.monthName}" }
        )
        dao.insertPayment(payment)
        syncCloud { fs, uid ->
            fs.saveFeeInstallment(uid, updatedInst)
            fs.saveStudent(uid, student.copy(paidFees = newStudentPaid, pendingFees = newStudentPending))
            fs.saveFeePayment(uid, payment)
        }
        logAudit(collectorId, "STAFF", "INSTALLMENT_PAID", "Recorded installment ₹$amount for ${student.name} (${inst.monthName})")
        return payment
    }

    suspend fun addManualFeeRecord(
        studentName: String,
        admissionNo: String,
        course: String,
        amount: Double,
        mode: String,
        paymentType: String,
        installmentMonth: String,
        dueDate: String,
        remarks: String,
        collectorId: String
    ): FeePaymentEntity {
        var student = dao.getStudentByAdmissionNo(admissionNo)
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val todayStr = sdf.format(Date())

        if (student == null) {
            val total = if (paymentType == "ONE-TIME") amount else amount * 4
            student = StudentEntity(
                admissionNo = admissionNo,
                name = studentName,
                contactNo = "",
                address = "",
                courseName = course,
                batchName = "Active Batch",
                dateOfJoining = todayStr,
                courseDuration = "6 Months",
                totalFees = total,
                paidFees = amount,
                pendingFees = max(0.0, total - amount),
                paymentPlan = paymentType,
                assignedTeacherId = collectorId.ifBlank { "ADMIN" },
                assignedTeacherName = collectorId.ifBlank { "Administrator" },
                userId = "stu_" + admissionNo.lowercase().replace("-", "_"),
                nextDueDate = dueDate
            )
            dao.insertStudent(student)
        } else {
            val newPaid = student.paidFees + amount
            val newPending = max(0.0, student.totalFees - newPaid)
            dao.updateStudentFees(student.admissionNo, newPaid, newPending)
        }

        val receiptNo = "REC-${System.currentTimeMillis().toString().takeLast(6)}"
        val payment = FeePaymentEntity(
            receiptNo = receiptNo,
            admissionNo = admissionNo,
            studentName = studentName,
            amount = amount,
            paymentDate = todayStr,
            paymentMode = mode,
            paymentPlan = paymentType,
            installmentMonth = installmentMonth,
            courseName = course,
            nextDueDate = dueDate,
            collectedBy = collectorId,
            remarks = remarks
        )
        dao.insertPayment(payment)

        // If an installment month is provided, also create or update installment entity
        if (installmentMonth.isNotBlank()) {
            val status = if (dueDate.isNotEmpty() && dueDate < todayStr) "OVERDUE" else "PAID"
            val installment = FeeInstallmentEntity(
                admissionNo = admissionNo,
                studentName = studentName,
                courseName = course,
                monthName = installmentMonth,
                installmentNumber = 1,
                dueDate = dueDate.ifEmpty { todayStr },
                installmentAmount = amount,
                amountPaid = amount,
                remainingAmount = 0.0,
                status = status,
                paymentMode = mode,
                lastPaymentDate = todayStr,
                remarks = remarks
            )
            dao.insertInstallment(installment)
        }

        syncCloud { fs, uid ->
            dao.getStudentByAdmissionNo(admissionNo)?.let { fs.saveStudent(uid, it) }
            fs.saveFeePayment(uid, payment)
            if (installmentMonth.isNotBlank()) {
                dao.getInstallmentsForStudentFlow(admissionNo).first().forEach { fs.saveFeeInstallment(uid, it) }
            }
        }
        logAudit(collectorId, "STAFF", "MANUAL_FEE_RECORD", "Added manual fee record of ₹$amount for $studentName ($paymentType)")
        return payment
    }

    suspend fun updateFeePayment(updatedPayment: FeePaymentEntity, modifierId: String) {
        val oldPayment = dao.getPaymentById(updatedPayment.id) ?: return
        dao.updatePayment(updatedPayment)
        val diff = updatedPayment.amount - oldPayment.amount
        if (diff != 0.0) {
            val student = dao.getStudentByAdmissionNo(updatedPayment.admissionNo)
            if (student != null) {
                val newPaid = max(0.0, student.paidFees + diff)
                val newPending = max(0.0, student.totalFees - newPaid)
                dao.updateStudentFees(student.admissionNo, newPaid, newPending)
            }
        }
        syncCloud { fs, uid ->
            fs.saveFeePayment(uid, updatedPayment)
            dao.getStudentByAdmissionNo(updatedPayment.admissionNo)?.let { fs.saveStudent(uid, it) }
        }
        logAudit(modifierId, "ADMIN", "FEE_PAYMENT_EDITED", "Edited receipt ${updatedPayment.receiptNo} to ₹${updatedPayment.amount}")
    }

    suspend fun deleteFeePayment(paymentId: Long, modifierId: String) {
        val payment = dao.getPaymentById(paymentId) ?: return
        dao.deletePayment(paymentId)
        val student = dao.getStudentByAdmissionNo(payment.admissionNo)
        if (student != null) {
            val newPaid = max(0.0, student.paidFees - payment.amount)
            val newPending = max(0.0, student.totalFees - newPaid)
            dao.updateStudentFees(student.admissionNo, newPaid, newPending)
        }
        syncCloud { fs, uid ->
            fs.deleteFeePayment(uid, payment.receiptNo)
            dao.getStudentByAdmissionNo(payment.admissionNo)?.let { fs.saveStudent(uid, it) }
        }
        logAudit(modifierId, "ADMIN", "FEE_PAYMENT_DELETED", "Deleted receipt ${payment.receiptNo} of ₹${payment.amount} for ${payment.studentName}")
    }

    fun getInstallmentsForStudent(admissionNo: String): Flow<List<FeeInstallmentEntity>> =
        dao.getInstallmentsForStudentFlow(admissionNo)

    suspend fun getStudentByUserId(userId: String): StudentEntity? = dao.getStudentByUserId(normalizeUsername(userId))

    suspend fun getEmployeeById(employeeId: String): EmployeeEntity? = dao.getEmployeeById(employeeId.trim())

    suspend fun getStudentAttendanceByDate(admissionNo: String, date: String): StudentAttendanceEntity? =
        dao.getStudentAttendanceByDate(admissionNo, date)

    suspend fun saveSelfStudentAttendance(record: StudentAttendanceEntity, existingId: Long?) {
        if (existingId != null) {
            dao.updateStudentAttendance(record.copy(id = existingId))
        } else {
            dao.insertStudentAttendance(record)
        }
        syncCloud { fs, uid -> fs.saveStudentAttendance(uid, record) }
    }

    suspend fun saveSelfEmployeeAttendance(record: EmployeeAttendanceEntity, existingId: Long?) {
        if (existingId != null) {
            dao.updateEmployeeAttendance(record.copy(id = existingId))
        } else {
            dao.insertEmployeeAttendance(record)
        }
        syncCloud { fs, uid -> fs.saveEmployeeAttendance(uid, record) }
    }

    suspend fun upsertBranchFromCloud(branch: BranchEntity) = dao.insertBranch(branch)
    suspend fun upsertCourseFromCloud(course: CourseEntity) = dao.insertCourse(course)
    suspend fun upsertEmployeeFromCloud(employee: EmployeeEntity) {
        val existingLocal = dao.getEmployeeById(employee.employeeId)
        val mergedEmployee = if (existingLocal != null) {
            employee.copy(
                authUid = employee.authUid.ifBlank { existingLocal.authUid }
            )
        } else {
            employee
        }
        dao.insertEmployee(mergedEmployee)
        val normalizedEmpId = normalizeUsername(mergedEmployee.employeeId)
        if (dao.getUserById(normalizedEmpId) == null) {
            dao.insertUser(
                UserEntity(
                    userId = normalizedEmpId,
                    name = mergedEmployee.name,
                    role = UserRole.EMPLOYEE,
                    contactNo = mergedEmployee.contactNo,
                    email = normalizeUsername(mergedEmployee.email),
                    isActive = mergedEmployee.authUid.isNotBlank()
                )
            )
        }
    }

    suspend fun upsertStudentFromCloud(student: StudentEntity) {
        val existingLocal = dao.getStudentByAdmissionNo(student.admissionNo)
        val normalizedUserId = normalizeUsername(student.userId)
        val mergedStudent = if (existingLocal != null) {
            student.copy(
                userId = normalizedUserId,
                aadhaarCardUri = student.aadhaarCardUri.ifBlank { existingLocal.aadhaarCardUri },
                studentPhotoUri = student.studentPhotoUri.ifBlank { existingLocal.studentPhotoUri },
                portalAuthUid = student.portalAuthUid.ifBlank { existingLocal.portalAuthUid },
                assignedTeacherUid = student.assignedTeacherUid.ifBlank { existingLocal.assignedTeacherUid }
            )
        } else {
            student.copy(userId = normalizedUserId)
        }
        dao.insertStudent(mergedStudent)
        if (mergedStudent.userId.isNotBlank() && dao.getUserById(mergedStudent.userId) == null) {
            dao.insertUser(
                UserEntity(
                    userId = mergedStudent.userId,
                    name = mergedStudent.name,
                    role = UserRole.STUDENT,
                    contactNo = mergedStudent.contactNo,
                    isActive = mergedStudent.portalAuthUid.isNotBlank()
                )
            )
        }
    }

    suspend fun syncBranchesFromCloud(cloudBranches: List<BranchEntity>, pruneDeleted: Boolean) {
        cloudBranches.forEach { dao.insertBranch(it) }
        if (pruneDeleted) {
            val cloudNames = cloudBranches.map { it.branchName }.toSet()
            dao.getAllBranchesFlow().first().forEach { local ->
                if (local.branchName !in cloudNames) {
                    dao.deleteBranch(local.branchName)
                }
            }
        }
    }

    suspend fun syncCoursesFromCloud(cloudCourses: List<CourseEntity>, pruneDeleted: Boolean) {
        cloudCourses.forEach { dao.insertCourse(it) }
        if (pruneDeleted) {
            val cloudNames = cloudCourses.map { it.courseName }.toSet()
            dao.getAllCoursesFlow().first().forEach { local ->
                if (local.courseName !in cloudNames) {
                    dao.deleteCourse(local.courseName)
                }
            }
        }
    }

    suspend fun syncEmployeesFromCloud(cloudEmployees: List<EmployeeEntity>, pruneDeleted: Boolean) {
        cloudEmployees.forEach { upsertEmployeeFromCloud(it) }
        if (pruneDeleted) {
            val cloudIds = cloudEmployees.map { it.employeeId }.toSet()
            dao.getAllEmployeesFlow().first().forEach { local ->
                if (local.employeeId !in cloudIds) {
                    dao.deleteEmployee(local.employeeId)
                    dao.deleteNonAdminUser(local.employeeId)
                }
            }
        }
    }

    suspend fun syncStudentsFromCloud(cloudStudents: List<StudentEntity>, pruneDeleted: Boolean) {
        cloudStudents.forEach { upsertStudentFromCloud(it) }
        if (pruneDeleted) {
            val cloudAdmissions = cloudStudents.map { it.admissionNo }.toSet()
            dao.getAllStudentsFlow().first().forEach { local ->
                if (local.admissionNo !in cloudAdmissions) {
                    dao.deleteStudent(local.admissionNo)
                    dao.deleteInstallmentsForStudent(local.admissionNo)
                    dao.deleteInterviewsForStudent(local.admissionNo)
                    if (local.userId.isNotBlank()) {
                        dao.deleteNonAdminUser(local.userId)
                    }
                }
            }
        }
    }

    suspend fun syncStudentInterviewsFromCloud(
        cloudInterviews: List<StudentInterviewEntity>,
        pruneDeleted: Boolean
    ) {
        cloudInterviews.forEach { dao.insertStudentInterview(it) }
        if (pruneDeleted) {
            val cloudIds = cloudInterviews.map { it.interviewId }.toSet()
            dao.getAllStudentInterviewsFlow().first().forEach { local ->
                if (local.interviewId !in cloudIds) {
                    dao.deleteStudentInterview(local.interviewId)
                }
            }
        }
    }

    suspend fun syncHolidaysFromCloud(cloudHolidays: List<HolidayEntity>, pruneDeleted: Boolean) {
        cloudHolidays.forEach { upsertHolidayFromCloud(it) }
        if (pruneDeleted) {
            val cloudKeys = cloudHolidays.map { "${it.date}|${it.holidayName}" }.toSet()
            dao.getAllHolidaysFlow().first().forEach { local ->
                if ("${local.date}|${local.holidayName}" !in cloudKeys) {
                    dao.deleteHoliday(local.id)
                }
            }
        }
    }

    suspend fun upsertOfficeSettingsFromCloud(settings: OfficeSettingsEntity) = dao.insertOrUpdateOfficeSettings(settings)

    suspend fun upsertEmployeeAttendanceFromCloud(record: EmployeeAttendanceEntity) {
        val existing = dao.getTodayEmployeeAttendance(record.employeeId, record.date)
        if (existing != null) {
            dao.updateEmployeeAttendance(
                record.copy(
                    id = existing.id,
                    selfieUri = record.selfieUri.ifBlank { existing.selfieUri }
                )
            )
        } else {
            dao.insertEmployeeAttendance(record)
        }
    }

    suspend fun upsertStudentAttendanceFromCloud(record: StudentAttendanceEntity) {
        val existing = dao.getStudentAttendanceByDate(record.admissionNo, record.date)
        if (existing != null) {
            dao.updateStudentAttendance(
                record.copy(
                    id = existing.id,
                    selfieUri = record.selfieUri.ifBlank { existing.selfieUri }
                )
            )
        } else {
            dao.insertStudentAttendance(record)
        }
    }

    suspend fun upsertFeePaymentFromCloud(payment: FeePaymentEntity) {
        val existing = dao.getPaymentByReceiptNo(payment.receiptNo)
        if (existing != null) {
            dao.updatePayment(payment.copy(id = existing.id))
        } else {
            dao.insertPayment(payment)
        }
    }

    suspend fun upsertFeeInstallmentFromCloud(installment: FeeInstallmentEntity) {
        val existing = dao.getInstallmentByNaturalKey(
            installment.admissionNo,
            installment.installmentNumber,
            installment.monthName
        )
        if (existing != null) {
            dao.updateInstallment(installment.copy(id = existing.id))
        } else {
            dao.insertInstallment(installment)
        }
    }

    suspend fun upsertHolidayFromCloud(holiday: HolidayEntity) {
        val existing = dao.getHolidayByNaturalKey(holiday.date, holiday.holidayName)
        if (existing == null) {
            dao.insertHoliday(holiday)
        }
    }

    suspend fun upsertNotificationFromCloud(notification: AppNotificationEntity) {
        val existing = dao.getNotificationByNaturalKey(notification.title, notification.date, notification.time)
        if (existing == null) {
            dao.insertNotification(notification)
        }
    }

    suspend fun syncInitialWorkspaceToCloud() {
        syncCloud { fs, uid ->
            if (fs.observeBranches(uid).first().isEmpty()) {
                dao.getAllBranchesFlow().first().forEach { fs.saveBranch(uid, it) }
            }
            if (fs.observeCourses(uid).first().isEmpty()) {
                dao.getAllCoursesFlow().first().forEach { fs.saveCourse(uid, it) }
            }
            if (fs.observeEmployees(uid).first().isEmpty()) {
                dao.getAllEmployeesFlow().first().forEach { fs.saveEmployee(uid, it) }
            }
            if (fs.observeStudents(uid).first().isEmpty()) {
                dao.getAllStudentsFlow().first().forEach { fs.saveStudent(uid, it) }
            }
            if (fs.observeOfficeSettings(uid).first() == null) {
                dao.getOfficeSettingsOnce()?.let { fs.saveOfficeSettings(uid, it) }
            }
            if (fs.observeHolidays(uid).first().isEmpty()) {
                dao.getAllHolidaysFlow().first().forEach { fs.saveHoliday(uid, it) }
            }
            if (fs.observeNotifications(uid).first().isEmpty()) {
                dao.getAllNotificationsFlow().first().forEach { fs.saveNotification(uid, it) }
            }
            if (fs.observeFeePayments(uid).first().isEmpty()) {
                dao.getAllPaymentsFlow().first().forEach { fs.saveFeePayment(uid, it) }
            }
            if (fs.observeFeeInstallments(uid).first().isEmpty()) {
                dao.getAllInstallmentsFlow().first().forEach { fs.saveFeeInstallment(uid, it) }
            }
            if (fs.observeEmployeeAttendance(uid).first().isEmpty()) {
                dao.getAllEmployeeAttendanceFlow().first().take(50).forEach { fs.saveEmployeeAttendance(uid, it) }
            }
            if (fs.observeStudentAttendance(uid).first().isEmpty()) {
                dao.getAllStudentAttendanceFlow().first().take(50).forEach { fs.saveStudentAttendance(uid, it) }
            }
            if (fs.observeStudentInterviews(uid).first().isEmpty()) {
                dao.getAllStudentInterviewsFlow().first().forEach { fs.saveStudentInterview(uid, it) }
            }
        }
    }

    suspend fun forceSyncAllToCloud(): Result<Unit> {
        val fs = firestoreRepo ?: return Result.failure(IllegalStateException("Cloud sync is not configured."))
        val uid = firebaseUid?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("Not signed in."))
        return try {
            var firstFailure: Throwable? = null
            fun record(res: Result<*>) {
                if (firstFailure == null && res.isFailure) {
                    firstFailure = res.exceptionOrNull()
                }
            }
            dao.getAllBranchesFlow().first().forEach { record(fs.saveBranch(uid, it)) }
            dao.getAllCoursesFlow().first().forEach { record(fs.saveCourse(uid, it)) }
            dao.getAllEmployeesFlow().first().forEach { record(fs.saveEmployee(uid, it)) }
            dao.getAllStudentsFlow().first().forEach { record(fs.saveStudent(uid, it)) }
            dao.getOfficeSettingsOnce()?.let { record(fs.saveOfficeSettings(uid, it)) }
            dao.getAllHolidaysFlow().first().forEach { record(fs.saveHoliday(uid, it)) }
            dao.getAllNotificationsFlow().first().forEach { record(fs.saveNotification(uid, it)) }
            dao.getAllPaymentsFlow().first().forEach { record(fs.saveFeePayment(uid, it)) }
            dao.getAllInstallmentsFlow().first().forEach { record(fs.saveFeeInstallment(uid, it)) }
            dao.getAllEmployeeAttendanceFlow().first().take(50).forEach { record(fs.saveEmployeeAttendance(uid, it)) }
            dao.getAllStudentAttendanceFlow().first().take(50).forEach { record(fs.saveStudentAttendance(uid, it)) }
            dao.getAllStudentInterviewsFlow().first().forEach { record(fs.saveStudentInterview(uid, it)) }
            val failure = firstFailure
            if (failure != null) {
                Result.failure(failure)
            } else {
                Result.success(Unit)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun markStudentAttendance(attendance: StudentAttendanceEntity, teacherId: String) {
        val existing = dao.getStudentAttendanceByDate(attendance.admissionNo, attendance.date)
        if (existing != null) {
            dao.updateStudentAttendance(attendance.copy(id = existing.id))
        } else {
            dao.insertStudentAttendance(attendance)
        }
        syncCloud { fs, uid -> fs.saveStudentAttendance(uid, attendance) }
        logAudit(teacherId, "TEACHER", "STUDENT_ATTENDANCE_MARKED", "Marked ${attendance.status} for ${attendance.admissionNo}")
    }

    suspend fun markBatchStudentAttendance(
        records: List<StudentAttendanceEntity>,
        actorId: String,
        actorRole: String,
        batchLabel: String
    ) {
        if (records.isEmpty()) return
        records.forEach { attendance ->
            val existing = dao.getStudentAttendanceByDate(attendance.admissionNo, attendance.date)
            if (existing != null) {
                dao.updateStudentAttendance(attendance.copy(id = existing.id))
            } else {
                dao.insertStudentAttendance(attendance)
            }
        }
        syncCloud { fs, uid ->
            records.forEach { fs.saveStudentAttendance(uid, it) }
        }
        logAudit(
            actorId,
            actorRole,
            "BATCH_ATTENDANCE_MARKED",
            "Marked attendance for ${records.size} students in $batchLabel on ${records.first().date}"
        )
    }

    suspend fun clockOutEmployee(
        employeeId: String,
        date: String,
        checkOutTimeStr: String,
        actorRole: String = "EMPLOYEE"
    ): EmployeeAttendanceEntity? {
        val record = dao.getTodayEmployeeAttendance(employeeId, date) ?: return null
        val settings = getOfficeSettings()
        val reqMins = max(60, (settings.standardDailyHours * 60).toInt())
        val workedMins = computeDurationMinutes(record.time, checkOutTimeStr)
        val updated = record.copy(
            checkOutTime = checkOutTimeStr,
            workedMinutes = workedMins,
            requiredMinutes = reqMins,
            overtimeMinutes = 0
        )
        dao.updateEmployeeAttendance(updated)
        syncCloud { fs, uid -> fs.saveEmployeeAttendance(uid, updated) }
        logAudit(employeeId, actorRole, "ATTENDANCE_CLOCK_OUT", "Clocked out at $checkOutTimeStr (${workedMins}m worked)")
        return updated
    }

    suspend fun clockOutStudent(admissionNo: String, date: String, checkOutTimeStr: String): StudentAttendanceEntity? {
        val record = dao.getStudentAttendanceByDate(admissionNo, date) ?: return null
        val settings = getOfficeSettings()
        val reqMins = max(30, (settings.standardStudentDailyHours * 60).toInt())
        val startTime = record.checkInTime.ifBlank { checkOutTimeStr }
        val workedMins = computeDurationMinutes(startTime, checkOutTimeStr)
        val updated = record.copy(
            checkInTime = startTime,
            checkOutTime = checkOutTimeStr,
            workedMinutes = workedMins,
            requiredMinutes = reqMins,
            overtimeMinutes = 0
        )
        dao.updateStudentAttendance(updated)
        syncCloud { fs, uid -> fs.saveStudentAttendance(uid, updated) }
        logAudit(admissionNo, "STUDENT", "STUDENT_CLOCK_OUT", "Checked out at $checkOutTimeStr (${workedMins}m attended)")
        return updated
    }

    suspend fun saveAdminEmployeeAttendance(
        employee: EmployeeEntity,
        date: String,
        status: String,
        checkInTime: String,
        checkOutTime: String,
        notes: String,
        adminId: String = "ADMIN"
    ): EmployeeAttendanceEntity {
        val settings = getOfficeSettings()
        val reqMins = max(60, (settings.standardDailyHours * 60).toInt())
        val normalizedIn = normalizeTime(checkInTime)
        val normalizedOut = if (checkOutTime.isBlank() || status == "LEAVE" || status == "ABSENT") "" else normalizeTime(checkOutTime)
        val workedMins = if (status == "LEAVE" || status == "ABSENT") {
            0
        } else if (normalizedOut.isNotBlank()) {
            computeDurationMinutes(normalizedIn, normalizedOut)
        } else {
            0
        }
        val existing = dao.getTodayEmployeeAttendance(employee.employeeId, date)
        val record = if (existing != null) {
            existing.copy(
                time = if (status == "LEAVE" || status == "ABSENT") "00:00:00" else normalizedIn,
                status = status,
                checkOutTime = normalizedOut,
                workedMinutes = workedMins,
                requiredMinutes = reqMins,
                overtimeMinutes = 0,
                notes = notes.trim()
            )
        } else {
            EmployeeAttendanceEntity(
                employeeId = employee.employeeId,
                employeeName = employee.name,
                department = employee.department,
                date = date,
                time = if (status == "LEAVE" || status == "ABSENT") "00:00:00" else normalizedIn,
                status = status,
                latitude = settings.latitude,
                longitude = settings.longitude,
                distanceMeters = 2.0,
                selfieUri = if (status == "LEAVE" || status == "ABSENT") "" else "admin_verified.jpg",
                isMockLocation = false,
                deviceModel = "Admin Console",
                checkOutTime = normalizedOut,
                workedMinutes = workedMins,
                requiredMinutes = reqMins,
                overtimeMinutes = 0,
                notes = notes.trim()
            )
        }
        if (existing != null) {
            dao.updateEmployeeAttendance(record)
        } else {
            dao.insertEmployeeAttendance(record)
        }
        syncCloud { fs, uid -> fs.saveEmployeeAttendance(uid, record) }
        logAudit(adminId, "ADMIN", "EMPLOYEE_ATTENDANCE_SAVED", "Saved $status for ${employee.name} on $date (${workedMins}m)")
        return record
    }

    suspend fun saveAdminStudentAttendance(
        student: StudentEntity,
        date: String,
        status: String,
        checkInTime: String,
        checkOutTime: String,
        notes: String,
        adminId: String = "ADMIN"
    ): StudentAttendanceEntity {
        val settings = getOfficeSettings()
        val reqMins = max(30, (settings.standardStudentDailyHours * 60).toInt())
        val normalizedIn = normalizeTime(checkInTime)
        val normalizedOut = if (checkOutTime.isBlank() || status == "LEAVE" || status == "ABSENT") "" else normalizeTime(checkOutTime)
        val workedMins = if (status == "LEAVE" || status == "ABSENT") {
            0
        } else if (normalizedOut.isNotBlank()) {
            computeDurationMinutes(normalizedIn, normalizedOut)
        } else {
            0
        }
        val existing = dao.getStudentAttendanceByDate(student.admissionNo, date)
        val record = if (existing != null) {
            existing.copy(
                status = status,
                markedByUserId = adminId,
                checkInTime = if (status == "LEAVE" || status == "ABSENT") "" else normalizedIn,
                checkOutTime = normalizedOut,
                workedMinutes = workedMins,
                requiredMinutes = reqMins,
                overtimeMinutes = 0,
                notes = notes.trim()
            )
        } else {
            StudentAttendanceEntity(
                admissionNo = student.admissionNo,
                studentName = student.name,
                courseName = student.courseName,
                batchName = student.batchName,
                date = date,
                status = status,
                markedByUserId = adminId,
                checkInTime = if (status == "LEAVE" || status == "ABSENT") "" else normalizedIn,
                checkOutTime = normalizedOut,
                workedMinutes = workedMins,
                requiredMinutes = reqMins,
                overtimeMinutes = 0,
                notes = notes.trim()
            )
        }
        if (existing != null) {
            dao.updateStudentAttendance(record)
        } else {
            dao.insertStudentAttendance(record)
        }
        syncCloud { fs, uid -> fs.saveStudentAttendance(uid, record) }
        logAudit(adminId, "ADMIN", "STUDENT_ATTENDANCE_SAVED", "Saved $status for ${student.name} on $date (${workedMins}m)")
        return record
    }

    private fun normalizeTime(raw: String): String {
        val trimmed = raw.trim()
        return when {
            trimmed.matches(Regex("^\\d{2}:\\d{2}:\\d{2}$")) -> trimmed
            trimmed.matches(Regex("^\\d{2}:\\d{2}$")) -> "$trimmed:00"
            trimmed.matches(Regex("^\\d:\\d{2}$")) -> "0$trimmed:00"
            trimmed.matches(Regex("^\\d:\\d{2}:\\d{2}$")) -> "0$trimmed"
            else -> "09:00:00"
        }
    }

    fun computeDurationMinutes(startTime: String, endTime: String): Int {
        if (startTime.isBlank() || endTime.isBlank()) return 0
        return try {
            val sParts = startTime.split(":").mapNotNull { it.toIntOrNull() }
            val eParts = endTime.split(":").mapNotNull { it.toIntOrNull() }
            if (sParts.size < 2 || eParts.size < 2) return 0
            val startMins = sParts[0] * 60 + sParts[1]
            val endMins = eParts[0] * 60 + eParts[1]
            max(0, endMins - startMins)
        } catch (e: Exception) {
            0
        }
    }

    fun getEmployeeAttendanceHistory(employeeId: String): Flow<List<EmployeeAttendanceEntity>> =
        dao.getEmployeeAttendanceHistoryFlow(employeeId)

    fun getStudentAttendanceHistory(admissionNo: String): Flow<List<StudentAttendanceEntity>> =
        dao.getStudentAttendanceHistoryFlow(admissionNo)

    fun getStudentPayments(admissionNo: String): Flow<List<FeePaymentEntity>> =
        dao.getPaymentsForStudentFlow(admissionNo)

    fun getStudentsByTeacher(teacherId: String): Flow<List<StudentEntity>> =
        dao.getStudentsByTeacherFlow(teacherId)

    suspend fun getTodayEmployeeAttendance(employeeId: String, date: String): EmployeeAttendanceEntity? =
        dao.getTodayEmployeeAttendance(employeeId, date)

    suspend fun getOfficeSettings(): OfficeSettingsEntity {
        return dao.getOfficeSettingsOnce() ?: OfficeSettingsEntity().also {
            dao.insertOrUpdateOfficeSettings(it)
        }
    }

    suspend fun updateOfficeSettings(settings: OfficeSettingsEntity) {
        dao.insertOrUpdateOfficeSettings(settings)
        syncCloud { fs, uid -> fs.saveOfficeSettings(uid, settings) }
        logAudit("ADMIN", "ADMIN", "SETTINGS_UPDATED", "Updated office GPS location/radius")
    }

    suspend fun insertHoliday(holiday: HolidayEntity) {
        dao.insertHoliday(holiday)
        syncCloud { fs, uid -> fs.saveHoliday(uid, holiday) }
        logAudit("ADMIN", "ADMIN", "HOLIDAY_ADDED", "Added holiday: ${holiday.holidayName}")
    }

    suspend fun deleteHoliday(holidayId: Long) {
        val target = dao.getAllHolidaysFlow().first().firstOrNull { it.id == holidayId }
        dao.deleteHoliday(holidayId)
        if (target != null) {
            syncCloud { fs, uid -> fs.deleteHoliday(uid, target) }
        }
        logAudit("ADMIN", "ADMIN", "HOLIDAY_DELETED", "Deleted holiday ID: $holidayId")
    }

    suspend fun sendNotification(notification: AppNotificationEntity) {
        dao.insertNotification(notification)
        syncCloud { fs, uid -> fs.saveNotification(uid, notification) }
        logAudit(notification.sentBy, "ADMIN", "NOTIFICATION_SENT", "Notification: ${notification.title} to ${notification.targetType}")
    }

    suspend fun updateEmployeeCategory(category: EmployeeCategoryEntity) {
        dao.insertCategory(category)
        logAudit("ADMIN", "ADMIN", "CATEGORY_PERMISSION_UPDATED", "Updated permissions for ${category.categoryName}")
    }

    suspend fun logAudit(userId: String, role: String, action: String, details: String) {
        val sdfDate = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val sdfTime = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val now = Date()
        val dateStr = sdfDate.format(now)
        val timeStr = sdfTime.format(now)
        val log = AuditLogEntity(
            userId = userId,
            role = role,
            action = action,
            details = details,
            date = dateStr,
            time = timeStr
        )
        dao.insertAuditLog(log)
        syncCloud { fs, uid ->
            fs.logAudit(
                userId = uid,
                actorId = userId,
                role = role,
                action = action,
                details = details,
                date = dateStr,
                time = timeStr,
                deviceInfo = log.deviceInfo
            )
        }
    }

    // Distance calculation using standard Haversine formula
    fun calculateDistanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val results = FloatArray(1)
        Location.distanceBetween(lat1, lon1, lat2, lon2, results)
        return results[0].toDouble()
    }

    // Check if a date is Sunday (Weekly Off) or a configured Holiday
    fun getHolidayReasonForDate(
        date: Date = Date(),
        settings: OfficeSettingsEntity = OfficeSettingsEntity(),
        holidays: List<HolidayEntity> = emptyList()
    ): String? {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val dateStr = sdf.format(date)
        val holiday = holidays.firstOrNull { it.date == dateStr }
        if (holiday != null) {
            return "Holiday: ${holiday.holidayName} (${holiday.date})"
        }
        val cal = Calendar.getInstance().apply { time = date }
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        if (dow == Calendar.SUNDAY) {
            return "Sunday Weekly Off"
        }
        if (settings.weeklyOff == "SAT_SUN" && dow == Calendar.SATURDAY) {
            return "Saturday Weekly Off"
        }
        return null
    }

    // Working Days Calculation strictly from employee's DOJ
    // Excludes Sundays (or Saturday+Sunday if configured) and Holidays!
    fun calculateWorkingDays(
        dojString: String,
        targetMonthDate: Date = Date(),
        weeklyOff: String = "SUNDAY",
        holidays: List<HolidayEntity> = emptyList()
    ): Int {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val doj = try {
            sdf.parse(dojString) ?: targetMonthDate
        } catch (e: Exception) {
            targetMonthDate
        }

        val cal = Calendar.getInstance()
        cal.time = targetMonthDate
        val targetMonth = cal.get(Calendar.MONTH)
        val targetYear = cal.get(Calendar.YEAR)

        // Find start date for the month
        val startCal = Calendar.getInstance()
        startCal.set(targetYear, targetMonth, 1, 0, 0, 0)
        startCal.set(Calendar.MILLISECOND, 0)

        val dojCal = Calendar.getInstance()
        dojCal.time = doj
        dojCal.set(Calendar.HOUR_OF_DAY, 0)
        dojCal.set(Calendar.MINUTE, 0)
        dojCal.set(Calendar.SECOND, 0)
        dojCal.set(Calendar.MILLISECOND, 0)

        // If DOJ is in the same month/year, start from DOJ day!
        // If DOJ is after this month, working days is 0.
        if (dojCal.after(cal) && (dojCal.get(Calendar.MONTH) != targetMonth || dojCal.get(Calendar.YEAR) != targetYear)) {
            return 0
        }

        val actualStartCal = if (dojCal.after(startCal)) dojCal else startCal

        // End date is min(current date, end of target month)
        val endCal = Calendar.getInstance()
        endCal.set(targetYear, targetMonth, cal.getActualMaximum(Calendar.DAY_OF_MONTH), 23, 59, 59)
        val today = Calendar.getInstance()
        val effectiveEndCal = if (targetYear == today.get(Calendar.YEAR) && targetMonth == today.get(Calendar.MONTH)) {
            today
        } else {
            endCal
        }

        val holidayDateSet = holidays.map { it.date }.toSet()

        var workingDays = 0
        val cursor = actualStartCal.clone() as Calendar

        while (!cursor.after(effectiveEndCal)) {
            val dayOfWeek = cursor.get(Calendar.DAY_OF_WEEK)
            val isSunday = dayOfWeek == Calendar.SUNDAY
            val isSaturday = dayOfWeek == Calendar.SATURDAY
            val isWeekendOff = if (weeklyOff == "SAT_SUN") (isSunday || isSaturday) else isSunday

            val dateStr = sdf.format(cursor.time)
            val isHoliday = holidayDateSet.contains(dateStr)

            if (!isWeekendOff && !isHoliday) {
                workingDays++
            }
            cursor.add(Calendar.DAY_OF_MONTH, 1)
        }

        return max(1, workingDays)
    }

    fun calculateWorkingDaysInRange(
        dojString: String,
        startDateString: String,
        endDateString: String,
        weeklyOff: String = "SUNDAY",
        holidays: List<HolidayEntity> = emptyList()
    ): Int {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val doj = try { sdf.parse(dojString) } catch (_: Exception) { null }
        val start = try { sdf.parse(startDateString) } catch (_: Exception) { null } ?: return 0
        val end = try { sdf.parse(endDateString) } catch (_: Exception) { null } ?: return 0

        val startCal = Calendar.getInstance().apply {
            time = start
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val dojCal = if (doj != null) Calendar.getInstance().apply {
            time = doj
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        } else null

        val actualStart = if (dojCal != null && dojCal.after(startCal)) dojCal else startCal
        val endCal = Calendar.getInstance().apply {
            time = end
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
        }
        if (actualStart.after(endCal)) return 0

        val holidayDateSet = holidays.map { it.date }.toSet()
        var workingDays = 0
        val cursor = actualStart.clone() as Calendar
        while (!cursor.after(endCal)) {
            val dayOfWeek = cursor.get(Calendar.DAY_OF_WEEK)
            val isSunday = dayOfWeek == Calendar.SUNDAY
            val isSaturday = dayOfWeek == Calendar.SATURDAY
            val isWeekendOff = if (weeklyOff == "SAT_SUN") (isSunday || isSaturday) else isSunday
            val dateStr = sdf.format(cursor.time)
            if (!isWeekendOff && !holidayDateSet.contains(dateStr)) {
                workingDays++
            }
            cursor.add(Calendar.DAY_OF_MONTH, 1)
        }
        return max(1, workingDays)
    }

    fun buildEmployeeWorkReport(
        employee: EmployeeEntity,
        monthFilter: String,
        allAttendance: List<EmployeeAttendanceEntity>,
        settings: OfficeSettingsEntity,
        holidays: List<HolidayEntity>
    ): EmployeeWorkReport {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val monthSdf = SimpleDateFormat("yyyy-MM", Locale.getDefault())
        val todayStr = sdf.format(Date())
        val stdDailyMins = max(60, (settings.standardDailyHours * 60).toInt())

        val empAllRecords = allAttendance.filter { it.employeeId == employee.employeeId }
        val filteredRecords = if (monthFilter == "ALL" || monthFilter.isBlank()) {
            empAllRecords
        } else {
            empAllRecords.filter { it.date.startsWith(monthFilter) }
        }.sortedByDescending { it.date }

        val distinctByDate = filteredRecords.groupBy { it.date }.mapValues { it.value.first() }.values.toList()

        val workingDays = if (monthFilter == "ALL" || monthFilter.isBlank()) {
            val earliestRecordDate = empAllRecords.minByOrNull { it.date }?.date
            if (earliestRecordDate != null) {
                val monthStart = earliestRecordDate.take(7) + "-01"
                calculateWorkingDaysInRange(employee.dateOfJoining, monthStart, todayStr, settings.weeklyOff, holidays)
            } else {
                calculateWorkingDays(employee.dateOfJoining, Date(), settings.weeklyOff, holidays)
            }
        } else {
            val monthDate = try { monthSdf.parse(monthFilter) ?: Date() } catch (_: Exception) { Date() }
            calculateWorkingDays(employee.dateOfJoining, monthDate, settings.weeklyOff, holidays)
        }

        val presentDays = distinctByDate.count { it.status == "PRESENT" }
        val halfDays = distinctByDate.count { it.status == "HALF_DAY" }
        val daysAttended = distinctByDate.count { it.status == "PRESENT" || it.status == "HALF_DAY" }
        val leaveDays = distinctByDate.count { it.status == "LEAVE" }
        val explicitAbsent = distinctByDate.count { it.status == "ABSENT" }
        val unrecordedWorkingDays = max(0, workingDays - (presentDays + halfDays + leaveDays + explicitAbsent))
        val absentDays = explicitAbsent + unrecordedWorkingDays

        val fullHoursCompletedDays = distinctByDate.count { rec ->
            val req = if (rec.requiredMinutes > 0) rec.requiredMinutes else stdDailyMins
            (rec.status == "PRESENT" || rec.status == "HALF_DAY") && rec.workedMinutes >= req
        }
        val shortHoursDays = distinctByDate.count { rec ->
            val req = if (rec.requiredMinutes > 0) rec.requiredMinutes else stdDailyMins
            (rec.status == "PRESENT" || rec.status == "HALF_DAY") && rec.checkOutTime.isNotBlank() && rec.workedMinutes < req
        }
        val totalWorkedMinutes = distinctByDate.sumOf { it.workedMinutes }

        val effectivePresentScore = presentDays + (halfDays * 0.5)
        val percentage = if (workingDays > 0) {
            min(100.0, (effectivePresentScore / workingDays) * 100.0)
        } else 0.0

        return EmployeeWorkReport(
            employee = employee,
            monthFilter = monthFilter,
            totalWorkingDays = workingDays,
            daysAttended = daysAttended,
            presentDays = presentDays,
            halfDays = halfDays,
            leaveDays = leaveDays,
            absentDays = absentDays,
            fullHoursCompletedDays = fullHoursCompletedDays,
            shortHoursDays = shortHoursDays,
            totalWorkedMinutes = totalWorkedMinutes,
            standardDailyMinutes = stdDailyMins,
            attendancePercentage = percentage,
            records = filteredRecords
        )
    }

    fun buildStudentWorkReport(
        student: StudentEntity,
        monthFilter: String,
        allStudentAttendance: List<StudentAttendanceEntity>,
        allPayments: List<FeePaymentEntity>,
        allInstallments: List<FeeInstallmentEntity>,
        settings: OfficeSettingsEntity,
        holidays: List<HolidayEntity>
    ): StudentWorkReport {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val monthSdf = SimpleDateFormat("yyyy-MM", Locale.getDefault())
        val todayStr = sdf.format(Date())
        val stdDailyMins = max(30, (settings.standardStudentDailyHours * 60).toInt())

        val stuAllRecords = allStudentAttendance.filter { it.admissionNo == student.admissionNo }
        val filteredRecords = if (monthFilter == "ALL" || monthFilter.isBlank()) {
            stuAllRecords
        } else {
            stuAllRecords.filter { it.date.startsWith(monthFilter) }
        }.sortedByDescending { it.date }

        val distinctByDate = filteredRecords.groupBy { it.date }.mapValues { it.value.first() }.values.toList()

        val classDays = if (monthFilter == "ALL" || monthFilter.isBlank()) {
            val earliestRecordDate = stuAllRecords.minByOrNull { it.date }?.date
            if (earliestRecordDate != null) {
                val monthStart = earliestRecordDate.take(7) + "-01"
                calculateWorkingDaysInRange(student.dateOfJoining, monthStart, todayStr, settings.weeklyOff, holidays)
            } else {
                calculateWorkingDays(student.dateOfJoining, Date(), settings.weeklyOff, holidays)
            }
        } else {
            val monthDate = try { monthSdf.parse(monthFilter) ?: Date() } catch (_: Exception) { Date() }
            calculateWorkingDays(student.dateOfJoining, monthDate, settings.weeklyOff, holidays)
        }

        val presentDays = distinctByDate.count { it.status == "PRESENT" }
        val halfDays = distinctByDate.count { it.status == "HALF_DAY" }
        val daysAttended = distinctByDate.count { it.status == "PRESENT" || it.status == "HALF_DAY" }
        val leaveDays = distinctByDate.count { it.status == "LEAVE" }
        val explicitAbsent = distinctByDate.count { it.status == "ABSENT" }
        val unrecordedClassDays = max(0, classDays - (presentDays + halfDays + leaveDays + explicitAbsent))
        val absentDays = explicitAbsent + unrecordedClassDays

        val fullHoursCompletedDays = distinctByDate.count { rec ->
            val req = if (rec.requiredMinutes > 0) rec.requiredMinutes else stdDailyMins
            (rec.status == "PRESENT" || rec.status == "HALF_DAY") && rec.workedMinutes >= req
        }
        val shortHoursDays = distinctByDate.count { rec ->
            val req = if (rec.requiredMinutes > 0) rec.requiredMinutes else stdDailyMins
            (rec.status == "PRESENT" || rec.status == "HALF_DAY") && rec.checkOutTime.isNotBlank() && rec.workedMinutes < req
        }
        val totalWorkedMinutes = distinctByDate.sumOf { it.workedMinutes }

        val effectivePresentScore = presentDays + (halfDays * 0.5)
        val percentage = if (classDays > 0) {
            min(100.0, (effectivePresentScore / classDays) * 100.0)
        } else 0.0

        val studentAllPayments = allPayments.filter { it.admissionNo == student.admissionNo }.sortedByDescending { it.paymentDate }
        val filteredPayments = if (monthFilter == "ALL" || monthFilter.isBlank()) {
            studentAllPayments
        } else {
            studentAllPayments.filter { it.paymentDate.startsWith(monthFilter) }
        }
        val studentInstallments = allInstallments.filter { it.admissionNo == student.admissionNo }
        val paidInstCount = studentInstallments.count { it.status == "PAID" }

        return StudentWorkReport(
            student = student,
            monthFilter = monthFilter,
            totalClassDays = classDays,
            daysAttended = daysAttended,
            presentDays = presentDays,
            halfDays = halfDays,
            leaveDays = leaveDays,
            absentDays = absentDays,
            fullHoursCompletedDays = fullHoursCompletedDays,
            shortHoursDays = shortHoursDays,
            totalWorkedMinutes = totalWorkedMinutes,
            standardDailyMinutes = stdDailyMins,
            attendancePercentage = percentage,
            feePaymentCount = filteredPayments.size,
            totalFeesPaid = student.paidFees,
            periodFeesPaid = filteredPayments.sumOf { it.amount },
            pendingFees = student.pendingFees,
            paidInstallmentsCount = paidInstCount,
            totalInstallmentsCount = studentInstallments.size,
            payments = filteredPayments,
            records = filteredRecords
        )
    }

    /**
     * Initializes only structural configuration defaults (department categories and default
     * 50m GPS geofence settings) on first run. No dummy accounts, students, fees, or
     * attendance records are seeded in production.
     */
    suspend fun prepopulateIfNeeded() {
        val existingCategories = dao.getAllCategoriesFlow().first()
        if (existingCategories.isEmpty()) {
            val categories = listOf(
                EmployeeCategoryEntity("Sub-Admin", canManageStudents = false, canViewFees = true),
                EmployeeCategoryEntity("Web Development Trainer", canManageStudents = true, canViewFees = false),
                EmployeeCategoryEntity("Digital Marketing Trainer", canManageStudents = true, canViewFees = false),
                EmployeeCategoryEntity("Teaching Staff", canManageStudents = true, canViewFees = false),
                EmployeeCategoryEntity("Video Editing Trainer", canManageStudents = true, canViewFees = false),
                EmployeeCategoryEntity("Computer Trainer", canManageStudents = true, canViewFees = false),
                EmployeeCategoryEntity("Office Boy", canManageStudents = false, canViewFees = false),
                EmployeeCategoryEntity("Cleaning Staff", canManageStudents = false, canViewFees = false),
                EmployeeCategoryEntity("Other Staff", canManageStudents = false, canViewFees = false)
            )
            categories.forEach { dao.insertCategory(it) }
        }

        val existingSettings = dao.getOfficeSettingsOnce()
        if (existingSettings == null) {
            dao.insertOrUpdateOfficeSettings(
                OfficeSettingsEntity(
                    id = 1,
                    officeName = "London Academy Campus",
                    latitude = 28.6139,
                    longitude = 77.2090,
                    allowedRadiusMeters = OfficeSettingsEntity.DEFAULT_GEOFENCE_RADIUS_METERS,
                    weeklyOff = "SUNDAY"
                )
            )
        }
    }

    suspend fun addCourse(course: CourseEntity, creatorId: String): Boolean {
        val trimmed = course.courseName.trim()
        if (trimmed.isBlank()) return false
        val existing = dao.getCourseByName(trimmed)
        if (existing != null) return false
        val normalized = course.copy(courseName = trimmed)
        dao.insertCourse(normalized)
        syncCloud { fs, uid -> fs.saveCourse(uid, normalized) }
        logAudit(creatorId, "STAFF", "COURSE_ADDED", "Added course: $trimmed")
        return true
    }

    suspend fun deleteCourse(courseName: String, modifierId: String) {
        dao.deleteCourse(courseName)
        syncCloud { fs, uid -> fs.deleteCourse(uid, courseName) }
        logAudit(modifierId, "STAFF", "COURSE_DELETED", "Removed course: $courseName")
    }

    suspend fun addBranch(branch: BranchEntity, creatorId: String): Boolean {
        val trimmed = branch.branchName.trim()
        if (trimmed.isBlank()) return false
        val existing = dao.getBranchByName(trimmed)
        if (existing != null) return false
        val normalized = branch.copy(branchName = trimmed)
        dao.insertBranch(normalized)
        syncCloud { fs, uid -> fs.saveBranch(uid, normalized) }
        logAudit(creatorId, "STAFF", "BRANCH_ADDED", "Added branch: $trimmed")
        return true
    }

    suspend fun deleteBranch(branchName: String, modifierId: String) {
        dao.deleteBranch(branchName)
        syncCloud { fs, uid -> fs.deleteBranch(uid, branchName) }
        logAudit(modifierId, "STAFF", "BRANCH_DELETED", "Removed branch: $branchName")
    }
}

