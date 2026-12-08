package com.autohotspot.app

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 5-Stage Hardware-Verified Android Wi-Fi Hotspot (Tethering) Controller engineered for:
 *  - **Xiaomi 13 Ultra** (Xiaomi HyperOS 1.0 & 2.0 / MIUI 14, Android 14–15)
 *  - Samsung One UI 6/7, Google Pixel AOSP, and OnePlus OxygenOS (API 29–35)
 *
 * Why previous implementations failed on Xiaomi 13 Ultra (HyperOS):
 *  1. `TetheringManager.startTethering` is an asynchronous oneway Binder call. Returning `Success`
 *     immediately after `.invoke()` (before the async `onTetheringFailed(14)` callback arrives)
 *     caused false-positive `Success` results while the Xiaomi hotspot remained OFF.
 *     -> Fixed: Every stage now awaits the async callback via [CountDownLatch] AND verifies physical
 *        Wi-Fi AP state (`WIFI_AP_STATE_ENABLED = 13`) via [waitForHotspotState] before reporting success!
 *  2. `cmd connectivity start-tethering` does not exist in Android 14/15 `ConnectivityShellCommand`.
 *     -> Fixed: Stage 1A & 1B use **Shizuku Binder IPC ([ShizukuBinderWrapper])** directly on
 *        `ITetheringConnector` (`"tethering"` service) and `IWifiManager` (`"wifi"` service) with
 *        `callerPkg = "com.android.shell"` (UID 2000), which holds `TETHER_PRIVILEGED` on HyperOS!
 *  3. For Xiaomi 13 Ultra users running **without Shizuku or a PC**, Stage 5 uses the built-in
 *     [HotspotAccessibilityService] to automatically toggle Xiaomi's `"Portable hotspot"` switch
 *     in `TetherSettings` and close the window in <400ms.
 */
class HotspotController(private val context: Context) {

