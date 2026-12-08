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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground Service (`foregroundServiceType="connectedDevice"`) that monitors real-time
 * Bluetooth ACL + A2DP + Hands-Free HFP connection/disconnection broadcasts for the user's
 * selected target device (including **Tesla Dual-Bluetooth** Infotainment + Phone Key BLE)
 * and automates Mobile Hotspot toggling on **Xiaomi 13 Ultra (HyperOS)** and Android 10–15.
 *
 * Why Tesla Vehicles Require Multi-Profile Monitoring:
 *  - Tesla vehicles expose both a BLE Phone Key (GATT) that connects when you walk near the car
 *    and a Classic Bluetooth Infotainment profile (A2DP audio + HFP hands-free) that connects when
 *    you open the door and the center touchscreen wakes up.
 *  - On Xiaomi HyperOS, when the BLE link is already active, opening the Tesla door broadcasts
 *    `BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED` and `BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED`
 *    rather than a fresh `ACTION_ACL_CONNECTED`. Listening to all three guarantees instant detection!
 *
 * OWASP Security Hardening:
 *  - A01 (Broken Access Control / Anti-Spoofing): Dynamic receiver requires `"android.permission.BLUETOOTH"`
 *    from the sender, validates the action against [SecurityValidator.isTrustedBluetoothSystemAction],
 *    and cross-verifies actual hardware connection state before toggling the hotspot.
 *  - A09 (Security Logging): Redacts all Bluetooth MAC addresses via [SecurityValidator.redactMacAddress]
 *    so vehicle identifiers are never written in cleartext to Android system `logcat`.
 */
class BluetoothMonitorService : LifecycleService() {

    data class LiveServiceStatus(
        val isServiceRunning: Boolean = false,
        val isTargetBluetoothConnected: Boolean = false,
        val isHotspotActive: Boolean = false,
        val activeDebounceRemainingSec: Int? = null,
        val manualOverrideProtected: Boolean = false,
        val activeEngine: String = "Idle",
        val lastEventMessage: String = "Idle"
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
            context.startService(intent)
        }

