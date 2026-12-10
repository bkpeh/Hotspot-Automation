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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.text.input.KeyboardType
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

private val GlassCardBg = Color(0xFF023E73).copy(alpha = 0.50f)
private val GlassCardBorder = Color(0xFF38BDF8).copy(alpha = 0.48f)
private val TextPrimaryWhite = Color(0xFFF8FAFC)
private val TextSecondaryCyan = Color(0xFFBAE6FD)
private val TextMutedBlue = Color(0xFF7DD3FC).copy(alpha = 0.72f)
private val DeepNavyInk = Color(0xFF001D3D)
private val CoralErrorLight = Color(0xFFFCA5A5)

enum class AppPage(val title: String, val icon: ImageVector) {
    SETUP("Setup", Icons.Outlined.Tune),
    BLUETOOTH("Bluetooth", Icons.Outlined.Bluetooth),
    STATUS("Status", Icons.Outlined.History)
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
                    onSelectDevice = viewModel::selectTargetDevice,
                    onRefresh = viewModel::refreshPermissionsAndBondedDevices,
                    onToggleHotspotNow = viewModel::toggleHotspotNow,
                    onRunInternalTests = viewModel::runInternalSelfTests,
                    onClearLogs = viewModel::clearLogs,
                    onGrantBankSafe = viewModel::grantBankSafeViaWirelessDebugging,
                    onClearBankSafeMsg = viewModel::clearBankSafeStatusMessage,
                    onPauseAccessibility = viewModel::pauseAccessibilityForBanking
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
    onSelectDevice: (PairedBluetoothDevice) -> Unit,
    onRefresh: () -> Unit,
    onToggleHotspotNow: () -> Unit,
    onRunInternalTests: () -> Unit,
    onClearLogs: () -> Unit,
    onGrantBankSafe: (String, String, String, () -> Unit) -> Unit,
    onClearBankSafeMsg: () -> Unit,
    onPauseAccessibility: () -> Unit
) {
    val context = LocalContext.current
    var currentPage by rememberSaveable { mutableStateOf(AppPage.SETUP) }
    var showBankSafeDialog by rememberSaveable { mutableStateOf(false) }

    val runtimePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        onRefresh()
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
                OceanTopHeader(currentPage = currentPage)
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
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Single compact 1-tap Hotspot Bar shared across all 3 pages
                OceanCompactHotspotBar(
                    isHotspotActive = uiState.isHotspotActive,
                    isTestingHotspot = uiState.isTestingHotspot,
                    targetDeviceName = uiState.targetDeviceName,
                    isBluetoothConnected = uiState.isTargetBluetoothConnected,
                    activeDebounceRemainingSec = uiState.activeDebounceRemainingSec,
                    onToggleHotspotNow = onToggleHotspotNow
                )

                when (currentPage) {
                    AppPage.SETUP -> {
                        SetupSectionPage(
                            uiState = uiState,
                            onRequestPermissions = requestBluetoothAndNotificationPermissions,
                            onOpenAccessibilitySettings = {
                                HotspotAccessibilityService.openAccessibilitySettings(context)
                            },
                            onOpenRestrictedSettingsUnlock = {
                                HotspotAccessibilityService.openAppDetailsForRestrictedSettingsUnlock(context)
                            },
                            onRequestBatteryExemption = { requestIgnoreBatteryOptimizations(context) },
                            onOpenBankSafeSetup = {
                                onClearBankSafeMsg()
                                showBankSafeDialog = true
                            }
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
                            onRunInternalTests = onRunInternalTests,
                            onPauseAccessibility = onPauseAccessibility,
                            onClearLogs = onClearLogs
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
            }
        }

        if (showBankSafeDialog) {
            BankSafeSetupDialog(
                uiState = uiState,
                onOpenDeveloperOptions = { WirelessSecureGrantHelper.openDeveloperOptions(context) },
                onGrant = { pairPort, pairCode, connectPort ->
                    onGrantBankSafe(pairPort, pairCode, connectPort) {
                        showBankSafeDialog = false
                    }
                },
                onDismiss = {
                    if (!uiState.isGrantingBankSafe) {
                        showBankSafeDialog = false
                    }
                }
            )
        }
    }
}

