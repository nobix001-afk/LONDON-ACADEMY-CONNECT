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
}
