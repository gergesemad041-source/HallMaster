package com.hallmaster.app.data.prefs

import android.content.Context
import com.hallmaster.app.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AppSettings(
    val activeHallId: Long = 1L,
    val retryAttempts: Int = 3,
    val retryDelayMs: Long = 1500L,
    val defaultConnectionPin: String = "1234",
    val githubRepo: String = BuildConfig.GITHUB_REPO,
    val firebaseUrl: String = "https://ms-remote-sync-default-rtdb.europe-west1.firebasedatabase.app",
    val vaultKey: String = "",
    val defaultAdminPin: String = ""
)

class AppSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("hallmaster_prefs", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun load(): AppSettings {
        return AppSettings(
            activeHallId = prefs.getLong(KEY_ACTIVE_HALL, 1L),
            retryAttempts = prefs.getInt(KEY_RETRY_ATTEMPTS, 3).coerceIn(1, 10),
            retryDelayMs = prefs.getLong(KEY_RETRY_DELAY_MS, 1500L).coerceIn(300L, 10_000L),
            defaultConnectionPin = prefs.getString(KEY_DEFAULT_PIN, "1234") ?: "1234",
            githubRepo = prefs.getString(KEY_GITHUB_REPO, BuildConfig.GITHUB_REPO) ?: BuildConfig.GITHUB_REPO,
            firebaseUrl = prefs.getString(KEY_FIREBASE_URL, "https://ms-remote-sync-default-rtdb.europe-west1.firebasedatabase.app") ?: "https://ms-remote-sync-default-rtdb.europe-west1.firebasedatabase.app",
            vaultKey = prefs.getString(KEY_VAULT_KEY, "") ?: "",
            defaultAdminPin = prefs.getString(KEY_ADMIN_PIN, "") ?: ""
        )
    }

    fun setActiveHallId(hallId: Long) {
        prefs.edit().putLong(KEY_ACTIVE_HALL, hallId).apply()
        _settings.value = _settings.value.copy(activeHallId = hallId)
    }

    fun updateRetryConfig(attempts: Int, delayMs: Long) {
        val safeAttempts = attempts.coerceIn(1, 10)
        val safeDelay = delayMs.coerceIn(300L, 10_000L)
        prefs.edit()
            .putInt(KEY_RETRY_ATTEMPTS, safeAttempts)
            .putLong(KEY_RETRY_DELAY_MS, safeDelay)
            .apply()
        _settings.value = _settings.value.copy(retryAttempts = safeAttempts, retryDelayMs = safeDelay)
    }

    fun setDefaultConnectionPin(pin: String) {
        prefs.edit().putString(KEY_DEFAULT_PIN, pin.trim()).apply()
        _settings.value = _settings.value.copy(defaultConnectionPin = pin.trim())
    }

    fun setGithubRepo(repo: String) {
        val cleaned = repo.trim().removePrefix("https://github.com/").removeSuffix("/")
        prefs.edit().putString(KEY_GITHUB_REPO, cleaned).apply()
        _settings.value = _settings.value.copy(githubRepo = cleaned)
    }

    fun setCloudConfig(firebaseUrl: String, vaultKey: String, defaultAdminPin: String) {
        val cleanUrl = firebaseUrl.trim().trimEnd('/')
        val cleanKey = vaultKey.trim()
        val cleanPin = defaultAdminPin.trim()
        prefs.edit()
            .putString(KEY_FIREBASE_URL, cleanUrl)
            .putString(KEY_VAULT_KEY, cleanKey)
            .putString(KEY_ADMIN_PIN, cleanPin)
            .apply()
        _settings.value = _settings.value.copy(
            firebaseUrl = cleanUrl,
            vaultKey = cleanKey,
            defaultAdminPin = cleanPin
        )
    }

    companion object {
        private const val KEY_ACTIVE_HALL = "active_hall_id"
        private const val KEY_RETRY_ATTEMPTS = "retry_attempts"
        private const val KEY_RETRY_DELAY_MS = "retry_delay_ms"
        private const val KEY_DEFAULT_PIN = "default_connection_pin"
        private const val KEY_GITHUB_REPO = "github_repo"
        private const val KEY_FIREBASE_URL = "cloud_firebase_url"
        private const val KEY_VAULT_KEY = "cloud_vault_key"
        private const val KEY_ADMIN_PIN = "cloud_admin_pin"
    }
}
