package com.example

import com.example.data.firebase.ExistingUsernameReservationSnapshot
import com.example.data.firebase.FirestoreAcademyMember
import com.example.data.firebase.LEGACY_BACKFILL_RESERVATION_SENTINEL
import com.example.data.firebase.LegacyUsernameBackfillPlanner
import com.example.data.firebase.OperationType
import com.example.data.firebase.PERMANENT_OWNER_EMAIL
import com.example.data.firebase.PERMANENT_OWNER_USERNAME
import com.example.data.firebase.SecurityLogSanitizer
import com.example.data.firebase.SparkInvitationPolicy
import com.example.data.firebase.buildSanitizedFirestoreErrorReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 5 Regression Tests covering all 3 High-Risk Security Blockers:
 * - Blocker 1: Spark-compatible member lifecycle, recovery permissions, linked ID validation
 * - Blocker 2: Owner-only legacy username reservation backfill planner & conflict protection
 * - Blocker 3: Strict redaction of synthetic Auth emails, invitation tokens, OOB codes, keys, and passwords
 */
class Phase5SecurityBlockersTest {

    private val ownerMember = FirestoreAcademyMember(
        uid = "uid_owner_001",
        role = "OWNER",
        isActive = true,
        email = PERMANENT_OWNER_EMAIL,
        portalUserId = PERMANENT_OWNER_USERNAME,
        displayName = "Admin Main Account"
    )

    private val adminMember = FirestoreAcademyMember(
        uid = "uid_admin_001",
        role = "ADMIN",
        isActive = true,
        email = "admin01.0123456789abcdef0123456789abcdef@portal.londonacademy.internal",
        portalUserId = "admin01",
        displayName = "Secondary Admin"
    )

    private val subAdminMember = FirestoreAcademyMember(
        uid = "uid_subadmin_001",
        role = "SUB_ADMIN",
        isActive = true,
        email = "harshla004.0123456789abcdef0123456789abcdef@portal.londonacademy.internal",
        portalUserId = "harshla004",
        displayName = "Harsh Sharma",
        linkedEntityType = "EMPLOYEE",
        linkedEntityId = "HARSHLA004"
    )

    // =========================================================================
    // BLOCKER 3 — ZERO SYNTHETIC AUTH EMAIL / SECRET / TOKEN LEAKAGE IN LOGS
    // =========================================================================

    @Test
    fun blocker3_firestoreErrorReportNeverIncludesSyntheticEmailOrInvitationToken() {
        val syntheticEmail = "harshla004.abcdef0123456789abcdef0123456789@portal.londonacademy.internal"
        val secretToken = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-AbCdE"
        val resetUrl = "https://gen-lang-client-0052716563.firebaseapp.com/__/auth/action?mode=resetPassword&oobCode=SENSITIVE_OOB_CODE_777"
        val rawPath = "/academy/main/account_invitations/$secretToken"

        val thrown = RuntimeException(
            "PERMISSION_DENIED for $syntheticEmail on $rawPath link=https://gen-lang-client-0052716563.web.app/activate#t=$secretToken reset=$resetUrl"
        )

        val report = buildSanitizedFirestoreErrorReport(
            exception = thrown,
            operationType = OperationType.WRITE,
            path = rawPath,
            userId = "uid_harsh_001",
            userEmail = syntheticEmail,
            emailVerified = false,
            providerIds = listOf("password")
        )

        assertFalse("Synthetic Auth email must NEVER appear in Firestore error log", report.contains(syntheticEmail))
        assertFalse("Synthetic email domain must NEVER appear in Firestore error log", report.contains("portal.londonacademy.internal"))
        assertFalse("Invitation token must NEVER appear in Firestore error log", report.contains(secretToken))
        assertFalse("OOB reset code must NEVER appear in Firestore error log", report.contains("SENSITIVE_OOB_CODE_777"))
        assertFalse("Reset URL must NEVER appear in Firestore error log", report.contains("/__/auth/action"))
        // Safe diagnostic metadata MUST still be retained
        assertTrue("Operation type must remain for diagnostics", report.contains("\"operationType\":\"write\""))
        assertTrue("Safe UID must remain for diagnostics", report.contains("\"userId\":\"uid_harsh_001\""))
        assertTrue("Synthetic account boolean flag should aid debugging safely", report.contains("\"isSyntheticAuthAccount\":true"))
        assertTrue("Sanitized collection path must remain", report.contains("account_invitations/[REDACTED_TOKEN]"))
    }

