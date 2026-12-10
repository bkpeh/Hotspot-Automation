package com.autohotspot.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Self-Contained Universal Android Wi-Fi Hotspot (Tethering) Controller:
 *  - Supports older Android 8.0–10 (API 26–29) and modern Android 11–15 (API 30–35).
 *  - Works across all phone brands: Samsung One UI, Google Pixel, Xiaomi HyperOS/MIUI,
 *    OnePlus OxygenOS, Oppo ColorOS, Vivo, Motorola, Sony, Asus, and Nothing OS.
 *  - 100% self-contained inside AutoHotspot with zero external app dependencies.
 *
 * Execution Cascade:
 *  - Stage 1 (Built-In UID 2000 Engine): Native in-app Wireless Debugging daemon for Android 11–15.
 *  - Stage 2 (TetheringManager): Direct Android 11+ Mainline Tethering reflection.
 *  - Stage 3 (WifiManager SoftAP): `startTetheredHotspot`, `startSoftAp`, and Android 8/9 `setWifiApEnabled`.
 *  - Stage 4 (ConnectivityManager): Direct Android 8.0–10 `startTethering` / `stopTethering` reflection.
 */
class HotspotController(private val context: Context) {

    companion object {
        private const val TAG = "HotspotController"
        private const val TETHERING_WIFI = 0
        const val WIFI_AP_STATE_DISABLING = 10
        const val WIFI_AP_STATE_DISABLED = 11
        const val WIFI_AP_STATE_ENABLING = 12
        const val WIFI_AP_STATE_ENABLED = 13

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

    private val connectivityManager: ConnectivityManager by lazy {
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }

    @Volatile
    private var lastToggleElapsedRealtimeMs: Long = 0L

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                HiddenApiBypass.addHiddenApiExemptions("L")
            }.onFailure { e ->
                Log.w(TAG, "HiddenApiBypass init warning: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun getMethod(clazz: Class<*>, name: String, vararg paramTypes: Class<*>): Method {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            HiddenApiBypass.getDeclaredMethod(clazz, name, *paramTypes)
        } else {
            clazz.getDeclaredMethod(name, *paramTypes)
        }
    }

