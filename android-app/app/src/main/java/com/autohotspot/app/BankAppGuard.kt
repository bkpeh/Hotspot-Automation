package com.autohotspot.app

import android.Manifest
import android.app.AppOpsManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Zero-Debugging Banking App Guard:
 *
 * 1. When a user-selected banking app OPENS while Accessibility is ON,
 *    [HotspotAccessibilityService] checks ONLY `event.packageName` (never screen content) and
 *    calls [handleBankAppOpenedFromAccessibility], which immediately calls `disableSelf()` so
 *    Accessibility turns OFF automatically (0 taps) and posts a quiet status alert.
 *
 * 2. While paused for a banking session (and ONLY while paused — zero idle polling), if the user
 *    granted standard Android Usage Access (a normal Settings switch, zero Debugging/ADB), a
 *    lightweight coroutine watches `UsageStatsManager.queryEvents()` every 1.5s. The moment the
 *    user exits the banking app for >= 2s, AutoHotspot posts a high-priority heads-up notification
 *    prompting the user to tap once to jump directly to Accessibility Settings and turn AutoHotspot
 *    back ON.
 */
object BankAppGuard {

    private const val TAG = "BankAppGuard"
    private const val CHANNEL_PROMPT_ID = "autohotspot_bank_prompt_high"
    private const val CHANNEL_STATUS_ID = "autohotspot_bank_status_low"
    private const val NOTIF_ID_BANK_PAUSED = 4201
    private const val NOTIF_ID_REENABLE_PROMPT = 4202

    private const val POLL_INTERVAL_MS = 1_500L
    private const val CLOSE_CONFIRM_DELAY_MS = 2_000L
    private const val MAX_WATCH_DURATION_MS = 30L * 60L * 1_000L // 30-min battery safety cap

    private val BANKING_KEYWORDS = listOf(
        "bank", "pay", "wallet", "dbs", "posb", "ocbc", "uob", "hsbc", "citi", "chase",
        "maybank", "cimb", "rhb", "scb", "standard chartered", "trust", "maribank", "gxs",
        "wise", "revolut", "grab", "alipay", "singpass", "dbs digibank", "amex", "visa",
        "mastercard", "finance", "invest", "broker", "moomoo", "ibkr", "robinhood", "paypal"
    )

    private val IGNORED_TRANSIENT_PREFIXES = listOf(
        "com.android.systemui",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.miui.securitycenter",
        "com.lbe.security.miui",
        "com.google.android.inputmethod",
        "com.android.inputmethod"
    )

    data class LaunchableAppInfo(
        val packageName: String,
        val label: String,
        val isLikelyBanking: Boolean
    )

    data class BankGuardState(
        val isPausedForBanking: Boolean = false,
        val activeBankPackage: String = "",
        val activeBankLabel: String = "",
        val reenablePromptShown: Boolean = false
    )

    enum class BankCloseDecision {
        STILL_IN_BANK_APP,
        TRANSIENT_OVERLAY_IGNORED,
        LEFT_BANK_APP
    }

    private val guardScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var watchedPackagesCache: Set<String>? = null

    @Volatile
    private var closeWatcherJob: Job? = null

    @Volatile
    private var lastAutoPauseTimestampMs: Long = 0L

    private val _guardState = MutableStateFlow(BankGuardState())
    val guardState: StateFlow<BankGuardState> = _guardState.asStateFlow()

    /**
     * Pure helper: returns true when an app label or package name looks like a banking/wallet app
     * so banking apps float to the top of the Setup Step 4 picker for easy selection.
     */
    fun isLikelyBankingApp(label: String, packageName: String): Boolean {
        val combined = "${label.lowercase()} ${packageName.lowercase()}"
        return BANKING_KEYWORDS.any { combined.contains(it) }
    }

