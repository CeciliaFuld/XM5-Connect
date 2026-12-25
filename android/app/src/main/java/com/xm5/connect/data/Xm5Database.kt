package com.xm5.connect.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Local-only SQLite database powered by Room for XM5 Connect.
 */
@Database(
    entities = [
        ListeningSessionEntity::class,
        SceneRuleEntity::class,
        MusicPlay::class
    ],
    version = 4,
    exportSchema = false
)
abstract class Xm5Database : RoomDatabase() {

    abstract fun musicDao(): MusicDao
    abstract fun xm5Dao(): Xm5Dao

    companion object {
        private val usageMigration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE listening_sessions ADD COLUMN headsetAddress TEXT")
                db.execSQL("ALTER TABLE listening_sessions ADD COLUMN batteryLevel INTEGER")
                db.execSQL("ALTER TABLE listening_sessions ADD COLUMN charging INTEGER")
                db.execSQL("ALTER TABLE listening_sessions ADD COLUMN playing INTEGER")
            }
        }

        // Room runs this migration and its schema validation in one transaction.
        private val reportMigration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE listening_sessions ADD COLUMN origin TEXT NOT NULL DEFAULT 'PHONE'")
                db.execSQL("CREATE TEMP TABLE battery_copy AS SELECT id, headsetAddress, startTimeMs, endTimeMs, batteryLevel, charging, ambientMode, ambientLevel, codec, isSample FROM listening_sessions WHERE batteryLevel IS NOT NULL")
                db.execSQL("UPDATE listening_sessions SET origin='BATTERY', playing=NULL, durationMinutes=0, averageVolumePercent=-1, sourceApp='', sourceDevice='', multipointUsed=0, eqPreset='UNKNOWN' WHERE batteryLevel IS NOT NULL")
                db.query("SELECT * FROM battery_copy EXCEPT SELECT id, headsetAddress, startTimeMs, endTimeMs, batteryLevel, charging, ambientMode, ambientLevel, codec, isSample FROM listening_sessions WHERE origin='BATTERY' AND playing IS NULL AND durationMinutes=0").use {
                    check(!it.moveToFirst()) { "电量历史校验失败，已取消收听记录迁移" }
                }
                db.execSQL("DELETE FROM listening_sessions WHERE batteryLevel IS NULL")
                db.execSQL("DROP TABLE battery_copy")
                db.execSQL("ALTER TABLE listening_sessions ADD COLUMN offsetMs INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val musicMigration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE music_plays (
                    id TEXT NOT NULL PRIMARY KEY, address TEXT NOT NULL, source TEXT NOT NULL,
                    startMs INTEGER NOT NULL, endMs INTEGER NOT NULL, title TEXT NOT NULL,
                    artist TEXT NOT NULL, album TEXT NOT NULL, player TEXT NOT NULL)""")
                db.execSQL("CREATE INDEX index_music_plays_address_startMs ON music_plays(address,startMs)")
            }
        }

        private const val DATABASE_NAME = "xm5_connect_local.db"

        @Volatile
        private var instance: Xm5Database? = null

        fun getInstance(context: Context): Xm5Database {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    Xm5Database::class.java,
                    DATABASE_NAME
                )
                    .addMigrations(usageMigration, reportMigration, musicMigration)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
