package com.autohotspot.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground `shortService` that implements a native, Shizuku-style Wireless Debugging
 * pairing and daemon startup flow directly inside AutoHotspot:
 *  - Discovers local `_adb-tls-pairing._tcp.` and `_adb-tls-connect._tcp.` mDNS ports via [NsdManager].
 *  - Displays a high-priority Notification with [RemoteInput] quick-reply so the user can enter
 *    the 6-digit Wireless Debugging pairing code without leaving Android Settings.
 *  - Pairs over loopback (`127.0.0.1`) via [BuiltInAdbManager] and launches [PrivilegedHotspotDaemon]
 *    as UID 2000 (`com.android.shell`).
 */
class WirelessPairingService : LifecycleService() {

    sealed class PairingUiState {
        data object Idle : PairingUiState()
        data class SearchingPairing(
            val message: String = "Open Developer Options → Wireless Debugging → Pair device with pairing code"
        ) : PairingUiState()

        data class PairingPortFound(
            val pairingPort: Int,
            val message: String = "Pairing service found (port $pairingPort). Enter the 6-digit code in the notification."
        ) : PairingUiState()

        data class PairingInProgress(
            val message: String = "Pairing with local Wireless Debugging..."
        ) : PairingUiState()

        data class ConnectingDaemon(
            val message: String = "Starting Built-In UID 2000 Hotspot Engine..."
        ) : PairingUiState()

        data class Success(val message: String) : PairingUiState()
        data class Error(val message: String) : PairingUiState()
    }

