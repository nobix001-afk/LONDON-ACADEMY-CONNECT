package com.example

import com.example.data.firebase.CreatedSparkInvitation
import com.example.data.firebase.EMPLOYEE_PROVISIONABLE_ROLES
import com.example.data.firebase.ExistingEmployeeInvitationCoordinator
import com.example.data.firebase.ExistingEmployeeInvitationGateway
import com.example.data.firebase.FirestoreAcademyMember
import com.example.data.firebase.FirestoreAccountInvitation
import com.example.data.firebase.FirestoreSubAdminPermissions
import com.example.data.firebase.LEGACY_BACKFILL_RESERVATION_SENTINEL
import com.example.data.firebase.SPARK_INVITE_STATUS_PENDING
import com.example.data.firebase.SPARK_INVITE_STATUS_REVOKED
import com.example.data.firebase.SPARK_INVITE_TYPE_NEW_ACCOUNT
import com.example.data.firebase.ServerEmployeeLinkState
import com.example.data.firebase.ServerLoginDirectoryState
import com.example.data.firebase.ServerMemberSnapshotState
import com.example.data.firebase.ServerReferencedInvitationState
import com.example.data.firebase.ServerUsernameReservationState
import com.example.data.firebase.SparkInvitationPolicy
import com.example.data.firebase.SparkInvitationResult
import com.example.data.firebase.SparkUsernameConflictCodes
import com.example.data.firebase.SparkUsernameConflictResolver
import com.example.data.firebase.StaleReservationCleanupPlan
import com.example.data.firebase.StaleReservationKind
import com.example.data.firebase.UsernameLinkDecision
import com.example.data.firebase.UsernameLinkInspectionSnapshot
import com.example.data.model.EmployeeAttendanceEntity
import com.example.data.model.EmployeeEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * Phase 15 unit tests verifying safe existing-employee invitation linking (HARSHLA004),
 * stale reservation recovery, active reservation protection, attendance & doc-ID preservation,
 * duplicate prevention, and strict SUB_ADMIN role restrictions.
 */
class Phase15EmployeeInvitationLinkingTest {

    private val nowMillis = 1_780_000_000_000L

    private fun ownerCaller() = FirestoreAcademyMember(
        uid = "uid_owner_main",
        role = "OWNER",
        isActive = true,
        portalUserId = "adminla000",
        email = "nobix001@gmail.com",
        displayName = "Admin Main Account"
    )

    private fun adminCaller() = FirestoreAcademyMember(
        uid = "uid_admin_1",
        role = "ADMIN",
        isActive = true,
        portalUserId = "admin01",
        email = "admin01@internal.londonacademy.local",
        displayName = "Admin One"
    )

    private fun subAdminCaller() = FirestoreAcademyMember(
        uid = "uid_subadmin_1",
        role = "SUB_ADMIN",
        isActive = true,
        portalUserId = "sub01",
        email = "sub01@internal.londonacademy.local",
        displayName = "Sub Admin One",
        permissions = FirestoreSubAdminPermissions(
            canCreateAdmins = false,
            canCreateSubAdmins = false,
            canCreateTeachers = false,
            canCreateStaff = false,
            canCreateStudents = true,
            canEditStudents = true,
            canViewFees = false,
            canMarkAttendance = true
        )
    )

