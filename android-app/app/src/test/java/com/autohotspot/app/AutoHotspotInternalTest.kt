package com.autohotspot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Comprehensive JUnit 4 Functional & Branch-Coverage Test Suite for AutoHotspot v3.4.0:
 *  1. Play Protect compliance, SystemUI privacy boundary, and FSM timeout invariants.
 *  2. Trigger Engine MAC address validation, normalization & redaction.
 *  3. All 5 OEM Quick Settings tile label matchers & negative cases.
 *  4. Tile state inspection (all ON/OFF/unknown tokens) & full 6-case idempotency matrix.
 *  5. 5-State Finite State Machine across every execution path (TARGET_ON, TARGET_OFF,
 *     idempotent skip, 3s circuit breaker, locked-screen abort, HyperOS gesture fallback,
 *     and honest failure when both click and gesture fail).
 *  6. HyperOS bounds validation, tile sizing, and tap coordinate clamping.
 *  7. Banking App Guard classification and close-transition state machine across all overlays.
 */
class AutoHotspotInternalTest {

    @Test
    fun testPlayProtectCleanArchitectureAndTimeouts() {
        val report = HotspotAccessibilityService.runInternalSelfTestSuite()
        assertTrue("All 5 internal self-tests must pass", report.allPassed)
        assertEquals(5, report.passedCount)
        assertEquals(5, report.totalCount)
        assertEquals(5_000L, HotspotAccessibilityService.GLOBAL_FSM_TIMEOUT_MS)
        assertEquals(3_000L, HotspotAccessibilityService.TILE_SEARCH_CIRCUIT_BREAKER_MS)
        assertEquals(300L, HotspotAccessibilityService.POST_TOGGLE_DISMISS_DELAY_MS)
    }

    @Test
    fun testBluetoothTriggerMacValidationAndRedaction() {
        assertTrue(SecurityValidator.isValidMacAddress("C4:98:5C:3A:11:40"))
        assertTrue(SecurityValidator.isValidMacAddress("a4:c1:38:9f:22:10"))
        assertTrue(SecurityValidator.isValidMacAddress("  D0:27:88:3C:5A:E1  "))
        assertFalse(SecurityValidator.isValidMacAddress("INVALID_MAC"))
        assertFalse(SecurityValidator.isValidMacAddress("C4:98:5C:3A:11"))
        assertFalse(SecurityValidator.isValidMacAddress(""))
        assertFalse(SecurityValidator.isValidMacAddress(null))
        assertEquals("XX:XX:XX:XX:11:40", SecurityValidator.redactMacAddress("C4:98:5C:3A:11:40"))
        assertEquals("INVALID-MAC", SecurityValidator.redactMacAddress("not-a-mac"))
    }

    @Test
    fun testOemHotspotTileSubstringMatching() {
        val expectedMatches = listOf(
            "Hotspot",
            "Portable hotspot",
            "Mobile Hotspot",
            "Wi-Fi hotspot, Off",
            "Tethering & portable hotspot",
            "TETHERING"
        )
        for (label in expectedMatches) {
            assertNotNull(
                "Expected OEM label '$label' to match",
                HotspotAccessibilityService.matchHotspotTileKeyword(label)
            )
        }

        val nonMatches = listOf("", "   ", "Wi-Fi", "Bluetooth", "Mobile data", "Flashlight", "Location")
        for (label in nonMatches) {
            assertNull(
                "Expected non-hotspot label '$label' not to match",
                HotspotAccessibilityService.matchHotspotTileKeyword(label)
            )
        }
    }

