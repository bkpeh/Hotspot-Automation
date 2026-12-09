package com.autohotspot.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.concurrent.atomic.AtomicBoolean
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Foreground Service (`foregroundServiceType="connectedDevice"`) that monitors real-time
 * Bluetooth ACL + A2DP + Hands-Free HFP connection/disconnection broadcasts for the user's
 * selected target device (including **Tesla Dual-Bluetooth** Infotainment + Phone Key BLE)
 * and automates Mobile Hotspot toggling on **Xiaomi 13 Ultra (HyperOS)** and Android 10–15.
 */
class BluetoothMonitorService : LifecycleService() {

    data class HotspotLogItem(
        val id: Long,
        val timestamp: String,
        val title: String,
        val detail: String,
        val isError: Boolean
    )

    data class LiveServiceStatus(
        val isServiceRunning: Boolean = false,
        val isTargetBluetoothConnected: Boolean = false,
        val isHotspotActive: Boolean = false,
        val activeDebounceRemainingSec: Int? = null,
        val manualOverrideProtected: Boolean = false,
        val activeEngine: String = "Idle",
        val lastEventMessage: String = "Ready",
        val stageTrace: List<String> = emptyList(),
        val logs: List<HotspotLogItem> = emptyList()
    )

    companion object {
        private const val TAG = "BluetoothMonitorService"
        private const val CHANNEL_ID = "autohotspot_monitor_channel"
        private const val NOTIFICATION_ID = 1001
        private const val REBOOT_CHANNEL_ID = "autohotspot_reboot_recovery"
        private const val REBOOT_NOTIFICATION_ID = 1002
        private const val ADB_CONNECT_SERVICE_TYPE = "_adb-tls-connect._tcp."

        const val ACTION_START_MONITORING = "com.autohotspot.app.action.START_MONITORING"
        const val ACTION_STOP_MONITORING = "com.autohotspot.app.action.STOP_MONITORING"
        const val ACTION_REFRESH_TARGET = "com.autohotspot.app.action.REFRESH_TARGET"
        const val ACTION_TEST_HOTSPOT_NOW = "com.autohotspot.app.action.TEST_HOTSPOT_NOW"

        private val _liveStatus = MutableStateFlow(LiveServiceStatus())
        val liveStatus: StateFlow<LiveServiceStatus> = _liveStatus.asStateFlow()

        @Volatile
        private var manualInAppHotspotHold: Boolean = false

        fun setManualInAppHotspotHold(hold: Boolean) {
            manualInAppHotspotHold = hold
        }

        private fun formatNowTime(): String {
            val cal = java.util.Calendar.getInstance()
            return String.format(
                java.util.Locale.US,
                "%02d:%02d:%02d",
                cal.get(java.util.Calendar.HOUR_OF_DAY),
                cal.get(java.util.Calendar.MINUTE),
                cal.get(java.util.Calendar.SECOND)
            )
        }

        fun appendLog(title: String, detail: String, isError: Boolean) {
            val entry = HotspotLogItem(
                id = System.nanoTime(),
                timestamp = formatNowTime(),
                title = title,
                detail = detail,
                isError = isError
            )
            val updated = (listOf(entry) + _liveStatus.value.logs).take(30)
            _liveStatus.value = _liveStatus.value.copy(logs = updated)
        }

        fun clearLogs() {
            _liveStatus.value = _liveStatus.value.copy(
                logs = emptyList(),
                stageTrace = emptyList(),
                lastEventMessage = "Logs cleared"
            )
        }

        fun start(context: Context) {
            val intent = Intent(context, BluetoothMonitorService::class.java).apply {
                action = ACTION_START_MONITORING
                setPackage(context.packageName)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, BluetoothMonitorService::class.java).apply {
                action = ACTION_STOP_MONITORING
                setPackage(context.packageName)
            }
            runCatching { context.startService(intent) }
        }

        /**
         * Updates the shared [liveStatus] flow from either the Foreground Service or direct
         * diagnostic tests executed in [MainViewModel].
         */
        fun recordDiagnosticResult(result: HotspotController.HotspotResult, currentHotspotOn: Boolean) {
            when (result) {
                is HotspotController.HotspotResult.Success -> {
                    _liveStatus.value = _liveStatus.value.copy(
                        isHotspotActive = result.enabled,
                        activeEngine = result.engineUsed,
                        lastEventMessage = result.message,
                        stageTrace = result.stageTrace
                    )
                    appendLog(
                        title = if (result.enabled) "Hotspot Enabled" else "Hotspot Disabled",
                        detail = "${result.message} (${result.engineUsed})",
                        isError = false
                    )
                }
                is HotspotController.HotspotResult.PermissionRequired -> {
                    _liveStatus.value = _liveStatus.value.copy(
                        isHotspotActive = currentHotspotOn,
                        lastEventMessage = result.instructions,
                        stageTrace = result.stageTrace
                    )
                    appendLog(
                        title = "Setup Required",
                        detail = result.instructions,
                        isError = true
                    )
                }
                is HotspotController.HotspotResult.RestrictedError -> {
                    _liveStatus.value = _liveStatus.value.copy(
                        isHotspotActive = currentHotspotOn,
                        lastEventMessage = result.reason,
                        stageTrace = result.stageTrace
                    )
                    appendLog(
                        title = "Hotspot Error",
                        detail = result.reason,
                        isError = true
                    )
                }
            }
        }

        /**
         * Posts a one-tap post-reboot reminder notification so the user can toggle Wireless Debugging
         * ON and let AutoHotspot silently auto-reconnect the built-in UID 2000 engine.
         */
        fun showRebootReminderNotification(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                REBOOT_CHANNEL_ID,
                "Hotspot Engine Reboot Recovery",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Reminds you to reactivate the built-in hotspot engine after a phone reboot"
            }
            manager.createNotificationChannel(channel)

            val devSettingsIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val openDevPending = PendingIntent.getActivity(
                context,
                1201,
                devSettingsIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val reconnectIntent = Intent(context, WirelessPairingService::class.java).apply {
                action = WirelessPairingService.ACTION_CONNECT_NOW
                setPackage(context.packageName)
            }
            val reconnectPending = PendingIntent.getForegroundService(
                context,
                1202,
                reconnectIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                setPackage(context.packageName)
            }
            val openAppPending = PendingIntent.getActivity(
                context,
                1203,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, REBOOT_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("AutoHotspot: Reactivate Hotspot Engine")
                .setContentText("Phone restarted. Turn Wireless Debugging ON once to auto-reconnect in 1s.")
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        "Phone restarted and cleared background helpers. Toggle Wireless Debugging ON — AutoHotspot will auto-reconnect silently, then you can turn it back OFF."
                    )
                )
                .setAutoCancel(false)
                .setOnlyAlertOnce(true)
                .setContentIntent(openAppPending)
                .addAction(
                    android.R.drawable.ic_menu_preferences,
                    "Wireless Debugging",
                    openDevPending
                )
                .addAction(
                    android.R.drawable.ic_popup_sync,
                    "Reconnect Now",
                    reconnectPending
                )
                .build()

            manager.notify(REBOOT_NOTIFICATION_ID, notification)
        }

