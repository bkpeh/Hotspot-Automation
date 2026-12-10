package com.autohotspot.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.provider.Settings

/**
 * Play-Protect-Clean Wi-Fi Hotspot Controller:
 *  - Zero `HiddenApiBypass`, zero `libadb-android`, zero shell execution, and zero `INTERNET` permission.
 *  - Delegates Hotspot toggling to [HotspotAccessibilityService] (the strict 5-state Quick Settings
 *    Finite State Machine with a 5-second global timeout and 3-second tile search circuit breaker).
 *  - Works across Android 8.0 through Android 15 (API 26–35) and all OEMs (Samsung, Pixel, Xiaomi,
 *    OnePlus, Oppo, Vivo, Motorola, Sony).
 */
class HotspotController(private val context: Context) {

    companion object {
        const val WIFI_AP_STATE_DISABLING = 10
        const val WIFI_AP_STATE_DISABLED = 11
        const val WIFI_AP_STATE_ENABLING = 12
        const val WIFI_AP_STATE_ENABLED = 13

        @Volatile
        private var lastKnownHotspotEnabled: Boolean = false

        fun updateKnownHotspotState(enabled: Boolean) {
            lastKnownHotspotEnabled = enabled
        }

        fun launchTetherSettingsScreen(context: Context): Boolean {
            val candidateIntents = listOf(
                Intent(Intent.ACTION_MAIN).apply {
                    component = ComponentName("com.android.settings", "com.android.settings.TetherSettings")
                },
                Intent("android.settings.TETHER_SETTINGS"),
                Intent("android.settings.WIFI_AP_SETTINGS"),
                Intent(Settings.ACTION_WIRELESS_SETTINGS)
            )

            for (candidate in candidateIntents) {
                candidate.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                val success = runCatching {
                    context.startActivity(candidate)
                    true
                }.getOrDefault(false)
                if (success) return true
            }
            return false
        }
    }

    sealed class HotspotResult {
        data class Success(
            val enabled: Boolean,
            val engineUsed: String,
            val message: String,
            val stageTrace: List<String> = emptyList()
        ) : HotspotResult()

        data class PermissionRequired(
            val missingPermission: String,
            val instructions: String,
            val stageTrace: List<String> = emptyList()
        ) : HotspotResult()

        data class RestrictedError(
            val reason: String,
            val isXiaomiHyperOs: Boolean,
            val stageTrace: List<String>
        ) : HotspotResult()
    }

    private val wifiManager: WifiManager by lazy {
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    }

    @Volatile
    private var lastToggleElapsedRealtimeMs: Long = 0L

    fun getWifiApStateCode(): Int {
        return runCatching {
            val method = WifiManager::class.java.getDeclaredMethod("getWifiApState")
            method.isAccessible = true
            val raw = method.invoke(wifiManager) as? Int ?: -1
            if (raw in 0..4) raw + 10 else raw
        }.getOrDefault(if (lastKnownHotspotEnabled) WIFI_AP_STATE_ENABLED else WIFI_AP_STATE_DISABLED)
    }

    fun isHotspotEnabled(): Boolean {
        val stateCode = getWifiApStateCode()
        if (stateCode == WIFI_AP_STATE_ENABLED) {
            lastKnownHotspotEnabled = true
            return true
        }
        if (stateCode == WIFI_AP_STATE_DISABLED) {
            lastKnownHotspotEnabled = false
            return false
        }

        return runCatching {
            val method = WifiManager::class.java.getDeclaredMethod("isWifiApEnabled")
            method.isAccessible = true
            val active = method.invoke(wifiManager) as? Boolean ?: lastKnownHotspotEnabled
            lastKnownHotspotEnabled = active
            active
        }.getOrDefault(lastKnownHotspotEnabled)
    }

