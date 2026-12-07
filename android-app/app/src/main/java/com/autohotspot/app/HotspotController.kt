package com.autohotspot.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.Executor

/**
 * Encapsulates programmatic Android Wi-Fi Hotspot (Tethering) control and state inspection
 * across Android 10 through Android 15 (API 29–35).
 *
 * Uses HiddenApiBypass + reflection against:
 *  1. `ConnectivityManager.startTethering(int, boolean, OnStartTetheringCallback, Handler)`
 *  2. `TetheringManager.startTethering(TetheringRequest, Executor, StartTetheringCallback)` (Android 11+ fallback)
 *
 * Provides structured [HotspotResult] responses with clear remediation instructions if the
 * OEM or Android OS enforces `WRITE_SETTINGS` or `TETHER_PRIVILEGED` restrictions.
 */
class HotspotController(private val context: Context) {

    companion object {
        private const val TAG = "HotspotController"
        private const val TETHERING_WIFI = 0
        private const val WIFI_AP_STATE_ENABLED = 13
        private const val WIFI_AP_STATE_ENABLING = 12
    }

    sealed class HotspotResult {
        data class Success(val enabled: Boolean, val message: String) : HotspotResult()
        data class PermissionRequired(
            val missingPermission: String,
            val instructions: String
        ) : HotspotResult()
        data class RestrictedError(
            val reason: String,
            val adbFallbackCommand: String
        ) : HotspotResult()
    }

    private val wifiManager: WifiManager by lazy {
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    }

    private val connectivityManager: ConnectivityManager by lazy {
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }

