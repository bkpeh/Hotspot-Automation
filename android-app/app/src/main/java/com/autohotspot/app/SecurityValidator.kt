package com.autohotspot.app

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.os.Build
import android.os.SystemClock

/**
 * Input & Broadcast Validator for AutoHotspot (Play Protect Clean Architecture).
 */
object SecurityValidator {

    private val MAC_ADDRESS_REGEX = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")
    private val PACKAGE_NAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    private val CONTROL_CHARS_REGEX = Regex("[\\p{Cntrl}]")
    private val SOCKET_NAME_REGEX = Regex("^autohotspot_ipc_[a-f0-9]{16,32}$")
    private const val MAX_DEVICE_NAME_LENGTH = 64
    private const val MAX_PACKAGE_NAME_LENGTH = 150
    const val MAX_WATCHED_BANKING_PACKAGES = 50
    private const val MIN_TOGGLE_COOLDOWN_MS = 2_500L
    const val SYSTEM_UI_PACKAGE = "com.android.systemui"

    private val TRUSTED_BLUETOOTH_ACTIONS = setOf(
        BluetoothDevice.ACTION_ACL_CONNECTED,
        BluetoothDevice.ACTION_ACL_DISCONNECTED,
        BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
        BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
        BluetoothDevice.ACTION_BOND_STATE_CHANGED,
        BluetoothAdapter.ACTION_STATE_CHANGED
    )

    fun isTrustedBluetoothSystemAction(action: String?): Boolean {
        return action != null && TRUSTED_BLUETOOTH_ACTIONS.contains(action)
    }

    fun isValidMacAddress(address: String?): Boolean {
        if (address.isNullOrBlank()) return false
        return MAC_ADDRESS_REGEX.matches(address.trim())
    }

    fun isValidPackageName(packageName: String?, ownPackageName: String = "com.autohotspot.app"): Boolean {
        if (packageName.isNullOrBlank()) return false
        val clean = packageName.trim()
        if (clean.length > MAX_PACKAGE_NAME_LENGTH) return false
        if (clean.equals(ownPackageName, ignoreCase = true)) return false
        return PACKAGE_NAME_REGEX.matches(clean)
    }

    /**
     * Strict privacy allowlist for Accessibility UI-tree inspection:
     * AutoHotspot may ONLY read node trees belonging to Android SystemUI (`com.android.systemui`),
     * ensuring banking apps and all other user apps can never have their screen contents inspected.
     */
    fun isAllowedSystemUiPackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        return packageName.trim().equals(SYSTEM_UI_PACKAGE, ignoreCase = true)
    }

    fun isValidSocketName(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        return SOCKET_NAME_REGEX.matches(name)
    }

    fun sanitizeDeviceName(rawName: String?): String {
        return sanitizeLabel(rawName, fallback = "Unknown Bluetooth Device", maxLen = MAX_DEVICE_NAME_LENGTH)
    }

    fun sanitizeLabel(raw: String?, fallback: String = "App", maxLen: Int = MAX_DEVICE_NAME_LENGTH): String {
        if (raw.isNullOrBlank()) return fallback
        val cleaned = CONTROL_CHARS_REGEX.replace(raw, "").trim()
        if (cleaned.isEmpty()) return fallback
        return cleaned.take(maxLen.coerceAtLeast(1))
    }

    fun redactMacAddress(address: String?): String {
        if (!isValidMacAddress(address)) return "INVALID-MAC"
        val clean = address!!.trim().uppercase()
        return "XX:XX:XX:XX:${clean.takeLast(5)}"
    }

    fun isCooldownElapsed(lastToggleElapsedRealtimeMs: Long, nowElapsedRealtimeMs: Long = SystemClock.elapsedRealtime()): Boolean {
        if (lastToggleElapsedRealtimeMs <= 0L) return true
        return (nowElapsedRealtimeMs - lastToggleElapsedRealtimeMs) >= MIN_TOGGLE_COOLDOWN_MS
    }

    fun isXiaomiHyperOsDevice(): Boolean {
        val manufacturer = Build.MANUFACTURER.orEmpty()
        val brand = Build.BRAND.orEmpty()
        return manufacturer.equals("Xiaomi", ignoreCase = true) ||
            brand.equals("Xiaomi", ignoreCase = true) ||
            brand.equals("Redmi", ignoreCase = true) ||
            brand.equals("POCO", ignoreCase = true)
    }
}