    @Test
    fun blocker3_securityLogSanitizerStripsAllSensitiveArtifacts() {
        val synthetic1 = "student01.11223344556677889900aabbccddeeff@portal.londonacademy.internal"
        val synthetic2 = "legacyuser@academy.local"
        val token = "XyZ9876543210_-AbCdEfGhIjKlMnOpQrStUvWxYz01"
        val apiKey = "AIzaSyTestFakeKey12345678901234567890123456"
        val jwt = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c"
        val userPass = "MyPersonalSecret2026!"

        val dirty = "Auth error email=$synthetic1 alt=$synthetic2 url=https://gen-lang-client-0052716563.web.app/activate#t=$token " +
            "doc=academy/main/account_invitations/$token key=$apiKey bearer=Bearer $jwt password=$userPass"

        val cleaned = SecurityLogSanitizer.sanitizeMessage(dirty, explicitSecrets = listOf(userPass))

        assertFalse(cleaned.contains(synthetic1))
        assertFalse(cleaned.contains(synthetic2))
        assertFalse(cleaned.contains("portal.londonacademy.internal"))
        assertFalse(cleaned.contains("academy.local"))
        assertFalse(cleaned.contains(token))
        assertFalse(cleaned.contains(apiKey))
        assertFalse(cleaned.contains(jwt))
        assertFalse(cleaned.contains(userPass))
        assertTrue(cleaned.contains("[REDACTED_AUTH_EMAIL]"))
        assertTrue(cleaned.contains("[REDACTED_TOKEN]"))
        assertTrue(cleaned.contains("[REDACTED]"))
    }

    @Test
    fun blocker3_sanitizeThrowableSummaryPreservesErrorTypeWithoutLeakingEmailOrToken() {
        val synthetic = "teacher99.aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa@portal.londonacademy.internal"
        val token = "0123456789abcdef0123456789abcdef0123456789a"
        val ex = IllegalStateException("Failed for $synthetic at account_invitations/$token")

        val summary = SecurityLogSanitizer.sanitizeThrowableSummary(ex)
        assertTrue(summary.contains("IllegalStateException"))
        assertFalse(summary.contains(synthetic))
        assertFalse(summary.contains(token))
    }

    // =========================================================================
    // BLOCKER 2 — OWNER-ONLY LEGACY USERNAME BACKFILL PLANNER
    // =========================================================================

