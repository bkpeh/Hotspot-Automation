package com.autohotspot.app

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Accessibility Automation Engine (`HotspotAccessibilityService`) implementing a strict
 * Finite State Machine (FSM) with a hard 5-second global timeout and a 3-second Quick Settings
 * tile discovery circuit breaker:
 *
 *   `IDLE` -> `EXPANDING_QS` -> `FINDING_TILE` -> `TOGGLING` -> `DISMISSING_QS` -> `IDLE`
 */
class HotspotAccessibilityService : AccessibilityService() {

    enum class FsmState {
        IDLE,
        EXPANDING_QS,
        FINDING_TILE,
        TOGGLING,
        DISMISSING_QS
    }

    enum class TargetHotspotState(val targetEnabled: Boolean) {
        TARGET_ON(true),
        TARGET_OFF(false)
    }

    data class FsmExecutionResult(
        val success: Boolean,
        val targetState: TargetHotspotState,
        val clickedTile: Boolean,
        val matchedLabel: String = "",
        val message: String,
        val trace: List<String>
    )

    companion object {
        private const val TAG = "HotspotAccessibilitySvc"

        /** Hard 5-second global FSM timeout to prevent hanging or stray clicks */
        const val GLOBAL_FSM_TIMEOUT_MS = 5_000L

        /** 3-second circuit breaker if the Hotspot tile is not on the first Quick Settings page */
        const val TILE_SEARCH_CIRCUIT_BREAKER_MS = 3_000L

        /** 300ms settle delay after toggling before dismissing the Quick Settings shade */
        const val POST_TOGGLE_DISMISS_DELAY_MS = 300L

        /** Case-insensitive OEM Quick Settings labels for Mobile Hotspot */
        val HOTSPOT_OEM_TILE_LABELS: List<String> = listOf(
            "hotspot",
            "portable hotspot",
            "mobile hotspot",
            "wi-fi hotspot",
            "tethering"
        )

        @Volatile
        private var activeInstance: HotspotAccessibilityService? = null

        private val _fsmStateFlow = MutableStateFlow(FsmState.IDLE)
        val fsmStateFlow: StateFlow<FsmState> = _fsmStateFlow.asStateFlow()

        fun isServiceConnected(): Boolean = activeInstance != null

        /**
         * Verifies whether [HotspotAccessibilityService] is enabled in Android Accessibility Settings.
         */
        fun isAccessibilityServiceEnabled(context: Context): Boolean {
            if (activeInstance != null) return true
            val expectedComponent = ComponentName(context, HotspotAccessibilityService::class.java)
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            return enabledServices.split(':')
                .mapNotNull { ComponentName.unflattenFromString(it) }
                .any { it == expectedComponent }
        }

        fun openAccessibilitySettings(context: Context) {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
        }

        /**
         * Asynchronously triggers the Quick Settings Accessibility FSM for [targetState].
         */
        fun triggerHotspotToggle(
            targetState: TargetHotspotState,
            onResult: ((FsmExecutionResult) -> Unit)? = null
        ): Boolean {
            val service = activeInstance ?: return false
            service.startFsmSequence(targetState, onResult)
            return true
        }

        /**
         * Blocking helper (with hard 5.5s cap) used by [HotspotController] on background I/O threads.
         */
        fun executeToggleBlocking(targetState: TargetHotspotState): FsmExecutionResult? {
            val service = activeInstance ?: return null
            val latch = CountDownLatch(1)
            val holder = AtomicReference<FsmExecutionResult?>(null)

            service.startFsmSequence(targetState) { result ->
                holder.set(result)
                latch.countDown()
            }

            latch.await(GLOBAL_FSM_TIMEOUT_MS + 600L, TimeUnit.MILLISECONDS)
            return holder.get()
        }

        /**
         * Coroutine-friendly suspend wrapper around [triggerHotspotToggle].
         */
        suspend fun executeToggleSuspend(targetState: TargetHotspotState): FsmExecutionResult? {
            val service = activeInstance ?: return null
            val deferred = CompletableDeferred<FsmExecutionResult>()
            service.startFsmSequence(targetState) { result ->
                if (!deferred.isCompleted) {
                    deferred.complete(result)
                }
            }
            return deferred.await()
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val fsmLock = Any()

    @Volatile
    private var currentState: FsmState = FsmState.IDLE

    @Volatile
    private var activeTarget: TargetHotspotState? = null

    private var activeCallback: ((FsmExecutionResult) -> Unit)? = null
    private val currentTrace = mutableListOf<String>()
    private var shadeExpandedInSession = false
    private var activeWakeLock: PowerManager.WakeLock? = null

    private val globalTimeoutRunnable = Runnable {
        onGlobalTimeoutElapsed()
    }

    private val circuitBreakerRunnable = Runnable {
        onTileCircuitBreakerElapsed()
    }

    private val dismissShadeRunnable = Runnable {
        performDismissAndResetToIdle(
            success = true,
            clickedTile = lastActionClickedTile,
            matchedLabel = lastMatchedLabel,
            message = lastCompletionMessage
        )
    }

    private var lastActionClickedTile: Boolean = false
    private var lastMatchedLabel: String = ""
    private var lastCompletionMessage: String = ""

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
        transitionTo(FsmState.IDLE)
        Log.i(TAG, "HotspotAccessibilityService connected and ready (FSM = IDLE)")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        abortAndResetToIdle("Accessibility service unbound")
        activeInstance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        abortAndResetToIdle("Accessibility service destroyed")
        activeInstance = null
        super.onDestroy()
    }

    override fun onInterrupt() {
        abortAndResetToIdle("Accessibility service interrupted by system")
    }

    /**
     * Step 3: On `TYPE_WINDOW_STATE_CHANGED` or `TYPE_WINDOW_CONTENT_CHANGED`, inspect the active
     * Quick Settings window if the FSM is currently in `EXPANDING_QS` or `FINDING_TILE`.
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            return
        }

        // Ignore events originating from our own application UI so we never match text in AutoHotspot
        val pkgName = event.packageName?.toString().orEmpty()
        if (pkgName.equals(packageName, ignoreCase = true)) {
            return
        }

        val snapshotState = currentState
        if (snapshotState != FsmState.EXPANDING_QS && snapshotState != FsmState.FINDING_TILE) {
            return
        }

        inspectActiveWindowForHotspotTile()
    }

    /**
     * Entry point for the 5-state FSM:
     * `IDLE` -> `EXPANDING_QS` -> `FINDING_TILE` -> `TOGGLING` -> `DISMISSING_QS` -> `IDLE`
     */
    private fun startFsmSequence(
        targetState: TargetHotspotState,
        onResult: ((FsmExecutionResult) -> Unit)?
    ) {
        mainHandler.post {
            synchronized(fsmLock) {
                if (currentState != FsmState.IDLE) {
                    val busyTrace = listOf("FSM busy in state $currentState; rejecting overlapping trigger")
                    onResult?.invoke(
                        FsmExecutionResult(
                            success = false,
                            targetState = targetState,
                            clickedTile = false,
                            message = "Accessibility FSM is currently busy ($currentState)",
                            trace = busyTrace
                        )
                    )
                    return@post
                }

                currentTrace.clear()
                activeTarget = targetState
                activeCallback = onResult
                shadeExpandedInSession = false
                lastActionClickedTile = false
                lastMatchedLabel = ""
                lastCompletionMessage = ""

                recordTrace("FSM Start: IDLE -> target=${targetState.name}")

                // Arm hard 5-second global timeout immediately
                mainHandler.removeCallbacks(globalTimeoutRunnable)
                mainHandler.postDelayed(globalTimeoutRunnable, GLOBAL_FSM_TIMEOUT_MS)

                // Step 1: Verify screen is awake (acquire brief wake lock if needed, or abort if locked)
                if (!verifyScreenAwakeAndUnlocked()) {
                    return@post
                }

                // Step 2: Transition to EXPANDING_QS and expand Quick Settings shade
                transitionTo(FsmState.EXPANDING_QS)
                val qsOpened = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
                if (!qsOpened) {
                    abortAndResetToIdle(
                        reason = "performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS) returned false",
                        dismissShade = false
                    )
                    return@post
                }

                shadeExpandedInSession = true
                transitionTo(FsmState.FINDING_TILE)

                // Arm 3-second circuit breaker if Hotspot tile is not found on first QS page
                mainHandler.removeCallbacks(circuitBreakerRunnable)
                mainHandler.postDelayed(circuitBreakerRunnable, TILE_SEARCH_CIRCUIT_BREAKER_MS)

                // Also schedule proactive window scans at 220ms and 500ms in case window events coalesce
                mainHandler.postDelayed({
                    if (currentState == FsmState.FINDING_TILE) {
                        inspectActiveWindowForHotspotTile()
                    }
                }, 220L)
                mainHandler.postDelayed({
                    if (currentState == FsmState.FINDING_TILE) {
                        inspectActiveWindowForHotspotTile()
                    }
                }, 500L)
            }
        }
    }

    /**
     * Step 1: Verify the screen is awake (acquire a brief [PowerManager] wake lock if needed)
     * and abort cleanly if the device is securely locked and Quick Settings cannot be toggled.
     */
    @Suppress("DEPRECATION")
    private fun verifyScreenAwakeAndUnlocked(): Boolean {
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager

        val isInteractive = powerManager?.isInteractive ?: true
        if (!isInteractive && powerManager != null) {
            runCatching {
                val wakeLock = powerManager.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "AutoHotspot:QsAccessibilityWakeLock"
                ).apply {
                    setReferenceCounted(false)
                    acquire(GLOBAL_FSM_TIMEOUT_MS)
                }
                activeWakeLock = wakeLock
                recordTrace("Step 1: Screen was asleep — acquired 5s brief WakeLock")
            }.onFailure { e ->
                recordTrace("Step 1: WakeLock warning (${e.javaClass.simpleName})")
            }
        } else {
            recordTrace("Step 1: Screen is awake (isInteractive=true)")
        }

        val isDeviceLocked = keyguardManager?.isDeviceLocked == true ||
            keyguardManager?.isKeyguardLocked == true
        if (isDeviceLocked) {
            recordTrace("Step 1: Device is locked (Keyguard active) — aborting cleanly")
            BluetoothMonitorService.appendLog(
                title = "Accessibility Aborted (Device Locked)",
                detail = "Screen is locked and Quick Settings Hotspot tile cannot be toggled while locked.",
                isError = true
            )
            abortAndResetToIdle(
                reason = "Aborted cleanly: device is locked and Quick Settings cannot be toggled",
                dismissShade = false
            )
            return false
        }

        return true
    }