        fun dismissRebootReminder(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.cancel(REBOOT_NOTIFICATION_ID)
        }
    }

    private lateinit var preferencesRepository: PreferencesRepository
    private lateinit var hotspotController: HotspotController
    private var disconnectDebounceJob: Job? = null
    private var hotspotPollingJob: Job? = null
    private var isReceiverRegistered = false
    private var passiveNsdManager: NsdManager? = null
    private var passiveConnectListener: NsdManager.DiscoveryListener? = null
    private val isPassiveResolving = AtomicBoolean(false)
    private val isPassiveConnecting = AtomicBoolean(false)
    private var rebootReminderPostedThisSession = false
    private var lastAutoDisableErrorAtMs = 0L

    private val bluetoothManager: BluetoothManager? by lazy {
        getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    }

    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        bluetoothManager?.adapter
    }

    /**
     * BroadcastReceiver listening for low-level ACL links AND Tesla A2DP / Hands-Free HFP
     * profile connection state transitions.
     */
    private val bluetoothConnectionReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action
            if (!SecurityValidator.isTrustedBluetoothSystemAction(action)) {
                Log.w(TAG, "Rejected untrusted broadcast action")
                return
            }

            if (action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                val adapterState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                when (adapterState) {
                    BluetoothAdapter.STATE_ON -> {
                        lifecycleScope.launch { performInitialStateCheck() }
                    }
                    BluetoothAdapter.STATE_TURNING_OFF,
                    BluetoothAdapter.STATE_OFF -> {
                        lifecycleScope.launch {
                            val prefs = preferencesRepository.getSnapshot()
                            if (prefs.isAutomationEnabled) {
                                manualInAppHotspotHold = false
                                handleTargetDeviceDisconnected()
                            }
                        }
                    }
                }
                return
            }

            val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }

            val eventAddress = device?.address ?: return
            if (!SecurityValidator.isValidMacAddress(eventAddress)) {
                return
            }

            val eventDeviceName = runCatching {
                if (hasBluetoothConnectPermission()) {
                    SecurityValidator.sanitizeDeviceName(device.name)
                } else {
                    ""
                }
            }.getOrDefault("")

            lifecycleScope.launch {
                val prefs = preferencesRepository.getSnapshot()
                if (!prefs.isAutomationEnabled || prefs.targetDeviceAddress.isBlank()) return@launch

                val isAddressMatch = eventAddress.equals(prefs.targetDeviceAddress, ignoreCase = true)
                val isTeslaSiblingMatch = prefs.targetDeviceName.isNotBlank() &&
                    eventDeviceName.equals(prefs.targetDeviceName, ignoreCase = true) &&
                    isAddressInBondedDevices(eventAddress)

                if (!isAddressMatch && !isTeslaSiblingMatch) {
                    return@launch
                }

                val redactedMac = SecurityValidator.redactMacAddress(eventAddress)

                when (action) {
                    BluetoothDevice.ACTION_ACL_CONNECTED -> {
                        Log.i(TAG, "Target Bluetooth ACL_CONNECTED ($redactedMac)")
                        handleTargetDeviceConnected(prefs)
                    }
                    BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                        if (!isTargetDeviceCurrentlyConnected(prefs.targetDeviceAddress, prefs.targetDeviceName)) {
                            Log.i(TAG, "Target Bluetooth ACL_DISCONNECTED ($redactedMac)")
                            handleTargetDeviceDisconnected()
                        }
                    }
                    BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
                    BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                        val profileState = intent.getIntExtra(
                            BluetoothProfile.EXTRA_STATE,
                            BluetoothProfile.STATE_DISCONNECTED
                        )
                        if (profileState == BluetoothProfile.STATE_CONNECTED) {
                            Log.i(TAG, "Target Bluetooth Profile STATE_CONNECTED ($redactedMac)")
                            handleTargetDeviceConnected(prefs)
                        } else if (profileState == BluetoothProfile.STATE_DISCONNECTED) {
                            if (!isTargetDeviceCurrentlyConnected(prefs.targetDeviceAddress, prefs.targetDeviceName)) {
                                Log.i(TAG, "Target Bluetooth Profile STATE_DISCONNECTED ($redactedMac)")
                                handleTargetDeviceDisconnected()
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        preferencesRepository = PreferencesRepository(applicationContext)
        hotspotController = HotspotController(applicationContext)
        createNotificationChannel()
        registerBluetoothReceiver()
        startPeriodicStateSync()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)

        when (intent?.action) {
            ACTION_STOP_MONITORING -> {
                stopMonitoringAndSelf()
                return START_NOT_STICKY
            }
            ACTION_TEST_HOTSPOT_NOW -> {
                promoteToForeground("Running Xiaomi HyperOS / Hotspot diagnostic...")
                lifecycleScope.launch {
                    runHotspotDiagnosticToggle()
                }
            }
            ACTION_START_MONITORING, ACTION_REFRESH_TARGET, null -> {
                promoteToForeground("Monitoring target Bluetooth connection")
                lifecycleScope.launch {
                    performInitialStateCheck()
                }
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        disconnectDebounceJob?.cancel()
        hotspotPollingJob?.cancel()
        stopPassiveAdbReconnectWatcher()
        unregisterBluetoothReceiver()
        _liveStatus.value = _liveStatus.value.copy(
            isServiceRunning = false,
            activeDebounceRemainingSec = null,
            lastEventMessage = "Service paused"
        )
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? {
        return super.onBind(intent)
    }

    /**
     * Safely promotes the service to foreground on Android 10–15.
     * Guards against Android 14/15 `SecurityException` if `BLUETOOTH_CONNECT` is not yet granted.
     */
    private fun promoteToForeground(statusText: String) {
        val notification = buildForegroundNotification(statusText)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && hasBluetoothConnectPermission()) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            _liveStatus.value = _liveStatus.value.copy(isServiceRunning = true)
        }.onFailure { e ->
            Log.w(TAG, "Foreground promotion fallback (${e.javaClass.simpleName})")
            runCatching { startForeground(NOTIFICATION_ID, notification) }
        }
    }

    private suspend fun runHotspotDiagnosticToggle() {
        val currentlyOn = hotspotController.isHotspotEnabled()
        val result = withContext(Dispatchers.IO) {
            if (!currentlyOn) {
                hotspotController.enableHotspot(forceUserTest = true)
            } else {
                hotspotController.disableHotspot(forceUserTest = true)
            }
        }

        if (result is HotspotController.HotspotResult.Success) {
            preferencesRepository.setWasEnabledByAutomation(result.enabled)
            updateNotification("Diagnostic OK (${result.engineUsed}) • Hotspot ${if (result.enabled) "ON" else "OFF"}")
        }
        recordDiagnosticResult(result, hotspotController.isHotspotEnabled())
    }

    private suspend fun performInitialStateCheck() {
        val prefs = preferencesRepository.getSnapshot()
        val currentHotspotOn = hotspotController.isHotspotEnabled()

        // Hybrid post-reboot recovery: if paired previously and daemon stopped on reboot,
        // start passive _adb-tls-connect._tcp mDNS auto-reconnect watcher + show reminder.
        checkAndManagePassiveAdbRecovery(prefs)

        if (!prefs.isAutomationEnabled || prefs.targetDeviceAddress.isBlank()) {
            _liveStatus.value = _liveStatus.value.copy(
                isServiceRunning = prefs.isAutomationEnabled,
                isTargetBluetoothConnected = false,
                isHotspotActive = currentHotspotOn,
                lastEventMessage = "Waiting for target device configuration"
            )
            return
        }

        val isCurrentlyConnected = isTargetDeviceCurrentlyConnected(
            targetMacAddress = prefs.targetDeviceAddress,
            targetDeviceName = prefs.targetDeviceName
        )
        if (isCurrentlyConnected) {
            Log.i(TAG, "Initial check: Target device ${prefs.targetDeviceName} is already connected.")
            handleTargetDeviceConnected(prefs)
        } else {
            if (currentHotspotOn && !manualInAppHotspotHold) {
                Log.i(TAG, "Initial check: Target device not connected — disabling Hotspot.")
                handleTargetDeviceDisconnected()
            } else {
                _liveStatus.value = _liveStatus.value.copy(
                    isTargetBluetoothConnected = false,
                    isHotspotActive = currentHotspotOn,
                    manualOverrideProtected = currentHotspotOn && manualInAppHotspotHold,
                    lastEventMessage = if (currentHotspotOn && manualInAppHotspotHold) {
                        "Hotspot kept ON (manual in-app toggle)"
                    } else {
                        "Listening for ${prefs.targetDeviceName}"
                    }
                )
                updateNotification("Waiting for ${prefs.targetDeviceName} • Hotspot: ${if (currentHotspotOn) "ON" else "OFF"}")
            }
        }
    }

    private suspend fun handleTargetDeviceConnected(prefs: AutoHotspotPreferences) {
        disconnectDebounceJob?.cancel()
        disconnectDebounceJob = null
        manualInAppHotspotHold = false
        lastAutoDisableErrorAtMs = 0L

        val wasAlreadyOn = hotspotController.isHotspotEnabled()
        if (wasAlreadyOn) {
            preferencesRepository.setWasEnabledByAutomation(true)
            _liveStatus.value = _liveStatus.value.copy(
                isTargetBluetoothConnected = true,
                isHotspotActive = true,
                activeDebounceRemainingSec = null,
                manualOverrideProtected = false,
                lastEventMessage = "${prefs.targetDeviceName} connected (Hotspot already ON)"
            )
            updateNotification("${prefs.targetDeviceName} Connected • Hotspot ON")
            return
        }

        val result = withContext(Dispatchers.IO) {
            hotspotController.enableHotspot(forceUserTest = false)
        }

        when (result) {
            is HotspotController.HotspotResult.Success -> {
                preferencesRepository.setWasEnabledByAutomation(result.enabled)
                _liveStatus.value = _liveStatus.value.copy(
                    isTargetBluetoothConnected = true,
                    isHotspotActive = result.enabled,
                    activeDebounceRemainingSec = null,
                    manualOverrideProtected = false,
                    activeEngine = result.engineUsed,
                    lastEventMessage = "${prefs.targetDeviceName} connected → Hotspot ON (${result.engineUsed})",
                    stageTrace = result.stageTrace
                )
                appendLog(
                    title = "${prefs.targetDeviceName} Connected",
                    detail = "Hotspot turned ON (${result.engineUsed})",
                    isError = false
                )
                updateNotification("${prefs.targetDeviceName} Connected • Hotspot ON")
            }
            is HotspotController.HotspotResult.PermissionRequired -> {
                _liveStatus.value = _liveStatus.value.copy(
                    isTargetBluetoothConnected = true,
                    isHotspotActive = hotspotController.isHotspotEnabled(),
                    activeDebounceRemainingSec = null,
                    lastEventMessage = result.instructions,
                    stageTrace = result.stageTrace
                )
                appendLog(
                    title = "Setup Required",
                    detail = result.instructions,
                    isError = true
                )
                updateNotification("Setup required to start Hotspot")
            }
            is HotspotController.HotspotResult.RestrictedError -> {
                _liveStatus.value = _liveStatus.value.copy(
                    isTargetBluetoothConnected = true,
                    isHotspotActive = hotspotController.isHotspotEnabled(),
                    activeDebounceRemainingSec = null,
                    lastEventMessage = result.reason,
                    stageTrace = result.stageTrace
                )
                appendLog(
                    title = "Hotspot Error",
                    detail = result.reason,
                    isError = true
                )
                updateNotification("Hotspot setup needed — tap notification")
            }
        }
    }

    private suspend fun handleTargetDeviceDisconnected() {
        disconnectDebounceJob?.cancel()

        val latestPrefs = preferencesRepository.getSnapshot()
        val isHotspotOn = hotspotController.isHotspotEnabled()

        _liveStatus.value = _liveStatus.value.copy(
            isTargetBluetoothConnected = false,
            isHotspotActive = isHotspotOn
        )

        if (!isHotspotOn) {
            preferencesRepository.setWasEnabledByAutomation(false)
            manualInAppHotspotHold = false
            _liveStatus.value = _liveStatus.value.copy(
                activeDebounceRemainingSec = null,
                manualOverrideProtected = false,
                lastEventMessage = "${latestPrefs.targetDeviceName} disconnected"
            )
            appendLog(
                title = "${latestPrefs.targetDeviceName} Disconnected",
                detail = "Hotspot is already OFF",
                isError = false
            )
            updateNotification("Waiting for ${latestPrefs.targetDeviceName} • Hotspot OFF")
            return
        }

        val debounceSeconds = latestPrefs.disconnectDebounceSeconds.coerceAtLeast(1L).toInt()
        disconnectDebounceJob = lifecycleScope.launch {
            for (remaining in debounceSeconds downTo 1) {
                _liveStatus.value = _liveStatus.value.copy(
                    activeDebounceRemainingSec = remaining,
                    lastEventMessage = "Disconnected — turning Hotspot OFF in ${remaining}s..."
                )
                updateNotification("Disconnecting: Hotspot OFF in ${remaining}s...")
                delay(1_000L)
            }

            if (isTargetDeviceCurrentlyConnected(latestPrefs.targetDeviceAddress, latestPrefs.targetDeviceName)) {
                _liveStatus.value = _liveStatus.value.copy(
                    isTargetBluetoothConnected = true,
                    activeDebounceRemainingSec = null,
                    lastEventMessage = "Signal recovered within debounce window"
                )
                updateNotification("${latestPrefs.targetDeviceName} Connected • Hotspot ON")
                return@launch
            }

            val result = withContext(Dispatchers.IO) {
                hotspotController.disableHotspot(forceUserTest = false)
            }

            when (result) {
                is HotspotController.HotspotResult.Success -> {
                    lastAutoDisableErrorAtMs = 0L
                    preferencesRepository.setWasEnabledByAutomation(false)
                    _liveStatus.value = _liveStatus.value.copy(
                        isHotspotActive = false,
                        activeDebounceRemainingSec = null,
                        manualOverrideProtected = false,
                        activeEngine = result.engineUsed,
                        lastEventMessage = "Debounce elapsed → Hotspot turned OFF (${result.engineUsed})",
                        stageTrace = result.stageTrace
                    )
                    appendLog(
                        title = "${latestPrefs.targetDeviceName} Disconnected",
                        detail = "Hotspot turned OFF (${result.engineUsed})",
                        isError = false
                    )
                    updateNotification("Waiting for ${latestPrefs.targetDeviceName} • Hotspot OFF")
                }
                is HotspotController.HotspotResult.PermissionRequired -> {
                    lastAutoDisableErrorAtMs = System.currentTimeMillis()
                    _liveStatus.value = _liveStatus.value.copy(
                        activeDebounceRemainingSec = null,
                        lastEventMessage = result.instructions,
                        stageTrace = result.stageTrace
                    )
                    appendLog(
                        title = "Setup Required",
                        detail = result.instructions,
                        isError = true
                    )
                }
                is HotspotController.HotspotResult.RestrictedError -> {
                    lastAutoDisableErrorAtMs = System.currentTimeMillis()
                    _liveStatus.value = _liveStatus.value.copy(
                        activeDebounceRemainingSec = null,
                        lastEventMessage = result.reason,
                        stageTrace = result.stageTrace
                    )
                    appendLog(
                        title = "Hotspot Error",
                        detail = result.reason,
                        isError = true
                    )
                }
            }
        }
    }

    private fun startPeriodicStateSync() {
        hotspotPollingJob?.cancel()
        hotspotPollingJob = lifecycleScope.launch {
            while (isActive) {
                val actualHotspotOn = hotspotController.isHotspotEnabled()
                val prefs = preferencesRepository.getSnapshot()
                val current = _liveStatus.value

                if (prefs.isAutomationEnabled && prefs.targetDeviceAddress.isNotBlank()) {
                    val actualBtConnected = isTargetDeviceCurrentlyConnected(
                        prefs.targetDeviceAddress,
                        prefs.targetDeviceName
                    )
                    if (actualBtConnected && !current.isTargetBluetoothConnected) {
                        handleTargetDeviceConnected(prefs)
                        delay(3_000L)
                        continue
                    } else if (
                        !actualBtConnected &&
                        disconnectDebounceJob?.isActive != true &&
                        (current.isTargetBluetoothConnected || (
                            actualHotspotOn &&
                                !manualInAppHotspotHold &&
                                System.currentTimeMillis() - lastAutoDisableErrorAtMs > 60_000L
                            ))
                    ) {
                        // Catches missed disconnect broadcasts, Bluetooth turned OFF, or out-of-range drops
                        handleTargetDeviceDisconnected()
                        delay(3_000L)
                        continue
                    }
                }

                if (!actualHotspotOn) {
                    manualInAppHotspotHold = false
                    lastAutoDisableErrorAtMs = 0L
                    if (prefs.wasEnabledByAutomation) {
                        preferencesRepository.setWasEnabledByAutomation(false)
                    }
                    if (current.isHotspotActive || current.manualOverrideProtected) {
                        _liveStatus.value = current.copy(
                            isHotspotActive = false,
                            manualOverrideProtected = false
                        )
                    }
                } else if (current.isHotspotActive != actualHotspotOn) {
                    _liveStatus.value = current.copy(isHotspotActive = actualHotspotOn)
                }

                checkAndManagePassiveAdbRecovery(prefs)
                delay(3_000L)
            }
        }
    }

    /**
     * Hybrid Post-Reboot Auto-Reconnect Watcher:
     * When the device has been paired previously (`prefs.isBuiltInAdbPaired`) and the UID 2000
     * daemon is not currently alive (e.g. after a reboot), passively watches `_adb-tls-connect._tcp.`
     * via [NsdManager]. The instant the user toggles Wireless Debugging ON, AutoHotspot silently
     * reconnects, restarts [PrivilegedHotspotDaemon], and dismisses the reboot reminder.
     */
    private suspend fun checkAndManagePassiveAdbRecovery(prefs: AutoHotspotPreferences) {
        if (!prefs.isBuiltInAdbPaired) {
            stopPassiveAdbReconnectWatcher()
            return
        }

        val pairingState = WirelessPairingService.state.value
        val pairingBusy = pairingState is WirelessPairingService.PairingUiState.SearchingPairing ||
            pairingState is WirelessPairingService.PairingUiState.PairingPortFound ||
            pairingState is WirelessPairingService.PairingUiState.PairingInProgress ||
            pairingState is WirelessPairingService.PairingUiState.ConnectingDaemon
        if (pairingBusy) return

        val daemonAlive = withContext(Dispatchers.IO) {
            BuiltInAdbManager.isDaemonAliveBlocking(applicationContext)
        }
        if (daemonAlive) {
            stopPassiveAdbReconnectWatcher()
            if (rebootReminderPostedThisSession) {
                dismissRebootReminder(applicationContext)
                rebootReminderPostedThisSession = false
            }
            return
        }

        if (!rebootReminderPostedThisSession) {
            showRebootReminderNotification(applicationContext)
            rebootReminderPostedThisSession = true
        }
        startPassiveAdbReconnectWatcher()
    }

    private fun startPassiveAdbReconnectWatcher() {
        if (passiveConnectListener != null) return
        val manager = passiveNsdManager
            ?: (getSystemService(Context.NSD_SERVICE) as? NsdManager)?.also { passiveNsdManager = it }
            ?: return

        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                passiveConnectListener = null
            }

            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
            override fun onDiscoveryStarted(serviceType: String?) = Unit
            override fun onDiscoveryStopped(serviceType: String?) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

            @Suppress("DEPRECATION")
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!isPassiveResolving.compareAndSet(false, true)) return
                runCatching {
                    manager.resolveService(
                        serviceInfo,
                        object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo?, errorCode: Int) {
                                isPassiveResolving.set(false)
                            }

                            override fun onServiceResolved(info: NsdServiceInfo) {
                                isPassiveResolving.set(false)
                                val port = info.port
                                if (!SecurityValidator.isValidLocalPort(port)) return
                                if (!isPassiveConnecting.compareAndSet(false, true)) return

                                lifecycleScope.launch(Dispatchers.IO) {
                                    try {
                                        val result = BuiltInAdbManager.connectAndLaunchDaemon(
                                            context = applicationContext,
                                            connectPort = port
                                        )
                                        if (result.isSuccess) {
                                            Log.i(TAG, "Passive mDNS auto-reconnected Built-In UID 2000 Engine on port $port")
                                            stopPassiveAdbReconnectWatcher()
                                            dismissRebootReminder(applicationContext)
                                            rebootReminderPostedThisSession = false
                                            _liveStatus.value = _liveStatus.value.copy(
                                                activeEngine = "Built-In UID 2000 Engine",
                                                lastEventMessage = "Built-In UID 2000 Engine auto-reconnected — safe to turn Wireless Debugging OFF."
                                            )
                                            updateNotification("Built-In Engine Ready • Monitoring Bluetooth")
                                        }
                                    } finally {
                                        isPassiveConnecting.set(false)
                                    }
                                }
                            }
                        }
                    )
                }.onFailure {
                    isPassiveResolving.set(false)
                }
            }
        }

        passiveConnectListener = listener
        runCatching {
            manager.discoverServices(ADB_CONNECT_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            passiveConnectListener = null
        }
    }

    private fun stopPassiveAdbReconnectWatcher() {
        val listener = passiveConnectListener ?: return
        passiveConnectListener = null
        runCatching { passiveNsdManager?.stopServiceDiscovery(listener) }
    }

    @SuppressLint("MissingPermission")
    private fun isAddressInBondedDevices(address: String): Boolean {
        if (!hasBluetoothConnectPermission()) return false
        return bluetoothAdapter?.bondedDevices?.any {
            it.address.equals(address, ignoreCase = true)
        } == true
    }

    @SuppressLint("MissingPermission")
    private fun isTargetDeviceCurrentlyConnected(
        targetMacAddress: String,
        targetDeviceName: String = ""
    ): Boolean {
        if (!hasBluetoothConnectPermission()) return false
        val adapter = bluetoothAdapter ?: return false
        if (!adapter.isEnabled) return false

        val candidateDevices = adapter.bondedDevices.orEmpty().filter { device ->
            device.address.equals(targetMacAddress, ignoreCase = true) ||
                (targetDeviceName.isNotBlank() &&
                    SecurityValidator.sanitizeDeviceName(device.name)
                        .equals(targetDeviceName, ignoreCase = true))
        }

        if (candidateDevices.isEmpty()) return false

        for (device in candidateDevices) {
            val isAclConnected = runCatching {
                val isConnectedMethod = device.javaClass.getDeclaredMethod("isConnected")
                isConnectedMethod.isAccessible = true
                isConnectedMethod.invoke(device) as? Boolean ?: false
            }.getOrDefault(false)
            if (isAclConnected) return true
        }

        runCatching {
            val gattConnected = bluetoothManager
                ?.getConnectedDevices(BluetoothProfile.GATT)
                ?.any { gattDevice ->
                    candidateDevices.any { it.address.equals(gattDevice.address, ignoreCase = true) }
                } == true
            if (gattConnected) return true
        }

        return false
    }

    private fun hasBluetoothConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun registerBluetoothReceiver() {
        if (isReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(
            this,
            bluetoothConnectionReceiver,
            filter,
            Manifest.permission.BLUETOOTH,
            null,
            ContextCompat.RECEIVER_EXPORTED
        )
        isReceiverRegistered = true
    }

    private fun unregisterBluetoothReceiver() {
        if (!isReceiverRegistered) return
        runCatching { unregisterReceiver(bluetoothConnectionReceiver) }
        isReceiverRegistered = false
    }

    private fun stopMonitoringAndSelf() {
        disconnectDebounceJob?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AutoHotspot Connection Monitor",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Monitors target Bluetooth device connection to automate Mobile Hotspot"
            setShowBadge(false)
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(channel)
    }

    private fun buildForegroundNotification(contentText: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            setPackage(packageName)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("AutoHotspot Active")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun updateNotification(contentText: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildForegroundNotification(contentText))
    }
}
