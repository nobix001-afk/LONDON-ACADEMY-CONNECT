package com.example

import com.example.data.firebase.FirestoreAcademyMember
import com.example.data.firebase.FirestoreAccountInvitation
import com.example.data.firebase.SPARK_INVITATION_BASE_URL
import com.example.data.firebase.SPARK_INVITATION_EXPIRY_HOURS
import com.example.data.firebase.SPARK_INVITATION_EXPIRY_MILLIS
import com.example.data.firebase.SPARK_INVITE_STATUS_CLAIMED
import com.example.data.firebase.SPARK_INVITE_STATUS_EXPIRED
import com.example.data.firebase.SPARK_INVITE_STATUS_PENDING
import com.example.data.firebase.SPARK_INVITE_STATUS_REVOKED
import com.example.data.firebase.SPARK_INVITE_TYPE_NEW_ACCOUNT
import com.example.data.firebase.SPARK_INVITE_TYPE_RECOVERY
import com.example.data.firebase.SparkInvitationPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for Phase 2 Spark-Compatible Account Invitation Creation & Revocation:
 * - Role restrictions (OWNER/ADMIN -> all 5 roles; SUB_ADMIN -> STUDENT only; others -> none)
 * - Manual username normalization, validation, and reserved Admin Main Account protection
 * - 256-bit SecureRandom Base64URL token entropy and format
 * - 128-bit random-nonce synthetic Firebase Auth email (never derived from username alone)
 * - Strict token-only invitation URL (#t=TOKEN, zero PII, zero query string)
 * - 72-hour expiry calculation and status transitions
 * - Phase 1 Firestore document schema parity and revocation permissions
 */
class SparkInvitationTest {

    private val owner = FirestoreAcademyMember(
        uid = "uid_owner_001",
        role = "OWNER",
        isActive = true,
        email = "nobix001@gmail.com",
        portalUserId = "adminla000",
        displayName = "Admin Main Account",
        mustChangePassword = false
    )

    private val activeAdmin = FirestoreAcademyMember(
        uid = "uid_admin_001",
        role = "ADMIN",
        isActive = true,
        email = "admin1@portal.londonacademy.internal",
        portalUserId = "admin01",
        displayName = "Academy Admin",
        mustChangePassword = false
    )

    private val activeSubAdmin = FirestoreAcademyMember(
        uid = "uid_subadmin_001",
        role = "SUB_ADMIN",
        isActive = true,
        email = "sub1@portal.londonacademy.internal",
        portalUserId = "harshla004",
        displayName = "Harsh Sub-Admin",
        mustChangePassword = false
    )

    private val activeTeacher = FirestoreAcademyMember(
        uid = "uid_teacher_001",
        role = "TEACHER",
        isActive = true,
        portalUserId = "teacher01",
        displayName = "Teacher One"
    )

    private val activeStaff = FirestoreAcademyMember(
        uid = "uid_staff_001",
        role = "STAFF",
        isActive = true,
        portalUserId = "staff01",
        displayName = "Staff One"
    )

    private val activeStudent = FirestoreAcademyMember(
        uid = "uid_student_001",
        role = "STUDENT",
        isActive = true,
        portalUserId = "student01",
        displayName = "Student One"
    )

    @Test
    fun roleRestrictions_ownerAndAdminCanInviteFiveRolesNeverOwner() {
        val expected = listOf("ADMIN", "SUB_ADMIN", "TEACHER", "STAFF", "STUDENT")
        assertEquals(expected, SparkInvitationPolicy.allowedInvitationRoles(owner))
        assertEquals(expected, SparkInvitationPolicy.allowedInvitationRoles(activeAdmin))

        for (role in expected) {
            assertTrue(SparkInvitationPolicy.canCreateInvitationForRole(owner, role))
            assertTrue(SparkInvitationPolicy.canCreateInvitationForRole(activeAdmin, role))
        }
        assertFalse(SparkInvitationPolicy.canCreateInvitationForRole(owner, "OWNER"))
        assertFalse(SparkInvitationPolicy.canCreateInvitationForRole(activeAdmin, "OWNER"))
    }

    @Test
    fun roleRestrictions_subAdminCanInviteStudentOnly() {
        assertEquals(listOf("STUDENT"), SparkInvitationPolicy.allowedInvitationRoles(activeSubAdmin))
        assertTrue(SparkInvitationPolicy.canCreateInvitationForRole(activeSubAdmin, "STUDENT"))

        for (forbidden in listOf("OWNER", "ADMIN", "SUB_ADMIN", "TEACHER", "STAFF")) {
            assertFalse(
                "SUB_ADMIN must NOT be allowed to invite $forbidden",
                SparkInvitationPolicy.canCreateInvitationForRole(activeSubAdmin, forbidden)
            )
        }
    }

    @Test
    fun roleRestrictions_otherRolesInactiveAndPendingPasswordChangeDenied() {
        assertTrue(SparkInvitationPolicy.allowedInvitationRoles(activeTeacher).isEmpty())
        assertTrue(SparkInvitationPolicy.allowedInvitationRoles(activeStaff).isEmpty())
        assertTrue(SparkInvitationPolicy.allowedInvitationRoles(activeStudent).isEmpty())
        assertTrue(SparkInvitationPolicy.allowedInvitationRoles(null).isEmpty())

        val inactiveAdmin = activeAdmin.copy(isActive = false)
        assertTrue(SparkInvitationPolicy.allowedInvitationRoles(inactiveAdmin).isEmpty())

        val pendingPwdAdmin = activeAdmin.copy(mustChangePassword = true)
        assertTrue(SparkInvitationPolicy.allowedInvitationRoles(pendingPwdAdmin).isEmpty())

        val pendingPwdSubAdmin = activeSubAdmin.copy(mustChangePassword = true)
        assertTrue(SparkInvitationPolicy.allowedInvitationRoles(pendingPwdSubAdmin).isEmpty())
    }

    @Test
    fun usernameValidation_normalizesTrimLowercaseAndProtectsReservedOwnerIds() {
        assertEquals("harshla004", SparkInvitationPolicy.normalizePortalUserId("  HarshLA004 \n"))
        assertNull(SparkInvitationPolicy.validatePortalUserId("  HarshLA004  "))
        assertNull(SparkInvitationPolicy.validatePortalUserId("student.01_a-b"))

        // Reserved Admin Main Account identifiers blocked in any case
        for (reserved in listOf("adminla000", "ADMINLA000", "  AdminLA000 ", "ownerla000", "OWNERLA000", "nobix001@gmail.com")) {
            assertNotNull(
                "Reserved username $reserved must be rejected",
                SparkInvitationPolicy.validatePortalUserId(reserved)
            )
        }

        // Invalid lengths & characters blocked
        assertNotNull(SparkInvitationPolicy.validatePortalUserId(""))
        assertNotNull(SparkInvitationPolicy.validatePortalUserId("ab"))
        assertNotNull(SparkInvitationPolicy.validatePortalUserId("a".repeat(41)))
        assertNotNull(SparkInvitationPolicy.validatePortalUserId("user name"))
        assertNotNull(SparkInvitationPolicy.validatePortalUserId("user@domain"))
        assertNotNull(SparkInvitationPolicy.validatePortalUserId("user/123"))
    }

    @Test
    fun secretTokenGeneration_producesUnique256BitBase64UrlTokens() {
        val tokens = (1..100).map { SparkInvitationPolicy.generateSecretToken() }
        assertEquals("All 100 tokens must be unique", 100, tokens.toSet().size)

        val tokenRegex = Regex("^[A-Za-z0-9_-]{43}$")
        tokens.forEach { token ->
            assertEquals("256-bit Base64URL without padding must be 43 chars", 43, token.length)
            assertTrue("Token must be strict URL-safe Base64URL: $token", tokenRegex.matches(token))
            assertFalse(token.contains("="))
            assertFalse(token.contains("+"))
            assertFalse(token.contains("/"))
            assertTrue(SparkInvitationPolicy.isValidInviteToken(token))
        }
    }

    @Test
    fun syntheticAuthEmail_includes128BitRandomNonceAndIsNeverDeterministic() {
        val email1 = SparkInvitationPolicy.generateSyntheticAuthEmail("  HarshLA004 ")
        val email2 = SparkInvitationPolicy.generateSyntheticAuthEmail("harshla004")

        assertNotEquals("Synthetic auth email must use a random nonce per invitation", email1, email2)
        assertTrue(SparkInvitationPolicy.isValidSyntheticAuthEmail(email1, "harshla004"))
        assertTrue(SparkInvitationPolicy.isValidSyntheticAuthEmail(email2, "harshla004"))
        assertTrue(email1.startsWith("harshla004."))
        assertTrue(email1.endsWith("@portal.londonacademy.internal"))
        assertEquals("harshla004".length + 63, email1.length)

        // Direct username@domain without 32-char hex nonce must be rejected
        assertFalse(
            SparkInvitationPolicy.isValidSyntheticAuthEmail(
                "harshla004@portal.londonacademy.internal",
                "harshla004"
            )
        )
    }

    @Test
    fun invitationUrl_isStrictlyTokenOnlyInFragmentWithZeroPii() {
        val token = SparkInvitationPolicy.generateSecretToken()
        val url = SparkInvitationPolicy.buildTokenOnlyInvitationUrl(token)

        assertEquals("$SPARK_INVITATION_BASE_URL#t=$token", url)
        assertTrue(url.startsWith("https://gen-lang-client-0052716563.web.app/activate#t="))
        assertFalse("URL must not contain query parameters", url.contains("?"))
        assertFalse("URL must not contain username", url.contains("harshla004", ignoreCase = true))
        assertFalse("URL must not contain email", url.contains("@"))

        val shareMsg = SparkInvitationPolicy.buildTokenOnlyShareMessage(url)
        assertTrue(shareMsg.contains(url))
        assertTrue(shareMsg.contains("${SPARK_INVITATION_EXPIRY_HOURS} hours"))
        assertFalse(shareMsg.contains("harshla004", ignoreCase = true))
    }

    @Test(expected = IllegalArgumentException::class)
    fun invitationUrl_rejectsShortToken() {
        SparkInvitationPolicy.buildTokenOnlyInvitationUrl("short_token_123")
    }

    @Test
    fun expiryCalculation_is72HoursAndTracksExpiredStatus() {
        val now = 1_750_000_000_000L
        val expectedExpiry = now + 72L * 60L * 60L * 1000L
        assertEquals(SPARK_INVITATION_EXPIRY_MILLIS, 72L * 60L * 60L * 1000L)
        assertEquals(expectedExpiry, SparkInvitationPolicy.computeExpiryMillis(now))

        val pendingInvite = FirestoreAccountInvitation(
            token = SparkInvitationPolicy.generateSecretToken(),
            status = SPARK_INVITE_STATUS_PENDING,
            portalUserId = "stu01",
            role = "STUDENT",
            createdByUid = owner.uid,
            expiresAtMillis = expectedExpiry
        )

        assertFalse(pendingInvite.isExpired(now + 1000L))
        assertEquals(SPARK_INVITE_STATUS_PENDING, pendingInvite.effectiveStatus(now + 1000L))

        assertTrue(pendingInvite.isExpired(expectedExpiry))
        assertEquals(SPARK_INVITE_STATUS_EXPIRED, pendingInvite.effectiveStatus(expectedExpiry))

        // Claimed and Revoked keep their terminal statuses even after expiry time passes
        assertEquals(
            SPARK_INVITE_STATUS_CLAIMED,
            pendingInvite.copy(status = SPARK_INVITE_STATUS_CLAIMED).effectiveStatus(expectedExpiry + 10_000L)
        )
        assertEquals(
            SPARK_INVITE_STATUS_REVOKED,
            pendingInvite.copy(status = SPARK_INVITE_STATUS_REVOKED).effectiveStatus(expectedExpiry + 10_000L)
        )
    }

    @Test
    fun revocationPermissions_enforceOwnerAdminAndOwnSubAdminStudentOnly() {
        val token = SparkInvitationPolicy.generateSecretToken()
        val ownerCreatedTeacherInvite = FirestoreAccountInvitation(
            token = token,
            inviteType = SPARK_INVITE_TYPE_NEW_ACCOUNT,
            status = SPARK_INVITE_STATUS_PENDING,
            portalUserId = "teacher99",
            role = "TEACHER",
            createdByUid = owner.uid,
            createdByRole = "OWNER"
        )
        val subAdminOwnStudentInvite = FirestoreAccountInvitation(
            token = SparkInvitationPolicy.generateSecretToken(),
            inviteType = SPARK_INVITE_TYPE_NEW_ACCOUNT,
            status = SPARK_INVITE_STATUS_PENDING,
            portalUserId = "stu99",
            role = "STUDENT",
            createdByUid = activeSubAdmin.uid,
            createdByRole = "SUB_ADMIN"
        )
        val otherSubAdminStudentInvite = subAdminOwnStudentInvite.copy(
            createdByUid = "uid_subadmin_other"
        )
        val subAdminRecoveryInvite = subAdminOwnStudentInvite.copy(
            inviteType = SPARK_INVITE_TYPE_RECOVERY
        )

        // OWNER and ADMIN can revoke any pending invitation
        assertTrue(SparkInvitationPolicy.canRevokeInvitation(owner, ownerCreatedTeacherInvite))
        assertTrue(SparkInvitationPolicy.canRevokeInvitation(owner, subAdminOwnStudentInvite))
        assertTrue(SparkInvitationPolicy.canRevokeInvitation(activeAdmin, ownerCreatedTeacherInvite))
        assertTrue(SparkInvitationPolicy.canRevokeInvitation(activeAdmin, subAdminOwnStudentInvite))

        // SUB_ADMIN can revoke ONLY own pending NEW_ACCOUNT STUDENT invitation
        assertTrue(SparkInvitationPolicy.canRevokeInvitation(activeSubAdmin, subAdminOwnStudentInvite))
        assertFalse(SparkInvitationPolicy.canRevokeInvitation(activeSubAdmin, ownerCreatedTeacherInvite))
        assertFalse(SparkInvitationPolicy.canRevokeInvitation(activeSubAdmin, otherSubAdminStudentInvite))
        assertFalse(SparkInvitationPolicy.canRevokeInvitation(activeSubAdmin, subAdminRecoveryInvite))

        // Non-PENDING invitations cannot be revoked by anyone
        assertFalse(
            SparkInvitationPolicy.canRevokeInvitation(
                owner,
                ownerCreatedTeacherInvite.copy(status = SPARK_INVITE_STATUS_CLAIMED)
            )
        )
        assertFalse(
            SparkInvitationPolicy.canRevokeInvitation(
                owner,
                ownerCreatedTeacherInvite.copy(status = SPARK_INVITE_STATUS_REVOKED)
            )
        )

        // TEACHER, STAFF, STUDENT cannot revoke anything
        assertFalse(SparkInvitationPolicy.canRevokeInvitation(activeTeacher, subAdminOwnStudentInvite))
        assertFalse(SparkInvitationPolicy.canRevokeInvitation(activeStaff, subAdminOwnStudentInvite))
        assertFalse(SparkInvitationPolicy.canRevokeInvitation(activeStudent, subAdminOwnStudentInvite))
    }

    @Test
    fun firestorePayloads_matchPhase1SecurityRuleSchemasExactly() {
        val token = SparkInvitationPolicy.generateSecretToken()
        val authEmail = SparkInvitationPolicy.generateSyntheticAuthEmail("sub_user01")
        val expiresAt = SparkInvitationPolicy.computeExpiryMillis(1_750_000_000_000L)

        // Permissions parity: ADMIN & SUB_ADMIN get valid maps; TEACHER/STAFF/STUDENT get null
        val adminPerms = SparkInvitationPolicy.defaultPermissionsForRole("ADMIN")
        val subAdminPerms = SparkInvitationPolicy.defaultPermissionsForRole("SUB_ADMIN")
        assertNotNull(adminPerms)
        assertNotNull(subAdminPerms)
        assertEquals(false, subAdminPerms!!["canCreateAdmins"])
        assertEquals(false, subAdminPerms["canCreateSubAdmins"])
        assertNull(SparkInvitationPolicy.defaultPermissionsForRole("TEACHER"))
        assertNull(SparkInvitationPolicy.defaultPermissionsForRole("STAFF"))
        assertNull(SparkInvitationPolicy.defaultPermissionsForRole("STUDENT"))

        val allowedInviteKeys = setOf(
            "token", "inviteType", "status", "portalUserId", "authEmail", "displayName",
            "role", "permissions", "linkedEntityType", "linkedEntityId", "targetPreviousUid",
            "createdByUid", "createdByRole", "createdAt", "expiresAt", "claimedByUid",
            "claimedAt", "revokedByUid", "revokedAt", "updatedAt"
        )
        val invitePayload = SparkInvitationPolicy.buildCreateInvitationPayload(
            token = token,
            portalUserId = "sub_user01",
            authEmail = authEmail,
            displayName = "Sub User",
            role = "SUB_ADMIN",
            permissions = subAdminPerms,
            linkedEntityType = null,
            linkedEntityId = null,
            createdByUid = owner.uid,
            createdByRole = "OWNER",
            expiresAtMillis = expiresAt
        )
        assertEquals(allowedInviteKeys, invitePayload.keys)
        assertEquals(SPARK_INVITE_TYPE_NEW_ACCOUNT, invitePayload["inviteType"])
        assertEquals(SPARK_INVITE_STATUS_PENDING, invitePayload["status"])
        assertEquals(token, invitePayload["token"])

        val allowedReservationKeys = setOf(
            "portalUserId", "status", "role", "invitationToken", "uid", "previousUid",
            "activeAuthEmail", "pendingRecoveryToken", "linkedEntityType", "linkedEntityId",
            "createdByUid", "createdAt", "claimedAt", "updatedAt"
        )
        val reservationPayload = SparkInvitationPolicy.buildCreateUsernameReservationPayload(
            portalUserId = "sub_user01",
            role = "SUB_ADMIN",
            invitationToken = token,
            linkedEntityType = null,
            linkedEntityId = null,
            createdByUid = owner.uid
        )
        assertEquals(allowedReservationKeys, reservationPayload.keys)
        assertEquals("RESERVED", reservationPayload["status"])
        assertEquals(token, reservationPayload["invitationToken"])

        val revokePayload = SparkInvitationPolicy.buildRevokeInvitationPayload(owner.uid)
        assertEquals(
            setOf("status", "revokedByUid", "revokedAt", "updatedAt"),
            revokePayload.keys
        )
        assertEquals(SPARK_INVITE_STATUS_REVOKED, revokePayload["status"])
    }

    @Test
    fun linkedEntityValidation_enforcesRoleAndCallerRules() {
        assertNull(SparkInvitationPolicy.validateLinkedEntity("OWNER", "SUB_ADMIN", "EMPLOYEE", "HARSHLA004"))
        assertNull(SparkInvitationPolicy.validateLinkedEntity("SUB_ADMIN", "STUDENT", "STUDENT", "ADM001"))
        assertNull(SparkInvitationPolicy.validateLinkedEntity("SUB_ADMIN", "STUDENT", null, null))

        // SUB_ADMIN cannot link EMPLOYEE
        assertNotNull(SparkInvitationPolicy.validateLinkedEntity("SUB_ADMIN", "TEACHER", "EMPLOYEE", "EMP001"))
        // EMPLOYEE cannot link to ADMIN or STUDENT
        assertNotNull(SparkInvitationPolicy.validateLinkedEntity("OWNER", "ADMIN", "EMPLOYEE", "EMP001"))
        assertNotNull(SparkInvitationPolicy.validateLinkedEntity("OWNER", "STUDENT", "EMPLOYEE", "EMP001"))
        // STUDENT entity cannot link to TEACHER
        assertNotNull(SparkInvitationPolicy.validateLinkedEntity("OWNER", "TEACHER", "STUDENT", "ADM001"))
        // Half-specified link rejected
        assertNotNull(SparkInvitationPolicy.validateLinkedEntity("OWNER", "STUDENT", "STUDENT", ""))
    }
}
