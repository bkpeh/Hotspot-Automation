package com.autohotspot.app

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.os.Build
import android.os.SystemClock

/**
 * OWASP Top 10 & Mobile Security Posture Validator for AutoHotspot.
 *
 * Enforces:
 * - A01 (Broken Access Control): Strict broadcast action allowlist, scoped AccessibilityService,
 *   and Shizuku UID verification.
 * - A02 & A09 (Cryptographic & Logging Failures): EUI-48 MAC address redaction so vehicle identifiers
 *   are never leaked in plaintext to Android system logcat.
 * - A03 (Injection): Strict IEEE 802.3 MAC regex validation, control-character stripping on Bluetooth
 *   device names, and an immutable compile-time command allowlist ([PrivilegedTetherCommand]) that
 *   prevents arbitrary string interpolation into Shizuku shell transactions.
 * - A04 (Insecure Design): Monotonic rate-limiting cooldown to prevent rapid Bluetooth flap loops.
 * - A07 (Identification & Auth Failures): Verifies Shizuku binder identity is strictly root (UID 0)
 *   or ADB shell (UID 2000).
 */
object SecurityValidator {

    private val MAC_ADDRESS_REGEX = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")
    private val CONTROL_CHARS_REGEX = Regex("[\\p{Cntrl}]")
    private const val MAX_DEVICE_NAME_LENGTH = 64
    private const val MIN_TOGGLE_COOLDOWN_MS = 2_500L

    /**
     * Immutable allowlist of privileged commands that may be executed via Shizuku (UID 2000).
     * Never accepts user-supplied strings or dynamic arguments (OWASP A03 Command Injection defense).
     */
    enum class PrivilegedTetherCommand(val argv: Array<String>) {
        ALLOW_WRITE_SETTINGS(arrayOf("appops", "set", "com.autohotspot.app", "WRITE_SETTINGS", "allow")),
        ENABLE_ACCESSIBILITY_SERVICE(
            arrayOf(
                "settings",
                "put",
                "secure",
                "enabled_accessibility_services",
                "com.autohotspot.app/com.autohotspot.app.HotspotAccessibilityService"
            )
        ),
        SET_ACCESSIBILITY_ENABLED(arrayOf("settings", "put", "secure", "accessibility_enabled", "1")),
        STOP_WIFI_SOFTAP(arrayOf("cmd", "wifi", "stop-softap"))
    }

    private val TRUSTED_BLUETOOTH_ACTIONS = setOf(
        BluetoothDevice.ACTION_ACL_CONNECTED,
        BluetoothDevice.ACTION_ACL_DISCONNECTED,
        BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
        BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
        BluetoothDevice.ACTION_BOND_STATE_CHANGED,
        BluetoothAdapter.ACTION_STATE_CHANGED
    )

    /**
     * Validates that a received Intent action is strictly one of Android's system Bluetooth actions
     * (OWASP A01 Broadcast Spoofing defense).
     */
    fun isTrustedBluetoothSystemAction(action: String?): Boolean {
        return action != null && TRUSTED_BLUETOOTH_ACTIONS.contains(action)
    }

    /**
     * Validates that a string is a strictly formatted 48-bit IEEE 802.3 MAC address
     * (`XX:XX:XX:XX:XX:XX`) before persisting to DataStore or querying BluetoothAdapter (OWASP A03).
     */
    fun isValidMacAddress(address: String?): Boolean {
        if (address.isNullOrBlank()) return false
        return MAC_ADDRESS_REGEX.matches(address.trim())
    }

    /**
     * Sanitizes an untrusted Bluetooth device name broadcast over the air by stripping all
     * ASCII/Unicode control characters and truncating to [MAX_DEVICE_NAME_LENGTH] (OWASP A03).
     */
    fun sanitizeDeviceName(rawName: String?): String {
        if (rawName.isNullOrBlank()) return "Unknown Bluetooth Device"
        val cleaned = CONTROL_CHARS_REGEX.replace(rawName, "").trim()
        if (cleaned.isEmpty()) return "Unknown Bluetooth Device"
        return cleaned.take(MAX_DEVICE_NAME_LENGTH)
    }

    /**
     * Redacts the first 4 octets of a Bluetooth MAC address (`XX:XX:XX:XX:22:10`) so sensitive
     * vehicle hardware identifiers are never written in cleartext to shared Android logcat (OWASP A09).
     */
    fun redactMacAddress(address: String?): String {
        if (!isValidMacAddress(address)) return "INVALID-MAC"
        val clean = address!!.trim().uppercase()
        return "XX:XX:XX:XX:${clean.takeLast(5)}"
    }

    /**
     * Verifies that the remote Shizuku service UID is strictly ADB shell (2000) or root (0)
     * before dispatching any privileged tethering binder transaction (OWASP A07).
     */
    fun isTrustedShizukuUid(uid: Int): Boolean {
        return uid == 0 || uid == 2000
    }

    /**
     * Returns the matching privileged package name for `AppOpsManager.checkPackage(uid, callerPkg)`
     * when invoking Binder IPC via Shizuku (`"com.android.shell"` for UID 2000, `"android"` for UID 0).
     */
    fun getPrivilegedCallerPackage(shizukuUid: Int): String {
        return if (shizukuUid == 0) "android" else "com.android.shell"
    }

    /**
     * Enforces a monotonic 2.5-second cooldown between automated hotspot state transitions to protect
     * against rapid Bluetooth ACL flapping or spoofed broadcast floods (OWASP A04).
     */
    fun isCooldownElapsed(lastToggleElapsedRealtimeMs: Long): Boolean {
        if (lastToggleElapsedRealtimeMs <= 0L) return true
        val now = SystemClock.elapsedRealtime()
        return (now - lastToggleElapsedRealtimeMs) >= MIN_TOGGLE_COOLDOWN_MS
    }

    /**
     * Detects Xiaomi / Redmi / POCO devices running MIUI or Xiaomi HyperOS where background
     * Autostart & TETHER_PRIVILEGED restrictions apply.
     */
    fun isXiaomiHyperOsDevice(): Boolean {
        val manufacturer = Build.MANUFACTURER.orEmpty()
        val brand = Build.BRAND.orEmpty()
        return manufacturer.equals("Xiaomi", ignoreCase = true) ||
            brand.equals("Xiaomi", ignoreCase = true) ||
            brand.equals("Redmi", ignoreCase = true) ||
            brand.equals("POCO", ignoreCase = true)
    }
}