    /**
     * In-memory deterministic Firestore state mirror used to verify end-to-end linking,
     * stale cleanup, doc ID preservation, attendance preservation, and zero duplicate creation.
     */
    private class FakeExistingEmployeeStore(
        private val nowProvider: () -> Long
    ) : ExistingEmployeeInvitationGateway {
        data class StoredEmployee(
            val docId: String,
            val employee: EmployeeEntity
        )

        data class StoredAttendance(
            val id: String,
            val entity: EmployeeAttendanceEntity
        )

        val employees = linkedMapOf<String, StoredEmployee>()
        val attendanceHistory = mutableListOf<StoredAttendance>()
        val members = linkedMapOf<String, ServerMemberSnapshotState>()
        val reservations = linkedMapOf<String, ServerUsernameReservationState>()
        val invitations = linkedMapOf<String, ServerReferencedInvitationState>()
        val loginDirectory = linkedMapOf<String, ServerLoginDirectoryState>()
        var cleanupCallCount = 0
        var lastCleanupPlan: StaleReservationCleanupPlan? = null
        var createdInvitationsCount = 0

        override suspend fun inspectForInvitation(
            normalizedUsername: String,
            targetRole: String,
            explicitEmployeeId: String?,
            explicitEmployeeDocId: String?,
            requireExistingEmployee: Boolean
        ): UsernameLinkInspectionSnapshot {
            val res = reservations[normalizedUsername] ?: ServerUsernameReservationState(exists = false)
            val refInv = if (res.exists && res.status == "RESERVED" && res.invitationToken.isNotBlank() &&
                res.invitationToken != LEGACY_BACKFILL_RESERVATION_SENTINEL
            ) {
                invitations[res.invitationToken]
                    ?: ServerReferencedInvitationState(exists = false, token = res.invitationToken)
            } else {
                ServerReferencedInvitationState(exists = false)
            }
            val resMember = if (res.exists && res.status == "CLAIMED" && res.uid.isNotBlank()) {
                members[res.uid] ?: ServerMemberSnapshotState(exists = false)
            } else {
                ServerMemberSnapshotState(exists = false)
            }
            val dir = loginDirectory[normalizedUsername] ?: ServerLoginDirectoryState(exists = false)
            val matchingMembers = members.values.filter {
                it.exists && SparkInvitationPolicy.normalizePortalUserId(it.portalUserId) == normalizedUsername
            }

            val shouldCheckEmp = requireExistingEmployee ||
                targetRole.trim().uppercase(Locale.ROOT) in EMPLOYEE_PROVISIONABLE_ROLES
            val empState = if (shouldCheckEmp) {
                val cleanEmpId = explicitEmployeeId?.trim().orEmpty()
                val cleanDocId = explicitEmployeeDocId?.trim().orEmpty()
                val normExplicit = SparkInvitationPolicy.normalizePortalUserId(cleanEmpId)
                val matches = employees.values.filter { stored ->
                    val docEmpId = stored.employee.employeeId.trim()
                    val normDocEmpId = SparkInvitationPolicy.normalizePortalUserId(docEmpId)
                    val normDocId = SparkInvitationPolicy.normalizePortalUserId(stored.docId)
                    if (requireExistingEmployee) {
                        (cleanDocId.isNotEmpty() && stored.docId == cleanDocId) ||
                            (cleanEmpId.isNotEmpty() &&
                                (docEmpId.equals(cleanEmpId, ignoreCase = true) ||
                                    stored.docId.equals(cleanEmpId, ignoreCase = true) ||
                                    normDocEmpId == normExplicit ||
                                    normDocId == normExplicit))
                    } else {
                        normDocEmpId == normalizedUsername || normDocId == normalizedUsername
                    }
                }
                when {
                    matches.isEmpty() -> if (requireExistingEmployee) {
                        ServerEmployeeLinkState(exists = false, employeeId = cleanEmpId.ifBlank { cleanDocId })
                    } else null
                    matches.size > 1 -> ServerEmployeeLinkState(
                        exists = true,
                        docId = matches.first().docId,
                        employeeId = cleanEmpId.ifBlank { matches.first().employee.employeeId },
                        duplicateCount = matches.size
                    )
                    else -> {
                        val match = matches.single()
                        val uid = match.employee.authUid.trim()
                        ServerEmployeeLinkState(
                            exists = true,
                            docId = match.docId,
                            employeeId = match.employee.employeeId,
                            authUid = uid,
                            authUidMember = if (uid.isNotBlank()) {
                                members[uid] ?: ServerMemberSnapshotState(exists = false)
                            } else null,
                            duplicateCount = 1
                        )
                    }
                }
            } else {
                null
            }

            return UsernameLinkInspectionSnapshot(
                normalizedUsername = normalizedUsername,
                reservation = res,
                referencedInvitation = refInv,
                reservationMember = resMember,
                loginDirectory = dir,
                matchingMembersByUsername = matchingMembers,
                targetEmployee = empState,
                requireExistingEmployee = requireExistingEmployee
            )
        }

        override suspend fun executeStaleCleanup(
            callerUid: String,
            cleanupPlan: StaleReservationCleanupPlan
        ) {
            cleanupCallCount++
            lastCleanupPlan = cleanupPlan
            cleanupPlan.revokeExpiredInvitationToken?.let { tok ->
                invitations[tok]?.let { existing ->
                    invitations[tok] = existing.copy(status = SPARK_INVITE_STATUS_REVOKED)
                }
            }
            cleanupPlan.deleteReservationUsername?.let { username ->
                reservations.remove(username)
            }
            cleanupPlan.deleteOrphanedLoginDirectoryUsername?.let { username ->
                loginDirectory.remove(username)
            }
            cleanupPlan.clearDanglingEmployeeDocId?.let { docId ->
                employees[docId]?.let { existing ->
                    // Preserves docId, employeeId, profile, and attendance; clears ONLY dangling authUid
                    employees[docId] = existing.copy(employee = existing.employee.copy(authUid = ""))
                }
            }
        }

        override suspend fun commitNewInvitation(
            caller: FirestoreAcademyMember,
            targetRole: String,
            normalizedUsername: String,
            displayName: String,
            linkedEntityType: String?,
            linkedEntityId: String?
        ): CreatedSparkInvitation {
            createdInvitationsCount++
            val token = "tok_${createdInvitationsCount}_" + "a".repeat(48)
            val now = nowProvider()
            val expiresAt = SparkInvitationPolicy.computeExpiryMillis(now)
            val email = "u.${normalizedUsername}.nonce01@internal.londonacademy.local"
            val permissions = SparkInvitationPolicy.defaultPermissionsForRole(targetRole)
            invitations[token] = ServerReferencedInvitationState(
                exists = true,
                token = token,
                status = SPARK_INVITE_STATUS_PENDING,
                expiresAtMillis = expiresAt,
                role = targetRole,
                linkedEntityType = linkedEntityType,
                linkedEntityId = linkedEntityId
            )
            reservations[normalizedUsername] = ServerUsernameReservationState(
                exists = true,
                status = "RESERVED",
                invitationToken = token,
                uid = "",
                role = targetRole,
                linkedEntityType = linkedEntityType,
                linkedEntityId = linkedEntityId
            )
            val inv = FirestoreAccountInvitation(
                token = token,
                inviteType = SPARK_INVITE_TYPE_NEW_ACCOUNT,
                status = SPARK_INVITE_STATUS_PENDING,
                portalUserId = normalizedUsername,
                authEmail = email,
                displayName = displayName,
                role = targetRole,
                permissions = permissions,
                linkedEntityType = linkedEntityType,
                linkedEntityId = linkedEntityId,
                createdByUid = caller.uid,
                createdByRole = caller.role,
                createdAtMillis = now,
                expiresAtMillis = expiresAt,
                updatedAtMillis = now
            )
            return CreatedSparkInvitation(
                invitation = inv,
                invitationUrl = SparkInvitationPolicy.buildTokenOnlyInvitationUrl(token)
            )
        }
    }

