package com.autohotspot.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle

// Ocean Blue Gradient Theme Palette (matched to theme.jpg)
private val OceanTopBlue = Color(0xFF026AA7)
private val OceanMidBlue = Color(0xFF014F86)
private val OceanDeepBlue = Color(0xFF002952)
private val OceanBottomNavy = Color(0xFF001730)

private val CyanHighlightLight = Color(0xFF7DD3FC)
private val CyanHighlightMid = Color(0xFF38BDF8)
private val CyanHighlightDeep = Color(0xFF0096C7)

private val GlassCardBg = Color(0xFF023E73).copy(alpha = 0.52f)
private val GlassCardBorder = Color(0xFF38BDF8).copy(alpha = 0.55f)
private val TextPrimaryWhite = Color(0xFFF8FAFC)
private val TextSecondaryCyan = Color(0xFFBAE6FD)
private val TextMutedBlue = Color(0xFF7DD3FC).copy(alpha = 0.78f)
private val DeepNavyInk = Color(0xFF001D3D)
private val CoralErrorLight = Color(0xFFFCA5A5)

enum class AppPage(val title: String, val icon: ImageVector) {
    SETUP("Setup", Icons.Outlined.Tune),
    BLUETOOTH("Bluetooth", Icons.Outlined.Bluetooth),
    STATUS("Status & Logs", Icons.Outlined.History)
}

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            OceanBlueTheme {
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

                AutoHotspotOceanApp(
                    uiState = uiState,
                    onToggleAutomation = viewModel::setAutomationEnabled,
                    onSelectDevice = viewModel::selectTargetDevice,
                    onRefresh = viewModel::refreshPermissionsAndBondedDevices,
                    onStartWirelessPairing = viewModel::startWirelessPairing,
                    onReconnectBuiltInEngine = viewModel::reconnectBuiltInEngine,
                    onCancelWirelessPairing = viewModel::cancelWirelessPairing,
                    onToggleHotspotNow = viewModel::toggleHotspotNow,
                    onClearLogs = viewModel::clearLogs
                )
            }
        }
    }
}

@Composable
fun OceanBlueTheme(content: @Composable () -> Unit) {
    val scheme = darkColorScheme(
        primary = CyanHighlightMid,
        onPrimary = DeepNavyInk,
        secondary = CyanHighlightLight,
        onSecondary = DeepNavyInk,
        background = OceanBottomNavy,
        onBackground = TextPrimaryWhite,
        surface = OceanDeepBlue,
        onSurface = TextPrimaryWhite
    )
    MaterialTheme(
        colorScheme = scheme,
        content = content
    )
}

