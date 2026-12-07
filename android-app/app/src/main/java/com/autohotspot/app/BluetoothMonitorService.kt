package com.autohotspot.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground Service (`foregroundServiceType="connectedDevice"`) that monitors real-time
 * Bluetooth ACL connection/disconnection broadcasts for the user's selected target device
 * and automates Mobile Hotspot toggling.
 *
 * Key Resilience Features:
 *  - Initial Connection State Check: Queries connected A2DP / HEADSET / GATT profiles and bonded
 *    device reflection (`isConnected`) immediately when the service starts.
 *  - 5-Second Configurable Disconnect Debounce: Cancels pending shutdown if the target Bluetooth
 *    device reconnects before the timer expires.
 *  - Manual Override Guard: Never disables the Mobile Hotspot on Bluetooth disconnect if the user
 *    manually turned the hotspot ON while Bluetooth was already disconnected.
 */
class BluetoothMonitorService : LifecycleService() {

    data class LiveServiceStatus(
        val isServiceRunning: Boolean = false,
        val isTargetBluetoothConnected: Boolean = false,
        val isHotspotActive: Boolean = false,
        val activeDebounceRemainingSec: Int? = null,
        val manualOverrideProtected: Boolean = false,
        val lastEventMessage: String = "Idle"
    )

