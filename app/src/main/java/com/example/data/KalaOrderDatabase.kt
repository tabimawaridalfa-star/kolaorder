package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        MenuItemEntity::class,
        OrderEntity::class,
        BotSettingsEntity::class,
        BotContactStateEntity::class,
        BotActivityLogEntity::class,
        CashflowEntryEntity::class,
    ],
    version = 5,
    exportSchema = false,
)
abstract class KalaOrderDatabase : RoomDatabase() {
    abstract fun menuItemDao(): MenuItemDao
    abstract fun orderDao(): OrderDao
    abstract fun botSettingsDao(): BotSettingsDao
    abstract fun botContactStateDao(): BotContactStateDao
    abstract fun botActivityLogDao(): BotActivityLogDao
    abstract fun cashflowDao(): CashflowDao

    companion object {
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE orders ADD COLUMN paymentMethod TEXT NOT NULL DEFAULT 'TUNAI'")
                db.execSQL("ALTER TABLE orders ADD COLUMN paidAmount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE orders ADD COLUMN isPaid INTEGER NOT NULL DEFAULT 1")
            }
        }

        @Volatile
        private var INSTANCE: KalaOrderDatabase? = null

        fun getInstance(context: Context): KalaOrderDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    KalaOrderDatabase::class.java,
                    "kalaorder_kasir.db",
                )
                    .addMigrations(MIGRATION_4_5)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
