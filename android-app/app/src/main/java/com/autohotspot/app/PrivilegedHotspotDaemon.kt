package com.autohotspot.app

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.system.Os
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Built-In UID 2000 (`shell`) Privileged Hotspot Daemon launched directly from AutoHotspot's APK
 * via `/system/bin/app_process` over local Wireless Debugging (ADB-over-TLS).
 *
 * Why this stays alive while driving your Tesla on 4G/5G:
 *  - Once launched via Wireless Debugging, this lightweight `app_process` remains resident in
 *    memory running as UID 2000 (`com.android.shell`), which holds `TETHER_PRIVILEGED` on
 *    Xiaomi 13 Ultra (HyperOS 1.0/2.0, Android 14–15) — even after Wi-Fi and Wireless Debugging
 *    are turned OFF, until the next device reboot.
 *
 * Security Safeguards (OWASP A01 / A03 / A07):
 *  - Zero open TCP/UDP ports: listens exclusively on an abstract Linux Unix domain socket.
 *  - Kernel-enforced `SO_PEERCRED` verification: rejects any client whose Linux UID does not
 *    strictly match AutoHotspot's own application UID (`allowedAppUid`).
 *  - Constant-time verification (`MessageDigest.isEqual`) of a 256-bit per-session random bearer
 *    token passed via private environment variable (`AUTOHOTSPOT_TOKEN`, never visible in `ps`).
 *  - Strict 4-command allowlist (`PING`, `START_WIFI_HOTSPOT`, `STOP_WIFI_HOTSPOT`, `SHUTDOWN`)
 *    with zero arbitrary shell execution.
 */
object PrivilegedHotspotDaemon {

    private const val TETHERING_WIFI = 0
    private const val WIFI_AP_STATE_ENABLED = 13
    private const val WIFI_AP_STATE_ENABLING = 12
    private const val WIFI_AP_STATE_DISABLED = 11

