package com.example.data.firebase

import android.content.Context
import android.util.Log
import com.example.R
import com.example.data.model.*
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.util.UUID

sealed interface MemberVerificationOutcome {
    data class Active(val member: FirestoreAcademyMember) : MemberVerificationOutcome
    data class Missing(val path: String, val message: String) : MemberVerificationOutcome
    data class Inactive(val path: String, val role: String, val message: String) : MemberVerificationOutcome
    data class InvalidRole(val path: String, val role: String, val message: String) : MemberVerificationOutcome
    data class Failure(val path: String, val reason: String, val throwable: Throwable? = null) : MemberVerificationOutcome
}

class FirestoreAcademyRepository(private val db: FirebaseFirestore) {

    companion object {
        private const val TAG = "MemberAccessVerify"
    }

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun userDoc(userId: String) = db.collection("users").document(userId)

    private fun academyMainDoc() = db.collection("academy").document("main")

    private fun memberDoc(uid: String) = academyMainDoc().collection("members").document(uid)

    private fun adminInviteDoc(emailKey: String) = academyMainDoc().collection("admin_invites").document(emailKey)

    private suspend fun getDocumentPreferServer(
        docRef: com.google.firebase.firestore.DocumentReference
    ): DocumentSnapshot {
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

    private fun formatFirestoreReason(operation: String, path: String, t: Throwable): String {
        val fsEx = generateSequence(t) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (fsEx != null) {
            val detail = fsEx.localizedMessage?.takeIf { it.isNotBlank() } ?: fsEx.code.name
            return when (fsEx.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                    "Permission denied while $operation ($path). $detail"
                FirebaseFirestoreException.Code.UNAVAILABLE ->
                    "Network unavailable while $operation. Please check your internet connection and try again."
                FirebaseFirestoreException.Code.NOT_FOUND ->
                    "Firestore database or document not found while $operation ($path). $detail"
                FirebaseFirestoreException.Code.UNAUTHENTICATED ->
                    "Authentication session expired while $operation. Please sign out and sign in again."
                FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
                    "Server request timed out while $operation. Please try again."
                else ->
                    "Firestore error (${fsEx.code.name}) while $operation ($path): $detail"
            }
        }
        val detail = t.localizedMessage?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
        return "Error while $operation ($path): $detail"
    }

    /**
     * Reads `academy/main/members/{uid}` after Firebase Authentication.
     * - If the document exists and is active with a valid role, returns [MemberVerificationOutcome.Active].
     * - If the document does not exist:
     *   - For verified permanent owner `nobix001@gmail.com`, bootstraps `academy/main/members/{uid}`
     *     via the rules-permitted bootstrap (`role = "OWNER"`, full Admin privileges) and returns Active.
     *   - For verified invited Google Admins with an active `academy/main/admin_invites/{emailKey}`,
     *     bootstraps `academy/main/members/{uid}` (`role = "ADMIN"`) and returns Active.
     *   - For all other accounts, returns [MemberVerificationOutcome.Missing].
     * Never throws non-cancellation exceptions.
     */
    suspend fun verifyOrBootstrapAcademyMember(user: FirebaseUser): MemberVerificationOutcome {
        val docRef = memberDoc(user.uid)
        val path = docRef.path
        var currentStep = "reading member document"

        return try {
            val snap = getDocumentPreferServer(docRef)
            if (snap.exists()) {
                val member = FirestoreAcademyMember.fromSnapshot(snap)
                    ?: return MemberVerificationOutcome.Missing(
                        path = path,
                        message = "Access denied: Member document at $path could not be parsed."
                    )
                if (!member.isActive) {
                    return MemberVerificationOutcome.Inactive(
                        path = path,
                        role = member.role,
                        message = "Access denied: Your academy account (${member.email.ifBlank { member.portalUserId.ifBlank { user.uid } }}) is inactive."
                    )
                }
                if (member.role !in FirestoreAcademyMember.VALID_ROLES) {
                    return MemberVerificationOutcome.InvalidRole(
                        path = path,
                        role = member.role,
                        message = "Access denied: Member document at $path has an invalid role ('${member.role}')."
                    )
                }
                return MemberVerificationOutcome.Active(member)
            }

            currentStep = "checking verified email claims"
            val tokenClaims = runCatching { user.getIdToken(false).await().claims }
                .getOrNull()
                ?: runCatching { user.getIdToken(true).await().claims }.getOrNull()
                ?: emptyMap()

            val normalizedEmail = (
                user.email?.trim()?.takeIf { it.isNotBlank() }
                    ?: (tokenClaims["email"] as? String)?.trim()?.takeIf { it.isNotBlank() }
                    ?: user.providerData.firstNotNullOfOrNull { it.email?.trim()?.takeIf { e -> e.isNotBlank() } }
                )?.lowercase().orEmpty()

            val isEmailVerified = user.isEmailVerified || (tokenClaims["email_verified"] as? Boolean == true)

            if (!isEmailVerified || normalizedEmail.isBlank()) {
                return MemberVerificationOutcome.Missing(
                    path = path,
                    message = "Access denied: No member document found at $path for this account."
                )
            }

            // Permanent Owner first-sign-in bootstrap (permitted by firestore.rules lines 495-501)
            if (normalizedEmail == PERMANENT_OWNER_EMAIL) {
                currentStep = "creating permanent owner member document"
                val displayName = user.displayName?.trim()?.takeIf { it.isNotBlank() } ?: "Academy Owner"
                val ownerPayload = mapOf(
                    "uid" to user.uid,
                    "role" to "OWNER",
                    "isActive" to true,
                    "email" to PERMANENT_OWNER_EMAIL,
                    "displayName" to displayName.take(100),
                    "createdByUid" to user.uid,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.set(ownerPayload).await()
                val refreshed = runCatching { getDocumentPreferServer(docRef) }.getOrNull()
                val member = refreshed?.let { FirestoreAcademyMember.fromSnapshot(it) }
                    ?: FirestoreAcademyMember(
                        uid = user.uid,
                        role = "OWNER",
                        isActive = true,
                        email = PERMANENT_OWNER_EMAIL,
                        displayName = displayName,
                        mustChangePassword = false
                    )
                return MemberVerificationOutcome.Active(member)
            }

            // Invited Google Admin first-sign-in bootstrap (permitted by firestore.rules lines 503-509)
            currentStep = "checking admin invite"
            val inviteKey = emailToFirestoreKey(normalizedEmail)
            val inviteRef = adminInviteDoc(inviteKey)
            val inviteSnap = runCatching { getDocumentPreferServer(inviteRef) }.getOrNull()
            if (inviteSnap != null &&
                inviteSnap.exists() &&
                (inviteSnap.get("isActive") as? Boolean) == true &&
                (inviteSnap.get("role") as? String)?.trim()?.uppercase() == "ADMIN"
            ) {
                currentStep = "creating invited admin member document"
                val displayName = (inviteSnap.get("displayName") as? String)?.trim()?.takeIf { it.isNotBlank() }
                    ?: user.displayName?.trim()?.takeIf { it.isNotBlank() }
                    ?: "Academy Admin"
                val adminPayload = mapOf(
                    "uid" to user.uid,
                    "role" to "ADMIN",
                    "isActive" to true,
                    "email" to normalizedEmail,
                    "displayName" to displayName.take(100),
                    "createdByUid" to user.uid,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.set(adminPayload).await()
                val refreshed = runCatching { getDocumentPreferServer(docRef) }.getOrNull()
                val member = refreshed?.let { FirestoreAcademyMember.fromSnapshot(it) }
                    ?: FirestoreAcademyMember(
                        uid = user.uid,
                        role = "ADMIN",
                        isActive = true,
                        email = normalizedEmail,
                        displayName = displayName,
                        mustChangePassword = false
                    )
                return MemberVerificationOutcome.Active(member)
            }

            MemberVerificationOutcome.Missing(
                path = path,
                message = "Access denied: No member document found at $path for $normalizedEmail."
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Member verification failed while $currentStep at $path", t)
            runCatching { handleFirestoreError(t, OperationType.GET, path) }
            MemberVerificationOutcome.Failure(
                path = path,
                reason = formatFirestoreReason(currentStep, path, t),
                throwable = t
            )
        }
    }

    /**
     * Best-effort update to clear `mustChangePassword` on the member document after the user
     * updates their Firebase Auth password. Failures are non-fatal when security rules restrict
     * member self-updates.
     */
    suspend fun clearMustChangePasswordBestEffort(uid: String) {
        runCatching {
            memberDoc(uid).update(
                mapOf(
                    "mustChangePassword" to false,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        }
    }

    suspend fun ensureUserProfile(
        userId: String,
        displayName: String,
        email: String,
        photoUrl: String? = null,
        activePortalRole: String? = null
    ): Result<Unit> {
        val docRef = userDoc(userId)
        return try {
            val snap = docRef.get().await()
            if (!snap.exists()) {
                val payload = buildMap<String, Any?> {
                    put("userId", userId)
                    put("displayName", displayName.ifBlank { "Academy User" }.take(100))
                    put("email", email.take(120))
                    if (!photoUrl.isNullOrBlank()) put("photoUrl", photoUrl.take(500))
                    if (!activePortalRole.isNullOrBlank()) put("activePortalRole", activePortalRole)
                    put("createdAt", FieldValue.serverTimestamp())
                    put("updatedAt", FieldValue.serverTimestamp())
                }.filterValues { it != null } as Map<String, Any>
                docRef.set(payload).await()
            } else {
                val updatePayload = buildMap<String, Any?> {
                    put("displayName", displayName.ifBlank { "Academy User" }.take(100))
                    put("email", email.take(120))
                    if (!photoUrl.isNullOrBlank()) put("photoUrl", photoUrl.take(500))
                    if (!activePortalRole.isNullOrBlank()) put("activePortalRole", activePortalRole)
                    put("updatedAt", FieldValue.serverTimestamp())
                }.filterValues { it != null } as Map<String, Any>
                docRef.update(updatePayload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun updateActivePortalRole(userId: String, role: String): Result<Unit> {
        val docRef = userDoc(userId)
        return try {
            docRef.update(
                mapOf(
                    "activePortalRole" to role,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docRef.path)
            Result.failure(e)
        }
    }

    fun observeUserProfile(userId: String): Flow<FirestoreUserProfile?> =
        userDoc(userId).snapshots().map { snapshot ->
            snapshot.toObject(FirestoreUserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    // Branches
    fun observeBranches(userId: String): Flow<List<FirestoreBranch>> =
        userDoc(userId).collection("branches").snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreBranch::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    suspend fun saveBranch(userId: String, branch: BranchEntity): Result<String> {
        val docModel = branch.toFirestoreDoc()
        val docRef = userDoc(userId).collection("branches").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun deleteBranch(userId: String, branchName: String): Result<Unit> {
        val docId = sanitizeFirestoreId(branchName, "branch")
        val docRef = userDoc(userId).collection("branches").document(docId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    // Courses
    fun observeCourses(userId: String): Flow<List<FirestoreCourse>> =
        userDoc(userId).collection("courses").snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreCourse::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    suspend fun saveCourse(userId: String, course: CourseEntity): Result<String> {
        val docModel = course.toFirestoreDoc()
        val docRef = userDoc(userId).collection("courses").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun deleteCourse(userId: String, courseName: String): Result<Unit> {
        val docId = sanitizeFirestoreId(courseName, "course")
        val docRef = userDoc(userId).collection("courses").document(docId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    // Employees
    fun observeEmployees(userId: String): Flow<List<FirestoreEmployee>> =
        userDoc(userId).collection("employees").snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreEmployee::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    suspend fun saveEmployee(userId: String, employee: EmployeeEntity): Result<String> {
        val docModel = employee.toFirestoreDoc()
        val docRef = userDoc(userId).collection("employees").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun deleteEmployee(userId: String, employeeId: String): Result<Unit> {
        val docId = sanitizeFirestoreId(employeeId, "emp")
        val docRef = userDoc(userId).collection("employees").document(docId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    // Students
    fun observeStudents(userId: String): Flow<List<FirestoreStudent>> =
        userDoc(userId).collection("students").snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreStudent::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    suspend fun getStudentByAdmissionNo(userId: String, admissionNo: String): Result<FirestoreStudent?> {
        val docId = sanitizeFirestoreId(admissionNo, "stu")
        val docRef = userDoc(userId).collection("students").document(docId)
        return try {
            val snap = docRef.get().await()
            Result.success(
                snap.toObject(FirestoreStudent::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun saveStudent(userId: String, student: StudentEntity): Result<String> {
        val docModel = student.toFirestoreDoc()
        val docRef = userDoc(userId).collection("students").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun deleteStudent(userId: String, admissionNo: String): Result<Unit> {
        val docId = sanitizeFirestoreId(admissionNo, "stu")
        val docRef = userDoc(userId).collection("students").document(docId)
        return try {
            docRef.delete().await()
            val instSnap = userDoc(userId).collection("fee_installments")
                .whereEqualTo("admissionNo", admissionNo)
                .get()
                .await()
            instSnap.documents.forEach { it.reference.delete().await() }
            val interviewSnap = userDoc(userId).collection("student_interviews")
                .whereEqualTo("admissionNo", admissionNo)
                .get()
                .await()
            interviewSnap.documents.forEach { it.reference.delete().await() }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    // Student Interviews / Placements
    fun observeStudentInterviews(userId: String): Flow<List<FirestoreStudentInterview>> =
        userDoc(userId).collection("student_interviews").snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreStudentInterview::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    suspend fun saveStudentInterview(userId: String, interview: StudentInterviewEntity): Result<String> {
        val docModel = interview.toFirestoreDoc()
        val docRef = userDoc(userId).collection("student_interviews").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun deleteStudentInterview(userId: String, interviewId: String): Result<Unit> {
        val docId = sanitizeFirestoreId(interviewId, "int")
        val docRef = userDoc(userId).collection("student_interviews").document(docId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    // Employee Attendance
    fun observeEmployeeAttendance(userId: String): Flow<List<FirestoreEmployeeAttendance>> =
        userDoc(userId).collection("employee_attendance").snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreEmployeeAttendance::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    suspend fun saveEmployeeAttendance(userId: String, record: EmployeeAttendanceEntity): Result<String> {
        val docModel = record.toFirestoreDoc()
        val docRef = userDoc(userId).collection("employee_attendance").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    // Student Attendance
    fun observeStudentAttendance(userId: String): Flow<List<FirestoreStudentAttendance>> =
        userDoc(userId).collection("student_attendance").snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreStudentAttendance::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    suspend fun saveStudentAttendance(userId: String, record: StudentAttendanceEntity): Result<String> {
        val docModel = record.toFirestoreDoc()
        val docRef = userDoc(userId).collection("student_attendance").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    // Fee Payments
    fun observeFeePayments(userId: String): Flow<List<FirestoreFeePayment>> =
        userDoc(userId).collection("fee_payments").snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreFeePayment::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    suspend fun saveFeePayment(userId: String, payment: FeePaymentEntity): Result<String> {
        val docModel = payment.toFirestoreDoc()
        val docRef = userDoc(userId).collection("fee_payments").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun deleteFeePayment(userId: String, receiptNo: String): Result<Unit> {
        val docId = sanitizeFirestoreId(receiptNo, "rec")
        val docRef = userDoc(userId).collection("fee_payments").document(docId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    // Fee Installments
    fun observeFeeInstallments(userId: String): Flow<List<FirestoreFeeInstallment>> =
        userDoc(userId).collection("fee_installments").snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreFeeInstallment::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    suspend fun saveFeeInstallment(userId: String, installment: FeeInstallmentEntity): Result<String> {
        val docModel = installment.toFirestoreDoc()
        val docRef = userDoc(userId).collection("fee_installments").document(docModel.id)
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(docModel.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    // Notifications
    fun observeNotifications(userId: String): Flow<List<FirestoreAppNotification>> =
        userDoc(userId).collection("notifications").snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreAppNotification::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    suspend fun saveNotification(userId: String, notification: AppNotificationEntity): Result<String> {
        val docId = sanitizeFirestoreId("${notification.date}_${notification.time}_${notification.title.take(24)}", "notif")
        val docRef = userDoc(userId).collection("notifications").document(docId)
        val docModel = FirestoreAppNotification(
            id = docId,
            title = notification.title,
            message = notification.message,
            category = notification.category,
            targetType = notification.targetType,
            targetValue = notification.targetValue.takeIf { it.isNotBlank() },
            date = notification.date,
            time = notification.time,
            sentBy = notification.sentBy
        )
        return try {
            docRef.set(docModel.toCreateMap()).await()
            Result.success(docId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docRef.path)
            Result.failure(e)
        }
    }

    // Holidays
    fun observeHolidays(userId: String): Flow<List<FirestoreHoliday>> =
        userDoc(userId).collection("holidays").snapshots().map { snapshot ->
            snapshot.toObjects(FirestoreHoliday::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    suspend fun saveHoliday(userId: String, holiday: HolidayEntity): Result<String> {
        val docId = sanitizeFirestoreId("${holiday.date}_${holiday.holidayName}", "hol")
        val docRef = userDoc(userId).collection("holidays").document(docId)
        val docModel = FirestoreHoliday(
            id = docId,
            holidayName = holiday.holidayName,
            date = holiday.date,
            description = holiday.description.takeIf { it.isNotBlank() }
        )
        return try {
            docRef.set(docModel.toCreateMap()).await()
            Result.success(docId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun deleteHoliday(userId: String, holiday: HolidayEntity): Result<Unit> {
        val docId = sanitizeFirestoreId("${holiday.date}_${holiday.holidayName}", "hol")
        val docRef = userDoc(userId).collection("holidays").document(docId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    // Office Settings
    fun observeOfficeSettings(userId: String): Flow<FirestoreOfficeSettings?> =
        userDoc(userId).collection("office_settings").document("default").snapshots().map { snapshot ->
            snapshot.toObject(FirestoreOfficeSettings::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }

    suspend fun saveOfficeSettings(userId: String, settings: OfficeSettingsEntity): Result<Unit> {
        val docModel = settings.toFirestoreDoc()
        val docRef = userDoc(userId).collection("office_settings").document("default")
        return try {
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(docModel.toUpdateMap()).await()
            } else {
                docRef.set(docModel.toCreateMap()).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    // Append-only Audit Logs
    suspend fun logAudit(
        userId: String,
        actorId: String,
        role: String,
        action: String,
        details: String,
        date: String,
        time: String,
        deviceInfo: String = "Android Device"
    ): Result<String> {
        val docId = sanitizeFirestoreId("log_${UUID.randomUUID().toString().replace("-", "").take(16)}", "log")
        val docRef = userDoc(userId).collection("audit_logs").document(docId)
        val payload = buildMap<String, Any?> {
            put("actorId", actorId.ifBlank { "SYSTEM" }.take(80))
            put("role", role.ifBlank { "STAFF" }.take(40))
            put("action", action.ifBlank { "EVENT" }.take(80))
            put("details", details.ifBlank { "Action recorded" }.take(500))
            put("date", date.take(20))
            put("time", time.take(20))
            if (deviceInfo.isNotBlank()) put("deviceInfo", deviceInfo.take(120))
            put("createdAt", FieldValue.serverTimestamp())
        }.filterValues { it != null } as Map<String, Any>
        return try {
            docRef.set(payload).await()
            Result.success(docId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docRef.path)
            Result.failure(e)
        }
    }
}
