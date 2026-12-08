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
 * - A01 (Broken Access Control): Strict broadcast action allowlist, Shizuku UID verification,
 *   and kernel SO_PEERCRED UID verification for the built-in UID 2000 daemon.
 * - A02 & A09 (Cryptographic & Logging Failures): EUI-48 MAC address redaction so vehicle identifiers
 *   are never leaked in plaintext to Android system logcat.
 * - A03 (Injection): Strict IEEE 802.3 MAC regex validation, 6-digit pairing code validation,
 *   safe APK classpath validation, control-character stripping on Bluetooth device names, and an
 *   immutable compile-time command allowlist.
 * - A04 (Insecure Design): Monotonic rate-limiting cooldown to prevent rapid Bluetooth flap loops.
 * - A07 (Identification & Auth Failures): Verifies UID 2000 / UID 0 identity on privileged helpers.
 * - A10 (SSRF / Network Isolation): Enforces strict loopback-only (`127.0.0.1` / `::1`) targeting
 *   for the built-in Wireless Debugging ADB-over-TLS client.
 */
object SecurityValidator {

    private val MAC_ADDRESS_REGEX = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")
    private val CONTROL_CHARS_REGEX = Regex("[\\p{Cntrl}]")
    private val PAIRING_CODE_REGEX = Regex("^\\d{6}$")
    private val SAFE_CLASSPATH_REGEX = Regex("^[A-Za-z0-9/._:-]+$")
    private val SOCKET_NAME_REGEX = Regex("^autohotspot_ipc_[a-f0-9]{16,32}$")
    private const val MAX_DEVICE_NAME_LENGTH = 64
    private const val MIN_TOGGLE_COOLDOWN_MS = 2_500L

    /**
     * Immutable allowlist of privileged commands that may be executed via optional Shizuku fallback.
     */
    enum class PrivilegedTetherCommand(val argv: Array<String>) {
        ALLOW_WRITE_SETTINGS(arrayOf("appops", "set", "com.autohotspot.app", "WRITE_SETTINGS", "allow")),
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

    fun isTrustedBluetoothSystemAction(action: String?): Boolean {
        return action != null && TRUSTED_BLUETOOTH_ACTIONS.contains(action)
    }

    fun isValidMacAddress(address: String?): Boolean {
        if (address.isNullOrBlank()) return false
        return MAC_ADDRESS_REGEX.matches(address.trim())
    }

    fun isValidPairingCode(code: String?): Boolean {
        if (code.isNullOrBlank()) return false
        return PAIRING_CODE_REGEX.matches(code.trim())
    }

    fun isValidLocalPort(port: Int): Boolean {
        return port in 1024..65535
    }

    fun isLoopbackHost(host: String?): Boolean {
        val clean = host?.trim()?.lowercase() ?: return false
        return clean == "127.0.0.1" || clean == "localhost" || clean == "::1"
    }

    fun isSafeApkClasspath(classpath: String?): Boolean {
        if (classpath.isNullOrBlank()) return false
        return SAFE_CLASSPATH_REGEX.matches(classpath) && !classpath.contains("..")
    }

    fun isValidSocketName(name: String?): Boolean {
        if (name.isNullOrBlank()) return false
        return SOCKET_NAME_REGEX.matches(name)
    }

    fun sanitizeDeviceName(rawName: String?): String {
        if (rawName.isNullOrBlank()) return "Unknown Bluetooth Device"
        val cleaned = CONTROL_CHARS_REGEX.replace(rawName, "").trim()
        if (cleaned.isEmpty()) return "Unknown Bluetooth Device"
        return cleaned.take(MAX_DEVICE_NAME_LENGTH)
    }

    fun redactMacAddress(address: String?): String {
        if (!isValidMacAddress(address)) return "INVALID-MAC"
        val clean = address!!.trim().uppercase()
        return "XX:XX:XX:XX:${clean.takeLast(5)}"
    }

    fun isTrustedShizukuUid(uid: Int): Boolean {
        return uid == 0 || uid == 2000
    }

    fun getPrivilegedCallerPackage(uid: Int): String {
        return if (uid == 0) "android" else "com.android.shell"
    }

    fun isCooldownElapsed(lastToggleElapsedRealtimeMs: Long): Boolean {
        if (lastToggleElapsedRealtimeMs <= 0L) return true
        val now = SystemClock.elapsedRealtime()
        return (now - lastToggleElapsedRealtimeMs) >= MIN_TOGGLE_COOLDOWN_MS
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
