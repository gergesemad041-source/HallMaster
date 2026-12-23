package com.hallmaster.app.tv

import android.content.Context
import android.content.SharedPreferences
import com.hallmaster.app.data.db.TvDeviceEntity
import java.util.concurrent.ConcurrentHashMap

/**
 * Permanent pair-once backup store for ALL Smart TV brands (LG client-key, Samsung token,
 * VIDAA clientId, Sony PSK, Android TV paired marker, Roku/Philips).
 * Survives dynamic Hotspot IP changes, network switches, and re-discovery.
 */
object TvPairingVault {
    private const val PREFS_NAME = "hallmaster_tv_pairing_vault"
    @Volatile
    private var prefs: SharedPreferences? = null
    private val memTokens = ConcurrentHashMap<String, String>()
    private val memPorts = ConcurrentHashMap<String, Int>()

    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    private fun normalize(value: String): String = value.trim().lowercase().split(" ").filter { it.isNotBlank() }.joinToString(" ")

    private fun keysFor(
        brand: String,
        identityKey: String,
        mac: String,
        name: String,
        ip: String
    ): List<String> {
        val b = brand.trim().uppercase()
        val list = mutableListOf<String>()
        val id = normalize(identityKey)
        if (id.isNotBlank() && !id.startsWith("lg:") && !id.startsWith("samsung:") && !id.startsWith("androidtv:") && !id.startsWith("vidaa:")) {
            list.add("id|$b|$id")
        }
        val m = normalize(mac)
        if (m.isNotBlank() && m != "00:00:00:00:00:00") {
            list.add("mac|$b|$m")
        }
        val n = normalize(name)
        if (n.isNotBlank() && (ip.isBlank() || !n.contains(ip))) {
            list.add("name|$b|$n")
        }
        if (ip.isNotBlank()) {
            list.add("ip|$b|${ip.trim()}")
        }
        if (b.isNotBlank()) {
            list.add("brand_last|$b")
        }
        return list
    }

    fun saveToken(tv: TvDeviceEntity, token: String) {
        val clean = token.trim()
        if (clean.isBlank()) return
        val keys = keysFor(tv.brand, tv.identityKey, tv.mac, tv.name, tv.ipAddress)
        val editor = prefs?.edit()
        for (k in keys) {
            val full = "tok:$k"
            memTokens[full] = clean
            editor?.putString(full, clean)
        }
        editor?.apply()
    }

    fun lookupToken(tv: TvDeviceEntity): String? =
        lookupToken(tv.brand, tv.identityKey, tv.mac, tv.name, tv.ipAddress)

    fun lookupToken(
        brand: String,
        identityKey: String,
        mac: String,
        name: String,
        ip: String
    ): String? {
        val keys = keysFor(brand, identityKey, mac, name, ip)
        for (k in keys) {
            val full = "tok:$k"
            memTokens[full]?.takeIf { it.isNotBlank() }?.let { return it }
            prefs?.getString(full, null)?.takeIf { it.isNotBlank() }?.let {
                memTokens[full] = it
                return it
            }
        }
        return null
    }

    fun savePreferredPort(tv: TvDeviceEntity, port: Int) {
        if (port <= 0) return
        val keys = keysFor(tv.brand, tv.identityKey, tv.mac, tv.name, tv.ipAddress)
        val editor = prefs?.edit()
        for (k in keys) {
            val full = "port:$k"
            memPorts[full] = port
            editor?.putInt(full, port)
        }
        editor?.apply()
    }

    fun lookupPreferredPort(tv: TvDeviceEntity): Int? {
        val keys = keysFor(tv.brand, tv.identityKey, tv.mac, tv.name, tv.ipAddress)
        for (k in keys) {
            val full = "port:$k"
            memPorts[full]?.takeIf { it > 0 }?.let { return it }
            val saved = prefs?.getInt(full, -1) ?: -1
            if (saved > 0) {
                memPorts[full] = saved
                return saved
            }
        }
        return null
    }
}
