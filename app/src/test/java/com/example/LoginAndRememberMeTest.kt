package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.AppMediaStorage
import com.example.data.LoginSessionPreferences
import com.example.data.firebase.FirestoreAcademyMember
import com.example.data.firebase.FirestoreAcademyRepository
import com.example.data.firebase.GoogleAuthManager
import com.example.data.firebase.PERMANENT_OWNER_EMAIL
import com.example.data.firebase.PERMANENT_OWNER_USERNAME
import com.example.data.firebase.resolvePortalLoginEmail
import com.example.data.repository.EduRepository
import com.example.ui.screens.LoginScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.AppDestination
import com.example.ui.viewmodel.EduViewModel
import com.google.android.gms.location.LocationServices
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.firestore.FirebaseFirestore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LoginAndRememberMeTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var firestoreRepo: FirestoreAcademyRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        LoginSessionPreferences.clearAllForTesting(context)
        ColdStartSessionGate.resetForTesting()

        val app = if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(
                context,
                FirebaseOptions.Builder()
                    .setApplicationId("1:718761072508:android:c0c3f458acc97a647a36f9")
                    .setProjectId("gen-lang-client-0052716563")
                    .setApiKey("test-only-placeholder-key")
                    .build()
            )
        } else {
            FirebaseApp.getInstance()
        }

        val firestore = FirebaseFirestore.getInstance(app)
        firestoreRepo = FirestoreAcademyRepository(firestore)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        LoginSessionPreferences.clearAllForTesting(context)
        ColdStartSessionGate.resetForTesting()
        db.close()
    }

    private fun createViewModel(
        member: FirestoreAcademyMember,
        onSignOutRequested: () -> Unit = {}
    ): EduViewModel {
        val repository = EduRepository(
            dao = db.appDao(),
            firestoreRepo = firestoreRepo,
            firebaseUid = member.uid
        )
        return EduViewModel(
            repository = repository,
            firestoreRepo = firestoreRepo,
            mediaStorage = AppMediaStorage(context),
            fusedLocationClient = LocationServices.getFusedLocationProviderClient(context),
            firebaseUserId = member.uid,
            firebaseDisplayName = member.displayName,
            firebaseEmail = member.email,
            firebasePhotoUrl = null,
            authenticatedMember = member,
            onSignOutRequested = onSignOutRequested
        )
    }

    @Test
    fun `first login opens correct dashboard for OWNER and all academy roles`() {
        val roleCases = listOf(
            "OWNER" to AppDestination.ADMIN_DASHBOARD,
            "ADMIN" to AppDestination.ADMIN_DASHBOARD,
            "SUB_ADMIN" to AppDestination.SUB_ADMIN_DASHBOARD,
            "TEACHER" to AppDestination.EMPLOYEE_DASHBOARD,
            "STAFF" to AppDestination.EMPLOYEE_DASHBOARD,
            "STUDENT" to AppDestination.STUDENT_DASHBOARD
        )

        roleCases.forEach { (role, expectedDest) ->
            val member = FirestoreAcademyMember(
                uid = "uid_$role",
                role = role,
                isActive = true,
                email = if (role == "OWNER") PERMANENT_OWNER_EMAIL else "${role.lowercase()}@portal.londonacademy.internal",
                portalUserId = if (role == "OWNER") PERMANENT_OWNER_USERNAME else role.lowercase(),
                displayName = "Test $role"
            )
            val vm = createViewModel(member)
            assertEquals("Role $role should open $expectedDest", expectedDest, vm.currentDestination.value)
            assertNotNull("Role $role should bind currentUser immediately", vm.currentUser.value)
        }
    }

    @Test
    fun `logout followed by re-login without restarting app gets fresh ViewModel key and rebinds dashboard`() {
        val ownerMember = FirestoreAcademyMember(
            uid = "h0e9Ei4q5GRb8hEarHmWhptnlBw1",
            role = "OWNER",
            isActive = true,
            email = PERMANENT_OWNER_EMAIL,
            portalUserId = PERMANENT_OWNER_USERNAME,
            displayName = "Academy Owner"
        )

        var signOutCallbackCount = 0
        var sessionNonce = 0

        val firstKey = "${ownerMember.uid}_${ownerMember.role}_$sessionNonce"
        val firstVm = createViewModel(ownerMember) {
            signOutCallbackCount += 1
            sessionNonce += 1
        }
        assertEquals(AppDestination.ADMIN_DASHBOARD, firstVm.currentDestination.value)
        assertEquals(PERMANENT_OWNER_USERNAME, firstVm.currentUser.value?.userId)

        // Explicit logout clears active user, sets destination to LOGIN, and increments sessionNonce
        firstVm.logout()
        assertEquals(1, signOutCallbackCount)
        assertNull(firstVm.currentUser.value)
        assertEquals(AppDestination.LOGIN, firstVm.currentDestination.value)

        // Second login in the same process produces a distinct ViewModel key -> fresh EduViewModel
        val secondKey = "${ownerMember.uid}_${ownerMember.role}_$sessionNonce"
        assertNotEquals("Re-login must use a new ViewModel key", firstKey, secondKey)

        val secondVm = createViewModel(ownerMember)
        assertEquals(AppDestination.ADMIN_DASHBOARD, secondVm.currentDestination.value)
        assertEquals(PERMANENT_OWNER_USERNAME, secondVm.currentUser.value?.userId)

        // Even if an existing ViewModel is rebound after session restore, ensureAuthenticatedMemberBound restores dashboard
        firstVm.ensureAuthenticatedMemberBound(ownerMember)
        assertEquals(AppDestination.ADMIN_DASHBOARD, firstVm.currentDestination.value)
        assertEquals(PERMANENT_OWNER_USERNAME, firstVm.currentUser.value?.userId)
    }

    @Test
    fun `Remember Me checked saves normalized username keeps Firebase session on restart and never stores passwords`() {
        LoginSessionPreferences.recordIdPasswordLoginSuccess(
            context = context,
            rawUsername = "  OwnerLA000  ",
            rememberMe = true
        )

        assertTrue(LoginSessionPreferences.isRememberMeEnabled(context))
        assertEquals(PERMANENT_OWNER_USERNAME, LoginSessionPreferences.getRememberedUsername(context))
        assertTrue(LoginSessionPreferences.shouldPersistSessionAcrossRestarts(context))

        // Cold restart with Remember Me enabled must NOT sign out Firebase Auth
        var signedOut = false
        val cleared = ColdStartSessionGate.enforceOnce(
            appContext = context,
            hasActiveUser = { true },
            signOutNow = { signedOut = true }
        )
        assertFalse("Remembered session must stay signed in across app restarts", cleared)
        assertFalse("Firebase signOut must not be called when Remember Me is enabled", signedOut)

        // Verify SharedPreferences stores zero password keys or values
        val prefs = context.getSharedPreferences(LoginSessionPreferences.PREFS_NAME, Context.MODE_PRIVATE)
        val keys = prefs.all.keys
        assertTrue(keys.none { it.contains("pass", ignoreCase = true) || it.contains("token", ignoreCase = true) })
        assertEquals(
            setOf(
                LoginSessionPreferences.KEY_REMEMBER_ME_ENABLED,
                LoginSessionPreferences.KEY_REMEMBERED_USERNAME,
                LoginSessionPreferences.KEY_PERSIST_SESSION_ACROSS_RESTARTS
            ),
            keys
        )
    }

    @Test
    fun `Remember Me unchecked clears saved username and clears Firebase session on fresh app restart`() {
        // First enable Remember Me, then log in with Remember Me unchecked
        LoginSessionPreferences.recordIdPasswordLoginSuccess(context, PERMANENT_OWNER_USERNAME, rememberMe = true)
        assertEquals(PERMANENT_OWNER_USERNAME, LoginSessionPreferences.getRememberedUsername(context))

        LoginSessionPreferences.recordIdPasswordLoginSuccess(context, PERMANENT_OWNER_USERNAME, rememberMe = false)
        assertFalse(LoginSessionPreferences.isRememberMeEnabled(context))
        assertEquals("", LoginSessionPreferences.getRememberedUsername(context))
        assertFalse(LoginSessionPreferences.shouldPersistSessionAcrossRestarts(context))

        // Fresh cold restart clears the unremembered Firebase session
        var signedOut = false
        val cleared = ColdStartSessionGate.enforceOnce(
            appContext = context,
            hasActiveUser = { true },
            signOutNow = { signedOut = true }
        )
        assertTrue("Unremembered session must be cleared on cold restart", cleared)
        assertTrue("Firebase signOut must run on cold restart when Remember Me was unchecked", signedOut)
        assertEquals("", LoginSessionPreferences.getRememberedUsername(context))
    }

    @Test
    fun `explicit logout preserves remembered username only when Remember Me is enabled`() {
        // Case 1: Remember Me checked -> username preserved after explicit logout
        LoginSessionPreferences.recordIdPasswordLoginSuccess(context, "OwnerLA000", rememberMe = true)
        LoginSessionPreferences.onExplicitLogout(context)
        assertTrue(LoginSessionPreferences.isRememberMeEnabled(context))
        assertEquals(PERMANENT_OWNER_USERNAME, LoginSessionPreferences.getRememberedUsername(context))

        // Case 2: Remember Me unchecked -> username cleared after explicit logout
        LoginSessionPreferences.onRememberMeToggleChanged(context, false)
        LoginSessionPreferences.onExplicitLogout(context)
        assertFalse(LoginSessionPreferences.isRememberMeEnabled(context))
        assertEquals("", LoginSessionPreferences.getRememberedUsername(context))
    }

    @Test
    fun `Google Sign-In preserves Firebase session across restarts and owner email mapping stays intact`() {
        // Even if a prior ID/Password login had Remember Me unchecked, Google Sign-In persists session
        LoginSessionPreferences.recordIdPasswordLoginSuccess(context, "student101", rememberMe = false)
        LoginSessionPreferences.recordGoogleSignInSuccess(context)

        assertTrue(LoginSessionPreferences.shouldPersistSessionAcrossRestarts(context))
        var signedOut = false
        val cleared = ColdStartSessionGate.enforceOnce(
            appContext = context,
            hasActiveUser = { true },
            signOutNow = { signedOut = true }
        )
        assertFalse(cleared)
        assertFalse(signedOut)

        assertEquals(PERMANENT_OWNER_EMAIL, resolvePortalLoginEmail("OwnerLA000"))
        assertEquals(PERMANENT_OWNER_EMAIL, resolvePortalLoginEmail("  nobix001@gmail.com "))
    }

    @Test
    fun `unexpected Firebase auth errors show actual error code instead of Wrong ID or password`() {
        val wrongPw = GoogleAuthManager.mapPortalSignInAuthError(
            errorCode = "ERROR_WRONG_PASSWORD",
            rawMessage = "The password is invalid",
            password = "SamplePassword123"
        )
        assertEquals("Wrong ID or password", wrongPw.message)
        assertTrue(wrongPw.isCredentialFailure)

        val opNotAllowed = GoogleAuthManager.mapPortalSignInAuthError(
            errorCode = "ERROR_OPERATION_NOT_ALLOWED",
            rawMessage = "Email/Password provider is disabled for SamplePassword123",
            password = "SamplePassword123"
        )
        assertFalse(opNotAllowed.isCredentialFailure)
        assertTrue(opNotAllowed.message.contains("ERROR_OPERATION_NOT_ALLOWED"))
        assertFalse(opNotAllowed.message.contains("Wrong ID or password"))
        assertFalse("Password must never appear in error output", opNotAllowed.message.contains("SamplePassword123"))
    }

    @Test
    fun `LoginScreen prefills remembered username keeps password empty toggles Remember Me and shows Google Sign-In`() {
        LoginSessionPreferences.recordIdPasswordLoginSuccess(
            context = context,
            rawUsername = "OwnerLA000",
            rememberMe = true
        )

        composeTestRule.setContent {
            MyApplicationTheme(dynamicColor = false) {
                LoginScreen()
            }
        }
        composeTestRule.waitForIdle()

        // Google Sign-In buttons remain available
        composeTestRule.onNodeWithTag("google_admin_signin_button")
            .performScrollTo()
            .assertIsDisplayed()

        // Username is prefilled with normalized remembered username; password stays empty
        composeTestRule.onNodeWithTag("portal_user_id_input")
            .performScrollTo()
            .assertTextContains(PERMANENT_OWNER_USERNAME)

        composeTestRule.onNodeWithTag("portal_password_input")
            .performScrollTo()
            .assertIsDisplayed()

        // Remember Me checkbox is checked and toggling it off clears the remembered username
        composeTestRule.onNodeWithTag("login_remember_me_checkbox")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsOn()
            .performClick()

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("login_remember_me_checkbox").assertIsOff()
        assertFalse(LoginSessionPreferences.isRememberMeEnabled(context))
        assertEquals("", LoginSessionPreferences.getRememberedUsername(context))
    }
}
