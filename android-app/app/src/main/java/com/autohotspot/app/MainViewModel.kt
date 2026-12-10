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

data class PairedBluetoothDevice(
    val name: String,
    val address: String
)

enum class MissingRequirement {
    BLUETOOTH_CONNECT,
    POST_NOTIFICATIONS,
    HOTSPOT_ENGINE,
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
    val activeEngine: String = "HotspotAccessibilityService",
    val lastEventMessage: String = "Ready",
    val stageTrace: List<String> = emptyList(),
    val logs: List<BluetoothMonitorService.HotspotLogItem> = emptyList(),
    val isXiaomiHyperOs: Boolean = SecurityValidator.isXiaomiHyperOsDevice(),
    val isAndroid13OrNewer: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
    val isAccessibilityEnabled: Boolean = false,
    val fsmState: HotspotAccessibilityService.FsmState = HotspotAccessibilityService.FsmState.IDLE,
    val missingRequirements: List<MissingRequirement> = emptyList()
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext: Context = application.applicationContext
    private val preferencesRepository = PreferencesRepository(appContext)
    private val hotspotController = HotspotController(appContext)

    private val _pairedDevices = MutableStateFlow<List<PairedBluetoothDevice>>(emptyList())
    private val _missingRequirements = MutableStateFlow<List<MissingRequirement>>(emptyList())
    private val _isTestingHotspot = MutableStateFlow(false)
    private val _statusRefreshTick = MutableStateFlow(0)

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
        HotspotAccessibilityService.fsmStateFlow,
        _statusRefreshTick
    ) { testing, fsmState, _ ->
        Pair(testing, fsmState)
    }

    val uiState: StateFlow<AutoHotspotUiState> = combine(
        preferencesRepository.preferencesFlow,
        BluetoothMonitorService.liveStatus,
        _pairedDevices,
        _missingRequirements,
        engineAuxFlow
    ) { prefs, serviceStatus, paired, missing, (isTesting, fsmState) ->
        val actualHotspotOn = hotspotController.isHotspotEnabled()
        val accessibilityReady = HotspotAccessibilityService.isAccessibilityServiceEnabled(appContext)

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
            logs = serviceStatus.logs,
            isXiaomiHyperOs = SecurityValidator.isXiaomiHyperOsDevice(),
            isAndroid13OrNewer = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            isAccessibilityEnabled = accessibilityReady,
            fsmState = fsmState,
            missingRequirements = missing
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AutoHotspotUiState()
    )

    init {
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
        super.onCleared()
    }

    fun refreshPermissionsAndBondedDevices() {
        _statusRefreshTick.value += 1
        loadBondedBluetoothDevices()
        checkMissingRequirements()
    }

    private fun checkMissingRequirements() {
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

        val accessibilityReady = HotspotAccessibilityService.isAccessibilityServiceEnabled(appContext)
        if (!accessibilityReady) {
            missing.add(MissingRequirement.HOTSPOT_ENGINE)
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

    fun toggleHotspotNow() {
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
                    val btConnectedNow = BluetoothMonitorService.liveStatus.value.isTargetBluetoothConnected
                    if (result.enabled && !btConnectedNow) {
                        BluetoothMonitorService.setManualInAppHotspotHold(true)
                        preferencesRepository.setWasEnabledByAutomation(false)
                    } else {
                        BluetoothMonitorService.setManualInAppHotspotHold(false)
                        preferencesRepository.setWasEnabledByAutomation(result.enabled)
                    }
                } else {
                    checkMissingRequirements()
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

    /**
     * Runs the 5-part Internal Self-Test Suite and logs the results to the Activity & Error Logs.
     */
    fun runInternalSelfTests() {
        viewModelScope.launch {
            val report = withContext(Dispatchers.Default) {
                HotspotAccessibilityService.runInternalSelfTestSuite()
            }
            report.results.asReversed().forEach { tc ->
                BluetoothMonitorService.appendLog(
                    title = if (tc.passed) "PASS: ${tc.name}" else "FAIL: ${tc.name}",
                    detail = tc.detail,
                    isError = !tc.passed
                )
            }
            BluetoothMonitorService.appendLog(
                title = "Internal Self-Test: ${report.passedCount}/${report.totalCount} Passed",
                detail = if (report.allPassed) {
                    "Play Protect clean, BluetoothTriggerService & 5-state Accessibility FSM verified"
                } else {
                    "One or more internal checks failed"
                },
                isError = !report.allPassed
            )
        }
    }

    fun clearLogs() {
        BluetoothMonitorService.clearLogs()
    }

    fun setAutomationEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setAutomationEnabled(enabled)
            if (enabled) {
                BluetoothMonitorService.setManualInAppHotspotHold(false)
                BluetoothTriggerService.start(appContext)
                BluetoothMonitorService.start(appContext)
                BluetoothMonitorService.appendLog(
                    title = "Auto-Hotspot Enabled",
                    detail = "BluetoothTriggerService listening for ACTION_ACL_CONNECTED / DISCONNECTED",
                    isError = false
                )
            } else {
                BluetoothTriggerService.stop(appContext)
                BluetoothMonitorService.stop(appContext)
                BluetoothMonitorService.appendLog(
                    title = "Auto-Hotspot Paused",
                    detail = "Background Bluetooth trigger stopped",
                    isError = false
                )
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

            BluetoothMonitorService.appendLog(
                title = "Target Device Selected",
                detail = "${device.name} (${device.address})",
                isError = false
            )

            val snapshot = preferencesRepository.getSnapshot()
            if (snapshot.isAutomationEnabled) {
                BluetoothTriggerService.start(appContext)
                val refreshIntent = Intent(appContext, BluetoothMonitorService::class.java).apply {
                    action = BluetoothMonitorService.ACTION_REFRESH_TARGET
                    setPackage(appContext.packageName)
                }
                ContextCompat.startForegroundService(appContext, refreshIntent)
            }
        }
    }
}