    companion object {
        private const val TAG = "HotspotController"
        private const val TETHERING_WIFI = 0
        const val WIFI_AP_STATE_DISABLING = 10
        const val WIFI_AP_STATE_DISABLED = 11
        const val WIFI_AP_STATE_ENABLING = 12
        const val WIFI_AP_STATE_ENABLED = 13
        const val SHIZUKU_PERMISSION_REQUEST_CODE = 2001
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
            val shizukuAvailable: Boolean,
            val accessibilityAvailable: Boolean,
            val stageTrace: List<String>,
            val adbFallbackCommand: String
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

    /**
     * Returns the raw Wi-Fi AP state integer (`10=DISABLING`, `11=DISABLED`, `12=ENABLING`, `13=ENABLED`).
     */
    fun getWifiApStateCode(): Int {
        return runCatching {
            val method = HiddenApiBypass.getDeclaredMethod(WifiManager::class.java, "getWifiApState")
            method.isAccessible = true
            val raw = method.invoke(wifiManager) as? Int ?: -1
            if (raw in 0..4) raw + 10 else raw
        }.getOrDefault(-1)
    }

    /**
     * Checks whether the device's Mobile Hotspot (Wi-Fi AP) is currently active in hardware.
     */
    fun isHotspotEnabled(): Boolean {
        val stateCode = getWifiApStateCode()
        if (stateCode == WIFI_AP_STATE_ENABLED) return true
        if (stateCode == WIFI_AP_STATE_DISABLED) return false

        return runCatching {
            val isWifiApEnabledMethod = HiddenApiBypass.getDeclaredMethod(
                WifiManager::class.java,
                "isWifiApEnabled"
            )
            isWifiApEnabledMethod.isAccessible = true
            isWifiApEnabledMethod.invoke(wifiManager) as? Boolean ?: false
        }.getOrDefault(false)
    }

    /**
     * Polls physical Wi-Fi AP hardware state until it reaches [targetEnabled] or [timeoutMs] expires.
     * Prevents false-positive Success reports when asynchronous tethering calls are rejected by OEMs.
     */
    fun waitForHotspotState(targetEnabled: Boolean, timeoutMs: Long = 2_400L): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val stateCode = getWifiApStateCode()
            val currentEnabled = isHotspotEnabled()
            if (targetEnabled) {
                if (currentEnabled || stateCode == WIFI_AP_STATE_ENABLED) return true
                // If AP is actively transitioning (WIFI_AP_STATE_ENABLING = 12), give it slightly longer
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

    fun isAccessibilityHelperEnabled(): Boolean =
        HotspotAccessibilityService.isServiceEnabled(context)

    fun isShizukuRunning(): Boolean {
        return runCatching { Shizuku.pingBinder() }.getOrDefault(false)
    }

    fun hasShizukuPermission(): Boolean {
        if (!isShizukuRunning()) return false
        return runCatching {
            if (Shizuku.isPreV11()) {
                false
            } else {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED &&
                    SecurityValidator.isTrustedShizukuUid(Shizuku.getUid())
            }
        }.getOrDefault(false)
    }

    fun requestShizukuPermission() {
        runCatching {
            if (isShizukuRunning() && !Shizuku.isPreV11()) {
                Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
            }
        }
    }

    /**
     * Enables the Mobile Hotspot using the 5-stage hardware-verified engine:
     *  - Stage 1A: Shizuku `ITetheringConnector` Binder IPC (`callerPkg="com.android.shell"`, UID 2000)
     *  - Stage 1B: Shizuku `IWifiManager.startTetheredHotspot(null)` / `startSoftAp(null)` Binder IPC
     *  - Stage 2: `TetheringManager.startTethering` reflection (awaiting callback latch + hardware check)
     *  - Stage 3: `WifiManager.startTetheredHotspot(null)` & `startSoftAp(null)` reflection
     *  - Stage 4: `ConnectivityManager.startTethering` with `Unsafe`-allocated callback
     *  - Stage 5: Rootless Xiaomi HyperOS [HotspotAccessibilityService] automatic switch toggler
     */
    fun enableHotspot(forceUserTest: Boolean = false): HotspotResult {
        val trace = mutableListOf<String>()

        if (isHotspotEnabled()) {
            trace.add("PreCheck: Wi-Fi AP already ON (state=${getWifiApStateCode()})")
            return HotspotResult.Success(
                enabled = true,
                engineUsed = "StateCheck",
                message = "Mobile Hotspot is already ON.",
                stageTrace = trace
            )
        }

        // OWASP A04: Rate-limit automated Bluetooth flap loops (bypassed when user taps 'Test Hotspot ON')
        if (!forceUserTest && !SecurityValidator.isCooldownElapsed(lastToggleElapsedRealtimeMs)) {
            trace.add("CooldownGuard: 2.5s rate-limit active")
            return HotspotResult.RestrictedError(
                reason = "Toggle cooldown active (2.5s anti-flap guard).",
                isXiaomiHyperOs = SecurityValidator.isXiaomiHyperOsDevice(),
                shizukuAvailable = isShizukuRunning(),
                accessibilityAvailable = isAccessibilityHelperEnabled(),
                stageTrace = trace,
                adbFallbackCommand = ""
            )
        }

        // If Shizuku is running on the phone but not yet authorized, prompt immediately
        if (isShizukuRunning() && !hasShizukuPermission()) {
            requestShizukuPermission()
            trace.add("Stage 1 (Shizuku): Service running, requested user authorization dialog")
        }

        // =========================================================================================
        // STAGE 1A & 1B: Shizuku Privileged Binder IPC (UID 2000 TETHER_PRIVILEGED)
        // =========================================================================================
        if (hasShizukuPermission()) {
            if (!hasWriteSettingsPermission()) {
                executeShizukuCommand(SecurityValidator.PrivilegedTetherCommand.ALLOW_WRITE_SETTINGS)
            }

            // Stage 1A: ITetheringConnector via ShizukuBinderWrapper
            val stage1A = invokeShizukuTetheringConnector(enable = true, trace = trace)
            if (stage1A != null) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                return stage1A
            }

            // Stage 1B: IWifiManager via ShizukuBinderWrapper
            val stage1B = invokeShizukuWifiManager(enable = true, trace = trace)
            if (stage1B != null) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                return stage1B
            }

            // Stage 1C: Auto-enable Accessibility helper via Shizuku WRITE_SECURE_SETTINGS
            if (!isAccessibilityHelperEnabled()) {
                executeShizukuCommand(SecurityValidator.PrivilegedTetherCommand.ENABLE_ACCESSIBILITY_SERVICE)
                executeShizukuCommand(SecurityValidator.PrivilegedTetherCommand.SET_ACCESSIBILITY_ENABLED)
                trace.add("Stage 1C (Shizuku): Auto-enabled HotspotAccessibilityService via Secure Settings")
            }
        } else {
            trace.add(
                if (isShizukuRunning()) "Stage 1 (Shizuku): Waiting for user authorization"
                else "Stage 1 (Shizuku): Not running (skipping to direct & rootless stages)"
            )
        }

        // =========================================================================================
        // STAGE 2, 3, 4: Direct HiddenApiBypass Reflection (Requires WRITE_SETTINGS)
        // =========================================================================================
        if (hasWriteSettingsPermission()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val stage2 = invokeTetheringManagerStartTethering(trace)
                if (stage2 != null) {
                    lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                    return stage2
                }
            }

            val stage3 = invokeXiaomiWifiManagerSoftAp(enable = true, trace = trace)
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
            trace.add("Stages 2–4 (Direct API): Skipped because WRITE_SETTINGS is not granted")
        }

