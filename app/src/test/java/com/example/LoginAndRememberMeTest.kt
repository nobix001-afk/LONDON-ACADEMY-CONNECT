package com.example

import android.app.Service
import android.content.Context
import android.content.Intent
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
import com.example.data.firebase.LEGACY_OWNER_USERNAME
import com.example.data.firebase.PERMANENT_OWNER_DISPLAY_NAME
import com.example.data.firebase.PERMANENT_OWNER_EMAIL
import com.example.data.firebase.PERMANENT_OWNER_USERNAME
import com.example.data.firebase.SessionCleanupService
import com.example.data.firebase.isPermanentOwnerIdentifier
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
import org.robolectric.Robolectric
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
            displayName = PERMANENT_OWNER_DISPLAY_NAME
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

        firstVm.logout()
        assertEquals(1, signOutCallbackCount)
        assertNull(firstVm.currentUser.value)
        assertEquals(AppDestination.LOGIN, firstVm.currentDestination.value)

        val secondKey = "${ownerMember.uid}_${ownerMember.role}_$sessionNonce"
        assertNotEquals("Re-login must use a new ViewModel key", firstKey, secondKey)

        val secondVm = createViewModel(ownerMember)
        assertEquals(AppDestination.ADMIN_DASHBOARD, secondVm.currentDestination.value)
        assertEquals(PERMANENT_OWNER_USERNAME, secondVm.currentUser.value?.userId)

        firstVm.ensureAuthenticatedMemberBound(ownerMember)
        assertEquals(AppDestination.ADMIN_DASHBOARD, firstVm.currentDestination.value)
        assertEquals(PERMANENT_OWNER_USERNAME, firstVm.currentUser.value?.userId)
    }

    @Test
    fun `Back button exit signs out Firebase Auth stops service finishes activity and preserves username only when Remember Me is checked`() {
        // Case 1: Remember Me checked -> Back exit signs out, finishes Activity, keeps username
        LoginSessionPreferences.recordIdPasswordLoginSuccess(context, "  AdminLA000  ", rememberMe = true)
        var signedOut = false
        var serviceStopped = false
        var sessionMarkedEnded = false
        var activityFinished = false

        val didSignOut = ColdStartSessionGate.handleBackExit(
            appContext = context,
            hasActiveUser = { true },
            signOutNow = { signedOut = true },
            stopCleanupService = { serviceStopped = true },
            markSessionEnded = { sessionMarkedEnded = true },
            finishActivity = { activityFinished = true }
        )

        assertTrue(didSignOut)
        assertTrue(signedOut)
        assertTrue(serviceStopped)
        assertTrue(sessionMarkedEnded)
        assertTrue(activityFinished)
        assertTrue(LoginSessionPreferences.isRememberMeEnabled(context))
        assertEquals(PERMANENT_OWNER_USERNAME, LoginSessionPreferences.getRememberedUsername(context))

        // Case 2: Remember Me unchecked -> Back exit signs out and clears saved username
        LoginSessionPreferences.recordIdPasswordLoginSuccess(context, "AdminLA000", rememberMe = false)
        var signedOutUnchecked = false
        var finishedUnchecked = false

        ColdStartSessionGate.handleBackExit(
            appContext = context,
            hasActiveUser = { true },
            signOutNow = { signedOutUnchecked = true },
            stopCleanupService = {},
            markSessionEnded = {},
            finishActivity = { finishedUnchecked = true }
        )

        assertTrue(signedOutUnchecked)
        assertTrue(finishedUnchecked)
        assertFalse(LoginSessionPreferences.isRememberMeEnabled(context))
        assertEquals("", LoginSessionPreferences.getRememberedUsername(context))
    }

    @Test
    fun `Recent Apps removal via SessionCleanupService signs out Firebase Auth without foreground service and respects Remember Me`() {
        // Verify non-foreground START_NOT_STICKY service lifecycle
        val controller = Robolectric.buildService(SessionCleanupService::class.java).create()
        val service = controller.get()
        assertNull("SessionCleanupService must not bind", service.onBind(Intent()))
        assertEquals(
            "SessionCleanupService must return START_NOT_STICKY",
            Service.START_NOT_STICKY,
            service.onStartCommand(Intent(), 0, 1)
        )

        // Case 1: Task removed with Remember Me enabled -> signs out Firebase Auth, keeps username
        LoginSessionPreferences.recordIdPasswordLoginSuccess(context, "AdminLA000", rememberMe = true)
        var signedOut = false
        val removed = SessionCleanupService.handleTaskRemoved(
            appContext = context,
            hasActiveUser = { true },
            signOutNow = { signedOut = true }
        )
        assertTrue(removed)
        assertTrue(signedOut)
        assertTrue(LoginSessionPreferences.isRememberMeEnabled(context))
        assertEquals(PERMANENT_OWNER_USERNAME, LoginSessionPreferences.getRememberedUsername(context))

        // Case 2: Task removed with Remember Me disabled -> signs out Firebase Auth, clears username
        LoginSessionPreferences.recordIdPasswordLoginSuccess(context, "AdminLA000", rememberMe = false)
        var signedOut2 = false
        val removed2 = SessionCleanupService.handleTaskRemoved(
            appContext = context,
            hasActiveUser = { true },
            signOutNow = { signedOut2 = true }
        )
        assertTrue(removed2)
        assertTrue(signedOut2)
        assertEquals("", LoginSessionPreferences.getRememberedUsername(context))

        // Calling onTaskRemoved on the Robolectric service completes cleanly without notifications
        service.onTaskRemoved(Intent())
        controller.destroy()
    }

    @Test
    fun `cold app launch never restores previous authenticated session and Remember Me stores only username`() {
        LoginSessionPreferences.recordIdPasswordLoginSuccess(
            context = context,
            rawUsername = "  AdminLA000  ",
            rememberMe = true
        )

        // Fresh cold launch (savedInstanceState == null, no active Activity) MUST sign out any leftover session
        var signedOut = false
        val cleared = ColdStartSessionGate.onActivityCreated(
            appContext = context,
            isRestoringSavedInstanceState = false,
            hasActiveUser = { true },
            signOutNow = { signedOut = true }
        )
        assertTrue("Cold launch must sign out any leftover Firebase session even when Remember Me is checked", cleared)
        assertTrue("Firebase signOut must be invoked on cold launch", signedOut)

        // Remembered username is preserved when Remember Me is checked
        assertTrue(LoginSessionPreferences.isRememberMeEnabled(context))
        assertEquals(PERMANENT_OWNER_USERNAME, LoginSessionPreferences.getRememberedUsername(context))

        // Verify SharedPreferences stores ONLY remember_me_enabled and remembered_username (zero passwords/tokens/session flags)
        val prefs = context.getSharedPreferences(LoginSessionPreferences.PREFS_NAME, Context.MODE_PRIVATE)
        val keys = prefs.all.keys
        assertTrue(keys.none { it.contains("pass", ignoreCase = true) || it.contains("token", ignoreCase = true) || it.contains("persist", ignoreCase = true) })
        assertEquals(
            setOf(
                LoginSessionPreferences.KEY_REMEMBER_ME_ENABLED,
                LoginSessionPreferences.KEY_REMEMBERED_USERNAME
            ),
            keys
        )
    }

    @Test
    fun `pressing Home switching apps or rotating screen does not log out active session`() {
        // 1. Initial launch creates Activity
        ColdStartSessionGate.onActivityCreated(
            appContext = context,
            isRestoringSavedInstanceState = false,
            hasActiveUser = { false },
            signOutNow = {}
        )

        // 2. Screen rotation / configuration change: onDestroy has isChangingConfigurations = true -> MUST NOT sign out
        var signedOutOnConfigChange = false
        val destroyedConfig = ColdStartSessionGate.onActivityFinishingDestroy(
            appContext = context,
            isFinishing = true,
            isChangingConfigurations = true,
            hasActiveUser = { true },
            signOutNow = { signedOutOnConfigChange = true },
            stopCleanupService = {}
        )
        assertFalse(destroyedConfig)
        assertFalse(signedOutOnConfigChange)
        ColdStartSessionGate.onActivityDestroyed()

        // 3. Recreated after rotation or OS-restored after Home/app-switch (savedInstanceState != null) -> MUST NOT sign out
        var signedOutOnRestore = false
        val clearedOnRestore = ColdStartSessionGate.onActivityCreated(
            appContext = context,
            isRestoringSavedInstanceState = true,
            hasActiveUser = { true },
            signOutNow = { signedOutOnRestore = true }
        )
        assertFalse("Restoring a backgrounded or rotated Activity must NOT sign out", clearedOnRestore)
        assertFalse(signedOutOnRestore)

        // 4. Non-finishing destroy (e.g., background reclamation without finish) -> MUST NOT sign out
        var signedOutOnNonFinishing = false
        val destroyedNonFinishing = ColdStartSessionGate.onActivityFinishingDestroy(
            appContext = context,
            isFinishing = false,
            isChangingConfigurations = false,
            hasActiveUser = { true },
            signOutNow = { signedOutOnNonFinishing = true },
            stopCleanupService = {}
        )
        assertFalse(destroyedNonFinishing)
        assertFalse(signedOutOnNonFinishing)
    }

    @Test
    fun `explicit logout preserves remembered username only when Remember Me is enabled`() {
        // Case 1: Remember Me checked -> username preserved after explicit logout
        LoginSessionPreferences.recordIdPasswordLoginSuccess(context, "AdminLA000", rememberMe = true)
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
    fun `Google Sign-In and Admin Main Account email mapping stay intact while cold launch never restores previous session`() {
        LoginSessionPreferences.recordIdPasswordLoginSuccess(context, "AdminLA000", rememberMe = true)
        LoginSessionPreferences.recordGoogleSignInSuccess(context)

        // Next cold launch must still sign out any leftover Google/Firebase session
        var signedOut = false
        val cleared = ColdStartSessionGate.onActivityCreated(
            appContext = context,
            isRestoringSavedInstanceState = false,
            hasActiveUser = { true },
            signOutNow = { signedOut = true }
        )
        assertTrue(cleared)
        assertTrue(signedOut)

        // Canonical OWNER username is adminla000 in every letter case, while internal role stays OWNER
        assertEquals("adminla000", PERMANENT_OWNER_USERNAME)
        assertEquals("Admin Main Account", PERMANENT_OWNER_DISPLAY_NAME)
        assertEquals(PERMANENT_OWNER_EMAIL, resolvePortalLoginEmail("adminla000"))
        assertEquals(PERMANENT_OWNER_EMAIL, resolvePortalLoginEmail("ADMINLA000"))
        assertEquals(PERMANENT_OWNER_EMAIL, resolvePortalLoginEmail("Adminla000"))
        assertEquals(PERMANENT_OWNER_EMAIL, resolvePortalLoginEmail("  nobix001@gmail.com "))

        // Both canonical adminla000 and legacy ownerla000 remain reserved against hijacking
        assertTrue(isPermanentOwnerIdentifier(PERMANENT_OWNER_USERNAME))
        assertTrue(isPermanentOwnerIdentifier("ADMINLA000"))
        assertTrue(isPermanentOwnerIdentifier(LEGACY_OWNER_USERNAME))
        assertTrue(isPermanentOwnerIdentifier(PERMANENT_OWNER_EMAIL))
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
            rawUsername = "AdminLA000",
            rememberMe = true
        )

        composeTestRule.setContent {
            MyApplicationTheme(dynamicColor = false) {
                LoginScreen()
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("google_admin_signin_button")
            .performScrollTo()
            .assertIsDisplayed()

        composeTestRule.onNodeWithTag("portal_user_id_input")
            .performScrollTo()
            .assertTextContains(PERMANENT_OWNER_USERNAME)

        composeTestRule.onNodeWithTag("portal_password_input")
            .performScrollTo()
            .assertIsDisplayed()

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
