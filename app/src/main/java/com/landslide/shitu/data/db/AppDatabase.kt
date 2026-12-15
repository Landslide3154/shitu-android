package com.landslide.shitu.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

class Converters {
    @TypeConverter fun modeToString(v: Mode) = v.name
    @TypeConverter fun stringToMode(s: String) = Mode.valueOf(s)

    @TypeConverter fun ruleStateToString(v: RuleState) = v.name
    @TypeConverter fun stringToRuleState(s: String) = RuleState.valueOf(s)

    @TypeConverter fun itemStatusToString(v: ItemStatus) = v.name
    @TypeConverter fun stringToItemStatus(s: String) = ItemStatus.valueOf(s)

    @TypeConverter fun logResultToString(v: LogResult) = v.name
    @TypeConverter fun stringToLogResult(s: String) = LogResult.valueOf(s)
}

@Database(
    entities = [RuleEntity::class, ItemEntity::class, LogEntity::class, CopiedEntity::class],
    version = 6,
    exportSchema = false,
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun ruleDao(): RuleDao
    abstract fun itemDao(): ItemDao
    abstract fun logDao(): LogDao
    abstract fun copiedDao(): CopiedDao

    companion object {
        const val NAME = "shitu.db"

        /**
         * 2 → 3：规则表加「按内容命名」开关。
         * 老规则一律写成 0（关闭）——升级后不会有人被悄悄改名；新规则由 Kotlin 默认值打开。
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE rules ADD COLUMN contentRename INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** 3 → 4：新增「已复制过的内容」账本（空表，不动任何老数据）。 */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS copied (" +
                        "fingerprint TEXT NOT NULL PRIMARY KEY, " +
                        "ruleId INTEGER NOT NULL, " +
                        "dstPath TEXT, " +
                        "firstSeenAt INTEGER NOT NULL)",
                )
            }
        }

        /** 4 → 5：规则表加「目标按 App 分子目录」「最近 N 天」「大于 N KB」三个可选条件（老规则一律 0/关）。 */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE rules ADD COLUMN dstSubdirApp INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE rules ADD COLUMN minAgeDays INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE rules ADD COLUMN minSizeKb INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** 5 → 6：规则表加「上次扫描诊断」字段（老规则补零/空，不影响搬运）。 */
        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE rules ADD COLUMN lastScanned INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE rules ADD COLUMN lastEligible INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE rules ADD COLUMN lastWaiting INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE rules ADD COLUMN lastSkipped INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE rules ADD COLUMN lastScanError TEXT")
            }
        }

        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, NAME)
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()
    }
}
