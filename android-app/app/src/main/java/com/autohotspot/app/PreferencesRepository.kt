package com.autohotspot.app

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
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
 * Immutable snapshot of user settings and live runtime state persisted via Jetpack DataStore
 * and mirrored to SharedPreferences for instant access in [BluetoothTriggerService].
 */
data class AutoHotspotPreferences(
    val isAutomationEnabled: Boolean = true,
    val targetDeviceName: String = "",
    val targetDeviceAddress: String = "",
    val selectedDeviceAddresses: Set<String> = emptySet(),
    val enableOnConnect: Boolean = true,
    val disableOnDisconnect: Boolean = true,
    val disconnectDebounceSeconds: Long = 5L,
    val wasEnabledByAutomation: Boolean = false,
    val setupBannerDismissed: Boolean = false,
    val watchedBankingPackages: Set<String> = emptySet(),
    val isBuiltInAdbPaired: Boolean = false,
    val daemonSocketName: String = "",
    val daemonSessionToken: String = "",
    val daemonBootCount: Int = -1
)

/**
 * Repository managing persistent storage for target Bluetooth device MAC addresses,
 * automation master switch, connect/disconnect toggle preferences, disconnect debounce delay,
 * and built-in Wireless Debugging (UID 2000) pairing & local daemon session state.
 */
class PreferencesRepository(private val context: Context) {

    companion object {
        const val SHARED_PREFS_NAME = "autohotspot_trigger_prefs"
        const val PREF_AUTOMATION_ENABLED = "automation_enabled"
        const val PREF_TARGET_DEVICE_NAME = "target_device_name"
        const val PREF_TARGET_DEVICE_ADDRESS = "target_device_address"
        const val PREF_SELECTED_MAC_SET = "selected_device_addresses"
        const val PREF_ENABLE_ON_CONNECT = "enable_on_connect"
        const val PREF_DISABLE_ON_DISCONNECT = "disable_on_disconnect"
        const val PREF_DISCONNECT_DEBOUNCE_SEC = "disconnect_debounce_seconds"
        const val PREF_WATCHED_BANK_PACKAGES = "watched_banking_packages"
    }

    private object Keys {
        val AUTOMATION_ENABLED = booleanPreferencesKey(PREF_AUTOMATION_ENABLED)
        val TARGET_DEVICE_NAME = stringPreferencesKey(PREF_TARGET_DEVICE_NAME)
        val TARGET_DEVICE_ADDRESS = stringPreferencesKey(PREF_TARGET_DEVICE_ADDRESS)
        val SELECTED_DEVICE_ADDRESSES = stringSetPreferencesKey(PREF_SELECTED_MAC_SET)
        val ENABLE_ON_CONNECT = booleanPreferencesKey(PREF_ENABLE_ON_CONNECT)
        val DISABLE_ON_DISCONNECT = booleanPreferencesKey(PREF_DISABLE_ON_DISCONNECT)
        val DISCONNECT_DEBOUNCE_SECONDS = longPreferencesKey(PREF_DISCONNECT_DEBOUNCE_SEC)
        val WAS_ENABLED_BY_AUTOMATION = booleanPreferencesKey("was_enabled_by_automation")
        val SETUP_BANNER_DISMISSED = booleanPreferencesKey("setup_banner_dismissed")
        val WATCHED_BANK_PACKAGES = stringSetPreferencesKey(PREF_WATCHED_BANK_PACKAGES)
        val BUILTIN_ADB_PAIRED = booleanPreferencesKey("builtin_adb_paired")
        val DAEMON_SOCKET_NAME = stringPreferencesKey("daemon_socket_name")
        val DAEMON_SESSION_TOKEN = stringPreferencesKey("daemon_session_token")
        val DAEMON_BOOT_COUNT = intPreferencesKey("daemon_boot_count")
    }

    private val sharedPrefs: SharedPreferences by lazy {
        context.applicationContext.getSharedPreferences(SHARED_PREFS_NAME, Context.MODE_PRIVATE)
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
            val rawSet = prefs[Keys.SELECTED_DEVICE_ADDRESSES].orEmpty()
            val validMacSet = buildSet {
                if (validAddress.isNotBlank()) add(validAddress)
                rawSet.forEach { mac ->
                    if (SecurityValidator.isValidMacAddress(mac)) {
                        add(mac.trim().uppercase())
                    }
                }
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
                isAutomationEnabled = true,
                targetDeviceName = sanitizedName,
                targetDeviceAddress = validAddress,
                selectedDeviceAddresses = validMacSet,
                enableOnConnect = prefs[Keys.ENABLE_ON_CONNECT] ?: true,
                disableOnDisconnect = prefs[Keys.DISABLE_ON_DISCONNECT] ?: true,
                disconnectDebounceSeconds = (prefs[Keys.DISCONNECT_DEBOUNCE_SECONDS] ?: 5L).coerceIn(1L, 60L),
                wasEnabledByAutomation = prefs[Keys.WAS_ENABLED_BY_AUTOMATION] ?: false,
                setupBannerDismissed = prefs[Keys.SETUP_BANNER_DISMISSED] ?: false,
                watchedBankingPackages = (prefs[Keys.WATCHED_BANK_PACKAGES]
                    ?: sharedPrefs.getStringSet(PREF_WATCHED_BANK_PACKAGES, emptySet()).orEmpty())
                    .map { it.trim() }
                    .filter { SecurityValidator.isValidPackageName(it, context.packageName) }
                    .take(SecurityValidator.MAX_WATCHED_BANKING_PACKAGES)
                    .toSet(),
                isBuiltInAdbPaired = prefs[Keys.BUILTIN_ADB_PAIRED] ?: false,
                daemonSocketName = validSocket,
                daemonSessionToken = prefs[Keys.DAEMON_SESSION_TOKEN].orEmpty(),
                daemonBootCount = prefs[Keys.DAEMON_BOOT_COUNT] ?: -1
            )
        }