    init {
        // Unseal hidden platform APIs on Android 10+ (API 29-35) so reflection on
        // ConnectivityManager#startTethering and TetheringManager succeeds without NoSuchMethodException.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                HiddenApiBypass.addHiddenApiExemptions("Landroid/net/ConnectivityManager;")
                HiddenApiBypass.addHiddenApiExemptions("Landroid/net/TetheringManager;")
                HiddenApiBypass.addHiddenApiExemptions("Landroid/net/wifi/WifiManager;")
            }.onFailure { e ->
                Log.w(TAG, "HiddenApiBypass initialization warning: ${e.message}")
            }
        }
    }

    /**
     * Checks whether the device's Mobile Hotspot (Wi-Fi AP) is currently active.
     */
    fun isHotspotEnabled(): Boolean {
        return try {
            val isWifiApEnabledMethod: Method = wifiManager.javaClass.getDeclaredMethod("isWifiApEnabled")
            isWifiApEnabledMethod.isAccessible = true
            isWifiApEnabledMethod.invoke(wifiManager) as? Boolean ?: false
        } catch (_: Throwable) {
            try {
                val getWifiApStateMethod: Method = wifiManager.javaClass.getDeclaredMethod("getWifiApState")
                getWifiApStateMethod.isAccessible = true
                val state = getWifiApStateMethod.invoke(wifiManager) as? Int ?: 0
                // Some OEMs return 3 instead of 13; normalize by modulo 10
                state == WIFI_AP_STATE_ENABLED || state == WIFI_AP_STATE_ENABLING || (state % 10 == 3)
            } catch (e: Throwable) {
                Log.e(TAG, "Unable to query Wi-Fi AP state via reflection", e)
                false
            }
        }
    }

    /**
     * Verifies whether `Settings.System.canWrite(context)` is granted.
     */
    fun hasWriteSettingsPermission(): Boolean = Settings.System.canWrite(context)

    /**
     * Enables the Mobile Hotspot programmatically.
     */
    fun enableHotspot(): HotspotResult {
        if (!hasWriteSettingsPermission()) {
            return HotspotResult.PermissionRequired(
                missingPermission = "android.permission.WRITE_SETTINGS",
                instructions = "Grant 'Modify system settings' permission so AutoHotspot can toggle Wi-Fi tethering."
            )
        }

        if (isHotspotEnabled()) {
            return HotspotResult.Success(enabled = true, message = "Mobile Hotspot is already ON.")
        }

        // Strategy 1: ConnectivityManager.startTethering via Dynamic Proxy / Reflection
        val cmResult = invokeConnectivityManagerStartTethering()
        if (cmResult is HotspotResult.Success) {
            return cmResult
        }

        // Strategy 2: Android 11+ (API 30-35) TetheringManager service reflection fallback
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val tmResult = invokeTetheringManagerStartTethering()
            if (tmResult is HotspotResult.Success) {
                return tmResult
            }
        }

        return cmResult
    }

    /**
     * Disables the Mobile Hotspot programmatically.
     */
    fun disableHotspot(): HotspotResult {
        if (!hasWriteSettingsPermission()) {
            return HotspotResult.PermissionRequired(
                missingPermission = "android.permission.WRITE_SETTINGS",
                instructions = "Grant 'Modify system settings' permission so AutoHotspot can stop Wi-Fi tethering."
            )
        }

        if (!isHotspotEnabled()) {
            return HotspotResult.Success(enabled = false, message = "Mobile Hotspot is already OFF.")
        }

        return try {
            val stopTetheringMethod = connectivityManager.javaClass.getDeclaredMethod(
                "stopTethering",
                Int::class.javaPrimitiveType
            )
            stopTetheringMethod.isAccessible = true
            stopTetheringMethod.invoke(connectivityManager, TETHERING_WIFI)
            HotspotResult.Success(enabled = false, message = "Mobile Hotspot turned OFF.")
        } catch (e: Throwable) {
            val rootCause = e.cause ?: e
            Log.e(TAG, "Failed to stop tethering via ConnectivityManager", rootCause)
            buildRestrictedError(rootCause)
        }
    }

    private fun invokeConnectivityManagerStartTethering(): HotspotResult {
        return try {
            val callbackClass = Class.forName("android.net.ConnectivityManager\$OnStartTetheringCallback")
            val handler = Handler(Looper.getMainLooper())

            // OnStartTetheringCallback is an abstract class in AOSP; try ConnectivityManager overload
            // or TetheringManager proxy depending on OEM build.
            val startTetheringMethod = connectivityManager.javaClass.getDeclaredMethod(
                "startTethering",
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                callbackClass,
                Handler::class.java
            )
            startTetheringMethod.isAccessible = true

            // Pass null callback or construct via Unsafe/HiddenApiBypass if OEM allows null callback
            startTetheringMethod.invoke(
                connectivityManager,
                TETHERING_WIFI,
                false, // showProvisioningUi = false
                null,
                handler
            )

            HotspotResult.Success(enabled = true, message = "Mobile Hotspot turned ON via ConnectivityManager.")
        } catch (e: Throwable) {
            val rootCause = e.cause ?: e
            Log.w(TAG, "ConnectivityManager.startTethering reflection failed: ${rootCause.message}")
            buildRestrictedError(rootCause)
        }
    }

    private fun invokeTetheringManagerStartTethering(): HotspotResult {
        return try {
            val tetheringService = context.getSystemService("tethering")
                ?: return buildRestrictedError(IllegalStateException("Tethering system service unavailable"))

            val tetheringManagerClass = Class.forName("android.net.TetheringManager")
            val requestBuilderClass = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
            val callbackInterface = Class.forName("android.net.TetheringManager\$StartTetheringCallback")

            // new TetheringRequest.Builder(TETHERING_WIFI).setShouldShowEntitlementUi(false).build()
            val builderConstructor = requestBuilderClass.getDeclaredConstructor(Int::class.javaPrimitiveType)
            builderConstructor.isAccessible = true
            val builderInstance = builderConstructor.newInstance(TETHERING_WIFI)

            runCatching {
                val setEntitlementMethod = requestBuilderClass.getDeclaredMethod(
                    "setShouldShowEntitlementUi",
                    Boolean::class.javaPrimitiveType
                )
                setEntitlementMethod.isAccessible = true
                setEntitlementMethod.invoke(builderInstance, false)
            }

            val buildMethod = requestBuilderClass.getDeclaredMethod("build")
            buildMethod.isAccessible = true
            val tetheringRequest = buildMethod.invoke(builderInstance)

            // Create Dynamic Proxy for StartTetheringCallback interface
            val callbackProxy = Proxy.newProxyInstance(
                callbackInterface.classLoader,
                arrayOf(callbackInterface),
                InvocationHandler { _, method, args ->
                    when (method.name) {
                        "onTetheringStarted" -> Log.i(TAG, "TetheringManager: Hotspot started successfully")
                        "onTetheringFailed" -> Log.w(TAG, "TetheringManager: Hotspot failed with code ${args?.firstOrNull()}")
                    }
                    null
                }
            )

            val directExecutor = Executor { runnable -> runnable.run() }
            val startMethod = tetheringManagerClass.getDeclaredMethod(
                "startTethering",
                tetheringRequest.javaClass,
                Executor::class.java,
                callbackInterface
            )
            startMethod.isAccessible = true
            startMethod.invoke(tetheringService, tetheringRequest, directExecutor, callbackProxy)

            HotspotResult.Success(enabled = true, message = "Mobile Hotspot turned ON via TetheringManager.")
        } catch (e: Throwable) {
            val rootCause = e.cause ?: e
            Log.e(TAG, "TetheringManager.startTethering reflection failed", rootCause)
            buildRestrictedError(rootCause)
        }
    }

    private fun buildRestrictedError(throwable: Throwable): HotspotResult.RestrictedError {
        val isSecurityException = throwable is SecurityException ||
            throwable.message?.contains("TETHER_PRIVILEGED", ignoreCase = true) == true ||
            throwable.message?.contains("WRITE_SETTINGS", ignoreCase = true) == true

        val reason = if (isSecurityException) {
            "Android OEM restricted unprivileged tethering (${throwable.javaClass.simpleName}: ${throwable.message}). " +
                "Ensure WRITE_SETTINGS is granted, or elevate via ADB / Shizuku."
        } else {
            "Reflection call rejected by OS (${throwable.javaClass.simpleName}: ${throwable.message})."
        }

        return HotspotResult.RestrictedError(
            reason = reason,
            adbFallbackCommand = "adb shell appops set com.autohotspot.app WRITE_SETTINGS allow && " +
                "adb shell cmd connectivity start-tethering wifi"
        )
    }
}