    private fun getAllMethods(clazz: Class<*>): List<Method> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            HiddenApiBypass.getDeclaredMethods(clazz).filterIsInstance<Method>()
        } else {
            clazz.declaredMethods.toList()
        }
    }

    fun getWifiApStateCode(): Int {
        return runCatching {
            val method = getMethod(WifiManager::class.java, "getWifiApState")
            method.isAccessible = true
            val raw = method.invoke(wifiManager) as? Int ?: -1
            if (raw in 0..4) raw + 10 else raw
        }.getOrDefault(-1)
    }

    fun isHotspotEnabled(): Boolean {
        val stateCode = getWifiApStateCode()
        if (stateCode == WIFI_AP_STATE_ENABLED) return true
        if (stateCode == WIFI_AP_STATE_DISABLED) return false

        return runCatching {
            val isWifiApEnabledMethod = getMethod(WifiManager::class.java, "isWifiApEnabled")
            isWifiApEnabledMethod.isAccessible = true
            isWifiApEnabledMethod.invoke(wifiManager) as? Boolean ?: false
        }.getOrDefault(false)
    }

    fun waitForHotspotState(targetEnabled: Boolean, timeoutMs: Long = 2_400L): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val stateCode = getWifiApStateCode()
            val currentEnabled = isHotspotEnabled()
            if (targetEnabled) {
                if (currentEnabled || stateCode == WIFI_AP_STATE_ENABLED) return true
                if (stateCode == WIFI_AP_STATE_ENABLING) {
                    Thread.sleep(200L)
                    if (isHotspotEnabled() || getWifiApStateCode() == WIFI_AP_STATE_ENABLED) return true
                }
            } else {
                if (!currentEnabled && stateCode != WIFI_AP_STATE_ENABLING) return true
            }
            Thread.sleep(140L)
        }
        return isHotspotEnabled() == targetEnabled
    }

    fun hasWriteSettingsPermission(): Boolean = Settings.System.canWrite(context)

    fun isAccessibilityEngineEnabled(): Boolean =
        HotspotAccessibilityService.isAccessibilityServiceEnabled(context)

    fun isBuiltInDaemonActive(): Boolean = BuiltInAdbManager.isDaemonAliveBlocking(context)

    fun enableHotspot(forceUserTest: Boolean = false): HotspotResult {
        val trace = mutableListOf<String>()

        if (isHotspotEnabled()) {
            trace.add("PreCheck: Hotspot already ON (state=${getWifiApStateCode()})")
            return HotspotResult.Success(
                enabled = true,
                engineUsed = "StateCheck",
                message = "Mobile Hotspot is already ON.",
                stageTrace = trace
            )
        }

        if (!forceUserTest && !SecurityValidator.isCooldownElapsed(lastToggleElapsedRealtimeMs)) {
            trace.add("CooldownGuard: 2.5s rate-limit active")
            return HotspotResult.RestrictedError(
                reason = "Toggle cooldown active (2.5s anti-flap guard).",
                isXiaomiHyperOs = SecurityValidator.isXiaomiHyperOsDevice(),
                stageTrace = trace
            )
        }

        // =========================================================================================
        // STAGE 0: Accessibility Quick Settings FSM Engine (`HotspotAccessibilityService`)
        // Zero ADB / Zero Wi-Fi dependency across Android 8.0–15 and all OEMs
        // =========================================================================================
        val accessibilityConnected = HotspotAccessibilityService.isServiceConnected()
        val accessibilityEnabled = isAccessibilityEngineEnabled()
        if (accessibilityConnected) {
            val fsmRes = HotspotAccessibilityService.executeToggleBlocking(
                HotspotAccessibilityService.TargetHotspotState.TARGET_ON
            )
            if (fsmRes != null) {
                trace.addAll(fsmRes.trace)
                if (fsmRes.success && waitForHotspotState(targetEnabled = true, timeoutMs = 2_400L)) {
                    lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                    return HotspotResult.Success(
                        enabled = true,
                        engineUsed = "HotspotAccessibilityService",
                        message = fsmRes.message,
                        stageTrace = trace
                    )
                }
            }
        } else {
            trace.add("Stage 0 (HotspotAccessibilityService): ${if (accessibilityEnabled) "Waiting for service bind" else "Not enabled"}")
        }

        // =========================================================================================
        // STAGE 1: Built-In UID 2000 Engine (Android 11–15 self-contained Wireless Debugging daemon)
        // =========================================================================================
        val builtInActive = isBuiltInDaemonActive()
        if (builtInActive) {
            val daemonRes = BuiltInAdbManager.sendHotspotCommandBlocking(context, enable = true)
            if (daemonRes.success && waitForHotspotState(targetEnabled = true, timeoutMs = 2_600L)) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                trace.add("Stage 1 (Built-In Engine): Confirmed ON (${daemonRes.response})")
                return HotspotResult.Success(
                    enabled = true,
                    engineUsed = "Built-In Engine",
                    message = "Mobile Hotspot turned ON.",
                    stageTrace = trace
                )
            } else {
                trace.add("Stage 1 (Built-In Engine): ${daemonRes.response}")
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            trace.add("Stage 1 (Built-In Engine): Not active yet")
        }

        // =========================================================================================
        // STAGE 2–4: Direct System APIs (Works on Android 8–10 & unlocked Android 11+ with WRITE_SETTINGS)
        // =========================================================================================
        if (hasWriteSettingsPermission()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val stage2 = invokeTetheringManagerStartTethering(trace)
                if (stage2 != null) {
                    lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                    return stage2
                }
            }

            val stage3 = invokeUniversalWifiManagerSoftAp(enable = true, trace = trace)
            if (stage3 != null) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                return stage3
            }

            val stage4 = invokeConnectivityManagerStartTethering(trace)
            if (stage4 != null) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                return stage4
            }
        } else {
            trace.add("Direct System API: WRITE_SETTINGS permission not granted")
        }

        if (!accessibilityEnabled && !hasWriteSettingsPermission() && !builtInActive) {
            val instruction =
                "Open the Setup tab and enable 'Accessibility Hotspot Engine' (or Built-In Engine) to toggle Mobile Hotspot."
            return HotspotResult.PermissionRequired(
                missingPermission = "Hotspot Control Setup",
                instructions = instruction,
                stageTrace = trace
            )
        }

        return buildRestrictedError(
            throwable = SecurityException("TETHER_PRIVILEGED required by OS"),
            trace = trace
        )
    }

    fun disableHotspot(forceUserTest: Boolean = false): HotspotResult {
        val trace = mutableListOf<String>()

        if (!isHotspotEnabled()) {
            trace.add("PreCheck: Hotspot already OFF (state=${getWifiApStateCode()})")
            return HotspotResult.Success(
                enabled = false,
                engineUsed = "StateCheck",
                message = "Mobile Hotspot is already OFF.",
                stageTrace = trace
            )
        }

        // Stage 0: Accessibility Quick Settings FSM Engine (`HotspotAccessibilityService`)
        if (HotspotAccessibilityService.isServiceConnected()) {
            val fsmRes = HotspotAccessibilityService.executeToggleBlocking(
                HotspotAccessibilityService.TargetHotspotState.TARGET_OFF
            )
            if (fsmRes != null) {
                trace.addAll(fsmRes.trace)
                if (fsmRes.success && waitForHotspotState(targetEnabled = false, timeoutMs = 2_200L)) {
                    lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                    return HotspotResult.Success(
                        enabled = false,
                        engineUsed = "HotspotAccessibilityService",
                        message = fsmRes.message,
                        stageTrace = trace
                    )
                }
            }
        }

        // Stage 1: Built-In UID 2000 Engine
        if (isBuiltInDaemonActive()) {
            val daemonRes = BuiltInAdbManager.sendHotspotCommandBlocking(context, enable = false)
            if (daemonRes.success && waitForHotspotState(targetEnabled = false, timeoutMs = 2_400L)) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                trace.add("Stage 1 (Built-In Engine): Confirmed OFF (${daemonRes.response})")
                return HotspotResult.Success(
                    enabled = false,
                    engineUsed = "Built-In Engine",
                    message = "Mobile Hotspot turned OFF.",
                    stageTrace = trace
                )
            } else {
                trace.add("Stage 1 (Built-In Engine.stop): ${daemonRes.response}")
            }
        }

        // Stage 2–4: Direct System APIs (Android 8.0–15)
        if (hasWriteSettingsPermission()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    val tetheringService = context.getSystemService("tethering")
                    if (tetheringService != null) {
                        val tmClass = Class.forName("android.net.TetheringManager")
                        val stopMethod = getMethod(tmClass, "stopTethering", Int::class.javaPrimitiveType!!)
                        stopMethod.isAccessible = true
                        stopMethod.invoke(tetheringService, TETHERING_WIFI)
                        if (waitForHotspotState(targetEnabled = false, timeoutMs = 1_800L)) {
                            lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                            trace.add("Stage 2 (TetheringManager.stopTethering): Confirmed OFF")
                            return HotspotResult.Success(
                                enabled = false,
                                engineUsed = "TetheringManager",
                                message = "Mobile Hotspot turned OFF.",
                                stageTrace = trace
                            )
                        } else {
                            trace.add("Stage 2 (TetheringManager.stopTethering): AP remained ON")
                        }
                    }
                }.onFailure { e ->
                    trace.add("Stage 2 (TetheringManager.stop): ${(e.cause ?: e).javaClass.simpleName}")
                }
            }

            val stage3 = invokeUniversalWifiManagerSoftAp(enable = false, trace = trace)
            if (stage3 != null) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                return stage3
            }

            runCatching {
                val stopTetheringMethod = getMethod(
                    ConnectivityManager::class.java,
                    "stopTethering",
                    Int::class.javaPrimitiveType!!
                )
                stopTetheringMethod.isAccessible = true
                stopTetheringMethod.invoke(connectivityManager, TETHERING_WIFI)
                if (waitForHotspotState(targetEnabled = false, timeoutMs = 1_800L)) {
                    lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                    trace.add("Stage 4 (ConnectivityManager.stopTethering): Confirmed OFF")
                    return HotspotResult.Success(
                        enabled = false,
                        engineUsed = "ConnectivityManager",
                        message = "Mobile Hotspot turned OFF.",
                        stageTrace = trace
                    )
                } else {
                    trace.add("Stage 4 (ConnectivityManager.stopTethering): AP remained ON")
                }
            }.onFailure { e ->
                trace.add("Stage 4 (ConnectivityManager.stop): ${(e.cause ?: e).javaClass.simpleName}")
            }
        }

        return buildRestrictedError(
            throwable = SecurityException("TETHER_PRIVILEGED required by OS"),
            trace = trace
        )
    }

    private fun invokeTetheringManagerStartTethering(
        trace: MutableList<String>
    ): HotspotResult.Success? {
        return try {
            val tetheringService = context.getSystemService("tethering") ?: run {
                trace.add("Stage 2 (TetheringManager): system service unavailable")
                return null
            }

            val tmClass = Class.forName("android.net.TetheringManager")
            val requestBuilderClass = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
            val builderCtor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                HiddenApiBypass.getDeclaredConstructor(requestBuilderClass, Int::class.javaPrimitiveType)
            } else {
                requestBuilderClass.getDeclaredConstructor(Int::class.javaPrimitiveType)
            }
            builderCtor.isAccessible = true
            val builderInstance = builderCtor.newInstance(TETHERING_WIFI)

            runCatching {
                val setEntitlement = getMethod(
                    requestBuilderClass,
                    "setShouldShowEntitlementUi",
                    Boolean::class.javaPrimitiveType!!
                )
                setEntitlement.isAccessible = true
                setEntitlement.invoke(builderInstance, false)
            }

            val buildMethod = getMethod(requestBuilderClass, "build")
            buildMethod.isAccessible = true
            val tetheringRequest = buildMethod.invoke(builderInstance)

            val callbackInterface = Class.forName("android.net.TetheringManager\$StartTetheringCallback")
            val callbackLatch = CountDownLatch(1)
            val callbackErrorCode = AtomicInteger(0)

            val callbackProxy = Proxy.newProxyInstance(
                callbackInterface.classLoader,
                arrayOf(callbackInterface),
                InvocationHandler { _, method, args ->
                    when (method.name) {
                        "onTetheringStarted" -> callbackLatch.countDown()
                        "onTetheringFailed" -> {
                            val code = (args?.firstOrNull() as? Int) ?: -1
                            callbackErrorCode.set(code)
                            callbackLatch.countDown()
                        }
                    }
                    null
                }
            )

            val directExecutor = Executor { runnable -> runnable.run() }
            val startTetheringMethod = getMethod(
                tmClass,
                "startTethering",
                tetheringRequest.javaClass,
                Executor::class.java,
                callbackInterface
            )
            startTetheringMethod.isAccessible = true
            startTetheringMethod.invoke(tetheringService, tetheringRequest, directExecutor, callbackProxy)

            callbackLatch.await(700L, TimeUnit.MILLISECONDS)
            val errCode = callbackErrorCode.get()
            if (errCode != 0) {
                trace.add("Stage 2 (TetheringManager): Rejected by OS (code=$errCode)")
                return null
            }

            if (waitForHotspotState(targetEnabled = true, timeoutMs = 2_000L)) {
                trace.add("Stage 2 (TetheringManager): Confirmed ON")
                HotspotResult.Success(
                    enabled = true,
                    engineUsed = "TetheringManager",
                    message = "Mobile Hotspot turned ON.",
                    stageTrace = trace
                )
            } else {
                trace.add("Stage 2 (TetheringManager): AP state remained ${getWifiApStateCode()}")
                null
            }
        } catch (e: Throwable) {
            val rootCause = e.cause ?: e
            trace.add("Stage 2 (TetheringManager): ${rootCause.javaClass.simpleName}")
            null
        }
    }

    /**
     * Stage 3: Universal `WifiManager` SoftAP reflection across Android 8.0–15:
     *  - `startTetheredHotspot(SoftApConfiguration?)` (Android 11+)
     *  - `startSoftAp(WifiConfiguration?)` (Android 9–14)
     *  - `setWifiApEnabled(WifiConfiguration?, boolean)` (Older Android 8.0–9)
     */
    @Suppress("DEPRECATION")
    private fun invokeUniversalWifiManagerSoftAp(
        enable: Boolean,
        trace: MutableList<String>
    ): HotspotResult.Success? {
        if (enable) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    val softApConfigClass = Class.forName("android.net.wifi.SoftApConfiguration")
                    val startTetheredMethod = getMethod(
                        WifiManager::class.java,
                        "startTetheredHotspot",
                        softApConfigClass
                    )
                    startTetheredMethod.isAccessible = true
                    startTetheredMethod.invoke(wifiManager, null)
                    if (waitForHotspotState(targetEnabled = true, timeoutMs = 1_800L)) {
                        trace.add("Stage 3A (WifiManager.startTetheredHotspot): Confirmed ON")
                        return HotspotResult.Success(
                            enabled = true,
                            engineUsed = "WifiManager.startTetheredHotspot",
                            message = "Mobile Hotspot turned ON.",
                            stageTrace = trace
                        )
                    }
                }.onFailure { e ->
                    trace.add("Stage 3A (startTetheredHotspot): ${(e.cause ?: e).javaClass.simpleName}")
                }
            }

            runCatching {
                val startSoftApMethod = getMethod(
                    WifiManager::class.java,
                    "startSoftAp",
                    WifiConfiguration::class.java
                )
                startSoftApMethod.isAccessible = true
                startSoftApMethod.invoke(wifiManager, null)
                if (waitForHotspotState(targetEnabled = true, timeoutMs = 1_800L)) {
                    trace.add("Stage 3B (WifiManager.startSoftAp): Confirmed ON")
                    return HotspotResult.Success(
                        enabled = true,
                        engineUsed = "WifiManager.startSoftAp",
                        message = "Mobile Hotspot turned ON.",
                        stageTrace = trace
                    )
                }
            }.onFailure { e ->
                trace.add("Stage 3B (startSoftAp): ${(e.cause ?: e).javaClass.simpleName}")
            }

            // Legacy Android 8.0 / 8.1 / 9 fallback: setWifiApEnabled(null, true)
            runCatching {
                val setApMethod = getMethod(
                    WifiManager::class.java,
                    "setWifiApEnabled",
                    WifiConfiguration::class.java,
                    Boolean::class.javaPrimitiveType!!
                )
                setApMethod.isAccessible = true
                setApMethod.invoke(wifiManager, null, true)
                if (waitForHotspotState(targetEnabled = true, timeoutMs = 1_800L)) {
                    trace.add("Stage 3C (WifiManager.setWifiApEnabled): Confirmed ON")
                    return HotspotResult.Success(
                        enabled = true,
                        engineUsed = "WifiManager.setWifiApEnabled",
                        message = "Mobile Hotspot turned ON.",
                        stageTrace = trace
                    )
                }
            }.onFailure { e ->
                trace.add("Stage 3C (setWifiApEnabled): ${(e.cause ?: e).javaClass.simpleName}")
            }
        } else {
            runCatching {
                val stopSoftApMethod = getMethod(WifiManager::class.java, "stopSoftAp")
                stopSoftApMethod.isAccessible = true
                stopSoftApMethod.invoke(wifiManager)
                if (waitForHotspotState(targetEnabled = false, timeoutMs = 1_800L)) {
                    trace.add("Stage 3A (WifiManager.stopSoftAp): Confirmed OFF")
                    return HotspotResult.Success(
                        enabled = false,
                        engineUsed = "WifiManager.stopSoftAp",
                        message = "Mobile Hotspot turned OFF.",
                        stageTrace = trace
                    )
                }
            }.onFailure { e ->
                trace.add("Stage 3A (stopSoftAp): ${(e.cause ?: e).javaClass.simpleName}")
            }

            runCatching {
                val setApMethod = getMethod(
                    WifiManager::class.java,
                    "setWifiApEnabled",
                    WifiConfiguration::class.java,
                    Boolean::class.javaPrimitiveType!!
                )
                setApMethod.isAccessible = true
                setApMethod.invoke(wifiManager, null, false)
                if (waitForHotspotState(targetEnabled = false, timeoutMs = 1_800L)) {
                    trace.add("Stage 3B (WifiManager.setWifiApEnabled): Confirmed OFF")
                    return HotspotResult.Success(
                        enabled = false,
                        engineUsed = "WifiManager.setWifiApEnabled",
                        message = "Mobile Hotspot turned OFF.",
                        stageTrace = trace
                    )
                }
            }.onFailure { e ->
                trace.add("Stage 3B (setWifiApEnabled): ${(e.cause ?: e).javaClass.simpleName}")
            }
        }
        return null
    }

    /**
     * Stage 4: Older Android 8.0–10 (API 26–29) `ConnectivityManager.startTethering` reflection.
     */
    private fun invokeConnectivityManagerStartTethering(
        trace: MutableList<String>
    ): HotspotResult.Success? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return null
        }

        return try {
            val callbackClass = Class.forName("android.net.ConnectivityManager\$OnStartTetheringCallback")
            val handler = Handler(Looper.getMainLooper())
            val startTetheringMethod = getMethod(
                ConnectivityManager::class.java,
                "startTethering",
                Int::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                callbackClass,
                Handler::class.java
            )
            startTetheringMethod.isAccessible = true
            startTetheringMethod.invoke(
                connectivityManager,
                TETHERING_WIFI,
                false,
                null,
                handler
            )

            if (waitForHotspotState(targetEnabled = true, timeoutMs = 1_800L)) {
                trace.add("Stage 4 (ConnectivityManager): Confirmed ON")
                HotspotResult.Success(
                    enabled = true,
                    engineUsed = "ConnectivityManager",
                    message = "Mobile Hotspot turned ON.",
                    stageTrace = trace
                )
            } else {
                trace.add("Stage 4 (ConnectivityManager): AP state remained ${getWifiApStateCode()}")
                null
            }
        } catch (e: Throwable) {
            val rootCause = e.cause ?: e
            trace.add("Stage 4 (ConnectivityManager): ${rootCause.javaClass.simpleName}")
            null
        }
    }

    private fun buildRestrictedError(
        throwable: Throwable,
        trace: List<String>
    ): HotspotResult.RestrictedError {
        val isXiaomi = SecurityValidator.isXiaomiHyperOsDevice()
        val builtInActive = isBuiltInDaemonActive()
        val deviceLabel = if (isXiaomi) {
            "${Build.MODEL} (Xiaomi HyperOS/MIUI)"
        } else {
            "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})"
        }

        val reason = when {
            builtInActive ->
                if (isXiaomi) {
                    "Built-In Engine responded but hotspot state remained unchanged (${throwable.message ?: throwable.javaClass.simpleName}). " +
                        "Verify 'USB debugging (Security settings)' is enabled in Developer Options."
                } else {
                    "Built-In Engine responded but hotspot state remained unchanged (${throwable.message ?: throwable.javaClass.simpleName})."
                }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                "$deviceLabel requires the Built-In Hotspot Engine (Error 14: TETHER_PRIVILEGED). " +
                    "Open the Setup tab and tap 'Enable Engine'."
            else ->
                "$deviceLabel blocked unprivileged tethering. Open the Setup tab and grant 'Modify System Settings'."
        }

        return HotspotResult.RestrictedError(
            reason = reason,
            isXiaomiHyperOs = isXiaomi,
            stageTrace = trace
        )
    }
}