    companion object {
        private const val TAG = "BluetoothMonitorService"
        private const val CHANNEL_ID = "autohotspot_monitor_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START_MONITORING = "com.autohotspot.app.action.START_MONITORING"
        const val ACTION_STOP_MONITORING = "com.autohotspot.app.action.STOP_MONITORING"
        const val ACTION_REFRESH_TARGET = "com.autohotspot.app.action.REFRESH_TARGET"

        private val _liveStatus = MutableStateFlow(LiveServiceStatus())
        val liveStatus: StateFlow<LiveServiceStatus> = _liveStatus.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, BluetoothMonitorService::class.java).apply {
                action = ACTION_START_MONITORING
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, BluetoothMonitorService::class.java).apply {
                action = ACTION_STOP_MONITORING
            }
            context.startService(intent)
        }
    }

    private lateinit var preferencesRepository: PreferencesRepository
    private lateinit var hotspotController: HotspotController
    private var disconnectDebounceJob: Job? = null
    private var hotspotPollingJob: Job? = null
    private var isReceiverRegistered = false

    private val bluetoothManager: BluetoothManager? by lazy {
        getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    }

    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        bluetoothManager?.adapter
    }

    /**
     * BroadcastReceiver listening for low-level ACL link connection and disconnection events.
     */
    private val bluetoothAclReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action ?: return
            val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }

            val eventAddress = device?.address ?: return

            lifecycleScope.launch {
                val prefs = preferencesRepository.getSnapshot()
                if (!prefs.isAutomationEnabled || prefs.targetDeviceAddress.isBlank()) return@launch

                if (!eventAddress.equals(prefs.targetDeviceAddress, ignoreCase = true)) {
                    return@launch
                }

                when (action) {
                    BluetoothDevice.ACTION_ACL_CONNECTED -> {
                        Log.i(TAG, "Target Bluetooth device ACL_CONNECTED: $eventAddress")
                        handleTargetDeviceConnected(prefs)
                    }
                    BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                        Log.i(TAG, "Target Bluetooth device ACL_DISCONNECTED: $eventAddress")
                        handleTargetDeviceDisconnected(prefs)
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
        startPeriodicHotspotStateSync()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)

        when (intent?.action) {
            ACTION_STOP_MONITORING -> {
                stopMonitoringAndSelf()
                return START_NOT_STICKY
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

    private fun promoteToForeground(statusText: String) {
        val notification = buildForegroundNotification(statusText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        _liveStatus.value = _liveStatus.value.copy(isServiceRunning = true)
    }

    /**
     * Checks whether the target Bluetooth device is ALREADY connected when the service starts
     * or when the user switches the target device.
     */
    private suspend fun performInitialStateCheck() {
        val prefs = preferencesRepository.getSnapshot()
        val currentHotspotOn = hotspotController.isHotspotEnabled()

        if (!prefs.isAutomationEnabled || prefs.targetDeviceAddress.isBlank()) {
            _liveStatus.value = _liveStatus.value.copy(
                isServiceRunning = prefs.isAutomationEnabled,
                isTargetBluetoothConnected = false,
                isHotspotActive = currentHotspotOn,
                lastEventMessage = "Waiting for target device configuration"
            )
            return
        }

        val isCurrentlyConnected = isTargetDeviceCurrentlyConnected(prefs.targetDeviceAddress)
        if (isCurrentlyConnected) {
            Log.i(TAG, "Initial check: Target device ${prefs.targetDeviceName} is already connected.")
            handleTargetDeviceConnected(prefs)
        } else {
            // If hotspot is already ON while target Bluetooth is disconnected, mark manual override
            // guard so we never force-disable the user's manually enabled hotspot.
            if (currentHotspotOn && !prefs.wasEnabledByAutomation) {
                _liveStatus.value = _liveStatus.value.copy(
                    isTargetBluetoothConnected = false,
                    isHotspotActive = true,
                    manualOverrideProtected = true,
                    lastEventMessage = "Manual Hotspot override active (protected)"
                )
            } else {
                _liveStatus.value = _liveStatus.value.copy(
                    isTargetBluetoothConnected = false,
                    isHotspotActive = currentHotspotOn,
                    manualOverrideProtected = false,
                    lastEventMessage = "Listening for ${prefs.targetDeviceName}"
                )
            }
            updateNotification("Waiting for ${prefs.targetDeviceName} • Hotspot: ${if (currentHotspotOn) "ON" else "OFF"}")
        }
    }

    /**
     * Executes when the target Bluetooth device connects.
     * Cancels any in-flight disconnect debounce timer and turns ON the Mobile Hotspot.
     */
    private suspend fun handleTargetDeviceConnected(prefs: AutoHotspotPreferences) {
        disconnectDebounceJob?.cancel()
        disconnectDebounceJob = null

        val wasAlreadyOn = hotspotController.isHotspotEnabled()
        if (wasAlreadyOn) {
            // Hotspot was already ON manually before Bluetooth connected; preserve manual override guard
            _liveStatus.value = _liveStatus.value.copy(
                isTargetBluetoothConnected = true,
                isHotspotActive = true,
                activeDebounceRemainingSec = null,
                lastEventMessage = "${prefs.targetDeviceName} connected (Hotspot already ON)"
            )
            updateNotification("${prefs.targetDeviceName} Connected • Hotspot ON")
            return
        }

        when (val result = hotspotController.enableHotspot()) {
            is HotspotController.HotspotResult.Success -> {
                preferencesRepository.setWasEnabledByAutomation(true)
                _liveStatus.value = _liveStatus.value.copy(
                    isTargetBluetoothConnected = true,
                    isHotspotActive = true,
                    activeDebounceRemainingSec = null,
                    manualOverrideProtected = false,
                    lastEventMessage = "${prefs.targetDeviceName} connected → Hotspot turned ON"
                )
                updateNotification("${prefs.targetDeviceName} Connected • Hotspot ON")
            }
            is HotspotController.HotspotResult.PermissionRequired -> {
                _liveStatus.value = _liveStatus.value.copy(
                    isTargetBluetoothConnected = true,
                    isHotspotActive = hotspotController.isHotspotEnabled(),
                    activeDebounceRemainingSec = null,
                    lastEventMessage = "Permission missing: ${result.missingPermission}"
                )
                updateNotification("Permission needed to start Hotspot")
            }
            is HotspotController.HotspotResult.RestrictedError -> {
                _liveStatus.value = _liveStatus.value.copy(
                    isTargetBluetoothConnected = true,
                    isHotspotActive = hotspotController.isHotspotEnabled(),
                    activeDebounceRemainingSec = null,
                    lastEventMessage = result.reason
                )
                updateNotification("Hotspot blocked by OEM — see Setup instructions")
            }
        }
    }

    /**
     * Executes when the target Bluetooth device disconnects.
     * Enforces:
     *  1. Manual Override Guard: Do not disable the hotspot if the user turned it on manually.
     *  2. Configurable 5-Second Debounce Delay: Prevents brief Bluetooth drops from killing hotspot.
     */
    private suspend fun handleTargetDeviceDisconnected(prefs: AutoHotspotPreferences) {
        disconnectDebounceJob?.cancel()

        val latestPrefs = preferencesRepository.getSnapshot()
        val isHotspotOn = hotspotController.isHotspotEnabled()

        _liveStatus.value = _liveStatus.value.copy(
            isTargetBluetoothConnected = false,
            isHotspotActive = isHotspotOn
        )

        // Manual Override Guard Check
        if (isHotspotOn && !latestPrefs.wasEnabledByAutomation) {
            Log.i(TAG, "Manual Override Guard: Hotspot was enabled manually. Skipping auto-disable.")
            _liveStatus.value = _liveStatus.value.copy(
                manualOverrideProtected = true,
                activeDebounceRemainingSec = null,
                lastEventMessage = "Bluetooth disconnected • Hotspot kept ON (Manual override guard)"
            )
            updateNotification("Disconnected • Hotspot kept ON (Manual Override)")
            return
        }

        if (!isHotspotOn) {
            preferencesRepository.setWasEnabledByAutomation(false)
            _liveStatus.value = _liveStatus.value.copy(
                activeDebounceRemainingSec = null,
                lastEventMessage = "${latestPrefs.targetDeviceName} disconnected"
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

            // Re-verify connection state after debounce expires
            if (isTargetDeviceCurrentlyConnected(latestPrefs.targetDeviceAddress)) {
                _liveStatus.value = _liveStatus.value.copy(
                    isTargetBluetoothConnected = true,
                    activeDebounceRemainingSec = null,
                    lastEventMessage = "Signal recovered within debounce window"
                )
                updateNotification("${latestPrefs.targetDeviceName} Connected • Hotspot ON")
                return@launch
            }

            when (val result = hotspotController.disableHotspot()) {
                is HotspotController.HotspotResult.Success -> {
                    preferencesRepository.setWasEnabledByAutomation(false)
                    _liveStatus.value = _liveStatus.value.copy(
                        isHotspotActive = false,
                        activeDebounceRemainingSec = null,
                        manualOverrideProtected = false,
                        lastEventMessage = "Debounce elapsed → Hotspot turned OFF"
                    )
                    updateNotification("Waiting for ${latestPrefs.targetDeviceName} • Hotspot OFF")
                }
                is HotspotController.HotspotResult.PermissionRequired -> {
                    _liveStatus.value = _liveStatus.value.copy(
                        activeDebounceRemainingSec = null,
                        lastEventMessage = result.instructions
                    )
                }
                is HotspotController.HotspotResult.RestrictedError -> {
                    _liveStatus.value = _liveStatus.value.copy(
                        activeDebounceRemainingSec = null,
                        lastEventMessage = result.reason
                    )
                }
            }
        }
    }

    /**
     * Periodically polls `HotspotController.isHotspotEnabled()` every 3 seconds so if the user
     * manually toggles the Mobile Hotspot from Quick Settings while Bluetooth is disconnected,
     * the Manual Override Guard and UI state stay in sync.
     */
    private fun startPeriodicHotspotStateSync() {
        hotspotPollingJob?.cancel()
        hotspotPollingJob = lifecycleScope.launch {
            while (isActive) {
                val actualHotspotOn = hotspotController.isHotspotEnabled()
                val prefs = preferencesRepository.getSnapshot()
                val current = _liveStatus.value

                // Detect manual user turn-on while Bluetooth is disconnected
                if (actualHotspotOn && !current.isTargetBluetoothConnected && !prefs.wasEnabledByAutomation) {
                    _liveStatus.value = current.copy(
                        isHotspotActive = true,
                        manualOverrideProtected = true
                    )
                } else if (!actualHotspotOn && prefs.wasEnabledByAutomation) {
                    // User manually turned OFF the hotspot while it was running
                    preferencesRepository.setWasEnabledByAutomation(false)
                    _liveStatus.value = current.copy(
                        isHotspotActive = false,
                        manualOverrideProtected = false
                    )
                } else if (current.isHotspotActive != actualHotspotOn) {
                    _liveStatus.value = current.copy(isHotspotActive = actualHotspotOn)
                }
                delay(3_000L)
            }
        }
    }

    /**
     * Checks if the target MAC address is currently connected at the ACL / Profile level.
     * Uses `BluetoothDevice#isConnected` reflection (supported across API 29-35) plus GATT/Profile check.
     */
    @SuppressLint("MissingPermission")
    private fun isTargetDeviceCurrentlyConnected(targetMacAddress: String): Boolean {
        if (!hasBluetoothConnectPermission()) return false
        val adapter = bluetoothAdapter ?: return false
        if (!adapter.isEnabled) return false

        val bondedDevice = adapter.bondedDevices?.firstOrNull {
            it.address.equals(targetMacAddress, ignoreCase = true)
        } ?: return false

        // Method 1: Reflection on BluetoothDevice.isConnected() (reliable for classic A2DP/HFP/ACL)
        runCatching {
            val isConnectedMethod = bondedDevice.javaClass.getDeclaredMethod("isConnected")
            isConnectedMethod.isAccessible = true
            val connected = isConnectedMethod.invoke(bondedDevice) as? Boolean ?: false
            if (connected) return true
        }

        // Method 2: Check GATT / LE connected devices via BluetoothManager
        runCatching {
            val gattConnected = bluetoothManager
                ?.getConnectedDevices(BluetoothProfile.GATT)
                ?.any { it.address.equals(targetMacAddress, ignoreCase = true) } == true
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
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(
            this,
            bluetoothAclReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )
        isReceiverRegistered = true
    }

    private fun unregisterBluetoothReceiver() {
        if (!isReceiverRegistered) return
        runCatching { unregisterReceiver(bluetoothAclReceiver) }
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
