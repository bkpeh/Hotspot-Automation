package com.autohotspot.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

data class PairedBluetoothDevice(
    val name: String,
    val address: String
)

enum class MissingRequirement {
    BLUETOOTH_CONNECT,
    POST_NOTIFICATIONS,
    WRITE_SETTINGS,
    BATTERY_OPTIMIZATION
}

data class AutoHotspotUiState(
    val isAutomationEnabled: Boolean = false,
    val targetDeviceName: String = "",
    val targetDeviceAddress: String = "",
    val disconnectDebounceSeconds: Long = 5L,
    val pairedDevices: List<PairedBluetoothDevice> = emptyList(),
    val isTargetBluetoothConnected: Boolean = false,
    val isHotspotActive: Boolean = false,
    val isTestingHotspot: Boolean = false,
    val activeDebounceRemainingSec: Int? = null,
    val manualOverrideProtected: Boolean = false,
    val activeEngine: String = "Idle",
    val lastEventMessage: String = "Ready",
    val stageTrace: List<String> = emptyList(),
    val isXiaomiHyperOs: Boolean = SecurityValidator.isXiaomiHyperOsDevice(),
    val isBuiltInAdbPaired: Boolean = false,
    val isBuiltInDaemonActive: Boolean = false,
    val pairingState: WirelessPairingService.PairingUiState = WirelessPairingService.PairingUiState.Idle,
    val isShizukuInstalled: Boolean = false,
    val isShizukuRunning: Boolean = false,
    val isShizukuAuthorized: Boolean = false,
    val missingRequirements: List<MissingRequirement> = emptyList(),
    val isSetupBannerDismissed: Boolean = false
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext: Context = application.applicationContext
    private val preferencesRepository = PreferencesRepository(appContext)
    private val hotspotController = HotspotController(appContext)

    private val _pairedDevices = MutableStateFlow<List<PairedBluetoothDevice>>(emptyList())
    private val _missingRequirements = MutableStateFlow<List<MissingRequirement>>(emptyList())
    private val _isTestingHotspot = MutableStateFlow(false)
    private val _isBuiltInDaemonActive = MutableStateFlow(false)
    private val _statusRefreshTick = MutableStateFlow(0)

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        _statusRefreshTick.value += 1
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            refreshPermissionsAndBondedDevices()
        }
    }

    private val shizukuBinderReceivedListener = Shizuku.OnBinderReceivedListener {
        _statusRefreshTick.value += 1
        refreshPermissionsAndBondedDevices()
    }

    private val shizukuBinderDeadListener = Shizuku.OnBinderDeadListener {
        _statusRefreshTick.value += 1
        refreshPermissionsAndBondedDevices()
    }

    private val bondStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action
            if (!SecurityValidator.isTrustedBluetoothSystemAction(action)) return
            when (action) {
                BluetoothDevice.ACTION_BOND_STATE_CHANGED,
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    loadBondedBluetoothDevices()
                }
            }
        }
    }

    private val engineAuxFlow = combine(
        _isTestingHotspot,
        _isBuiltInDaemonActive,
        WirelessPairingService.state,
        _statusRefreshTick
    ) { testing, daemonActive, pairingState, _ ->
        Triple(testing, daemonActive, pairingState)
    }

    val uiState: StateFlow<AutoHotspotUiState> = combine(
        preferencesRepository.preferencesFlow,
        BluetoothMonitorService.liveStatus,
        _pairedDevices,
        _missingRequirements,
        engineAuxFlow
    ) { prefs, serviceStatus, paired, missing, (isTesting, daemonActive, pairingState) ->
        val actualHotspotOn = hotspotController.isHotspotEnabled()

        AutoHotspotUiState(
            isAutomationEnabled = prefs.isAutomationEnabled,
            targetDeviceName = prefs.targetDeviceName,
            targetDeviceAddress = prefs.targetDeviceAddress,
            disconnectDebounceSeconds = prefs.disconnectDebounceSeconds,
            pairedDevices = paired,
            isTargetBluetoothConnected = serviceStatus.isTargetBluetoothConnected,
            isHotspotActive = actualHotspotOn,
            isTestingHotspot = isTesting,
            activeDebounceRemainingSec = serviceStatus.activeDebounceRemainingSec,
            manualOverrideProtected = serviceStatus.manualOverrideProtected,
            activeEngine = serviceStatus.activeEngine,
            lastEventMessage = serviceStatus.lastEventMessage,
            stageTrace = serviceStatus.stageTrace,
            isXiaomiHyperOs = SecurityValidator.isXiaomiHyperOsDevice(),
            isBuiltInAdbPaired = prefs.isBuiltInAdbPaired,
            isBuiltInDaemonActive = daemonActive,
            pairingState = pairingState,
            isShizukuInstalled = hotspotController.isShizukuInstalled(),
            isShizukuRunning = hotspotController.isShizukuRunning(),
            isShizukuAuthorized = hotspotController.hasShizukuPermission(),
            missingRequirements = missing,
            isSetupBannerDismissed = prefs.setupBannerDismissed
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AutoHotspotUiState()
    )

    init {
        runCatching {
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderReceivedListener)
            Shizuku.addBinderDeadListener(shizukuBinderDeadListener)
        }
        viewModelScope.launch {
            WirelessPairingService.state.collect { state ->
                if (state is WirelessPairingService.PairingUiState.Success) {
                    refreshBuiltInDaemonStatus()
                }
            }
        }
        refreshPermissionsAndBondedDevices()
        registerBondStateReceiver()
    }

    private fun registerBondStateReceiver() {
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(
            appContext,
            bondStateReceiver,
            filter,
            Manifest.permission.BLUETOOTH,
            null,
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    override fun onCleared() {
        runCatching { appContext.unregisterReceiver(bondStateReceiver) }
        runCatching {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
            Shizuku.removeBinderReceivedListener(shizukuBinderReceivedListener)
            Shizuku.removeBinderDeadListener(shizukuBinderDeadListener)
        }
        super.onCleared()
    }

    fun refreshPermissionsAndBondedDevices() {
        _statusRefreshTick.value += 1
        loadBondedBluetoothDevices()
        refreshBuiltInDaemonStatus()
    }

    private fun refreshBuiltInDaemonStatus() {
        viewModelScope.launch {
            val alive = withContext(Dispatchers.IO) {
                BuiltInAdbManager.isDaemonAliveBlocking(appContext)
            }
            _isBuiltInDaemonActive.value = alive
            if (alive) {
                BluetoothMonitorService.dismissRebootReminder(appContext)
            }
            checkMissingRequirements(builtInActive = alive)
        }
    }

    private fun checkMissingRequirements(builtInActive: Boolean = _isBuiltInDaemonActive.value) {
        val missing = mutableListOf<MissingRequirement>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val hasBtConnect = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasBtConnect) {
                missing.add(MissingRequirement.BLUETOOTH_CONNECT)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasNotif = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasNotif) {
                missing.add(MissingRequirement.POST_NOTIFICATIONS)
            }
        }

        val hasPrivilegedEngine = builtInActive || hotspotController.hasShizukuPermission()
        if (!Settings.System.canWrite(appContext) && !hasPrivilegedEngine) {
            missing.add(MissingRequirement.WRITE_SETTINGS)
        }

        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (powerManager != null && !powerManager.isIgnoringBatteryOptimizations(appContext.packageName)) {
            missing.add(MissingRequirement.BATTERY_OPTIMIZATION)
        }

        _missingRequirements.value = missing
    }

    @SuppressLint("MissingPermission")
    fun loadBondedBluetoothDevices() {
        val hasBtPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        if (!hasBtPermission) {
            _pairedDevices.value = emptyList()
            return
        }

        val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val bonded = bluetoothManager?.adapter?.bondedDevices.orEmpty()
            .filter { SecurityValidator.isValidMacAddress(it.address) }
            .map { device ->
                PairedBluetoothDevice(
                    name = SecurityValidator.sanitizeDeviceName(device.name),
                    address = device.address.trim().uppercase()
                )
            }
            .sortedBy { it.name.lowercase() }

        _pairedDevices.value = bonded
    }

    fun startWirelessPairing() {
        WirelessPairingService.startPairing(appContext)
    }

    fun reconnectBuiltInEngine() {
        WirelessPairingService.connectAndStartDaemon(appContext)
    }

    fun cancelWirelessPairing() {
        WirelessPairingService.cancelPairing(appContext)
    }

    fun requestShizukuAuthorization() {
        hotspotController.requestShizukuPermission()
    }

    fun testHotspotToggleNow() {
        if (_isTestingHotspot.value) return
        viewModelScope.launch {
            _isTestingHotspot.value = true
            try {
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
                } else {
                    preferencesRepository.setSetupBannerDismissed(false)
                    refreshBuiltInDaemonStatus()
                }

                BluetoothMonitorService.recordDiagnosticResult(
                    result = result,
                    currentHotspotOn = hotspotController.isHotspotEnabled()
                )
            } finally {
                _isTestingHotspot.value = false
            }
        }
    }

    fun setAutomationEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setAutomationEnabled(enabled)
            if (enabled) {
                BluetoothMonitorService.start(appContext)
            } else {
                BluetoothMonitorService.stop(appContext)
            }
        }
    }

    fun selectTargetDevice(device: PairedBluetoothDevice) {
        viewModelScope.launch {
            val saved = preferencesRepository.setTargetDevice(
                name = device.name,
                macAddress = device.address
            )
            if (!saved) return@launch

            val snapshot = preferencesRepository.getSnapshot()
            if (snapshot.isAutomationEnabled) {
                val refreshIntent = Intent(appContext, BluetoothMonitorService::class.java).apply {
                    action = BluetoothMonitorService.ACTION_REFRESH_TARGET
                    setPackage(appContext.packageName)
                }
                ContextCompat.startForegroundService(appContext, refreshIntent)
            }
        }
    }

    fun setDisconnectDebounceSeconds(seconds: Long) {
        viewModelScope.launch {
            preferencesRepository.setDisconnectDebounceSeconds(seconds)
        }
    }

    fun dismissSetupBanner() {
        viewModelScope.launch {
            preferencesRepository.setSetupBannerDismissed(true)
        }
    }
}
