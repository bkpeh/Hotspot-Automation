# AutoHotspot — Universal Bluetooth-to-Hotspot Automation (Android 8.0–15)

**AutoHotspot (v3.1.0)** is a 100% offline, self-contained native Android app built with **Kotlin 2.0** and **Jetpack Compose (Material 3)** that automatically turns your phone's **Mobile Hotspot ON** when your selected Bluetooth device connects, and turns it **OFF** automatically when Bluetooth disconnects.

- **Universal Compatibility:** `minSdk = 26` (Android 8.0 Oreo) through `targetSdk = 35` (Android 15) across Samsung, Google Pixel, Xiaomi (HyperOS/MIUI), OnePlus, Oppo, Vivo, Motorola, and Sony.
- **Zero External App Dependencies & 100% Offline:** No Shizuku, no Wireless Debugging, no Wi-Fi required, and zero `android.permission.INTERNET`.
- **Two Core Engines:**
  1. **Trigger Engine (`BluetoothTriggerService`):** Android 14+ compliant `ForegroundService` (`foregroundServiceType="connectedDevice"`) registering a dynamic `BroadcastReceiver` for `ACTION_ACL_CONNECTED` and `ACTION_ACL_DISCONNECTED` with `SharedPreferences` + `DataStore` persistence and automatic disconnect shutoff.
  2. **Accessibility Automation Engine (`HotspotAccessibilityService`):** Strict 5-state Finite State Machine (`IDLE -> EXPANDING_QS -> FINDING_TILE -> TOGGLING -> DISMISSING_QS -> IDLE`) with a 5-second global timeout, 3-second Quick Settings tile circuit breaker, lock-screen check, and multi-OEM tile matching (`hotspot`, `portable hotspot`, `mobile hotspot`, `wi-fi hotspot`, `tethering`).

---

## Installing the APK (Option A — Manual Play Protect Pause)

Because AutoHotspot uses `HotspotAccessibilityService` to tap your Quick Settings Hotspot tile without needing root or Wireless Debugging, Google Play Protect's Enhanced Fraud Protection blocks sideloading APKs that declare `BIND_ACCESSIBILITY_SERVICE` from a browser or file manager.

**One-time install steps:**
1. Open the **Google Play Store** app → tap your **Profile icon** → **Play Protect** → **Settings gear (⚙)** → temporarily turn **OFF** *Scan apps with Play Protect*.
2. Tap **`AutoHotspot-debug.apk`** to install it on your phone. *(Alternatively, install from a computer via USB with `adb install AutoHotspot-debug.apk`, which skips the browser sideload block.)*
3. Immediately return to **Play Protect** and turn **Scan apps with Play Protect** right back **ON**. AutoHotspot stays installed and working.

---

## Quick 3-Click Setup Inside AutoHotspot

1. **Page 1 (Setup):**
   - Tap **Enable** on **Bluetooth & Alerts Access**.
   - Tap **Enable** on **Accessibility Hotspot Engine** and turn on **AutoHotspot**. *(On Android 13–15, if Android shows "Restricted setting", tap the **App Info →** link inside Setup, tap the top-right **⋮** menu, and select **Allow restricted settings**, then enable Accessibility.)*
   - Tap **Enable** on **Background Reliability** (unrestricted battery).
   - Make sure the **Hotspot** tile is placed on **Page 1** of your phone's Quick Settings shade.
2. **Page 2 (Bluetooth):** Select your vehicle or Bluetooth device from the paired list.
3. **Page 3 (Status & Logs):** Tap **Enable Hotspot** to verify toggling immediately, or tap **Self-Test** to run all 5 internal diagnostics.

See [`SETUP_GUIDE.md`](./SETUP_GUIDE.md) for detailed troubleshooting and OEM tips.
