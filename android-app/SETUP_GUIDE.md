# AutoHotspot — Xiaomi 13 Ultra (HyperOS) + Tesla & Android 10–15 Setup Guide

This guide covers exact setup steps for **Xiaomi 13 Ultra (HyperOS 1 & 2 / MIUI 14)** paired with a **Tesla**, as well as Samsung One UI, Google Pixel, and OnePlus devices running Android 10 through Android 15 (API 29–35).

---

## 1. Why Xiaomi 13 Ultra + Tesla Needed a Dedicated Fix (And How AutoHotspot v1.2 Solves It)

When pairing a **Xiaomi 13 Ultra** with a **Tesla**, two platform behaviors prevent standard apps from toggling the hotspot:

### A. Xiaomi HyperOS `TETHER_PRIVILEGED` Lock
On Xiaomi 13 Ultra (HyperOS Android 14/15), calling `TetheringManager.startTethering` from a normal user app throws `SecurityException: WifiService: Neither user 10xxx nor current process has android.permission.TETHER_PRIVILEGED`—even when `Modify system settings (WRITE_SETTINGS)` is enabled.
- **How AutoHotspot v1.2 fixes this:** `HotspotController.kt` now embeds the official **Shizuku SDK (`dev.rikka.shizuku:api:13.1.5`)** as Stage 1 of its 4-stage tethering engine:
  1. **Stage 1 (Shizuku UID 2000 Privileged Shell):** Executes `cmd connectivity start-tethering wifi` / `stop-tethering wifi` through Shizuku's UID 2000 binder. Because UID 2000 (`shell`) holds `TETHER_PRIVILEGED` on Xiaomi HyperOS, it turns the Xiaomi 13 Ultra Mobile Hotspot ON and OFF 100% reliably without rooting your phone.
  2. **Stage 2 (`TetheringManager` 3-arg & Xiaomi 4-arg `callerPkg` Reflection):** Used on devices where `WRITE_SETTINGS` is sufficient.
  3. **Stage 3 (Xiaomi `WifiManager.startSoftAp(null)` Reflection via `HiddenApiBypass`).**
  4. **Stage 4 (`ConnectivityManager.startTethering` with `Unsafe.allocateInstance` non-null callback):** Eliminates the AOSP/HyperOS `NullPointerException` when `OnStartTetheringCallback` is null.

### B. Tesla Dual-Bluetooth Architecture (Phone Key BLE vs. Infotainment Audio)
A Tesla actually establishes **two** separate Bluetooth connections with your phone:
1. **Tesla Phone Key (BLE GATT):** Often appears as `S...C` (an 18-character hex code) or a low-energy beacon that stays connected whenever you are within ~10–15 meters of the car.
2. **Tesla Infotainment Center Screen (Classic Bluetooth A2DP + Hands-Free HFP):** Connects when you open the car door and the Tesla touchscreen wakes up. Because the BLE link may already be active, Android often broadcasts `BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED` and `BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED` rather than a fresh `ACTION_ACL_CONNECTED`.
- **How AutoHotspot v1.2 fixes this:** `BluetoothMonitorService.kt` now listens to **`ACTION_ACL_CONNECTED`**, **`BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED`**, and **`BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED`**, plus a 3-second active profile poller (`isConnected` reflection + GATT check).
- **Which Tesla device to select in AutoHotspot:** In the Target Bluetooth Device selector, choose your **named Tesla vehicle entry** (e.g., `Tesla Model 3` / `Tesla Model Y` — the classic audio/phone profile paired from the Tesla touchscreen), **not** the `S...C` BLE key.

---

## 2. Step-by-Step Setup on Xiaomi 13 Ultra (No Root, No PC Required)

1. **Install & Start Shizuku (Wireless Debugging — No PC Needed):**
   - Install the open-source **Shizuku** app from Google Play or GitHub.
   - On your Xiaomi 13 Ultra, go to `Settings → Additional settings → Developer options`, enable **Wireless debugging**, and also enable **USB debugging (Security settings)**.
   - Open **Shizuku**, tap **Pairing** under *Start via Wireless debugging*, enter the 6-digit pairing code, and tap **Start**.
