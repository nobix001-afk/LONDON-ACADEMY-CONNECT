package com.example

import com.example.data.firebase.FirestoreAcademyMember
import com.example.data.firebase.GoogleAuthManager
import com.example.data.firebase.LEGACY_OWNER_USERNAME
import com.example.data.firebase.LoginDirectoryEntry
import com.example.data.firebase.LoginDirectoryLookupResult
import com.example.data.firebase.PERMANENT_OWNER_EMAIL
import com.example.data.firebase.PERMANENT_OWNER_USERNAME
import com.example.data.firebase.PortalAuthPortException
import com.example.data.firebase.PortalAuthSession
import com.example.data.firebase.PortalLoginAuthPort
import com.example.data.firebase.PortalLoginDirectoryPort
import com.example.data.firebase.PortalLoginOutcome
import com.example.data.firebase.SYNTHETIC_EMAIL_DOMAIN
import com.example.data.firebase.SparkInvitationPolicy
import com.example.data.firebase.SparkPortalLoginCoordinator
import com.example.data.firebase.UsernameReservationLink
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for Phase 4 Spark Login Directory integration:
 * - Newly activated Spark accounts resolving via `/academy/main/login_directory/{portalUserId}`
 * - Case-insensitive + trimmed username normalization
 * - Wrong password handling with zero synthetic email / password leakage
 * - Missing directory entry legacy fallback
 * - Inactive directory entry, inactive / suspended / superseded / missing member rejection + signOut
 * - UID and login_directory / reservation mismatch rejection + signOut
 * - Permanent Owner (`adminla000` / `nobix001@gmail.com`) preservation and `ownerla000` anti-hijack protection
 * - Trusted role verification (never inferred from department/profile)
 */
class SparkLoginDirectoryTest {

    private val syntheticEmail = SparkInvitationPolicy.generateSyntheticAuthEmail("harshla004")

    private fun activeSparkMember(
        uid: String = "uid_harsh_004",
        role: String = "SUB_ADMIN",
        isActive: Boolean = true,
        accountStatus: String = "ACTIVE",
        supersededByUid: String = "",
        email: String = syntheticEmail,
        portalUserId: String = "harshla004"
    ) = FirestoreAcademyMember(
        uid = uid,
        role = role,
        isActive = isActive,
        email = email,
        portalUserId = portalUserId,
        displayName = "Harsh Sharma",
        linkedEntityId = "HARSHLA004",
        mustChangePassword = false,
        accountStatus = accountStatus,
        supersededByUid = supersededByUid
    )

    @Test
    fun sparkActivatedUsername_andCaseInsensitiveInput_resolveViaLoginDirectoryAndVerifyBinding() = runBlocking {
        var queriedDirectoryIds = mutableListOf<String>()
        var signedInEmail: String? = null
        var signOutCount = 0

        val coordinator = SparkPortalLoginCoordinator(
            directoryPort = object : PortalLoginDirectoryPort {
                override suspend fun getLoginDirectoryEntry(portalUserId: String): LoginDirectoryLookupResult {
                    queriedDirectoryIds.add(portalUserId)
                    return LoginDirectoryLookupResult.Found(
                        LoginDirectoryEntry(
                            portalUserId = "harshla004",
                            authEmail = syntheticEmail,
                            status = "ACTIVE"
                        )
                    )
                }
                override suspend fun getMemberByUid(uid: String) = activeSparkMember(uid = uid)
                override suspend fun getUsernameReservation(portalUserId: String) =
                    UsernameReservationLink(
                        portalUserId = "harshla004",
                        uid = "uid_harsh_004",
                        status = "CLAIMED",
                        activeAuthEmail = syntheticEmail
                    )
            },
            authPort = object : PortalLoginAuthPort {
                override suspend fun signInWithEmailAndPassword(email: String, password: String): PortalAuthSession {
                    signedInEmail = email
                    return PortalAuthSession(uid = "uid_harsh_004", email = email)
                }
                override suspend fun signOut() { signOutCount++ }
            }
        )

        val outcome = coordinator.signIn("  HaRsHlA004  ", "MyPersonalPass2026")
        assertTrue(outcome is PortalLoginOutcome.Success)
        val ok = outcome as PortalLoginOutcome.Success
        assertEquals("uid_harsh_004", ok.uid)
        assertEquals("harshla004", ok.normalizedUsername)
        assertTrue(ok.usedLoginDirectory)
        assertFalse(ok.isPermanentOwner)
        assertEquals(listOf("harshla004"), queriedDirectoryIds)
        assertEquals(syntheticEmail, signedInEmail)
        assertEquals(0, signOutCount)
    }

