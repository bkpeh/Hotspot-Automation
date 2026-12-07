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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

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
    val activeDebounceRemainingSec: Int? = null,
    val manualOverrideProtected: Boolean = false,
    val lastEventMessage: String = "Ready",
    val missingRequirements: List<MissingRequirement> = emptyList(),
    val isSetupBannerDismissed: Boolean = false
)

/**
 * Clean MVVM ViewModel coordinating:
 *  - Automatic real-time detection of newly paired/unpaired Bluetooth devices via
 *    `BluetoothDevice.ACTION_BOND_STATE_CHANGED` & `BluetoothAdapter.ACTION_STATE_CHANGED`
 *  - Paired Bluetooth devices list (`BluetoothAdapter.bondedDevices`)
 *  - Persistent user preferences via [PreferencesRepository]
 *  - Live connection & hotspot telemetry from [BluetoothMonitorService]
 *  - Runtime permission & system setting diagnostics (`BLUETOOTH_CONNECT`, `POST_NOTIFICATIONS`,
 *    `WRITE_SETTINGS`, and Battery Optimization exemption)
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext: Context = application.applicationContext
    private val preferencesRepository = PreferencesRepository(appContext)
    private val hotspotController = HotspotController(appContext)

    private val _pairedDevices = MutableStateFlow<List<PairedBluetoothDevice>>(emptyList())
    private val _missingRequirements = MutableStateFlow<List<MissingRequirement>>(emptyList())

    /**
     * Automatically detects when a new Bluetooth device is paired/unpaired (`ACTION_BOND_STATE_CHANGED`)
     * or when the Bluetooth radio is toggled (`ACTION_STATE_CHANGED`), updating `_pairedDevices`
     * immediately without requiring the user to tap the manual refresh icon.
     */
    private val bondStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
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
        _missingRequirements
    ) { prefs, serviceStatus, paired, missing ->
        val actualHotspotOn = if (serviceStatus.isServiceRunning) {
            serviceStatus.isHotspotActive
        } else {
            hotspotController.isHotspotEnabled()
        }

        AutoHotspotUiState(
            isAutomationEnabled = prefs.isAutomationEnabled,
            targetDeviceName = prefs.targetDeviceName,
            targetDeviceAddress = prefs.targetDeviceAddress,
            disconnectDebounceSeconds = prefs.disconnectDebounceSeconds,
            pairedDevices = paired,
            isTargetBluetoothConnected = serviceStatus.isTargetBluetoothConnected,
            isHotspotActive = actualHotspotOn,
            activeDebounceRemainingSec = serviceStatus.activeDebounceRemainingSec,
            manualOverrideProtected = serviceStatus.manualOverrideProtected,
            lastEventMessage = serviceStatus.lastEventMessage,
            missingRequirements = missing,
            isSetupBannerDismissed = prefs.setupBannerDismissed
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
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    override fun onCleared() {
        runCatching { appContext.unregisterReceiver(bondStateReceiver) }
        super.onCleared()
    }

    /**
     * Refreshes runtime permission status and bonded Bluetooth devices whenever the Activity
     * resumes or permissions are granted.
     */
    fun refreshPermissionsAndBondedDevices() {
        checkMissingRequirements()
        loadBondedBluetoothDevices()
    }

    private fun checkMissingRequirements() {
        val missing = mutableListOf<MissingRequirement>()

        // 1. BLUETOOTH_CONNECT (Required on Android 12 / API 31+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val hasBtConnect = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasBtConnect) {
                missing.add(MissingRequirement.BLUETOOTH_CONNECT)
            }
        }

        // 2. POST_NOTIFICATIONS (Required on Android 13 / API 33+ for Foreground Service notification)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasNotif = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasNotif) {
                missing.add(MissingRequirement.POST_NOTIFICATIONS)
            }
        }

        // 3. WRITE_SETTINGS (Required for ConnectivityManager / TetheringManager reflection)
        if (!Settings.System.canWrite(appContext)) {
            missing.add(MissingRequirement.WRITE_SETTINGS)
        }

        // 4. Battery Optimization Exemption (Ensures Foreground Service isn't killed by OEM Doze)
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
            .map { device ->
                PairedBluetoothDevice(
                    name = device.name?.takeIf { it.isNotBlank() } ?: "Unknown Bluetooth Device",
                    address = device.address
                )
            }
            .sortedBy { it.name.lowercase() }

        _pairedDevices.value = bonded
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
            preferencesRepository.setTargetDevice(
                name = device.name,
                macAddress = device.address
            )
            val snapshot = preferencesRepository.getSnapshot()
            if (snapshot.isAutomationEnabled) {
                val refreshIntent = Intent(appContext, BluetoothMonitorService::class.java).apply {
                    action = BluetoothMonitorService.ACTION_REFRESH_TARGET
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

    fun restoreSetupBanner() {
        viewModelScope.launch {
            preferencesRepository.setSetupBannerDismissed(false)
        }
    }
}
