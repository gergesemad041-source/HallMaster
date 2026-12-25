package com.hallmaster.app.data.repository

import com.hallmaster.app.data.db.HallMasterDatabase
import com.hallmaster.app.data.db.HallProfileEntity
import com.hallmaster.app.data.db.HallSceneEntity
import com.hallmaster.app.data.db.InputSceneEntity
import com.hallmaster.app.data.db.InputSceneMappingEntity
import com.hallmaster.app.data.db.PcDeviceEntity
import com.hallmaster.app.data.db.TvDeviceEntity
import kotlinx.coroutines.flow.Flow

class HallRepository(private val db: HallMasterDatabase) {
    private val hallDao = db.hallProfileDao()
    private val pcDao = db.pcDeviceDao()
    private val tvDao = db.tvDeviceDao()
    private val sceneDao = db.sceneDao()

    fun observeHalls(): Flow<List<HallProfileEntity>> = hallDao.observeAll()
    suspend fun getAllHalls(): List<HallProfileEntity> = hallDao.getAll()
    fun observePcs(hallId: Long): Flow<List<PcDeviceEntity>> = pcDao.observeByHall(hallId)
    fun observeTvs(hallId: Long): Flow<List<TvDeviceEntity>> = tvDao.observeByHall(hallId)
    fun observeInputScenes(hallId: Long): Flow<List<InputSceneEntity>> = sceneDao.observeInputScenes(hallId)
    fun observeAllMappings(): Flow<List<InputSceneMappingEntity>> = sceneDao.observeAllMappings()
    fun observeHallScenes(hallId: Long): Flow<List<HallSceneEntity>> = sceneDao.observeHallScenes(hallId)

    suspend fun ensureDefaultHall(): HallProfileEntity {
        val all = hallDao.getAll()
        if (all.isNotEmpty()) return all.first()
        val id = hallDao.insert(HallProfileEntity(name = "القاعة الرئيسية", description = "القاعة الافتراضية"))
        // Default unified hall scene
        sceneDao.insertHallScene(
            HallSceneEntity(
                hallId = id,
                name = "إنهاء القاعة",
                powerOffTvs = true,
                pcAction = "SHUTDOWN",
                pcDelayMinutes = 0
            )
        )
        return hallDao.getById(id) ?: HallProfileEntity(id = id, name = "القاعة الرئيسية")
    }

    suspend fun createHall(name: String, description: String = ""): Long {
        val id = hallDao.insert(HallProfileEntity(name = name.trim(), description = description.trim()))
        sceneDao.insertHallScene(
            HallSceneEntity(
                hallId = id,
                name = "إنهاء القاعة",
                powerOffTvs = true,
                pcAction = "SHUTDOWN",
                pcDelayMinutes = 0
            )
        )
        return id
    }

    suspend fun updateHall(profile: HallProfileEntity) = hallDao.update(profile)

    suspend fun deleteHall(profile: HallProfileEntity) = hallDao.delete(profile)

    suspend fun getPcs(hallId: Long): List<PcDeviceEntity> = pcDao.getByHall(hallId)
    suspend fun getPcById(id: Long): PcDeviceEntity? = pcDao.getById(id)

    suspend fun upsertDiscoveredPc(
        hallId: Long,
        deviceId: String,
        name: String,
        mac: String,
        ipAddress: String,
        httpPort: Int,
        defaultPin: String,
        bluetoothAddress: String = ""
    ): PcDeviceEntity {
        val existing = pcDao.findByDeviceId(hallId, deviceId)
        val now = System.currentTimeMillis()
        val updated = if (existing != null) {
            existing.copy(
                name = existing.name.ifBlank { name },
                mac = mac.ifBlank { existing.mac },
                ipAddress = ipAddress.ifBlank { existing.ipAddress },
                httpPort = httpPort,
                bluetoothAddress = bluetoothAddress.ifBlank { existing.bluetoothAddress },
                isOnline = true,
                lastSeenAt = now
            )
        } else {
            PcDeviceEntity(
                hallId = hallId,
                deviceId = deviceId,
                name = name,
                mac = mac,
                ipAddress = ipAddress,
                httpPort = httpPort,
                connectionPin = defaultPin,
                bluetoothAddress = bluetoothAddress,
                isOnline = true,
                lastSeenAt = now
            )
        }
        val rowId = pcDao.upsert(updated)
        return updated.copy(id = if (updated.id == 0L) rowId else updated.id)
    }

    suspend fun savePc(device: PcDeviceEntity): Long = pcDao.upsert(device)
    suspend fun deletePc(device: PcDeviceEntity) = pcDao.delete(device)

    suspend fun updatePcTelemetry(
        id: Long,
        online: Boolean,
        blackout: Boolean,
        volume: Int,
        muted: Boolean
    ) {
        pcDao.updateLiveTelemetry(id, online, blackout, volume, muted, System.currentTimeMillis())
    }

    suspend fun updatePcOnline(id: Long, online: Boolean) {
        pcDao.updateOnlineState(id, online, System.currentTimeMillis())
    }

    suspend fun getTvs(hallId: Long): List<TvDeviceEntity> = tvDao.getByHall(hallId)
    suspend fun saveTv(tv: TvDeviceEntity): Long {
        if (tv.id > 0L) {
            tvDao.update(tv)
            return tv.id
        }
        if (tv.identityKey.isNotBlank()) {
            val existing = tvDao.findByIdentity(tv.hallId, tv.identityKey)
            if (existing != null) {
                tvDao.update(tv.copy(id = existing.id))
                return existing.id
            }
        }
        return tvDao.upsert(tv)
    }
    suspend fun deleteTv(tv: TvDeviceEntity) = tvDao.delete(tv)

    suspend fun saveInputScene(hallId: Long, name: String, mappings: Map<Long, String>, existingId: Long = 0L): Long {
        val sceneId = sceneDao.insertInputScene(InputSceneEntity(id = existingId, hallId = hallId, name = name.trim()))
        sceneDao.deleteMappingsForScene(sceneId)
        mappings.forEach { (tvId, input) ->
            if (input.isNotBlank()) {
                sceneDao.upsertMapping(InputSceneMappingEntity(sceneId = sceneId, tvDeviceId = tvId, targetInput = input))
            }
        }
        return sceneId
    }

    suspend fun deleteInputScene(scene: InputSceneEntity) = sceneDao.deleteInputScene(scene)
    suspend fun getSceneMappings(sceneId: Long): List<InputSceneMappingEntity> = sceneDao.getMappingsForScene(sceneId)

    suspend fun saveHallScene(scene: HallSceneEntity): Long = sceneDao.insertHallScene(scene)
    suspend fun deleteHallScene(scene: HallSceneEntity) = sceneDao.deleteHallScene(scene)
}
