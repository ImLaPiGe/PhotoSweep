package com.photosweep.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [PhotoEntity::class, FeedbackEntity::class], version = 3, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun photoDao(): PhotoDao
    abstract fun feedbackDao(): FeedbackDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        /** v1.0.4 → 偏好学习版本：新增原始判定列与本地反馈表，保留已推理向量 */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE photos ADD COLUMN baseLabel TEXT")
                db.execSQL("ALTER TABLE photos ADD COLUMN baseScore REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE photos ADD COLUMN baseMargin REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE photos ADD COLUMN baseTier INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE photos ADD COLUMN baseReason TEXT")
                db.execSQL("ALTER TABLE photos ADD COLUMN baseReady INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `feedback` (" +
                        "`photoId` INTEGER NOT NULL, `label` INTEGER NOT NULL, `name` TEXT NOT NULL, " +
                        "`dateTaken` INTEGER NOT NULL, `category` TEXT, `createdAt` INTEGER NOT NULL, " +
                        "`vec` BLOB NOT NULL, PRIMARY KEY(`photoId`))"
                )
            }
        }

        /** v2 → v3：记录被“保留”偏好保护的照片，避免重复组成员被强制归为候选 */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE photos ADD COLUMN keepProtected INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "photosweep.db",
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3).fallbackToDestructiveMigration().build().also { instance = it }
            }
    }
}