    fun waitForHotspotState(targetEnabled: Boolean, timeoutMs: Long = 2_000L): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val stateCode = getWifiApStateCode()
            val currentEnabled = isHotspotEnabled()
            if (targetEnabled) {
                if (currentEnabled || stateCode == WIFI_AP_STATE_ENABLED) return true
                if (stateCode == WIFI_AP_STATE_ENABLING) {
                    Thread.sleep(180L)
                    if (isHotspotEnabled() || getWifiApStateCode() == WIFI_AP_STATE_ENABLED) return true
                }
            } else {
                if (!currentEnabled && stateCode != WIFI_AP_STATE_ENABLING) return true
            }
            Thread.sleep(140L)
        }
        return isHotspotEnabled() == targetEnabled
    }

    fun isAccessibilityEngineEnabled(): Boolean =
        JustInTimeAccessibilityManager.hasWriteSecureSettings(context) ||
            HotspotAccessibilityService.isAccessibilityServiceEnabled(context)

    fun isBankSafeModeActive(): Boolean =
        JustInTimeAccessibilityManager.hasWriteSecureSettings(context)

    fun enableHotspot(forceUserTest: Boolean = false): HotspotResult {
        val trace = mutableListOf<String>()

        if (!forceUserTest && !SecurityValidator.isCooldownElapsed(lastToggleElapsedRealtimeMs)) {
            trace.add("CooldownGuard: 2.5s rate-limit active")
            return HotspotResult.RestrictedError(
                reason = "Toggle cooldown active (2.5s anti-flap guard).",
                isXiaomiHyperOs = SecurityValidator.isXiaomiHyperOsDevice(),
                stageTrace = trace
            )
        }

        return executeViaAccessibilityEngine(
            targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_ON,
            trace = trace
        )
    }

    fun disableHotspot(forceUserTest: Boolean = false): HotspotResult {
        val trace = mutableListOf<String>()
        return executeViaAccessibilityEngine(
            targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_OFF,
            trace = trace
        )
    }

    private fun executeViaAccessibilityEngine(
        targetState: HotspotAccessibilityService.TargetHotspotState,
        trace: MutableList<String>
    ): HotspotResult {
        val bankSafeActive = JustInTimeAccessibilityManager.hasWriteSecureSettings(context)

        if (bankSafeActive) {
            trace.add("Bank-Safe Mode: Enabling Accessibility on-demand (~2s)")
            val fsmRes: HotspotAccessibilityService.FsmExecutionResult?
            try {
                if (!HotspotAccessibilityService.isServiceConnected()) {
                    val bound = JustInTimeAccessibilityManager.enableTemporarilyAndAwaitBind(
                        context = context,
                        timeoutMs = 2_400L
                    )
                    if (!bound) {
                        trace.add("Bank-Safe Mode: Accessibility service did not bind within 2.4s")
                        return HotspotResult.RestrictedError(
                            reason = "Bank-Safe Mode could not wake Accessibility service in time.",
                            isXiaomiHyperOs = SecurityValidator.isXiaomiHyperOsDevice(),
                            stageTrace = trace
                        )
                    }
                    // Brief settle so SystemUI accessibility window bridge is ready
                    Thread.sleep(150L)
                }

                fsmRes = HotspotAccessibilityService.executeToggleBlocking(targetState)
            } finally {
                // Always turn Accessibility OFF immediately so banking apps never see it active
                JustInTimeAccessibilityManager.disableImmediately(context)
                trace.add("Bank-Safe Mode: Accessibility turned OFF immediately")
            }

            return mapFsmResult(fsmRes, targetState.targetEnabled, trace, bankSafeMode = true)
        }

        // Standard mode (older Android 8–10 or before Bank-Safe Mode is configured)
        val accessibilityConnected = HotspotAccessibilityService.isServiceConnected()
        val accessibilityEnabled = HotspotAccessibilityService.isAccessibilityServiceEnabled(context)

        if (!accessibilityEnabled && !accessibilityConnected) {
            trace.add("HotspotAccessibilityService: Not enabled in Android Accessibility Settings")
            return HotspotResult.PermissionRequired(
                missingPermission = "HotspotAccessibilityService",
                instructions = "Open Setup and enable Step 2 (Accessibility Engine) or Bank-Safe Mode.",
                stageTrace = trace
            )
        }

        if (!accessibilityConnected) {
            trace.add("HotspotAccessibilityService: Enabled in Settings, waiting for system service bind")
            return HotspotResult.PermissionRequired(
                missingPermission = "HotspotAccessibilityService",
                instructions = "Accessibility service is binding — toggle AutoHotspot OFF and ON once in Accessibility Settings.",
                stageTrace = trace
            )
        }

        val fsmRes = HotspotAccessibilityService.executeToggleBlocking(targetState)
        return mapFsmResult(fsmRes, targetState.targetEnabled, trace, bankSafeMode = false)
    }

    private fun mapFsmResult(
        fsmRes: HotspotAccessibilityService.FsmExecutionResult?,
        targetEnabled: Boolean,
        trace: MutableList<String>,
        bankSafeMode: Boolean
    ): HotspotResult {
        if (fsmRes != null) {
            trace.addAll(fsmRes.trace)
            if (fsmRes.success) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                updateKnownHotspotState(targetEnabled)
                waitForHotspotState(targetEnabled = targetEnabled, timeoutMs = 1_200L)
                return HotspotResult.Success(
                    enabled = targetEnabled,
                    engineUsed = if (bankSafeMode) "BankSafeJitAccessibility" else "HotspotAccessibilityService",
                    message = if (bankSafeMode) "${fsmRes.message} (Bank-Safe OFF)" else fsmRes.message,
                    stageTrace = trace
                )
            } else {
                return HotspotResult.RestrictedError(
                    reason = fsmRes.message,
                    isXiaomiHyperOs = SecurityValidator.isXiaomiHyperOsDevice(),
                    stageTrace = trace
                )
            }
        }

        return HotspotResult.RestrictedError(
            reason = "Accessibility FSM did not complete within 5s global timeout.",
            isXiaomiHyperOs = SecurityValidator.isXiaomiHyperOsDevice(),
            stageTrace = trace
        )
    }
}