    private fun seedHarshEmployee(store: FakeExistingEmployeeStore, docId: String = "HARSHLA004", authUid: String = "") {
        val harsh = EmployeeEntity(
            employeeId = "HARSHLA004",
            authUid = authUid,
            name = "Harsh Kumar",
            contactNo = "9876543210",
            email = "",
            department = "Operations",
            branchName = "Main Campus (Delhi)",
            dateOfJoining = "2025-02-01",
            canManageStudents = true,
            canViewFees = false,
            canMarkAttendance = true
        )
        store.employees[docId] = FakeExistingEmployeeStore.StoredEmployee(docId = docId, employee = harsh)
        store.attendanceHistory += FakeExistingEmployeeStore.StoredAttendance(
            id = "HARSHLA004_2026-04-01",
            entity = EmployeeAttendanceEntity(
                employeeId = "HARSHLA004",
                employeeName = "Harsh Kumar",
                department = "Operations",
                date = "2026-04-01",
                time = "09:05:00",
                status = "PRESENT",
                latitude = 28.6139,
                longitude = 77.2090,
                distanceMeters = 12.0
            )
        )
        store.attendanceHistory += FakeExistingEmployeeStore.StoredAttendance(
            id = "HARSHLA004_2026-04-02",
            entity = EmployeeAttendanceEntity(
                employeeId = "HARSHLA004",
                employeeName = "Harsh Kumar",
                department = "Operations",
                date = "2026-04-02",
                time = "09:02:00",
                status = "PRESENT",
                latitude = 28.6139,
                longitude = 77.2090,
                distanceMeters = 10.5
            )
        )
    }

