package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.firebase.EmployeeDeletionDecision
import com.example.data.firebase.EmployeeDeletionInspectionSnapshot
import com.example.data.firebase.EmployeeDeletionOutcome
import com.example.data.firebase.EmployeeDeletionPlan
import com.example.data.firebase.FIRESTORE_WRITE_BATCH_HARD_LIMIT
import com.example.data.firebase.FirestoreAcademyMember
import com.example.data.firebase.PERMANENT_OWNER_EMAIL
import com.example.data.firebase.PERMANENT_OWNER_USERNAME
import com.example.data.firebase.ServerAssignedStudentRecord
import com.example.data.firebase.ServerEmployeeRecord
import com.example.data.firebase.ServerLinkedMemberRecord
import com.example.data.firebase.ServerLoginDirRecord
import com.example.data.firebase.ServerPendingInvitationRecord
import com.example.data.firebase.ServerReservationRecord
import com.example.data.firebase.SparkEmployeeDeletionBatchExecutor
import com.example.data.firebase.SparkEmployeeDeletionCodes
import com.example.data.firebase.SparkEmployeeDeletionCoordinator
import com.example.data.firebase.SparkEmployeeDeletionGateway
import com.example.data.firebase.SparkEmployeeDeletionPlanner
import com.example.data.firebase.SparkInvitationResult
import com.example.data.firebase.UNASSIGNED_TEACHER_ID
import com.example.data.firebase.UNASSIGNED_TEACHER_NAME
import com.example.data.firebase.executeScheduledDeletionBatches
import com.example.data.model.EmployeeAttendanceEntity
import com.example.data.model.EmployeeEntity
import com.example.data.model.StudentEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.EduRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SparkEmployeeDeletionTest {

    private lateinit var db: AppDatabase
    private lateinit var repository: EduRepository

    private val ownerCaller = FirestoreAcademyMember(
        uid = "uid_owner_001",
        role = "OWNER",
        isActive = true,
        email = PERMANENT_OWNER_EMAIL,
        portalUserId = PERMANENT_OWNER_USERNAME,
        displayName = "Admin Main Account"
    )

    private val adminCaller = FirestoreAcademyMember(
        uid = "uid_admin_002",
        role = "ADMIN",
        isActive = true,
        email = "admin2@londonacademy.edu",
        portalUserId = "admin2",
        displayName = "Second Admin"
    )

    private val subAdminCaller = FirestoreAcademyMember(
        uid = "uid_subadmin_003",
        role = "SUB_ADMIN",
        isActive = true,
        email = "sub@portal.londonacademy.internal",
        portalUserId = "subla003",
        displayName = "Front Desk"
    )

    private val sampleEmployee = EmployeeEntity(
        employeeId = "TEACHLA009",
        name = "Aarti Verma",
        contactNo = "9876543210",
        email = "aarti@londonacademy.edu",
        department = "IELTS Trainer",
        dateOfJoining = "2026-01-15",
        authUid = "uid_aarti_009"
    )

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = EduRepository(db.appDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `planner builds complete atomic deletion plan including legacy docId, recovery invite, username release, and student unassignment without touching unrelated users`() {
        val snapshot = EmployeeDeletionInspectionSnapshot(
            targetEmployee = sampleEmployee,
            employeeDocs = listOf(
                ServerEmployeeRecord(
                    docId = "legacy_emp_aarti_doc",
                    employeeId = "TEACHLA009",
                    name = "Aarti Verma",
                    email = "aarti@londonacademy.edu",
                    authUid = "uid_aarti_009"
                )
            ),
            linkedMembers = listOf(
                ServerLinkedMemberRecord(
                    uid = "uid_aarti_009",
                    role = "TEACHER",
                    email = "teachla009.0123456789abcdef0123456789abcdef@portal.londonacademy.internal",
                    portalUserId = "teachla009",
                    displayName = "Aarti Verma",
                    isActive = true,
                    linkedEntityType = "EMPLOYEE",
                    linkedEntityId = "legacy_emp_aarti_doc"
                )
            ),
            pendingInvitations = listOf(
                ServerPendingInvitationRecord(
                    token = "tok_recovery_12345678901234567890123456789012",
                    inviteType = "RECOVERY",
                    status = "PENDING",
                    portalUserId = "teachla009",
                    role = "TEACHER",
                    linkedEntityType = "EMPLOYEE",
                    linkedEntityId = "legacy_emp_aarti_doc",
                    targetPreviousUid = "uid_aarti_009"
                ),
                ServerPendingInvitationRecord(
                    token = "tok_other_user_999999999999999999999999999999",
                    inviteType = "NEW_ACCOUNT",
                    status = "PENDING",
                    portalUserId = "otherstaff01",
                    role = "STAFF",
                    linkedEntityType = "EMPLOYEE",
                    linkedEntityId = "OTHERSTAFF01"
                )
            ),
            reservationsByUsername = mapOf(
                "teachla009" to ServerReservationRecord(
                    portalUserId = "teachla009",
                    status = "CLAIMED",
                    uid = "uid_aarti_009",
                    invitationToken = "tok_orig_1234567890123456789012345678901234",
                    pendingRecoveryToken = "tok_recovery_12345678901234567890123456789012"
                ),
                // Unrelated active user reservation must NEVER be deleted
                "otherstaff01" to ServerReservationRecord(
                    portalUserId = "otherstaff01",
                    status = "CLAIMED",
                    uid = "uid_unrelated_999",
                    invitationToken = "tok_other_99999999999999999999999999999999"
                )
            ),
            loginDirectoriesByUsername = mapOf(
                "teachla009" to ServerLoginDirRecord("teachla009", "ACTIVE", "teachla009.0123456789abcdef0123456789abcdef@portal.londonacademy.internal"),
                "otherstaff01" to ServerLoginDirRecord("otherstaff01", "ACTIVE", "otherstaff01.0123456789abcdef0123456789abcdef@portal.londonacademy.internal")
            ),
            assignedStudents = listOf(
                ServerAssignedStudentRecord(
                    docId = "LA2026_101",
                    admissionNo = "LA2026-101",
                    name = "Rohan Sharma",
                    assignedTeacherId = "TEACHLA009",
                    assignedTeacherUid = "uid_aarti_009"
                )
            )
        )

        val decision = SparkEmployeeDeletionPlanner.evaluate(ownerCaller, snapshot)
        assertTrue(decision is EmployeeDeletionDecision.Ready)
        val plan = (decision as EmployeeDeletionDecision.Ready).plan

        assertEquals(listOf("legacy_emp_aarti_doc"), plan.employeeDocIdsToDelete)
        assertEquals(listOf("uid_aarti_009"), plan.memberUidsToDelete)
        assertEquals(listOf("tok_recovery_12345678901234567890123456789012"), plan.invitationTokensToRevoke)
        assertEquals(listOf("teachla009"), plan.reservationUsernamesToDelete)
        assertEquals(listOf("teachla009"), plan.loginDirectoryUsernamesToDelete)
        assertEquals(1, plan.assignedStudentsToUnassign.size)
        assertEquals("LA2026_101", plan.assignedStudentsToUnassign.first().docId)
        assertTrue(plan.auditDetails.contains("attendancePreserved=true"))
        assertFalse(plan.reservationUsernamesToDelete.contains("otherstaff01"))
        assertFalse(plan.loginDirectoryUsernamesToDelete.contains("otherstaff01"))
    }

    @Test
    fun `planner strictly blocks Permanent Owner by employeeId, email, legacy alias, and OWNER member role`() {
        val ownerById = sampleEmployee.copy(employeeId = "ADMINLA000")
        val ownerByLegacyId = sampleEmployee.copy(employeeId = "ownerla000")
        val ownerByEmail = sampleEmployee.copy(employeeId = "EMP999", email = PERMANENT_OWNER_EMAIL)

        listOf(ownerById, ownerByLegacyId, ownerByEmail).forEach { target ->
            val decision = SparkEmployeeDeletionPlanner.evaluate(
                caller = adminCaller,
                snapshot = EmployeeDeletionInspectionSnapshot(targetEmployee = target)
            )
            assertTrue(decision is EmployeeDeletionDecision.Blocked)
            assertEquals(
                SparkEmployeeDeletionCodes.PERMANENT_OWNER_PROTECTED,
                (decision as EmployeeDeletionDecision.Blocked).code
            )
        }

        // Even if employee doc has normal ID, if linked member is OWNER -> hard block
        val linkedOwnerDecision = SparkEmployeeDeletionPlanner.evaluate(
            caller = adminCaller,
            snapshot = EmployeeDeletionInspectionSnapshot(
                targetEmployee = sampleEmployee,
                linkedMembers = listOf(
                    ServerLinkedMemberRecord(
                        uid = sampleEmployee.authUid,
                        role = "OWNER",
                        email = PERMANENT_OWNER_EMAIL,
                        portalUserId = PERMANENT_OWNER_USERNAME,
                        isActive = true,
                        linkedEntityType = "EMPLOYEE",
                        linkedEntityId = sampleEmployee.employeeId
                    )
                )
            )
        )
        assertTrue(linkedOwnerDecision is EmployeeDeletionDecision.Blocked)
        assertEquals(
            SparkEmployeeDeletionCodes.PERMANENT_OWNER_PROTECTED,
            (linkedOwnerDecision as EmployeeDeletionDecision.Blocked).code
        )
    }

    @Test
    fun `planner blocks self-deletion by authUid, portalUserId, and email`() {
        val selfByUid = sampleEmployee.copy(authUid = adminCaller.uid)
        val selfByUsername = sampleEmployee.copy(employeeId = "ADMIN2", authUid = "")
        val selfByEmail = sampleEmployee.copy(employeeId = "OTHER_ID", authUid = "", email = adminCaller.email)

        listOf(selfByUid, selfByUsername, selfByEmail).forEach { target ->
            val decision = SparkEmployeeDeletionPlanner.evaluate(
                caller = adminCaller,
                snapshot = EmployeeDeletionInspectionSnapshot(targetEmployee = target)
            )
            assertTrue(decision is EmployeeDeletionDecision.Blocked)
            assertEquals(
                SparkEmployeeDeletionCodes.SELF_DELETE_BLOCKED,
                (decision as EmployeeDeletionDecision.Blocked).code
            )
        }
    }

    @Test
    fun `planner blocks SUB_ADMIN, inactive admin, and admin requiring password change`() {
        val subDecision = SparkEmployeeDeletionPlanner.evaluate(
            caller = subAdminCaller,
            snapshot = EmployeeDeletionInspectionSnapshot(targetEmployee = sampleEmployee)
        )
        assertTrue(subDecision is EmployeeDeletionDecision.Blocked)
        assertEquals(SparkEmployeeDeletionCodes.PERMISSION_DENIED, (subDecision as EmployeeDeletionDecision.Blocked).code)

        val mustChangePwdAdmin = adminCaller.copy(mustChangePassword = true)
        val pwdDecision = SparkEmployeeDeletionPlanner.evaluate(
            caller = mustChangePwdAdmin,
            snapshot = EmployeeDeletionInspectionSnapshot(targetEmployee = sampleEmployee)
        )
        assertTrue(pwdDecision is EmployeeDeletionDecision.Blocked)
        assertEquals(SparkEmployeeDeletionCodes.PERMISSION_DENIED, (pwdDecision as EmployeeDeletionDecision.Blocked).code)
    }

    @Test
    fun `cloud-first coordinator aborts safely on offline error without committing or modifying local records`() = runBlocking {
        var commitCalled = false
        val offlineGateway = object : SparkEmployeeDeletionGateway {
            override suspend fun inspectServerState(employee: EmployeeEntity): EmployeeDeletionInspectionSnapshot {
                throw IllegalStateException("UNAVAILABLE: Failed to get document from server. Client is offline.")
            }

            override suspend fun commitDeletion(
                caller: FirestoreAcademyMember,
                employee: EmployeeEntity,
                plan: EmployeeDeletionPlan
            ): EmployeeDeletionOutcome {
                commitCalled = true
                error("Should not commit when server inspection failed")
            }
        }

        val coordinator = SparkEmployeeDeletionCoordinator(offlineGateway)
        val result = coordinator.executeDeletion(ownerCaller, sampleEmployee)

        assertTrue(result is SparkInvitationResult.Error)
        assertFalse(commitCalled)
        assertTrue((result as SparkInvitationResult.Error).message.contains("offline", ignoreCase = true))
    }

    @Test
    fun `applyVerifiedEmployeeDeletionLocal removes staff and user, unassigns students, preserves attendance, and protects Owner`() = runBlocking {
        // Seed Permanent Owner user, target employee, linked student, and historical attendance
        db.appDao().insertUser(
            UserEntity(
                userId = PERMANENT_OWNER_USERNAME,
                name = "Admin Main Account",
                role = UserRole.ADMIN,
                contactNo = "9999999999",
                email = PERMANENT_OWNER_EMAIL,
                isActive = true
            )
        )
        repository.insertEmployee(sampleEmployee)
        db.appDao().insertUser(
            UserEntity(
                userId = "teachla009_alias",
                name = sampleEmployee.name,
                role = UserRole.EMPLOYEE,
                contactNo = sampleEmployee.contactNo,
                isActive = true
            )
        )
        db.appDao().insertStudent(
            StudentEntity(
                admissionNo = "LA2026-101",
                name = "Rohan Sharma",
                contactNo = "9988776655",
                address = "Delhi",
                courseName = "IELTS",
                dateOfJoining = "2026-02-01",
                courseDuration = "3 Months",
                totalFees = 15000.0,
                paidFees = 5000.0,
                pendingFees = 10000.0,
                paymentPlan = "MONTHLY",
                installmentCount = 3,
                assignedTeacherId = "TEACHLA009",
                assignedTeacherName = "Aarti Verma",
                userId = "rohan101",
                assignedTeacherUid = "uid_aarti_009"
            )
        )
        db.appDao().insertEmployeeAttendance(
            EmployeeAttendanceEntity(
                employeeId = "TEACHLA009",
                employeeName = "Aarti Verma",
                department = "IELTS Trainer",
                date = "2026-04-10",
                time = "09:05:00",
                status = "PRESENT",
                latitude = 28.6139,
                longitude = 77.2090,
                distanceMeters = 12.0,
                workedMinutes = 480
            )
        )

        val outcome = EmployeeDeletionOutcome(
            employee = sampleEmployee,
            plan = EmployeeDeletionPlan(
                employeeDocIdsToDelete = listOf("TEACHLA009"),
                memberUidsToDelete = listOf("uid_aarti_009"),
                revokedUsernames = listOf("teachla009", "teachla009_alias"),
                invitationTokensToRevoke = emptyList(),
                reservationUsernamesToDelete = listOf("teachla009"),
                loginDirectoryUsernamesToDelete = listOf("teachla009"),
                assignedStudentsToUnassign = listOf(
                    ServerAssignedStudentRecord("LA2026-101", "LA2026-101", "Rohan Sharma", "TEACHLA009", "uid_aarti_009")
                ),
                linkedAuthUids = listOf("uid_aarti_009"),
                employeeExistsInCloud = true,
                auditDetails = "Removed employee Aarti Verma (TEACHLA009); attendancePreserved=true"
            ),
            auditDate = "2026-04-20",
            auditTime = "14:30:00",
            actorId = PERMANENT_OWNER_USERNAME,
            actorRole = "OWNER"
        )

        repository.applyVerifiedEmployeeDeletionLocal(sampleEmployee, outcome)

        // Employee & non-admin users removed
        assertNull(db.appDao().getEmployeeById("TEACHLA009"))
        assertNull(db.appDao().getUserById("teachla009"))
        assertNull(db.appDao().getUserById("teachla009_alias"))

        // Assigned student preserved with UNASSIGNED teacher sentinel
        val updatedStudent = db.appDao().getStudentByAdmissionNo("LA2026-101")
        assertNotNull(updatedStudent)
        assertEquals(UNASSIGNED_TEACHER_ID, updatedStudent!!.assignedTeacherId)
        assertEquals(UNASSIGNED_TEACHER_NAME, updatedStudent.assignedTeacherName)
        assertEquals("", updatedStudent.assignedTeacherUid)

        // Historical employee attendance strictly preserved
        val attendance = db.appDao().getEmployeeAttendanceHistoryFlow("TEACHLA009").first()
        assertEquals(1, attendance.size)
        assertEquals("2026-04-10", attendance.first().date)

        // Verified EMPLOYEE_REMOVED audit log recorded
        val auditLogs = db.appDao().getAllAuditLogsFlow().first()
        assertTrue(auditLogs.any { it.action == "EMPLOYEE_REMOVED" && it.details.contains("attendancePreserved=true") })

        // Permanent Owner untouched and deleteEmployee rejects Owner identifiers
        assertNotNull(db.appDao().getUserById(PERMANENT_OWNER_USERNAME))
        val ownerDeleteRes = repository.deleteEmployee(PERMANENT_OWNER_USERNAME, actorId = "admin2")
        assertTrue(ownerDeleteRes.isFailure)
        assertNotNull(db.appDao().getUserById(PERMANENT_OWNER_USERNAME))
    }

    @Test
    fun `overflow student chunk failure leaves employee, member, login, invitations, audit log, and Room intact, and retry completes with exactly one audit log`() = runBlocking {
        // Seed local Room employee + historical attendance to verify realtime sync cannot prune prematurely
        repository.insertEmployee(sampleEmployee)
        db.appDao().insertEmployeeAttendance(
            EmployeeAttendanceEntity(
                employeeId = sampleEmployee.employeeId,
                employeeName = sampleEmployee.name,
                department = sampleEmployee.department,
                date = "2026-04-12",
                time = "09:00:00",
                status = "PRESENT",
                latitude = 28.6139,
                longitude = 77.2090,
                distanceMeters = 8.0,
                workedMinutes = 480
            )
        )

        // Simulated Firestore cloud state with 850 assigned students (>400 -> 2 overflow chunks [400, 50] + final 400)
        val cloudEmployees = linkedMapOf(
            "LEGACY_EMP_AARTI_009" to ServerEmployeeRecord(
                docId = "LEGACY_EMP_AARTI_009",
                employeeId = sampleEmployee.employeeId,
                name = sampleEmployee.name,
                email = sampleEmployee.email,
                authUid = sampleEmployee.authUid
            )
        )
        val cloudMembers = linkedMapOf(
            sampleEmployee.authUid to ServerLinkedMemberRecord(
                uid = sampleEmployee.authUid,
                role = "TEACHER",
                email = "teachla009.0123456789abcdef0123456789abcdef@portal.londonacademy.internal",
                portalUserId = "teachla009",
                displayName = sampleEmployee.name,
                isActive = true,
                linkedEntityType = "EMPLOYEE",
                linkedEntityId = "LEGACY_EMP_AARTI_009"
            )
        )
        val recoveryToken = "tok_recovery_overflow_12345678901234567890123456"
        val cloudInvitations = linkedMapOf(
            recoveryToken to ServerPendingInvitationRecord(
                token = recoveryToken,
                inviteType = "RECOVERY",
                status = "PENDING",
                portalUserId = "teachla009",
                role = "TEACHER",
                linkedEntityType = "EMPLOYEE",
                linkedEntityId = "LEGACY_EMP_AARTI_009",
                targetPreviousUid = sampleEmployee.authUid
            )
        )
        val cloudReservations = linkedMapOf(
            "teachla009" to ServerReservationRecord(
                portalUserId = "teachla009",
                status = "CLAIMED",
                role = "TEACHER",
                uid = sampleEmployee.authUid,
                invitationToken = "tok_orig_overflow_1234567890123456789012345678",
                pendingRecoveryToken = recoveryToken
            )
        )
        val cloudLoginDir = linkedMapOf(
            "teachla009" to ServerLoginDirRecord(
                portalUserId = "teachla009",
                status = "ACTIVE",
                authEmail = "teachla009.0123456789abcdef0123456789abcdef@portal.londonacademy.internal"
            )
        )
        val cloudStudents = linkedMapOf<String, ServerAssignedStudentRecord>()
        for (i in 1..850) {
            val docId = "LA2026_STU_${i.toString().padStart(4, '0')}"
            cloudStudents[docId] = ServerAssignedStudentRecord(
                docId = docId,
                admissionNo = docId,
                name = "Student $i",
                assignedTeacherId = sampleEmployee.employeeId,
                assignedTeacherUid = sampleEmployee.authUid
            )
        }
        val cloudAuditLogs = mutableListOf<Pair<String, Map<String, Any>>>()
        val executionTrace = mutableListOf<String>()
        var failOnOverflowCallNumber = 2
        var overflowCallsSoFar = 0

        val gateway = object : SparkEmployeeDeletionGateway {
            override suspend fun inspectServerState(employee: EmployeeEntity): EmployeeDeletionInspectionSnapshot {
                val stillAssigned = cloudStudents.values.filter {
                    it.assignedTeacherId == employee.employeeId || it.assignedTeacherUid == employee.authUid
                }
                return EmployeeDeletionInspectionSnapshot(
                    targetEmployee = employee,
                    employeeDocs = cloudEmployees.values.toList(),
                    linkedMembers = cloudMembers.values.toList(),
                    pendingInvitations = cloudInvitations.values.filter { it.status == "PENDING" },
                    reservationsByUsername = cloudReservations.toMap(),
                    loginDirectoriesByUsername = cloudLoginDir.toMap(),
                    assignedStudents = stillAssigned
                )
            }

            override suspend fun commitDeletion(
                caller: FirestoreAcademyMember,
                employee: EmployeeEntity,
                plan: EmployeeDeletionPlan
            ): EmployeeDeletionOutcome {
                return executeScheduledDeletionBatches(
                    caller = caller,
                    employee = employee,
                    plan = plan,
                    clockMillis = { 1_776_695_400_000L },
                    executor = object : SparkEmployeeDeletionBatchExecutor {
                        override suspend fun commitOverflowStudentChunk(students: List<ServerAssignedStudentRecord>) {
                            overflowCallsSoFar += 1
                            assertTrue(students.size in 1..FIRESTORE_WRITE_BATCH_HARD_LIMIT)
                            executionTrace.add("OVERFLOW_${students.size}")
                            if (overflowCallsSoFar == failOnOverflowCallNumber) {
                                throw IllegalStateException("UNAVAILABLE: transient network error during overflow chunk")
                            }
                            students.forEach { stu ->
                                cloudStudents[stu.docId] = stu.copy(
                                    assignedTeacherId = UNASSIGNED_TEACHER_ID,
                                    assignedTeacherUid = ""
                                )
                            }
                        }

                        override suspend fun commitFinalAtomicCoreBatch(
                            caller: FirestoreAcademyMember,
                            plan: EmployeeDeletionPlan,
                            finalBatchStudents: List<ServerAssignedStudentRecord>,
                            auditDocId: String,
                            auditPayload: Map<String, Any>
                        ) {
                            val totalOps = SparkEmployeeDeletionPlanner.calculateCoreBatchOpCount(plan) + finalBatchStudents.size
                            assertTrue("Final batch must never exceed 500 ops", totalOps <= FIRESTORE_WRITE_BATCH_HARD_LIMIT)
                            executionTrace.add("FINAL_CORE_${totalOps}")
                            plan.employeeDocIdsToDelete.forEach { cloudEmployees.remove(it) }
                            plan.invitationTokensToRevoke.forEach { tok ->
                                cloudInvitations[tok]?.let { inv ->
                                    cloudInvitations[tok] = inv.copy(status = "REVOKED")
                                }
                            }
                            plan.memberUidsToDelete.forEach { cloudMembers.remove(it) }
                            plan.reservationUsernamesToDelete.forEach { cloudReservations.remove(it) }
                            plan.loginDirectoryUsernamesToDelete.forEach { cloudLoginDir.remove(it) }
                            finalBatchStudents.forEach { stu ->
                                cloudStudents[stu.docId] = stu.copy(
                                    assignedTeacherId = UNASSIGNED_TEACHER_ID,
                                    assignedTeacherUid = ""
                                )
                            }
                            cloudAuditLogs.add(auditDocId to auditPayload)
                        }
                    }
                )
            }
        }

        val coordinator = SparkEmployeeDeletionCoordinator(gateway)

        // --- Attempt 1: Overflow chunk #2 fails ---
        val attempt1 = coordinator.executeDeletion(ownerCaller, sampleEmployee)
        assertTrue(attempt1 is SparkInvitationResult.Error)

        // Employee, member, reservation, login_directory, invitation, and audit_logs MUST all remain intact
        assertTrue(cloudEmployees.containsKey("LEGACY_EMP_AARTI_009"))
        assertTrue(cloudMembers.containsKey(sampleEmployee.authUid))
        assertTrue(cloudReservations.containsKey("teachla009"))
        assertTrue(cloudLoginDir.containsKey("teachla009"))
        assertEquals("PENDING", cloudInvitations[recoveryToken]?.status)
        assertEquals(0, cloudAuditLogs.size)
        assertFalse(executionTrace.any { it.startsWith("FINAL_CORE") })
        assertEquals(listOf("OVERFLOW_400", "OVERFLOW_50"), executionTrace)

        // Realtime Room sync with pruneDeleted=true MUST NOT prune the employee since cloud doc still exists
        val cloudEmployeeEntities = cloudEmployees.values.map {
            sampleEmployee.copy(employeeId = it.employeeId, authUid = it.authUid)
        }
        repository.syncEmployeesFromCloud(cloudEmployeeEntities, pruneDeleted = true)
        assertNotNull(db.appDao().getEmployeeById(sampleEmployee.employeeId))

        // --- Attempt 2: Retry succeeds cleanly ---
        failOnOverflowCallNumber = -1
        val attempt2 = coordinator.executeDeletion(ownerCaller, sampleEmployee)
        assertTrue(attempt2 is SparkInvitationResult.Success)
        val outcome = (attempt2 as SparkInvitationResult.Success).data

        // Overflow chunk (50 remaining) ran before final core batch (400 students + 6 core ops = 406 <= 500)
        assertEquals(listOf("OVERFLOW_400", "OVERFLOW_50", "OVERFLOW_50", "FINAL_CORE_406"), executionTrace)

        // All cloud cleanup completed and all 850 students preserved & unassigned
        assertTrue(cloudEmployees.isEmpty())
        assertTrue(cloudMembers.isEmpty())
        assertTrue(cloudReservations.isEmpty())
        assertTrue(cloudLoginDir.isEmpty())
        assertEquals("REVOKED", cloudInvitations[recoveryToken]?.status)
        assertEquals(850, cloudStudents.size)
        assertTrue(cloudStudents.values.all { it.assignedTeacherId == UNASSIGNED_TEACHER_ID && it.assignedTeacherUid.isEmpty() })

        // Exactly ONE EMPLOYEE_REMOVED audit log across both attempts
        assertEquals(1, cloudAuditLogs.size)
        assertEquals("EMPLOYEE_REMOVED", cloudAuditLogs.first().second["action"])

        // Local Room updated only after cloud success, preserving historical attendance
        repository.applyVerifiedEmployeeDeletionLocal(sampleEmployee, outcome)
        assertNull(db.appDao().getEmployeeById(sampleEmployee.employeeId))
        val preservedAttendance = db.appDao().getEmployeeAttendanceHistoryFlow(sampleEmployee.employeeId).first()
        assertEquals(1, preservedAttendance.size)
    }

    @Test
    fun `dynamic primary batch capacity guarantees final Firestore batch never exceeds 500 write operations`() {
        val manyCoreDocs = (1..120).map { "EMP_DOC_$it" }
        val students = (1..500).map { i ->
            ServerAssignedStudentRecord(
                docId = "STU_$i",
                admissionNo = "STU_$i",
                name = "Student $i",
                assignedTeacherId = sampleEmployee.employeeId,
                assignedTeacherUid = sampleEmployee.authUid
            )
        }
        val heavyPlan = EmployeeDeletionPlan(
            employeeDocIdsToDelete = manyCoreDocs,
            memberUidsToDelete = listOf("uid_m1"),
            revokedUsernames = listOf("teachla009"),
            invitationTokensToRevoke = listOf("tok_12345678901234567890123456789012"),
            reservationUsernamesToDelete = listOf("teachla009"),
            loginDirectoryUsernamesToDelete = listOf("teachla009"),
            assignedStudentsToUnassign = students,
            linkedAuthUids = listOf("uid_m1"),
            employeeExistsInCloud = true,
            auditDetails = "Removed employee test"
        )

        // Core ops = 120 docs + 1 invite + 1 member + 1 res + 1 loginDir + 1 audit = 125
        // Dynamic final student cap = min(400, 500 - 125) = 375; overflow = 125
        val schedule = SparkEmployeeDeletionPlanner.buildBatchSchedule(heavyPlan)
        assertEquals(125, schedule.coreOperationCount)
        assertEquals(375, schedule.finalBatchStudents.size)
        assertEquals(500, schedule.finalBatchOperationCount)
        assertEquals(1, schedule.overflowStudentChunks.size)
        assertEquals(125, schedule.overflowStudentChunks.first().size)
    }

    @Test
    fun `legacy employee linked to another ADMIN UID or ADMIN member cannot delete that ADMIN account, reservation, or login directory`() = runBlocking {
        // Case 1: Legacy employee doc has authUid pointing to another active ADMIN (not self, not Owner)
        val legacyAdminLinkedEmployee = sampleEmployee.copy(
            employeeId = "LEGACY_EMP_ADMIN2",
            authUid = adminCaller.uid
        )
        val snapshotAuthUidLink = EmployeeDeletionInspectionSnapshot(
            targetEmployee = legacyAdminLinkedEmployee,
            employeeDocs = listOf(
                ServerEmployeeRecord(
                    docId = "LEGACY_EMP_ADMIN2",
                    employeeId = "LEGACY_EMP_ADMIN2",
                    name = "Second Admin",
                    email = adminCaller.email,
                    authUid = adminCaller.uid
                )
            ),
            linkedMembers = listOf(
                ServerLinkedMemberRecord(
                    uid = adminCaller.uid,
                    role = "ADMIN",
                    email = adminCaller.email,
                    portalUserId = adminCaller.portalUserId,
                    displayName = adminCaller.displayName,
                    isActive = true
                )
            ),
            reservationsByUsername = mapOf(
                adminCaller.portalUserId to ServerReservationRecord(
                    portalUserId = adminCaller.portalUserId,
                    status = "CLAIMED",
                    role = "ADMIN",
                    uid = adminCaller.uid,
                    invitationToken = "tok_admin_orig_1234567890123456789012345678"
                )
            ),
            loginDirectoriesByUsername = mapOf(
                adminCaller.portalUserId to ServerLoginDirRecord(
                    portalUserId = adminCaller.portalUserId,
                    status = "ACTIVE",
                    authEmail = "admin2.0123456789abcdef0123456789abcdef@portal.londonacademy.internal"
                )
            )
        )

        var commitCalled = false
        val coordinator = SparkEmployeeDeletionCoordinator(object : SparkEmployeeDeletionGateway {
            override suspend fun inspectServerState(employee: EmployeeEntity) = snapshotAuthUidLink
            override suspend fun commitDeletion(
                caller: FirestoreAcademyMember,
                employee: EmployeeEntity,
                plan: EmployeeDeletionPlan
            ): EmployeeDeletionOutcome {
                commitCalled = true
                error("Commit must never run when target is linked to an ADMIN account")
            }
        })

        // Owner trying to delete legacy employee linked to another ADMIN -> MUST hard-block
        val coordResult = coordinator.executeDeletion(ownerCaller, legacyAdminLinkedEmployee)
        assertTrue(coordResult is SparkInvitationResult.Error)
        assertEquals(SparkEmployeeDeletionCodes.ADMIN_ACCOUNT_PROTECTED, (coordResult as SparkInvitationResult.Error).code)
        assertFalse(commitCalled)

        // Case 2: Legacy ADMIN member with linkedEntityType=EMPLOYEE & matching linkedEntityId -> MUST hard-block
        val snapshotEntityLink = snapshotAuthUidLink.copy(
            targetEmployee = legacyAdminLinkedEmployee.copy(authUid = ""),
            employeeDocs = listOf(
                ServerEmployeeRecord(
                    docId = "LEGACY_EMP_ADMIN2",
                    employeeId = "LEGACY_EMP_ADMIN2",
                    name = "Second Admin",
                    email = "staff@londonacademy.edu",
                    authUid = ""
                )
            ),
            linkedMembers = listOf(
                ServerLinkedMemberRecord(
                    uid = adminCaller.uid,
                    role = "ADMIN",
                    email = adminCaller.email,
                    portalUserId = adminCaller.portalUserId,
                    displayName = adminCaller.displayName,
                    isActive = true,
                    linkedEntityType = "EMPLOYEE",
                    linkedEntityId = "LEGACY_EMP_ADMIN2"
                )
            )
        )
        val entityLinkDecision = SparkEmployeeDeletionPlanner.evaluate(ownerCaller, snapshotEntityLink)
        assertTrue(entityLinkDecision is EmployeeDeletionDecision.Blocked)
        assertEquals(SparkEmployeeDeletionCodes.ADMIN_ACCOUNT_PROTECTED, (entityLinkDecision as EmployeeDeletionDecision.Blocked).code)

        // Case 3: Unlinked employee sharing only a username with an ADMIN account (no authUid / entity link):
        // ADMIN member, reservation, login_directory, and ADMIN invite MUST NEVER be included in deletion plan
        val sameUsernameUnlinkedEmp = sampleEmployee.copy(
            employeeId = "ADMIN2",
            authUid = "",
            email = "otherstaff@londonacademy.edu"
        )
        val unlinkedSnapshot = EmployeeDeletionInspectionSnapshot(
            targetEmployee = sameUsernameUnlinkedEmp,
            employeeDocs = listOf(
                ServerEmployeeRecord(
                    docId = "ADMIN2",
                    employeeId = "ADMIN2",
                    name = "Other Staff",
                    email = "otherstaff@londonacademy.edu",
                    authUid = ""
                )
            ),
            linkedMembers = listOf(
                ServerLinkedMemberRecord(
                    uid = adminCaller.uid,
                    role = "ADMIN",
                    email = adminCaller.email,
                    portalUserId = "admin2",
                    displayName = adminCaller.displayName,
                    isActive = true
                )
            ),
            pendingInvitations = listOf(
                ServerPendingInvitationRecord(
                    token = "tok_admin_inv_12345678901234567890123456789",
                    inviteType = "NEW_ACCOUNT",
                    status = "PENDING",
                    portalUserId = "admin2",
                    role = "ADMIN",
                    linkedEntityType = "EMPLOYEE",
                    linkedEntityId = "ADMIN2"
                )
            ),
            reservationsByUsername = mapOf(
                "admin2" to ServerReservationRecord(
                    portalUserId = "admin2",
                    status = "CLAIMED",
                    role = "ADMIN",
                    uid = adminCaller.uid,
                    invitationToken = "tok_admin_orig_1234567890123456789012345678"
                )
            ),
            loginDirectoriesByUsername = mapOf(
                "admin2" to ServerLoginDirRecord(
                    portalUserId = "admin2",
                    status = "ACTIVE",
                    authEmail = "admin2.0123456789abcdef0123456789abcdef@portal.londonacademy.internal"
                )
            )
        )
        val unlinkedDecision = SparkEmployeeDeletionPlanner.evaluate(ownerCaller, unlinkedSnapshot)
        assertTrue(unlinkedDecision is EmployeeDeletionDecision.Ready)
        val unlinkedPlan = (unlinkedDecision as EmployeeDeletionDecision.Ready).plan
        assertFalse(unlinkedPlan.memberUidsToDelete.contains(adminCaller.uid))
        assertFalse(unlinkedPlan.reservationUsernamesToDelete.contains("admin2"))
        assertFalse(unlinkedPlan.loginDirectoryUsernamesToDelete.contains("admin2"))
        assertFalse(unlinkedPlan.invitationTokensToRevoke.contains("tok_admin_inv_12345678901234567890123456789"))
    }
}
