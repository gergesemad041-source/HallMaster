package com.hallmaster.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        HallProfileEntity::class,
        PcDeviceEntity::class,
        TvDeviceEntity::class,
        InputSceneEntity::class,
        InputSceneMappingEntity::class,
        HallSceneEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class HallMasterDatabase : RoomDatabase() {
    abstract fun hallProfileDao(): HallProfileDao
    abstract fun pcDeviceDao(): PcDeviceDao
    abstract fun tvDeviceDao(): TvDeviceDao
    abstract fun sceneDao(): SceneDao

    companion object {
        @Volatile
        private var instance: HallMasterDatabase? = null

        fun getInstance(context: Context): HallMasterDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    HallMasterDatabase::class.java,
                    "hallmaster.db"
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { instance = it }
            }
        }
    }
}