    // -------------------------------------------------------------------------
    // Scenario 1, 2, 3 & 6:
    // Existing employee HARSHLA004 with no Auth account receives invitation;
    // existing doc ID & attendance history remain completely unchanged;
    // ZERO duplicate employee documents created.
    // -------------------------------------------------------------------------
    @Test
    fun existingEmployeeHarshla004_receivesLinkedInvitation_preservesDocIdAttendanceAndNoDuplicates() = runBlocking {
        val store = FakeExistingEmployeeStore { nowMillis }
        // Even if Firestore doc ID is a non-standard/lowercase legacy ID, resolver finds and preserves it!
        val existingDocId = "emp_legacy_harshla004"
        seedHarshEmployee(store, docId = existingDocId, authUid = "")
        val attendanceBefore = store.attendanceHistory.toList()
        val employeeBefore = store.employees[existingDocId]!!.employee

        val coordinator = ExistingEmployeeInvitationCoordinator(store) { nowMillis }
        val result = coordinator.createOrRecoverInvitation(
            caller = ownerCaller(),
            targetRole = "SUB_ADMIN",
            rawPortalUserId = "HARSHLA004",
            rawDisplayName = employeeBefore.name,
            linkedEntityType = "EMPLOYEE",
            linkedEntityId = "HARSHLA004", // sanitized candidate differs from actual Firestore docId
            explicitEmployeeId = employeeBefore.employeeId,
            recoverStaleReservation = false
        )

        assertTrue("Expected Success, got $result", result is SparkInvitationResult.Success)
        val created = (result as SparkInvitationResult.Success).data
        assertEquals("harshla004", created.invitation.portalUserId)
        assertEquals("SUB_ADMIN", created.invitation.role)
        assertEquals("EMPLOYEE", created.invitation.linkedEntityType)
        assertEquals(
            "Must preserve exact existing Firestore employee doc ID",
            existingDocId,
            created.invitation.linkedEntityId
        )
        assertEquals("Must never create duplicate employee docs", 1, store.employees.size)
        assertEquals(employeeBefore, store.employees[existingDocId]!!.employee)
        assertEquals("Attendance history must remain untouched", attendanceBefore, store.attendanceHistory)
        assertEquals(0, store.cleanupCallCount)
    }

    @Test
    fun membersTabEmployeeRoleInvitation_autoLinksExistingEmployeeHarshla004WithoutDuplicates() = runBlocking {
        val store = FakeExistingEmployeeStore { nowMillis }
        seedHarshEmployee(store, docId = "HARSHLA004", authUid = "")
        val attendanceBefore = store.attendanceHistory.toList()

        val coordinator = ExistingEmployeeInvitationCoordinator(store) { nowMillis }
        // Admin enters HARSHLA004 from the Members tab (no explicit linkedEntityId passed)
        val result = coordinator.createOrRecoverInvitation(
            caller = adminCaller(),
            targetRole = "TEACHER",
            rawPortalUserId = "HARSHLA004",
            rawDisplayName = "Harsh Kumar",
            linkedEntityType = null,
            linkedEntityId = null,
            explicitEmployeeId = null,
            recoverStaleReservation = false
        )

        assertTrue("Expected Success, got $result", result is SparkInvitationResult.Success)
        val created = (result as SparkInvitationResult.Success).data
        assertEquals("EMPLOYEE", created.invitation.linkedEntityType)
        assertEquals("HARSHLA004", created.invitation.linkedEntityId)
        assertEquals("TEACHER", created.invitation.role)
        assertEquals(1, store.employees.size)
        assertEquals(attendanceBefore, store.attendanceHistory)
    }

    // -------------------------------------------------------------------------
    // Scenario 4: Safe Stale Reservation Recovery (expired, revoked leftover,
    // orphaned RESERVED, orphaned CLAIMED + login_directory, dangling authUid)
    // -------------------------------------------------------------------------
    @Test
    fun expiredInvitationForHarshla004_blocksWithoutFlag_thenSafelyRecoversWhenConfirmed() = runBlocking {
        val store = FakeExistingEmployeeStore { nowMillis }
        seedHarshEmployee(store, docId = "HARSHLA004", authUid = "")
        val attendanceBefore = store.attendanceHistory.toList()

        val expiredToken = "expired_tok_" + "e".repeat(40)
        store.invitations[expiredToken] = ServerReferencedInvitationState(
            exists = true,
            token = expiredToken,
            status = SPARK_INVITE_STATUS_PENDING,
            expiresAtMillis = nowMillis - 60_000L, // expired 1 min ago
            role = "STAFF"
        )
        store.reservations["harshla004"] = ServerUsernameReservationState(
            exists = true,
            status = "RESERVED",
            invitationToken = expiredToken,
            role = "STAFF"
        )

        val coordinator = ExistingEmployeeInvitationCoordinator(store) { nowMillis }

        // Step A: Without explicit recovery confirmation -> reports STALE_RESERVATION_RECOVERABLE without mutating
        val dryRun = coordinator.createOrRecoverInvitation(
            caller = ownerCaller(),
            targetRole = "SUB_ADMIN",
            rawPortalUserId = "HARSHLA004",
            rawDisplayName = "Harsh Kumar",
            linkedEntityType = "EMPLOYEE",
            linkedEntityId = "HARSHLA004",
            explicitEmployeeId = "HARSHLA004",
            recoverStaleReservation = false
        )
        assertTrue(dryRun is SparkInvitationResult.Error)
        assertEquals(
            SparkUsernameConflictCodes.STALE_RESERVATION_RECOVERABLE,
            (dryRun as SparkInvitationResult.Error).code
        )
        assertEquals(0, store.cleanupCallCount)
        assertEquals(SPARK_INVITE_STATUS_PENDING, store.invitations[expiredToken]?.status)

        // Step B: With explicit OWNER/ADMIN recovery confirmation -> revokes expired invite, deletes stale reservation, creates linked invite
        val recovered = coordinator.createOrRecoverInvitation(
            caller = ownerCaller(),
            targetRole = "SUB_ADMIN",
            rawPortalUserId = "HARSHLA004",
            rawDisplayName = "Harsh Kumar",
            linkedEntityType = "EMPLOYEE",
            linkedEntityId = "HARSHLA004",
            explicitEmployeeId = "HARSHLA004",
            recoverStaleReservation = true
        )
        assertTrue("Expected Success, got $recovered", recovered is SparkInvitationResult.Success)
        assertEquals(1, store.cleanupCallCount)
        assertEquals(expiredToken, store.lastCleanupPlan?.revokeExpiredInvitationToken)
        assertEquals("harshla004", store.lastCleanupPlan?.deleteReservationUsername)
        assertEquals(SPARK_INVITE_STATUS_REVOKED, store.invitations[expiredToken]?.status)
        assertEquals("HARSHLA004", (recovered as SparkInvitationResult.Success).data.invitation.linkedEntityId)
        assertEquals(1, store.employees.size)
        assertEquals(attendanceBefore, store.attendanceHistory)
    }

