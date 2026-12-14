package com.autohotspot.app

import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Automated Security Verification Suite for AutoHotspot v3.4.0:
 *  - Verifies strict SystemUI-only Accessibility UI-tree inspection allowlist (zero banking UI reads).
 *  - Verifies Android package-name validation against injection, path traversal, and self-lockout.
 *  - Verifies IEEE 802.3 EUI-48 MAC address validation & privacy-preserving redaction.
 *  - Verifies log/notification control-character & length sanitization against spoofing/injection.
 *  - Verifies trusted Bluetooth broadcast action allowlist & toggle anti-flap cooldown.
 *  - Verifies zero ADB / shell / hidden-API bypass classes exist in the compiled APK.
 */
class AutoHotspotSecurityTest {

    @Test
    fun testSystemUiAccessibilityPrivacyAllowlist() {
        // ONLY com.android.systemui may have its Accessibility UI tree traversed
        assertTrue(SecurityValidator.isAllowedSystemUiPackage("com.android.systemui"))
        assertTrue(SecurityValidator.isAllowedSystemUiPackage("  com.android.systemui  "))
        assertTrue(SecurityValidator.isAllowedSystemUiPackage("COM.ANDROID.SYSTEMUI"))

        // Banking apps, third-party apps, spoofed prefixes, and AutoHotspot itself MUST be blocked
        val blockedPackages = listOf(
            null,
            "",
            "   ",
            "com.dbs.sg.dbsmbanking",
            "com.ocbc.mobile",
            "com.uob.mightyapp",
            "com.autohotspot.app",
            "com.android.systemui.spoofed",
            "com.android.settings",
            "evil.com.android.systemui"
        )
        for (pkg in blockedPackages) {
            assertFalse(
                "UI tree inspection MUST reject non-SystemUI package '$pkg'",
                SecurityValidator.isAllowedSystemUiPackage(pkg)
            )
        }
    }

    @Test
    fun testPackageNameValidationRejectsMalformedAndInjectedInputs() {
        // Valid Android banking/app package names
        assertTrue(SecurityValidator.isValidPackageName("com.dbs.sg.dbsmbanking"))
        assertTrue(SecurityValidator.isValidPackageName("sg.trustbank.app"))
        assertTrue(SecurityValidator.isValidPackageName("com.ocbc.mobile_v2"))

        // Malformed, self-referencing, or injection payloads MUST be rejected
        val invalidPackages = listOf(
            null,
            "",
            "   ",
            "com.autohotspot.app", // Cannot watch self
            "COM.AUTOHOTSPOT.APP", // Case-insensitive self-watch rejection
            "singleword", // Missing package dot separator
            "123.numeric.start", // Leading digit invalid
            "com.bank..double", // Empty segment
            "com.bank.app; rm -rf /", // Shell injection
            "com.bank.app\nFake Log", // Newline injection
            "../etc/passwd", // Path traversal
            "com.bank.<script>alert(1)</script>", // Script payload
            "com." + "a".repeat(160) // Over max length (150)
        )
        for (pkg in invalidPackages) {
            assertFalse(
                "Malformed or unsafe package '$pkg' must be rejected",
                SecurityValidator.isValidPackageName(pkg)
            )
        }
    }

    @Test
    fun testMacAddressValidationRejectsInjectionAndMalformedInputs() {
        val maliciousMacs = listOf(
            null,
            "",
            "00:11:22:33:44:GG",
            "00:11:22:33:44:55; id",
            "00:11:22:33:44:55\n00:00:00:00:00:00",
            "00-11-22-33-44-55",
            "00:11:22:33:44:55:66",
            "<script>alert(1)</script>"
        )
        for (bad in maliciousMacs) {
            assertFalse("Expected MAC '$bad' to fail validation", SecurityValidator.isValidMacAddress(bad))
            assertEquals("INVALID-MAC", SecurityValidator.redactMacAddress(bad))
        }
    }

