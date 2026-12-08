package com.autohotspot.app

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "autohotspot_preferences"
)

/**
 * Immutable snapshot of user settings and live runtime state persisted via Jetpack DataStore.
 */
data class AutoHotspotPreferences(
    val isAutomationEnabled: Boolean = false,
    val targetDeviceName: String = "",
    val targetDeviceAddress: String = "",
    val disconnectDebounceSeconds: Long = 5L,
    val wasEnabledByAutomation: Boolean = false,
    val setupBannerDismissed: Boolean = false,
    val isBuiltInAdbPaired: Boolean = false,
    val daemonSocketName: String = "",
    val daemonSessionToken: String = "",
    val daemonBootCount: Int = -1
)

/**
 * Repository managing persistent storage for target Bluetooth device selection,
 * automation master switch, disconnect debounce delay, manual override guard flag,
 * and built-in Wireless Debugging (UID 2000) pairing & local daemon session state.
 */
class PreferencesRepository(private val context: Context) {

    private object Keys {
        val AUTOMATION_ENABLED = booleanPreferencesKey("automation_enabled")
        val TARGET_DEVICE_NAME = stringPreferencesKey("target_device_name")
        val TARGET_DEVICE_ADDRESS = stringPreferencesKey("target_device_address")
        val DISCONNECT_DEBOUNCE_SECONDS = longPreferencesKey("disconnect_debounce_seconds")
        val WAS_ENABLED_BY_AUTOMATION = booleanPreferencesKey("was_enabled_by_automation")
        val SETUP_BANNER_DISMISSED = booleanPreferencesKey("setup_banner_dismissed")
        val BUILTIN_ADB_PAIRED = booleanPreferencesKey("builtin_adb_paired")
        val DAEMON_SOCKET_NAME = stringPreferencesKey("daemon_socket_name")
        val DAEMON_SESSION_TOKEN = stringPreferencesKey("daemon_session_token")
        val DAEMON_BOOT_COUNT = intPreferencesKey("daemon_boot_count")
    }

    val preferencesFlow: Flow<AutoHotspotPreferences> = context.dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            val rawAddress = prefs[Keys.TARGET_DEVICE_ADDRESS].orEmpty()
            val validAddress = if (SecurityValidator.isValidMacAddress(rawAddress)) {
                rawAddress.trim().uppercase()
            } else {
                ""
            }
            val rawName = prefs[Keys.TARGET_DEVICE_NAME].orEmpty()
            val sanitizedName = if (rawName.isNotBlank()) {
                SecurityValidator.sanitizeDeviceName(rawName)
            } else {
                ""
            }
            val rawSocket = prefs[Keys.DAEMON_SOCKET_NAME].orEmpty()
            val validSocket = if (SecurityValidator.isValidSocketName(rawSocket)) rawSocket else ""

            AutoHotspotPreferences(
                isAutomationEnabled = prefs[Keys.AUTOMATION_ENABLED] ?: false,
                targetDeviceName = sanitizedName,
                targetDeviceAddress = validAddress,
                disconnectDebounceSeconds = (prefs[Keys.DISCONNECT_DEBOUNCE_SECONDS] ?: 5L).coerceIn(1L, 60L),
                wasEnabledByAutomation = prefs[Keys.WAS_ENABLED_BY_AUTOMATION] ?: false,
                setupBannerDismissed = prefs[Keys.SETUP_BANNER_DISMISSED] ?: false,
                isBuiltInAdbPaired = prefs[Keys.BUILTIN_ADB_PAIRED] ?: false,
                daemonSocketName = validSocket,
                daemonSessionToken = prefs[Keys.DAEMON_SESSION_TOKEN].orEmpty(),
                daemonBootCount = prefs[Keys.DAEMON_BOOT_COUNT] ?: -1
            )
        }

    suspend fun getSnapshot(): AutoHotspotPreferences = preferencesFlow.first()

    suspend fun setAutomationEnabled(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.AUTOMATION_ENABLED] = enabled
        }
    }

    suspend fun setTargetDevice(name: String, macAddress: String): Boolean {
        if (!SecurityValidator.isValidMacAddress(macAddress)) {
            return false
        }
        val cleanName = SecurityValidator.sanitizeDeviceName(name)
        val cleanMac = macAddress.trim().uppercase()

        context.dataStore.edit { prefs ->
            prefs[Keys.TARGET_DEVICE_NAME] = cleanName
            prefs[Keys.TARGET_DEVICE_ADDRESS] = cleanMac
        }
        return true
    }

    suspend fun setDisconnectDebounceSeconds(seconds: Long) {
        context.dataStore.edit { prefs ->
            prefs[Keys.DISCONNECT_DEBOUNCE_SECONDS] = seconds.coerceIn(1L, 60L)
        }
    }

    suspend fun setWasEnabledByAutomation(enabledByAuto: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.WAS_ENABLED_BY_AUTOMATION] = enabledByAuto
        }
    }

    suspend fun setSetupBannerDismissed(dismissed: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.SETUP_BANNER_DISMISSED] = dismissed
        }
    }

    suspend fun setBuiltInAdbPaired(paired: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.BUILTIN_ADB_PAIRED] = paired
        }
    }

    suspend fun saveDaemonSession(socketName: String, sessionToken: String, bootCount: Int) {
        if (!SecurityValidator.isValidSocketName(socketName) || sessionToken.length < 32) return
        context.dataStore.edit { prefs ->
            prefs[Keys.DAEMON_SOCKET_NAME] = socketName
            prefs[Keys.DAEMON_SESSION_TOKEN] = sessionToken
            prefs[Keys.DAEMON_BOOT_COUNT] = bootCount
        }
    }

    suspend fun clearDaemonSession() {
        context.dataStore.edit { prefs ->
            prefs[Keys.DAEMON_SOCKET_NAME] = ""
            prefs[Keys.DAEMON_SESSION_TOKEN] = ""
            prefs[Keys.DAEMON_BOOT_COUNT] = -1
        }
    }
}
