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

    @Test
    fun `employee and student login provisioning rules enforce explicit roles and never infer role from department`() = runBlocking {
        val owner = FirestoreAcademyMember(
            uid = "h0e9Ei4q5GRb8hEarHmWhptnlBw1",
            role = "OWNER",
            isActive = true,
            email = PERMANENT_OWNER_EMAIL,
            portalUserId = PERMANENT_OWNER_USERNAME,
            displayName = PERMANENT_OWNER_DISPLAY_NAME
        )
        val admin = FirestoreAcademyMember(uid = "admin_1", role = "ADMIN", isActive = true)
        val subAdmin = FirestoreAcademyMember(uid = "sub_1", role = "SUB_ADMIN", isActive = true)
        val teacher = FirestoreAcademyMember(uid = "t_1", role = "TEACHER", isActive = true)
        val staff = FirestoreAcademyMember(uid = "s_1", role = "STAFF", isActive = true)
        val studentMember = FirestoreAcademyMember(uid = "stu_1", role = "STUDENT", isActive = true)

        val unlinkedEmp = EmployeeEntity(
            employeeId = "HARSHLA004",
            name = "Harsh Sharma",
            contactNo = "9876543210",
            department = "Sub-Admin",
            dateOfJoining = "2026-01-10",
            authUid = ""
        )
        val linkedEmp = unlinkedEmp.copy(authUid = "firebase_uid_harsh")

        val unlinkedStudent = StudentEntity(
            admissionNo = "STU-2026-501",
            name = "Aarav Verma",
            contactNo = "9876500000",
            address = "Delhi",
            courseName = "Full Stack Web Development",
            dateOfJoining = "2026-01-20",
            courseDuration = "6 Months",
            totalFees = 50000.0,
            paidFees = 15000.0,
            pendingFees = 35000.0,
            paymentPlan = "PART PAYMENT",
            assignedTeacherId = "HARSHLA004",
            assignedTeacherName = "Harsh Sharma",
            userId = "aarav501",
            portalAuthUid = ""
        )
        val linkedStudent = unlinkedStudent.copy(portalAuthUid = "firebase_uid_aarav")

        // Allowed roles for existing employee login provisioning are strictly SUB_ADMIN, TEACHER, STAFF
        assertEquals(listOf("SUB_ADMIN", "TEACHER", "STAFF"), com.example.data.firebase.EMPLOYEE_PROVISIONABLE_ROLES)

        // Employee provisioning: ONLY OWNER and active ADMIN, and ONLY when authUid is blank
        assertTrue(owner.canProvisionEmployeeLogin(unlinkedEmp))
        assertTrue(admin.canProvisionEmployeeLogin(unlinkedEmp))
        assertFalse("Already linked employee must not offer Create Login Account", owner.canProvisionEmployeeLogin(linkedEmp))
        assertFalse("Already linked employee must not offer Create Login Account", admin.canProvisionEmployeeLogin(linkedEmp))
        assertFalse("SUB_ADMIN cannot provision existing employee login accounts", subAdmin.canProvisionEmployeeLogin(unlinkedEmp))
        assertFalse(teacher.canProvisionEmployeeLogin(unlinkedEmp))
        assertFalse(staff.canProvisionEmployeeLogin(unlinkedEmp))
        assertFalse(studentMember.canProvisionEmployeeLogin(unlinkedEmp))

        // Student provisioning: OWNER, active ADMIN, and active SUB_ADMIN, ONLY when portalAuthUid is blank
        assertTrue(owner.canProvisionStudentLogin(unlinkedStudent))
        assertTrue(admin.canProvisionStudentLogin(unlinkedStudent))
        assertTrue(subAdmin.canProvisionStudentLogin(unlinkedStudent))
        assertFalse("Already linked student must not offer Create Login Account", owner.canProvisionStudentLogin(linkedStudent))
        assertFalse(teacher.canProvisionStudentLogin(unlinkedStudent))
        assertFalse(staff.canProvisionStudentLogin(unlinkedStudent))
        assertFalse(studentMember.canProvisionStudentLogin(unlinkedStudent))

        // Department name "Sub-Admin" must NEVER grant SUB_ADMIN role in EduRepository
        repository.insertEmployee(unlinkedEmp)
        val cachedUser = db.appDao().getUserById("harshla004")
        assertNotNull(cachedUser)
        assertEquals(
            "Employee department 'Sub-Admin' must never infer privileged SUB_ADMIN role",
            UserRole.EMPLOYEE,
            cachedUser!!.role
        )

        val cloudEmp = EmployeeEntity(
            employeeId = "EMP-CLOUD-9",
            name = "Cloud Staff",
            contactNo = "9999911111",
            department = "Sub-Admin",
            dateOfJoining = "2026-02-01"
        )
        repository.upsertEmployeeFromCloud(cloudEmp)
        val cloudCachedUser = db.appDao().getUserById("emp-cloud-9")
        assertNotNull(cloudCachedUser)
        assertEquals(UserRole.EMPLOYEE, cloudCachedUser!!.role)
    }

    @Test
    fun `linking existing employee and student records preserves all data without creating duplicates or wiping auth links`() = runBlocking {
        val emp = EmployeeEntity(
            employeeId = "HARSHLA004",
            name = "Harsh Sharma",
            contactNo = "9876543210",
            email = "harsh@example.com",
            department = "Operations",
            branchName = "Noida Branch",
            dateOfJoining = "2026-01-10"
        )
        repository.insertEmployee(emp)
        repository.updateEmployeeAuthUidLocal("HARSHLA004", "uid_harsh_123")

        val allEmps = db.appDao().getAllEmployeesFlow().first()
        assertEquals("Linking authUid must not create duplicate employee rows", 1, allEmps.size)
        assertEquals("uid_harsh_123", allEmps.first().authUid)
        assertEquals("Harsh Sharma", allEmps.first().name)
        assertEquals("Noida Branch", allEmps.first().branchName)

        // Updating an employee whose local copy has blank authUid must omit authUid from Firestore update map
        assertFalse(emp.toFirestoreDoc().toUpdateMap().containsKey("authUid"))
        assertEquals("uid_harsh_123", allEmps.first().toFirestoreDoc().toUpdateMap()["authUid"])

        val student = StudentEntity(
            admissionNo = "STU-2026-777",
            name = "Meera Kapoor",
            contactNo = "9811122233",
            address = "Gurugram",
            courseName = "UI/UX Design Masterclass",
            branchName = "Gurugram Branch",
            batchName = "Batch B",
            dateOfJoining = "2026-02-05",
            courseDuration = "6 Months",
            totalFees = 45000.0,
            paidFees = 15000.0,
            pendingFees = 30000.0,
            paymentPlan = "PART PAYMENT",
            installmentCount = 3,
            assignedTeacherId = "HARSHLA004",
            assignedTeacherName = "Harsh Sharma",
            userId = "meera777"
        )
        repository.insertStudent(student, creatorId = "OWNER")
        repository.updateStudentPortalAuthLocal("STU-2026-777", "uid_meera_777", "MEERA777")

        val allStudents = db.appDao().getAllStudentsFlow().first()
        assertEquals("Linking portalAuthUid must not create duplicate student rows", 1, allStudents.size)
        val linkedStu = allStudents.first()
        assertEquals("uid_meera_777", linkedStu.portalAuthUid)
        assertEquals("meera777", linkedStu.userId)
        assertEquals(45000.0, linkedStu.totalFees, 0.001)
        assertEquals(15000.0, linkedStu.paidFees, 0.001)
        assertEquals(30000.0, linkedStu.pendingFees, 0.001)

        // Unlinked student update map omits portalAuthUid; linked student preserves it
        assertFalse(student.toFirestoreDoc().toUpdateMap().containsKey("portalAuthUid"))
        assertEquals("uid_meera_777", linkedStu.toFirestoreDoc().toUpdateMap()["portalAuthUid"])
    }

    @Test
    fun `Room MIGRATION_11_12 preserves existing employees and students while adding Firebase Auth link columns`() {
        val dbName = "migration_11_12_test.db"
        context.deleteDatabase(dbName)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(11) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `employees` (
                                `employeeId` TEXT NOT NULL PRIMARY KEY,
                                `name` TEXT NOT NULL,
                                `contactNo` TEXT NOT NULL,
                                `email` TEXT NOT NULL,
                                `department` TEXT NOT NULL,
                                `branchName` TEXT NOT NULL,
                                `dateOfJoining` TEXT NOT NULL,
                                `canManageStudents` INTEGER NOT NULL,
                                `canViewFees` INTEGER NOT NULL,
                                `canMarkAttendance` INTEGER NOT NULL,
                                `photoUri` TEXT NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `students` (
                                `admissionNo` TEXT NOT NULL PRIMARY KEY,
                                `name` TEXT NOT NULL,
                                `contactNo` TEXT NOT NULL,
                                `address` TEXT NOT NULL,
                                `fatherName` TEXT NOT NULL,
                                `motherName` TEXT NOT NULL,
                                `studentPhotoUri` TEXT NOT NULL,
                                `aadhaarCardUri` TEXT NOT NULL,
                                `courseName` TEXT NOT NULL,
                                `branchName` TEXT NOT NULL,
                                `batchName` TEXT NOT NULL,
                                `batchTiming` TEXT NOT NULL,
                                `dateOfJoining` TEXT NOT NULL,
                                `courseDuration` TEXT NOT NULL,
                                `totalFees` REAL NOT NULL,
                                `paidFees` REAL NOT NULL,
                                `pendingFees` REAL NOT NULL,
                                `paymentPlan` TEXT NOT NULL,
                                `installmentCount` INTEGER NOT NULL,
                                `assignedTeacherId` TEXT NOT NULL,
                                `assignedTeacherName` TEXT NOT NULL,
                                `userId` TEXT NOT NULL,
                                `nextDueDate` TEXT NOT NULL,
                                `monthlyFeeAmount` REAL NOT NULL,
                                `status` TEXT NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            "INSERT INTO `employees` VALUES ('HARSHLA004', 'Harsh Sharma', '9876543210', '', 'Operations', 'Main Campus (Delhi)', '2026-01-10', 1, 0, 1, '')"
                        )
                        db.execSQL(
                            "INSERT INTO `students` VALUES ('STU-2026-501', 'Aarav Verma', '9811122233', 'Delhi', '', '', '', '', 'Web Dev', 'Main Campus (Delhi)', 'Batch A', '', '2026-01-15', '6 Months', 50000.0, 15000.0, 35000.0, 'PART PAYMENT', 3, 'HARSHLA004', 'Harsh Sharma', 'aarav501', '2026-02-15', 11666.0, 'ACTIVE')"
                        )
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        val sqliteDb = helper.writableDatabase
        AppDatabase.MIGRATION_11_12.migrate(sqliteDb)

        sqliteDb.query("SELECT employeeId, name, authUid FROM employees WHERE employeeId = 'HARSHLA004'").use { c ->
            assertTrue("Existing employee row must survive MIGRATION_11_12", c.moveToFirst())
            assertEquals("HARSHLA004", c.getString(0))
            assertEquals("Harsh Sharma", c.getString(1))
            assertEquals("", c.getString(2))
        }
        sqliteDb.query("SELECT admissionNo, totalFees, portalAuthUid, assignedTeacherUid FROM students WHERE admissionNo = 'STU-2026-501'").use { c ->
            assertTrue("Existing student row must survive MIGRATION_11_12", c.moveToFirst())
            assertEquals("STU-2026-501", c.getString(0))
            assertEquals(50000.0, c.getDouble(1), 0.001)
            assertEquals("", c.getString(2))
            assertEquals("", c.getString(3))
        }
        helper.close()
        context.deleteDatabase(dbName)
    }
}