@Composable
fun AutoHotspotOceanApp(
    uiState: AutoHotspotUiState,
    onToggleAutomation: (Boolean) -> Unit,
    onSelectDevice: (PairedBluetoothDevice) -> Unit,
    onRefresh: () -> Unit,
    onStartWirelessPairing: () -> Unit,
    onReconnectBuiltInEngine: () -> Unit,
    onCancelWirelessPairing: () -> Unit,
    onToggleHotspotNow: () -> Unit,
    onClearLogs: () -> Unit
) {
    val context = LocalContext.current
    var currentPage by rememberSaveable { mutableStateOf(AppPage.SETUP) }
    var pendingPairingAfterPermission by rememberSaveable { mutableStateOf(false) }

    val runtimePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        onRefresh()
        if (pendingPairingAfterPermission) {
            pendingPairingAfterPermission = false
            val notifOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                results[Manifest.permission.POST_NOTIFICATIONS] == true ||
                hasNotificationPermission(context)
            if (notifOk) {
                onStartWirelessPairing()
                WirelessPairingService.openWirelessDebuggingSettings(context)
            }
        }
    }

    val requestBluetoothAndNotificationPermissions: () -> Unit = {
        val perms = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()

        if (perms.isNotEmpty()) {
            runtimePermissionLauncher.launch(perms)
        } else {
            onRefresh()
        }
    }

    val launchBuiltInEnginePairing: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission(context)) {
            pendingPairingAfterPermission = true
            runtimePermissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        } else {
            onStartWirelessPairing()
            WirelessPairingService.openWirelessDebuggingSettings(context)
        }
    }

    val backgroundBrush = Brush.verticalGradient(
        colors = listOf(
            OceanTopBlue,
            OceanMidBlue,
            OceanDeepBlue,
            OceanBottomNavy
        )
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(brush = backgroundBrush)
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                OceanTopHeader(
                    currentPage = currentPage,
                    isAutomationEnabled = uiState.isAutomationEnabled,
                    isHotspotActive = uiState.isHotspotActive
                )
            },
            bottomBar = {
                OceanBottomNavBar(
                    currentPage = currentPage,
                    missingCount = uiState.missingRequirements.size,
                    hasSelectedDevice = uiState.targetDeviceAddress.isNotBlank(),
                    errorCount = uiState.logs.count { it.isError },
                    onSelectPage = { currentPage = it }
                )
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                // Hero Balance-Style Hotspot Toggle Card (Visible across pages for 1-tap Hotspot control)
                OceanHotspotHeroCard(
                    isHotspotActive = uiState.isHotspotActive,
                    isTestingHotspot = uiState.isTestingHotspot,
                    targetDeviceName = uiState.targetDeviceName,
                    isBluetoothConnected = uiState.isTargetBluetoothConnected,
                    onToggleHotspotNow = onToggleHotspotNow
                )

                when (currentPage) {
                    AppPage.SETUP -> {
                        SetupSectionPage(
                            uiState = uiState,
                            onToggleAutomation = onToggleAutomation,
                            onRequestPermissions = requestBluetoothAndNotificationPermissions,
                            onStartEnginePairing = launchBuiltInEnginePairing,
                            onReconnectEngine = onReconnectBuiltInEngine,
                            onCancelPairing = onCancelWirelessPairing,
                            onOpenWriteSettings = { openWriteSettingsScreen(context) },
                            onRequestBatteryExemption = { requestIgnoreBatteryOptimizations(context) },
                            onGoToBluetoothPage = { currentPage = AppPage.BLUETOOTH }
                        )
                    }

                    AppPage.BLUETOOTH -> {
                        BluetoothSectionPage(
                            uiState = uiState,
                            onSelectDevice = onSelectDevice,
                            onRefreshDevices = requestBluetoothAndNotificationPermissions,
                            onOpenSystemBluetooth = { openSystemBluetoothSettings(context) }
                        )
                    }

                    AppPage.STATUS -> {
                        StatusAndLogsSectionPage(
                            uiState = uiState,
                            onToggleHotspotNow = onToggleHotspotNow,
                            onClearLogs = onClearLogs
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun OceanTopHeader(
    currentPage: AppPage,
    isAutomationEnabled: Boolean,
    isHotspotActive: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 22.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "AutoHotspot",
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimaryWhite
            )
            Text(
                text = currentPage.title,
                fontSize = 13.sp,
                color = TextSecondaryCyan
            )
        }

        // Circular cyan badge inspired by "SR" avatar badge in theme.jpg
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(
                    brush = Brush.linearGradient(
                        colors = listOf(CyanHighlightLight, CyanHighlightDeep)
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (isHotspotActive) "ON" else if (isAutomationEnabled) "AUTO" else "OFF",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = DeepNavyInk
            )
        }
    }
}

/**
 * Bright Cyan Gradient Hero Card modeled directly on the "Your Balance / + Top up" card in theme.jpg.
 * Gives the user an ever-present, 1-click button to Enable or Disable Mobile Hotspot inside the app.
 */
@Composable
private fun OceanHotspotHeroCard(
    isHotspotActive: Boolean,
    isTestingHotspot: Boolean,
    targetDeviceName: String,
    isBluetoothConnected: Boolean,
    onToggleHotspotNow: () -> Unit
) {
    val cardBrush = Brush.horizontalGradient(
        colors = listOf(
            Color(0xFF7DD3FC),
            Color(0xFF38BDF8),
            Color(0xFF0096C7)
        )
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(brush = cardBrush)
            .padding(horizontal = 22.dp, vertical = 20.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Mobile Hotspot",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = DeepNavyInk.copy(alpha = 0.8f)
                )
                Text(
                    text = if (isHotspotActive) "ACTIVE" else "INACTIVE",
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    color = DeepNavyInk,
                    maxLines = 1,
                    softWrap = false
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Bluetooth,
                        contentDescription = null,
                        tint = DeepNavyInk,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = when {
                            targetDeviceName.isBlank() -> "No device selected"
                            isBluetoothConnected -> "$targetDeviceName • Connected"
                            else -> "$targetDeviceName • Waiting"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = DeepNavyInk.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Vertical divider inside hero card (fixed position because action column has fixed width)
            Box(
                modifier = Modifier
                    .padding(horizontal = 14.dp)
                    .width(1.dp)
                    .height(64.dp)
                    .background(DeepNavyInk.copy(alpha = 0.22f))
            )

            // 1-Tap Enable / Disable Hotspot Action Button (fixed 76dp width prevents horizontal shift)
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .width(76.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(enabled = !isTestingHotspot) { onToggleHotspotNow() }
                    .padding(vertical = 4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(DeepNavyInk),
                    contentAlignment = Alignment.Center
                ) {
                    if (isTestingHotspot) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = CyanHighlightLight,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.PowerSettingsNew,
                            contentDescription = "Toggle Hotspot",
                            tint = CyanHighlightLight,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
                Text(
                    text = if (isTestingHotspot) {
                        "Working..."
                    } else if (isHotspotActive) {
                        "Turn OFF"
                    } else {
                        "Turn ON"
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DeepNavyInk,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

/**
 * PAGE 1: SETUP SECTION ("Enable what is needed to work" in 3–4 clicks max)
 */
@Composable
private fun SetupSectionPage(
    uiState: AutoHotspotUiState,
    onToggleAutomation: (Boolean) -> Unit,
    onRequestPermissions: () -> Unit,
    onStartEnginePairing: () -> Unit,
    onReconnectEngine: () -> Unit,
    onCancelPairing: () -> Unit,
    onOpenWriteSettings: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onGoToBluetoothPage: () -> Unit
) {
    val btAndNotifReady = !uiState.missingRequirements.contains(MissingRequirement.BLUETOOTH_CONNECT) &&
        !uiState.missingRequirements.contains(MissingRequirement.POST_NOTIFICATIONS)
    val engineReady = !uiState.missingRequirements.contains(MissingRequirement.HOTSPOT_ENGINE)
    val batteryReady = !uiState.missingRequirements.contains(MissingRequirement.BATTERY_OPTIMIZATION)

    // Master Automation Switch Card (fixed single-line text so toggling never shifts height)
    OceanGlassCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable { onToggleAutomation(!uiState.isAutomationEnabled) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "Auto-Hotspot on Bluetooth",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimaryWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (uiState.isAutomationEnabled) {
                        "Enabled • Auto toggles Hotspot"
                    } else {
                        "Paused • Tap switch to enable"
                    },
                    fontSize = 13.sp,
                    color = TextSecondaryCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
                checked = uiState.isAutomationEnabled,
                onCheckedChange = onToggleAutomation,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = DeepNavyInk,
                    checkedTrackColor = CyanHighlightLight,
                    uncheckedThumbColor = TextSecondaryCyan,
                    uncheckedTrackColor = OceanDeepBlue
                )
            )
        }
    }

    Text(
        text = "Quick Setup Checklist",
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        color = TextPrimaryWhite,
        modifier = Modifier.padding(top = 4.dp)
    )

    OceanGlassCard {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            // Item 1: Bluetooth & Notifications Permission
            SetupStepRow(
                stepNumber = "1",
                title = "Bluetooth & Alerts Access",
                subtitle = if (btAndNotifReady) {
                    "Granted and ready"
                } else {
                    "Allow AutoHotspot to detect your car Bluetooth"
                },
                isDone = btAndNotifReady,
                actionLabel = "Enable",
                onAction = onRequestPermissions
            )

            OceanHairlineDivider()

            // Item 2: Self-Contained Hotspot Engine (Android 11+ Built-In Engine OR Android 8-10 Modify System Settings)
            if (uiState.isAndroid11OrNewer) {
                val pairingBusy = uiState.pairingState is WirelessPairingService.PairingUiState.SearchingPairing ||
                    uiState.pairingState is WirelessPairingService.PairingUiState.PairingPortFound ||
                    uiState.pairingState is WirelessPairingService.PairingUiState.PairingInProgress ||
                    uiState.pairingState is WirelessPairingService.PairingUiState.ConnectingDaemon

                val engineSubtitle = when {
                    uiState.isBuiltInDaemonActive ->
                        "Built-In Engine Active • Works offline on 4G/5G"
                    pairingBusy ->
                        when (val s = uiState.pairingState) {
                            is WirelessPairingService.PairingUiState.SearchingPairing -> s.message
                            is WirelessPairingService.PairingUiState.PairingPortFound -> s.message
                            is WirelessPairingService.PairingUiState.PairingInProgress -> s.message
                            is WirelessPairingService.PairingUiState.ConnectingDaemon -> s.message
                            else -> "Pairing in progress..."
                        }
                    uiState.isBuiltInAdbPaired ->
                        "Paired • Tap 'Start' once with Wireless Debugging ON"
                    else ->
                        "One-time Wireless Debugging pairing (no external app needed)"
                }

                SetupStepRow(
                    stepNumber = "2",
                    title = "Built-In Hotspot Engine",
                    subtitle = engineSubtitle,
                    isDone = uiState.isBuiltInDaemonActive,
                    actionLabel = when {
                        pairingBusy -> "Cancel"
                        uiState.isBuiltInAdbPaired -> "Start"
                        else -> "Pair"
                    },
                    onAction = {
                        when {
                            pairingBusy -> onCancelPairing()
                            uiState.isBuiltInAdbPaired -> onReconnectEngine()
                            else -> onStartEnginePairing()
                        }
                    }
                )
            } else {
                SetupStepRow(
                    stepNumber = "2",
                    title = "System Hotspot Permission",
                    subtitle = if (engineReady) {
                        "Modify System Settings granted"
                    } else {
                        "Required on Android ${Build.VERSION.RELEASE} to toggle Hotspot"
                    },
                    isDone = engineReady,
                    actionLabel = "Enable",
                    onAction = onOpenWriteSettings
                )
            }

            OceanHairlineDivider()

            // Item 3: Background Battery Optimization
            SetupStepRow(
                stepNumber = "3",
                title = "Background Reliability",
                subtitle = if (batteryReady) {
                    "Unrestricted background battery enabled"
                } else {
                    "Prevent phone from putting AutoHotspot to sleep"
                },
                isDone = batteryReady,
                actionLabel = "Enable",
                onAction = onRequestBatteryExemption
            )
        }
    }

    // Bottom CTA pill button (single-line truncated so device name never changes button height)
    OutlinedButton(
        onClick = onGoToBluetoothPage,
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.5.dp, CyanHighlightMid),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = TextPrimaryWhite
        ),
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
    ) {
        Text(
            text = if (uiState.targetDeviceName.isNotBlank()) {
                "Target: ${uiState.targetDeviceName}"
            } else {
                "Next: Select Bluetooth Device"
            },
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SetupStepRow(
    stepNumber: String,
    title: String,
    subtitle: String,
    isDone: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(
                        brush = Brush.linearGradient(
                            colors = if (isDone) {
                                listOf(CyanHighlightLight, CyanHighlightDeep)
                            } else {
                                listOf(OceanMidBlue, OceanDeepBlue)
                            }
                        )
                    )
                    .border(
                        width = 1.dp,
                        color = CyanHighlightMid.copy(alpha = 0.6f),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (isDone) {
                    Icon(
                        imageVector = Icons.Outlined.Check,
                        contentDescription = "Ready",
                        tint = DeepNavyInk,
                        modifier = Modifier.size(20.dp)
                    )
                } else {
                    Text(
                        text = stepNumber,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimaryWhite
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimaryWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = TextSecondaryCyan,
                    minLines = 2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        // Fixed-width, fixed-height right slot guarantees zero horizontal or vertical shift
        Box(
            modifier = Modifier
                .width(88.dp)
                .height(40.dp),
            contentAlignment = Alignment.Center
        ) {
            if (isDone) {
                Text(
                    text = "Ready",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CyanHighlightLight,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.Center
                )
            } else {
                OutlinedButton(
                    onClick = onAction,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, CyanHighlightMid),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = TextPrimaryWhite
                    ),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Text(
                        text = actionLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

/**
 * PAGE 2: BLUETOOTH DEVICE SELECTION SECTION (Styled after the "Cards" screen in theme.jpg)
 */
@Composable
private fun BluetoothSectionPage(
    uiState: AutoHotspotUiState,
    onSelectDevice: (PairedBluetoothDevice) -> Unit,
    onRefreshDevices: () -> Unit,
    onOpenSystemBluetooth: () -> Unit
) {
    val hasSelection = uiState.targetDeviceAddress.isNotBlank()

    // Active Target Bluetooth Showcase Card (Modeled after the "BANK NAME / 1234 5678..." card in theme.jpg)
    OceanGlassCard {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            brush = Brush.linearGradient(
                                colors = listOf(CyanHighlightLight, CyanHighlightDeep)
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Bluetooth,
                        contentDescription = null,
                        tint = DeepNavyInk,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Text(
                    text = if (uiState.isTargetBluetoothConnected) "CONNECTED" else "TARGET DEVICE",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CyanHighlightLight
                )
            }

            Text(
                text = if (hasSelection) {
                    uiState.targetDeviceAddress.replace(":", "  ")
                } else {
                    "--  --  --  --  --  --"
                },
                fontSize = 19.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimaryWhite,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (hasSelection) uiState.targetDeviceName else "Tap a paired device below",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = TextSecondaryCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Icon(
                    imageVector = Icons.Outlined.WifiTethering,
                    contentDescription = null,
                    tint = CyanHighlightLight,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Paired Bluetooth Devices",
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = TextPrimaryWhite
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onRefreshDevices) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = "Refresh",
                    tint = CyanHighlightLight,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = "Refresh",
                    fontSize = 13.sp,
                    color = CyanHighlightLight
                )
            }
        }
    }

    OceanGlassCard {
        if (uiState.pairedDevices.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "No paired Bluetooth devices found",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = TextPrimaryWhite
                )
                Text(
                    text = "Grant Bluetooth permission or pair your vehicle in Android Bluetooth Settings.",
                    fontSize = 12.sp,
                    color = TextSecondaryCyan
                )
                OutlinedButton(
                    onClick = onOpenSystemBluetooth,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, CyanHighlightMid),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimaryWhite)
                ) {
                    Text(text = "Open Bluetooth Settings")
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                uiState.pairedDevices.forEachIndexed { index, device ->
                    val isSelected = device.address.equals(uiState.targetDeviceAddress, ignoreCase = true)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onSelectDevice(device) }
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(
                                        brush = Brush.linearGradient(
                                            colors = if (isSelected) {
                                                listOf(CyanHighlightLight, CyanHighlightDeep)
                                            } else {
                                                listOf(OceanMidBlue, OceanDeepBlue)
                                            }
                                        )
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (isSelected) Icons.Outlined.Check else Icons.Outlined.Bluetooth,
                                    contentDescription = null,
                                    tint = if (isSelected) DeepNavyInk else CyanHighlightLight,
                                    modifier = Modifier.size(19.dp)
                                )
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = device.name,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextPrimaryWhite,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = device.address,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = TextSecondaryCyan,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        // Fixed width label box so "Selected" vs "Select" never nudges left column
                        Box(
                            modifier = Modifier.width(72.dp),
                            contentAlignment = Alignment.CenterEnd
                        ) {
                            Text(
                                text = if (isSelected) "Selected" else "Select",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isSelected) CyanHighlightLight else TextMutedBlue,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    if (index < uiState.pairedDevices.lastIndex) {
                        OceanHairlineDivider()
                    }
                }
            }
        }
    }
}

/**
 * PAGE 3: STATUS DISPLAY & ERROR LOGS SECTION (Styled after "History Transaction" in theme.jpg)
 */
@Composable
private fun StatusAndLogsSectionPage(
    uiState: AutoHotspotUiState,
    onToggleHotspotNow: () -> Unit,
    onClearLogs: () -> Unit
) {
    // Live Summary Metrics Card
    OceanGlassCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StatusRowItem(
                label = "Hotspot State",
                value = if (uiState.isHotspotActive) "ON" else "OFF",
                highlight = uiState.isHotspotActive
            )
            OceanHairlineDivider()
            StatusRowItem(
                label = "Bluetooth Link",
                value = when {
                    uiState.targetDeviceName.isBlank() -> "Not selected"
                    uiState.isTargetBluetoothConnected -> "Connected (${uiState.targetDeviceName})"
                    else -> "Disconnected (${uiState.targetDeviceName})"
                },
                highlight = uiState.isTargetBluetoothConnected
            )
            OceanHairlineDivider()
            StatusRowItem(
                label = "Control Engine",
                value = when {
                    uiState.isBuiltInDaemonActive -> "Built-In Engine (Ready)"
                    uiState.hasWriteSettings -> "System Settings API"
                    else -> "Setup Needed"
                },
                highlight = uiState.isBuiltInDaemonActive || uiState.hasWriteSettings
            )
            OceanHairlineDivider()
            Text(
                text = uiState.lastEventMessage,
                fontSize = 13.sp,
                color = TextSecondaryCyan,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    // Explicit Full-Width Enable / Disable Hotspot Button
    Button(
        onClick = onToggleHotspotNow,
        enabled = !uiState.isTestingHotspot,
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.buttonColors(
            containerColor = CyanHighlightMid,
            contentColor = DeepNavyInk
        ),
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
    ) {
        Icon(
            imageVector = Icons.Outlined.PowerSettingsNew,
            contentDescription = null,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = when {
                uiState.isTestingHotspot -> "Toggling Hotspot..."
                uiState.isHotspotActive -> "Disable Mobile Hotspot"
                else -> "Enable Mobile Hotspot"
            },
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false
        )
    }

    // Activity & Error Logs Header (fixed height so Clear button appearing/disappearing never shifts logs)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Activity & Error Logs",
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = TextPrimaryWhite
        )
        if (uiState.logs.isNotEmpty() || uiState.stageTrace.isNotEmpty()) {
            TextButton(onClick = onClearLogs) {
                Text(
                    text = "Clear",
                    fontSize = 13.sp,
                    color = CyanHighlightLight
                )
            }
        }
    }

    // Error & Activity Logs Container (Modeled after "History Transaction" in theme.jpg)
    OceanGlassCard {
        if (uiState.logs.isEmpty() && uiState.stageTrace.isEmpty()) {
            Text(
                text = "No error logs or events recorded yet. Tap 'Enable Mobile Hotspot' above to test.",
                fontSize = 13.sp,
                color = TextSecondaryCyan,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                uiState.logs.forEachIndexed { index, item ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(
                                        brush = Brush.linearGradient(
                                            colors = if (item.isError) {
                                                listOf(Color(0xFFEF4444), Color(0xFFB91C1C))
                                            } else {
                                                listOf(CyanHighlightLight, CyanHighlightDeep)
                                            }
                                        )
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (item.isError) Icons.Outlined.ErrorOutline else Icons.Outlined.Check,
                                    contentDescription = null,
                                    tint = if (item.isError) TextPrimaryWhite else DeepNavyInk,
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = item.title,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (item.isError) CoralErrorLight else TextPrimaryWhite
                                )
                                Text(
                                    text = item.detail,
                                    fontSize = 12.sp,
                                    color = TextSecondaryCyan
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = item.timestamp,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = TextMutedBlue,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    if (index < uiState.logs.lastIndex || uiState.stageTrace.isNotEmpty()) {
                        OceanHairlineDivider()
                    }
                }

                if (uiState.stageTrace.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Diagnostic Trace:",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CyanHighlightLight
                        )
                        uiState.stageTrace.forEach { line ->
                            Text(
                                text = "• $line",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = TextSecondaryCyan
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusRowItem(
    label: String,
    value: String,
    highlight: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(24.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            color = TextSecondaryCyan,
            maxLines = 1,
            softWrap = false
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (highlight) CyanHighlightLight else TextPrimaryWhite,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f)
        )
    }
}

/**
 * Minimalist 3-Tab Bottom Navigation Bar with equal 1/3 tab widths and overlay count badges
 * so icons and labels never shift horizontally when status counts change.
 */
@Composable
private fun OceanBottomNavBar(
    currentPage: AppPage,
    missingCount: Int,
    hasSelectedDevice: Boolean,
    errorCount: Int,
    onSelectPage: (AppPage) -> Unit
) {
    Surface(
        color = OceanBottomNavy.copy(alpha = 0.92f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            HorizontalDivider(
                thickness = 1.dp,
                color = GlassCardBorder.copy(alpha = 0.35f)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AppPage.entries.forEach { page ->
                    val selected = currentPage == page
                    val badgeText = when (page) {
                        AppPage.SETUP -> if (missingCount > 0) "$missingCount" else null
                        AppPage.BLUETOOTH -> if (!hasSelectedDevice) "!" else null
                        AppPage.STATUS -> if (errorCount > 0) "$errorCount" else null
                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onSelectPage(page) }
                            .padding(vertical = 6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(44.dp)
                                .height(26.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = page.icon,
                                contentDescription = page.title,
                                tint = if (selected) CyanHighlightLight else TextSecondaryCyan.copy(alpha = 0.55f),
                                modifier = Modifier.size(24.dp)
                            )
                            if (badgeText != null) {
                                Text(
                                    text = badgeText,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (page == AppPage.STATUS) CoralErrorLight else CyanHighlightLight,
                                    modifier = Modifier.align(Alignment.TopEnd)
                                )
                            }
                        }
                        Text(
                            text = page.title,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (selected) CyanHighlightLight else TextSecondaryCyan.copy(alpha = 0.6f),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OceanGlassCard(
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(GlassCardBg)
            .border(
                width = 1.dp,
                color = GlassCardBorder,
                shape = RoundedCornerShape(20.dp)
            )
            .padding(horizontal = 18.dp, vertical = 16.dp)
    ) {
        content()
    }
}

@Composable
private fun OceanHairlineDivider() {
    HorizontalDivider(
        thickness = 1.dp,
        color = GlassCardBorder.copy(alpha = 0.35f)
    )
}

private fun hasNotificationPermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }
}

private fun openWriteSettingsScreen(context: Context) {
    val intent = Intent(
        Settings.ACTION_MANAGE_WRITE_SETTINGS,
        Uri.parse("package:${context.packageName}")
    ).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}

@SuppressLint("BatteryLife")
private fun requestIgnoreBatteryOptimizations(context: Context) {
    val directIntent = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}")
    ).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val launched = runCatching {
        context.startActivity(directIntent)
        true
    }.getOrDefault(false)

    if (!launched) {
        val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(fallback) }
    }
}

private fun openSystemBluetoothSettings(context: Context) {
    val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}