    @Test
    fun revokedLeftoverAndOrphanedReservations_recoverSafelyWithoutModifyingEmployeeHistory() = runBlocking {
        val store = FakeExistingEmployeeStore { nowMillis }
        seedHarshEmployee(store, docId = "HARSHLA004", authUid = "")
        val attendanceBefore = store.attendanceHistory.toList()
        val coordinator = ExistingEmployeeInvitationCoordinator(store) { nowMillis }

        // Case 1: Leftover reservation pointing to an already-REVOKED invitation
        val revokedToken = "revoked_tok_" + "r".repeat(40)
        store.invitations[revokedToken] = ServerReferencedInvitationState(
            exists = true,
            token = revokedToken,
            status = SPARK_INVITE_STATUS_REVOKED,
            expiresAtMillis = nowMillis + 3600_000L,
            role = "TEACHER"
        )
        store.reservations["harshla004"] = ServerUsernameReservationState(
            exists = true,
            status = "RESERVED",
            invitationToken = revokedToken,
            role = "TEACHER"
        )

        val res1 = coordinator.createOrRecoverInvitation(
            caller = adminCaller(),
            targetRole = "TEACHER",
            rawPortalUserId = "HARSHLA004",
            rawDisplayName = "Harsh Kumar",
            linkedEntityType = "EMPLOYEE",
            linkedEntityId = "HARSHLA004",
            explicitEmployeeId = "HARSHLA004",
            recoverStaleReservation = true
        )
        assertTrue(res1 is SparkInvitationResult.Success)
        assertNull("Already revoked invite does not need re-revocation", store.lastCleanupPlan?.revokeExpiredInvitationToken)
        assertEquals("harshla004", store.lastCleanupPlan?.deleteReservationUsername)

        // Case 2: Orphaned RESERVED reservation (missing invitation document)
        store.reservations["harshla004"] = ServerUsernameReservationState(
            exists = true,
            status = "RESERVED",
            invitationToken = "missing_token_" + "m".repeat(40),
            role = "STAFF"
        )
        val res2 = coordinator.createOrRecoverInvitation(
            caller = ownerCaller(),
            targetRole = "STAFF",
            rawPortalUserId = "HARSHLA004",
            rawDisplayName = "Harsh Kumar",
            linkedEntityType = "EMPLOYEE",
            linkedEntityId = "HARSHLA004",
            explicitEmployeeId = "HARSHLA004",
            recoverStaleReservation = true
        )
        assertTrue(res2 is SparkInvitationResult.Success)

        // Case 3: Orphaned CLAIMED reservation (member deleted) + orphaned login_directory + dangling employee authUid
        val deletedUid = "uid_deleted_old_harsh"
        store.employees["HARSHLA004"] = store.employees["HARSHLA004"]!!.copy(
            employee = store.employees["HARSHLA004"]!!.employee.copy(authUid = deletedUid)
        )
        store.reservations["harshla004"] = ServerUsernameReservationState(
            exists = true,
            status = "CLAIMED",
            uid = deletedUid,
            role = "SUB_ADMIN"
        )
        store.loginDirectory["harshla004"] = ServerLoginDirectoryState(
            exists = true,
            status = "ACTIVE",
            authEmail = "u.harshla004.old@internal.londonacademy.local"
        )

        val res3 = coordinator.createOrRecoverInvitation(
            caller = ownerCaller(),
            targetRole = "SUB_ADMIN",
            rawPortalUserId = "HARSHLA004",
            rawDisplayName = "Harsh Kumar",
            linkedEntityType = "EMPLOYEE",
            linkedEntityId = "HARSHLA004",
            explicitEmployeeId = "HARSHLA004",
            recoverStaleReservation = true
        )
        assertTrue("Expected safe orphan recovery, got $res3", res3 is SparkInvitationResult.Success)
        assertEquals("harshla004", store.lastCleanupPlan?.deleteReservationUsername)
        assertEquals("harshla004", store.lastCleanupPlan?.deleteOrphanedLoginDirectoryUsername)
        assertEquals("HARSHLA004", store.lastCleanupPlan?.clearDanglingEmployeeDocId)
        assertFalse("Orphaned login_directory must be removed", store.loginDirectory.containsKey("harshla004"))
        assertEquals("", store.employees["HARSHLA004"]!!.employee.authUid)
        assertEquals(1, store.employees.size)
        assertEquals(attendanceBefore, store.attendanceHistory)
    }

