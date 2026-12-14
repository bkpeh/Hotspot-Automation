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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Foreground Service (`foregroundServiceType="connectedDevice"`) that monitors real-time
 * Bluetooth ACL + A2DP + Hands-Free HFP connection/disconnection broadcasts for the user's
 * selected target device and coordinates Mobile Hotspot toggling via [HotspotAccessibilityService].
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
        val activeEngine: String = "HotspotAccessibilityService",
        val lastEventMessage: String = "Ready",
        val stageTrace: List<String> = emptyList(),
        val logs: List<HotspotLogItem> = emptyList()
    )

    companion object {
        private const val TAG = "BluetoothMonitorService"
        private const val CHANNEL_ID = "autohotspot_monitor_channel"
        private const val NOTIFICATION_ID = 1001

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

        fun isManualInAppHotspotHold(): Boolean = manualInAppHotspotHold

        fun updateStatus(transform: LiveServiceStatus.() -> LiveServiceStatus) {
            _liveStatus.value = _liveStatus.value.transform()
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
    }

    private lateinit var preferencesRepository: PreferencesRepository
    private lateinit var hotspotController: HotspotController
    private var disconnectDebounceJob: Job? = null
    private var hotspotPollingJob: Job? = null
    private var isReceiverRegistered = false
    private var isUnlockReceiverRegistered = false
    private var lastAutoDisableErrorAtMs = 0L

    @Volatile
    private var pendingUnlockSyncTarget: Boolean? = null

    private val userUnlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_USER_PRESENT) return
            val pendingTarget = pendingUnlockSyncTarget ?: return
            pendingUnlockSyncTarget = null
            lastAutoDisableErrorAtMs = 0L
            appendLog(
                title = "Screen Unlocked — Syncing Hotspot",
                detail = "Retrying pending Hotspot ${if (pendingTarget) "ON" else "OFF"} immediately after unlock.",
                isError = false
            )
            lifecycleScope.launch {
                performInitialStateCheck()
            }
        }
    }

    private val bluetoothManager: BluetoothManager? by lazy {
        getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    }

    private val bluetoothAdapter: BluetoothAdapter? by lazy {
        bluetoothManager?.adapter
    }

    private val bluetoothConnectionReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action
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

                val isAddressMatch = eventAddress.equals(prefs.targetDeviceAddress, ignoreCase = true) ||
                    prefs.selectedDeviceAddresses.any { it.equals(eventAddress, ignoreCase = true) }
                val isSiblingMatch = prefs.targetDeviceName.isNotBlank() &&
                    eventDeviceName.equals(prefs.targetDeviceName, ignoreCase = true) &&
                    isAddressInBondedDevices(eventAddress)

                if (!isAddressMatch && !isSiblingMatch) {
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
                            handleTargetDeviceConnected(prefs)
                        } else if (profileState == BluetoothProfile.STATE_DISCONNECTED) {
                            if (!isTargetDeviceCurrentlyConnected(prefs.targetDeviceAddress, prefs.targetDeviceName)) {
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
        registerUserUnlockReceiver()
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
                promoteToForeground("Running Hotspot Accessibility FSM test...")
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
        unregisterBluetoothReceiver()
        unregisterUserUnlockReceiver()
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
        }.onFailure {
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
            updateNotification("Hotspot ${if (result.enabled) "ON" else "OFF"} (${result.engineUsed})")
        }
        recordDiagnosticResult(result, hotspotController.isHotspotEnabled())
    }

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

        val isCurrentlyConnected = isTargetDeviceCurrentlyConnected(
            targetMacAddress = prefs.targetDeviceAddress,
            targetDeviceName = prefs.targetDeviceName
        )
        if (isCurrentlyConnected) {
            handleTargetDeviceConnected(prefs)
        } else {
            if (currentHotspotOn && !manualInAppHotspotHold) {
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
                pendingUnlockSyncTarget = null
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
                pendingUnlockSyncTarget = true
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
                    pendingUnlockSyncTarget = null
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
                    pendingUnlockSyncTarget = false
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

    private fun registerUserUnlockReceiver() {
        if (isUnlockReceiverRegistered) return
        val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
        ContextCompat.registerReceiver(
            this,
            userUnlockReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )
        isUnlockReceiverRegistered = true
    }

    private fun unregisterUserUnlockReceiver() {
        if (!isUnlockReceiverRegistered) return
        runCatching { unregisterReceiver(userUnlockReceiver) }
        isUnlockReceiverRegistered = false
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
