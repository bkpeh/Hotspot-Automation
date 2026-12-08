# AutoHotspot — Android Kotlin & Jetpack Compose (Xiaomi 13 Ultra + Tesla Ready · OWASP Hardened)

**AutoHotspot (v1.2)** is a production-ready Android application built in **Kotlin 2.0** and **Jetpack Compose (Material 3)** that automatically turns your device's **Mobile Hotspot ON** when a selected Bluetooth device (such as a **Tesla** or vehicle stereo) connects, and turns it **OFF** after a configurable **5-second debounce delay** when the Bluetooth device disconnects.

This repository contains:
1. **`/android-app`** — The complete, compilable native Android Gradle project (`minSdk = 29` Android 10, `targetSdk = 35` Android 15), hardened against the **OWASP Top 10** and engineered specifically for **Xiaomi 13 Ultra (HyperOS)** and **Tesla Dual-Bluetooth** architectures.
2. **`/src`** — An interactive Material 3 web simulator, Xiaomi HyperOS + Tesla diagnostic testbench, OWASP Top 10 security posture inspector, and Kotlin source explorer (installable as a companion PWA).

---

## Automatic Cloud APK Build (GitHub Actions)

When you push this root repository to GitHub, the included workflow at [`.github/workflows/build-apk.yml`](./.github/workflows/build-apk.yml) automatically compiles the native Android project inside `/android-app` and uploads an installable **`app-debug.apk`** artifact.

1. Push this repository to GitHub.
2. Open your repository on GitHub and click the **Actions** tab.
3. Select the **Build Installable Android APK** workflow run.
4. Once the build finishes (~2 minutes), scroll down to **Artifacts** and download **`AutoHotspot-APK`**.
5. Unzip the artifact on your Xiaomi 13 Ultra or Android phone and tap **`app-debug.apk`** to install.

---

## Xiaomi 13 Ultra (HyperOS) & Tesla Enhancements (v1.2)

- **4-Stage Xiaomi HyperOS Hotspot Engine (`HotspotController.kt`):**
  1. **Stage 1 — Shizuku Privileged Shell (`UID 2000 TETHER_PRIVILEGED`):** Xiaomi HyperOS blocks unprivileged third-party apps from calling `TetheringManager` with a `TETHER_PRIVILEGED` `SecurityException`. AutoHotspot integrates the official **Shizuku SDK (`13.1.5`)** to execute `cmd connectivity start-tethering wifi` / `stop-tethering wifi` as UID 2000 (`shell`), which holds `TETHER_PRIVILEGED` on Xiaomi HyperOS and toggles the hotspot 100% reliably without root.
  2. **Stage 2 — `TetheringManager.startTethering` Reflection:** Supports both the 3-arg AOSP signature and Xiaomi's 4-arg `callerPkg` overload.
  3. **Stage 3 — Xiaomi `WifiManager.startSoftAp(null)` Reflection** via `HiddenApiBypass`.
  4. **Stage 4 — `ConnectivityManager.startTethering` with `Unsafe.allocateInstance` Non-Null Callback:** Eliminates the `NullPointerException` when `OnStartTetheringCallback` is null.
- **Tesla Multi-Profile Connection Detection (`BluetoothMonitorService.kt`):**
  Tracks `BluetoothDevice.ACTION_ACL_CONNECTED`, `BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED`, and `BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED` simultaneously so hotspot activation triggers as soon as your Tesla touchscreen wakes up and connects A2DP/HFP audio—even if the Tesla BLE Phone Key (`S...C`) was already connected nearby.
- **One-Tap On-Device Diagnostic (`Test Hotspot ON`):**
  Test hotspot activation directly from the **Live Status** card before walking out to your car, plus one-tap buttons to authorize **Shizuku** and open **Xiaomi HyperOS Autostart**.

---

## OWASP Top 10 Security Posture (`SecurityValidator.kt`)

| OWASP Category | Protection Implemented |
| :--- | :--- |
| **A01: Broken Access Control** | Custom `signature` permission (`com.autohotspot.app.permission.INTERNAL_CONTROL`) on `BluetoothMonitorService`; dynamic receivers require `android.permission.BLUETOOTH` from broadcasters, enforce a strict action allowlist, and cross-verify actual hardware connection state to block spoofed broadcasts. |
| **A02: Cryptographic & Data Exposure** | `android:allowBackup="false"` and `@xml/data_extraction_rules` prevent cloud/ADB extraction of persisted vehicle MAC addresses. |
| **A03: Injection** | Strict EUI-48 MAC regex validation (`^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$`), control-character stripping on Bluetooth device names, and an immutable compile-time `Array<String>` command enum (`PrivilegedTetherCommand`) that prevents shell command injection. |
| **A04: Insecure Design** | Monotonic 2.5s toggle cooldown rate-limiter, 5s configurable disconnect debounce, and Manual Override Guard. |
| **A05: Security Misconfiguration** | `@xml/network_security_config` with `cleartextTrafficPermitted="false"`, non-exported service boundaries, and strict `Content-Security-Policy` headers in the web studio. |
| **A06: Vulnerable & Outdated Components** | `bun audit` verified **0 vulnerabilities** across 272 packages; all Android Gradle dependencies pinned to exact versions. |
| **A07: Identification & Auth Failures** | Verifies Shizuku permission grant and enforces `SecurityValidator.isTrustedShizukuUid(Shizuku.getUid())` (`uid == 0 \|\| uid == 2000`) prior to executing privileged commands. |
| **A08: Software & Data Integrity** | Pinned Gradle coordinates and explicit R8/ProGuard keep rules in `app/proguard-rules.pro`. |
| **A09: Security Logging & Monitoring** | `SecurityValidator.redactMacAddress` masks the first 4 octets (`XX:XX:XX:XX:22:10`) in all logcat output so vehicle identifiers are never leaked. |
| **A10: Server-Side Request Forgery (SSRF)** | `android.permission.INTERNET` is omitted from `AndroidManifest.xml`—the Android app operates 100% offline with zero outbound network attack surface. |