    // -------------------------------------------------------------------------
    // Scenario 5: Active reservation / active member / legacy reservation / linked employee
    // CANNOT be stolen even when recoverStaleReservation = true
    // -------------------------------------------------------------------------
    @Test
    fun activePendingInvitation_cannotBeStolenEvenWithRecoverFlag() = runBlocking {
        val store = FakeExistingEmployeeStore { nowMillis }
        seedHarshEmployee(store, docId = "HARSHLA004", authUid = "")

        val activeToken = "active_tok_" + "f".repeat(40)
        store.invitations[activeToken] = ServerReferencedInvitationState(
            exists = true,
            token = activeToken,
            status = SPARK_INVITE_STATUS_PENDING,
            expiresAtMillis = nowMillis + 24 * 3600_000L, // still valid
            role = "TEACHER"
        )
        store.reservations["harshla004"] = ServerUsernameReservationState(
            exists = true,
            status = "RESERVED",
            invitationToken = activeToken,
            role = "TEACHER"
        )

        val coordinator = ExistingEmployeeInvitationCoordinator(store) { nowMillis }
        val result = coordinator.createOrRecoverInvitation(
            caller = ownerCaller(),
            targetRole = "SUB_ADMIN",
            rawPortalUserId = "HARSHLA004",
            rawDisplayName = "Harsh Kumar",
            linkedEntityType = "EMPLOYEE",
            linkedEntityId = "HARSHLA004",
            explicitEmployeeId = "HARSHLA004",
            recoverStaleReservation = true
        )

        assertTrue(result is SparkInvitationResult.Error)
        assertEquals(SparkUsernameConflictCodes.ACTIVE_INVITATION_EXISTS, (result as SparkInvitationResult.Error).code)
        assertEquals("Must NEVER clean up an active invitation", 0, store.cleanupCallCount)
        assertEquals(activeToken, store.reservations["harshla004"]?.invitationToken)
    }