    @Test
    fun wrongPassword_returnsSafeCredentialFailureAndNeverLeaksSyntheticEmailOrPassword() = runBlocking {
        val secretPassword = "WrongUserPass999"
        val coordinator = SparkPortalLoginCoordinator(
            directoryPort = object : PortalLoginDirectoryPort {
                override suspend fun getLoginDirectoryEntry(portalUserId: String) =
                    LoginDirectoryLookupResult.Found(
                        LoginDirectoryEntry("harshla004", syntheticEmail, "ACTIVE")
                    )
                override suspend fun getMemberByUid(uid: String) = error("Should not read member on Auth error")
                override suspend fun getUsernameReservation(portalUserId: String) = null
            },
            authPort = object : PortalLoginAuthPort {
                override suspend fun signInWithEmailAndPassword(email: String, password: String): PortalAuthSession {
                    throw PortalAuthPortException(
                        errorCode = "ERROR_INVALID_CREDENTIAL",
                        message = "Failed for $email with password $password"
                    )
                }
                override suspend fun signOut() {}
            }
        )

        val outcome = coordinator.signIn("harshla004", secretPassword)
        assertTrue(outcome is PortalLoginOutcome.Error)
        val err = outcome as PortalLoginOutcome.Error
        assertTrue(err.isCredentialFailure)
        assertEquals("Wrong ID or password", err.message)
        assertFalse(err.message.contains(syntheticEmail, ignoreCase = true))
        assertFalse(err.message.contains(SYNTHETIC_EMAIL_DOMAIN, ignoreCase = true))
        assertFalse(err.message.contains(secretPassword))

        // Unknown auth error code MUST still scrub synthetic email and password
        val unknownMapped = GoogleAuthManager.mapPortalSignInAuthError(
            errorCode = "ERROR_INTERNAL_TEST",
            rawMessage = "Auth failure for $syntheticEmail using $secretPassword",
            password = secretPassword,
            authEmail = syntheticEmail
        )
        assertFalse(unknownMapped.message.contains(syntheticEmail, ignoreCase = true))
        assertFalse(unknownMapped.message.contains(SYNTHETIC_EMAIL_DOMAIN, ignoreCase = true))
        assertFalse(unknownMapped.message.contains(secretPassword))
    }

    @Test
    fun missingDirectoryEntry_fallsBackToLegacyLoginOnlyWhenDirectoryAbsent() = runBlocking {
        var authEmailAttempted: String? = null
        val legacyEmail = "legacyteacher1@$SYNTHETIC_EMAIL_DOMAIN"

        val coordinator = SparkPortalLoginCoordinator(
            directoryPort = object : PortalLoginDirectoryPort {
                override suspend fun getLoginDirectoryEntry(portalUserId: String) =
                    LoginDirectoryLookupResult.NotFound
                override suspend fun getMemberByUid(uid: String) = FirestoreAcademyMember(
                    uid = uid,
                    role = "TEACHER",
                    isActive = true,
                    email = legacyEmail,
                    portalUserId = "legacyteacher1",
                    displayName = "Legacy Teacher"
                )
                override suspend fun getUsernameReservation(portalUserId: String) = null
            },
            authPort = object : PortalLoginAuthPort {
                override suspend fun signInWithEmailAndPassword(email: String, password: String): PortalAuthSession {
                    authEmailAttempted = email
                    return PortalAuthSession(uid = "uid_legacy_t1", email = email)
                }
                override suspend fun signOut() {}
            }
        )

        val outcome = coordinator.signIn("  LegacyTeacher1 ", "LegacyPass2026")
        assertTrue(outcome is PortalLoginOutcome.Success)
        val ok = outcome as PortalLoginOutcome.Success
        assertEquals(legacyEmail, authEmailAttempted)
        assertFalse(ok.usedLoginDirectory)
        assertEquals("legacyteacher1", ok.normalizedUsername)
    }

