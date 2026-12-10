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
    val isAutomationEnabled: Boolean = true,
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
    val isWirelessDebuggingSupported: Boolean = WirelessSecureGrantHelper.isWirelessDebuggingSupported(),
    val isAccessibilityEnabled: Boolean = false,
    val isBankSafeModeActive: Boolean = false,
    val isGrantingBankSafe: Boolean = false,
    val bankSafeStatusMessage: String = "",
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
    private val _isGrantingBankSafe = MutableStateFlow(false)
    private val _bankSafeStatusMessage = MutableStateFlow("")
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

    private data class EngineAuxState(
        val isTesting: Boolean,
        val fsmState: HotspotAccessibilityService.FsmState,
        val isGrantingBankSafe: Boolean,
        val bankSafeStatusMessage: String
    )

    private val engineAuxFlow = combine(
        _isTestingHotspot,
        HotspotAccessibilityService.fsmStateFlow,
        _isGrantingBankSafe,
        _bankSafeStatusMessage,
        _statusRefreshTick
    ) { testing, fsmState, grantingBankSafe, bankSafeMsg, _ ->
        EngineAuxState(
            isTesting = testing,
            fsmState = fsmState,
            isGrantingBankSafe = grantingBankSafe,
            bankSafeStatusMessage = bankSafeMsg
        )
    }

    val uiState: StateFlow<AutoHotspotUiState> = combine(
        preferencesRepository.preferencesFlow,
        BluetoothMonitorService.liveStatus,
        _pairedDevices,
        _missingRequirements,
        engineAuxFlow
    ) { prefs, serviceStatus, paired, missing, aux ->
        val actualHotspotOn = hotspotController.isHotspotEnabled()
        val bankSafeActive = JustInTimeAccessibilityManager.hasWriteSecureSettings(appContext)
        val accessibilityReady = bankSafeActive ||
            HotspotAccessibilityService.isAccessibilityServiceEnabled(appContext)

        AutoHotspotUiState(
            isAutomationEnabled = prefs.isAutomationEnabled,
            targetDeviceName = prefs.targetDeviceName,
            targetDeviceAddress = prefs.targetDeviceAddress,
            disconnectDebounceSeconds = prefs.disconnectDebounceSeconds,
            pairedDevices = paired,
            isTargetBluetoothConnected = serviceStatus.isTargetBluetoothConnected,
            isHotspotActive = actualHotspotOn,
            isTestingHotspot = aux.isTesting,
            activeDebounceRemainingSec = serviceStatus.activeDebounceRemainingSec,
            manualOverrideProtected = serviceStatus.manualOverrideProtected,
            activeEngine = serviceStatus.activeEngine,
            lastEventMessage = serviceStatus.lastEventMessage,
            stageTrace = serviceStatus.stageTrace,
            logs = serviceStatus.logs,
            isXiaomiHyperOs = SecurityValidator.isXiaomiHyperOsDevice(),
            isAndroid13OrNewer = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            isWirelessDebuggingSupported = WirelessSecureGrantHelper.isWirelessDebuggingSupported(),
            isAccessibilityEnabled = accessibilityReady,
            isBankSafeModeActive = bankSafeActive,
            isGrantingBankSafe = aux.isGrantingBankSafe,
            bankSafeStatusMessage = aux.bankSafeStatusMessage,
            fsmState = aux.fsmState,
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
        JustInTimeAccessibilityManager.ensureDisabledWhileIdle(appContext)
        _statusRefreshTick.value += 1
        loadBondedBluetoothDevices()
        checkMissingRequirements()
        ensureAutomationRunning()
    }

    private fun ensureAutomationRunning() {
        val hasBtPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        if (!hasBtPermission) return

        viewModelScope.launch {
            val snapshot = preferencesRepository.getSnapshot()
            if (snapshot.targetDeviceAddress.isNotBlank() &&
                !BluetoothMonitorService.liveStatus.value.isServiceRunning
            ) {
                preferencesRepository.setAutomationEnabled(true)
                runCatching { BluetoothTriggerService.start(appContext) }
            }
        }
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

        val accessibilityReady = JustInTimeAccessibilityManager.hasWriteSecureSettings(appContext) ||
            HotspotAccessibilityService.isAccessibilityServiceEnabled(appContext)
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

    fun clearBankSafeStatusMessage() {
        _bankSafeStatusMessage.value = ""
    }

    fun grantBankSafeViaWirelessDebugging(
        pairPort: String,
        pairCode: String,
        connectPort: String,
        onSuccess: () -> Unit
    ) {
        if (_isGrantingBankSafe.value) return
        viewModelScope.launch {
            _isGrantingBankSafe.value = true
            _bankSafeStatusMessage.value = "Pairing locally on 127.0.0.1..."
            try {
                val result = WirelessSecureGrantHelper.grantWriteSecureSettings(
                    context = appContext,
                    pairingPortInput = pairPort,
                    pairingCodeInput = pairCode,
                    optionalConnectPortInput = connectPort
                )
                _bankSafeStatusMessage.value = result.message
                BluetoothMonitorService.appendLog(
                    title = if (result.success) "Bank-Safe Mode Enabled" else "Bank-Safe Setup Failed",
                    detail = result.message,
                    isError = !result.success
                )
                if (result.success) {
                    refreshPermissionsAndBondedDevices()
                    onSuccess()
                }
            } finally {
                _isGrantingBankSafe.value = false
            }
        }
    }

    fun pauseAccessibilityForBanking() {
        val paused = JustInTimeAccessibilityManager.disableImmediately(appContext)
        BluetoothMonitorService.appendLog(
            title = if (paused) "Accessibility Paused (Bank Mode)" else "Accessibility Already OFF",
            detail = if (paused) {
                "Disabled for banking apps. Re-enable in Setup Step 2 when done."
            } else {
                "Accessibility service is already inactive."
            },
            isError = false
        )
        refreshPermissionsAndBondedDevices()
    }

    fun setAutomationEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setAutomationEnabled(enabled)
            if (enabled) {
                BluetoothMonitorService.setManualInAppHotspotHold(false)
                BluetoothTriggerService.start(appContext)
                BluetoothMonitorService.appendLog(
                    title = "Auto-Hotspot Enabled",
                    detail = "BluetoothTriggerService listening for ACTION_ACL_CONNECTED / DISCONNECTED",
                    isError = false
                )
            } else {
                BluetoothTriggerService.stop(appContext)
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

            preferencesRepository.setAutomationEnabled(true)
            runCatching { BluetoothTriggerService.refreshTarget(appContext) }
        }
    }
}
