package app.vraimo.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "vraimo")

private val SERVER_URL = stringPreferencesKey("server_url")
private const val MIN_RESUME_SECONDS = 5

class SettingsStore(private val context: Context) {
    val serverUrl: Flow<String?> = context.dataStore.data.map { it[SERVER_URL] }

    suspend fun setServerUrl(url: String) {
        context.dataStore.edit { it[SERVER_URL] = url }
    }
}

/** Per-recording resume positions (the web app keeps these in localStorage). */
class ResumeStore(private val context: Context) {
    private fun key(id: Int) = intPreferencesKey("recording-position:$id")

    suspend fun load(id: Int): Int {
        val t = context.dataStore.data.first()[key(id)] ?: 0
        return if (t >= MIN_RESUME_SECONDS) t else 0
    }

    suspend fun save(id: Int, seconds: Double) {
        context.dataStore.edit { it[key(id)] = seconds.toInt() }
    }

    suspend fun clear(id: Int) {
        context.dataStore.edit { it.remove(key(id)) }
    }
}

/**
 * Small per-device settings that are needed synchronously: the client id sent as X-Client-Id (so the
 * server can tell this device from others, spec APP-02) and which category sections are open (CH-01).
 */
class DevicePrefs(context: Context) {
    private val prefs = context.getSharedPreferences("vraimo-device", Context.MODE_PRIVATE)

    val clientId: String = prefs.getString(KEY_CLIENT_ID, null)
        ?: java.util.UUID.randomUUID().toString().also { prefs.edit().putString(KEY_CLIENT_ID, it).apply() }

    var favoritesOpen: Boolean
        get() = prefs.getBoolean(KEY_FAVORITES_OPEN, true)
        set(value) = prefs.edit().putBoolean(KEY_FAVORITES_OPEN, value).apply()

    var allCategoriesOpen: Boolean
        get() = prefs.getBoolean(KEY_ALL_OPEN, false)
        set(value) = prefs.edit().putBoolean(KEY_ALL_OPEN, value).apply()

    private companion object {
        const val KEY_CLIENT_ID = "client_id"
        const val KEY_FAVORITES_OPEN = "sections.favorites"
        const val KEY_ALL_OPEN = "sections.all"
    }
}