    @Test
    fun activeClaimedOrLegacyReservationOrLinkedEmployee_cannotBeStolenEvenWithRecoverFlag() = runBlocking {
        val store = FakeExistingEmployeeStore { nowMillis }
        seedHarshEmployee(store, docId = "HARSHLA004", authUid = "")
        val coordinator = ExistingEmployeeInvitationCoordinator(store) { nowMillis }

        // A. Active CLAIMED member reservation (another user owns harshla004)
        val otherUid = "uid_active_other_user"
        store.members[otherUid] = ServerMemberSnapshotState(
            exists = true,
            uid = otherUid,
            role = "TEACHER",
            portalUserId = "harshla004",
            isActive = true,
            accountStatus = "ACTIVE"
        )
        store.reservations["harshla004"] = ServerUsernameReservationState(
            exists = true,
            status = "CLAIMED",
            uid = otherUid,
            role = "TEACHER"
        )

        val blockedActive = coordinator.createOrRecoverInvitation(
            caller = ownerCaller(),
            targetRole = "SUB_ADMIN",
            rawPortalUserId = "HARSHLA004",
            rawDisplayName = "Harsh Kumar",
            linkedEntityType = "EMPLOYEE",
            linkedEntityId = "HARSHLA004",
            explicitEmployeeId = "HARSHLA004",
            recoverStaleReservation = true
        )
        assertTrue(blockedActive is SparkInvitationResult.Error)
        assertEquals(SparkUsernameConflictCodes.EXISTING_MEMBER_ACCOUNT, (blockedActive as SparkInvitationResult.Error).code)
        assertEquals(0, store.cleanupCallCount)

        // B. Legacy backfill reservation for an existing member
        val legacySnapshot = UsernameLinkInspectionSnapshot(
            normalizedUsername = "harshla004",
            reservation = ServerUsernameReservationState(
                exists = true,
                status = "CLAIMED",
                invitationToken = LEGACY_BACKFILL_RESERVATION_SENTINEL,
                uid = otherUid,
                role = "STAFF"
            ),
            reservationMember = ServerMemberSnapshotState(
                exists = true,
                uid = otherUid,
                role = "STAFF",
                portalUserId = "harshla004_legacy",
                isActive = true
            )
        )
        val legacyDecision = SparkUsernameConflictResolver.evaluate(
            caller = ownerCaller(),
            targetRole = "SUB_ADMIN",
            snapshot = legacySnapshot,
            nowMillis = nowMillis
        )
        assertTrue(legacyDecision is UsernameLinkDecision.BlockedConflict)
        assertEquals(
            SparkUsernameConflictCodes.LEGACY_RESERVATION_ACTIVE,
            (legacyDecision as UsernameLinkDecision.BlockedConflict).code
        )

        // C. Existing employee already linked to an active Auth UID
        val linkedEmpUid = "uid_existing_harsh_auth"
        store.members.clear()
        store.reservations.clear()
        store.members[linkedEmpUid] = ServerMemberSnapshotState(
            exists = true,
            uid = linkedEmpUid,
            role = "SUB_ADMIN",
            portalUserId = "harsh_other",
            isActive = true
        )
        store.employees["HARSHLA004"] = store.employees["HARSHLA004"]!!.copy(
            employee = store.employees["HARSHLA004"]!!.employee.copy(authUid = linkedEmpUid)
        )
        val blockedLinked = coordinator.createOrRecoverInvitation(
            caller = ownerCaller(),
            targetRole = "SUB_ADMIN",
            rawPortalUserId = "HARSHLA004",
            rawDisplayName = "Harsh Kumar",
            linkedEntityType = "EMPLOYEE",
            linkedEntityId = "HARSHLA004",
            explicitEmployeeId = "HARSHLA004",
            recoverStaleReservation = true
        )
        assertTrue(blockedLinked is SparkInvitationResult.Error)
        assertEquals(SparkUsernameConflictCodes.EMPLOYEE_ALREADY_LINKED, (blockedLinked as SparkInvitationResult.Error).code)
        assertEquals(0, store.cleanupCallCount)
    }

    // -------------------------------------------------------------------------
    // Scenario 6: Duplicate employee conflict & missing employee detection
    // -------------------------------------------------------------------------
    @Test
    fun duplicateEmployeeRecordsAndMissingEmployee_areBlockedWithoutCreatingDuplicates() = runBlocking {
        val store = FakeExistingEmployeeStore { nowMillis }
        val coordinator = ExistingEmployeeInvitationCoordinator(store) { nowMillis }

        // Missing employee
        val missingRes = coordinator.createOrRecoverInvitation(
            caller = ownerCaller(),
            targetRole = "SUB_ADMIN",
            rawPortalUserId = "HARSHLA004",
            rawDisplayName = "Harsh Kumar",
            linkedEntityType = "EMPLOYEE",
            linkedEntityId = "HARSHLA004",
            explicitEmployeeId = "HARSHLA004",
            recoverStaleReservation = false
        )
        assertTrue(missingRes is SparkInvitationResult.Error)
        assertEquals(SparkUsernameConflictCodes.EMPLOYEE_NOT_FOUND, (missingRes as SparkInvitationResult.Error).code)
        assertEquals(0, store.employees.size)

        // Duplicate employees matching HARSHLA004 -> blocked cleanly
        seedHarshEmployee(store, docId = "HARSHLA004", authUid = "")
        seedHarshEmployee(store, docId = "harshla004", authUid = "")
        val dupRes = coordinator.createOrRecoverInvitation(
            caller = ownerCaller(),
            targetRole = "SUB_ADMIN",
            rawPortalUserId = "HARSHLA004",
            rawDisplayName = "Harsh Kumar",
            linkedEntityType = "EMPLOYEE",
            linkedEntityId = "HARSHLA004",
            explicitEmployeeId = "HARSHLA004",
            recoverStaleReservation = false
        )
        assertTrue(dupRes is SparkInvitationResult.Error)
        assertEquals(SparkUsernameConflictCodes.DUPLICATE_EMPLOYEE_CONFLICT, (dupRes as SparkInvitationResult.Error).code)
        assertEquals(0, store.createdInvitationsCount)
    }

