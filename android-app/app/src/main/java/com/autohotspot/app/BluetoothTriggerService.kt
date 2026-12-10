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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 1. Trigger Engine (`BluetoothTriggerService`):
 *  - Single authoritative Android 14+ compliant `ForegroundService` (`foregroundServiceType="connectedDevice"`).
 *  - Dynamically registers a [BroadcastReceiver] for `BluetoothDevice.ACTION_ACL_CONNECTED`
 *    and `BluetoothDevice.ACTION_ACL_DISCONNECTED` (plus A2DP/HFP profile & Bluetooth adapter state changes).
 *  - Persists & reads selected device MAC addresses and connect/disconnect toggle preferences via
 *    [PreferencesRepository] (`SharedPreferences` + Jetpack `DataStore`).
 *  - Coordinates [HotspotAccessibilityService] (`TARGET_ON` / `TARGET_OFF`) with 5-second disconnect
 *    debounce and 3-second background state sync so Hotspot always turns OFF when Bluetooth disconnects.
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

        fun refreshTarget(context: Context) {
            val intent = Intent(context, BluetoothTriggerService::class.java).apply {
                action = ACTION_REFRESH_PREFS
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
    private var periodicSyncJob: Job? = null
    private var lastAutoDisableErrorAtMs = 0L

    private val bluetoothManager: BluetoothManager? by lazy {
        getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    }

    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        bluetoothManager?.adapter
    }

    /**
     * Dynamic BroadcastReceiver registered for `BluetoothDevice.ACTION_ACL_CONNECTED`,
     * `BluetoothDevice.ACTION_ACL_DISCONNECTED`, A2DP/HFP profile transitions, and Adapter OFF.
     */
    private val aclBroadcastReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action ?: return
            if (!SecurityValidator.isTrustedBluetoothSystemAction(action)) {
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
                            if (prefs.isAutomationEnabled && prefs.disableOnDisconnect) {
                                BluetoothMonitorService.setManualInAppHotspotHold(false)
                                handleBluetoothAclDisconnected(prefs)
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

            val macAddress = device?.address?.trim()?.uppercase() ?: return
            if (!SecurityValidator.isValidMacAddress(macAddress)) {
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
                if (!prefs.isAutomationEnabled || prefs.targetDeviceAddress.isBlank()) {
                    return@launch
                }

                val isSelectedMac = prefs.selectedDeviceAddresses.any {
                    it.equals(macAddress, ignoreCase = true)
                } || macAddress.equals(prefs.targetDeviceAddress, ignoreCase = true)

                val isSiblingMatch = prefs.targetDeviceName.isNotBlank() &&
                    eventDeviceName.equals(prefs.targetDeviceName, ignoreCase = true) &&
                    isAddressInBondedDevices(macAddress)

                if (!isSelectedMac && !isSiblingMatch) {
                    return@launch
                }

                val redactedMac = SecurityValidator.redactMacAddress(macAddress)

                when (action) {
                    BluetoothDevice.ACTION_ACL_CONNECTED -> {
                        Log.i(TAG, "ACTION_ACL_CONNECTED matched selected MAC ($redactedMac)")
                        if (prefs.enableOnConnect) {
                            handleBluetoothAclConnected(prefs)
                        }
                    }
                    BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                        Log.i(TAG, "ACTION_ACL_DISCONNECTED matched selected MAC ($redactedMac)")
                        if (prefs.disableOnDisconnect && !isAnySelectedDeviceStillConnected(prefs)) {
                            handleBluetoothAclDisconnected(prefs)
                        }
                    }
                    BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
                    BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                        val profileState = intent.getIntExtra(
                            BluetoothProfile.EXTRA_STATE,
                            BluetoothProfile.STATE_DISCONNECTED
                        )
                        if (profileState == BluetoothProfile.STATE_CONNECTED && prefs.enableOnConnect) {
                            handleBluetoothAclConnected(prefs)
                        } else if (profileState == BluetoothProfile.STATE_DISCONNECTED &&
                            prefs.disableOnDisconnect &&
                            !isAnySelectedDeviceStillConnected(prefs)
                        ) {
                            handleBluetoothAclDisconnected(prefs)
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
        startPeriodicStateSync()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)

        when (intent?.action) {
            ACTION_STOP_TRIGGER -> {
                disconnectDebounceJob?.cancel()
                periodicSyncJob?.cancel()
                unregisterDynamicAclReceiver()
                BluetoothMonitorService.updateStatus {
                    copy(
                        isServiceRunning = false,
                        activeDebounceRemainingSec = null,
                        lastEventMessage = "Automation paused"
                    )
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START_TRIGGER, ACTION_REFRESH_PREFS, null -> {
                promoteToConnectedDeviceForeground("Monitoring Bluetooth ACL_CONNECTED / ACL_DISCONNECTED")
                lifecycleScope.launch {
                    performInitialStateCheck()
                }
            }
        }

        return START_STICKY
    }

    override fun onDestroy() {
        disconnectDebounceJob?.cancel()
        periodicSyncJob?.cancel()
        unregisterDynamicAclReceiver()
        BluetoothMonitorService.updateStatus {
            copy(
                isServiceRunning = false,
                activeDebounceRemainingSec = null
            )
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? {
        return super.onBind(intent)
    }

    private fun registerDynamicAclReceiver() {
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
            BluetoothMonitorService.updateStatus { copy(isServiceRunning = true) }
        }.onFailure {
            runCatching { startForeground(NOTIFICATION_ID, notification) }
        }
    }

    private suspend fun performInitialStateCheck() {
        val prefs = preferencesRepository.getSnapshot()
        val currentHotspotOn = hotspotController.isHotspotEnabled()

        if (!prefs.isAutomationEnabled || prefs.targetDeviceAddress.isBlank()) {
            BluetoothMonitorService.updateStatus {
                copy(
                    isServiceRunning = prefs.isAutomationEnabled,
                    isTargetBluetoothConnected = false,
                    isHotspotActive = currentHotspotOn,
                    lastEventMessage = "Select a target Bluetooth device to begin"
                )
            }
            return
        }

        val connectedNow = isAnySelectedDeviceStillConnected(prefs)
        if (connectedNow) {
            if (prefs.enableOnConnect) {
                handleBluetoothAclConnected(prefs)
            }
        } else {
            if (currentHotspotOn && prefs.disableOnDisconnect && !BluetoothMonitorService.isManualInAppHotspotHold()) {
                handleBluetoothAclDisconnected(prefs)
            } else {
                BluetoothMonitorService.updateStatus {
                    copy(
                        isTargetBluetoothConnected = false,
                        isHotspotActive = currentHotspotOn,
                        manualOverrideProtected = currentHotspotOn && BluetoothMonitorService.isManualInAppHotspotHold(),
                        lastEventMessage = "Listening for ${prefs.targetDeviceName}"
                    )
                }
                updateNotification("Waiting for ${prefs.targetDeviceName} • Hotspot ${if (currentHotspotOn) "ON" else "OFF"}")
            }
        }
    }

    private suspend fun handleBluetoothAclConnected(prefs: AutoHotspotPreferences) {
        disconnectDebounceJob?.cancel()
        disconnectDebounceJob = null
        BluetoothMonitorService.setManualInAppHotspotHold(false)
        lastAutoDisableErrorAtMs = 0L

        val deviceLabel = prefs.targetDeviceName.ifBlank { "Bluetooth" }
        val wasAlreadyOn = hotspotController.isHotspotEnabled()
        if (wasAlreadyOn) {
            preferencesRepository.setWasEnabledByAutomation(true)
            BluetoothMonitorService.updateStatus {
                copy(
                    isTargetBluetoothConnected = true,
                    isHotspotActive = true,
                    activeDebounceRemainingSec = null,
                    manualOverrideProtected = false,
                    lastEventMessage = "$deviceLabel connected (Hotspot already ON)"
                )
            }
            updateNotification("$deviceLabel Connected • Hotspot ON")
            return
        }

        val result = withContext(Dispatchers.IO) {
            hotspotController.enableHotspot(forceUserTest = false)
        }

        BluetoothMonitorService.updateStatus {
            copy(
                isTargetBluetoothConnected = true,
                activeDebounceRemainingSec = null,
                manualOverrideProtected = false
            )
        }
        if (result is HotspotController.HotspotResult.Success) {
            preferencesRepository.setWasEnabledByAutomation(result.enabled)
            updateNotification("$deviceLabel Connected • Hotspot ON")
        } else {
            updateNotification("Setup required to enable Hotspot")
        }

        BluetoothMonitorService.recordDiagnosticResult(
            result = result,
            currentHotspotOn = hotspotController.isHotspotEnabled()
        )
    }

    private suspend fun handleBluetoothAclDisconnected(prefs: AutoHotspotPreferences) {
        disconnectDebounceJob?.cancel()
        val deviceLabel = prefs.targetDeviceName.ifBlank { "Bluetooth" }
        val isHotspotOn = hotspotController.isHotspotEnabled()

        BluetoothMonitorService.updateStatus {
            copy(
                isTargetBluetoothConnected = false,
                isHotspotActive = isHotspotOn
            )
        }

        if (!isHotspotOn) {
            preferencesRepository.setWasEnabledByAutomation(false)
            BluetoothMonitorService.setManualInAppHotspotHold(false)
            BluetoothMonitorService.updateStatus {
                copy(
                    activeDebounceRemainingSec = null,
                    manualOverrideProtected = false,
                    lastEventMessage = "$deviceLabel disconnected (Hotspot already OFF)"
                )
            }
            BluetoothMonitorService.appendLog(
                title = "$deviceLabel Disconnected",
                detail = "Hotspot is already OFF",
                isError = false
            )
            updateNotification("Waiting for $deviceLabel • Hotspot OFF")
            return
        }

        val debounceSec = prefs.disconnectDebounceSeconds.coerceAtLeast(1L).toInt()
        disconnectDebounceJob = lifecycleScope.launch {
            for (remaining in debounceSec downTo 1) {
                BluetoothMonitorService.updateStatus {
                    copy(
                        activeDebounceRemainingSec = remaining,
                        lastEventMessage = "Disconnected — turning Hotspot OFF in ${remaining}s..."
                    )
                }
                updateNotification("Disconnecting: Hotspot OFF in ${remaining}s...")
                delay(1_000L)
            }

            if (isAnySelectedDeviceStillConnected(prefs)) {
                BluetoothMonitorService.updateStatus {
                    copy(
                        isTargetBluetoothConnected = true,
                        activeDebounceRemainingSec = null,
                        lastEventMessage = "Signal recovered within debounce window"
                    )
                }
                updateNotification("$deviceLabel Connected • Hotspot ON")
                return@launch
            }

            val result = withContext(Dispatchers.IO) {
                hotspotController.disableHotspot(forceUserTest = false)
            }

            if (result is HotspotController.HotspotResult.Success) {
                lastAutoDisableErrorAtMs = 0L
                preferencesRepository.setWasEnabledByAutomation(false)
                BluetoothMonitorService.updateStatus {
                    copy(
                        isHotspotActive = false,
                        activeDebounceRemainingSec = null,
                        manualOverrideProtected = false
                    )
                }
                updateNotification("Waiting for $deviceLabel • Hotspot OFF")
            } else {
                lastAutoDisableErrorAtMs = System.currentTimeMillis()
                BluetoothMonitorService.updateStatus {
                    copy(activeDebounceRemainingSec = null)
                }
            }

            BluetoothMonitorService.recordDiagnosticResult(
                result = result,
                currentHotspotOn = hotspotController.isHotspotEnabled()
            )
        }
    }

    private fun startPeriodicStateSync() {
        periodicSyncJob?.cancel()
        periodicSyncJob = lifecycleScope.launch {
            while (isActive) {
                val actualHotspotOn = hotspotController.isHotspotEnabled()
                val prefs = preferencesRepository.getSnapshot()
                val current = BluetoothMonitorService.liveStatus.value

                if (prefs.isAutomationEnabled && prefs.targetDeviceAddress.isNotBlank()) {
                    val actualBtConnected = isAnySelectedDeviceStillConnected(prefs)
                    if (actualBtConnected && !current.isTargetBluetoothConnected && prefs.enableOnConnect) {
                        handleBluetoothAclConnected(prefs)
                        delay(3_000L)
                        continue
                    } else if (
                        !actualBtConnected &&
                        prefs.disableOnDisconnect &&
                        disconnectDebounceJob?.isActive != true &&
                        (current.isTargetBluetoothConnected || (
                            actualHotspotOn &&
                                !BluetoothMonitorService.isManualInAppHotspotHold() &&
                                System.currentTimeMillis() - lastAutoDisableErrorAtMs > 60_000L
                            ))
                    ) {
                        handleBluetoothAclDisconnected(prefs)
                        delay(3_000L)
                        continue
                    }
                }

                if (!actualHotspotOn) {
                    BluetoothMonitorService.setManualInAppHotspotHold(false)
                    lastAutoDisableErrorAtMs = 0L
                    if (prefs.wasEnabledByAutomation) {
                        preferencesRepository.setWasEnabledByAutomation(false)
                    }
                    if (current.isHotspotActive || current.manualOverrideProtected) {
                        BluetoothMonitorService.updateStatus {
                            copy(
                                isHotspotActive = false,
                                manualOverrideProtected = false
                            )
                        }
                    }
                } else if (current.isHotspotActive != actualHotspotOn) {
                    BluetoothMonitorService.updateStatus { copy(isHotspotActive = actualHotspotOn) }
                }

                delay(3_000L)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun isAddressInBondedDevices(address: String): Boolean {
        if (!hasBluetoothConnectPermission()) return false
        return bluetoothAdapter?.bondedDevices?.any {
            it.address.equals(address, ignoreCase = true)
        } == true
    }

    @SuppressLint("MissingPermission")
    private fun isAnySelectedDeviceStillConnected(prefs: AutoHotspotPreferences): Boolean {
        if (!hasBluetoothConnectPermission()) return false
        val adapter = bluetoothAdapter ?: return false
        if (!adapter.isEnabled) return false

        val selectedMacs = prefs.selectedDeviceAddresses
        val matchingDevices = adapter.bondedDevices.orEmpty().filter { device ->
            selectedMacs.any { it.equals(device.address, ignoreCase = true) } ||
                device.address.equals(prefs.targetDeviceAddress, ignoreCase = true) ||
                (prefs.targetDeviceName.isNotBlank() &&
                    SecurityValidator.sanitizeDeviceName(device.name)
                        .equals(prefs.targetDeviceName, ignoreCase = true))
        }

        if (matchingDevices.isEmpty()) return false

        for (device in matchingDevices) {
            val connected = runCatching {
                val method = device.javaClass.getDeclaredMethod("isConnected")
                method.isAccessible = true
                method.invoke(device) as? Boolean ?: false
            }.getOrDefault(false)
            if (connected) return true
        }

        runCatching {
            val gattConnected = bluetoothManager
                ?.getConnectedDevices(BluetoothProfile.GATT)
                ?.any { gattDevice ->
                    matchingDevices.any { it.address.equals(gattDevice.address, ignoreCase = true) }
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