    @Test
    fun inactiveDirectoryEntry_rejectsImmediatelyWithoutAuthOrLegacyFallback() = runBlocking {
        var authCalled = false

        val coordinator = SparkPortalLoginCoordinator(
            directoryPort = object : PortalLoginDirectoryPort {
                override suspend fun getLoginDirectoryEntry(portalUserId: String) =
                    LoginDirectoryLookupResult.Found(
                        LoginDirectoryEntry("harshla004", syntheticEmail, "INACTIVE")
                    )
                override suspend fun getMemberByUid(uid: String) = error("Should not query member")
                override suspend fun getUsernameReservation(portalUserId: String) = null
            },
            authPort = object : PortalLoginAuthPort {
                override suspend fun signInWithEmailAndPassword(email: String, password: String): PortalAuthSession {
                    authCalled = true
                    return PortalAuthSession("uid_should_not_run", email)
                }
                override suspend fun signOut() {}
            }
        )

        val outcome = coordinator.signIn("harshla004", "PersonalPass2026")
        assertTrue(outcome is PortalLoginOutcome.Error)
        val err = outcome as PortalLoginOutcome.Error
        assertFalse(authCalled)
        assertFalse(err.isCredentialFailure)
        assertEquals("Access denied. Contact your Admin.", err.message)
        assertFalse(err.message.contains(syntheticEmail, ignoreCase = true))
    }

    @Test
    fun inactiveSuspendedSupersededOrMissingMembers_areRejectedAndSignedOutEvenIfAuthSucceeds() = runBlocking {
        val rejectedCases: List<Pair<String, FirestoreAcademyMember?>> = listOf(
            "missing" to null,
            "inactive" to activeSparkMember(isActive = false, accountStatus = "INACTIVE"),
            "suspended" to activeSparkMember(isActive = true, accountStatus = "SUSPENDED"),
            "superseded_status" to activeSparkMember(isActive = true, accountStatus = "SUPERSEDED"),
            "superseded_uid" to activeSparkMember(isActive = true, accountStatus = "ACTIVE", supersededByUid = "uid_new_005"),
            "invalid_role" to activeSparkMember(role = "HOD_DEPARTMENT_GUESSED"),
            "uid_mismatch" to activeSparkMember(uid = "uid_someone_else"),
            "username_mismatch" to activeSparkMember(portalUserId = "otheruser01")
        )

        for ((label, memberDoc) in rejectedCases) {
            var signOutCount = 0
            val coordinator = SparkPortalLoginCoordinator(
                directoryPort = object : PortalLoginDirectoryPort {
                    override suspend fun getLoginDirectoryEntry(portalUserId: String) =
                        LoginDirectoryLookupResult.Found(
                            LoginDirectoryEntry("harshla004", syntheticEmail, "ACTIVE")
                        )
                    override suspend fun getMemberByUid(uid: String) = memberDoc
                    override suspend fun getUsernameReservation(portalUserId: String) =
                        UsernameReservationLink("harshla004", "uid_harsh_004", "CLAIMED", syntheticEmail)
                },
                authPort = object : PortalLoginAuthPort {
                    override suspend fun signInWithEmailAndPassword(email: String, password: String) =
                        PortalAuthSession("uid_harsh_004", email)
                    override suspend fun signOut() { signOutCount++ }
                }
            )

            val outcome = coordinator.signIn("harshla004", "PersonalPass2026")
            assertTrue("Case '$label' must be rejected", outcome is PortalLoginOutcome.Error)
            assertEquals("Case '$label' must sign out after Auth", 1, signOutCount)
            val msg = (outcome as PortalLoginOutcome.Error).message
            assertFalse("Case '$label' must not leak synthetic email", msg.contains(syntheticEmail, ignoreCase = true))
        }
    }

    @Test
    fun reservationUidMismatch_rejectsAndSignsOut() = runBlocking {
        var signOutCount = 0
        val coordinator = SparkPortalLoginCoordinator(
            directoryPort = object : PortalLoginDirectoryPort {
                override suspend fun getLoginDirectoryEntry(portalUserId: String) =
                    LoginDirectoryLookupResult.Found(
                        LoginDirectoryEntry("harshla004", syntheticEmail, "ACTIVE")
                    )
                override suspend fun getMemberByUid(uid: String) = activeSparkMember(uid = uid)
                override suspend fun getUsernameReservation(portalUserId: String) =
                    UsernameReservationLink(
                        portalUserId = "harshla004",
                        uid = "uid_different_newer_owner",
                        status = "CLAIMED",
                        activeAuthEmail = syntheticEmail
                    )
            },
            authPort = object : PortalLoginAuthPort {
                override suspend fun signInWithEmailAndPassword(email: String, password: String) =
                    PortalAuthSession("uid_harsh_004", email)
                override suspend fun signOut() { signOutCount++ }
            }
        )

        val outcome = coordinator.signIn("harshla004", "PersonalPass2026")
        assertTrue(outcome is PortalLoginOutcome.Error)
        assertEquals(1, signOutCount)
    }

