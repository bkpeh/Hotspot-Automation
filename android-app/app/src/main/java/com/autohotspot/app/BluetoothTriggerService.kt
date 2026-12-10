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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Trigger Engine (`BluetoothTriggerService`):
 *  - Android 14+ compliant `ForegroundService` (`foregroundServiceType="connectedDevice"`).
 *  - Dynamically registers a [BroadcastReceiver] for `BluetoothDevice.ACTION_ACL_CONNECTED`
 *    and `BluetoothDevice.ACTION_ACL_DISCONNECTED` (plus adapter state transitions).
 *  - Reads persisted selected device MAC addresses and connect/disconnect toggle preferences
 *    from [PreferencesRepository] (`SharedPreferences` + Jetpack `DataStore`).
 *  - Triggers [HotspotAccessibilityService] (`TARGET_ON` / `TARGET_OFF`) and [HotspotController]
 *    when the selected Bluetooth device connects or disconnects.
 */
class BluetoothTriggerService : LifecycleService() {

    companion object {
        private const val TAG = "BluetoothTriggerService"
        private const val CHANNEL_ID = "autohotspot_trigger_channel"
        private const val NOTIFICATION_ID = 1005

        const val ACTION_START_TRIGGER = "com.autohotspot.app.action.START_TRIGGER_SERVICE"
        const val ACTION_STOP_TRIGGER = "com.autohotspot.app.action.STOP_TRIGGER_SERVICE"
        const val ACTION_REFRESH_PREFS = "com.autohotspot.app.action.REFRESH_TRIGGER_PREFS"

        fun start(context: Context) {
            val intent = Intent(context, BluetoothTriggerService::class.java).apply {
                action = ACTION_START_TRIGGER
                setPackage(context.packageName)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, BluetoothTriggerService::class.java).apply {
                action = ACTION_STOP_TRIGGER
                setPackage(context.packageName)
            }
            runCatching { context.startService(intent) }
        }
    }

    private lateinit var preferencesRepository: PreferencesRepository
    private lateinit var hotspotController: HotspotController
    private var isReceiverRegistered = false
    private var disconnectDebounceJob: Job? = null