    @Volatile
    private var running = AtomicBoolean(true)

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size < 2) return

        val allowedAppUid = args[0].toIntOrNull() ?: return
        val socketName = args[1].trim()
        val expectedToken = System.getenv("AUTOHOTSPOT_TOKEN")?.trim().orEmpty()

        // Verify process is genuinely running as privileged shell (2000) or root (0)
        val myUid = runCatching { Os.getuid() }.getOrDefault(-1)
        if (!SecurityValidator.isTrustedShizukuUid(myUid)) return
        if (allowedAppUid < 10_000 || expectedToken.length < 32) return
        if (!SecurityValidator.isValidSocketName(socketName)) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { HiddenApiBypass.addHiddenApiExemptions("L") }
        }

        // Prepare Main Looper so Android Binder callbacks operate cleanly inside app_process
        if (Looper.myLooper() == null) {
            @Suppress("DEPRECATION")
            Looper.prepareMainLooper()
        }

        val callerPkg = SecurityValidator.getPrivilegedCallerPackage(myUid)
        val serverThread = Thread({
            serveLocalUnixSocket(
                socketName = socketName,
                allowedAppUid = allowedAppUid,
                expectedTokenBytes = expectedToken.toByteArray(StandardCharsets.UTF_8),
                myUid = myUid,
                callerPkg = callerPkg
            )
        }, "AutoHotspot-IPC-Server")
        serverThread.isDaemon = false
        serverThread.start()

        Looper.loop()
    }

    private fun serveLocalUnixSocket(
        socketName: String,
        allowedAppUid: Int,
        expectedTokenBytes: ByteArray,
        myUid: Int,
        callerPkg: String
    ) {
        var serverSocket: LocalServerSocket? = null
        try {
            serverSocket = LocalServerSocket(socketName)
            while (running.get()) {
                val client = try {
                    serverSocket.accept()
                } catch (_: Throwable) {
                    if (!running.get()) break
                    continue
                }
                handleClientConnection(
                    client = client,
                    allowedAppUid = allowedAppUid,
                    expectedTokenBytes = expectedTokenBytes,
                    myUid = myUid,
                    callerPkg = callerPkg
                )
            }
        } catch (_: Throwable) {
            // Socket bind failed or closed
        } finally {
            runCatching { serverSocket?.close() }
            runCatching { Looper.getMainLooper()?.quit() }
        }
    }

    private fun handleClientConnection(
        client: LocalSocket,
        allowedAppUid: Int,
        expectedTokenBytes: ByteArray,
        myUid: Int,
        callerPkg: String
    ) {
        try {
            client.soTimeout = 4_000

            // 1. Kernel SO_PEERCRED UID verification — blocks every other app on the phone
            val peerUid = client.peerCredentials.uid
            if (peerUid != allowedAppUid) {
                return
            }

            val reader = BufferedReader(InputStreamReader(client.inputStream, StandardCharsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(client.outputStream, StandardCharsets.UTF_8))

            val line = reader.readLine()?.trim() ?: return
            val separatorIdx = line.indexOf(' ')
            if (separatorIdx <= 0) {
                writer.write("ERR:MALFORMED_REQUEST\n")
                writer.flush()
                return
            }

            val providedToken = line.substring(0, separatorIdx)
            val command = line.substring(separatorIdx + 1).trim()

            // 2. Constant-time session token verification
            val providedBytes = providedToken.toByteArray(StandardCharsets.UTF_8)
            if (!MessageDigest.isEqual(providedBytes, expectedTokenBytes)) {
                writer.write("ERR:UNAUTHORIZED\n")
                writer.flush()
                return
            }

            // 3. Strict 4-command allowlist (zero arbitrary command execution)
            val response = when (command) {
                "PING" -> "OK:UID=$myUid"
                "START_WIFI_HOTSPOT" -> executeToggleHotspot(enable = true, callerPkg = callerPkg)
                "STOP_WIFI_HOTSPOT" -> executeToggleHotspot(enable = false, callerPkg = callerPkg)
                "SHUTDOWN" -> {
                    running.set(false)
                    "OK:SHUTDOWN"
                }
                else -> "ERR:UNKNOWN_COMMAND"
            }

            writer.write(response)
            writer.write("\n")
            writer.flush()
        } catch (_: Throwable) {
            // Ignore broken pipe
        } finally {
            runCatching { client.close() }
        }
    }

    private fun getSystemServiceBinder(serviceName: String): IBinder? {
        return runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val getService = HiddenApiBypass.getDeclaredMethod(smClass, "getService", String::class.java)
            getService.isAccessible = true
            getService.invoke(null, serviceName) as? IBinder
        }.getOrNull()
    }

    private fun getWifiApStateViaBinder(): Int {
        return runCatching {
            val rawWifi = getSystemServiceBinder("wifi") ?: return -1
            val stubClass = Class.forName("android.net.wifi.IWifiManager\$Stub")
            val asInterface = HiddenApiBypass.getDeclaredMethod(stubClass, "asInterface", IBinder::class.java)
            val iWifiManager = asInterface.invoke(null, rawWifi)
            val methods = HiddenApiBypass.getDeclaredMethods(iWifiManager.javaClass)
                .filterIsInstance<Method>()
            val stateMethod = methods.firstOrNull {
                it.name == "getWifiApEnabledState" && it.parameterTypes.isEmpty()
            } ?: return -1
            stateMethod.isAccessible = true
            val raw = stateMethod.invoke(iWifiManager) as? Int ?: -1
            if (raw in 0..4) raw + 10 else raw
        }.getOrDefault(-1)
    }

    private fun waitForApHardwareState(targetEnabled: Boolean, timeoutMs: Long = 2_600L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val state = getWifiApStateViaBinder()
            if (targetEnabled) {
                if (state == WIFI_AP_STATE_ENABLED) return true
                if (state == WIFI_AP_STATE_ENABLING) {
                    Thread.sleep(200L)
                    if (getWifiApStateViaBinder() == WIFI_AP_STATE_ENABLED) return true
                }
            } else {
                if (state == WIFI_AP_STATE_DISABLED) return true
            }
            Thread.sleep(130L)
        }
        val finalState = getWifiApStateViaBinder()
        return if (targetEnabled) finalState == WIFI_AP_STATE_ENABLED else finalState == WIFI_AP_STATE_DISABLED
    }

    /**
     * Executes Wi-Fi Tethering ON/OFF directly from UID 2000 (`com.android.shell`) across all Android 10–15 OEMs via:
     *  1. `ITetheringConnector.startTethering` / `stopTethering` (Android 11–15 Mainline Tethering: Pixel, Samsung, Xiaomi, OnePlus, etc.)
     *  2. `IWifiManager.startTetheredHotspot` / `startSoftAp` / `stopSoftAp` fallback
     *  3. `IConnectivityManager.startTethering` / `stopTethering` fallback (Android 10 & custom OEM stacks)
     */
    private fun executeToggleHotspot(enable: Boolean, callerPkg: String): String {
        val errors = mutableListOf<String>()

        // Path A: ITetheringConnector direct Binder IPC (native UID 2000 = TETHER_PRIVILEGED)
        val connectorResult = invokeITetheringConnector(enable, callerPkg, errors)
        if (connectorResult != null) return connectorResult

        // Path B: IWifiManager direct Binder IPC
        val wifiResult = invokeIWifiManager(enable, callerPkg, errors)
        if (wifiResult != null) return wifiResult

        // Path C: IConnectivityManager direct Binder IPC (Android 10 & OEM fallback)
        val connectivityResult = invokeIConnectivityManager(enable, callerPkg, errors)
        if (connectivityResult != null) return connectivityResult

        val detail = errors.joinToString("; ").ifBlank { "state=${getWifiApStateViaBinder()}" }
        return "ERR:$detail"
    }

    private fun invokeITetheringConnector(
        enable: Boolean,
        callerPkg: String,
        errors: MutableList<String>
    ): String? {
        return try {
            val rawBinder = getSystemServiceBinder("tethering")
            if (rawBinder == null) {
                errors.add("tethering_binder_null")
                return null
            }

            val stubClass = Class.forName("android.net.ITetheringConnector\$Stub")
            val asInterface = HiddenApiBypass.getDeclaredMethod(stubClass, "asInterface", IBinder::class.java)
            val connector = asInterface.invoke(null, rawBinder)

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

            val declaredMethods = HiddenApiBypass.getDeclaredMethods(connector.javaClass)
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

                var dispatched = false
                for (method in declaredMethods.filter { it.name == "startTethering" }) {
                    val params = method.parameterTypes
                    val callArgs = arrayOfNulls<Any?>(params.size)
                    var strIndex = 0
                    var valid = true
                    for (i in params.indices) {
                        val p = params[i]
                        callArgs[i] = when {
                            p.isInstance(requestParcel) -> requestParcel
                            p.isInstance(tetheringRequest) -> tetheringRequest
                            p == String::class.java -> {
                                strIndex++
                                if (strIndex == 1) callerPkg else null
                            }
                            p.name.contains("IIntResultListener") -> listenerProxy
                            p == Int::class.javaPrimitiveType -> TETHERING_WIFI
                            p == Boolean::class.javaPrimitiveType -> false
                            else -> {
                                valid = false
                                null
                            }
                        }
                    }
                    if (!valid) continue

                    runCatching {
                        method.isAccessible = true
                        method.invoke(connector, *callArgs)
                        dispatched = true
                    }.onFailure { e ->
                        errors.add("startTethering(${params.size}):${(e.cause ?: e).javaClass.simpleName}")
                    }
                    if (dispatched) break
                }

                if (dispatched) {
                    latch.await(900L, TimeUnit.MILLISECONDS)
                    if (waitForApHardwareState(targetEnabled = true, timeoutMs = 2_800L)) {
                        return "OK:ITetheringConnector(code=${resultCode.get()})"
                    }
                    errors.add("ITetheringConnector_code=${resultCode.get()}_state=${getWifiApStateViaBinder()}")
                }
            } else {
                var dispatched = false
                for (method in declaredMethods.filter { it.name == "stopTethering" }) {
                    val params = method.parameterTypes
                    val callArgs = arrayOfNulls<Any?>(params.size)
                    var strIndex = 0
                    var valid = true
                    for (i in params.indices) {
                        val p = params[i]
                        callArgs[i] = when {
                            p == Int::class.javaPrimitiveType -> TETHERING_WIFI
                            p == String::class.java -> {
                                strIndex++
                                if (strIndex == 1) callerPkg else null
                            }
                            p.name.contains("IIntResultListener") -> listenerProxy
                            else -> {
                                valid = false
                                null
                            }
                        }
                    }
                    if (!valid) continue
                    runCatching {
                        method.isAccessible = true
                        method.invoke(connector, *callArgs)
                        dispatched = true
                    }
                    if (dispatched) break
                }

                if (dispatched) {
                    latch.await(800L, TimeUnit.MILLISECONDS)
                    if (waitForApHardwareState(targetEnabled = false, timeoutMs = 2_400L)) {
                        return "OK:ITetheringConnector_STOPPED"
                    }
                }
            }
            null
        } catch (e: Throwable) {
            errors.add("ITetheringConnector:${(e.cause ?: e).javaClass.simpleName}")
            null
        }
    }

    private fun invokeIWifiManager(
        enable: Boolean,
        callerPkg: String,
        errors: MutableList<String>
    ): String? {
        return try {
            val rawWifi = getSystemServiceBinder("wifi") ?: return null
            val stubClass = Class.forName("android.net.wifi.IWifiManager\$Stub")
            val asInterface = HiddenApiBypass.getDeclaredMethod(stubClass, "asInterface", IBinder::class.java)
            val iWifiManager = asInterface.invoke(null, rawWifi)
            val methods = HiddenApiBypass.getDeclaredMethods(iWifiManager.javaClass)
                .filterIsInstance<Method>()

            if (enable) {
                val startMethods = methods.filter {
                    it.name == "startTetheredHotspot" || it.name == "startSoftAp"
                }.sortedByDescending { it.name == "startTetheredHotspot" }

                for (method in startMethods) {
                    method.isAccessible = true
                    val invoked = runCatching {
                        when (method.parameterTypes.size) {
                            1 -> method.invoke(iWifiManager, null)
                            2 -> method.invoke(iWifiManager, null, callerPkg)
                            else -> null
                        }
                        true
                    }.getOrDefault(false)

                    if (invoked && waitForApHardwareState(targetEnabled = true, timeoutMs = 2_400L)) {
                        return "OK:IWifiManager.${method.name}"
                    }
                }
                errors.add("IWifiManager_start_state=${getWifiApStateViaBinder()}")
            } else {
                for (method in methods.filter { it.name == "stopSoftAp" && it.parameterTypes.isEmpty() }) {
                    method.isAccessible = true
                    runCatching { method.invoke(iWifiManager) }
                    if (waitForApHardwareState(targetEnabled = false, timeoutMs = 2_200L)) {
                        return "OK:IWifiManager.stopSoftAp"
                    }
                }
            }
            null
        } catch (e: Throwable) {
            errors.add("IWifiManager:${(e.cause ?: e).javaClass.simpleName}")
            null
        }
    }

    private fun invokeIConnectivityManager(
        enable: Boolean,
        callerPkg: String,
        errors: MutableList<String>
    ): String? {
        return try {
            val rawConn = getSystemServiceBinder("connectivity") ?: return null
            val stubClass = Class.forName("android.net.IConnectivityManager\$Stub")
            val asInterface = HiddenApiBypass.getDeclaredMethod(stubClass, "asInterface", IBinder::class.java)
            val iConnManager = asInterface.invoke(null, rawConn)
            val methods = HiddenApiBypass.getDeclaredMethods(iConnManager.javaClass)
                .filterIsInstance<Method>()

            if (enable) {
                for (method in methods.filter { it.name == "startTethering" }) {
                    val params = method.parameterTypes
                    val callArgs = arrayOfNulls<Any?>(params.size)
                    var strIndex = 0
                    var valid = true
                    for (i in params.indices) {
                        val p = params[i]
                        callArgs[i] = when {
                            p == Int::class.javaPrimitiveType -> TETHERING_WIFI
                            p == Boolean::class.javaPrimitiveType -> false
                            p == String::class.java -> {
                                strIndex++
                                if (strIndex == 1) callerPkg else null
                            }
                            p.name == "android.os.ResultReceiver" -> null
                            else -> {
                                valid = false
                                null
                            }
                        }
                    }
                    if (!valid) continue
                    method.isAccessible = true
                    val invoked = runCatching {
                        method.invoke(iConnManager, *callArgs)
                        true
                    }.getOrDefault(false)
                    if (invoked && waitForApHardwareState(targetEnabled = true, timeoutMs = 2_400L)) {
                        return "OK:IConnectivityManager.startTethering"
                    }
                }
            } else {
                for (method in methods.filter { it.name == "stopTethering" }) {
                    val params = method.parameterTypes
                    val callArgs = arrayOfNulls<Any?>(params.size)
                    var strIndex = 0
                    var valid = true
                    for (i in params.indices) {
                        val p = params[i]
                        callArgs[i] = when {
                            p == Int::class.javaPrimitiveType -> TETHERING_WIFI
                            p == String::class.java -> {
                                strIndex++
                                if (strIndex == 1) callerPkg else null
                            }
                            else -> {
                                valid = false
                                null
                            }
                        }
                    }
                    if (!valid) continue
                    method.isAccessible = true
                    val invoked = runCatching {
                        method.invoke(iConnManager, *callArgs)
                        true
                    }.getOrDefault(false)
                    if (invoked && waitForApHardwareState(targetEnabled = false, timeoutMs = 2_200L)) {
                        return "OK:IConnectivityManager.stopTethering"
                    }
                }
            }
            null
        } catch (e: Throwable) {
            errors.add("IConnectivityManager:${(e.cause ?: e).javaClass.simpleName}")
            null
        }
    }
}