/**
 * Slim single-line top bar with brand title and quiet page label (no redundant status badge).
 */
@Composable
private fun OceanTopHeader(currentPage: AppPage) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "AutoHotspot",
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            color = TextPrimaryWhite,
            maxLines = 1,
            softWrap = false
        )
        Text(
            text = currentPage.title,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = TextSecondaryCyan,
            maxLines = 1,
            softWrap = false
        )
    }
}

/**
 * Compact Ocean Cyan Hotspot Bar shared across all 3 pages (replaces tall hero card & duplicate button).
 * Fixed right button width prevents any layout shift when toggling ON / OFF / Working.
 */
@Composable
private fun OceanCompactHotspotBar(
    isHotspotActive: Boolean,
    isTestingHotspot: Boolean,
    targetDeviceName: String,
    isBluetoothConnected: Boolean,
    activeDebounceRemainingSec: Int?,
    onToggleHotspotNow: () -> Unit
) {
    val barBrush = Brush.horizontalGradient(
        colors = listOf(
            Color(0xFF7DD3FC),
            Color(0xFF38BDF8),
            Color(0xFF0096C7)
        )
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(brush = barBrush)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = if (isHotspotActive) "Hotspot ON" else "Hotspot OFF",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = DeepNavyInk,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = when {
                    activeDebounceRemainingSec != null -> "Turning OFF in ${activeDebounceRemainingSec}s"
                    targetDeviceName.isBlank() -> "No Bluetooth device"
                    isBluetoothConnected -> "$targetDeviceName · Connected"
                    else -> "$targetDeviceName · Waiting"
                },
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = DeepNavyInk.copy(alpha = 0.82f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        // Fixed-size 1-tap Hotspot Toggle button (zero horizontal/vertical shift)
        Row(
            modifier = Modifier
                .width(102.dp)
                .height(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(DeepNavyInk)
                .clickable(enabled = !isTestingHotspot) { onToggleHotspotNow() }
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (isTestingHotspot) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = CyanHighlightLight,
                    strokeWidth = 2.dp
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.PowerSettingsNew,
                    contentDescription = "Toggle Hotspot",
                    tint = CyanHighlightLight,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = if (isHotspotActive) "Turn OFF" else "Turn ON",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CyanHighlightLight,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

/**
 * PAGE 1: SETUP SECTION (Single minimalist card with 3 essential items; automation always active)
 */
@Composable
private fun SetupSectionPage(
    uiState: AutoHotspotUiState,
    onRequestPermissions: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenRestrictedSettingsUnlock: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onOpenBankSafeSetup: () -> Unit
) {
    val btAndNotifReady = !uiState.missingRequirements.contains(MissingRequirement.BLUETOOTH_CONNECT) &&
        !uiState.missingRequirements.contains(MissingRequirement.POST_NOTIFICATIONS)
    val engineReady = !uiState.missingRequirements.contains(MissingRequirement.HOTSPOT_ENGINE)
    val batteryReady = !uiState.missingRequirements.contains(MissingRequirement.BATTERY_OPTIMIZATION)

    OceanGlassCard {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SetupStepRow(
                stepNumber = "1",
                title = "Bluetooth & Alerts",
                subtitle = if (btAndNotifReady) "Granted" else "Detect Bluetooth connection",
                isDone = btAndNotifReady,
                onAction = onRequestPermissions
            )

            OceanHairlineDivider()

            SetupStepRow(
                stepNumber = "2",
                title = "Accessibility Engine",
                subtitle = when {
                    uiState.isBankSafeModeActive -> "On-demand · OFF while idle"
                    uiState.isAccessibilityEnabled -> "Active"
                    else -> "Toggle Hotspot automatically"
                },
                isDone = engineReady,
                onAction = onOpenAccessibilitySettings
            )

            if (!engineReady && uiState.isAndroid13OrNewer) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onOpenRestrictedSettingsUnlock() }
                        .padding(horizontal = 2.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Restricted setting? Allow in App Info",
                        fontSize = 11.sp,
                        color = CyanHighlightLight,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "App Info →",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = TextPrimaryWhite,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            OceanHairlineDivider()

            SetupStepRow(
                stepNumber = "3",
                title = "Background Battery",
                subtitle = if (batteryReady) "Unrestricted" else "Keep running in background",
                isDone = batteryReady,
                onAction = onRequestBatteryExemption
            )

            if (uiState.isWirelessDebuggingSupported) {
                OceanHairlineDivider()

                SetupStepRow(
                    stepNumber = "4",
                    title = "Bank-Safe Mode",
                    subtitle = if (uiState.isBankSafeModeActive) {
                        "Auto-OFF for banking apps"
                    } else {
                        "Auto-enable 2s only on toggle"
                    },
                    isDone = uiState.isBankSafeModeActive,
                    onAction = onOpenBankSafeSetup
                )
            }
        }
    }
}

@Composable
private fun BankSafeSetupDialog(
    uiState: AutoHotspotUiState,
    onOpenDeveloperOptions: () -> Unit,
    onGrant: (pairPort: String, pairCode: String, connectPort: String) -> Unit,
    onDismiss: () -> Unit
) {
    var pairCode by rememberSaveable { mutableStateOf("") }
    var pairPort by rememberSaveable { mutableStateOf("") }
    var connectPort by rememberSaveable { mutableStateOf("") }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = CyanHighlightMid,
        unfocusedBorderColor = GlassCardBorder,
        focusedTextColor = TextPrimaryWhite,
        unfocusedTextColor = TextPrimaryWhite,
        focusedLabelColor = CyanHighlightLight,
        unfocusedLabelColor = TextSecondaryCyan,
        cursorColor = CyanHighlightLight
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = OceanDeepBlue,
        titleContentColor = TextPrimaryWhite,
        textContentColor = TextSecondaryCyan,
        shape = RoundedCornerShape(20.dp),
        title = {
            Text(
                text = "Bank-Safe Mode (1-Time)",
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (uiState.isXiaomiHyperOs) {
                        "1. Turn ON Wireless debugging & USB debugging (Security settings) in Developer Options.\n2. Open Pair device with pairing code in split-screen.\n3. Enter the 6-digit code & port below."
                    } else {
                        "1. Turn ON Wireless debugging in Developer Options.\n2. Tap Pair device with pairing code in split-screen.\n3. Enter the 6-digit code & port below."
                    },
                    fontSize = 12.sp,
                    color = TextSecondaryCyan,
                    lineHeight = 17.sp
                )

                OutlinedButton(
                    onClick = onOpenDeveloperOptions,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, CyanHighlightMid),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = CyanHighlightLight),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(text = "Open Developer Options", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }

                OutlinedTextField(
                    value = pairCode,
                    onValueChange = { pairCode = it.filter { ch -> ch.isDigit() }.take(6) },
                    label = { Text("6-Digit Pairing Code", fontSize = 12.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = pairPort,
                    onValueChange = { pairPort = it.filter { ch -> ch.isDigit() }.take(5) },
                    label = { Text("Pairing Port (e.g. 37123)", fontSize = 12.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = connectPort,
                    onValueChange = { connectPort = it.filter { ch -> ch.isDigit() }.take(5) },
                    label = { Text("Connect Port (optional)", fontSize = 12.sp) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                if (uiState.bankSafeStatusMessage.isNotBlank()) {
                    Text(
                        text = uiState.bankSafeStatusMessage,
                        fontSize = 12.sp,
                        color = if (uiState.isBankSafeModeActive) CyanHighlightLight else CoralErrorLight
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onGrant(pairPort, pairCode, connectPort) },
                enabled = !uiState.isGrantingBankSafe && pairCode.length == 6 && pairPort.isNotBlank(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CyanHighlightMid,
                    contentColor = DeepNavyInk
                )
            ) {
                if (uiState.isGrantingBankSafe) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = DeepNavyInk,
                        strokeWidth = 2.dp
                    )
                } else {
                    Text(text = "Grant", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !uiState.isGrantingBankSafe
            ) {
                Text(text = "Cancel", fontSize = 13.sp, color = TextSecondaryCyan)
            }
        }
    )
}

@Composable
private fun SetupStepRow(
    stepNumber: String,
    title: String,
    subtitle: String,
    isDone: Boolean,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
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
                        color = CyanHighlightMid.copy(alpha = 0.55f),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (isDone) {
                    Icon(
                        imageVector = Icons.Outlined.Check,
                        contentDescription = "Ready",
                        tint = DeepNavyInk,
                        modifier = Modifier.size(18.dp)
                    )
                } else {
                    Text(
                        text = stepNumber,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimaryWhite
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimaryWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = TextSecondaryCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        // Fixed right slot prevents layout shift when toggling between Enable and Ready
        Box(
            modifier = Modifier
                .width(78.dp)
                .height(36.dp),
            contentAlignment = Alignment.Center
        ) {
            if (isDone) {
                Text(
                    text = "Ready",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CyanHighlightLight,
                    maxLines = 1,
                    softWrap = false,
                    textAlign = TextAlign.Center
                )
            } else {
                OutlinedButton(
                    onClick = onAction,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, CyanHighlightMid),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = TextPrimaryWhite
                    ),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Text(
                        text = "Enable",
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
 * PAGE 2: BLUETOOTH DEVICE SELECTION SECTION (Direct paired list with no redundant showcase card)
 */
@Composable
private fun BluetoothSectionPage(
    uiState: AutoHotspotUiState,
    onSelectDevice: (PairedBluetoothDevice) -> Unit,
    onRefreshDevices: () -> Unit,
    onOpenSystemBluetooth: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Paired Devices",
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = TextPrimaryWhite
        )
        TextButton(
            onClick = onRefreshDevices,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Refresh,
                contentDescription = "Refresh",
                tint = CyanHighlightLight,
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "Refresh",
                fontSize = 12.sp,
                color = CyanHighlightLight,
                maxLines = 1,
                softWrap = false
            )
        }
    }

    OceanGlassCard {
        if (uiState.pairedDevices.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "No paired devices found",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = TextPrimaryWhite
                )
                OutlinedButton(
                    onClick = onOpenSystemBluetooth,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, CyanHighlightMid),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimaryWhite)
                ) {
                    Text(text = "Bluetooth Settings", fontSize = 12.sp)
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                uiState.pairedDevices.forEachIndexed { index, device ->
                    val isSelected = device.address.equals(uiState.targetDeviceAddress, ignoreCase = true)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectDevice(device) }
                            .padding(horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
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
                                    modifier = Modifier.size(17.dp)
                                )
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Text(
                                    text = device.name,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextPrimaryWhite,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = device.address,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = TextSecondaryCyan,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }

                        // Fixed width label prevents horizontal jitter on selection
                        Box(
                            modifier = Modifier.width(66.dp),
                            contentAlignment = Alignment.CenterEnd
                        ) {
                            Text(
                                text = if (isSelected) "Selected" else "Select",
                                fontSize = 12.sp,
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
 * PAGE 3: STATUS & LOGS SECTION (Compact 3-column status strip + clean event & error logs)
 */
@Composable
private fun StatusAndLogsSectionPage(
    uiState: AutoHotspotUiState,
    onRunInternalTests: () -> Unit,
    onPauseAccessibility: () -> Unit,
    onClearLogs: () -> Unit
) {
    // Compact 3-Column Status Strip + 1-line latest event note
    OceanGlassCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CompactStatusCell(
                    label = "Hotspot",
                    value = if (uiState.isHotspotActive) "ON" else "OFF",
                    highlight = uiState.isHotspotActive,
                    modifier = Modifier.weight(1f)
                )
                CompactStatusCell(
                    label = "Bluetooth",
                    value = when {
                        uiState.targetDeviceAddress.isBlank() -> "None"
                        uiState.isTargetBluetoothConnected -> "Connected"
                        else -> "Waiting"
                    },
                    highlight = uiState.isTargetBluetoothConnected,
                    modifier = Modifier.weight(1f)
                )
                CompactStatusCell(
                    label = "Engine",
                    value = when {
                        uiState.isBankSafeModeActive -> "Bank-Safe"
                        uiState.isAccessibilityEnabled -> "Ready"
                        else -> "Setup"
                    },
                    highlight = uiState.isBankSafeModeActive || uiState.isAccessibilityEnabled,
                    modifier = Modifier.weight(1f)
                )
            }

            OceanHairlineDivider()

            Text(
                text = uiState.lastEventMessage,
                fontSize = 12.sp,
                color = TextSecondaryCyan,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    // Compact Logs Header with inline Pause (when non-Bank-Safe), Self-Test & Clear actions
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Logs",
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = TextPrimaryWhite
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!uiState.isBankSafeModeActive && uiState.isAccessibilityEnabled) {
                TextButton(
                    onClick = onPauseAccessibility,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Text(
                        text = "Pause",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = CoralErrorLight,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            TextButton(
                onClick = onRunInternalTests,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
            ) {
                Text(
                    text = "Self-Test",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = CyanHighlightLight,
                    maxLines = 1,
                    softWrap = false
                )
            }
            if (uiState.logs.isNotEmpty()) {
                TextButton(
                    onClick = onClearLogs,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Text(
                        text = "Clear",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = TextSecondaryCyan,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }

    // Clean Error & Event Logs List
    OceanGlassCard {
        if (uiState.logs.isEmpty()) {
            Text(
                text = "No events yet.",
                fontSize = 13.sp,
                color = TextSecondaryCyan,
                modifier = Modifier.padding(vertical = 4.dp)
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                uiState.logs.forEachIndexed { index, item ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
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
                                    modifier = Modifier.size(15.dp)
                                )
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = item.title,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (item.isError) CoralErrorLight else TextPrimaryWhite,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = item.detail,
                                    fontSize = 12.sp,
                                    color = TextSecondaryCyan,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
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

                    if (index < uiState.logs.lastIndex) {
                        OceanHairlineDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactStatusCell(
    label: String,
    value: String,
    highlight: Boolean,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            color = TextSecondaryCyan,
            maxLines = 1,
            softWrap = false
        )
        Text(
            text = value,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (highlight) CyanHighlightLight else TextPrimaryWhite,
            maxLines = 1,
            softWrap = false
        )
    }
}

/**
 * Minimalist 3-Tab Bottom Navigation Bar with equal 1/3 tab widths and overlay count badges
 * so icons and labels never shift horizontally when counts change.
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
                    .padding(horizontal = 8.dp, vertical = 8.dp),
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
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectPage(page) }
                            .padding(vertical = 6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(42.dp)
                                .height(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = page.icon,
                                contentDescription = page.title,
                                tint = if (selected) CyanHighlightLight else TextSecondaryCyan.copy(alpha = 0.55f),
                                modifier = Modifier.size(22.dp)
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
            .clip(RoundedCornerShape(18.dp))
            .background(GlassCardBg)
            .border(
                width = 1.dp,
                color = GlassCardBorder,
                shape = RoundedCornerShape(18.dp)
            )
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        content()
    }
}

@Composable
private fun OceanHairlineDivider() {
    HorizontalDivider(
        thickness = 1.dp,
        color = GlassCardBorder.copy(alpha = 0.30f)
    )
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