    @Test(expected = IllegalArgumentException::class)
    fun blocker2_adminCannotRunLegacyBackfillPlanner() {
        LegacyUsernameBackfillPlanner.plan(
            caller = adminMember,
            members = listOf(subAdminMember),
            existingReservations = emptyMap(),
            existingLoginDirectoryUsernames = emptySet()
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun blocker2_subAdminCannotRunLegacyBackfillPlanner() {
        LegacyUsernameBackfillPlanner.plan(
            caller = subAdminMember,
            members = listOf(subAdminMember),
            existingReservations = emptyMap(),
            existingLoginDirectoryUsernames = emptySet()
        )
    }

    @Test
    fun blocker2_ownerPlannerIsIdempotentPreservesRolesAndNeverOverwritesConflicts() {
        val legacyStaff = FirestoreAcademyMember(
            uid = "uid_legacy_staff",
            role = "STAFF",
            isActive = true,
            email = "LegacyStaff01@academy.local",
            portalUserId = "  LegacyStaff01  ",
            displayName = "Legacy Staff",
            linkedEntityType = "EMPLOYEE",
            linkedEntityId = "EMP_001"
        )
        val alreadyBackfilled = FirestoreAcademyMember(
            uid = "uid_done",
            role = "TEACHER",
            isActive = true,
            email = "done01@academy.local",
            portalUserId = "done01",
            displayName = "Already Reserved"
        )
        val supersededOld = FirestoreAcademyMember(
            uid = "uid_old_sup",
            role = "STUDENT",
            isActive = false,
            accountStatus = "SUPERSEDED",
            supersededByUid = "uid_new_sup",
            portalUserId = "superseded01"
        )
        val conflictClaimedOtherUid = FirestoreAcademyMember(
            uid = "uid_legacy_conflict",
            role = "STUDENT",
            isActive = true,
            portalUserId = "taken01"
        )
        val conflictPending = FirestoreAcademyMember(
            uid = "uid_legacy_pending",
            role = "TEACHER",
            isActive = true,
            portalUserId = "pending01"
        )
        val conflictDir = FirestoreAcademyMember(
            uid = "uid_legacy_dir",
            role = "STUDENT",
            isActive = true,
            portalUserId = "hasdir01"
        )
        val dup1 = FirestoreAcademyMember(
            uid = "uid_dup_1",
            role = "STAFF",
            isActive = true,
            portalUserId = "dupuser01"
        )
        val dup2 = FirestoreAcademyMember(
            uid = "uid_dup_2",
            role = "STUDENT",
            isActive = true,
            portalUserId = "DUPUSER01"
        )
        val reservedOwnerAlias = FirestoreAcademyMember(
            uid = "uid_bad_alias",
            role = "ADMIN",
            isActive = true,
            portalUserId = "ownerla000"
        )

        val existingReservations = mapOf(
            "done01" to ExistingUsernameReservationSnapshot("done01", "CLAIMED", "uid_done", "TEACHER"),
            "taken01" to ExistingUsernameReservationSnapshot("taken01", "CLAIMED", "uid_someone_else", "STUDENT"),
            "pending01" to ExistingUsernameReservationSnapshot("pending01", "RESERVED", null, "STUDENT")
        )

        val plan = LegacyUsernameBackfillPlanner.plan(
            caller = ownerMember,
            members = listOf(
                ownerMember,
                reservedOwnerAlias,
                legacyStaff,
                alreadyBackfilled,
                supersededOld,
                conflictClaimedOtherUid,
                conflictPending,
                conflictDir,
                dup1,
                dup2
            ),
            existingReservations = existingReservations,
            existingLoginDirectoryUsernames = setOf("hasdir01")
        )

        // Only legacyStaff should be scheduled for creation (with normalized lowercase username & exact authoritative role)
        assertEquals(1, plan.toCreate.size)
        val candidate = plan.toCreate.single()
        assertEquals("legacystaff01", candidate.portalUserId)
        assertEquals("uid_legacy_staff", candidate.uid)
        assertEquals("STAFF", candidate.role)
        assertEquals("EMPLOYEE", candidate.linkedEntityType)
        assertEquals("EMP_001", candidate.linkedEntityId)

        // Idempotent skip for already reserved matching UID
        assertEquals(listOf("done01"), plan.alreadyReserved)
        // Owner + reserved owner alias skipped
        assertEquals(2, plan.skippedOwner.size)
        // Superseded member skipped
        assertEquals(listOf("superseded01"), plan.skippedSuperseded)
        // Conflicts detected WITHOUT overwriting: taken01, pending01, hasdir01, dup1, dup2 = 5 conflicts
        assertEquals(5, plan.conflicts.size)

        // Payload matches Phase 5 Firestore rule schema exactly
        val payload = LegacyUsernameBackfillPlanner.buildLegacyReservationPayload(candidate, ownerMember.uid)
        assertEquals("legacystaff01", payload["portalUserId"])
        assertEquals("CLAIMED", payload["status"])
        assertEquals("STAFF", payload["role"])
        assertEquals(LEGACY_BACKFILL_RESERVATION_SENTINEL, payload["invitationToken"])
        assertEquals("uid_legacy_staff", payload["uid"])
        assertNull(payload["previousUid"])
        assertNull(payload["activeAuthEmail"])
        assertNull(payload["pendingRecoveryToken"])
        assertEquals(ownerMember.uid, payload["createdByUid"])
    }

    // =========================================================================
    // BLOCKER 1 — SPARK LIFECYCLE, RECOVERY & LINKED ID VALIDATION
    // =========================================================================

    @Test
    fun blocker1_recoveryPermissionMatrixProtectsOwnerAndSupersededAndLimitsSubAdmin() {
        val studentMember = FirestoreAcademyMember(
            uid = "uid_stu_1",
            role = "STUDENT",
            isActive = true,
            portalUserId = "stu01",
            displayName = "Student One"
        )
        val supersededStudent = studentMember.copy(accountStatus = "SUPERSEDED", supersededByUid = "uid_stu_2")

        // OWNER & ADMIN can recover STAFF/SUB_ADMIN/STUDENT
        assertNull(SparkInvitationPolicy.validateRecoveryInvitationPermission(ownerMember, subAdminMember))
        assertNull(SparkInvitationPolicy.validateRecoveryInvitationPermission(adminMember, studentMember))

        // SUB_ADMIN cannot issue RECOVERY invitations (matches firestore.rules OWNER/ADMIN-only recovery)
        assertNotNull(SparkInvitationPolicy.validateRecoveryInvitationPermission(subAdminMember, studentMember))
        assertNotNull(SparkInvitationPolicy.validateRecoveryInvitationPermission(subAdminMember, adminMember))
        assertNotNull(SparkInvitationPolicy.validateRecoveryInvitationPermission(subAdminMember, subAdminMember))

        // Nobody can recover permanent OWNER or a SUPERSEDED UID
        assertNotNull(SparkInvitationPolicy.validateRecoveryInvitationPermission(ownerMember, ownerMember))
        assertNotNull(SparkInvitationPolicy.validateRecoveryInvitationPermission(ownerMember, supersededStudent))
    }

    @Test
    fun blocker1_memberLifecycleValidationBlocksOwnerSelfAndSubAdmin() {
        val staffMember = FirestoreAcademyMember(
            uid = "uid_staff_1",
            role = "STAFF",
            isActive = true,
            portalUserId = "staff01",
            displayName = "Staff One"
        )
        assertNull(SparkInvitationPolicy.validateMemberLifecycleAction(ownerMember, staffMember, "deactivate"))
        assertNull(SparkInvitationPolicy.validateMemberLifecycleAction(adminMember, staffMember, "delete"))

        // Cannot modify OWNER, self, or act as SUB_ADMIN
        assertNotNull(SparkInvitationPolicy.validateMemberLifecycleAction(adminMember, ownerMember, "deactivate"))
        assertNotNull(SparkInvitationPolicy.validateMemberLifecycleAction(adminMember, adminMember, "delete"))
        assertNotNull(SparkInvitationPolicy.validateMemberLifecycleAction(subAdminMember, staffMember, "deactivate"))
    }

    @Test
    fun blocker1_linkedEntityIdValidationMatchesFirestoreRules() {
        assertNull(SparkInvitationPolicy.validateLinkedEntity("OWNER", "SUB_ADMIN", "EMPLOYEE", "HARSHLA004"))
        assertNull(SparkInvitationPolicy.validateLinkedEntity("SUB_ADMIN", "STUDENT", "STUDENT", "STU-2026-101"))
        // Dots and slashes are disallowed by firestore.rules isValidId() (`^[a-zA-Z0-9_-]{1,80}$`)
        assertNotNull(SparkInvitationPolicy.validateLinkedEntity("OWNER", "TEACHER", "EMPLOYEE", "HARSH.004"))
        assertNotNull(SparkInvitationPolicy.validateLinkedEntity("ADMIN", "STUDENT", "STUDENT", "STU/2026"))
    }
}
