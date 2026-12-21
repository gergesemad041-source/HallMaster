package com.hallmaster.app.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface HallProfileDao {
    @Query("SELECT * FROM hall_profiles ORDER BY id ASC")
    fun observeAll(): Flow<List<HallProfileEntity>>

    @Query("SELECT * FROM hall_profiles ORDER BY id ASC")
    suspend fun getAll(): List<HallProfileEntity>

    @Query("SELECT * FROM hall_profiles WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): HallProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(profile: HallProfileEntity): Long

    @Update
    suspend fun update(profile: HallProfileEntity)

    @Delete
    suspend fun delete(profile: HallProfileEntity)
}

@Dao
interface PcDeviceDao {
    @Query("SELECT * FROM pc_devices WHERE hallId = :hallId ORDER BY name ASC")
    fun observeByHall(hallId: Long): Flow<List<PcDeviceEntity>>

    @Query("SELECT * FROM pc_devices WHERE hallId = :hallId ORDER BY name ASC")
    suspend fun getByHall(hallId: Long): List<PcDeviceEntity>

    @Query("SELECT * FROM pc_devices WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): PcDeviceEntity?

    @Query("SELECT * FROM pc_devices WHERE hallId = :hallId AND deviceId = :deviceId LIMIT 1")
    suspend fun findByDeviceId(hallId: Long, deviceId: String): PcDeviceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(device: PcDeviceEntity): Long

    @Update
    suspend fun update(device: PcDeviceEntity)

    @Delete
    suspend fun delete(device: PcDeviceEntity)

    @Query("UPDATE pc_devices SET isOnline = :online, lastSeenAt = :seenAt WHERE id = :id")
    suspend fun updateOnlineState(id: Long, online: Boolean, seenAt: Long)

    @Query(
        "UPDATE pc_devices SET isOnline = :online, blackoutActive = :blackout, volume = :volume, muted = :muted, lastSeenAt = :seenAt WHERE id = :id"
    )
    suspend fun updateLiveTelemetry(
        id: Long,
        online: Boolean,
        blackout: Boolean,
        volume: Int,
        muted: Boolean,
        seenAt: Long
    )
}

@Dao
interface TvDeviceDao {
    @Query("SELECT * FROM tv_devices WHERE hallId = :hallId ORDER BY name ASC")
    fun observeByHall(hallId: Long): Flow<List<TvDeviceEntity>>

    @Query("SELECT * FROM tv_devices WHERE hallId = :hallId ORDER BY name ASC")
    suspend fun getByHall(hallId: Long): List<TvDeviceEntity>

    @Query("SELECT * FROM tv_devices WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): TvDeviceEntity?

    @Query("SELECT * FROM tv_devices WHERE hallId = :hallId AND identityKey = :identityKey LIMIT 1")
    suspend fun findByIdentity(hallId: Long, identityKey: String): TvDeviceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(device: TvDeviceEntity): Long

    @Update
    suspend fun update(device: TvDeviceEntity)

    @Delete
    suspend fun delete(device: TvDeviceEntity)
}

@Dao
interface SceneDao {
    @Query("SELECT * FROM input_scenes WHERE hallId = :hallId ORDER BY id ASC")
    fun observeInputScenes(hallId: Long): Flow<List<InputSceneEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertInputScene(scene: InputSceneEntity): Long

    @Delete
    suspend fun deleteInputScene(scene: InputSceneEntity)

    @Query("SELECT * FROM input_scene_mappings WHERE sceneId = :sceneId")
    suspend fun getMappingsForScene(sceneId: Long): List<InputSceneMappingEntity>

    @Query("SELECT * FROM input_scene_mappings")
    fun observeAllMappings(): Flow<List<InputSceneMappingEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMapping(mapping: InputSceneMappingEntity): Long

    @Query("DELETE FROM input_scene_mappings WHERE sceneId = :sceneId")
    suspend fun deleteMappingsForScene(sceneId: Long)

    @Query("SELECT * FROM hall_scenes WHERE hallId = :hallId ORDER BY id ASC")
    fun observeHallScenes(hallId: Long): Flow<List<HallSceneEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHallScene(scene: HallSceneEntity): Long

    @Delete
    suspend fun deleteHallScene(scene: HallSceneEntity)
}