    // -------------------------------------------------------------------------
    // Scenario 7: SUB_ADMIN cannot create employee-role invitations, cannot link
    // EMPLOYEE records, cannot recover stale reservations; department never infers role.
    // -------------------------------------------------------------------------
    @Test
    fun subAdminCannotCreateEmployeeInvitationsOrRecoverStaleReservations_andDepartmentNeverInfersRole() = runBlocking {
        val store = FakeExistingEmployeeStore { nowMillis }
        seedHarshEmployee(store, docId = "HARSHLA004", authUid = "")
        val coordinator = ExistingEmployeeInvitationCoordinator(store) { nowMillis }
        val subAdmin = subAdminCaller()

        for (forbiddenRole in listOf("OWNER", "ADMIN", "SUB_ADMIN", "TEACHER", "STAFF")) {
            val res = coordinator.createOrRecoverInvitation(
                caller = subAdmin,
                targetRole = forbiddenRole,
                rawPortalUserId = "HARSHLA004",
                rawDisplayName = "Harsh Kumar",
                linkedEntityType = "EMPLOYEE",
                linkedEntityId = "HARSHLA004",
                explicitEmployeeId = "HARSHLA004",
                recoverStaleReservation = true
            )
            assertTrue("SUB_ADMIN must be blocked for $forbiddenRole", res is SparkInvitationResult.Error)
            assertEquals(SparkUsernameConflictCodes.PERMISSION_DENIED, (res as SparkInvitationResult.Error).code)
        }

        // SUB_ADMIN cannot link EMPLOYEE even when passing targetRole = STUDENT
        val empLinkAttempt = coordinator.createOrRecoverInvitation(
            caller = subAdmin,
            targetRole = "STUDENT",
            rawPortalUserId = "stu_harsh_01",
            rawDisplayName = "Harsh Student",
            linkedEntityType = "EMPLOYEE",
            linkedEntityId = "HARSHLA004",
            explicitEmployeeId = "HARSHLA004",
            recoverStaleReservation = false
        )
        assertTrue(empLinkAttempt is SparkInvitationResult.Error)
        assertEquals(0, store.createdInvitationsCount)

        // SUB_ADMIN cannot recover stale STUDENT reservation
        val staleStudentDecision = SparkUsernameConflictResolver.evaluate(
            caller = subAdmin,
            targetRole = "STUDENT",
            snapshot = UsernameLinkInspectionSnapshot(
                normalizedUsername = "stu_stale01",
                reservation = ServerUsernameReservationState(
                    exists = true,
                    status = "RESERVED",
                    invitationToken = "missing_tok"
                ),
                referencedInvitation = ServerReferencedInvitationState(exists = false)
            ),
            nowMillis = nowMillis
        )
        assertTrue(staleStudentDecision is UsernameLinkDecision.BlockedConflict)
        assertEquals(
            SparkUsernameConflictCodes.PERMISSION_DENIED,
            (staleStudentDecision as UsernameLinkDecision.BlockedConflict).code
        )

        // Explicit role selection policy: EMPLOYEE_PROVISIONABLE_ROLES requires explicit choice and
        // department value (e.g., "Sub-Admin" or "Operations") is never a valid automatic role mapping.
        assertEquals(listOf("SUB_ADMIN", "TEACHER", "STAFF"), EMPLOYEE_PROVISIONABLE_ROLES)
        val empWithSubAdminDept = store.employees["HARSHLA004"]!!.employee.copy(department = "Sub-Admin")
        assertFalse(
            "SUB_ADMIN must still be denied provisioning even if employee department says Sub-Admin",
            subAdmin.canProvisionEmployeeLogin(empWithSubAdminDept)
        )
        assertTrue(
            "Explicit OWNER/ADMIN provisioning requires caller to pass explicit valid role",
            SparkUsernameConflictResolver.evaluate(
                caller = ownerCaller(),
                targetRole = empWithSubAdminDept.department, // invalid role string "Sub-Admin"
                snapshot = UsernameLinkInspectionSnapshot(normalizedUsername = "harshla004"),
                nowMillis = nowMillis
            ) is UsernameLinkDecision.BlockedConflict
        )
        assertNotNull(StaleReservationKind.EXPIRED_INVITATION)
    }
}
