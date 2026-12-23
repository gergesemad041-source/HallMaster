package com.hallmaster.app.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class PcTransportMode(val labelAr: String) {
    AUTO("تلقائي (واي فاي ثم بلوتوث)"),
    WIFI("واي فاي / LAN فقط"),
    BLUETOOTH("بلوتوث كلاسيكي فقط")
}

enum class TvBrand(val labelAr: String, val defaultPort: Int) {
    LG_WEBOS("LG webOS", 3001),
    SAMSUNG_TIZEN("Samsung Tizen", 8002),
    ANDROID_TV("Android TV / Google TV", 6466),
    VIDAA("VIDAA (Toshiba / Hisense)", 36669),
    SONY_BRAVIA("Sony Bravia", 80),
    ROKU("Roku TV", 8060),
    PHILIPS_JOINTSPACE("Philips Smart TV", 1925),
    GENERIC("شاشة ذكية أخرى", 80)
}

@Entity(tableName = "hall_profiles")
data class HallProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "pc_devices",
    foreignKeys = [
        ForeignKey(
            entity = HallProfileEntity::class,
            parentColumns = ["id"],
            childColumns = ["hallId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("hallId"), Index(value = ["hallId", "deviceId"], unique = true)]
)
data class PcDeviceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val hallId: Long,
    val deviceId: String,
    val name: String,
    val mac: String = "",
    val ipAddress: String = "",
    val httpPort: Int = 8765,
    val connectionPin: String = "1234",
    val bluetoothAddress: String = "",
    val bluetoothName: String = "",
    val preferredTransport: String = PcTransportMode.AUTO.name,
    val isOnline: Boolean = false,
    val blackoutActive: Boolean = false,
    val volume: Int = 50,
    val muted: Boolean = false,
    val lastSeenAt: Long = 0L
) {
    fun transportMode(): PcTransportMode =
        runCatching { PcTransportMode.valueOf(preferredTransport) }.getOrDefault(PcTransportMode.AUTO)
}

@Entity(
    tableName = "tv_devices",
    foreignKeys = [
        ForeignKey(
            entity = HallProfileEntity::class,
            parentColumns = ["id"],
            childColumns = ["hallId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("hallId"), Index(value = ["hallId", "identityKey"], unique = true)]
)
data class TvDeviceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val hallId: Long,
    val identityKey: String,
    val brand: String,
    val name: String,
    val ipAddress: String,
    val port: Int,
    val mac: String = "",
    val pairingToken: String = "",
    val psk: String = "0000",
    val availableInputsJson: String = "[\"HDMI 1\",\"HDMI 2\",\"HDMI 3\",\"HDMI 4\",\"AV\",\"TV\"]",
    val lastInput: String = "",
    val useAdbFallback: Boolean = false,
    val isOnline: Boolean = false,
    val lastSeenAt: Long = 0L
) {
    fun tvBrand(): TvBrand =
        runCatching { TvBrand.valueOf(brand) }.getOrDefault(TvBrand.GENERIC)
}

@Entity(
    tableName = "input_scenes",
    foreignKeys = [
        ForeignKey(
            entity = HallProfileEntity::class,
            parentColumns = ["id"],
            childColumns = ["hallId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("hallId")]
)
data class InputSceneEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val hallId: Long,
    val name: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "input_scene_mappings",
    foreignKeys = [
        ForeignKey(
            entity = InputSceneEntity::class,
            parentColumns = ["id"],
            childColumns = ["sceneId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = TvDeviceEntity::class,
            parentColumns = ["id"],
            childColumns = ["tvDeviceId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("sceneId"), Index("tvDeviceId"), Index(value = ["sceneId", "tvDeviceId"], unique = true)]
)
data class InputSceneMappingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sceneId: Long,
    val tvDeviceId: Long,
    val targetInput: String
)

@Entity(
    tableName = "hall_scenes",
    foreignKeys = [
        ForeignKey(
            entity = HallProfileEntity::class,
            parentColumns = ["id"],
            childColumns = ["hallId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("hallId")]
)
data class HallSceneEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val hallId: Long,
    val name: String,
    val powerOffTvs: Boolean = true,
    val pcAction: String = "SHUTDOWN", // NONE, SHUTDOWN, RESTART, SLEEP, BLACKOUT
    val mutePcs: Boolean = false,
    val pcDelayMinutes: Int = 0,
    val inputSceneId: Long? = null,
    val createdAt: Long = System.currentTimeMillis()
)