    companion object {
        private const val TAG = "WirelessPairingService"
        private const val CHANNEL_PAIRING_ID = "autohotspot_wireless_pairing"
        private const val NOTIFICATION_PAIRING_ID = 2001
        private const val NOTIFICATION_RESULT_ID = 2002

        private const val SERVICE_TYPE_PAIRING = "_adb-tls-pairing._tcp."
        private const val SERVICE_TYPE_CONNECT = "_adb-tls-connect._tcp."

        const val KEY_PAIRING_CODE = "key_wireless_pairing_code"
        const val EXTRA_PAIRING_CODE = "extra_pairing_code"
        const val EXTRA_CONNECT_PORT = "extra_connect_port"

        const val ACTION_START_PAIRING = "com.autohotspot.app.action.START_WIRELESS_PAIRING"
        const val ACTION_SUBMIT_CODE = "com.autohotspot.app.action.SUBMIT_PAIRING_CODE"
        const val ACTION_CONNECT_NOW = "com.autohotspot.app.action.CONNECT_DAEMON_NOW"
        const val ACTION_CANCEL_PAIRING = "com.autohotspot.app.action.CANCEL_PAIRING"

        private val _state = MutableStateFlow<PairingUiState>(PairingUiState.Idle)
        val state: StateFlow<PairingUiState> = _state.asStateFlow()

        fun startPairing(context: Context) {
            val intent = Intent(context, WirelessPairingService::class.java).apply {
                action = ACTION_START_PAIRING
                setPackage(context.packageName)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun submitPairingCode(context: Context, code: String) {
            val intent = Intent(context, WirelessPairingService::class.java).apply {
                action = ACTION_SUBMIT_CODE
                putExtra(EXTRA_PAIRING_CODE, code.trim())
                setPackage(context.packageName)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun connectAndStartDaemon(context: Context, connectPort: Int? = null) {
            val intent = Intent(context, WirelessPairingService::class.java).apply {
                action = ACTION_CONNECT_NOW
                if (connectPort != null) {
                    putExtra(EXTRA_CONNECT_PORT, connectPort)
                }
                setPackage(context.packageName)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun cancelPairing(context: Context) {
            val intent = Intent(context, WirelessPairingService::class.java).apply {
                action = ACTION_CANCEL_PAIRING
                setPackage(context.packageName)
            }
            runCatching { context.startService(intent) }
        }

        fun resetStateIfTerminal() {
            if (_state.value is PairingUiState.Success || _state.value is PairingUiState.Error) {
                _state.value = PairingUiState.Idle
            }
        }

        fun openWirelessDebuggingSettings(context: Context): Boolean {
            val candidates = listOf(
                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
                Intent(Settings.ACTION_DEVICE_INFO_SETTINGS),
                Intent(Settings.ACTION_SETTINGS)
            )
            for (intent in candidates) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val opened = runCatching {
                    context.startActivity(intent)
                    true
                }.getOrDefault(false)
                if (opened) return true
            }
            return false
        }
    }

    private var nsdManager: NsdManager? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var pairingDiscoveryListener: NsdManager.DiscoveryListener? = null
    private var connectDiscoveryListener: NsdManager.DiscoveryListener? = null
    private var activeWorkJob: Job? = null

    private val isResolvingPairing = AtomicBoolean(false)
    private val isResolvingConnect = AtomicBoolean(false)

    @Volatile
    private var discoveredPairingPort: Int? = null

    @Volatile
    private var discoveredConnectPort: Int? = null

    override fun onCreate() {
        super.onCreate()
        nsdManager = getSystemService(Context.NSD_SERVICE) as? NsdManager
        createPairingNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)

        when (intent?.action) {
            ACTION_CANCEL_PAIRING -> {
                _state.value = PairingUiState.Idle
                stopPairingAndSelf()
                return START_NOT_STICKY
            }
            ACTION_START_PAIRING -> {
                discoveredPairingPort = null
                discoveredConnectPort = null
                _state.value = PairingUiState.SearchingPairing()
                promoteToShortForeground(
                    buildPairingNotification(
                        title = "Searching for Wireless Debugging...",
                        text = "Open Developer Options → Wireless Debugging → Pair device with pairing code",
                        includeQuickReply = true
                    )
                )
                startMdnsDiscovery(discoverPairing = true, discoverConnect = true)
            }
            ACTION_SUBMIT_CODE -> {
                val code = intent.getStringExtra(EXTRA_PAIRING_CODE)?.trim().orEmpty()
                promoteToShortForeground(
                    buildPairingNotification(
                        title = "Pairing with Wireless Debugging...",
                        text = "Verifying 6-digit code over loopback (127.0.0.1)...",
                        includeQuickReply = false
                    )
                )
                handleSubmittedPairingCode(code)
            }
            ACTION_CONNECT_NOW -> {
                val explicitPort = intent.getIntExtra(EXTRA_CONNECT_PORT, -1).takeIf { it > 0 }
                if (explicitPort != null) {
                    discoveredConnectPort = explicitPort
                }
                _state.value = PairingUiState.ConnectingDaemon()
                promoteToShortForeground(
                    buildPairingNotification(
                        title = "Starting Built-In Hotspot Engine...",
                        text = "Connecting to local Wireless Debugging on 127.0.0.1...",
                        includeQuickReply = false
                    )
                )
                startMdnsDiscovery(discoverPairing = false, discoverConnect = true)
                handleConnectOnly(explicitPort)
            }
            else -> {
                stopPairingAndSelf()
            }
        }

        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        Log.w(TAG, "shortService timeout reached; stopping wireless pairing service cleanly")
        if (_state.value is PairingUiState.SearchingPairing || _state.value is PairingUiState.PairingPortFound) {
            _state.value = PairingUiState.Error(
                "Pairing search timed out. Tap 'Pair via Wireless Debugging' again when ready."
            )
        }
        stopPairingAndSelf()
    }

    override fun onDestroy() {
        activeWorkJob?.cancel()
        stopMdnsDiscovery()
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent)

    private fun promoteToShortForeground(notification: Notification) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_PAIRING_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
                )
            } else {
                startForeground(NOTIFICATION_PAIRING_ID, notification)
            }
        }.onFailure { e ->
            Log.w(TAG, "shortService foreground start fallback (${e.javaClass.simpleName})")
            runCatching { startForeground(NOTIFICATION_PAIRING_ID, notification) }
        }
    }

