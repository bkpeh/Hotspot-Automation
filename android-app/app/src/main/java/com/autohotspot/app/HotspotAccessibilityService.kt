package com.autohotspot.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Stage 5 Rootless Xiaomi 13 Ultra (HyperOS 1.0/2.0 & MIUI 14) Hotspot Auto-Toggler.
 *
 * Why this exists:
 *  - On Xiaomi 13 Ultra running Xiaomi HyperOS (Android 14/15), the OS Mainline Tethering module
 *    blocks unprivileged third-party apps with `TETHER_ERROR_NO_CHANGE_TETHERING_PERMISSION (14)`
 *    unless the user either runs Shizuku (Stage 1) or uses an Accessibility auto-toggler (Stage 5).
 *  - When enabled once in Android Accessibility Settings, this service allows AutoHotspot to turn
 *    the Xiaomi 13 Ultra Portable Hotspot ON/OFF 100% standalone (zero Shizuku, zero PC, zero root)
 *    by opening `TetherSettings`, clicking the Xiaomi `"Portable hotspot"` (`miuix.slidingwidget.widget.SlidingButton`
 *    or `Switch`), verifying hardware activation, and immediately pressing Back (`GLOBAL_ACTION_BACK`).
 *
 * OWASP Security & Privacy Safeguards:
 *  - Scoped strictly to `packageNames="com.android.settings"` in `accessibility_service_config.xml`.
 *  - Remains 100% dormant unless `pendingTargetEnabled != null` within an active 6.5-second toggle window.
 */
class HotspotAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "HotspotA11yService"
        private const val ACTIVE_WINDOW_TIMEOUT_MS = 6_500L
        private const val MIN_CLICK_INTERVAL_MS = 950L
        private const val MAX_CLICK_ATTEMPTS = 2

        @Volatile
        private var instance: HotspotAccessibilityService? = null

        @Volatile
        private var pendingTargetEnabled: Boolean? = null

        @Volatile
        private var requestDeadlineElapsedMs: Long = 0L

        @Volatile
        private var lastClickElapsedMs: Long = 0L

        @Volatile
        private var clickAttempts: Int = 0

        private val MASTER_HOTSPOT_LABELS = listOf(
            "portable hotspot",
            "personal hotspot",
            "wi-fi hotspot",
            "mobile hotspot",
            "use wi-fi hotspot",
            "use hotspot",
            "便携式热点",
            "个人热点",
            "無線基地台",
            "热点"
        )

        private val EXCLUDED_SUBMENU_KEYWORDS = listOf(
            "set up",
            "setup",
            "automatically",
            "one-time",
            "data limit",
            "connected devices",
            "blocklist",
            "share qr",
            "password",
            "network name",
            "security",
            "ap band",
            "bluetooth tethering",
            "usb tethering",
            "ethernet tethering",
            "设置",
            "自动关闭",
            "单次流量",
            "已连接设备",
            "密码"
        )

        fun isServiceEnabled(context: Context): Boolean {
            if (instance != null) return true
            val enabledServices = runCatching {
                Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                )
            }.getOrNull().orEmpty()
            val expectedComponent = "${context.packageName}/${HotspotAccessibilityService::class.java.name}"
            val shortComponent = "${context.packageName}/.${HotspotAccessibilityService::class.java.simpleName}"
            return enabledServices.contains(expectedComponent, ignoreCase = true) ||
                enabledServices.contains(shortComponent, ignoreCase = true)
        }

        /**
         * Initiates an automated Xiaomi HyperOS Portable Hotspot toggle via TetherSettings.
         */
        fun requestToggleHotspot(context: Context, targetEnabled: Boolean): Boolean {
            val activeService = instance
            if (activeService == null && !isServiceEnabled(context)) {
                return false
            }

            pendingTargetEnabled = targetEnabled
            requestDeadlineElapsedMs = SystemClock.elapsedRealtime() + ACTIVE_WINDOW_TIMEOUT_MS
            lastClickElapsedMs = 0L
            clickAttempts = 0

            val launchContext = activeService ?: context
            activeService?.wakeScreenBriefly()

            val launched = launchTetherSettingsScreen(launchContext)
            if (!launched) {
                pendingTargetEnabled = null
                return false
            }

            activeService?.scheduleWindowInspectionLoop()
            return true
        }

        fun launchTetherSettingsScreen(context: Context): Boolean {
            val candidateIntents = listOf(
                Intent(Intent.ACTION_MAIN).apply {
                    component = ComponentName("com.android.settings", "com.android.settings.TetherSettings")
                },
                Intent("android.settings.TETHER_SETTINGS"),
                Intent("android.settings.WIFI_AP_SETTINGS"),
                Intent(Settings.ACTION_WIRELESS_SETTINGS)
            )

            for (candidate in candidateIntents) {
                candidate.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
                val success = runCatching {
                    context.startActivity(candidate)
                    true
                }.getOrDefault(false)
                if (success) return true
            }
            return false
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var hotspotController: HotspotController

    private val inspectionRunnable = object : Runnable {
        override fun run() {
            val target = pendingTargetEnabled ?: return
            if (SystemClock.elapsedRealtime() > requestDeadlineElapsedMs) {
                pendingTargetEnabled = null
                return
            }
            inspectAndToggleHotspotSwitch(target)
            if (pendingTargetEnabled != null) {
                mainHandler.postDelayed(this, 200L)
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        hotspotController = HotspotController(applicationContext)
        instance = this
        Log.i(TAG, "AutoHotspot Xiaomi HyperOS Accessibility Helper connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val target = pendingTargetEnabled ?: return
        if (SystemClock.elapsedRealtime() > requestDeadlineElapsedMs) {
            pendingTargetEnabled = null
            return
        }
        val pkg = event?.packageName?.toString().orEmpty()
        if (pkg.isNotEmpty() && pkg != "com.android.settings") return

        inspectAndToggleHotspotSwitch(target)
    }

    override fun onInterrupt() {
        pendingTargetEnabled = null
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    private fun scheduleWindowInspectionLoop() {
        mainHandler.removeCallbacks(inspectionRunnable)
        mainHandler.postDelayed(inspectionRunnable, 180L)
    }

    @Suppress("DEPRECATION")
    private fun wakeScreenBriefly() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            if (!pm.isInteractive) {
                val wakeLock = pm.newWakeLock(
                    PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "AutoHotspot:HotspotToggleWakeLock"
                )
                wakeLock.acquire(4_500L)
            }
        }
    }

    private fun inspectAndToggleHotspotSwitch(targetEnabled: Boolean) {
        if (!::hotspotController.isInitialized) {
            hotspotController = HotspotController(applicationContext)
        }

        val currentEnabled = hotspotController.isHotspotEnabled()
        val apStateCode = hotspotController.getWifiApStateCode()
        val isTransitioningToTarget = (targetEnabled && (currentEnabled || apStateCode == 12)) ||
            (!targetEnabled && (!currentEnabled || apStateCode == 10))

        // If hardware is already in (or transitioning into) target state after our click, close Settings
        if (currentEnabled == targetEnabled || (clickAttempts > 0 && isTransitioningToTarget)) {
            pendingTargetEnabled = null
            mainHandler.removeCallbacks(inspectionRunnable)
            mainHandler.postDelayed({
                runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }
            }, 220L)
            return
        }

        val now = SystemClock.elapsedRealtime()
        if (clickAttempts >= MAX_CLICK_ATTEMPTS || (now - lastClickElapsedMs) < MIN_CLICK_INTERVAL_MS) {
            return
        }

        val rootNode = rootInActiveWindow ?: return
        if (rootNode.packageName?.toString() != "com.android.settings") return

        // Strategy 1: Find the explicit Xiaomi HyperOS / Android "Portable hotspot" master row
        val matchedLabelNode = findMasterHotspotLabelNode(rootNode)
        if (matchedLabelNode != null) {
            val rowContainer = findClickableRowAncestor(matchedLabelNode)
            val switchNode = findCheckableSwitchInSubtree(rowContainer ?: rootNode)

            // If we can read the switch checked state and it already matches targetEnabled, wait for hardware
            if (switchNode != null && switchNode.isCheckable && switchNode.isChecked == targetEnabled) {
                return
            }

            lastClickElapsedMs = now
            clickAttempts++

            val clicked = performRobustNodeToggle(rowContainer, switchNode, matchedLabelNode)
            if (clicked) {
                Log.i(TAG, "Toggled Xiaomi Portable Hotspot master row (target=$targetEnabled)")
                return
            }
        }

        // Strategy 2: Fallback to first checkable SlidingButton / Switch near the top of TetherSettings
        val firstSwitch = findFirstTopLevelSwitch(rootNode)
        if (firstSwitch != null) {
            if (firstSwitch.isCheckable && firstSwitch.isChecked == targetEnabled) {
                return
            }
            lastClickElapsedMs = now
            clickAttempts++
            val rowAncestor = findClickableRowAncestor(firstSwitch)
            performRobustNodeToggle(rowAncestor, firstSwitch, firstSwitch)
        }
    }

    private fun findMasterHotspotLabelNode(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val rawText = (node.text?.toString() ?: node.contentDescription?.toString()).orEmpty().trim()
        if (rawText.isNotEmpty()) {
            val lower = rawText.lowercase()
            val isExcluded = EXCLUDED_SUBMENU_KEYWORDS.any { lower.contains(it) }
            if (!isExcluded && MASTER_HOTSPOT_LABELS.any { lower == it || lower.startsWith(it) }) {
                return node
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findMasterHotspotLabelNode(child)
            if (found != null) return found
        }
        return null
    }

    private fun findClickableRowAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 5) {
            if (current.isClickable) return current
            current = current.parent
            depth++
        }
        return node.parent
    }

    private fun findCheckableSwitchInSubtree(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        val cls = node.className?.toString().orEmpty()
        if (node.isCheckable ||
            cls.contains("SlidingButton", ignoreCase = true) ||
            cls.contains("Switch", ignoreCase = true) ||
            cls.contains("CheckBox", ignoreCase = true) ||
            cls.contains("ToggleButton", ignoreCase = true)
        ) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findCheckableSwitchInSubtree(child)
            if (found != null) return found
        }
        return null
    }

    private fun findFirstTopLevelSwitch(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val switches = mutableListOf<AccessibilityNodeInfo>()
        collectSwitches(root, switches)
        return switches
            .filter { node ->
                val rect = Rect()
                node.getBoundsInScreen(rect)
                rect.top in 100..1200 && rect.width() > 20 && rect.height() > 20
            }
            .minByOrNull { node ->
                val rect = Rect()
                node.getBoundsInScreen(rect)
                rect.top
            }
    }

    private fun collectSwitches(
        node: AccessibilityNodeInfo,
        out: MutableList<AccessibilityNodeInfo>
    ) {
        val cls = node.className?.toString().orEmpty()
        if (node.isCheckable ||
            cls.contains("SlidingButton", ignoreCase = true) ||
            cls.contains("Switch", ignoreCase = true) ||
            cls.contains("CheckBox", ignoreCase = true)
        ) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectSwitches(child, out)
        }
    }

    /**
     * Actuates a Xiaomi HyperOS `miuix.slidingwidget.widget.SlidingButton` or Android `Switch` using:
     * 1. `ACTION_CLICK` on the clickable preference row container
     * 2. `ACTION_CLICK` on the switch widget itself
     * 3. Screen-coordinate tap gesture (`dispatchGesture`) at the switch/row center
     */
    private fun performRobustNodeToggle(
        rowContainer: AccessibilityNodeInfo?,
        switchNode: AccessibilityNodeInfo?,
        fallbackNode: AccessibilityNodeInfo
    ): Boolean {
        if (switchNode != null && switchNode.isClickable) {
            if (switchNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        }
        if (rowContainer != null && rowContainer.isClickable) {
            if (rowContainer.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        }
        val targetForGesture = switchNode ?: rowContainer ?: fallbackNode
        val rect = Rect()
        targetForGesture.getBoundsInScreen(rect)
        if (!rect.isEmpty && rect.centerX() > 0 && rect.centerY() > 0) {
            val tapPath = Path().apply {
                moveTo(rect.centerX().toFloat(), rect.centerY().toFloat())
            }
            val stroke = GestureDescription.StrokeDescription(tapPath, 0L, 65L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            return dispatchGesture(gesture, null, null)
        }
        return false
    }
}