    @Test
    fun permanentOwnerPreserved_andLegacyAliasOwnerla000ProtectedAgainstHijacking() = runBlocking {
        var directoryQueried = false
        var authEmailUsed: String? = null
        var authCalled = false

        val coordinator = SparkPortalLoginCoordinator(
            directoryPort = object : PortalLoginDirectoryPort {
                override suspend fun getLoginDirectoryEntry(portalUserId: String): LoginDirectoryLookupResult {
                    directoryQueried = true
                    return LoginDirectoryLookupResult.Found(
                        LoginDirectoryEntry(portalUserId, "rogue@portal.londonacademy.internal", "ACTIVE")
                    )
                }
                override suspend fun getMemberByUid(uid: String) = FirestoreAcademyMember(
                    uid = uid,
                    role = "OWNER",
                    isActive = true,
                    email = PERMANENT_OWNER_EMAIL,
                    portalUserId = PERMANENT_OWNER_USERNAME,
                    displayName = "Admin Main Account"
                )
                override suspend fun getUsernameReservation(portalUserId: String) = null
            },
            authPort = object : PortalLoginAuthPort {
                override suspend fun signInWithEmailAndPassword(email: String, password: String): PortalAuthSession {
                    authCalled = true
                    authEmailUsed = email
                    return PortalAuthSession(uid = "uid_owner_perm", email = email, isEmailVerified = true)
                }
                override suspend fun signOut() {}
            }
        )

        // 1. Legacy alias ownerla000 (any casing) is strictly blocked before directory or Auth
        for (alias in listOf(LEGACY_OWNER_USERNAME, "OWNERLA000", "  OwnerLA000 ")) {
            val aliasOutcome = coordinator.signIn(alias, "AnyPass123")
            assertTrue(aliasOutcome is PortalLoginOutcome.Error)
            assertFalse("ownerla000 must never query login_directory", directoryQueried)
            assertFalse("ownerla000 must never call Auth", authCalled)
        }

        // 2. Permanent Admin Main Account (adminla000 in any casing) authenticates directly with nobix001@gmail.com
        val ownerByUsername = coordinator.signIn("  AdminLA000 ", "OwnerPass2026")
        assertTrue(ownerByUsername is PortalLoginOutcome.Success)
        val okUser = ownerByUsername as PortalLoginOutcome.Success
        assertTrue(okUser.isPermanentOwner)
        assertFalse(okUser.usedLoginDirectory)
        assertEquals(PERMANENT_OWNER_USERNAME, okUser.normalizedUsername)
        assertEquals(PERMANENT_OWNER_EMAIL, authEmailUsed)
        assertFalse("Permanent Owner must never consult login_directory", directoryQueried)

        // 3. Permanent Owner email (nobix001@gmail.com) also works directly
        val ownerByEmail = coordinator.signIn("NOBIX001@GMAIL.COM", "OwnerPass2026")
        assertTrue(ownerByEmail is PortalLoginOutcome.Success)
        assertTrue((ownerByEmail as PortalLoginOutcome.Success).isPermanentOwner)
        assertFalse(directoryQueried)
    }

    @Test
    fun nonOwnerUsername_cannotAuthenticateIntoOwnerMemberDocument() = runBlocking {
        var signOutCount = 0
        val rogueEmail = SparkInvitationPolicy.generateSyntheticAuthEmail("hijack01")

        val coordinator = SparkPortalLoginCoordinator(
            directoryPort = object : PortalLoginDirectoryPort {
                override suspend fun getLoginDirectoryEntry(portalUserId: String) =
                    LoginDirectoryLookupResult.Found(
                        LoginDirectoryEntry("hijack01", rogueEmail, "ACTIVE")
                    )
                override suspend fun getMemberByUid(uid: String) = FirestoreAcademyMember(
                    uid = uid,
                    role = "OWNER",
                    isActive = true,
                    email = rogueEmail,
                    portalUserId = "hijack01",
                    displayName = "Fake Owner"
                )
                override suspend fun getUsernameReservation(portalUserId: String) =
                    UsernameReservationLink("hijack01", "uid_hijack", "CLAIMED", rogueEmail)
            },
            authPort = object : PortalLoginAuthPort {
                override suspend fun signInWithEmailAndPassword(email: String, password: String) =
                    PortalAuthSession("uid_hijack", email)
                override suspend fun signOut() { signOutCount++ }
            }
        )

        val outcome = coordinator.signIn("hijack01", "PersonalPass2026")
        assertTrue(outcome is PortalLoginOutcome.Error)
        assertEquals(1, signOutCount)
    }
}