    /**
     * Steps 3, 4, 5, 6: Recursively traverse `rootInActiveWindow` (`AccessibilityNodeInfo`),
     * match the Hotspot tile across OEM labels, inspect its current state, click if needed,
     * wait 300ms, dismiss the shade, recycle all nodes, and reset to `IDLE`.
     */
    private fun inspectActiveWindowForHotspotTile() {
        synchronized(fsmLock) {
            if (currentState != FsmState.EXPANDING_QS && currentState != FsmState.FINDING_TILE) {
                return
            }
            if (currentState == FsmState.EXPANDING_QS) {
                transitionTo(FsmState.FINDING_TILE)
            }

            val target = activeTarget ?: return
            val allocatedNodes = mutableListOf<AccessibilityNodeInfo>()

            try {
                val rootNode = rootInActiveWindow ?: return
                allocatedNodes.add(rootNode)

                // Ignore our own app window if Quick Settings shade has not taken focus yet
                if (rootNode.packageName?.toString().equals(packageName, ignoreCase = true)) {
                    return
                }

                val match = findHotspotTileNodeRecursive(rootNode, allocatedNodes) ?: return

                // Tile found! Disarm the 3-second tile search circuit breaker
                mainHandler.removeCallbacks(circuitBreakerRunnable)
                transitionTo(FsmState.TOGGLING)

                val matchedNode = match.first
                val matchedLabel = match.second
                val clickableNode = findNearestClickableSelfOrParent(matchedNode, allocatedNodes)

                val currentTileEnabled = inspectTileEnabledState(
                    matchedNode = matchedNode,
                    clickableContainer = clickableNode
                )

                recordTrace(
                    "Step 4-5: Matched tile '$matchedLabel' (detectedState=${
                        when (currentTileEnabled) {
                            true -> "ON"
                            false -> "OFF"
                            null -> "UNKNOWN"
                        }
                    }, target=${if (target.targetEnabled) "ON" else "OFF"})"
                )

                val shouldClick = currentTileEnabled == null || currentTileEnabled != target.targetEnabled
                var clicked = false

                if (shouldClick) {
                    val targetClickNode = clickableNode ?: matchedNode
                    clicked = targetClickNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    recordTrace("Step 5: Executed ACTION_CLICK on tile -> success=$clicked")
                    if (!clicked && targetClickNode !== matchedNode) {
                        clicked = matchedNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        recordTrace("Step 5: Fallback ACTION_CLICK on matchedNode -> success=$clicked")
                    }
                } else {
                    recordTrace("Step 5: Tile state already matches ${target.name} — skipping click")
                }

                // Step 6: Transition to DISMISSING_QS, wait 300ms, then dismiss shade & reset to IDLE
                lastActionClickedTile = clicked
                lastMatchedLabel = matchedLabel
                lastCompletionMessage = if (shouldClick) {
                    "Toggled '$matchedLabel' Quick Settings tile to ${if (target.targetEnabled) "ON" else "OFF"}"
                } else {
                    "'$matchedLabel' Quick Settings tile already ${if (target.targetEnabled) "ON" else "OFF"}"
                }

                transitionTo(FsmState.DISMISSING_QS)
                mainHandler.removeCallbacks(dismissShadeRunnable)
                mainHandler.postDelayed(dismissShadeRunnable, POST_TOGGLE_DISMISS_DELAY_MS)
            } finally {
                recycleAllNodesSafely(allocatedNodes)
            }
        }
    }

    /**
     * Step 4: Recursively traverse [node] and match against case-insensitive OEM labels:
     * `["hotspot", "portable hotspot", "mobile hotspot", "wi-fi hotspot", "tethering"]`.
     */
    private fun findHotspotTileNodeRecursive(
        node: AccessibilityNodeInfo,
        allocatedNodes: MutableList<AccessibilityNodeInfo>
    ): Pair<AccessibilityNodeInfo, String>? {
        val textStr = node.text?.toString().orEmpty()
        val contentDescStr = node.contentDescription?.toString().orEmpty()
        val stateDescStr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            node.stateDescription?.toString().orEmpty()
        } else {
            ""
        }

        val combinedText = "$textStr $contentDescStr $stateDescStr".trim()
        if (combinedText.isNotEmpty()) {
            val lower = combinedText.lowercase()
            val matchedKeyword = HOTSPOT_OEM_TILE_LABELS.firstOrNull { label ->
                lower.contains(label)
            }
            if (matchedKeyword != null) {
                val displayLabel = contentDescStr.ifBlank { textStr }.ifBlank { matchedKeyword }
                return node to displayLabel.take(48)
            }
        }

        val childCount = node.childCount
        for (i in 0 until childCount) {
            val child = node.getChild(i) ?: continue
            allocatedNodes.add(child)
            val found = findHotspotTileNodeRecursive(child, allocatedNodes)
            if (found != null) {
                return found
            }
        }
        return null
    }

    /**
     * Traverses up to the nearest clickable parent node if the matched text node itself is not clickable.
     */
    private fun findNearestClickableSelfOrParent(
        startNode: AccessibilityNodeInfo,
        allocatedNodes: MutableList<AccessibilityNodeInfo>
    ): AccessibilityNodeInfo? {
        val hasClickAction = startNode.actionList.any {
            it.id == AccessibilityNodeInfo.ACTION_CLICK
        }
        if (startNode.isClickable || hasClickAction) {
            return startNode
        }

        var currentParent = startNode.parent
        var depth = 0
        while (currentParent != null && depth < 6) {
            allocatedNodes.add(currentParent)
            val parentHasClick = currentParent.actionList.any {
                it.id == AccessibilityNodeInfo.ACTION_CLICK
            }
            if (currentParent.isClickable || parentHasClick) {
                return currentParent
            }
            currentParent = currentParent.parent
            depth++
        }
        return null
    }

    /**
     * Step 5: Inspect the matched node's state (`isChecked`, `stateDescription`, `contentDescription`)
     * as well as its clickable parent tile container.
     *
     * Returns `true` if ON, `false` if OFF, or `null` if indeterminate.
     */
    private fun inspectTileEnabledState(
        matchedNode: AccessibilityNodeInfo,
        clickableContainer: AccessibilityNodeInfo?
    ): Boolean? {
        val candidates = listOfNotNull(clickableContainer, matchedNode).distinct()

        for (candidate in candidates) {
            if (candidate.isCheckable) {
                return candidate.isChecked
            }
        }

        for (candidate in candidates) {
            val stateDesc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                candidate.stateDescription?.toString().orEmpty()
            } else {
                ""
            }
            val contentDesc = candidate.contentDescription?.toString().orEmpty()
            val text = candidate.text?.toString().orEmpty()

            val parsedFromState = parseOnOffTokens(stateDesc)
            if (parsedFromState != null) return parsedFromState

            val parsedFromContent = parseOnOffTokens(contentDesc)
            if (parsedFromContent != null) return parsedFromContent

            val parsedFromText = parseOnOffTokens(text)
            if (parsedFromText != null) return parsedFromText
        }

        // Fallback: check actual WifiManager SoftAP state if OEM QS tile omits textual state
        val hotspotController = HotspotController(applicationContext)
        return hotspotController.isHotspotEnabled()
    }

    private fun parseOnOffTokens(raw: String): Boolean? {
        if (raw.isBlank()) return null
        val lower = raw.lowercase()
        val offRegex = Regex("\\b(off|inactive|disabled|not active|turned off)\\b")
        val onRegex = Regex("\\b(on|active|enabled|turning on|turned on|connected)\\b")
        return when {
            offRegex.containsMatchIn(lower) -> false
            onRegex.containsMatchIn(lower) -> true
            else -> null
        }
    }

    /**
     * Step 6: Dismiss the Quick Settings shade using `performGlobalAction(GLOBAL_ACTION_BACK)`
     * (with fallback to `GLOBAL_ACTION_HOME`), release any wake lock, and reset state to `IDLE`.
     */
    private fun performDismissAndResetToIdle(
        success: Boolean,
        clickedTile: Boolean,
        matchedLabel: String,
        message: String
    ) {
        synchronized(fsmLock) {
            mainHandler.removeCallbacks(globalTimeoutRunnable)
            mainHandler.removeCallbacks(circuitBreakerRunnable)
            mainHandler.removeCallbacks(dismissShadeRunnable)

            if (shadeExpandedInSession) {
                val backOk = performGlobalAction(GLOBAL_ACTION_BACK)
                if (!backOk) {
                    performGlobalAction(GLOBAL_ACTION_HOME)
                    recordTrace("Step 6: Dismissed Quick Settings shade via GLOBAL_ACTION_HOME")
                } else {
                    recordTrace("Step 6: Dismissed Quick Settings shade via GLOBAL_ACTION_BACK")
                }
                shadeExpandedInSession = false
            }

            releaseWakeLockSafely()

            val target = activeTarget ?: TargetHotspotState.TARGET_ON
            val callback = activeCallback
            transitionTo(FsmState.IDLE)
            recordTrace("Step 6: Reset FSM -> IDLE")

            val traceSnapshot = currentTrace.toList()
            activeTarget = null
            activeCallback = null

            callback?.invoke(
                FsmExecutionResult(
                    success = success,
                    targetState = target,
                    clickedTile = clickedTile,
                    matchedLabel = matchedLabel,
                    message = message,
                    trace = traceSnapshot
                )
            )
        }
    }

    /**
     * Circuit Breaker (3 seconds): If the Hotspot tile is not found within 3 seconds
     * (e.g., user hasn't placed it on the first Quick Settings page), abort, dismiss the shade,
     * log the failure, and reset to `IDLE`.
     */
    private fun onTileCircuitBreakerElapsed() {
        synchronized(fsmLock) {
            if (currentState != FsmState.EXPANDING_QS && currentState != FsmState.FINDING_TILE) {
                return
            }
            val msg = "Circuit Breaker (3s): Hotspot tile not found on the first Quick Settings page. Place the Hotspot tile in your top Quick Settings tiles."
            Log.w(TAG, msg)
            recordTrace(msg)
            BluetoothMonitorService.appendLog(
                title = "Quick Settings Tile Not Found (3s)",
                detail = "Hotspot tile was not found on the first Quick Settings page. Edit Quick Settings and move Hotspot to the top.",
                isError = true
            )
            abortAndResetToIdle(reason = msg, dismissShade = true)
        }
    }

    /**
     * Global Timeout (5 seconds): Hard cap preventing hanging or stray clicks in any state.
     */
    private fun onGlobalTimeoutElapsed() {
        synchronized(fsmLock) {
            if (currentState == FsmState.IDLE) return
            val msg = "Global FSM Timeout (5s) reached while in state $currentState — aborting safely."
            Log.w(TAG, msg)
            recordTrace(msg)
            BluetoothMonitorService.appendLog(
                title = "Accessibility FSM Timeout (5s)",
                detail = msg,
                isError = true
            )
            abortAndResetToIdle(reason = msg, dismissShade = true)
        }
    }

    private fun abortAndResetToIdle(reason: String, dismissShade: Boolean = true) {
        synchronized(fsmLock) {
            mainHandler.removeCallbacks(globalTimeoutRunnable)
            mainHandler.removeCallbacks(circuitBreakerRunnable)
            mainHandler.removeCallbacks(dismissShadeRunnable)

            if (dismissShade && shadeExpandedInSession) {
                transitionTo(FsmState.DISMISSING_QS)
                val backOk = performGlobalAction(GLOBAL_ACTION_BACK)
                if (!backOk) {
                    performGlobalAction(GLOBAL_ACTION_HOME)
                }
                shadeExpandedInSession = false
                recordTrace("Aborted: Dismissed Quick Settings shade")
            }

            releaseWakeLockSafely()

            val target = activeTarget ?: TargetHotspotState.TARGET_ON
            val callback = activeCallback
            transitionTo(FsmState.IDLE)
            recordTrace("Reset FSM -> IDLE ($reason)")

            val traceSnapshot = currentTrace.toList()
            activeTarget = null
            activeCallback = null

            callback?.invoke(
                FsmExecutionResult(
                    success = false,
                    targetState = target,
                    clickedTile = false,
                    message = reason,
                    trace = traceSnapshot
                )
            )
        }
    }

    private fun transitionTo(newState: FsmState) {
        val prevState = currentState
        currentState = newState
        _fsmStateFlow.value = newState
        if (prevState != newState) {
            recordTrace("FSM Transition: $prevState -> $newState")
        }
    }

    private fun recordTrace(line: String) {
        Log.d(TAG, line)
        currentTrace.add(line)
    }

    private fun releaseWakeLockSafely() {
        val lock = activeWakeLock ?: return
        activeWakeLock = null
        runCatching {
            if (lock.isHeld) {
                lock.release()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun recycleAllNodesSafely(nodes: List<AccessibilityNodeInfo>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            for (node in nodes.asReversed()) {
                runCatching { node.recycle() }
            }
        }
    }
}
