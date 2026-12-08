package com.autohotspot.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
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
 * Hardware-Verified Android Wi-Fi Hotspot (Tethering) Controller engineered for:
 *  - **Xiaomi 13 Ultra** (Xiaomi HyperOS 1.0 & 2.0 / MIUI 14, Android 14–15)
 *  - Samsung One UI 6/7, Google Pixel AOSP, and OnePlus OxygenOS (API 29–35)
 *
 * Play Protect Clean Architecture:
 *  - Uses zero `BIND_ACCESSIBILITY_SERVICE` permissions so Google Play Protect does not flag
 *    sideloaded APK builds as Accessibility overlay/clicker risks.
 *  - Stage 1 (Primary): Built-In Wireless Debugging UID 2000 [PrivilegedHotspotDaemon] via
 *    authenticated abstract Linux Unix domain socket (works with zero external apps).
 *  - Stage 2 (Optional Fallback): External Shizuku `ITetheringConnector` / `IWifiManager` / `cmd wifi`
 *  - Stage 3 (Direct Fallback): `TetheringManager`, `WifiManager`, and legacy `ConnectivityManager`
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
            val shizukuAvailable: Boolean,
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

    fun getWifiApStateCode(): Int {
        return runCatching {
            val method = HiddenApiBypass.getDeclaredMethod(WifiManager::class.java, "getWifiApState")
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
            val isWifiApEnabledMethod = HiddenApiBypass.getDeclaredMethod(
                WifiManager::class.java,
                "isWifiApEnabled"
            )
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

    fun isBuiltInDaemonActive(): Boolean = BuiltInAdbManager.isDaemonAliveBlocking(context)

    fun isShizukuInstalled(): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    "moe.shizuku.privileged.api",
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0)
            }
            true
        }.getOrDefault(false)
    }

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

        if (!forceUserTest && !SecurityValidator.isCooldownElapsed(lastToggleElapsedRealtimeMs)) {
            trace.add("CooldownGuard: 2.5s rate-limit active")
            return HotspotResult.RestrictedError(
                reason = "Toggle cooldown active (2.5s anti-flap guard).",
                isXiaomiHyperOs = SecurityValidator.isXiaomiHyperOsDevice(),
                shizukuAvailable = isShizukuRunning(),
                stageTrace = trace,
                adbFallbackCommand = ""
            )
        }

        // =========================================================================================
        // STAGE 1 (PRIMARY): Built-In Wireless Debugging UID 2000 Engine (No external apps needed)
        // =========================================================================================
        val builtInActive = isBuiltInDaemonActive()
        if (builtInActive) {
            val daemonRes = BuiltInAdbManager.sendHotspotCommandBlocking(context, enable = true)
            if (daemonRes.success && waitForHotspotState(targetEnabled = true, timeoutMs = 2_600L)) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                trace.add("Stage 1 (Built-In UID 2000 Engine): Confirmed ON (${daemonRes.response})")
                return HotspotResult.Success(
                    enabled = true,
                    engineUsed = "Built-In UID 2000 Engine",
                    message = "Mobile Hotspot turned ON via Built-In UID 2000 Engine.",
                    stageTrace = trace
                )
            } else {
                trace.add("Stage 1 (Built-In UID 2000 Engine): ${daemonRes.response}")
            }
        } else {
            trace.add("Stage 1 (Built-In UID 2000 Engine): Not active (pair or start via Wireless Debugging)")
        }

        // =========================================================================================
        // STAGE 2 (OPTIONAL FALLBACK): External Shizuku Binder IPC (UID 2000 TETHER_PRIVILEGED)
        // =========================================================================================
        if (hasShizukuPermission()) {
            if (!hasWriteSettingsPermission()) {
                executeShizukuCommand(SecurityValidator.PrivilegedTetherCommand.ALLOW_WRITE_SETTINGS)
            }

            // Stage 2A: ITetheringConnector via ShizukuBinderWrapper
            val stage2A = invokeShizukuTetheringConnector(enable = true, trace = trace)
            if (stage2A != null) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                return stage2A
            }

            // Stage 2B: IWifiManager via ShizukuBinderWrapper
            val stage2B = invokeShizukuWifiManager(enable = true, trace = trace)
            if (stage2B != null) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                return stage2B
            }

            // Stage 2C: Shizuku cmd wifi start-softap using user's saved SoftApConfiguration
            val stage2C = invokeShizukuCmdWifiSoftAp(trace = trace)
            if (stage2C != null) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                return stage2C
            }
        } else if (isShizukuRunning()) {
            trace.add("Stage 2 (Optional Shizuku): Running — tap 'Authorize Shizuku' if you prefer Shizuku")
        } else {
            trace.add("Stage 2 (Optional Shizuku): Not running (optional fallback)")
        }

        // =========================================================================================
        // STAGE 3: Direct HiddenApiBypass Reflection (Requires WRITE_SETTINGS)
        // =========================================================================================
        if (hasWriteSettingsPermission()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val stage3A = invokeTetheringManagerStartTethering(trace)
                if (stage3A != null) {
                    lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                    return stage3A
                }
            }

            val stage3B = invokeXiaomiWifiManagerSoftAp(enable = true, trace = trace)
            if (stage3B != null) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                return stage3B
            }

            val stage3C = invokeConnectivityManagerStartTethering(trace)
            if (stage3C != null) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                return stage3C
            }
        } else {
            trace.add("Stage 3 (Direct API): Skipped because WRITE_SETTINGS is not granted")
        }

        if (!hasWriteSettingsPermission() && !builtInActive && !hasShizukuPermission()) {
            return HotspotResult.PermissionRequired(
                missingPermission = "Built-In Hotspot Engine",
                instructions = "Tap 'Pair via Wireless Debugging' in the Built-In Hotspot Engine card above to enable native UID 2000 hotspot control on this device.",
                stageTrace = trace
            )
        }

        return buildRestrictedError(
            throwable = SecurityException("TETHER_ERROR_NO_CHANGE_TETHERING_PERMISSION (14)"),
            trace = trace
        )
    }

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

        // Stage 1 (Primary): Built-In Wireless Debugging UID 2000 Engine
        if (isBuiltInDaemonActive()) {
            val daemonRes = BuiltInAdbManager.sendHotspotCommandBlocking(context, enable = false)
            if (daemonRes.success && waitForHotspotState(targetEnabled = false, timeoutMs = 2_400L)) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                trace.add("Stage 1 (Built-In UID 2000 Engine): Confirmed OFF (${daemonRes.response})")
                return HotspotResult.Success(
                    enabled = false,
                    engineUsed = "Built-In UID 2000 Engine",
                    message = "Mobile Hotspot turned OFF via Built-In UID 2000 Engine.",
                    stageTrace = trace
                )
            } else {
                trace.add("Stage 1 (Built-In UID 2000 Engine.stop): ${daemonRes.response}")
            }
        }

        // Stage 2 (Optional Fallback): External Shizuku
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

            val stage3 = invokeXiaomiWifiManagerSoftAp(enable = false, trace = trace)
            if (stage3 != null) {
                lastToggleElapsedRealtimeMs = SystemClock.elapsedRealtime()
                return stage3
            }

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

        return buildRestrictedError(
            throwable = SecurityException("TETHER_ERROR_NO_CHANGE_TETHERING_PERMISSION (14)"),
            trace = trace
        )
    }

    /**
     * Stage 1A: Invokes `android.net.ITetheringConnector` directly over [ShizukuBinderWrapper]
     * using `callerPkg = "com.android.shell"` (UID 2000) or `"android"` (UID 0).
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

                runCatching {
                    val setExempt = HiddenApiBypass.getDeclaredMethod(
                        requestBuilderClass,
                        "setExemptFromEntitlementCheck",
                        Boolean::class.javaPrimitiveType
                    )
                    setExempt.isAccessible = true
                    setExempt.invoke(builderInstance, true)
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
                p.isInstance(requestParcel) -> requestParcel
                p.isInstance(tetheringRequest) -> tetheringRequest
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
     * Stage 1C: Reads the user's saved `SoftApConfiguration` (SSID & passphrase) from `IWifiManager`
     * over [ShizukuBinderWrapper] and runs `cmd wifi start-softap <ssid> wpa2 <passphrase>`.
     */
    private fun invokeShizukuCmdWifiSoftAp(
        trace: MutableList<String>
    ): HotspotResult.Success? {
        return try {
            val shizukuUid = Shizuku.getUid()
            check(SecurityValidator.isTrustedShizukuUid(shizukuUid))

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

            val getConfigMethod = methods.firstOrNull {
                it.name == "getSoftApConfiguration" && it.parameterTypes.isEmpty()
            }
            val softApConfig = getConfigMethod?.invoke(iWifiManager)
            if (softApConfig == null) {
                trace.add("Stage 1C (Shizuku cmd wifi): SoftApConfiguration unavailable")
                return null
            }

            val configMethods: List<Method> = HiddenApiBypass.getDeclaredMethods(softApConfig.javaClass)
                .filterIsInstance<Method>()
            val rawSsid = configMethods.firstOrNull { it.name == "getSsid" }
                ?.invoke(softApConfig)?.toString()
            val rawPass = configMethods.firstOrNull { it.name == "getPassphrase" }
                ?.invoke(softApConfig)?.toString()

            val ssid = SecurityValidator.sanitizeDeviceName(rawSsid).ifBlank { "Xiaomi_13_Ultra" }
            val passphrase = rawPass?.trim().orEmpty()

            val argv = if (passphrase.length >= 8) {
                arrayOf("cmd", "wifi", "start-softap", ssid, "wpa2", passphrase)
            } else {
                arrayOf("cmd", "wifi", "start-softap", ssid, "open")
            }

            val newProcessMethod = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            newProcessMethod.isAccessible = true
            val process = newProcessMethod.invoke(null, argv, null, null) as Process
            process.waitFor(3, TimeUnit.SECONDS)

            if (waitForHotspotState(targetEnabled = true, timeoutMs = 2_400L)) {
                trace.add("Stage 1C (Shizuku cmd wifi start-softap): Confirmed ON")
                HotspotResult.Success(
                    enabled = true,
                    engineUsed = "Shizuku cmd wifi start-softap",
                    message = "Mobile Hotspot turned ON via Shizuku SoftAP.",
                    stageTrace = trace
                )
            } else {
                trace.add("Stage 1C (Shizuku cmd wifi start-softap): AP state=${getWifiApStateCode()}")
                null
            }
        } catch (e: Throwable) {
            val root = e.cause ?: e
            trace.add("Stage 1C (Shizuku cmd wifi): ${root.javaClass.simpleName}")
            null
        }
    }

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
     * physical Wi-Fi AP state via [waitForHotspotState].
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
     * Stage 4: Legacy Android 10 (API 29) `ConnectivityManager.startTethering` fallback.
     * On Android 11+ (API 30+), `ConnectivityManager` delegates to `TetheringManager` (Stage 2)
     * and ART prohibits instantiating the abstract `OnStartTetheringCallback` class.
     */
    private fun invokeConnectivityManagerStartTethering(
        trace: MutableList<String>
    ): HotspotResult.Success? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            trace.add("Stage 4 (ConnectivityManager): Delegated to Stage 2 on Android ${Build.VERSION.RELEASE}")
            return null
        }

        return try {
            val callbackClass = Class.forName("android.net.ConnectivityManager\$OnStartTetheringCallback")
            val handler = Handler(Looper.getMainLooper())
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
                null,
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
        val builtInActive = isBuiltInDaemonActive()
        val deviceLabel = if (isXiaomi) {
            "${Build.MODEL} (Xiaomi HyperOS/MIUI)"
        } else {
            "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})"
        }

        val reason = when {
            builtInActive ->
                if (isXiaomi) {
                    "Built-In Engine responded but HyperOS kept hotspot unchanged (${throwable.message ?: throwable.javaClass.simpleName}). " +
                        "Verify 'USB debugging (Security settings)' is enabled in Developer Options."
                } else {
                    "Built-In Engine responded but hotspot state remained unchanged (${throwable.message ?: throwable.javaClass.simpleName})."
                }
            shizukuRunning && !hasShizukuPermission() ->
                "Start the Built-In Hotspot Engine above (no external app needed), or tap 'Authorize Shizuku' to use your running Shizuku service."
            else ->
                "$deviceLabel blocked unprivileged tethering (Error 14: TETHER_PRIVILEGED). " +
                    "Tap 'Pair via Wireless Debugging' (or 'Start Engine Now') in the Built-In Hotspot Engine card above."
        }

        return HotspotResult.RestrictedError(
            reason = reason,
            isXiaomiHyperOs = isXiaomi,
            shizukuAvailable = shizukuRunning,
            stageTrace = trace,
            adbFallbackCommand = "adb shell appops set com.autohotspot.app WRITE_SETTINGS allow"
        )
    }
}