    private fun handleSubmittedPairingCode(code: String) {
        if (!SecurityValidator.isValidPairingCode(code)) {
            val errMsg = "Pairing code must be exactly 6 digits. Pull down notification to retry."
            _state.value = PairingUiState.Error(errMsg)
            updatePairingNotification(
                title = "Invalid Pairing Code",
                text = errMsg,
                includeQuickReply = true
            )
            return
        }

        activeWorkJob?.cancel()
        activeWorkJob = lifecycleScope.launch(Dispatchers.IO) {
            _state.value = PairingUiState.PairingInProgress()

            // Ensure mDNS discovery is active in case the port hasn't resolved yet
            if (discoveredPairingPort == null) {
                startMdnsDiscovery(discoverPairing = true, discoverConnect = true)
                val waitDeadline = System.currentTimeMillis() + 4_500L
                while (discoveredPairingPort == null && System.currentTimeMillis() < waitDeadline) {
                    delay(150L)
                }
            }

            val pairingPort = discoveredPairingPort
            if (pairingPort == null || !SecurityValidator.isValidLocalPort(pairingPort)) {
                val msg = "Pairing port not found. Keep the 'Pair device with pairing code' popup open and re-enter the 6-digit code."
                _state.value = PairingUiState.Error(msg)
                updatePairingNotification(
                    title = "Pairing Service Not Found",
                    text = msg,
                    includeQuickReply = true
                )
                return@launch
            }

            val pairResult = BuiltInAdbManager.pairWithLocalAdb(
                context = applicationContext,
                pairingPort = pairingPort,
                pairingCode = code
            )

            if (pairResult.isFailure) {
                val reason = pairResult.exceptionOrNull()?.message ?: "Pairing failed"
                _state.value = PairingUiState.Error(reason)
                updatePairingNotification(
                    title = "Pairing Rejected — Try Again",
                    text = "$reason. Enter the latest 6-digit code.",
                    includeQuickReply = true
                )
                return@launch
            }

            // Pairing succeeded — now connect to the local ADB connect port and start UID 2000 daemon
            _state.value = PairingUiState.ConnectingDaemon(
                "Paired! Launching Built-In UID 2000 Hotspot Engine..."
            )
            updatePairingNotification(
                title = "Paired! Starting Hotspot Engine...",
                text = "Launching local UID 2000 helper process...",
                includeQuickReply = false
            )

            // Wait briefly for _adb-tls-connect._tcp if not yet discovered
            val connectDeadline = System.currentTimeMillis() + 3_500L
            while (discoveredConnectPort == null && System.currentTimeMillis() < connectDeadline) {
                delay(150L)
            }

            val startResult = BuiltInAdbManager.connectAndLaunchDaemon(
                context = applicationContext,
                connectPort = discoveredConnectPort
            )

            if (startResult.isSuccess) {
                val successMsg = startResult.getOrDefault(
                    "Built-In Hotspot Engine is active! Safe to turn Wireless Debugging OFF now."
                )
                BluetoothMonitorService.dismissRebootReminder(applicationContext)
                _state.value = PairingUiState.Success(successMsg)
                postCompletionNotification(
                    title = "Built-In Hotspot Engine Ready",
                    text = "Safe to turn Wireless Debugging OFF now. AutoHotspot will toggle your hotspot automatically."
                )
                stopPairingAndSelf()
            } else {
                val reason = startResult.exceptionOrNull()?.message
                    ?: "Paired successfully, but could not start helper yet. Tap 'Start Engine Now'."
                _state.value = PairingUiState.Error(reason)
                postCompletionNotification(
                    title = "Paired — Start Engine Needed",
                    text = reason
                )
                stopPairingAndSelf()
            }
        }
    }

    private fun handleConnectOnly(explicitPort: Int?) {
        activeWorkJob?.cancel()
        activeWorkJob = lifecycleScope.launch(Dispatchers.IO) {
            var targetPort = explicitPort ?: discoveredConnectPort
            if (targetPort == null) {
                val waitDeadline = System.currentTimeMillis() + 4_500L
                while (discoveredConnectPort == null && System.currentTimeMillis() < waitDeadline) {
                    delay(150L)
                }
                targetPort = discoveredConnectPort
            }

            val result = BuiltInAdbManager.connectAndLaunchDaemon(
                context = applicationContext,
                connectPort = targetPort
            )

            if (result.isSuccess) {
                val msg = result.getOrDefault(
                    "Built-In Hotspot Engine active! Safe to turn Wireless Debugging OFF."
                )
                BluetoothMonitorService.dismissRebootReminder(applicationContext)
                _state.value = PairingUiState.Success(msg)
                postCompletionNotification(
                    title = "Built-In Hotspot Engine Ready",
                    text = "Safe to turn Wireless Debugging OFF now."
                )
            } else {
                val reason = result.exceptionOrNull()?.message
                    ?: "Could not connect. Turn ON Wireless Debugging in Developer Options and retry."
                _state.value = PairingUiState.Error(reason)
                postCompletionNotification(
                    title = "Could Not Start Engine",
                    text = reason
                )
            }
            stopPairingAndSelf()
        }
    }

    private fun startMdnsDiscovery(discoverPairing: Boolean, discoverConnect: Boolean) {
        val manager = nsdManager ?: return
        acquireMulticastLock()

        if (discoverPairing && pairingDiscoveryListener == null) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                    Log.w(TAG, "Pairing mDNS start failed: $errorCode")
                }

