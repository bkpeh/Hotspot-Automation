package com.autohotspot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Automated JUnit 4 Internal Verification Suite for AutoHotspot:
 *  1. Play Protect Compliance (no shell/ADB backdoor classes, strict 5s/3s timeouts).
 *  2. Trigger Engine MAC Address Validation & Redaction (`BluetoothTriggerService`).
 *  3. OEM Quick Settings Tile Substring Matching (`HotspotAccessibilityService`).
 *  4. Tile State Inspection & Idempotent Click Decision (`TARGET_ON` / `TARGET_OFF`).
 *  5. 5-State Finite State Machine (`IDLE -> EXPANDING_QS -> FINDING_TILE -> TOGGLING -> DISMISSING_QS -> IDLE`),
 *     Locked-Screen Clean Abort, and 3-Second Tile Search Circuit Breaker.
 */
class AutoHotspotInternalTest {

    @Test
    fun testPlayProtectCleanArchitectureAndTimeouts() {
        val report = HotspotAccessibilityService.runInternalSelfTestSuite()
        assertTrue("All 5 internal self-tests must pass", report.allPassed)
        assertEquals(5, report.passedCount)
        assertEquals(5_000L, HotspotAccessibilityService.GLOBAL_FSM_TIMEOUT_MS)
        assertEquals(3_000L, HotspotAccessibilityService.TILE_SEARCH_CIRCUIT_BREAKER_MS)
        assertEquals(300L, HotspotAccessibilityService.POST_TOGGLE_DISMISS_DELAY_MS)
    }

    @Test
    fun testBluetoothTriggerMacValidationAndRedaction() {
        assertTrue(SecurityValidator.isValidMacAddress("C4:98:5C:3A:11:40"))
        assertTrue(SecurityValidator.isValidMacAddress("a4:c1:38:9f:22:10"))
        assertFalse(SecurityValidator.isValidMacAddress("INVALID_MAC"))
        assertFalse(SecurityValidator.isValidMacAddress("C4:98:5C:3A:11"))
        assertEquals("XX:XX:XX:XX:11:40", SecurityValidator.redactMacAddress("C4:98:5C:3A:11:40"))
    }

    @Test
    fun testOemHotspotTileSubstringMatching() {
        val expectedMatches = listOf(
            "Hotspot",
            "Portable hotspot",
            "Mobile Hotspot",
            "Wi-Fi hotspot, Off",
            "Tethering"
        )
        for (label in expectedMatches) {
            assertNotNull(
                "Expected OEM label '$label' to match",
                HotspotAccessibilityService.matchHotspotTileKeyword(label)
            )
        }

        val nonMatches = listOf("Wi-Fi", "Bluetooth", "Mobile data", "Flashlight", "Location")
        for (label in nonMatches) {
            assertNull(
                "Expected non-hotspot label '$label' not to match",
                HotspotAccessibilityService.matchHotspotTileKeyword(label)
            )
        }
    }

    @Test
    fun testTileStateInspectionAndClickDecision() {
        assertEquals(false, HotspotAccessibilityService.parseOnOffTokens("Mobile Hotspot, Off"))
        assertEquals(false, HotspotAccessibilityService.parseOnOffTokens("Inactive"))
        assertEquals(true, HotspotAccessibilityService.parseOnOffTokens("Portable hotspot, On"))
        assertEquals(true, HotspotAccessibilityService.parseOnOffTokens("Active, 1 device connected"))

        // Current != Target -> click required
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

        // Current == Target -> skip click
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
    }

    @Test
    fun testFiveStateFsmExecutionAndCircuitBreaker() {
        // 1. Happy path TARGET_ON when tile is currently OFF
        val turnOnRes = HotspotAccessibilityService.simulateFsmDryRun(
            targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_ON,
            screenLocked = false,
            tileLabelOnFirstPage = "Mobile Hotspot",
            initialTileEnabled = false
        )
        assertTrue(turnOnRes.success)
        assertTrue(turnOnRes.clickedTile)
        assertTrue(turnOnRes.trace.contains("FSM Transition: IDLE -> EXPANDING_QS"))
        assertTrue(turnOnRes.trace.contains("FSM Transition: EXPANDING_QS -> FINDING_TILE"))
        assertTrue(turnOnRes.trace.contains("FSM Transition: FINDING_TILE -> TOGGLING"))
        assertTrue(turnOnRes.trace.contains("FSM Transition: TOGGLING -> DISMISSING_QS"))
        assertTrue(turnOnRes.trace.contains("FSM Transition: DISMISSING_QS -> IDLE"))

        // 2. Idempotent TARGET_ON when tile is already ON (skips click)
        val skipClickRes = HotspotAccessibilityService.simulateFsmDryRun(
            targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_ON,
            screenLocked = false,
            tileLabelOnFirstPage = "Portable hotspot",
            initialTileEnabled = true
        )
        assertTrue(skipClickRes.success)
        assertFalse(skipClickRes.clickedTile)

        // 3. 3-second circuit breaker when Hotspot tile is missing from first Quick Settings page
        val circuitBreakerRes = HotspotAccessibilityService.simulateFsmDryRun(
            targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_ON,
            screenLocked = false,
            tileLabelOnFirstPage = "Wi-Fi",
            initialTileEnabled = false
        )
        assertFalse(circuitBreakerRes.success)
        assertFalse(circuitBreakerRes.clickedTile)
        assertTrue(circuitBreakerRes.message.contains("Circuit Breaker (3s)"))

        // 4. Clean abort when device screen is locked
        val lockedRes = HotspotAccessibilityService.simulateFsmDryRun(
            targetState = HotspotAccessibilityService.TargetHotspotState.TARGET_OFF,
            screenLocked = true,
            tileLabelOnFirstPage = "Hotspot",
            initialTileEnabled = true
        )
        assertFalse(lockedRes.success)
        assertFalse(lockedRes.clickedTile)
        assertTrue(lockedRes.message.contains("device is locked"))
    }
}
