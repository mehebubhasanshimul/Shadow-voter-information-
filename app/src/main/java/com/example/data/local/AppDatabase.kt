package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        VoterEntity::class,
        DistrictManifestEntity::class,
        LoadErrorLogEntity::class,
        SavedVoterEntity::class,
        CandidateEntity::class,
        SearchHistoryEntity::class,
        AppSettingEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun voterDao(): VoterDao
    abstract fun manifestDao(): ManifestDao
    abstract fun errorLogDao(): ErrorLogDao
    abstract fun savedVoterDao(): SavedVoterDao
    abstract fun candidateDao(): CandidateDao
    abstract fun searchHistoryDao(): SearchHistoryDao
    abstract fun settingsDao(): SettingsDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "shadow_voter_emerald_2027.db",
                ).fallbackToDestructiveMigration(dropAllTables = true).build().also { INSTANCE = it }
            }
    }
}