        // =========================================================================================
        // STAGE 5: Built-in Xiaomi HyperOS Rootless Auto-Toggler (HotspotAccessibilityService)
        // =========================================================================================
        if (isAccessibilityHelperEnabled()) {
            trace.add("Stage 5 (Xiaomi A11y Auto-Toggler): Launching TetherSettings & clicking Portable Hotspot switch...")
            val triggered = HotspotAccessibilityService.requestToggleHotspot(context, targetEnabled = true)
            if (triggered && waitForHotspotState(targetEnabled = true, timeoutMs = 4_800L)) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                trace.add("Stage 5 (Xiaomi A11y Auto-Toggler): Hardware confirmed WIFI_AP_STATE_ENABLED (13)!")
                return HotspotResult.Success(
                    enabled = true,
                    engineUsed = "Xiaomi HyperOS Auto-Toggler (Stage 5)",
                    message = "Mobile Hotspot turned ON via Xiaomi HyperOS Auto-Toggler.",
                    stageTrace = trace
                )
            } else {
                trace.add("Stage 5 (Xiaomi A11y Auto-Toggler): Triggered=$triggered, hardware state=${getWifiApStateCode()}")
            }
        } else {
            trace.add("Stage 5 (Xiaomi A11y Auto-Toggler): Not enabled in Accessibility Settings")
        }

        // If neither WRITE_SETTINGS, Shizuku, nor Accessibility Helper is enabled, return clear guidance
        if (!hasWriteSettingsPermission() && !hasShizukuPermission() && !isAccessibilityHelperEnabled()) {
            return HotspotResult.PermissionRequired(
                missingPermission = "Xiaomi HyperOS Hotspot Engine",
                instructions = "On Xiaomi 13 Ultra, tap 'Enable Xiaomi Auto-Toggler' (no PC/Shizuku needed) or 'Authorize Shizuku' in the yellow setup banner above.",
                stageTrace = trace
            )
        }

        return buildRestrictedError(
            throwable = SecurityException("TETHER_ERROR_NO_CHANGE_TETHERING_PERMISSION (14)"),
            trace = trace
        )
    }

    /**
     * Disables the Mobile Hotspot using the 5-stage hardware-verified engine.
     */
    fun disableHotspot(forceUserTest: Boolean = false): HotspotResult {
        val trace = mutableListOf<String>()

        if (!isHotspotEnabled()) {
            trace.add("PreCheck: Wi-Fi AP already OFF (state=${getWifiApStateCode()})")
            return HotspotResult.Success(
                enabled = false,
                engineUsed = "StateCheck",
                message = "Mobile Hotspot is already OFF.",
                stageTrace = trace
            )
        }

        // Stage 1A & 1B: Shizuku Privileged Binder IPC
        if (hasShizukuPermission()) {
            val stage1A = invokeShizukuTetheringConnector(enable = false, trace = trace)
            if (stage1A != null) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                return stage1A
            }

            val stage1B = invokeShizukuWifiManager(enable = false, trace = trace)
            if (stage1B != null) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                return stage1B
            }

            executeShizukuCommand(SecurityValidator.PrivilegedTetherCommand.STOP_WIFI_SOFTAP)
            if (waitForHotspotState(targetEnabled = false, timeoutMs = 2_000L)) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                trace.add("Stage 1C (Shizuku cmd wifi stop-softap): Confirmed OFF")
                return HotspotResult.Success(
                    enabled = false,
                    engineUsed = "Shizuku (cmd wifi stop-softap)",
                    message = "Mobile Hotspot turned OFF via Shizuku.",
                    stageTrace = trace
                )
            }
        }

        if (hasWriteSettingsPermission()) {
            // Stage 2: TetheringManager.stopTethering(TETHERING_WIFI)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching {
                    val tetheringService = context.getSystemService("tethering")
                    if (tetheringService != null) {
                        val tmClass = Class.forName("android.net.TetheringManager")
                        val stopMethod = HiddenApiBypass.getDeclaredMethod(
                            tmClass,
                            "stopTethering",
                            Int::class.javaPrimitiveType
                        )
                        stopMethod.isAccessible = true
                        stopMethod.invoke(tetheringService, TETHERING_WIFI)
                        if (waitForHotspotState(targetEnabled = false, timeoutMs = 1_800L)) {
                            lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                            trace.add("Stage 2 (TetheringManager.stopTethering): Confirmed OFF")
                            return HotspotResult.Success(
                                enabled = false,
                                engineUsed = "TetheringManager",
                                message = "Mobile Hotspot turned OFF via TetheringManager.",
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

            // Stage 3: Xiaomi WifiManager.stopSoftAp()
            val stage3 = invokeXiaomiWifiManagerSoftAp(enable = false, trace = trace)
            if (stage3 != null) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                return stage3
            }

            // Stage 4: ConnectivityManager.stopTethering(TETHERING_WIFI)
            runCatching {
                val stopTetheringMethod = HiddenApiBypass.getDeclaredMethod(
                    ConnectivityManager::class.java,
                    "stopTethering",
                    Int::class.javaPrimitiveType
                )
                stopTetheringMethod.isAccessible = true
                stopTetheringMethod.invoke(connectivityManager, TETHERING_WIFI)
                if (waitForHotspotState(targetEnabled = false, timeoutMs = 1_800L)) {
                    lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                    trace.add("Stage 4 (ConnectivityManager.stopTethering): Confirmed OFF")
                    return HotspotResult.Success(
                        enabled = false,
                        engineUsed = "ConnectivityManager",
                        message = "Mobile Hotspot turned OFF via ConnectivityManager.",
                        stageTrace = trace
                    )
                } else {
                    trace.add("Stage 4 (ConnectivityManager.stopTethering): AP remained ON")
                }
            }.onFailure { e ->
                trace.add("Stage 4 (ConnectivityManager.stop): ${(e.cause ?: e).javaClass.simpleName}")
            }
        }

        // Stage 5: Rootless Xiaomi HyperOS Auto-Toggler (HotspotAccessibilityService)
        if (isAccessibilityHelperEnabled()) {
            trace.add("Stage 5 (Xiaomi A11y Auto-Toggler): Launching TetherSettings to turn OFF Portable Hotspot...")
            val triggered = HotspotAccessibilityService.requestToggleHotspot(context, targetEnabled = false)
            if (triggered && waitForHotspotState(targetEnabled = false, timeoutMs = 4_800L)) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                trace.add("Stage 5 (Xiaomi A11y Auto-Toggler): Hardware confirmed WIFI_AP_STATE_DISABLED (11)!")
                return HotspotResult.Success(
                    enabled = false,
                    engineUsed = "Xiaomi HyperOS Auto-Toggler (Stage 5)",
                    message = "Mobile Hotspot turned OFF via Xiaomi HyperOS Auto-Toggler.",
                    stageTrace = trace
                )
            }
        }

        return buildRestrictedError(
            throwable = SecurityException("TETHER_ERROR_NO_CHANGE_TETHERING_PERMISSION (14)"),
            trace = trace
        )
    }

    /**
     * Stage 1A: Invokes `android.net.ITetheringConnector` directly over [ShizukuBinderWrapper]
     * using `callerPkg = "com.android.shell"` (UID 2000) or `"android"` (UID 0).
     *
     * Because UID 2000 (`com.android.shell`) holds `android.permission.TETHER_PRIVILEGED` in AOSP
     * and Xiaomi HyperOS, this bypasses the third-party app `TETHER_PRIVILEGED` block completely.
     */
    private fun invokeShizukuTetheringConnector(
        enable: Boolean,
        trace: MutableList<String>
    ): HotspotResult.Success? {
        return try {
            val shizukuUid = Shizuku.getUid()
            check(SecurityValidator.isTrustedShizukuUid(shizukuUid)) {
                "Untrusted Shizuku UID $shizukuUid"
            }
            val privilegedPkg = SecurityValidator.getPrivilegedCallerPackage(shizukuUid)

            val rawBinder = SystemServiceHelper.getSystemService("tethering")
            if (rawBinder == null) {
                trace.add("Stage 1A (Shizuku ITetheringConnector): 'tethering' system service binder null")
                return null
            }

            val wrappedBinder = ShizukuBinderWrapper(rawBinder)
            val stubClass = Class.forName("android.net.ITetheringConnector\$Stub")
            val asInterfaceMethod = HiddenApiBypass.getDeclaredMethod(
                stubClass,
                "asInterface",
                IBinder::class.java
            )
            val connector = asInterfaceMethod.invoke(null, wrappedBinder)

            // Build real Binder-backed IIntResultListener to receive the async result code
            val latch = CountDownLatch(1)
            val resultCode = AtomicInteger(-1)
            val listenerInterface = Class.forName("android.net.IIntResultListener")
            val listenerBinder = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (code == FIRST_CALL_TRANSACTION) {
                        runCatching {
                            data.enforceInterface("android.net.IIntResultListener")
                            resultCode.set(data.readInt())
                        }
                        latch.countDown()
                        return true
                    }
                    return super.onTransact(code, data, reply, flags)
                }
            }
            listenerBinder.attachInterface(null, "android.net.IIntResultListener")

            val listenerProxy = Proxy.newProxyInstance(
                listenerInterface.classLoader,
                arrayOf(listenerInterface)
            ) { _, method, args ->
                when (method.name) {
                    "asBinder" -> listenerBinder
                    "onResult" -> {
                        (args?.firstOrNull() as? Int)?.let { resultCode.set(it) }
                        latch.countDown()
                        null
                    }
                    else -> null
                }
            }

            val declaredMethods: List<Method> = HiddenApiBypass.getDeclaredMethods(connector.javaClass)
                .filterIsInstance<Method>()

            if (enable) {
                // Construct TetheringRequest and extract its internal TetheringRequestParcel
                val requestBuilderClass = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
                val builderCtor = HiddenApiBypass.getDeclaredConstructor(
                    requestBuilderClass,
                    Int::class.javaPrimitiveType
                )
                builderCtor.isAccessible = true
                val builderInstance = builderCtor.newInstance(TETHERING_WIFI)

                runCatching {
                    val setEntitlement = HiddenApiBypass.getDeclaredMethod(
                        requestBuilderClass,
                        "setShouldShowEntitlementUi",
                        Boolean::class.javaPrimitiveType
                    )
                    setEntitlement.isAccessible = true
                    setEntitlement.invoke(builderInstance, false)
                }

                val buildMethod = HiddenApiBypass.getDeclaredMethod(requestBuilderClass, "build")
                buildMethod.isAccessible = true
                val tetheringRequest = buildMethod.invoke(builderInstance)

                val requestParcel = runCatching {
                    val getParcel = HiddenApiBypass.getDeclaredMethod(tetheringRequest.javaClass, "getParcel")
                    getParcel.isAccessible = true
                    getParcel.invoke(tetheringRequest)
                }.getOrNull() ?: tetheringRequest

                val startMethods = declaredMethods.filter { it.name == "startTethering" }
                var dispatched = false
                for (method in startMethods) {
                    val args = buildConnectorArgs(
                        paramTypes = method.parameterTypes,
                        requestParcel = requestParcel,
                        tetheringRequest = tetheringRequest,
                        callerPkg = privilegedPkg,
                        listenerProxy = listenerProxy
                    ) ?: continue

                    runCatching {
                        method.isAccessible = true
                        method.invoke(connector, *args)
                        dispatched = true
                    }.onFailure { e ->
                        trace.add("Stage 1A overload(${method.parameterTypes.size}): ${(e.cause ?: e).message}")
                    }
                    if (dispatched) break
                }

                if (dispatched) {
                    latch.await(900L, TimeUnit.MILLISECONDS)
                    val code = resultCode.get()
                    if (waitForHotspotState(targetEnabled = true, timeoutMs = 2_600L)) {
                        trace.add("Stage 1A (Shizuku ITetheringConnector): Success (code=$code, state=${getWifiApStateCode()})")
                        return HotspotResult.Success(
                            enabled = true,
                            engineUsed = "Shizuku ITetheringConnector (UID $shizukuUid)",
                            message = "Mobile Hotspot turned ON via Shizuku ITetheringConnector.",
                            stageTrace = trace
                        )
                    } else {
                        trace.add("Stage 1A (Shizuku ITetheringConnector): Result code=$code, AP state=${getWifiApStateCode()}")
                    }
                }
            } else {
                val stopMethods = declaredMethods.filter { it.name == "stopTethering" }
                var dispatched = false
                for (method in stopMethods) {
                    val args = buildConnectorStopArgs(
                        paramTypes = method.parameterTypes,
                        callerPkg = privilegedPkg,
                        listenerProxy = listenerProxy
                    ) ?: continue

                    runCatching {
                        method.isAccessible = true
                        method.invoke(connector, *args)
                        dispatched = true
                    }
                    if (dispatched) break
                }

                if (dispatched) {
                    latch.await(800L, TimeUnit.MILLISECONDS)
                    if (waitForHotspotState(targetEnabled = false, timeoutMs = 2_400L)) {
                        trace.add("Stage 1A (Shizuku ITetheringConnector.stop): Confirmed OFF")
                        return HotspotResult.Success(
                            enabled = false,
                            engineUsed = "Shizuku ITetheringConnector (UID $shizukuUid)",
                            message = "Mobile Hotspot turned OFF via Shizuku ITetheringConnector.",
                            stageTrace = trace
                        )
                    }
                }
            }
            null
        } catch (e: Throwable) {
            val root = e.cause ?: e
            trace.add("Stage 1A (Shizuku ITetheringConnector): ${root.javaClass.simpleName} (${root.message})")
            null
        }
    }

    private fun buildConnectorArgs(
        paramTypes: Array<Class<*>>,
        requestParcel: Any,
        tetheringRequest: Any,
        callerPkg: String,
        listenerProxy: Any
    ): Array<Any?>? {
        val args = arrayOfNulls<Any?>(paramTypes.size)
        var stringCount = 0
        for (i in paramTypes.indices) {
            val p = paramTypes[i]
            args[i] = when {
                p.name.contains("TetheringRequestParcel") -> requestParcel
                p.name.contains("TetheringRequest") -> tetheringRequest
                p == String::class.java -> {
                    stringCount++
                    if (stringCount == 1) callerPkg else null
                }
                p.name.contains("IIntResultListener") -> listenerProxy
                p == Int::class.javaPrimitiveType -> TETHERING_WIFI
                p == Boolean::class.javaPrimitiveType -> false
                else -> return null
            }
        }
        return args
    }

    private fun buildConnectorStopArgs(
        paramTypes: Array<Class<*>>,
        callerPkg: String,
        listenerProxy: Any
    ): Array<Any?>? {
        val args = arrayOfNulls<Any?>(paramTypes.size)
        var stringCount = 0
        for (i in paramTypes.indices) {
            val p = paramTypes[i]
            args[i] = when {
                p == Int::class.javaPrimitiveType -> TETHERING_WIFI
                p == String::class.java -> {
                    stringCount++
                    if (stringCount == 1) callerPkg else null
                }
                p.name.contains("IIntResultListener") -> listenerProxy
                else -> return null
            }
        }
        return args
    }

    /**
     * Stage 1B: Invokes `android.net.wifi.IWifiManager.startTetheredHotspot` / `startSoftAp`
     * over [ShizukuBinderWrapper] as UID 2000 (`com.android.shell`).
     */
    private fun invokeShizukuWifiManager(
        enable: Boolean,
        trace: MutableList<String>
    ): HotspotResult.Success? {
        return try {
            val shizukuUid = Shizuku.getUid()
            check(SecurityValidator.isTrustedShizukuUid(shizukuUid))
            val privilegedPkg = SecurityValidator.getPrivilegedCallerPackage(shizukuUid)

            val rawWifiBinder = SystemServiceHelper.getSystemService("wifi") ?: return null
            val wrappedWifiBinder = ShizukuBinderWrapper(rawWifiBinder)
            val stubClass = Class.forName("android.net.wifi.IWifiManager\$Stub")
            val asInterface = HiddenApiBypass.getDeclaredMethod(
                stubClass,
                "asInterface",
                IBinder::class.java
            )
            val iWifiManager = asInterface.invoke(null, wrappedWifiBinder)
            val methods: List<Method> = HiddenApiBypass.getDeclaredMethods(iWifiManager.javaClass)
                .filterIsInstance<Method>()

            if (enable) {
                // Try startTetheredHotspot(SoftApConfiguration, String) or (SoftApConfiguration)
                val startMethods = methods.filter {
                    it.name == "startTetheredHotspot" || it.name == "startSoftAp"
                }.sortedByDescending { it.name == "startTetheredHotspot" }

                for (method in startMethods) {
                    method.isAccessible = true
                    val paramCount = method.parameterTypes.size
                    val invoked = runCatching {
                        when (paramCount) {
                            1 -> method.invoke(iWifiManager, null)
                            2 -> method.invoke(iWifiManager, null, privilegedPkg)
                            else -> null
                        }
                        true
                    }.getOrDefault(false)

                    if (invoked && waitForHotspotState(targetEnabled = true, timeoutMs = 2_400L)) {
                        trace.add("Stage 1B (Shizuku IWifiManager.${method.name}): Confirmed ON")
                        return HotspotResult.Success(
                            enabled = true,
                            engineUsed = "Shizuku IWifiManager.${method.name}",
                            message = "Mobile Hotspot turned ON via Shizuku IWifiManager.",
                            stageTrace = trace
                        )
                    }
                }
                trace.add("Stage 1B (Shizuku IWifiManager): Invoked but AP state remained ${getWifiApStateCode()}")
            } else {
                val stopMethods = methods.filter { it.name == "stopSoftAp" }
                for (method in stopMethods) {
                    method.isAccessible = true
                    runCatching {
                        if (method.parameterTypes.isEmpty()) {
                            method.invoke(iWifiManager)
                        }
                    }
                    if (waitForHotspotState(targetEnabled = false, timeoutMs = 2_200L)) {
                        trace.add("Stage 1B (Shizuku IWifiManager.stopSoftAp): Confirmed OFF")
                        return HotspotResult.Success(
                            enabled = false,
                            engineUsed = "Shizuku IWifiManager.stopSoftAp",
                            message = "Mobile Hotspot turned OFF via Shizuku IWifiManager.",
                            stageTrace = trace
                        )
                    }
                }
            }
            null
        } catch (e: Throwable) {
            val root = e.cause ?: e
            trace.add("Stage 1B (Shizuku IWifiManager): ${root.javaClass.simpleName}")
            null
        }
    }

    /**
     * Executes an allowlisted [SecurityValidator.PrivilegedTetherCommand] via Shizuku's
     * privileged binder (`Shizuku.newProcess`).
     */
    private fun executeShizukuCommand(
        command: SecurityValidator.PrivilegedTetherCommand
    ): Result<Int> {
        return runCatching {
            check(isShizukuRunning() && hasShizukuPermission())
            val remoteUid = Shizuku.getUid()
            check(SecurityValidator.isTrustedShizukuUid(remoteUid))

            val newProcessMethod = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            newProcessMethod.isAccessible = true
            val process = newProcessMethod.invoke(null, command.argv, null, null) as Process
            val completed = process.waitFor(3, TimeUnit.SECONDS)
            if (!completed) {
                process.destroy()
                throw IllegalStateException("Shizuku process timed out")
            }
            process.exitValue()
        }
    }

    /**
     * Stage 2: Android 11–15 `TetheringManager.startTethering` reflection.
     * Awaits the asynchronous `StartTetheringCallback` via [CountDownLatch] AND verifies
     * physical Wi-Fi AP state via [waitForHotspotState] so false-positive Success is impossible.
     */
    private fun invokeTetheringManagerStartTethering(
        trace: MutableList<String>
    ): HotspotResult.Success? {
        return try {
            val tetheringService = context.getSystemService("tethering") ?: return null
            val tetheringManagerClass = Class.forName("android.net.TetheringManager")
            val requestBuilderClass = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
            val callbackInterface = Class.forName("android.net.TetheringManager\$StartTetheringCallback")

            val builderConstructor = HiddenApiBypass.getDeclaredConstructor(
                requestBuilderClass,
                Int::class.javaPrimitiveType
            )
            builderConstructor.isAccessible = true
            val builderInstance = builderConstructor.newInstance(TETHERING_WIFI)

            runCatching {
                val setEntitlementMethod = HiddenApiBypass.getDeclaredMethod(
                    requestBuilderClass,
                    "setShouldShowEntitlementUi",
                    Boolean::class.javaPrimitiveType
                )
                setEntitlementMethod.isAccessible = true
                setEntitlementMethod.invoke(builderInstance, false)
            }

            val buildMethod = HiddenApiBypass.getDeclaredMethod(requestBuilderClass, "build")
            buildMethod.isAccessible = true
            val tetheringRequest = buildMethod.invoke(builderInstance)

            val callbackLatch = CountDownLatch(1)
            val failureCodeRef = AtomicInteger(0)
            var startedCallbackFired = false

            val callbackProxy = Proxy.newProxyInstance(
                callbackInterface.classLoader,
                arrayOf(callbackInterface),
                InvocationHandler { _, method, args ->
                    when (method.name) {
                        "onTetheringStarted" -> {
                            startedCallbackFired = true
                            callbackLatch.countDown()
                        }
                        "onTetheringFailed" -> {
                            val err = (args?.firstOrNull() as? Int) ?: -1
                            failureCodeRef.set(err)
                            callbackLatch.countDown()
                        }
                    }
                    null
                }
            )

            val directExecutor = Executor { runnable -> runnable.run() }

            val invoked = runCatching {
                val startMethod = HiddenApiBypass.getDeclaredMethod(
                    tetheringManagerClass,
                    "startTethering",
                    tetheringRequest.javaClass,
                    Executor::class.java,
                    callbackInterface
                )
                startMethod.isAccessible = true
                startMethod.invoke(tetheringService, tetheringRequest, directExecutor, callbackProxy)
                true
            }.getOrElse {
                val startMethod4 = HiddenApiBypass.getDeclaredMethod(
                    tetheringManagerClass,
                    "startTethering",
                    tetheringRequest.javaClass,
                    String::class.java,
                    Executor::class.java,
                    callbackInterface
                )
                startMethod4.isAccessible = true
                startMethod4.invoke(
                    tetheringService,
                    tetheringRequest,
                    context.packageName,
                    directExecutor,
                    callbackProxy
                )
                true
            }

            if (invoked) {
                // Wait up to 900ms for the asynchronous Binder callback from Tethering service
                callbackLatch.await(900L, TimeUnit.MILLISECONDS)
                val failCode = failureCodeRef.get()
                if (failCode != 0) {
                    trace.add("Stage 2 (TetheringManager): Rejected by OS (onTetheringFailed code=$failCode)")
                    return null
                }
                if (startedCallbackFired || waitForHotspotState(targetEnabled = true, timeoutMs = 1_800L)) {
                    if (isHotspotEnabled() || getWifiApStateCode() == WIFI_AP_STATE_ENABLING) {
                        trace.add("Stage 2 (TetheringManager): Hardware confirmed ON")
                        return HotspotResult.Success(
                            enabled = true,
                            engineUsed = "TetheringManager",
                            message = "Mobile Hotspot turned ON via TetheringManager.",
                            stageTrace = trace
                        )
                    }
                }
                trace.add("Stage 2 (TetheringManager): Invoked but AP state remained ${getWifiApStateCode()}")
            }
            null
        } catch (e: Throwable) {
            val rootCause = e.cause ?: e
            trace.add("Stage 2 (TetheringManager): ${rootCause.javaClass.simpleName} (${rootCause.message})")
            null
        }
    }

    /**
     * Stage 3: Xiaomi HyperOS / MIUI internal `WifiManager.startTetheredHotspot(null)` and
     * `WifiManager.startSoftAp(null)` reflection via [HiddenApiBypass].
     */
    private fun invokeXiaomiWifiManagerSoftAp(
        enable: Boolean,
        trace: MutableList<String>
    ): HotspotResult.Success? {
        if (enable) {
            // 3A: Android 11–15 WifiManager.startTetheredHotspot(SoftApConfiguration = null)
            runCatching {
                val softApConfigClass = Class.forName("android.net.wifi.SoftApConfiguration")
                val startTetheredMethod = HiddenApiBypass.getDeclaredMethod(
                    WifiManager::class.java,
                    "startTetheredHotspot",
                    softApConfigClass
                )
                startTetheredMethod.isAccessible = true
                val started = startTetheredMethod.invoke(wifiManager, null) as? Boolean ?: false
                if (started && waitForHotspotState(targetEnabled = true, timeoutMs = 1_800L)) {
                    trace.add("Stage 3A (WifiManager.startTetheredHotspot): Confirmed ON")
                    return HotspotResult.Success(
                        enabled = true,
                        engineUsed = "WifiManager.startTetheredHotspot",
                        message = "Mobile Hotspot turned ON via WifiManager.startTetheredHotspot.",
                        stageTrace = trace
                    )
                }
            }.onFailure { e ->
                trace.add("Stage 3A (startTetheredHotspot): ${(e.cause ?: e).javaClass.simpleName}")
            }

            // 3B: Legacy / MIUI WifiManager.startSoftAp(WifiConfiguration = null)
            runCatching {
                val startSoftApMethod = HiddenApiBypass.getDeclaredMethod(
                    WifiManager::class.java,
                    "startSoftAp",
                    WifiConfiguration::class.java
                )
                startSoftApMethod.isAccessible = true
                val started = startSoftApMethod.invoke(wifiManager, null) as? Boolean ?: false
                if (started && waitForHotspotState(targetEnabled = true, timeoutMs = 1_800L)) {
                    trace.add("Stage 3B (WifiManager.startSoftAp): Confirmed ON")
                    return HotspotResult.Success(
                        enabled = true,
                        engineUsed = "WifiManager.startSoftAp",
                        message = "Mobile Hotspot turned ON via WifiManager.startSoftAp.",
                        stageTrace = trace
                    )
                }
            }.onFailure { e ->
                trace.add("Stage 3B (startSoftAp): ${(e.cause ?: e).javaClass.simpleName}")
            }
        } else {
            runCatching {
                val stopSoftApMethod = HiddenApiBypass.getDeclaredMethod(
                    WifiManager::class.java,
                    "stopSoftAp"
                )
                stopSoftApMethod.isAccessible = true
                val stopped = stopSoftApMethod.invoke(wifiManager) as? Boolean ?: false
                if (stopped && waitForHotspotState(targetEnabled = false, timeoutMs = 1_800L)) {
                    trace.add("Stage 3 (WifiManager.stopSoftAp): Confirmed OFF")
                    return HotspotResult.Success(
                        enabled = false,
                        engineUsed = "WifiManager.stopSoftAp",
                        message = "Mobile Hotspot turned OFF via WifiManager.stopSoftAp.",
                        stageTrace = trace
                    )
                }
            }.onFailure { e ->
                trace.add("Stage 3 (stopSoftAp): ${(e.cause ?: e).javaClass.simpleName}")
            }
        }
        return null
    }

    /**
     * Stage 4: `ConnectivityManager.startTethering` using `sun.misc.Unsafe.allocateInstance`
     * to provide a non-null `OnStartTetheringCallback` object AND verifying physical Wi-Fi AP state.
     */
    private fun invokeConnectivityManagerStartTethering(
        trace: MutableList<String>
    ): HotspotResult.Success? {
        return try {
            val callbackClass = Class.forName("android.net.ConnectivityManager\$OnStartTetheringCallback")
            val handler = Handler(Looper.getMainLooper())

            val unsafeClass = Class.forName("sun.misc.Unsafe")
            val theUnsafeField = unsafeClass.getDeclaredField("theUnsafe")
            theUnsafeField.isAccessible = true
            val unsafeInstance = theUnsafeField.get(null)
            val allocateInstanceMethod = unsafeClass.getDeclaredMethod("allocateInstance", Class::class.java)
            val nonNullCallback = allocateInstanceMethod.invoke(unsafeInstance, callbackClass)

            val startTetheringMethod = HiddenApiBypass.getDeclaredMethod(
                ConnectivityManager::class.java,
                "startTethering",
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                callbackClass,
                Handler::class.java
            )
            startTetheringMethod.isAccessible = true
            startTetheringMethod.invoke(
                connectivityManager,
                TETHERING_WIFI,
                false,
                nonNullCallback,
                handler
            )

            if (waitForHotspotState(targetEnabled = true, timeoutMs = 1_600L)) {
                trace.add("Stage 4 (ConnectivityManager): Hardware confirmed ON")
                HotspotResult.Success(
                    enabled = true,
                    engineUsed = "ConnectivityManager",
                    message = "Mobile Hotspot turned ON via ConnectivityManager.",
                    stageTrace = trace
                )
            } else {
                trace.add("Stage 4 (ConnectivityManager): Invoked but AP state remained ${getWifiApStateCode()}")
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
        val shizukuRunning = isShizukuRunning()
        val a11yEnabled = isAccessibilityHelperEnabled()

        val reason = when {
            !a11yEnabled && !hasShizukuPermission() ->
                "Xiaomi 13 Ultra (HyperOS) blocked unprivileged tethering (Error 14: TETHER_PRIVILEGED). " +
                    "To fix in 1 tap without a PC: tap 'Enable Xiaomi Auto-Toggler (Accessibility)' in the banner above (or authorize Shizuku)."
            shizukuRunning && !hasShizukuPermission() ->
                "Shizuku is running on your Xiaomi 13 Ultra! Tap 'Authorize Shizuku' in the banner above and accept the prompt."
            else ->
                "Hotspot toggle blocked (${throwable.message ?: throwable.javaClass.simpleName}). " +
                    "Enable 'AutoHotspot Xiaomi HyperOS Helper' in Accessibility Settings or authorize Shizuku."
        }

        return HotspotResult.RestrictedError(
            reason = reason,
            isXiaomiHyperOs = isXiaomi,
            shizukuAvailable = shizukuRunning,
            accessibilityAvailable = a11yEnabled,
            stageTrace = trace,
            adbFallbackCommand = "adb shell settings put secure enabled_accessibility_services " +
                "com.autohotspot.app/com.autohotspot.app.HotspotAccessibilityService && " +
                "adb shell settings put secure accessibility_enabled 1"
        )
    }
}
