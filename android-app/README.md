# AutoHotspot — Bluetooth-Triggered Mobile Hotspot for Android

**AutoHotspot** is a native Android application written in **Kotlin 2.0** using **Jetpack Compose (Material 3)** that automatically turns your phone's **Mobile Hotspot ON** when a target Bluetooth device (such as your car head unit or stereo) connects, and turns it **OFF** after a configurable **5-second debounce delay** when the device disconnects.

- **Target SDK:** 35 (Android 15) · **Min SDK:** 29 (Android 10)
- **Architecture:** Clean MVVM (`MainActivity`, `MainViewModel`, `BluetoothMonitorService`, `HotspotController`, `PreferencesRepository`)
- **Zero-Clutter Material 3 UI:** Single-screen design with explicit semantic status colors:
  - **Connected / ON / Active:** Green (`#16A34A` / `Color(0xFF16A34A)`)
  - **Disconnected / OFF / Paused:** Red (`#DC2626` / `Color(0xFFDC2626)`)

---

## Download & Install APK via GitHub Actions (No Android Studio Needed)

This repository includes an automated GitHub Actions workflow (`.github/workflows/build-apk.yml`) that compiles an installable `app-debug.apk` in the cloud whenever you push code or trigger a build manually.

### Step-by-Step Cloud APK Build
1. Create a new repository on GitHub and push or upload all files from this folder (including the `.github/workflows/build-apk.yml` file).
   ```bash
   git init
   git add .
   git commit -m "Initial commit: AutoHotspot Android Kotlin app"
   git branch -M main
   git remote add origin https://github.com/<your-username>/<your-repo>.git
   git push -u origin main
   ```
2. On GitHub, open the **Actions** tab at the top of your repository.
3. Click on the **Build Installable Android APK** workflow run (or click **Run workflow** to trigger it manually).
4. Wait ~2 minutes for the build to complete, scroll down to **Artifacts**, and download **AutoHotspot-APK**.
5. Unzip `AutoHotspot-APK.zip` on your Android phone and tap **`app-debug.apk`** to install.

---

## Core Features

1. **Real-Time Bluetooth Device Auto-Detection + Manual Refresh**
   - Reads paired devices from `BluetoothAdapter.bondedDevices` and persists your target device's name and MAC address using **Jetpack DataStore**.
   - Automatically detects newly paired or unpaired Bluetooth devices in real time via a `BroadcastReceiver` listening to `BluetoothDevice.ACTION_BOND_STATE_CHANGED` and `BluetoothAdapter.ACTION_STATE_CHANGED` (plus an on-screen Refresh icon in the device selector bottom sheet).
2. **Resilient Foreground Service (`foregroundServiceType="connectedDevice"`)**
   - Monitors `BluetoothDevice.ACTION_ACL_CONNECTED` and `BluetoothDevice.ACTION_ACL_DISCONNECTED` broadcasts in the background and performs an initial connection state check (`BluetoothDevice#isConnected` reflection + GATT profile check) immediately on service start.
   - Automatically restarts after a phone reboot via `BootCompletedReceiver` if automation was enabled.
3. **5-Second Disconnect Debounce**
   - Waits 5 seconds (configurable) after `ACTION_ACL_DISCONNECTED` before disabling the Mobile Hotspot so momentary Bluetooth drops do not interrupt connected Wi-Fi clients.
4. **Manual Override Guard**
   - Tracks whether the Mobile Hotspot was turned on by AutoHotspot (`wasEnabledByAutomation`). If you manually turn ON the Mobile Hotspot while your target Bluetooth device is disconnected, AutoHotspot will **never** force-disable your hotspot.
5. **Hidden API Bypass & Dual Tethering Reflection (`HotspotController`)**
   - Uses `org.lsposed.hiddenapibypass:hiddenapibypass` to unseal hidden Android tethering APIs on Android 10–15 and invokes `ConnectivityManager.startTethering` with an automatic fallback to `TetheringManager.startTethering` via dynamic proxy.

---

## Project Structure

```text
.
├── .github/workflows/
│   └── build-apk.yml                  # Cloud APK compiler for GitHub Actions
├── app/
│   ├── build.gradle.kts               # App-level dependencies (Compose BOM, DataStore, HiddenApiBypass)
│   ├── proguard-rules.pro             # R8/ProGuard rules preserving reflection signatures
│   └── src/main/
│       ├── AndroidManifest.xml        # Permissions & connectedDevice Foreground Service declaration
│       ├── java/com/autohotspot/app/
│       │   ├── MainActivity.kt        # Jetpack Compose Material 3 single-screen UI
│       │   ├── MainViewModel.kt       # MVVM state holder & ACTION_BOND_STATE_CHANGED auto-detector
│       │   ├── BluetoothMonitorService.kt # Foreground Service, ACL receiver, 5s debounce & override guard
│       │   ├── HotspotController.kt   # ConnectivityManager / TetheringManager reflection controller
│       │   ├── PreferencesRepository.kt   # Jetpack DataStore persistence
│       │   └── BootCompletedReceiver.kt   # Auto-starts monitoring after device reboot
│       └── res/                       # Adaptive launcher icons, strings.xml & themes.xml
├── build.gradle.kts                   # Root Gradle configuration (AGP 8.7.3, Kotlin 2.0.21)
├── gradle.properties                  # AndroidX & JVM heap settings
├── settings.gradle.kts                # Repository & module settings
├── SETUP_GUIDE.md                     # Detailed Android 10–15 permissions & ADB/Shizuku guide
└── README.md
```

---

## Android 10–15 Permissions & Optional ADB Setup

On first launch, AutoHotspot displays a **Conditional Setup Banner** only if any required permission is missing, with a one-tap button that opens the exact Android system settings screen:

1. **Nearby Devices (`BLUETOOTH_CONNECT`)** — Required on Android 12+ to list paired devices and check ACL connection state.
2. **Notifications (`POST_NOTIFICATIONS`)** — Required on Android 13+ to display the persistent Foreground Service status notification.
3. **Modify System Settings (`WRITE_SETTINGS`)** — Required to toggle Wi-Fi tethering programmatically (`Settings → Apps → Special app access → Modify system settings → AutoHotspot → Allow`).
4. **Unrestricted Battery (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`)** — Prevents Android Doze from suspending background Bluetooth monitoring while your screen is off.

### Optional ADB Commands (For Restricted Android 13–15 OEM Builds)

If your OEM enforces `TETHER_PRIVILEGED` on unprivileged apps, connect your phone via USB Debugging and run:

```bash
# Grant WRITE_SETTINGS & whitelist from Doze mode
adb shell appops set com.autohotspot.app WRITE_SETTINGS allow
adb shell dumpsys deviceidle whitelist +com.autohotspot.app

# Grant runtime permissions via ADB
adb shell pm grant com.autohotspot.app android.permission.BLUETOOTH_CONNECT
adb shell pm grant com.autohotspot.app android.permission.POST_NOTIFICATIONS
```

See [`SETUP_GUIDE.md`](./SETUP_GUIDE.md) for full details and Shizuku integration instructions.

---

## Local Build with Android Studio

1. Open this folder in **Android Studio Ladybug (2024.2.1)** or newer.
2. Allow Gradle to sync with JDK 17.
3. Connect an Android phone (Android 10–15) with **USB Debugging** enabled and click **Run (`Shift + F10`)**, or build an APK via **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