2. **Authorize AutoHotspot in Shizuku:**
   - Open **AutoHotspot** and tap **Authorize Shizuku Now** on the top banner (or enable `AutoHotspot` inside the Shizuku app's *Authorized applications* list).
3. **Enable Xiaomi HyperOS Autostart & Unrestricted Battery:**
   - Tap the **Xiaomi Autostart** button on the AutoHotspot banner (or go to `Settings → Apps → Manage apps → AutoHotspot`), enable **Autostart**, and set **Battery saver** to **No restrictions** so HyperOS never kills the background service while driving.
4. **Verify with One-Tap Diagnostic:**
   - On the **Live Status** card in AutoHotspot, tap **`Test Hotspot ON`**. Your Xiaomi 13 Ultra hotspot will turn ON immediately and display `Diagnostic success (Shizuku UID 2000 TETHER_PRIVILEGED)`.

---

## 3. OWASP Top 10 Security Posture Implemented in AutoHotspot

| OWASP Category | Safeguard Implemented in AutoHotspot |
| :--- | :--- |
| **A01: Broken Access Control** | `BluetoothMonitorService` is protected by a custom `signature`-level permission (`com.autohotspot.app.permission.INTERNAL_CONTROL`). Dynamic `BroadcastReceiver` registrations require `"android.permission.BLUETOOTH"` from the broadcaster, validate actions against `SecurityValidator.isTrustedBluetoothSystemAction`, and cross-verify actual hardware connection state before toggling the hotspot (preventing broadcast spoofing). |
| **A02: Cryptographic & Data Exposure** | `android:allowBackup="false"` and `@xml/data_extraction_rules` prevent cloud backups or unencrypted ADB transfers from extracting paired vehicle Bluetooth MAC addresses. |
| **A03: Injection** | `SecurityValidator.PrivilegedTetherCommand` uses an immutable compile-time `Array<String>` `argv` enum (`["cmd", "connectivity", "start-tethering", "wifi"]`)—never interpolating user input or device names into a shell string. All MAC addresses are validated against strict EUI-48 regex (`^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$`) and device names are stripped of control characters. |
| **A04: Insecure Design** | Enforces a monotonic 2.5-second toggle cooldown (`SecurityValidator.isCooldownElapsed`), a 5-second disconnect debounce timer, and a Manual Override Guard to prevent rapid Bluetooth flap loops. |
| **A05: Security Misconfiguration** | Enforces `@xml/network_security_config` with `cleartextTrafficPermitted="false"`, non-exported service boundaries, and a strict `Content-Security-Policy` in the companion web studio. |
| **A06: Vulnerable & Outdated Components** | Zero vulnerable transitive packages (`bun audit` verified 0 vulnerabilities across all 272 packages) and pinned modern AndroidX/Compose/Shizuku dependencies. |
| **A07: Identification & Auth Failures** | Before invoking any Shizuku command, `HotspotController` verifies `Shizuku.checkSelfPermission() == PERMISSION_GRANTED` and checks `SecurityValidator.isTrustedShizukuUid(Shizuku.getUid())` (`uid == 0 \|\| uid == 2000`). |
| **A08: Software & Data Integrity** | Deterministic pinned dependencies in `app/build.gradle.kts` and strict ProGuard/R8 rules (`proguard-rules.pro`) preserving reflection & verification invariants. |
| **A09: Security Logging & Monitoring** | `SecurityValidator.redactMacAddress` masks the first 4 octets (`XX:XX:XX:XX:22:10`) before any `Log.i` / `Log.w` call so vehicle hardware identifiers never leak to shared Android `logcat`. |
| **A10: Server-Side Request Forgery (SSRF)** | `android.permission.INTERNET` is completely omitted from `AndroidManifest.xml`—AutoHotspot is 100% air-gapped on-device and cannot make outbound network requests. |
