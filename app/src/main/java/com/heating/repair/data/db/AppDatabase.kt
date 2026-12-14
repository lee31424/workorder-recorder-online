package com.heating.repair.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.heating.repair.data.dao.HistoryDao
import com.heating.repair.data.dao.TicketDao
import com.heating.repair.data.entity.HistoryEntity
import com.heating.repair.data.entity.TicketEntity

@Database(
    entities = [TicketEntity::class, HistoryEntity::class],
    version = AppDatabase.DB_VERSION,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun ticketDao(): TicketDao
    abstract fun historyDao(): HistoryDao

    companion object {
        /** 改表必须 +1 并补 Migration，否则老用户升级会崩溃 */
        const val DB_VERSION = 6
        const val DB_NAME = "heating-repair.db"

        /** v1 -> v2：状态只有两种，「已联系」并入「未完成」 */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("UPDATE tickets SET status = '未完成' WHERE status = '已联系'")
            }
        }

        /** v2 -> v3：增加同步用的字段快照 */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tickets ADD COLUMN syncedSnapshot TEXT NOT NULL DEFAULT ''")
            }
        }

        /** v4 -> v5：历史记录同步标记 */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE ticket_history ADD COLUMN synced INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v5 -> v6：新增上门时间、处理结果、结果备注 */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE tickets ADD COLUMN visitAt INTEGER")
                db.execSQL("ALTER TABLE tickets ADD COLUMN resultType TEXT")
                db.execSQL("ALTER TABLE tickets ADD COLUMN resultNote TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_tickets_visitAt ON tickets(visitAt)")
            }
        }

        /** v3 -> v4：操作历史记录操作人 */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE ticket_history ADD COLUMN operator TEXT NOT NULL DEFAULT ''")
            }
        }

        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DB_NAME
                )
                    .addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6
                    )
                    .build()
                    .also { instance = it }
            }
    }
}
