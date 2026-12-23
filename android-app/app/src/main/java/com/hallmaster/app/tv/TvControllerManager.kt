package com.hallmaster.app.tv

import com.hallmaster.app.data.db.TvBrand
import com.hallmaster.app.data.db.TvDeviceEntity
import com.hallmaster.app.data.repository.HallRepository
import com.hallmaster.app.diagnostics.DebugLogger
import com.hallmaster.app.tv.drivers.AndroidTvDriver
import com.hallmaster.app.tv.drivers.GenericFallbackDriver
import com.hallmaster.app.tv.drivers.LgWebOsDriver
import com.hallmaster.app.tv.drivers.SamsungTizenDriver
import com.hallmaster.app.tv.drivers.SonyBraviaDriver
import com.hallmaster.app.tv.drivers.PhilipsJointSpaceDriver
import com.hallmaster.app.tv.drivers.RokuDriver
import com.hallmaster.app.tv.drivers.VidaaDriver
import org.json.JSONArray

class TvDriverRegistry {
    val lgDriver = LgWebOsDriver()
    val samsungDriver = SamsungTizenDriver()
    val androidTvDriver = AndroidTvDriver()
    val vidaaDriver = VidaaDriver()
    val sonyDriver = SonyBraviaDriver()
    val rokuDriver = RokuDriver()
    val philipsDriver = PhilipsJointSpaceDriver()
    val genericDriver = GenericFallbackDriver()

    fun driverFor(brand: TvBrand): TvDriver {
        return when (brand) {
            TvBrand.LG_WEBOS -> lgDriver
            TvBrand.SAMSUNG_TIZEN -> samsungDriver
            TvBrand.ANDROID_TV -> androidTvDriver
            TvBrand.VIDAA -> vidaaDriver
            TvBrand.SONY_BRAVIA -> sonyDriver
            TvBrand.ROKU -> rokuDriver
            TvBrand.PHILIPS_JOINTSPACE -> philipsDriver
            TvBrand.GENERIC -> genericDriver
        }
    }
}

class TvControllerManager(
    private val repository: HallRepository,
    val registry: TvDriverRegistry = TvDriverRegistry()
) {
    fun supportsBrand(brand: TvBrand): Boolean = true

    suspend fun initiatePairingPromptIfNeeded(tv: TvDeviceEntity): TvCommandResult {
        val driver = registry.driverFor(tv.tvBrand())
        return when (driver) {
            is AndroidTvDriver -> driver.initiatePairingPrompt(tv)
            is VidaaDriver -> driver.pair(tv, pin = null)
            is SonyBraviaDriver -> driver.pair(tv, pin = null)
            else -> TvCommandResult(ok = true, message = "جاهز للاقتران")
        }
    }

    suspend fun pair(
        tv: TvDeviceEntity,
        pin: String? = null,
        onStatusMessage: (String) -> Unit = {}
    ): TvCommandResult {
        val driver = registry.driverFor(tv.tvBrand())
        val res = driver.pair(tv, pin, onStatusMessage)
        persistUpdates(tv, res, updatedPsk = if (driver is SonyBraviaDriver && res.ok) res.updatedToken else null)
        return res
    }

    suspend fun powerOff(tv: TvDeviceEntity): TvCommandResult {
        val driver = registry.driverFor(tv.tvBrand())
        val res = driver.powerOff(tv)
        persistUpdates(tv, res)
        return res
    }

    suspend fun fetchInputs(tv: TvDeviceEntity): Result<List<TvInputOption>> {
        val driver = registry.driverFor(tv.tvBrand())
        val res = driver.listInputs(tv)
        res.onSuccess { inputs ->
            if (inputs.isNotEmpty()) {
                val arr = JSONArray()
                inputs.forEach { arr.put(it.id) }
                repository.saveTv(tv.copy(availableInputsJson = arr.toString(), isOnline = true, lastSeenAt = System.currentTimeMillis()))
            }
        }
        return res
    }

    suspend fun switchInput(tv: TvDeviceEntity, inputId: String): TvCommandResult {
        val driver = registry.driverFor(tv.tvBrand())
        val res = driver.switchInput(tv, inputId)
        persistUpdates(tv, res, newInput = if (res.ok) inputId else null)
        return res
    }

    suspend fun setMute(tv: TvDeviceEntity, mute: Boolean): TvCommandResult {
        val driver = registry.driverFor(tv.tvBrand())
        val res = driver.setMute(tv, mute)
        persistUpdates(tv, res)
        return res
    }

    suspend fun volumeUp(tv: TvDeviceEntity): TvCommandResult {
        val driver = registry.driverFor(tv.tvBrand())
        val res = driver.volumeUp(tv)
        persistUpdates(tv, res)
        return res
    }

    suspend fun volumeDown(tv: TvDeviceEntity): TvCommandResult {
        val driver = registry.driverFor(tv.tvBrand())
        val res = driver.volumeDown(tv)
        persistUpdates(tv, res)
        return res
    }

    private suspend fun persistUpdates(
        tv: TvDeviceEntity,
        res: TvCommandResult,
        newInput: String? = null,
        updatedPsk: String? = null
    ) {
        val token = res.updatedToken?.takeIf { it.isNotBlank() } ?: tv.pairingToken
        val psk = updatedPsk?.takeIf { it.isNotBlank() } ?: tv.psk
        val inputsJson = res.fetchedInputs?.takeIf { it.isNotEmpty() }?.let { list ->
            JSONArray().apply { list.forEach { put(it.id) } }.toString()
        } ?: tv.availableInputsJson

        val updated = tv.copy(
            pairingToken = token,
            psk = psk,
            availableInputsJson = inputsJson,
            lastInput = newInput ?: tv.lastInput,
            isOnline = if (res.ok) true else tv.isOnline,
            lastSeenAt = if (res.ok) System.currentTimeMillis() else tv.lastSeenAt
        )
        if (updated != tv) {
            repository.saveTv(updated)
            if (res.updatedToken != null) {
                DebugLogger.info("TvManager", "تم حفظ مفتاح اقتران ${tv.name} في قاعدة البيانات")
            }
        }
    }
}
