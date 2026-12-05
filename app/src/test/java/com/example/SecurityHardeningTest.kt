package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.AppMediaStorage
import com.example.data.PasswordHasher
import com.example.data.firebase.FirestoreAcademyMember
import com.example.data.firebase.LEGACY_OWNER_USERNAME
import com.example.data.firebase.PERMANENT_OWNER_DISPLAY_NAME
import com.example.data.firebase.PERMANENT_OWNER_EMAIL
import com.example.data.firebase.PERMANENT_OWNER_USERNAME
import com.example.data.firebase.isPermanentOwnerIdentifier
import com.example.data.firebase.normalizeUsername
import com.example.data.firebase.toFirestoreDoc
import com.example.data.model.EmployeeAttendanceEntity
import com.example.data.model.EmployeeEntity
import com.example.data.model.OfficeSettingsEntity
import com.example.data.model.StudentAttendanceEntity
import com.example.data.model.StudentEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.EduRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecurityHardeningTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: EduRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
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
    fun `PasswordHasher enforces client-side strength policy`() {
        // Strength validation rejects weak/short passwords and accepts compliant ones
        assertNotNull(PasswordHasher.validateStrength("123456"))
        assertNotNull(PasswordHasher.validateStrength("onlyletters"))
        assertNotNull(PasswordHasher.validateStrength("12345678"))
        assertNotNull(PasswordHasher.validateStrength("has space1"))
        assertNull(PasswordHasher.validateStrength("StrongPass9"))
    }

    @Test
    fun `prepopulateIfNeeded seeds zero dummy users students employees or installments and sets 50m geofence`() = runBlocking {
        repository.prepopulateIfNeeded()

        assertTrue("No default users should be seeded", db.appDao().getAllUsersFlow().first().isEmpty())
        assertTrue("No dummy employees should be seeded", db.appDao().getAllEmployeesFlow().first().isEmpty())
        assertTrue("No dummy students should be seeded", db.appDao().getAllStudentsFlow().first().isEmpty())
        assertTrue("No dummy installments should be seeded", db.appDao().getAllInstallmentsFlow().first().isEmpty())
        assertTrue("No dummy payments should be seeded", db.appDao().getAllPaymentsFlow().first().isEmpty())
        assertTrue("Structural staff categories should be seeded", db.appDao().getAllCategoriesFlow().first().isNotEmpty())

        val settings = db.appDao().getOfficeSettingsFlow().first()
        assertNotNull(settings)
        assertEquals(50.0, settings!!.allowedRadiusMeters, 0.001)
    }

    @Test
    fun `portal ID converts to lowercase synthetic email matching Cloud Functions`() {
        assertEquals(
            "trainer1@portal.londonacademy.internal",
            com.example.data.firebase.portalIdToSyntheticEmail("  Trainer1 ")
        )
        assertEquals(
            "student_101@portal.londonacademy.internal",
            com.example.data.firebase.portalIdToSyntheticEmail("STUDENT_101")
        )
        assertEquals(
            "nobix001@gmail.com",
            com.example.data.firebase.resolvePortalLoginEmail("nobix001@gmail.com")
        )
    }

    @Test
    fun `Firestore sync serialization excludes Aadhaar and attendance selfie paths for DPDP compliance`() {
        val student = StudentEntity(
            admissionNo = "ADM-DPDP-1",
            name = "Priya Nair",
            contactNo = "9812345678",
            address = "Delhi",
            aadhaarCardUri = "/data/user/0/com.example/files/aadhaar/aadhaar_ADM_DPDP_1.jpg",
            studentPhotoUri = "/data/user/0/com.example/files/selfies/photo_ADM_DPDP_1.jpg",
            courseName = "Data Analytics",
            dateOfJoining = "2026-02-01",
            courseDuration = "6 Months",
            totalFees = 30000.0,
            paidFees = 10000.0,
            pendingFees = 20000.0,
            paymentPlan = "MONTHLY",
            assignedTeacherId = "emp_101",
            assignedTeacherName = "Trainer",
            userId = "priya1"
        )
        val studentMap = student.toFirestoreDoc().toCreateMap()
        assertFalse("aadhaarCardUri must not be uploaded to Firestore", studentMap.containsKey("aadhaarCardUri"))
        assertFalse("studentPhotoUri must not be uploaded to Firestore", studentMap.containsKey("studentPhotoUri"))

        val empAtt = EmployeeAttendanceEntity(
            employeeId = "emp_101",
            employeeName = "Trainer",
            department = "Teaching Staff",
            date = "2026-02-02",
            time = "09:00:00",
            status = "PRESENT",
            latitude = 28.6139,
            longitude = 77.2090,
            distanceMeters = 12.0,
            selfieUri = "/data/user/0/com.example/files/selfies/emp_101.jpg"
        )
        assertFalse("selfieUri must not be uploaded to Firestore", empAtt.toFirestoreDoc().toCreateMap().containsKey("selfieUri"))

        val stuAtt = StudentAttendanceEntity(
            admissionNo = "ADM-DPDP-1",
            studentName = "Priya Nair",
            courseName = "Data Analytics",
            batchName = "Batch A",
            date = "2026-02-02",
            status = "PRESENT",
            markedByUserId = "SELF_GPS_PHOTO",
            selfieUri = "/data/user/0/com.example/files/selfies/stu_1.jpg"
        )
        assertFalse("student selfieUri must not be uploaded to Firestore", stuAtt.toFirestoreDoc().toCreateMap().containsKey("selfieUri"))
    }

    @Test
    fun `AppMediaStorage confines deletion strictly to app-private aadhaar and selfies directories`() {
        val storage = AppMediaStorage(context)
        val aadhaarDir = File(context.filesDir, "aadhaar").apply { mkdirs() }
        val ownedFile = File(aadhaarDir, "aadhaar_test.jpg").apply { writeText("sensitive") }
        val outsideFile = File(context.cacheDir, "outside_file.txt").apply { writeText("keep me") }

        assertTrue(storage.deleteOwnedMediaFile(ownedFile.absolutePath))
        assertFalse("Owned Aadhaar copy should be erased", ownedFile.exists())

        assertFalse("Files outside app-private media directories must never be deleted", storage.deleteOwnedMediaFile(outsideFile.absolutePath))
        assertTrue(outsideFile.exists())
        outsideFile.delete()
    }

    @Test
    fun `Room MIGRATION_9_10 preserves existing data and upgrades legacy 10m geofence to 50m without DROP TABLE`() {
        val dbName = "migration_9_10_test.db"
        context.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(9) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `office_settings` (
                                `id` INTEGER NOT NULL PRIMARY KEY,
                                `officeName` TEXT NOT NULL,
                                `latitude` REAL NOT NULL,
                                `longitude` REAL NOT NULL,
                                `allowedRadiusMeters` REAL NOT NULL,
                                `weeklyOff` TEXT NOT NULL,
                                `standardDailyHours` REAL NOT NULL,
                                `standardStudentDailyHours` REAL NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            "INSERT INTO `office_settings` VALUES (1, 'London Academy Main', 28.6139, 77.2090, 10.0, 'SUNDAY', 8.0, 2.0)"
                        )
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        val sqliteDb = helper.writableDatabase
        AppDatabase.MIGRATION_9_10.migrate(sqliteDb)

        sqliteDb.query("SELECT officeName, allowedRadiusMeters FROM office_settings WHERE id = 1").use { cursor ->
            assertTrue("Existing office_settings row must be preserved", cursor.moveToFirst())
            assertEquals("London Academy Main", cursor.getString(0))
            assertEquals(50.0, cursor.getDouble(1), 0.001)
        }
        helper.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun `OfficeSettingsEntity clamps geofence radius strictly within 30 to 50 meters`() {
        assertEquals(30.0, OfficeSettingsEntity.clampRadius(10.0), 0.001)
        assertEquals(30.0, OfficeSettingsEntity.clampRadius(30.0), 0.001)
        assertEquals(40.0, OfficeSettingsEntity.clampRadius(40.0), 0.001)
        assertEquals(50.0, OfficeSettingsEntity.clampRadius(50.0), 0.001)
        assertEquals(50.0, OfficeSettingsEntity.clampRadius(120.0), 0.001)
    }

    @Test
    fun `account creation permission matrix matches exact rules for OWNER ADMIN SUB_ADMIN TEACHER STAFF and STUDENT`() {
        val owner = FirestoreAcademyMember(
            uid = "h0e9Ei4q5GRb8hEarHmWhptnlBw1",
            role = "OWNER",
            isActive = true,
            email = PERMANENT_OWNER_EMAIL,
            portalUserId = PERMANENT_OWNER_USERNAME,
            displayName = PERMANENT_OWNER_DISPLAY_NAME
        )
        val admin = FirestoreAcademyMember(
            uid = "admin_1",
            role = "ADMIN",
            isActive = true,
            email = "admin1@gmail.com",
            displayName = "Admin One"
        )
        val subAdmin = FirestoreAcademyMember(
            uid = "subadmin_1",
            role = "SUB_ADMIN",
            isActive = true,
            email = "sub1@portal.londonacademy.internal",
            portalUserId = "sub1",
            displayName = "Sub Admin"
        )
        val teacher = FirestoreAcademyMember(uid = "t1", role = "TEACHER", isActive = true, portalUserId = "teacher1")
        val staff = FirestoreAcademyMember(uid = "s1", role = "STAFF", isActive = true, portalUserId = "staff1")
        val student = FirestoreAcademyMember(uid = "stu1", role = "STUDENT", isActive = true, portalUserId = "student1")
        val inactiveAdmin = admin.copy(isActive = false)

        val expectedAdminRoles = listOf("ADMIN", "SUB_ADMIN", "TEACHER", "STAFF", "STUDENT")
        val expectedSubAdminRoles = listOf("TEACHER", "STAFF", "STUDENT")

        // 1. Admin Main Account (OWNER)
        assertEquals(expectedAdminRoles, owner.allowedCreatableRoles())
        assertFalse("Nobody can create another OWNER", owner.canCreateRole("OWNER"))
        assertTrue(owner.canManageAdminMember())

        // 2. ADMIN
        assertEquals(expectedAdminRoles, admin.allowedCreatableRoles())
        assertFalse("ADMIN cannot create OWNER", admin.canCreateRole("OWNER"))
        assertTrue(admin.canCreateRole("ADMIN"))
        assertTrue(admin.canManageAdminMember())
        assertFalse("ADMIN cannot modify permanent OWNER", admin.canEditPermissionsFor(owner))

        // 3. SUB_ADMIN
        assertEquals(expectedSubAdminRoles, subAdmin.allowedCreatableRoles())
        assertTrue(subAdmin.canCreateRole("TEACHER"))
        assertTrue(subAdmin.canCreateRole("STAFF"))
        assertTrue(subAdmin.canCreateRole("STUDENT"))
        assertFalse("SUB_ADMIN cannot create ADMIN", subAdmin.canCreateRole("ADMIN"))
        assertFalse("SUB_ADMIN cannot create SUB_ADMIN", subAdmin.canCreateRole("SUB_ADMIN"))
        assertFalse("SUB_ADMIN cannot create OWNER", subAdmin.canCreateRole("OWNER"))
        assertFalse("SUB_ADMIN cannot manage admin members", subAdmin.canManageAdminMember())

        // 4. TEACHER, STAFF, STUDENT & inactive accounts
        listOf(teacher, staff, student, inactiveAdmin).forEach { member ->
            assertTrue("Role ${member.role} (active=${member.isActive}) must create zero accounts", member.allowedCreatableRoles().isEmpty())
            assertFalse(member.canAccessAccountCreation())
            assertFalse(member.canManageAdminMember())
            listOf("OWNER", "ADMIN", "SUB_ADMIN", "TEACHER", "STAFF", "STUDENT").forEach { target ->
                assertFalse(member.canCreateRole(target))
            }
        }
    }

    @Test
    fun `username normalization and permanent OWNER identifiers block case-insensitive hijacking`() {
        assertEquals("teacher1", normalizeUsername("  Teacher1  "))
        assertEquals(normalizeUsername("STUDENT101"), normalizeUsername("student101"))

        listOf(
            PERMANENT_OWNER_USERNAME,
            "ADMINLA000",
            "Adminla000",
            "  adminla000 ",
            LEGACY_OWNER_USERNAME,
            "OWNERLA000",
            "Ownerla000",
            PERMANENT_OWNER_EMAIL,
            "NOBIX001@GMAIL.COM"
        ).forEach { reserved ->
            assertTrue("Reserved identifier '$reserved' must be blocked", isPermanentOwnerIdentifier(reserved))
        }
        assertFalse(isPermanentOwnerIdentifier("teacher1"))
        assertFalse(isPermanentOwnerIdentifier("adminla001"))
    }

    @Test
    fun `first-time login mandatory password change applies to ADMIN SUB_ADMIN TEACHER STAFF STUDENT and never OWNER`() {
        val owner = FirestoreAcademyMember(
            uid = "h0e9Ei4q5GRb8hEarHmWhptnlBw1",
            role = "OWNER",
            isActive = true,
            email = PERMANENT_OWNER_EMAIL,
            portalUserId = PERMANENT_OWNER_USERNAME,
            displayName = PERMANENT_OWNER_DISPLAY_NAME,
            mustChangePassword = true
        )
        // Permanent Admin Main Account (OWNER) is ALWAYS exempt even if a stale flag or claim were present
        assertFalse(owner.requiresMandatoryPasswordChange(hasMustChangeClaim = false))
        assertFalse(owner.requiresMandatoryPasswordChange(hasMustChangeClaim = true))

        listOf("ADMIN", "SUB_ADMIN", "TEACHER", "STAFF", "STUDENT").forEach { role ->
            val pendingDoc = FirestoreAcademyMember(
                uid = "uid_$role",
                role = role,
                isActive = true,
                portalUserId = "user_${role.lowercase()}",
                mustChangePassword = true
            )
            val pendingClaimOnly = pendingDoc.copy(mustChangePassword = false)
            val completed = pendingDoc.copy(mustChangePassword = false)

            assertTrue("$role with mustChangePassword=true must be gated", pendingDoc.requiresMandatoryPasswordChange(false))
            assertTrue("$role with claim mustChangePassword=true must be gated", pendingClaimOnly.requiresMandatoryPasswordChange(true))
            assertFalse("$role after server-cleared mustChangePassword=false can enter dashboard", completed.requiresMandatoryPasswordChange(false))
        }
    }

    @Test
    fun `first-login new password validator checks match and Firebase password strength`() {
        assertNotNull(com.example.data.firebase.GoogleAuthManager.validateFirstLoginNewPassword("", ""))
        assertNotNull(com.example.data.firebase.GoogleAuthManager.validateFirstLoginNewPassword("StrongPass9", "Mismatch9"))
        assertNotNull(com.example.data.firebase.GoogleAuthManager.validateFirstLoginNewPassword("Abc123", "Abc123"))
        assertNotNull(com.example.data.firebase.GoogleAuthManager.validateFirstLoginNewPassword("onlyletters", "onlyletters"))
        assertNotNull(com.example.data.firebase.GoogleAuthManager.validateFirstLoginNewPassword("12345678", "12345678"))
        assertNotNull(com.example.data.firebase.GoogleAuthManager.validateFirstLoginNewPassword("Bad Pass1", "Bad Pass1"))
        assertNull(com.example.data.firebase.GoogleAuthManager.validateFirstLoginNewPassword("Academy#2026", "Academy#2026"))
    }

    @Test
    fun `Invite Share App helper builds native ACTION_SEND chooser with official apk-latest URL and copies link cleanly`() {
        val expectedUrl = "https://github.com/nobix001-afk/LONDON-ACADEMY-CONNECT/releases/download/apk-latest/app-debug.apk"
        val expectedMessage = "Download London Academy Connect App. Tap the link below to download and install the latest version:\n$expectedUrl"

        assertEquals(expectedUrl, com.example.ui.components.AppShareHelper.OFFICIAL_DOWNLOAD_URL)
        assertEquals(expectedMessage, com.example.ui.components.AppShareHelper.SHARE_MESSAGE)

        val sendIntent = com.example.ui.components.AppShareHelper.createShareSendIntent()
        assertEquals(android.content.Intent.ACTION_SEND, sendIntent.action)
        assertEquals("text/plain", sendIntent.type)
        assertEquals(expectedMessage, sendIntent.getStringExtra(android.content.Intent.EXTRA_TEXT))
        assertNull("Share intent must not hardcode a specific app package", sendIntent.`package`)

        val chooserIntent = com.example.ui.components.AppShareHelper.createShareChooserIntent()
        assertEquals(android.content.Intent.ACTION_CHOOSER, chooserIntent.action)

        assertTrue(com.example.ui.components.AppShareHelper.copyDownloadLink(context))
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        assertEquals(expectedUrl, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }
}