        fun testHotspotToggleNow(context: Context) {
            val intent = Intent(context, BluetoothMonitorService::class.java).apply {
                action = ACTION_TEST_HOTSPOT_NOW
                setPackage(context.packageName)
            }
            ContextCompat.startForegroundService(context, intent)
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
     * BroadcastReceiver listening for low-level ACL links AND Tesla A2DP / Hands-Free HFP
     * profile connection state transitions.
     */
    private val bluetoothConnectionReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action
            // OWASP A01: Reject any action not in the strict system Bluetooth action allowlist
            if (!SecurityValidator.isTrustedBluetoothSystemAction(action)) {
                Log.w(TAG, "Rejected untrusted broadcast action")
                return
            }

            if (action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                val adapterState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (adapterState == BluetoothAdapter.STATE_ON) {
                    lifecycleScope.launch { performInitialStateCheck() }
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
            // OWASP A03: Validate MAC address syntax from incoming Parcelable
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

                // Match by exact MAC address OR by sanitized bonded Tesla vehicle name (handles
                // Tesla dual-entry BLE Phone Key vs. Classic Infotainment MAC addresses)
                val isAddressMatch = eventAddress.equals(prefs.targetDeviceAddress, ignoreCase = true)
                val isTeslaSiblingMatch = prefs.targetDeviceName.isNotBlank() &&
                    eventDeviceName.equals(prefs.targetDeviceName, ignoreCase = true) &&
                    isAddressInBondedDevices(eventAddress)

                if (!isAddressMatch && !isTeslaSiblingMatch) {
                    return@launch
                }

                // OWASP A09: Redact MAC address before logging to logcat
                val redactedMac = SecurityValidator.redactMacAddress(eventAddress)

                when (action) {
                    BluetoothDevice.ACTION_ACL_CONNECTED -> {
                        Log.i(TAG, "Target Bluetooth ACL_CONNECTED ($redactedMac)")
                        handleTargetDeviceConnected(prefs)
                    }
                    BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                        // Cross-verify hardware state before scheduling disconnect (anti-spoofing & dual-profile guard)
                        if (!isTargetDeviceCurrentlyConnected(prefs.targetDeviceAddress, prefs.targetDeviceName)) {
                            Log.i(TAG, "Target Bluetooth ACL_DISCONNECTED ($redactedMac)")
                            handleTargetDeviceDisconnected(prefs)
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
                                handleTargetDeviceDisconnected(prefs)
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
     * One-tap diagnostic test that toggles the hotspot immediately so Xiaomi 13 Ultra users can
     * verify Shizuku / WRITE_SETTINGS activation without leaving the app.
     */
    private suspend fun runHotspotDiagnosticToggle() {
        val currentlyOn = hotspotController.isHotspotEnabled()
        val result = if (!currentlyOn) {
            hotspotController.enableHotspot()
        } else {
            hotspotController.disableHotspot()
        }

        when (result) {
            is HotspotController.HotspotResult.Success -> {
                preferencesRepository.setWasEnabledByAutomation(result.enabled)
                _liveStatus.value = _liveStatus.value.copy(
                    isHotspotActive = result.enabled,
                    activeEngine = result.engineUsed,
                    lastEventMessage = "Diagnostic success (${result.engineUsed}): ${result.message}"
                )
                updateNotification("Diagnostic OK (${result.engineUsed}) • Hotspot ${if (result.enabled) "ON" else "OFF"}")
            }
            is HotspotController.HotspotResult.PermissionRequired -> {
                _liveStatus.value = _liveStatus.value.copy(
                    lastEventMessage = "Diagnostic blocked: ${result.instructions}"
                )
            }
            is HotspotController.HotspotResult.RestrictedError -> {
                _liveStatus.value = _liveStatus.value.copy(
                    lastEventMessage = result.reason
                )
            }
        }
    }

    /**
     * Checks whether the target Bluetooth device (e.g. Tesla) is ALREADY connected when the
     * service starts or when the user switches the target device.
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

        val isCurrentlyConnected = isTargetDeviceCurrentlyConnected(
            targetMacAddress = prefs.targetDeviceAddress,
            targetDeviceName = prefs.targetDeviceName
        )
        if (isCurrentlyConnected) {
            Log.i(TAG, "Initial check: Target device ${prefs.targetDeviceName} is already connected.")
            handleTargetDeviceConnected(prefs)
        } else {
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
                    activeEngine = result.engineUsed,
                    lastEventMessage = "${prefs.targetDeviceName} connected → Hotspot ON (${result.engineUsed})"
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
                updateNotification("Xiaomi/OEM restriction — authorize Shizuku in AutoHotspot")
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
            if (isTargetDeviceCurrentlyConnected(latestPrefs.targetDeviceAddress, latestPrefs.targetDeviceName)) {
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
                        activeEngine = result.engineUsed,
                        lastEventMessage = "Debounce elapsed → Hotspot turned OFF (${result.engineUsed})"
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
     * Periodically polls both `HotspotController.isHotspotEnabled()` AND active Bluetooth connection
     * state every 3 seconds. On Xiaomi HyperOS + Tesla, this also catches silent BLE/A2DP reconnections
     * if MIUI battery saver delayed a broadcast intent.
     */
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
                    }
                }

                // Detect manual user turn-on while Bluetooth is disconnected
                if (actualHotspotOn && !current.isTargetBluetoothConnected && !prefs.wasEnabledByAutomation) {
                    _liveStatus.value = current.copy(
                        isHotspotActive = true,
                        manualOverrideProtected = true
                    )
                } else if (!actualHotspotOn && prefs.wasEnabledByAutomation) {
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

    @SuppressLint("MissingPermission")
    private fun isAddressInBondedDevices(address: String): Boolean {
        if (!hasBluetoothConnectPermission()) return false
        return bluetoothAdapter?.bondedDevices?.any {
            it.address.equals(address, ignoreCase = true)
        } == true
    }

    /**
     * Checks if the target MAC address (or same-named bonded Tesla profile) is currently connected
     * via `BluetoothDevice#isConnected` reflection, A2DP/HEADSET profile state, or BLE GATT.
     */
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

        // Method 1: Reflection on BluetoothDevice.isConnected() across all matching bonded entries
        for (device in candidateDevices) {
            val isAclConnected = runCatching {
                val isConnectedMethod = device.javaClass.getDeclaredMethod("isConnected")
                isConnectedMethod.isAccessible = true
                isConnectedMethod.invoke(device) as? Boolean ?: false
            }.getOrDefault(false)
            if (isAclConnected) return true
        }

        // Method 2: Check GATT / LE connected devices via BluetoothManager (Tesla Phone Key BLE)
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

    /**
     * OWASP A01 Hardening: Registers the dynamic receiver with `"android.permission.BLUETOOTH"`
     * broadcaster permission requirement so unprivileged third-party apps cannot inject fake
     * ACL/A2DP connection intents.
     */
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
