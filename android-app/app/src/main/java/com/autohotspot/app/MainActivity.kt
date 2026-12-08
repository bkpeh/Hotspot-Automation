package com.autohotspot.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle

// Explicit semantic status color codes:
// Connected / ON  -> Green (#16A34A)
// Disconnected / OFF -> Red (#DC2626)
val StatusGreen = Color(0xFF16A34A)
val StatusGreenContainer = Color(0xFFDCFCE7)
val StatusRed = Color(0xFFDC2626)
val StatusRedContainer = Color(0xFFFEE2E2)

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            AutoHotspotMaterial3Theme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val lifecycleOwner = LocalLifecycleOwner.current

                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            viewModel.refreshPermissionsAndBondedDevices()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                AutoHotspotScreen(
                    uiState = uiState,
                    onToggleAutomation = viewModel::setAutomationEnabled,
                    onSelectDevice = viewModel::selectTargetDevice,
                    onRefreshDevices = viewModel::refreshPermissionsAndBondedDevices,
                    onRequestShizuku = viewModel::requestShizukuAuthorization,
                    onTestHotspotNow = viewModel::testHotspotToggleNow,
                    onDismissBanner = viewModel::dismissSetupBanner
                )
            }
        }
    }
}

@Composable
fun AutoHotspotMaterial3Theme(
    darkTheme: Boolean = androidx.compose.foundation.isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        else -> lightColorScheme()
    }
    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoHotspotScreen(
    uiState: AutoHotspotUiState,
    onToggleAutomation: (Boolean) -> Unit,
    onSelectDevice: (PairedBluetoothDevice) -> Unit,
    onRefreshDevices: () -> Unit,
    onRequestShizuku: () -> Unit,
    onTestHotspotNow: () -> Unit,
    onDismissBanner: () -> Unit
) {
    val context = LocalContext.current
    var isDeviceSheetOpen by remember { mutableStateOf(false) }

    val runtimePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        onRefreshDevices()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "AutoHotspot",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        StatusBadge(isActive = uiState.isAutomationEnabled)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // Conditional Setup Banner: Appears when runtime permissions or Xiaomi HyperOS Tethering Engine is missing
            val showConditionalBanner = uiState.missingRequirements.isNotEmpty() && !uiState.isSetupBannerDismissed
            AnimatedVisibility(
                visible = showConditionalBanner,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                val primaryMissing = uiState.missingRequirements.firstOrNull()
                if (primaryMissing != null) {
                    ConditionalSetupBanner(
                        missingRequirement = primaryMissing,
                        totalMissingCount = uiState.missingRequirements.size,
                        isShizukuRunning = uiState.isShizukuRunning,
                        isXiaomiHyperOs = uiState.isXiaomiHyperOs,
                        onFixRequirement = {
                            handlePermissionFixAction(
                                context = context,
                                requirement = primaryMissing,
                                isShizukuRunning = uiState.isShizukuRunning,
                                onRequestShizuku = onRequestShizuku,
                                onRequestRuntimePermissions = { perms ->
                                    runtimePermissionLauncher.launch(perms)
                                }
                            )
                        },
                        onEnableAccessibilityToggler = {
                            openAccessibilitySettings(context)
                        },
                        onAuthorizeOrOpenShizuku = {
                            if (uiState.isShizukuRunning) {
                                onRequestShizuku()
                            } else {
                                openShizukuOrWriteSettings(context)
                            }
                        },
                        onOpenXiaomiAutostart = {
                            openXiaomiBackgroundPopupAndAutostartSettings(context)
                        },
                        onDismiss = onDismissBanner
                    )
                }
            }

            // Primary Control Card: Master switch to enable or disable the automation service
            PrimaryControlCard(
                isEnabled = uiState.isAutomationEnabled,
                hasSelectedDevice = uiState.targetDeviceAddress.isNotBlank(),
                onToggle = onToggleAutomation
            )

            // Target Device Selector: Opens ModalBottomSheet of paired Bluetooth devices
            TargetDeviceSelectorCard(
                selectedDeviceName = uiState.targetDeviceName,
                selectedDeviceAddress = uiState.targetDeviceAddress,
                onClick = {
                    onRefreshDevices()
                    isDeviceSheetOpen = true
                }
            )

            // Live Status Card: 2-row status readout + One-Tap Diagnostic Test + Stage Trace Log
            LiveStatusCard(
                targetDeviceName = uiState.targetDeviceName,
                isBluetoothConnected = uiState.isTargetBluetoothConnected,
                isHotspotOn = uiState.isHotspotActive,
                isTestingHotspot = uiState.isTestingHotspot,
                isShizukuAuthorized = uiState.isShizukuAuthorized,
                isAccessibilityEnabled = uiState.isAccessibilityHelperEnabled,
                debounceRemainingSec = uiState.activeDebounceRemainingSec,
                manualOverrideProtected = uiState.manualOverrideProtected,
                debounceConfiguredSec = uiState.disconnectDebounceSeconds,
                lastEventMessage = uiState.lastEventMessage,
                stageTrace = uiState.stageTrace,
                onTestHotspotNow = onTestHotspotNow,
                onOpenAccessibilitySettings = { openAccessibilitySettings(context) },
                onOpenHotspotSettings = { HotspotAccessibilityService.launchTetherSettingsScreen(context) }
            )
        }
    }

    if (isDeviceSheetOpen) {
        PairedDeviceBottomSheet(
            pairedDevices = uiState.pairedDevices,
            selectedAddress = uiState.targetDeviceAddress,
            onSelectDevice = { device ->
                onSelectDevice(device)
                isDeviceSheetOpen = false
            },
            onRefresh = onRefreshDevices,
            onDismiss = { isDeviceSheetOpen = false }
        )
    }
}