    suspend fun getSnapshot(): AutoHotspotPreferences = preferencesFlow.first()

    /**
     * Synchronous SharedPreferences snapshot used by [BluetoothTriggerService] on immediate
     * broadcast delivery before coroutine launch.
     */
    fun getSharedPrefsSnapshot(): AutoHotspotPreferences {
        val rawAddr = sharedPrefs.getString(PREF_TARGET_DEVICE_ADDRESS, "").orEmpty()
        val validAddr = if (SecurityValidator.isValidMacAddress(rawAddr)) rawAddr.trim().uppercase() else ""
        val rawSet = sharedPrefs.getStringSet(PREF_SELECTED_MAC_SET, emptySet()).orEmpty()
        val validSet = buildSet {
            if (validAddr.isNotBlank()) add(validAddr)
            rawSet.forEach { mac ->
                if (SecurityValidator.isValidMacAddress(mac)) add(mac.trim().uppercase())
            }
        }
        return AutoHotspotPreferences(
            isAutomationEnabled = true,
            targetDeviceName = SecurityValidator.sanitizeDeviceName(
                sharedPrefs.getString(PREF_TARGET_DEVICE_NAME, "")
            ),
            targetDeviceAddress = validAddr,
            selectedDeviceAddresses = validSet,
            enableOnConnect = sharedPrefs.getBoolean(PREF_ENABLE_ON_CONNECT, true),
            disableOnDisconnect = sharedPrefs.getBoolean(PREF_DISABLE_ON_DISCONNECT, true),
            disconnectDebounceSeconds = sharedPrefs.getLong(PREF_DISCONNECT_DEBOUNCE_SEC, 5L).coerceIn(1L, 60L)
        )
    }

    suspend fun setAutomationEnabled(enabled: Boolean) {
        sharedPrefs.edit().putBoolean(PREF_AUTOMATION_ENABLED, enabled).apply()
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

        sharedPrefs.edit()
            .putString(PREF_TARGET_DEVICE_NAME, cleanName)
            .putString(PREF_TARGET_DEVICE_ADDRESS, cleanMac)
            .putStringSet(PREF_SELECTED_MAC_SET, setOf(cleanMac))
            .apply()

        context.dataStore.edit { prefs ->
            prefs[Keys.TARGET_DEVICE_NAME] = cleanName
            prefs[Keys.TARGET_DEVICE_ADDRESS] = cleanMac
            prefs[Keys.SELECTED_DEVICE_ADDRESSES] = setOf(cleanMac)
        }
        return true
    }

    suspend fun setTogglePreferences(enableOnConnect: Boolean, disableOnDisconnect: Boolean) {
        sharedPrefs.edit()
            .putBoolean(PREF_ENABLE_ON_CONNECT, enableOnConnect)
            .putBoolean(PREF_DISABLE_ON_DISCONNECT, disableOnDisconnect)
            .apply()

        context.dataStore.edit { prefs ->
            prefs[Keys.ENABLE_ON_CONNECT] = enableOnConnect
            prefs[Keys.DISABLE_ON_DISCONNECT] = disableOnDisconnect
        }
    }

    suspend fun setDisconnectDebounceSeconds(seconds: Long) {
        val coerced = seconds.coerceIn(1L, 60L)
        sharedPrefs.edit().putLong(PREF_DISCONNECT_DEBOUNCE_SEC, coerced).apply()
        context.dataStore.edit { prefs ->
            prefs[Keys.DISCONNECT_DEBOUNCE_SECONDS] = coerced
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

    fun getWatchedBankingPackagesSync(): Set<String> {
        return sharedPrefs.getStringSet(PREF_WATCHED_BANK_PACKAGES, emptySet())
            .orEmpty()
            .map { it.trim() }
            .filter { SecurityValidator.isValidPackageName(it, context.packageName) }
            .take(SecurityValidator.MAX_WATCHED_BANKING_PACKAGES)
            .toSet()
    }

    suspend fun setWatchedBankingPackages(packages: Set<String>) {
        val clean = packages
            .map { it.trim() }
            .filter { SecurityValidator.isValidPackageName(it, context.packageName) }
            .take(SecurityValidator.MAX_WATCHED_BANKING_PACKAGES)
            .toSet()
        sharedPrefs.edit().putStringSet(PREF_WATCHED_BANK_PACKAGES, clean).apply()
        context.dataStore.edit { prefs ->
            prefs[Keys.WATCHED_BANK_PACKAGES] = clean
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
