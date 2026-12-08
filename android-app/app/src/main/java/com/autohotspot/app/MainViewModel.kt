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
    SHIZUKU_PRIVILEGE,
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

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            refreshPermissionsAndBondedDevices()
        }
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

    val uiState: StateFlow<AutoHotspotUiState> = combine(
        preferencesRepository.preferencesFlow,
        BluetoothMonitorService.liveStatus,
        _pairedDevices,
        _missingRequirements,
        _isTestingHotspot
    ) { prefs, serviceStatus, paired, missing, isTesting ->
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
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuPermissionListener) }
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
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener) }
        super.onCleared()
    }

    fun refreshPermissionsAndBondedDevices() {
        checkMissingRequirements()
        loadBondedBluetoothDevices()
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

        val shizukuAuthorized = hotspotController.hasShizukuPermission()
        if ((SecurityValidator.isXiaomiHyperOsDevice() || hotspotController.isShizukuRunning()) && !shizukuAuthorized) {
            missing.add(MissingRequirement.SHIZUKU_PRIVILEGE)
        }

        if (!Settings.System.canWrite(appContext) && !shizukuAuthorized) {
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
