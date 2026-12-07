package com.autohotspot.app

import android.Manifest
import android.annotation.SuppressLint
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
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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

                // Re-verify runtime permissions & paired Bluetooth devices whenever returning from System Settings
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
            // 1. Top App Bar: App title ("AutoHotspot") and subtle status badge (Active / Paused)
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
            // 5. Conditional Setup Banner: Appears ONLY when required runtime permissions are missing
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
                        onFixRequirement = {
                            handlePermissionFixAction(
                                context = context,
                                requirement = primaryMissing,
                                onRequestRuntimePermissions = { perms ->
                                    runtimePermissionLauncher.launch(perms)
                                }
                            )
                        },
                        onDismiss = onDismissBanner
                    )
                }
            }

            // 2. Primary Control Card: Prominent master switch to enable or disable the automation service
            PrimaryControlCard(
                isEnabled = uiState.isAutomationEnabled,
                hasSelectedDevice = uiState.targetDeviceAddress.isNotBlank(),
                onToggle = onToggleAutomation
            )

            // 3. Target Device Selector: Clean card trigger that opens the ModalBottomSheet of paired devices
            TargetDeviceSelectorCard(
                selectedDeviceName = uiState.targetDeviceName,
                selectedDeviceAddress = uiState.targetDeviceAddress,
                onClick = {
                    onRefreshDevices()
                    isDeviceSheetOpen = true
                }
            )

            // 4. Live Status Card: Compact 2-row status readout (Target Bluetooth + Mobile Hotspot)
            LiveStatusCard(
                targetDeviceName = uiState.targetDeviceName,
                isBluetoothConnected = uiState.isTargetBluetoothConnected,
                isHotspotOn = uiState.isHotspotActive,
                debounceRemainingSec = uiState.activeDebounceRemainingSec,
                manualOverrideProtected = uiState.manualOverrideProtected,
                debounceConfiguredSec = uiState.disconnectDebounceSeconds
            )
        }
    }

    // Modal Bottom Sheet for selecting paired Bluetooth device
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
    val containerColor = if (isActive) {
        StatusGreenContainer
    } else {
        StatusRedContainer
    }
    val contentColor = if (isActive) {
        StatusGreen
    } else {
        StatusRed
    }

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
                        !hasSelectedDevice -> "Select a paired Bluetooth device below to start"
                        isEnabled -> "Monitoring Bluetooth ACL connection in background"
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

@Composable
private fun LiveStatusCard(
    targetDeviceName: String,
    isBluetoothConnected: Boolean,
    isHotspotOn: Boolean,
    debounceRemainingSec: Int?,
    manualOverrideProtected: Boolean,
    debounceConfiguredSec: Long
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
            Text(
                text = "Live Status",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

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
        }
    }
}

@Composable
private fun ConditionalSetupBanner(
    missingRequirement: MissingRequirement,
    totalMissingCount: Int,
    onFixRequirement: () -> Unit,
    onDismiss: () -> Unit
) {
    val (title, description, buttonLabel) = when (missingRequirement) {
        MissingRequirement.BLUETOOTH_CONNECT -> Triple(
            "Bluetooth Permission Required",
            "Grant Nearby Devices (BLUETOOTH_CONNECT) permission so AutoHotspot can list paired devices and monitor connections.",
            "Grant Bluetooth Access"
        )
        MissingRequirement.POST_NOTIFICATIONS -> Triple(
            "Notification Permission Required",
            "Android 13+ requires notification permission to display the persistent Foreground Service indicator.",
            "Allow Notifications"
        )
        MissingRequirement.WRITE_SETTINGS -> Triple(
            "Modify System Settings Required",
            "AutoHotspot needs 'Modify system settings' (WRITE_SETTINGS) privilege to toggle the Wi-Fi Hotspot programmatically.",
            "Open System Settings"
        )
        MissingRequirement.BATTERY_OPTIMIZATION -> Triple(
            "Unrestricted Battery Recommended",
            "Exempt AutoHotspot from battery optimization so Android does not suspend Bluetooth monitoring while the screen is off.",
            "Allow Unrestricted Battery"
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.75f)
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
                Text(
                    text = "Select Paired Bluetooth Device",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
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
                        text = "Pair your car stereo or head unit in Android Bluetooth Settings first, and ensure Nearby Devices permission is granted.",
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

/**
 * Dispatches the exact runtime permission dialog or Android system settings Intent
 * corresponding to the missing requirement.
 */
@SuppressLint("BatteryLife")
private fun handlePermissionFixAction(
    context: Context,
    requirement: MissingRequirement,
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
