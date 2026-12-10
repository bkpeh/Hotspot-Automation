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

    @Test
    fun testHyperOsBoundsAndGestureFallback() {
        // Off-screen / animating tiles must be rejected so we don't click hidden page-2 tiles
        assertFalse(
            HotspotAccessibilityService.isValidOnScreenRect(
                left = 1200, top = 200, right = 1400, bottom = 400,
                screenWidth = 1080, screenHeight = 2400
            )
        )
        assertFalse(
            HotspotAccessibilityService.isValidOnScreenRect(
                left = 0, top = 0, right = 0, bottom = 0,
                screenWidth = 1080, screenHeight = 2400
            )
        )
        assertTrue(
            HotspotAccessibilityService.isTileSizedRect(
                left = 80, top = 500, right = 300, bottom = 740,
                screenWidth = 1080, screenHeight = 2400
            )
        )
        // Full-screen containers are not tile-sized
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
    fun testBankSafeJustInTimeServiceListHelpers() {
        val ownFull = "com.autohotspot.app/com.autohotspot.app.HotspotAccessibilityService"
        val ownShort = "com.autohotspot.app/.HotspotAccessibilityService"
        val otherA = "com.example.reader/.ScreenReaderService"
        val otherB = "com.vendor.helper/com.vendor.helper.ClickHelper"

        // Adding onto empty/null produces single entry
        assertEquals(ownFull, JustInTimeAccessibilityManager.addServiceToEnabledList(null, ownFull))
        assertEquals(ownFull, JustInTimeAccessibilityManager.addServiceToEnabledList("", ownFull))

        // Adding preserves existing services and avoids duplicates across short/full component forms
        val combined = JustInTimeAccessibilityManager.addServiceToEnabledList(otherA, ownFull)
        assertEquals("$otherA:$ownFull", combined)
        assertEquals(
            "$otherA:$ownShort",
            JustInTimeAccessibilityManager.addServiceToEnabledList("$otherA:$ownShort", ownFull)
        )

        // Removing removes ONLY AutoHotspot (matching both short and full forms) and preserves others
        assertEquals(
            "$otherA:$otherB",
            JustInTimeAccessibilityManager.removeServiceFromEnabledList(
                "$otherA:$ownFull:$otherB",
                ownFull
            )
        )
        assertEquals(
            otherA,
            JustInTimeAccessibilityManager.removeServiceFromEnabledList(
                "$ownShort:$otherA",
                ownFull
            )
        )
        assertEquals(
            "",
            JustInTimeAccessibilityManager.removeServiceFromEnabledList(ownFull, ownFull)
        )
    }

    @Test
    fun testBankSafeSelfSignedRsaCertificateGeneration() {
        val (privateKey, cert) = WirelessSecureGrantHelper.generateSelfSignedRsaCredentials()
        assertEquals("RSA", privateKey.algorithm)
        assertNotNull(privateKey.encoded)
        assertTrue("Private key must be exportable PKCS#8 bytes", privateKey.encoded.isNotEmpty())
        assertEquals("X.509", cert.type)
        assertTrue(cert.subjectX500Principal.name.contains("AutoHotspot"))
        // Cryptographically verifies ASN.1 DER encoding + SHA256withRSA self-signature
        cert.verify(cert.publicKey)
    }
}

