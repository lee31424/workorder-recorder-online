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
        const val DB_VERSION = 3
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

        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DB_NAME
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { instance = it }
            }
    }
}
