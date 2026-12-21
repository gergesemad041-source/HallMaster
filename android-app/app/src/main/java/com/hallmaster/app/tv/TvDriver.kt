package com.hallmaster.app.tv

import com.hallmaster.app.data.db.TvDeviceEntity

data class TvInputOption(
    val id: String,
    val label: String
)

data class TvCommandResult(
    val ok: Boolean,
    val message: String,
    val updatedToken: String? = null,
    val fetchedInputs: List<TvInputOption>? = null
)

enum class PairingRequirement {
    NONE,
    CONFIRM_ON_TV, // e.g., LG webOS PROMPT, Samsung Tizen Allow prompt
    ENTER_PIN      // e.g., Android TV 6-hex PIN, VIDAA 4-digit PIN
}

/**
 * Real Smart TV protocol driver contract.
 * Implemented by:
 * - Phase 3: LgWebOsDriver, AndroidTvDriver (+ ADB fallback), VidaaDriver
 * - Phase 4: SamsungTizenDriver, SonyBraviaDriver, GenericFallbackDriver
 */
interface TvDriver {
    val pairingRequirement: PairingRequirement

    /**
     * Performs protocol-native pairing with the TV.
     * - For LG webOS: triggers PROMPT on screen and waits for user approval -> returns client-key in [TvCommandResult.updatedToken].
     * - For Android TV / VIDAA: sends entered [pin] to complete pairing handshake.
     */
    suspend fun pair(
        device: TvDeviceEntity,
        pin: String? = null,
        onStatusMessage: (String) -> Unit = {}
    ): TvCommandResult

    suspend fun powerOff(device: TvDeviceEntity): TvCommandResult
    suspend fun listInputs(device: TvDeviceEntity): Result<List<TvInputOption>>
    suspend fun switchInput(device: TvDeviceEntity, inputId: String): TvCommandResult
    suspend fun setMute(device: TvDeviceEntity, mute: Boolean): TvCommandResult
    suspend fun setVolume(device: TvDeviceEntity, volume: Int): TvCommandResult
    suspend fun volumeUp(device: TvDeviceEntity): TvCommandResult
    suspend fun volumeDown(device: TvDeviceEntity): TvCommandResult
}