    @Test
    fun testTileStateInspectionAndClickDecisionFullMatrix() {
        // OFF tokens
        assertEquals(false, HotspotAccessibilityService.parseOnOffTokens("Mobile Hotspot, Off"))
        assertEquals(false, HotspotAccessibilityService.parseOnOffTokens("Inactive"))
        assertEquals(false, HotspotAccessibilityService.parseOnOffTokens("Disabled"))
        assertEquals(false, HotspotAccessibilityService.parseOnOffTokens("Not active"))
        assertEquals(false, HotspotAccessibilityService.parseOnOffTokens("Turned off"))

        // ON tokens
        assertEquals(true, HotspotAccessibilityService.parseOnOffTokens("Portable hotspot, On"))
        assertEquals(true, HotspotAccessibilityService.parseOnOffTokens("Active, 1 device connected"))
        assertEquals(true, HotspotAccessibilityService.parseOnOffTokens("Enabled"))
        assertEquals(true, HotspotAccessibilityService.parseOnOffTokens("Turning on"))
        assertEquals(true, HotspotAccessibilityService.parseOnOffTokens("Turned on"))
        assertEquals(true, HotspotAccessibilityService.parseOnOffTokens("Connected"))

        // Unknown / blank tokens
        assertNull(HotspotAccessibilityService.parseOnOffTokens(""))
        assertNull(HotspotAccessibilityService.parseOnOffTokens("   "))
        assertNull(HotspotAccessibilityService.parseOnOffTokens("Hotspot"))

        // Full 6-case truth table for shouldClickTileForTarget
        assertTrue(
            HotspotAccessibilityService.shouldClickTileForTarget(
                currentEnabled = false,
                targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_ON
            )
        )
        assertTrue(
            HotspotAccessibilityService.shouldClickTileForTarget(
                currentEnabled = true,
                targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_OFF
            )
        )
        assertFalse(
            HotspotAccessibilityService.shouldClickTileForTarget(
                currentEnabled = true,
                targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_ON
            )
        )
        assertFalse(
            HotspotAccessibilityService.shouldClickTileForTarget(
                currentEnabled = false,
                targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_OFF
            )
        )
        assertTrue(
            HotspotAccessibilityService.shouldClickTileForTarget(
                currentEnabled = null,
                targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_ON
            )
        )
        assertTrue(
            HotspotAccessibilityService.shouldClickTileForTarget(
                currentEnabled = null,
                targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_OFF
            )
        )
    }

    @Test
    fun testFiveStateFsmExecutionAllPathsAndCircuitBreaker() {
        // 1. Happy path TARGET_ON when tile is currently OFF
        val turnOnRes = HotspotAccessibilityService.simulateFsmDryRun(
            targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_ON,
            screenLocked = false,
            tileLabelOnFirstPage = "Mobile Hotspot",
            initialTileEnabled = false
        )
        assertTrue(turnOnRes.success)
        assertTrue(turnOnRes.clickedTile)
        assertEquals("Mobile Hotspot", turnOnRes.matchedLabel)
        assertTrue(turnOnRes.trace.contains("FSM Transition: IDLE -> EXPANDING_QS"))
        assertTrue(turnOnRes.trace.contains("FSM Transition: EXPANDING_QS -> FINDING_TILE"))
        assertTrue(turnOnRes.trace.contains("FSM Transition: FINDING_TILE -> TOGGLING"))
        assertTrue(turnOnRes.trace.contains("FSM Transition: TOGGLING -> DISMISSING_QS"))
        assertTrue(turnOnRes.trace.contains("FSM Transition: DISMISSING_QS -> IDLE"))

        // 2. Happy path TARGET_OFF when tile is currently ON
        val turnOffRes = HotspotAccessibilityService.simulateFsmDryRun(
            targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_OFF,
            screenLocked = false,
            tileLabelOnFirstPage = "Portable hotspot",
            initialTileEnabled = true
        )
        assertTrue(turnOffRes.success)
        assertTrue(turnOffRes.clickedTile)

        // 3. Idempotent TARGET_ON when tile is already ON (skips click)
        val skipOnRes = HotspotAccessibilityService.simulateFsmDryRun(
            targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_ON,
            screenLocked = false,
            tileLabelOnFirstPage = "Portable hotspot",
            initialTileEnabled = true
        )
        assertTrue(skipOnRes.success)
        assertFalse(skipOnRes.clickedTile)

        // 4. Idempotent TARGET_OFF when tile is already OFF (skips click)
        val skipOffRes = HotspotAccessibilityService.simulateFsmDryRun(
            targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_OFF,
            screenLocked = false,
            tileLabelOnFirstPage = "Hotspot",
            initialTileEnabled = false
        )
        assertTrue(skipOffRes.success)
        assertFalse(skipOffRes.clickedTile)

        // 5. 3-second circuit breaker when Hotspot tile is missing or null on first QS page
        val circuitBreakerRes = HotspotAccessibilityService.simulateFsmDryRun(
            targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_ON,
            screenLocked = false,
            tileLabelOnFirstPage = "Wi-Fi",
            initialTileEnabled = false
        )
        assertFalse(circuitBreakerRes.success)
        assertFalse(circuitBreakerRes.clickedTile)
        assertTrue(circuitBreakerRes.message.contains("Circuit Breaker (3s)"))

        val nullTileRes = HotspotAccessibilityService.simulateFsmDryRun(
            targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_ON,
            screenLocked = false,
            tileLabelOnFirstPage = null,
            initialTileEnabled = false
        )
        assertFalse(nullTileRes.success)
        assertFalse(nullTileRes.clickedTile)

        // 6. Black/locked screen: wakes, toggles Hotspot OFF on lock screen, and re-locks screen
        val lockedToggleRes = HotspotAccessibilityService.simulateFsmDryRun(
            targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_OFF,
            screenLocked = true,
            screenAsleep = true,
            tileLabelOnFirstPage = "Hotspot",
            initialTileEnabled = true,
            requiresLockScreenSwipeFallback = true
        )
        assertTrue(lockedToggleRes.success)
        assertTrue(lockedToggleRes.clickedTile)
        assertTrue(lockedToggleRes.relockedScreen)
        assertTrue(lockedToggleRes.trace.any { it.contains("GLOBAL_ACTION_LOCK_SCREEN") })
        assertTrue(lockedToggleRes.trace.any { it.contains("top-right Control Center swipe-down fallback") })

        // 7. Unlocked screen MUST NOT re-lock the user's phone
        assertFalse(turnOnRes.relockedScreen)
        assertFalse(HotspotAccessibilityService.shouldRelockAfterSession(false, false))
        assertTrue(HotspotAccessibilityService.shouldRelockAfterSession(true, false))
        assertTrue(HotspotAccessibilityService.shouldRelockAfterSession(false, true))
        assertTrue(HotspotAccessibilityService.shouldRelockAfterSession(true, true))

        // 8. Blocked lock-screen Quick Settings: cleanly re-locks and queues instant unlock retry
        val lockedBlockedRes = HotspotAccessibilityService.simulateFsmDryRun(
            targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_OFF,
            screenLocked = true,
            screenAsleep = true,
            tileLabelOnFirstPage = "Hotspot",
            initialTileEnabled = true,
            lockScreenQsAvailable = false
        )
        assertFalse(lockedBlockedRes.success)
        assertFalse(lockedBlockedRes.clickedTile)
        assertTrue(lockedBlockedRes.relockedScreen)
        assertTrue(lockedBlockedRes.message.contains("queued retry on unlock"))

        // 9. Lock-screen top-right swipe coordinates stay clamped within screen bounds
        val (swipeStart, swipeEnd) = HotspotAccessibilityService.computeLockScreenSwipePoints(1080, 2400)
        assertTrue(swipeStart.first > 800f && swipeStart.first < 1080f)
        assertTrue(swipeStart.second < 100f)
        assertTrue(swipeEnd.second > 900f && swipeEnd.second < 2400f)
    }

