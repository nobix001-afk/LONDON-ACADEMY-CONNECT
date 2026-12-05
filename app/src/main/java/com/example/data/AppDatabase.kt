package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.dao.AppDao
import com.example.data.model.*

@Database(
    entities = [
        UserEntity::class,
        EmployeeEntity::class,
        StudentEntity::class,
        EmployeeAttendanceEntity::class,
        StudentAttendanceEntity::class,
        FeePaymentEntity::class,
        FeeInstallmentEntity::class,
        AppNotificationEntity::class,
        HolidayEntity::class,
        OfficeSettingsEntity::class,
        EmployeeCategoryEntity::class,
        AuditLogEntity::class,
        CourseEntity::class,
        BranchEntity::class,
        StudentInterviewEntity::class
    ],
    version = 12,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun appDao(): AppDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        /**
         * Non-destructive migration from v8 to v9: ensures student_interviews table exists
         * without dropping any existing student, fee, or attendance data.
         */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `student_interviews` (
                        `interviewId` TEXT NOT NULL,
                        `admissionNo` TEXT NOT NULL,
                        `studentName` TEXT NOT NULL,
                        `courseName` TEXT NOT NULL,
                        `companyName` TEXT NOT NULL,
                        `jobRole` TEXT NOT NULL,
                        `interviewDate` TEXT NOT NULL,
                        `interviewLocation` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `remarks` TEXT NOT NULL,
                        `addedBy` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`interviewId`)
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * Non-destructive migration from v9 to v10: widens legacy 10m geofence default to 50m
         * to avoid false GPS rejections, while leaving all user data and custom radii intact.
         */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "UPDATE `office_settings` SET `allowedRadiusMeters` = 50.0 WHERE `allowedRadiusMeters` = 10.0"
                )
            }
        }

        /**
         * Non-destructive migration from v10 to v11: removes the legacy `password` column from the
         * local `users` cache table so no passwords or password hashes are ever stored locally,
         * while preserving all non-secret profile rows and all other local tables intact.
         */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `users_new` (
                        `userId` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `role` TEXT NOT NULL,
                        `contactNo` TEXT NOT NULL,
                        `email` TEXT NOT NULL,
                        `isActive` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`userId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO `users_new` (`userId`, `name`, `role`, `contactNo`, `email`, `isActive`, `createdAt`)
                    SELECT `userId`, `name`, `role`, `contactNo`, `email`, `isActive`, `createdAt`
                    FROM `users`
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE `users`")
                db.execSQL("ALTER TABLE `users_new` RENAME TO `users`")
            }
        }

        /**
         * Non-destructive migration from v11 to v12: adds Firebase Auth link columns
         * (`authUid` on employees; `portalAuthUid` and `assignedTeacherUid` on students)
         * while preserving all existing employee, student, fee, and attendance records.
         */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `employees` ADD COLUMN `authUid` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `students` ADD COLUMN `portalAuthUid` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `students` ADD COLUMN `assignedTeacherUid` TEXT NOT NULL DEFAULT ''")
            }
        }

        val ALL_MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12
        )

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "london_academy_connect.db"
                )
                    .addMigrations(*ALL_MIGRATIONS)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
