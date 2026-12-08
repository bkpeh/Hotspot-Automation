# AutoHotspot — Bluetooth-Triggered Mobile Hotspot for Android (Xiaomi HyperOS + Tesla Ready)

**AutoHotspot (v1.2)** is a native Android application written in **Kotlin 2.0** using **Jetpack Compose (Material 3)** that automatically turns your phone's **Mobile Hotspot ON** when a target Bluetooth device (such as your **Tesla** or car head unit) connects, and turns it **OFF** after a configurable **5-second debounce delay** when the device disconnects.

- **Target SDK:** 35 (Android 15) · **Min SDK:** 29 (Android 10)
- **Xiaomi 13 Ultra (HyperOS) + Tesla Ready:**
  - **4-Stage Hotspot Engine:** Integrates **Shizuku (`UID 2000 TETHER_PRIVILEGED`)**, `TetheringManager` (3-arg & Xiaomi 4-arg reflection), Xiaomi `WifiManager.startSoftAp`, and `ConnectivityManager` (with non-null `Unsafe` callback allocation) so Xiaomi HyperOS 1 & 2 devices toggle the hotspot reliably without root.
  - **Tesla Multi-Profile Detection:** Monitors `ACTION_ACL_CONNECTED`, `BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED`, and `BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED` so hotspot activation triggers immediately when your Tesla center screen wakes up—even if the Tesla BLE Phone Key was already connected nearby.
- **OWASP Top 10 Hardened:** Implements broadcast anti-spoofing, strict EUI-48 MAC validation, compile-time command allowlists, logcat MAC redaction (`XX:XX:XX:XX:22:10`), disabled cloud backup extraction, and zero `INTERNET` permission (100% air-gapped).
- **Explicit Status Color Codes:**
  - **Connected / ON / Active:** Green (`#16A34A` / `Color(0xFF16A34A)`)
  - **Disconnected / OFF / Paused:** Red (`#DC2626` / `Color(0xFFDC2626)`)

---

## Download & Install APK via GitHub Actions (No Android Studio Needed)

This repository includes an automated GitHub Actions workflow (`.github/workflows/build-apk.yml`) that compiles an installable `app-debug.apk` in the cloud whenever you push code or trigger a build manually.

1. Push all files in this folder to a GitHub repository.
2. Open the **Actions** tab on GitHub and select **Build Installable Android APK**.
3. Wait ~2 minutes for the build to complete, scroll down to **Artifacts**, and download **AutoHotspot-APK**.
4. Unzip `AutoHotspot-APK.zip` on your Xiaomi 13 Ultra or Android phone and tap **`app-debug.apk`** to install.

---

## Quick Setup for Xiaomi 13 Ultra + Tesla

1. **Pair Your Tesla:** In your Tesla touchscreen (`Controls → Bluetooth`), pair your Xiaomi 13 Ultra as a media/phone device. In AutoHotspot's **Target Bluetooth Device** sheet, select your main Tesla vehicle name (not the `S...C` BLE Phone Key).
2. **Authorize Shizuku (Required on Xiaomi HyperOS):**
   - Start the free **Shizuku** app on your Xiaomi 13 Ultra using *Wireless debugging* (no PC or root required).
   - Open **AutoHotspot** and tap **Authorize Shizuku Now** on the setup banner.
3. **Enable Xiaomi Autostart & Unrestricted Battery:**
   - Tap **Xiaomi Autostart** on the banner and enable **Autostart** + **No battery restrictions** for AutoHotspot.
4. **Test Immediately:** Tap **`Test Hotspot ON`** inside the **Live Status** card to confirm your Xiaomi 13 Ultra hotspot turns ON immediately.

See [`SETUP_GUIDE.md`](./SETUP_GUIDE.md) for full details and the complete **OWASP Top 10 Security Posture** matrix.
