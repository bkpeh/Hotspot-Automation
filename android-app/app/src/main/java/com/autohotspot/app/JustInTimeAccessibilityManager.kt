package com.autohotspot.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * Bank-Safe Just-In-Time Accessibility Coordinator:
 *
 * When [Manifest.permission.WRITE_SECURE_SETTINGS] is granted (once via phone-only Wireless
 * Debugging on Android 11+ or USB ADB), AutoHotspot keeps [HotspotAccessibilityService] completely
 * OFF while idle so banking apps never detect an active Accessibility service.
 *
 * Right before toggling Mobile Hotspot, this coordinator enables our service for ~2 seconds,
 * awaits system bind, lets the 5-state FSM toggle the Quick Settings tile, and immediately removes
 * AutoHotspot from `ENABLED_ACCESSIBILITY_SERVICES` (preserving any other user services) and calls
 * `disableSelf()`.
 */
object JustInTimeAccessibilityManager {

    private const val TAG = "BankSafeJitAccess"

    fun hasWriteSecureSettings(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Pure helper: adds [targetComponentFlattened] to a colon-delimited `ENABLED_ACCESSIBILITY_SERVICES`
     * string while preserving all other enabled services and avoiding duplicates.
     */
    fun addServiceToEnabledList(existing: String?, targetComponentFlattened: String): String {
        val targetNorm = normalizeComponentName(targetComponentFlattened)
        val entries = existing.orEmpty()
            .split(':')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val alreadyPresent = entries.any { normalizeComponentName(it) == targetNorm }
        val updated = if (alreadyPresent) entries else entries + targetComponentFlattened
        return updated.joinToString(":")
    }

    /**
     * Pure helper: removes ONLY [targetComponentFlattened] (matching both short and full class
     * forms) from a colon-delimited `ENABLED_ACCESSIBILITY_SERVICES` string, preserving all other
     * enabled Accessibility services untouched.
     */
    fun removeServiceFromEnabledList(existing: String?, targetComponentFlattened: String): String {
        val targetNorm = normalizeComponentName(targetComponentFlattened)
        return existing.orEmpty()
            .split(':')
            .map { it.trim() }
            .filter { it.isNotEmpty() && normalizeComponentName(it) != targetNorm }
            .joinToString(":")
    }

    private fun normalizeComponentName(raw: String): String {
        val trimmed = raw.trim()
        val slash = trimmed.indexOf('/')
        if (slash <= 0 || slash >= trimmed.lastIndex) return trimmed
        val pkg = trimmed.substring(0, slash)
        val cls = trimmed.substring(slash + 1)
        val fullCls = if (cls.startsWith(".")) "$pkg$cls" else cls
        return "$pkg/$fullCls"
    }

    private fun getOwnComponentFlattened(context: Context): String {
        return ComponentName(context, HotspotAccessibilityService::class.java).flattenToString()
    }

    /**
     * Enables [HotspotAccessibilityService] temporarily and blocks until `onServiceConnected()`
     * fires (typically 150–350ms) or [timeoutMs] elapses.
     */
    fun enableTemporarilyAndAwaitBind(context: Context, timeoutMs: Long = 2_400L): Boolean {
        if (HotspotAccessibilityService.isServiceConnected()) return true
        if (!hasWriteSecureSettings(context)) return false

        val ownComponent = getOwnComponentFlattened(context)
        val wroteOk = runCatching {
            val resolver = context.contentResolver
            val current = Settings.Secure.getString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
            val updated = addServiceToEnabledList(current, ownComponent)
            Settings.Secure.putString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                updated
            )
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            true
        }.onFailure { e ->
            Log.e(TAG, "Failed to temporarily enable Accessibility service", e)
        }.getOrDefault(false)

        if (!wroteOk) return false
        return HotspotAccessibilityService.awaitServiceConnected(timeoutMs)
    }

    /**
     * Immediately removes AutoHotspot from `ENABLED_ACCESSIBILITY_SERVICES` (preserving other
     * services) AND invokes `disableSelf()` so banking apps see zero active AutoHotspot service.
     */
    fun disableImmediately(context: Context): Boolean {
        val selfDisabled = HotspotAccessibilityService.requestDisableSelf()

        if (!hasWriteSecureSettings(context)) {
            return selfDisabled
        }

        val ownComponent = getOwnComponentFlattened(context)
        return runCatching {
            val resolver = context.contentResolver
            val current = Settings.Secure.getString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
            val cleaned = removeServiceFromEnabledList(current, ownComponent)
            Settings.Secure.putString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                cleaned
            )
            Settings.Secure.putInt(
                resolver,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                if (cleaned.isEmpty()) 0 else 1
            )
            true
        }.onFailure { e ->
            Log.e(TAG, "Failed to disable Accessibility service via WRITE_SECURE_SETTINGS", e)
        }.getOrDefault(selfDisabled)
    }

    /**
     * Safety sweep called on app launch/resume: when Bank-Safe Mode (`WRITE_SECURE_SETTINGS`) is
     * active and the FSM is IDLE, guarantees Accessibility is turned OFF.
     */
    fun ensureDisabledWhileIdle(context: Context) {
        if (!hasWriteSecureSettings(context)) return
        if (HotspotAccessibilityService.fsmStateFlow.value != HotspotAccessibilityService.FsmState.IDLE) {
            return
        }
        if (HotspotAccessibilityService.isAccessibilityServiceEnabled(context)) {
            disableImmediately(context)
        }
    }
}