    @Test
    fun testHyperOsBoundsAndGestureFallback() {
        // Invalid & off-screen rects rejected
        assertFalse(
            HotspotAccessibilityService.isValidOnScreenRect(
                left = 1200, top = 200, right = 1400, bottom = 400,
                screenWidth = 1080, screenHeight = 2400
            )
        )
        assertFalse(
            HotspotAccessibilityService.isValidOnScreenRect(
                left = -300, top = 200, right = -50, bottom = 400,
                screenWidth = 1080, screenHeight = 2400
            )
        )
        assertFalse(
            HotspotAccessibilityService.isValidOnScreenRect(
                left = 0, top = 0, right = 0, bottom = 0,
                screenWidth = 1080, screenHeight = 2400
            )
        )
        assertFalse(
            HotspotAccessibilityService.isValidOnScreenRect(
                left = 100, top = 100, right = 200, bottom = 200,
                screenWidth = 0, screenHeight = 2400
            )
        )

        // Valid tile rect vs full-screen container
        assertTrue(
            HotspotAccessibilityService.isTileSizedRect(
                left = 80, top = 500, right = 300, bottom = 740,
                screenWidth = 1080, screenHeight = 2400
            )
        )
        assertFalse(
            HotspotAccessibilityService.isTileSizedRect(
                left = 0, top = 0, right = 1080, bottom = 2400,
                screenWidth = 1080, screenHeight = 2400
            )
        )

        // TextView label below HyperOS icon aims at the icon region (~42% from parent top)
        val (tapX, tapY) = HotspotAccessibilityService.computeTileTapPoint(
            nodeLeft = 100, nodeTop = 690, nodeRight = 280, nodeBottom = 735,
            parentLeft = 80, parentTop = 500, parentRight = 300, parentBottom = 740,
            screenWidth = 1080, screenHeight = 2400,
            isTextLabel = true
        )
        assertEquals(190f, tapX, 0.5f)
        assertTrue("Tap Y ($tapY) should land on icon above label", tapY < 640f && tapY > 560f)

        // Direct icon / tile container (isTextLabel = false) aims at center
        val (centerX, centerY) = HotspotAccessibilityService.computeTileTapPoint(
            nodeLeft = 80, nodeTop = 500, nodeRight = 300, nodeBottom = 740,
            parentLeft = null, parentTop = null, parentRight = null, parentBottom = null,
            screenWidth = 1080, screenHeight = 2400,
            isTextLabel = false
        )
        assertEquals(190f, centerX, 0.5f)
        assertEquals(620f, centerY, 0.5f)

        // Xiaomi 13 Ultra (HyperOS): ACTION_CLICK returns false -> dispatchGesture fallback succeeds
        val hyperOsRes = HotspotAccessibilityService.simulateFsmDryRun(
            targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_ON,
            screenLocked = false,
            tileLabelOnFirstPage = "Hotspot",
            initialTileEnabled = false,
            actionClickSucceeds = false,
            gestureFallbackSucceeds = true
        )
        assertTrue(hyperOsRes.success)
        assertTrue(hyperOsRes.clickedTile)
        assertTrue(hyperOsRes.trace.any { it.contains("ACTION_CLICK on tile -> success=false") })
        assertTrue(hyperOsRes.trace.any { it.contains("Touch gesture tap completed -> success=true") })

        // Honest failure: if both ACTION_CLICK and gesture fail, success MUST be false (no false positive)
        val bothFailedRes = HotspotAccessibilityService.simulateFsmDryRun(
            targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_ON,
            screenLocked = false,
            tileLabelOnFirstPage = "Hotspot",
            initialTileEnabled = false,
            actionClickSucceeds = false,
            gestureFallbackSucceeds = false
        )
        assertFalse(bothFailedRes.success)
        assertFalse(bothFailedRes.clickedTile)
    }