                override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
                override fun onDiscoveryStarted(serviceType: String?) = Unit
                override fun onDiscoveryStopped(serviceType: String?) = Unit

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    resolveNsdService(serviceInfo, isPairingService = true)
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                    if (_state.value is PairingUiState.PairingPortFound) {
                        discoveredPairingPort = null
                        _state.value = PairingUiState.SearchingPairing()
                    }
                }
            }
            pairingDiscoveryListener = listener
            runCatching {
                manager.discoverServices(SERVICE_TYPE_PAIRING, NsdManager.PROTOCOL_DNS_SD, listener)
            }.onFailure { e ->
                Log.w(TAG, "Pairing discoverServices warning: ${e.javaClass.simpleName}")
                pairingDiscoveryListener = null
            }
        }

        if (discoverConnect && connectDiscoveryListener == null) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                    Log.w(TAG, "Connect mDNS start failed: $errorCode")
                }

                override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
                override fun onDiscoveryStarted(serviceType: String?) = Unit
                override fun onDiscoveryStopped(serviceType: String?) = Unit

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    resolveNsdService(serviceInfo, isPairingService = false)
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
            }
            connectDiscoveryListener = listener
            runCatching {
                manager.discoverServices(SERVICE_TYPE_CONNECT, NsdManager.PROTOCOL_DNS_SD, listener)
            }.onFailure { e ->
                Log.w(TAG, "Connect discoverServices warning: ${e.javaClass.simpleName}")
                connectDiscoveryListener = null
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveNsdService(serviceInfo: NsdServiceInfo, isPairingService: Boolean) {
        val manager = nsdManager ?: return
        val guard = if (isPairingService) isResolvingPairing else isResolvingConnect
        if (!guard.compareAndSet(false, true)) return

        runCatching {
            manager.resolveService(
                serviceInfo,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) {
                        guard.set(false)
                    }

                    override fun onServiceResolved(info: NsdServiceInfo) {
                        guard.set(false)
                        val port = info.port
                        if (!SecurityValidator.isValidLocalPort(port)) return

                        if (isPairingService) {
                            discoveredPairingPort = port
                            _state.value = PairingUiState.PairingPortFound(pairingPort = port)
                            updatePairingNotification(
                                title = "Pairing Service Found (Port $port)",
                                text = "Tap 'Enter Pairing Code' below and type the 6-digit Wireless Debugging code.",
                                includeQuickReply = true
                            )
                        } else {
                            discoveredConnectPort = port
                        }
                    }
                }
            )
        }.onFailure {
            guard.set(false)
        }
    }

    private fun stopMdnsDiscovery() {
        val manager = nsdManager
        pairingDiscoveryListener?.let { listener ->
            runCatching { manager?.stopServiceDiscovery(listener) }
        }
        pairingDiscoveryListener = null

        connectDiscoveryListener?.let { listener ->
            runCatching { manager?.stopServiceDiscovery(listener) }
        }
        connectDiscoveryListener = null
        releaseMulticastLock()
    }

    private fun acquireMulticastLock() {
        if (multicastLock?.isHeld == true) return
        runCatching {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifi?.createMulticastLock("autohotspot_adb_mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        }
        multicastLock = null
    }

    private fun stopPairingAndSelf() {
        stopMdnsDiscovery()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun createPairingNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_PAIRING_ID,
            "Wireless Debugging Pairing",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Quick-reply notification to enter the 6-digit Wireless Debugging pairing code"
            setShowBadge(false)
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(channel)
    }

    private fun buildPairingNotification(
        title: String,
        text: String,
        includeQuickReply: Boolean
    ): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            setPackage(packageName)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            2101,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = Intent(this, WirelessPairingService::class.java).apply {
            action = ACTION_CANCEL_PAIRING
            setPackage(packageName)
        }
        val cancelPendingIntent = PendingIntent.getService(
            this,
            2102,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_PAIRING_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)

        if (includeQuickReply) {
            val remoteInput = RemoteInput.Builder(KEY_PAIRING_CODE)
                .setLabel("Enter 6-digit pairing code")
                .build()

            // Explicit component intent required for FLAG_MUTABLE RemoteInput on Android 14+
            val replyIntent = Intent(this, WirelessPairingReplyReceiver::class.java).apply {
                action = WirelessPairingReplyReceiver.ACTION_PAIRING_REPLY
                setPackage(packageName)
            }
            val replyFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val replyPendingIntent = PendingIntent.getBroadcast(
                this,
                2103,
                replyIntent,
                replyFlags
            )

            val replyAction = NotificationCompat.Action.Builder(
                android.R.drawable.ic_menu_send,
                "Enter Pairing Code",
                replyPendingIntent
            )
                .addRemoteInput(remoteInput)
                .setAllowGeneratedReplies(false)
                .build()

            builder.addAction(replyAction)
        }

        builder.addAction(
            android.R.drawable.ic_menu_close_clear_cancel,
            "Cancel",
            cancelPendingIntent
        )

        return builder.build()
    }

    private fun updatePairingNotification(title: String, text: String, includeQuickReply: Boolean) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(
            NOTIFICATION_PAIRING_ID,
            buildPairingNotification(title, text, includeQuickReply)
        )
    }

    private fun postCompletionNotification(title: String, text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            setPackage(packageName)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            2104,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_PAIRING_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        manager.notify(NOTIFICATION_RESULT_ID, notification)
    }
}