    /**
     * Pure helper: evaluates whether a foreground package change represents leaving the paused
     * banking app, staying inside it, or a transient system overlay (keyboard / notification shade).
     */
    fun evaluateBankCloseTransition(
        watchedBankPackages: Set<String>,
        activeBankPackage: String,
        currentForegroundPackage: String?
    ): BankCloseDecision {
        val fg = currentForegroundPackage?.trim().orEmpty()
        if (fg.isEmpty()) return BankCloseDecision.TRANSIENT_OVERLAY_IGNORED

        if (fg.equals(activeBankPackage, ignoreCase = true) ||
            watchedBankPackages.any { it.equals(fg, ignoreCase = true) }
        ) {
            return BankCloseDecision.STILL_IN_BANK_APP
        }

        val lowerFg = fg.lowercase()
        if (IGNORED_TRANSIENT_PREFIXES.any { lowerFg.startsWith(it) } ||
            lowerFg.contains("keyboard") ||
            lowerFg.contains("inputmethod") ||
            lowerFg.contains("biometric")
        ) {
            return BankCloseDecision.TRANSIENT_OVERLAY_IGNORED
        }

        return BankCloseDecision.LEFT_BANK_APP
    }

    fun updateWatchedPackagesCache(packages: Set<String>) {
        watchedPackagesCache = packages
            .map { it.trim() }
            .filter { SecurityValidator.isValidPackageName(it) }
            .take(SecurityValidator.MAX_WATCHED_BANKING_PACKAGES)
            .toSet()
    }