    @Test
    fun testLabelAndDeviceNameSanitizationStripsControlCharsAndCapsLength() {
        assertEquals("Unknown Bluetooth Device", SecurityValidator.sanitizeDeviceName(null))
        assertEquals("Unknown Bluetooth Device", SecurityValidator.sanitizeDeviceName("   "))
        assertEquals("Unknown Bluetooth Device", SecurityValidator.sanitizeDeviceName("\u0000\r\n\t"))

        // Control chars / CRLF log forging stripped
        val forged = "MyBank\r\n[CRITICAL] Spoofed Log\u0007"
        val cleaned = SecurityValidator.sanitizeLabel(forged, fallback = "Banking App")
        assertFalse("Cleaned label must not contain newline", cleaned.contains("\n"))
        assertFalse("Cleaned label must not contain CR", cleaned.contains("\r"))
        assertFalse("Cleaned label must not contain BEL", cleaned.contains("\u0007"))
        assertEquals("MyBank[CRITICAL] Spoofed Log", cleaned)

        // Excessive length capped to 64 chars
        val oversized = "A".repeat(200)
        assertEquals(64, SecurityValidator.sanitizeDeviceName(oversized).length)
        assertEquals(32, SecurityValidator.sanitizeLabel(oversized, maxLen = 32).length)
    }

    @Test
    fun testTrustedBluetoothActionAllowlist() {
        val trusted = listOf(
            BluetoothDevice.ACTION_ACL_CONNECTED,
            BluetoothDevice.ACTION_ACL_DISCONNECTED,
            BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
            BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
            BluetoothDevice.ACTION_BOND_STATE_CHANGED,
            BluetoothAdapter.ACTION_STATE_CHANGED
        )
        for (action in trusted) {
            assertTrue("Expected '$action' to be trusted", SecurityValidator.isTrustedBluetoothSystemAction(action))
        }

        val untrusted = listOf(
            null,
            "",
            "com.evil.SPOOFED_BT_CONNECT",
            "android.intent.action.VIEW",
            "com.autohotspot.app.ACTION_INTERNAL"
        )
        for (action in untrusted) {
            assertFalse("Expected '$action' to be rejected", SecurityValidator.isTrustedBluetoothSystemAction(action))
        }
    }

    @Test
    fun testSocketNameValidationAndToggleCooldownAntiFlap() {
        assertTrue(SecurityValidator.isValidSocketName("autohotspot_ipc_0123456789abcdef"))
        assertFalse(SecurityValidator.isValidSocketName("autohotspot_ipc_short"))
        assertFalse(SecurityValidator.isValidSocketName("../autohotspot_ipc_0123456789abcdef"))
        assertFalse(SecurityValidator.isValidSocketName(null))

        // Cooldown guard (2500ms anti-flap)
        assertTrue(SecurityValidator.isCooldownElapsed(lastToggleElapsedRealtimeMs = 0L, nowElapsedRealtimeMs = 1_000L))
        assertFalse(SecurityValidator.isCooldownElapsed(lastToggleElapsedRealtimeMs = 10_000L, nowElapsedRealtimeMs = 12_499L))
        assertTrue(SecurityValidator.isCooldownElapsed(lastToggleElapsedRealtimeMs = 10_000L, nowElapsedRealtimeMs = 12_500L))
    }

    @Test
    fun testZeroAdbShellOrHiddenApiBypassClassesPresent() {
        val forbiddenClasses = listOf(
            "com.autohotspot.app.BuiltInAdbManager",
            "com.autohotspot.app.AdbShellDaemon",
            "org.lsposed.hiddenapibypass.HiddenApiBypass",
            "io.github.muntashirakon.adb.AbsAdbConnectionManager"
        )
        for (cls in forbiddenClasses) {
            val loaded = runCatching { Class.forName(cls); true }.getOrDefault(false)
            assertFalse("Forbidden debugging/bypass class '$cls' must NOT exist in APK", loaded)
        }
    }
}
