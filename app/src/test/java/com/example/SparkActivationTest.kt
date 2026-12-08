package com.example

import com.example.data.firebase.ActivationAuthUser
import com.example.data.firebase.ActivationPortException
import com.example.data.firebase.FirestoreAccountInvitation
import com.example.data.firebase.SPARK_INVITATION_BASE_URL
import com.example.data.firebase.SPARK_INVITE_STATUS_CLAIMED
import com.example.data.firebase.SPARK_INVITE_STATUS_PENDING
import com.example.data.firebase.SPARK_INVITE_STATUS_REVOKED
import com.example.data.firebase.SPARK_INVITE_TYPE_NEW_ACCOUNT
import com.example.data.firebase.SPARK_INVITE_TYPE_RECOVERY
import com.example.data.firebase.SparkActivationAuthPort
import com.example.data.firebase.SparkActivationCoordinator
import com.example.data.firebase.SparkActivationFirestorePort
import com.example.data.firebase.SparkActivationOutcome
import com.example.data.firebase.SparkActivationPolicy
import com.example.data.firebase.SparkInvitationPolicy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for Phase 3 Spark Invitation Activation:
 * - Exclusive URL fragment (#t=TOKEN) token extraction (never query strings)
 * - Password strength & confirmation validation
 * - Valid, expired, revoked, claimed, OWNER, and reserved-username rejection
 * - Duplicate/concurrent claim handling & idempotent resume
 * - Auth-created-but-Firestore-failed transient retry (no duplicate Auth) & permanent compensation (delete Auth)
 * - Zero leakage of synthetic Auth email, raw token, or internal domain in errors
 * - Exact Phase 1 Firestore activation payload parity (no role/permission overrides)
 */
class SparkActivationTest {

    private val now = 1_750_000_000_000L
    private val futureExpiry = now + 72L * 60L * 60L * 1000L
    private val sampleToken = SparkInvitationPolicy.generateSecretToken()
    private val sampleAuthEmail = SparkInvitationPolicy.generateSyntheticAuthEmail("harshla004")

    private fun sampleInvitation(
        token: String = sampleToken,
        status: String = SPARK_INVITE_STATUS_PENDING,
        inviteType: String = SPARK_INVITE_TYPE_NEW_ACCOUNT,
        portalUserId: String = "harshla004",
        authEmail: String = sampleAuthEmail,
        role: String = "SUB_ADMIN",
        expiresAtMillis: Long = futureExpiry,
        linkedEntityType: String? = "EMPLOYEE",
        linkedEntityId: String? = "HARSHLA004",
        targetPreviousUid: String? = null
    ): FirestoreAccountInvitation = FirestoreAccountInvitation(
        token = token,
        inviteType = inviteType,
        status = status,
        portalUserId = portalUserId,
        authEmail = authEmail,
        displayName = "Harsh Sharma",
        role = role,
        permissions = SparkInvitationPolicy.defaultPermissionsForRole(role),
        linkedEntityType = linkedEntityType,
        linkedEntityId = linkedEntityId,
        targetPreviousUid = targetPreviousUid,
        createdByUid = "uid_owner_001",
        createdByRole = "OWNER",
        createdAtMillis = now - 60_000L,
        expiresAtMillis = expiresAtMillis,
        updatedAtMillis = now - 60_000L
    )

    @Test
    fun tokenExtraction_readsExclusivelyFromUrlFragmentOrRawTokenAndRejectsQueryStrings() {
        val validUrl = "$SPARK_INVITATION_BASE_URL#t=$sampleToken"
        assertEquals(sampleToken, SparkActivationPolicy.extractTokenFromActivationInput(validUrl))
        assertEquals(sampleToken, SparkActivationPolicy.extractTokenFromFragment("t=$sampleToken"))
        assertEquals(sampleToken, SparkActivationPolicy.extractTokenFromFragment("#foo=1&t=$sampleToken"))
        assertEquals(sampleToken, SparkActivationPolicy.extractTokenFromActivationInput(sampleToken))

        // Strictly reject query-string URLs (?t=...) and malformed tokens
        assertNull(
            SparkActivationPolicy.extractTokenFromActivationInput(
                "$SPARK_INVITATION_BASE_URL?t=$sampleToken"
            )
        )
        assertNull(SparkActivationPolicy.extractTokenFromActivationInput("$SPARK_INVITATION_BASE_URL#t=too_short"))
        assertNull(SparkActivationPolicy.extractTokenFromActivationInput("https://evil.example/activate"))
        assertNull(SparkActivationPolicy.extractTokenFromActivationInput(""))
    }

    @Test
    fun passwordValidation_enforcesStrongPersonalPasswordPolicy() {
        assertNull(SparkActivationPolicy.validateActivationPassword("London2026!", "London2026!"))
        assertNotNull(SparkActivationPolicy.validateActivationPassword("", ""))
        assertNotNull(SparkActivationPolicy.validateActivationPassword("London2026", "London2027"))
        assertNotNull(SparkActivationPolicy.validateActivationPassword("Abc123", "Abc123"))
        assertNotNull(SparkActivationPolicy.validateActivationPassword("OnlyLetters", "OnlyLetters"))
        assertNotNull(SparkActivationPolicy.validateActivationPassword("12345678", "12345678"))
        assertNotNull(SparkActivationPolicy.validateActivationPassword("Has Space1", "Has Space1"))
    }

    @Test
    fun invitationValidation_rejectsExpiredRevokedClaimedOwnerAndReservedUsernames() {
        assertNull(SparkActivationPolicy.validateInvitationForActivation(sampleInvitation(), sampleToken, now))

        assertNotNull(
            SparkActivationPolicy.validateInvitationForActivation(
                sampleInvitation(expiresAtMillis = now - 1L),
                sampleToken,
                now
            )
        )
        assertNotNull(
            SparkActivationPolicy.validateInvitationForActivation(
                sampleInvitation(status = SPARK_INVITE_STATUS_REVOKED),
                sampleToken,
                now
            )
        )
        assertNotNull(
            SparkActivationPolicy.validateInvitationForActivation(
                sampleInvitation(status = SPARK_INVITE_STATUS_CLAIMED),
                sampleToken,
                now
            )
        )
        assertNotNull(
            SparkActivationPolicy.validateInvitationForActivation(
                sampleInvitation(role = "OWNER"),
                sampleToken,
                now
            )
        )
        assertNotNull(
            SparkActivationPolicy.validateInvitationForActivation(
                sampleInvitation(portalUserId = "adminla000"),
                sampleToken,
                now
            )
        )
        assertNotNull(
            SparkActivationPolicy.validateInvitationForActivation(
                sampleInvitation(portalUserId = "ownerla000"),
                sampleToken,
                now
            )
        )
    }

    @Test
    fun activationCoordinator_validActivationCreatesAuthAndCommitsBatchAtomically() = runBlocking {
        val inv = sampleInvitation()
        var authCreateCount = 0
        var batchCommitCount = 0

        val coordinator = SparkActivationCoordinator(
            authPort = object : SparkActivationAuthPort {
                private var user: ActivationAuthUser? = null
                override fun currentUser() = user
                override suspend fun signOut() { user = null }
                override suspend fun createUserWithEmailAndPassword(email: String, password: String): ActivationAuthUser {
                    authCreateCount++
                    assertEquals(sampleAuthEmail, email)
                    user = ActivationAuthUser("uid_harsh_new", email)
                    return user!!
                }
                override suspend fun signInWithEmailAndPassword(email: String, password: String) =
                    error("Should not sign in")
                override suspend fun deleteCurrentUser() { error("Should not delete") }
            },
            firestorePort = object : SparkActivationFirestorePort {
                override suspend fun hasActiveMemberDoc(uid: String, expectedPortalUserId: String) = false
                override suspend fun commitActivationBatch(invitation: FirestoreAccountInvitation, uid: String) {
                    batchCommitCount++
                    assertEquals("uid_harsh_new", uid)
                    assertEquals(inv.token, invitation.token)
                }
            },
            clockMillis = { now }
        )

        val outcome = coordinator.activate(inv, "PersonalPass2026", "PersonalPass2026")
        assertTrue(outcome is SparkActivationOutcome.Success)
        val success = outcome as SparkActivationOutcome.Success
        assertEquals("harshla004", success.portalUserId)
        assertEquals("SUB_ADMIN", success.role)
        assertEquals(1, authCreateCount)
        assertEquals(1, batchCommitCount)
    }

    @Test
    fun activationCoordinator_transientFirestoreFailureAllowsSafeRetryWithoutDuplicateAuth() = runBlocking {
        val inv = sampleInvitation()
        var currentUser: ActivationAuthUser? = null
        var authCreateCount = 0
        var deleteCount = 0
        var commitCount = 0
        var failTransient = true

        val authPort = object : SparkActivationAuthPort {
            override fun currentUser() = currentUser
            override suspend fun signOut() { currentUser = null }
            override suspend fun createUserWithEmailAndPassword(email: String, password: String): ActivationAuthUser {
                authCreateCount++
                currentUser = ActivationAuthUser("uid_retry_01", email)
                return currentUser!!
            }
            override suspend fun signInWithEmailAndPassword(email: String, password: String) =
                error("Should not signIn when currentUser already matches")
            override suspend fun deleteCurrentUser() {
                deleteCount++
                currentUser = null
            }
        }
        val firestorePort = object : SparkActivationFirestorePort {
            override suspend fun hasActiveMemberDoc(uid: String, expectedPortalUserId: String) = false
            override suspend fun commitActivationBatch(invitation: FirestoreAccountInvitation, uid: String) {
                commitCount++
                if (failTransient) {
                    throw ActivationPortException("UNAVAILABLE", "Transient offline")
                }
            }
        }
        val coordinator = SparkActivationCoordinator(authPort, firestorePort, clockMillis = { now })

        // First call fails transiently (auto-retries once -> 2 commit attempts) and returns retryable state
        val first = coordinator.activate(inv, "PersonalPass2026", "PersonalPass2026")
        assertTrue(first is SparkActivationOutcome.RetryableFirestoreFailure)
        assertEquals(1, authCreateCount)
        assertEquals(2, commitCount)
        assertEquals(0, deleteCount)
        assertNotNull(currentUser)

        // User taps Retry Activation: reuses same Auth UID (no duplicate Auth user!) and succeeds
        failTransient = false
        val second = coordinator.activate(inv, "PersonalPass2026", "PersonalPass2026")
        assertTrue(second is SparkActivationOutcome.Success)
        assertEquals(1, authCreateCount)
        assertEquals(3, commitCount)
    }

    @Test
    fun activationCoordinator_permanentFirestoreFailureCompensatesByDeletingOrphanedAuthUser() = runBlocking {
        val inv = sampleInvitation()
        var currentUser: ActivationAuthUser? = null
        var deleteCount = 0
        var signOutCount = 0

        val coordinator = SparkActivationCoordinator(
            authPort = object : SparkActivationAuthPort {
                override fun currentUser() = currentUser
                override suspend fun signOut() {
                    signOutCount++
                    currentUser = null
                }
                override suspend fun createUserWithEmailAndPassword(email: String, password: String): ActivationAuthUser {
                    currentUser = ActivationAuthUser("uid_orphan_01", email)
                    return currentUser!!
                }
                override suspend fun signInWithEmailAndPassword(email: String, password: String) =
                    error("Unexpected")
                override suspend fun deleteCurrentUser() {
                    deleteCount++
                    currentUser = null
                }
            },
            firestorePort = object : SparkActivationFirestorePort {
                override suspend fun hasActiveMemberDoc(uid: String, expectedPortalUserId: String) = false
                override suspend fun commitActivationBatch(invitation: FirestoreAccountInvitation, uid: String) {
                    throw ActivationPortException("PERMISSION_DENIED", "Expired or already claimed")
                }
            },
            clockMillis = { now }
        )

        val outcome = coordinator.activate(inv, "PersonalPass2026", "PersonalPass2026")
        assertTrue(outcome is SparkActivationOutcome.Error)
        val err = outcome as SparkActivationOutcome.Error
        assertTrue("Orphaned Auth user must be deleted on permanent failure", err.compensated)
        assertEquals(1, deleteCount)
        assertEquals(1, signOutCount)
        assertNull(currentUser)
        assertFalse(err.message.contains(sampleAuthEmail, ignoreCase = true))
        assertFalse(err.message.contains(sampleToken))
    }

    @Test
    fun activationCoordinator_concurrentClaimAndIdempotentResumeHandledSafely() = runBlocking {
        val inv = sampleInvitation()

        // Concurrent claim with different password -> safe error, zero secret leaks
        val concurrentCoordinator = SparkActivationCoordinator(
            authPort = object : SparkActivationAuthPort {
                override fun currentUser(): ActivationAuthUser? = null
                override suspend fun signOut() {}
                override suspend fun createUserWithEmailAndPassword(email: String, password: String): ActivationAuthUser {
                    throw ActivationPortException("ERROR_EMAIL_ALREADY_IN_USE")
                }
                override suspend fun signInWithEmailAndPassword(email: String, password: String): ActivationAuthUser {
                    throw ActivationPortException("ERROR_WRONG_PASSWORD")
                }
                override suspend fun deleteCurrentUser() {}
            },
            firestorePort = object : SparkActivationFirestorePort {
                override suspend fun hasActiveMemberDoc(uid: String, expectedPortalUserId: String) = false
                override suspend fun commitActivationBatch(invitation: FirestoreAccountInvitation, uid: String) {}
            },
            clockMillis = { now }
        )
        val concurrentOutcome = concurrentCoordinator.activate(inv, "PersonalPass2026", "PersonalPass2026")
        assertTrue(concurrentOutcome is SparkActivationOutcome.Error)
        val concurrentMsg = (concurrentOutcome as SparkActivationOutcome.Error).message
        assertFalse(concurrentMsg.contains(sampleAuthEmail, ignoreCase = true))
        assertFalse(concurrentMsg.contains(sampleToken))

        // Idempotent resume when Auth user exists with matching password and member doc already exists
        val idempotentCoordinator = SparkActivationCoordinator(
            authPort = object : SparkActivationAuthPort {
                override fun currentUser(): ActivationAuthUser? = null
                override suspend fun signOut() {}
                override suspend fun createUserWithEmailAndPassword(email: String, password: String): ActivationAuthUser {
                    throw ActivationPortException("ERROR_EMAIL_ALREADY_IN_USE")
                }
                override suspend fun signInWithEmailAndPassword(email: String, password: String): ActivationAuthUser {
                    return ActivationAuthUser("uid_already_done", email)
                }
                override suspend fun deleteCurrentUser() {}
            },
            firestorePort = object : SparkActivationFirestorePort {
                override suspend fun hasActiveMemberDoc(uid: String, expectedPortalUserId: String) =
                    uid == "uid_already_done" && expectedPortalUserId == "harshla004"
                override suspend fun commitActivationBatch(invitation: FirestoreAccountInvitation, uid: String) {
                    error("Must not re-commit when member doc already exists")
                }
            },
            clockMillis = { now }
        )
        val idempotentOutcome = idempotentCoordinator.activate(inv, "PersonalPass2026", "PersonalPass2026")
        assertTrue(idempotentOutcome is SparkActivationOutcome.Success)
        assertTrue((idempotentOutcome as SparkActivationOutcome.Success).idempotent)
    }

    @Test
    fun activationCoordinator_operationNotAllowedAndSecretScrubbingAreSafe() = runBlocking {
        val inv = sampleInvitation()
        val coordinator = SparkActivationCoordinator(
            authPort = object : SparkActivationAuthPort {
                override fun currentUser(): ActivationAuthUser? = null
                override suspend fun signOut() {}
                override suspend fun createUserWithEmailAndPassword(email: String, password: String): ActivationAuthUser {
                    throw ActivationPortException("ERROR_OPERATION_NOT_ALLOWED")
                }
                override suspend fun signInWithEmailAndPassword(email: String, password: String) =
                    error("Unexpected")
                override suspend fun deleteCurrentUser() {}
            },
            firestorePort = object : SparkActivationFirestorePort {
                override suspend fun hasActiveMemberDoc(uid: String, expectedPortalUserId: String) = false
                override suspend fun commitActivationBatch(invitation: FirestoreAccountInvitation, uid: String) {}
            },
            clockMillis = { now }
        )

        val outcome = coordinator.activate(inv, "PersonalPass2026", "PersonalPass2026")
        assertTrue(outcome is SparkActivationOutcome.Error)
        val msg = (outcome as SparkActivationOutcome.Error).message
        assertTrue(msg.contains("Firebase Console"))
        assertFalse(msg.contains(sampleAuthEmail, ignoreCase = true))
        assertFalse(msg.contains(sampleToken))

        val scrubbed = SparkActivationPolicy.scrubSensitiveStrings(
            "Failed for $sampleAuthEmail with token $sampleToken",
            listOf(sampleAuthEmail, sampleToken)
        )
        assertFalse(scrubbed.contains(sampleAuthEmail))
        assertFalse(scrubbed.contains(sampleToken))
        assertFalse(scrubbed.contains("portal.londonacademy.internal"))
    }

    @Test
    fun activationPayloads_matchPhase1RulesExactlyForNewAccountAndRecovery() {
        val inv = sampleInvitation()
        val claimInv = SparkActivationPolicy.buildClaimInvitationPayload("uid_1")
        assertEquals(setOf("status", "claimedByUid", "claimedAt", "updatedAt"), claimInv.keys)
        assertEquals(SPARK_INVITE_STATUS_CLAIMED, claimInv["status"])

        val memberDoc = SparkActivationPolicy.buildActivationMemberPayload(inv, "uid_1")
        assertEquals("SUB_ADMIN", memberDoc["role"])
        assertEquals("harshla004", memberDoc["portalUserId"])
        assertEquals(false, memberDoc["mustChangePassword"])
        assertEquals(true, memberDoc["isActive"])
        assertEquals("ACTIVE", memberDoc["accountStatus"])
        assertEquals(sampleToken, memberDoc["invitationToken"])
        assertFalse(memberDoc.containsKey("recoveredFromUid"))

        val resDoc = SparkActivationPolicy.buildClaimReservationPayload(inv, "uid_1")
        assertEquals(setOf("status", "uid", "activeAuthEmail", "claimedAt", "updatedAt"), resDoc.keys)

        val dirDoc = SparkActivationPolicy.buildLoginDirectoryPayload(inv)
        assertEquals(setOf("portalUserId", "authEmail", "status", "updatedAt"), dirDoc.keys)

        val empLink = SparkActivationPolicy.buildLinkedEmployeePayload("uid_1")
        assertEquals(setOf("authUid", "updatedAt"), empLink.keys)

        val stuLink = SparkActivationPolicy.buildLinkedStudentPayload("uid_1", "stu01")
        assertEquals(setOf("portalAuthUid", "portalUserId", "updatedAt"), stuLink.keys)

        val recoveryInv = sampleInvitation(
            inviteType = SPARK_INVITE_TYPE_RECOVERY,
            targetPreviousUid = "uid_old_01"
        )
        val recoveryMember = SparkActivationPolicy.buildActivationMemberPayload(recoveryInv, "uid_2")
        assertEquals("uid_old_01", recoveryMember["recoveredFromUid"])

        val recoveryRes = SparkActivationPolicy.buildClaimReservationPayload(recoveryInv, "uid_2")
        assertEquals(
            setOf("uid", "previousUid", "activeAuthEmail", "invitationToken", "pendingRecoveryToken", "claimedAt", "updatedAt"),
            recoveryRes.keys
        )
        assertNull(recoveryRes["pendingRecoveryToken"])

        val supersedeOld = SparkActivationPolicy.buildSupersedeOldMemberPayload("uid_2")
        assertEquals(setOf("isActive", "accountStatus", "supersededByUid", "updatedAt"), supersedeOld.keys)
        assertEquals(false, supersedeOld["isActive"])
        assertEquals("SUPERSEDED", supersedeOld["accountStatus"])
    }

    @Test
    fun activationCoordinator_retryFollowedByPermanentFailureDeletesOrphanedAuthUser() = runBlocking {
        val inv = sampleInvitation()
        var currentUser: ActivationAuthUser? = null
        var createCount = 0
        var deleteCount = 0
        var mode = "UNAVAILABLE"

        val coordinator = SparkActivationCoordinator(
            authPort = object : SparkActivationAuthPort {
                override fun currentUser() = currentUser
                override suspend fun signOut() { currentUser = null }
                override suspend fun createUserWithEmailAndPassword(email: String, password: String): ActivationAuthUser {
                    createCount++
                    currentUser = ActivationAuthUser("uid_retry_perm", email)
                    return currentUser!!
                }
                override suspend fun signInWithEmailAndPassword(email: String, password: String) =
                    error("Unexpected")
                override suspend fun deleteCurrentUser() {
                    deleteCount++
                    currentUser = null
                }
            },
            firestorePort = object : SparkActivationFirestorePort {
                override suspend fun hasActiveMemberDoc(uid: String, expectedPortalUserId: String) = false
                override suspend fun commitActivationBatch(invitation: FirestoreAccountInvitation, uid: String) {
                    throw ActivationPortException(mode)
                }
            },
            clockMillis = { now }
        )

        val first = coordinator.activate(inv, "PersonalPass2026", "PersonalPass2026")
        assertTrue(first is SparkActivationOutcome.RetryableFirestoreFailure)
        assertEquals(0, deleteCount)

        // Revoked before retry -> permanent rejection MUST delete the orphaned Auth user
        mode = "PERMISSION_DENIED"
        val second = coordinator.activate(inv, "PersonalPass2026", "PersonalPass2026")
        assertTrue(second is SparkActivationOutcome.Error)
        assertTrue((second as SparkActivationOutcome.Error).compensated)
        assertEquals(1, createCount)
        assertEquals(1, deleteCount)
        assertNull(currentUser)
    }

    @Test
    fun activationValidation_rejectsMalformedRecoveryAndCancelProtectsActiveOrUnrelatedUsers() = runBlocking {
        val malformedRecovery = sampleInvitation(
            inviteType = SPARK_INVITE_TYPE_RECOVERY,
            targetPreviousUid = null
        )
        assertNotNull(
            SparkActivationPolicy.validateInvitationForActivation(malformedRecovery, sampleToken, now)
        )

        val inv = sampleInvitation()
        var deleteCount = 0
        // Unrelated user must never be deleted by cancelIncompleteActivation
        val unrelatedCoord = SparkActivationCoordinator(
            authPort = object : SparkActivationAuthPort {
                override fun currentUser() = ActivationAuthUser("uid_owner", "nobix001@gmail.com")
                override suspend fun signOut() {}
                override suspend fun createUserWithEmailAndPassword(email: String, password: String) = error("unused")
                override suspend fun signInWithEmailAndPassword(email: String, password: String) = error("unused")
                override suspend fun deleteCurrentUser() { deleteCount++ }
            },
            firestorePort = object : SparkActivationFirestorePort {
                override suspend fun hasActiveMemberDoc(uid: String, expectedPortalUserId: String) = false
                override suspend fun commitActivationBatch(invitation: FirestoreAccountInvitation, uid: String) {}
            },
            clockMillis = { now }
        )
        assertFalse(unrelatedCoord.cancelIncompleteActivation(inv))
        assertEquals(0, deleteCount)

        // Matching unactivated orphan IS deleted
        val orphanCoord = SparkActivationCoordinator(
            authPort = object : SparkActivationAuthPort {
                private var u: ActivationAuthUser? = ActivationAuthUser("uid_orphan_cancel", sampleAuthEmail)
                override fun currentUser() = u
                override suspend fun signOut() { u = null }
                override suspend fun createUserWithEmailAndPassword(email: String, password: String) = error("unused")
                override suspend fun signInWithEmailAndPassword(email: String, password: String) = error("unused")
                override suspend fun deleteCurrentUser() {
                    deleteCount++
                    u = null
                }
            },
            firestorePort = object : SparkActivationFirestorePort {
                override suspend fun hasActiveMemberDoc(uid: String, expectedPortalUserId: String) = false
                override suspend fun commitActivationBatch(invitation: FirestoreAccountInvitation, uid: String) {}
            },
            clockMillis = { now }
        )
        assertTrue(orphanCoord.cancelIncompleteActivation(inv))
        assertEquals(1, deleteCount)
    }
}