    @Test
    fun testBankingAppGuardClassificationAndAllCloseTransitions() {
        // Likely banking / finance / digital identity apps float to top of picker
        assertTrue(BankAppGuard.isLikelyBankingApp("DBS digibank", "com.dbs.sg.dbsmbanking"))
        assertTrue(BankAppGuard.isLikelyBankingApp("OCBC Digital", "com.ocbc.mobile"))
        assertTrue(BankAppGuard.isLikelyBankingApp("UOB TMRW", "com.uob.mightyapp"))
        assertTrue(BankAppGuard.isLikelyBankingApp("Singpass", "sg.ndi.sp"))
        assertTrue(BankAppGuard.isLikelyBankingApp("MariBank", "sg.maribank.app"))
        assertTrue(BankAppGuard.isLikelyBankingApp("Revolut", "com.revolut.revolut"))
        assertFalse(BankAppGuard.isLikelyBankingApp("Spotify", "com.spotify.music"))
        assertFalse(BankAppGuard.isLikelyBankingApp("Google Maps", "com.google.android.apps.maps"))

        val watched = setOf("com.dbs.sg.dbsmbanking", "com.ocbc.mobile")

        // Staying inside the active banking app or switching to another watched bank app
        assertEquals(
            BankAppGuard.BankCloseDecision.STILL_IN_BANK_APP,
            BankAppGuard.evaluateBankCloseTransition(watched, "com.dbs.sg.dbsmbanking", "com.dbs.sg.dbsmbanking")
        )
        assertEquals(
            BankAppGuard.BankCloseDecision.STILL_IN_BANK_APP,
            BankAppGuard.evaluateBankCloseTransition(watched, "com.dbs.sg.dbsmbanking", "com.ocbc.mobile")
        )

        // Blank, null, notification shade, permission dialog, MIUI security, keyboard, and biometric overlays ignored
        val transientOverlays = listOf(
            null,
            "",
            "   ",
            "com.android.systemui",
            "com.google.android.permissioncontroller",
            "com.miui.securitycenter",
            "com.google.android.inputmethod.latin",
            "com.samsung.android.honeyboard.keyboard",
            "com.android.biometric.prompt"
        )
        for (overlay in transientOverlays) {
            assertEquals(
                "Overlay '$overlay' must be ignored",
                BankAppGuard.BankCloseDecision.TRANSIENT_OVERLAY_IGNORED,
                BankAppGuard.evaluateBankCloseTransition(watched, "com.dbs.sg.dbsmbanking", overlay)
            )
        }

        // Returning to Home launcher or another normal app triggers the re-enable prompt
        assertEquals(
            BankAppGuard.BankCloseDecision.LEFT_BANK_APP,
            BankAppGuard.evaluateBankCloseTransition(watched, "com.dbs.sg.dbsmbanking", "com.miui.home")
        )
        assertEquals(
            BankAppGuard.BankCloseDecision.LEFT_BANK_APP,
            BankAppGuard.evaluateBankCloseTransition(watched, "com.dbs.sg.dbsmbanking", "com.whatsapp")
        )
    }
}