    /**
     * Microsecond-fast lookup used inside [HotspotAccessibilityService.onAccessibilityEvent]
     * without touching disk or UI trees.
     */
    fun isWatchedBankPackageFast(context: Context, packageName: String?): Boolean {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty() || pkg == context.packageName) return false
        val set = watchedPackagesCache ?: PreferencesRepository(context.applicationContext)
            .getWatchedBankingPackagesSync()
            .also { watchedPackagesCache = it }
        return set.contains(pkg)
    }

    fun hasUsageAccess(context: Context): Boolean {
        return runCatching {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
                ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            }
            if (mode == AppOpsManager.MODE_ALLOWED) {
                true
            } else if (mode == AppOpsManager.MODE_DEFAULT) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.PACKAGE_USAGE_STATS
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                false
            }
        }.getOrDefault(false)
    }

    fun openUsageAccessSettings(context: Context) {
        val appSpecific = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val opened = runCatching {
            context.startActivity(appSpecific)
            true
        }.getOrDefault(false)

        if (!opened) {
            val fallback = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(fallback) }
        }
    }

    /**
     * Lists user-launchable installed apps (via standard Android `<queries>` launcher intent filter,
     * zero `QUERY_ALL_PACKAGES` needed), sorting likely banking apps first, then alphabetically.
     */
    fun loadLaunchableApps(context: Context): List<LaunchableAppInfo> {
        return runCatching {
            val pm = context.packageManager
            val launcherIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    launcherIntent,
                    PackageManager.ResolveInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, 0)
            }

            val seen = mutableSetOf<String>()
            resolved.mapNotNull { info ->
                val pkg = info.activityInfo?.packageName?.trim().orEmpty()
                if (pkg.isEmpty() || pkg == context.packageName || !seen.add(pkg)) {
                    return@mapNotNull null
                }
                val rawLabel = runCatching { info.loadLabel(pm)?.toString().orEmpty() }
                    .getOrDefault("")
                val label = SecurityValidator.sanitizeLabel(rawLabel, fallback = pkg)
                LaunchableAppInfo(
                    packageName = pkg,
                    label = label,
                    isLikelyBanking = isLikelyBankingApp(label, pkg)
                )
            }.sortedWith(
                compareByDescending<LaunchableAppInfo> { it.isLikelyBanking }
                    .thenBy { it.label.lowercase() }
            )
        }.getOrDefault(emptyList())
    }

    fun resolveAppLabel(context: Context, packageName: String): String {
        val safeFallback = SecurityValidator.sanitizeLabel(packageName, fallback = "Banking App")
        return runCatching {
            val pm = context.packageManager
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            val raw = pm.getApplicationLabel(appInfo)?.toString()
            SecurityValidator.sanitizeLabel(raw, fallback = safeFallback)
        }.getOrDefault(safeFallback)
    }

    /**
     * Triggered within milliseconds when [HotspotAccessibilityService] observes a user-selected
     * banking app opening. Calls `disableSelf()` immediately and starts close-detection.
     */
    fun handleBankAppOpenedFromAccessibility(context: Context, packageName: String) {
        val now = System.currentTimeMillis()
        if (now - lastAutoPauseTimestampMs < 1_500L) return
        lastAutoPauseTimestampMs = now

        val appContext = context.applicationContext
        val label = resolveAppLabel(appContext, packageName)

        // Immediately turn Accessibility OFF via Android's built-in disableSelf()
        HotspotAccessibilityService.requestDisableSelf()

        _guardState.value = BankGuardState(
            isPausedForBanking = true,
            activeBankPackage = packageName,
            activeBankLabel = label,
            reenablePromptShown = false
        )

        BluetoothMonitorService.appendLog(
            title = "Bank Guard: Paused for $label",
            detail = "Accessibility auto-turned OFF. Will prompt to re-enable when you exit $label.",
            isError = false
        )

        postPausedStatusNotification(appContext, label)
        startCloseWatcher(appContext, packageName, label)
    }

    /**
     * Triggered by the 1-tap "Pause" button in Status Logs or the "Bank Pause" Quick Settings tile.
     */
    fun handleManualBankPause(context: Context): Boolean {
        val appContext = context.applicationContext
        val disabled = HotspotAccessibilityService.requestDisableSelf()
        val watched = watchedPackagesCache ?: PreferencesRepository(appContext)
            .getWatchedBankingPackagesSync()
            .also { watchedPackagesCache = it }

        _guardState.value = BankGuardState(
            isPausedForBanking = true,
            activeBankPackage = "",
            activeBankLabel = "Banking",
            reenablePromptShown = false
        )

        BluetoothMonitorService.appendLog(
            title = if (disabled) "Accessibility Paused (Bank Mode)" else "Accessibility Already OFF",
            detail = if (disabled) {
                "Disabled for banking apps. Tap the notification or Setup Step 2 when done."
            } else {
                "Accessibility service is already OFF."
            },
            isError = false
        )

        if (disabled) {
            postPausedStatusNotification(appContext, "Banking")
            // If user granted Usage Access and selected banking apps, watch for opening & then closing them
            if (watched.isNotEmpty() && hasUsageAccess(appContext)) {
                startManualSessionCloseWatcher(appContext, watched)
            }
        }
        return disabled
    }

    /**
     * Called automatically when [HotspotAccessibilityService.onServiceConnected] fires so all
     * banking prompts clear and background UsageStats polling stops completely.
     */
    fun onAccessibilityRestored(context: Context) {
        val appContext = context.applicationContext
        stopCloseWatcher()
        val wasPaused = _guardState.value.isPausedForBanking
        _guardState.value = BankGuardState()
        cancelBankNotifications(appContext)
        if (wasPaused) {
            BluetoothMonitorService.appendLog(
                title = "Bank Guard: Accessibility Restored",
                detail = "AutoHotspot automation is active again.",
                isError = false
            )
        }
    }

    fun stopCloseWatcher() {
        closeWatcherJob?.cancel()
        closeWatcherJob = null
    }

    private fun startCloseWatcher(context: Context, bankPackage: String, bankLabel: String) {
        stopCloseWatcher()
        if (!hasUsageAccess(context)) {
            Log.i(TAG, "Usage Access not granted; skipping automatic close prompt for $bankLabel")
            return
        }

        val watched = watchedPackagesCache ?: PreferencesRepository(context)
            .getWatchedBankingPackagesSync()
            .also { watchedPackagesCache = it }

        closeWatcherJob = guardScope.launch {
            val usageStats = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                ?: return@launch

            val startedAt = System.currentTimeMillis()
            var lastQueryMs = startedAt - 2_000L
            var lastKnownForeground = bankPackage
            var leftBankAtMs: Long? = null

            // Brief grace period while the banking app finishes launching
            delay(2_500L)

            while (isActive && System.currentTimeMillis() - startedAt < MAX_WATCH_DURATION_MS) {
                if (HotspotAccessibilityService.isAccessibilityServiceEnabled(context) ||
                    HotspotAccessibilityService.isServiceConnected()
                ) {
                    onAccessibilityRestored(context)
                    return@launch
                }

                val now = System.currentTimeMillis()
                val latestFg = queryLatestForegroundPackage(usageStats, lastQueryMs, now)
                lastQueryMs = (now - 500L).coerceAtLeast(startedAt - 2_000L)

                if (latestFg != null) {
                    lastKnownForeground = latestFg
                }

                val decision = evaluateBankCloseTransition(
                    watchedBankPackages = watched + bankPackage,
                    activeBankPackage = bankPackage,
                    currentForegroundPackage = lastKnownForeground
                )

                when (decision) {
                    BankCloseDecision.STILL_IN_BANK_APP -> {
                        leftBankAtMs = null
                    }
                    BankCloseDecision.TRANSIENT_OVERLAY_IGNORED -> {
                        // Ignore notification shade, keyboards, and biometric dialogs
                    }
                    BankCloseDecision.LEFT_BANK_APP -> {
                        val firstLeft = leftBankAtMs
                        if (firstLeft == null) {
                            leftBankAtMs = now
                        } else if (now - firstLeft >= CLOSE_CONFIRM_DELAY_MS) {
                            postReenablePromptNotification(context, bankLabel)
                            _guardState.value = _guardState.value.copy(reenablePromptShown = true)
                            BluetoothMonitorService.appendLog(
                                title = "Bank Guard: Exited $bankLabel",
                                detail = "Prompted to turn AutoHotspot Accessibility back ON.",
                                isError = false
                            )
                            return@launch
                        }
                    }
                }

                delay(POLL_INTERVAL_MS)
            }
        }
    }

    /**
     * When the user tapped the manual "Pause" button / QS Tile *before* opening their banking app:
     * waits until they enter one of their watched banking apps, then watches for them to exit it
     * and pops the 1-tap "Turn back ON" prompt.
     */
    private fun startManualSessionCloseWatcher(context: Context, watched: Set<String>) {
        stopCloseWatcher()
        closeWatcherJob = guardScope.launch {
            val usageStats = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                ?: return@launch

            val startedAt = System.currentTimeMillis()
            var lastQueryMs = startedAt - 1_000L
            var enteredBankPkg: String? = null
            var enteredBankLabel = "Banking"
            var leftBankAtMs: Long? = null

            while (isActive && System.currentTimeMillis() - startedAt < MAX_WATCH_DURATION_MS) {
                if (HotspotAccessibilityService.isAccessibilityServiceEnabled(context) ||
                    HotspotAccessibilityService.isServiceConnected()
                ) {
                    onAccessibilityRestored(context)
                    return@launch
                }

                val now = System.currentTimeMillis()
                val latestFg = queryLatestForegroundPackage(usageStats, lastQueryMs, now)
                lastQueryMs = (now - 500L).coerceAtLeast(startedAt - 1_000L)

                if (enteredBankPkg == null) {
                    if (latestFg != null && watched.any { it.equals(latestFg, ignoreCase = true) }) {
                        enteredBankPkg = latestFg
                        enteredBankLabel = resolveAppLabel(context, latestFg)
                        _guardState.value = _guardState.value.copy(
                            activeBankPackage = latestFg,
                            activeBankLabel = enteredBankLabel
                        )
                    }
                } else if (latestFg != null) {
                    val decision = evaluateBankCloseTransition(
                        watchedBankPackages = watched,
                        activeBankPackage = enteredBankPkg,
                        currentForegroundPackage = latestFg
                    )
                    when (decision) {
                        BankCloseDecision.STILL_IN_BANK_APP -> leftBankAtMs = null
                        BankCloseDecision.TRANSIENT_OVERLAY_IGNORED -> Unit
                        BankCloseDecision.LEFT_BANK_APP -> {
                            val firstLeft = leftBankAtMs
                            if (firstLeft == null) {
                                leftBankAtMs = now
                            } else if (now - firstLeft >= CLOSE_CONFIRM_DELAY_MS) {
                                postReenablePromptNotification(context, enteredBankLabel)
                                _guardState.value = _guardState.value.copy(reenablePromptShown = true)
                                BluetoothMonitorService.appendLog(
                                    title = "Bank Guard: Exited $enteredBankLabel",
                                    detail = "Prompted to turn AutoHotspot Accessibility back ON.",
                                    isError = false
                                )
                                return@launch
                            }
                        }
                    }
                }

                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private fun queryLatestForegroundPackage(
        usageStats: UsageStatsManager,
        fromMs: Long,
        toMs: Long
    ): String? {
        return runCatching {
            val events = usageStats.queryEvents(fromMs, toMs) ?: return null
            val event = UsageEvents.Event()
            var latestPkg: String? = null
            var latestTime = 0L
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val isForegroundEvent =
                    event.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                        @Suppress("DEPRECATION")
                        (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND)
                if (isForegroundEvent && event.timeStamp >= latestTime) {
                    val pkg = event.packageName
                    if (!pkg.isNullOrBlank()) {
                        latestPkg = pkg
                        latestTime = event.timeStamp
                    }
                }
            }
            latestPkg
        }.getOrNull()
    }

    private fun ensureNotificationChannels(manager: NotificationManager) {
        val promptChannel = NotificationChannel(
            CHANNEL_PROMPT_ID,
            "Banking Guard Re-Enable Prompt",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Prompts you to turn AutoHotspot Accessibility back ON after closing a banking app."
        }
        val statusChannel = NotificationChannel(
            CHANNEL_STATUS_ID,
            "Banking Guard Status",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Quiet status showing AutoHotspot Accessibility is paused for banking."
        }
        manager.createNotificationChannel(promptChannel)
        manager.createNotificationChannel(statusChannel)
    }

    private fun canPostNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun buildOpenAccessibilityPendingIntent(context: Context, requestCode: Int): PendingIntent {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun postPausedStatusNotification(context: Context, bankLabel: String) {
        if (!canPostNotifications(context)) return
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            ensureNotificationChannels(manager)
            val openAccessibilityPi = buildOpenAccessibilityPendingIntent(context, 421)
            val notif = NotificationCompat.Builder(context, CHANNEL_STATUS_ID)
                .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
                .setContentTitle("AutoHotspot paused for $bankLabel")
                .setContentText("Accessibility is OFF. Tap anytime to turn it back ON.")
                .setContentIntent(openAccessibilityPi)
                .addAction(0, "Turn ON", openAccessibilityPi)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
            manager.notify(NOTIF_ID_BANK_PAUSED, notif)
        }
    }

    private fun postReenablePromptNotification(context: Context, bankLabel: String) {
        if (!canPostNotifications(context)) return
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            ensureNotificationChannels(manager)
            manager.cancel(NOTIF_ID_BANK_PAUSED)
            val openAccessibilityPi = buildOpenAccessibilityPendingIntent(context, 422)
            val notif = NotificationCompat.Builder(context, CHANNEL_PROMPT_ID)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("Done with $bankLabel?")
                .setContentText("Tap to turn AutoHotspot Accessibility back ON.")
                .setContentIntent(openAccessibilityPi)
                .addAction(0, "Turn ON", openAccessibilityPi)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .build()
            manager.notify(NOTIF_ID_REENABLE_PROMPT, notif)
        }
    }

    private fun cancelBankNotifications(context: Context) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.cancel(NOTIF_ID_BANK_PAUSED)
            manager.cancel(NOTIF_ID_REENABLE_PROMPT)
        }
    }
}
