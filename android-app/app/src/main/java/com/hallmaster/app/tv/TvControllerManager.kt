package com.hallmaster.app.tv

import com.hallmaster.app.data.db.TvBrand
import com.hallmaster.app.data.db.TvDeviceEntity
import com.hallmaster.app.data.repository.HallRepository
import com.hallmaster.app.diagnostics.DebugLogger
import com.hallmaster.app.tv.drivers.AndroidTvDriver
import com.hallmaster.app.tv.drivers.GenericFallbackDriver
import com.hallmaster.app.tv.drivers.LgWebOsDriver
import com.hallmaster.app.tv.drivers.PhilipsJointSpaceDriver
import com.hallmaster.app.tv.drivers.RokuDriver
import com.hallmaster.app.tv.drivers.SamsungTizenDriver
import com.hallmaster.app.tv.drivers.SonyBraviaDriver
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

    private fun hydrate(tv: TvDeviceEntity): TvDeviceEntity {
        val vaultedToken = TvPairingVault.lookupToken(tv)
        val vaultedPort = TvPairingVault.lookupPreferredPort(tv)
        val token = tv.pairingToken.ifBlank { vaultedToken.orEmpty() }
        val port = if (vaultedPort != null && tv.tvBrand() == TvBrand.LG_WEBOS) vaultedPort else tv.port
        return tv.copy(pairingToken = token, port = port)
    }

    suspend fun initiatePairingPromptIfNeeded(tv: TvDeviceEntity): TvCommandResult {
        val target = hydrate(tv)
        val driver = registry.driverFor(target.tvBrand())
        return when (driver) {
            is AndroidTvDriver -> driver.initiatePairingPrompt(target)
            is VidaaDriver -> driver.pair(target, pin = null)
            is SonyBraviaDriver -> driver.pair(target, pin = null)
            else -> TvCommandResult(ok = true, message = "جاهز للاقتران")
        }
    }

    suspend fun pair(
        tv: TvDeviceEntity,
        pin: String? = null,
        onStatusMessage: (String) -> Unit = {}
    ): TvCommandResult {
        val target = hydrate(tv)
        val driver = registry.driverFor(target.tvBrand())
        val res = driver.pair(target, pin, onStatusMessage)
        persistUpdates(target, res, updatedPsk = if (driver is SonyBraviaDriver && res.ok) res.updatedToken else null)
        return res
    }

    suspend fun powerOff(tv: TvDeviceEntity): TvCommandResult {
        val target = hydrate(tv)
        val driver = registry.driverFor(target.tvBrand())
        val res = driver.powerOff(target)
        persistUpdates(target, res)
        return res
    }

    suspend fun fetchInputs(tv: TvDeviceEntity): Result<List<TvInputOption>> {
        val target = hydrate(tv)
        val driver = registry.driverFor(target.tvBrand())
        val res = driver.listInputs(target)
        res.onSuccess { inputs ->
            val vaultedToken = TvPairingVault.lookupToken(target).orEmpty()
            val token = target.pairingToken.ifBlank { vaultedToken }
            if (inputs.isNotEmpty() || token != tv.pairingToken) {
                val arr = JSONArray()
                inputs.forEach { arr.put(it.id) }
                repository.saveTv(
                    target.copy(
                        pairingToken = token,
                        availableInputsJson = if (inputs.isNotEmpty()) arr.toString() else target.availableInputsJson,
                        isOnline = true,
                        lastSeenAt = System.currentTimeMillis()
                    )
                )
            }
        }
        return res
    }

    suspend fun switchInput(tv: TvDeviceEntity, inputId: String): TvCommandResult {
        val target = hydrate(tv)
        val driver = registry.driverFor(target.tvBrand())
        val res = driver.switchInput(target, inputId)
        persistUpdates(target, res, newInput = if (res.ok) inputId else null)
        return res
    }

    suspend fun setMute(tv: TvDeviceEntity, mute: Boolean): TvCommandResult {
        val target = hydrate(tv)
        val driver = registry.driverFor(target.tvBrand())
        val res = driver.setMute(target, mute)
        persistUpdates(target, res)
        return res
    }

    suspend fun volumeUp(tv: TvDeviceEntity): TvCommandResult {
        val target = hydrate(tv)
        val driver = registry.driverFor(target.tvBrand())
        val res = driver.volumeUp(target)
        persistUpdates(target, res)
        return res
    }

    suspend fun volumeDown(tv: TvDeviceEntity): TvCommandResult {
        val target = hydrate(tv)
        val driver = registry.driverFor(target.tvBrand())
        val res = driver.volumeDown(target)
        persistUpdates(target, res)
        return res
    }

    private suspend fun persistUpdates(
        tv: TvDeviceEntity,
        res: TvCommandResult,
        newInput: String? = null,
        updatedPsk: String? = null
    ) {
        val vaulted = TvPairingVault.lookupToken(tv)
        val token = res.updatedToken?.takeIf { it.isNotBlank() }
            ?: tv.pairingToken.takeIf { it.isNotBlank() }
            ?: vaulted.orEmpty()
        val psk = updatedPsk?.takeIf { it.isNotBlank() } ?: tv.psk
        val inputsJson = res.fetchedInputs?.takeIf { it.isNotEmpty() }?.let { list ->
            JSONArray().apply { list.forEach { put(it.id) } }.toString()
        } ?: tv.availableInputsJson

        val preferredPort = TvPairingVault.lookupPreferredPort(tv)
        val finalPort = if (preferredPort != null && tv.tvBrand() == TvBrand.LG_WEBOS) preferredPort else tv.port

        val updated = tv.copy(
            pairingToken = token,
            psk = psk,
            port = finalPort,
            availableInputsJson = inputsJson,
            lastInput = newInput ?: tv.lastInput,
            isOnline = if (res.ok) true else tv.isOnline,
            lastSeenAt = if (res.ok) System.currentTimeMillis() else tv.lastSeenAt
        )
        if (token.isNotBlank()) {
            TvPairingVault.saveToken(updated, token)
        }
        if (updated != tv) {
            repository.saveTv(updated)
            if (res.updatedToken != null) {
                DebugLogger.info("TvManager", "تم حفظ مفتاح اقتران ${tv.name} في قاعدة البيانات والخزنة الدائمة")
            }
        }
    }
}