    private val bluetoothManager: BluetoothManager? by lazy {
        getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    }

    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        bluetoothManager?.adapter
    }

    /**
     * Dynamic BroadcastReceiver registered for `BluetoothDevice.ACTION_ACL_CONNECTED`
     * and `BluetoothDevice.ACTION_ACL_DISCONNECTED`.
     */
    private val aclBroadcastReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action ?: return
            if (action != BluetoothDevice.ACTION_ACL_CONNECTED &&
                action != BluetoothDevice.ACTION_ACL_DISCONNECTED &&
                action != BluetoothAdapter.ACTION_STATE_CHANGED
            ) {
                return
            }

            // Fast synchronous read from SharedPreferences backed by PreferencesRepository
            val snapshotPrefs = preferencesRepository.getSharedPrefsSnapshot()
            if (!snapshotPrefs.isAutomationEnabled) {
                return
            }

            if (action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                val adapterState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if ((adapterState == BluetoothAdapter.STATE_TURNING_OFF ||
                        adapterState == BluetoothAdapter.STATE_OFF) &&
                    snapshotPrefs.disableOnDisconnect
                ) {
                    lifecycleScope.launch {
                        handleBluetoothAclDisconnected(snapshotPrefs)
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

            val macAddress = device?.address?.trim()?.uppercase() ?: return
            if (!SecurityValidator.isValidMacAddress(macAddress)) {
                return
            }

            val isSelectedDevice = snapshotPrefs.selectedDeviceAddresses.any {
                it.equals(macAddress, ignoreCase = true)
            } || macAddress.equals(snapshotPrefs.targetDeviceAddress, ignoreCase = true)

            if (!isSelectedDevice) {
                return
            }

            val redactedMac = SecurityValidator.redactMacAddress(macAddress)

            when (action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    Log.i(TAG, "ACTION_ACL_CONNECTED matched selected MAC ($redactedMac)")
                    if (snapshotPrefs.enableOnConnect) {
                        lifecycleScope.launch {
                            handleBluetoothAclConnected(snapshotPrefs)
                        }
                    }
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    Log.i(TAG, "ACTION_ACL_DISCONNECTED matched selected MAC ($redactedMac)")
                    if (snapshotPrefs.disableOnDisconnect) {
                        lifecycleScope.launch {
                            handleBluetoothAclDisconnected(snapshotPrefs)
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
        registerDynamicAclReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)

        when (intent?.action) {
            ACTION_STOP_TRIGGER -> {
                disconnectDebounceJob?.cancel()
                unregisterDynamicAclReceiver()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_TRIGGER, ACTION_REFRESH_PREFS, null -> {
                promoteToConnectedDeviceForeground("Monitoring Bluetooth ACL_CONNECTED / ACL_DISCONNECTED")
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        disconnectDebounceJob?.cancel()
        unregisterDynamicAclReceiver()
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? {
        return super.onBind(intent)
    }

    /**
     * Dynamically registers [aclBroadcastReceiver] for `ACTION_ACL_CONNECTED`
     * and `ACTION_ACL_DISCONNECTED`.
     */
    private fun registerDynamicAclReceiver() {
        if (isReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(
            this,
            aclBroadcastReceiver,
            filter,
            Manifest.permission.BLUETOOTH,
            null,
            ContextCompat.RECEIVER_EXPORTED
        )
        isReceiverRegistered = true
    }

    private fun unregisterDynamicAclReceiver() {
        if (!isReceiverRegistered) return
        runCatching { unregisterReceiver(aclBroadcastReceiver) }
        isReceiverRegistered = false
    }

    /**
     * Promotes to foreground with `ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE`
     * for Android 14+ (API 34+) compliance.
     */
    private fun promoteToConnectedDeviceForeground(statusText: String) {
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
        }.onFailure {
            runCatching { startForeground(NOTIFICATION_ID, notification) }
        }
    }

    private suspend fun handleBluetoothAclConnected(prefs: AutoHotspotPreferences) {
        disconnectDebounceJob?.cancel()
        disconnectDebounceJob = null
        BluetoothMonitorService.setManualInAppHotspotHold(false)

        val result = withContext(Dispatchers.IO) {
            hotspotController.enableHotspot(forceUserTest = false)
        }

        BluetoothMonitorService.recordDiagnosticResult(
            result = result,
            currentHotspotOn = hotspotController.isHotspotEnabled()
        )
        updateNotification("${prefs.targetDeviceName.ifBlank { "Bluetooth" }} Connected • Hotspot ON")
    }

    private suspend fun handleBluetoothAclDisconnected(prefs: AutoHotspotPreferences) {
        disconnectDebounceJob?.cancel()
        val debounceSec = prefs.disconnectDebounceSeconds.coerceAtLeast(1L)

        disconnectDebounceJob = lifecycleScope.launch {
            delay(debounceSec * 1_000L)
            if (isAnySelectedDeviceStillConnected(prefs)) {
                return@launch
            }

            val result = withContext(Dispatchers.IO) {
                hotspotController.disableHotspot(forceUserTest = false)
            }

            BluetoothMonitorService.recordDiagnosticResult(
                result = result,
                currentHotspotOn = hotspotController.isHotspotEnabled()
            )
            updateNotification("Waiting for ${prefs.targetDeviceName.ifBlank { "Bluetooth" }} • Hotspot OFF")
        }
    }

    @SuppressLint("MissingPermission")
    private fun isAnySelectedDeviceStillConnected(prefs: AutoHotspotPreferences): Boolean {
        if (!hasBluetoothConnectPermission()) return false
        val adapter = bluetoothAdapter ?: return false
        if (!adapter.isEnabled) return false

        val selectedMacs = prefs.selectedDeviceAddresses
        val matchingDevices = adapter.bondedDevices.orEmpty().filter { device ->
            selectedMacs.any { it.equals(device.address, ignoreCase = true) } ||
                device.address.equals(prefs.targetDeviceAddress, ignoreCase = true)
        }

        for (device in matchingDevices) {
            val connected = runCatching {
                val method = device.javaClass.getDeclaredMethod("isConnected")
                method.isAccessible = true
                method.invoke(device) as? Boolean ?: false
            }.getOrDefault(false)
            if (connected) return true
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

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AutoHotspot Bluetooth Trigger Engine",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Monitors Bluetooth ACL_CONNECTED / ACL_DISCONNECTED events"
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
            .setContentTitle("AutoHotspot Trigger Active")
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