@Composable
private fun StatusBadge(isActive: Boolean) {
    val containerColor = if (isActive) StatusGreenContainer else StatusRedContainer
    val contentColor = if (isActive) StatusGreen else StatusRed

    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(8.dp)
    ) {
        Text(
            text = if (isActive) "Active" else "Paused",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun PrimaryControlCard(
    isEnabled: Boolean,
    hasSelectedDevice: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isEnabled) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggle(!isEnabled) }
                .padding(horizontal = 24.dp, vertical = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "Hotspot Automation",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = when {
                        !hasSelectedDevice -> "Select your Tesla or vehicle Bluetooth below to start"
                        isEnabled -> "Monitoring ACL, A2DP & Hands-Free profiles in background"
                        else -> "Service paused — hotspot will not toggle automatically"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Switch(
                checked = isEnabled,
                onCheckedChange = onToggle
            )
        }
    }
}

@Composable
private fun TargetDeviceSelectorCard(
    selectedDeviceName: String,
    selectedDeviceAddress: String,
    onClick: () -> Unit
) {
    val hasSelection = selectedDeviceAddress.isNotBlank()

    OutlinedCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Bluetooth,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Target Bluetooth Device",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = if (hasSelection) selectedDeviceName else "Choose a paired device",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (hasSelection) {
                        Text(
                            text = selectedDeviceAddress,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Icon(
                imageVector = Icons.Outlined.KeyboardArrowDown,
                contentDescription = "Select device",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LiveStatusCard(
    targetDeviceName: String,
    isBluetoothConnected: Boolean,
    isHotspotOn: Boolean,
    isTestingHotspot: Boolean,
    isShizukuAuthorized: Boolean,
    isAccessibilityEnabled: Boolean,
    debounceRemainingSec: Int?,
    manualOverrideProtected: Boolean,
    debounceConfiguredSec: Long,
    lastEventMessage: String,
    stageTrace: List<String>,
    onTestHotspotNow: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenHotspotSettings: () -> Unit
) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "Live Status",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val engineBadge = when {
                        isShizukuAuthorized -> "Engine: Shizuku UID 2000 Ready"
                        isAccessibilityEnabled -> "Engine: Xiaomi Auto-Toggler Ready"
                        else -> "Engine: Direct Reflection (Setup Recommended)"
                    }
                    Text(
                        text = engineBadge,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isShizukuAuthorized || isAccessibilityEnabled) StatusGreen else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Button(
                    onClick = onTestHotspotNow,
                    enabled = !isTestingHotspot,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = when {
                            isTestingHotspot -> "Toggling..."
                            isHotspotOn -> "Test Turn OFF"
                            else -> "Test Hotspot ON"
                        },
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }

            // Row 1: Target Bluetooth Device (Connected = Green #16A34A / Disconnected = Red #DC2626)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Bluetooth,
                        contentDescription = null,
                        tint = if (isBluetoothConnected) StatusGreen else StatusRed,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = "Target Bluetooth Device",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        if (targetDeviceName.isNotBlank()) {
                            Text(
                                text = targetDeviceName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Text(
                    text = if (isBluetoothConnected) "Connected" else "Disconnected",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isBluetoothConnected) StatusGreen else StatusRed
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            // Row 2: Mobile Hotspot (ON = Green #16A34A / OFF = Red #DC2626)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WifiTethering,
                        contentDescription = null,
                        tint = if (isHotspotOn) StatusGreen else StatusRed,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = "Mobile Hotspot",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        val subLabel = when {
                            debounceRemainingSec != null -> "Turning OFF in ${debounceRemainingSec}s (debounce)"
                            manualOverrideProtected -> "Manual override guard active"
                            else -> "${debounceConfiguredSec}s disconnect debounce enabled"
                        }
                        Text(
                            text = subLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Text(
                    text = if (isHotspotOn) "ON" else "OFF",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isHotspotOn) StatusGreen else StatusRed
                )
            }

            if (lastEventMessage.isNotBlank()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                Text(
                    text = lastEventMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Stage-by-Stage Hardware Verification Trace (shows exact stage results on Xiaomi 13 Ultra)
            if (stageTrace.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "5-Stage Hardware Verification Trace:",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        stageTrace.forEach { line ->
                            Text(
                                text = "• $line",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (!isShizukuAuthorized && !isAccessibilityEnabled) {
                            Spacer(modifier = Modifier.height(6.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = onOpenAccessibilitySettings,
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text(
                                        text = "1-Tap: Enable Xiaomi Auto-Toggler",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                                OutlinedButton(
                                    onClick = onOpenHotspotSettings,
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text(
                                        text = "Open Hotspot Settings",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConditionalSetupBanner(
    missingRequirement: MissingRequirement,
    totalMissingCount: Int,
    isShizukuRunning: Boolean,
    isXiaomiHyperOs: Boolean,
    onFixRequirement: () -> Unit,
    onEnableAccessibilityToggler: () -> Unit,
    onAuthorizeOrOpenShizuku: () -> Unit,
    onOpenXiaomiAutostart: () -> Unit,
    onDismiss: () -> Unit
) {
    val (title, description, buttonLabel) = when (missingRequirement) {
        MissingRequirement.BLUETOOTH_CONNECT -> Triple(
            "Bluetooth Permission Required",
            "Grant Nearby Devices (BLUETOOTH_CONNECT) permission so AutoHotspot can detect your Tesla or vehicle Bluetooth connection.",
            "Grant Bluetooth Access"
        )
        MissingRequirement.POST_NOTIFICATIONS -> Triple(
            "Notification Permission Required",
            "Android 13+ requires notification permission to display the persistent Foreground Service indicator.",
            "Allow Notifications"
        )
        MissingRequirement.XIAOMI_HYPEROS_ENGINE -> Triple(
            if (isXiaomiHyperOs) "Xiaomi 13 Ultra (HyperOS): Enable Hotspot Engine" else "Enable Android 14/15 Hotspot Engine",
            "Xiaomi HyperOS blocks unprivileged apps from toggling the hotspot directly (Error 14: TETHER_PRIVILEGED). " +
                "Choose ONE option below:\n" +
                "• Option 1 (No PC / No Shizuku): Tap 'Enable Xiaomi Auto-Toggler' → turn on 'AutoHotspot Xiaomi HyperOS Helper' in Downloaded Apps / Accessibility.\n" +
                "• Option 2 (Shizuku): If you run Shizuku via Wireless Debugging, tap 'Authorize Shizuku'.",
            "Enable Xiaomi Auto-Toggler (No PC)"
        )
        MissingRequirement.WRITE_SETTINGS -> Triple(
            "Modify System Settings Required",
            "AutoHotspot needs 'Modify system settings' (WRITE_SETTINGS) privilege to toggle the Wi-Fi Hotspot programmatically.",
            "Open System Settings"
        )
        MissingRequirement.BATTERY_OPTIMIZATION -> Triple(
            "Unrestricted Battery Recommended",
            "Exempt AutoHotspot from battery optimization so Xiaomi HyperOS / Android Doze does not suspend Bluetooth monitoring.",
            "Allow Unrestricted Battery"
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.78f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Text(
                        text = if (totalMissingCount > 1) "$title (+${totalMissingCount - 1} more)" else title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Dismiss setup warning",
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (missingRequirement == MissingRequirement.XIAOMI_HYPEROS_ENGINE) {
                    Button(
                        onClick = onEnableAccessibilityToggler,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = "Enable Xiaomi Auto-Toggler (No PC)")
                    }

                    OutlinedButton(
                        onClick = onAuthorizeOrOpenShizuku,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = if (isShizukuRunning) "Authorize Shizuku Now" else "Use Shizuku (Optional)"
                        )
                    }
                } else {
                    Button(
                        onClick = onFixRequirement,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = buttonLabel)
                    }
                }

                if (isXiaomiHyperOs) {
                    OutlinedButton(
                        onClick = onOpenXiaomiAutostart,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(text = "Xiaomi Background Pop-ups")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PairedDeviceBottomSheet(
    pairedDevices: List<PairedBluetoothDevice>,
    selectedAddress: String,
    onSelectDevice: (PairedBluetoothDevice) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Select Paired Bluetooth Device",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "For Tesla: Select your main Tesla vehicle audio/phone entry (not the 'S...C' BLE key)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "Refresh paired devices"
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (pairedDevices.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "No Paired Bluetooth Devices Found",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "Pair your Tesla or car stereo in Android Bluetooth Settings first, and ensure Nearby Devices permission is granted.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(
                        items = pairedDevices,
                        key = { it.address }
                    ) { device ->
                        val isSelected = device.address.equals(selectedAddress, ignoreCase = true)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onSelectDevice(device) }
                                .padding(horizontal = 12.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = device.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                )
                                Text(
                                    text = device.address,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            RadioButton(
                                selected = isSelected,
                                onClick = { onSelectDevice(device) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("BatteryLife")
private fun handlePermissionFixAction(
    context: Context,
    requirement: MissingRequirement,
    isShizukuRunning: Boolean,
    onRequestShizuku: () -> Unit,
    onRequestRuntimePermissions: (Array<String>) -> Unit
) {
    when (requirement) {
        MissingRequirement.BLUETOOTH_CONNECT -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                onRequestRuntimePermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT))
            }
        }
        MissingRequirement.POST_NOTIFICATIONS -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                onRequestRuntimePermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            }
        }
        MissingRequirement.XIAOMI_HYPEROS_ENGINE -> {
            if (isShizukuRunning) {
                onRequestShizuku()
            } else {
                openAccessibilitySettings(context)
            }
        }
        MissingRequirement.WRITE_SETTINGS -> {
            val intent = Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
        MissingRequirement.BATTERY_OPTIMIZATION -> {
            val intent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}

private fun openAccessibilitySettings(context: Context) {
    runCatching {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

private fun openShizukuOrWriteSettings(context: Context) {
    val shizukuLaunch = context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
    if (shizukuLaunch != null) {
        shizukuLaunch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(shizukuLaunch)
    } else {
        val intent = Intent(
            Settings.ACTION_MANAGE_WRITE_SETTINGS,
            Uri.parse("package:${context.packageName}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

/**
 * Opens Xiaomi HyperOS / MIUI Security Center App Permissions Editor ("Display pop-up windows while
 * running in the background" + Autostart).
 */
private fun openXiaomiBackgroundPopupAndAutostartSettings(context: Context) {
    val miuiPermIntent = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
        setClassName(
            "com.miui.securitycenter",
            "com.miui.permcenter.permissions.PermissionsEditorActivity"
        )
        putExtra("extra_pkgname", context.packageName)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    if (runCatching { context.startActivity(miuiPermIntent); true }.getOrDefault(false)) {
        return
    }

    val autostartIntent = Intent().apply {
        component = ComponentName(
            "com.miui.securitycenter",
            "com.miui.permcenter.autostart.AutoStartManagementActivity"
        )
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    if (runCatching { context.startActivity(autostartIntent); true }.getOrDefault(false)) {
        return
    }

    val fallbackIntent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:${context.packageName}")
    ).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(fallbackIntent)
}
