# AutoHotspot — Android Kotlin & Jetpack Compose (Material 3)

**AutoHotspot** is a production-ready Android application built in **Kotlin 2.0** and **Jetpack Compose (Material 3)** that automatically turns your device's **Mobile Hotspot ON** when a selected Bluetooth device connects, and turns it **OFF** after a configurable **5-second debounce delay** when the Bluetooth device disconnects.

This repository contains both:
1. **`/android-app`** — The complete, compilable native Android Gradle project (`minSdk = 29` Android 10, `targetSdk = 35` Android 15).
2. **`/src`** — An interactive Material 3 web simulator, Bluetooth ACL & debounce testbench, and Kotlin source explorer (installable as a companion PWA).

---

## Automatic Cloud APK Build (GitHub Actions)

When you push this root repository to GitHub, the included workflow at [`.github/workflows/build-apk.yml`](./.github/workflows/build-apk.yml) automatically compiles the native Android project inside `/android-app` and uploads an installable **`app-debug.apk`** artifact.

### How to Download & Install the `.apk` on Your Phone
1. Push this repository to GitHub (or use the **Export to GitHub** button).
2. Open your repository on GitHub and click the **Actions** tab.
3. Select the **Build Installable Android APK** workflow run (or click **Run workflow**).
4. Once the build finishes (~2 minutes), scroll down to **Artifacts** and download **`AutoHotspot-APK`**.
5. Unzip the artifact on your Android phone and tap **`app-debug.apk`** to install.

---

## Core Android Features (`/android-app`)

- **Real-Time Paired Device Auto-Detection + Manual Refresh:**
  Queries `BluetoothAdapter.bondedDevices` and persists your target device's name and MAC address via **Jetpack DataStore** (`PreferencesRepository.kt`). Automatically detects newly paired/unpaired Bluetooth devices in real time via a `BroadcastReceiver` listening to `BluetoothDevice.ACTION_BOND_STATE_CHANGED` and `BluetoothAdapter.ACTION_STATE_CHANGED`, alongside a manual Refresh icon button in the bottom sheet.
- **Background Connection Monitoring (`foregroundServiceType="connectedDevice"`):**
  `BluetoothMonitorService.kt` runs as an Android 14/15-compliant Foreground Service listening for `BluetoothDevice.ACTION_ACL_CONNECTED` and `BluetoothDevice.ACTION_ACL_DISCONNECTED`, plus an initial connection check on startup and automatic reboot recovery (`BootCompletedReceiver.kt`).
- **5-Second Disconnect Debounce & Manual Override Guard:**
  - Waits 5 seconds (configurable) after a Bluetooth disconnect before turning off the hotspot so brief signal drops do not interrupt Wi-Fi clients.
  - **Manual Override Guard:** Never force-disables the Mobile Hotspot on Bluetooth disconnect if you manually turned the hotspot ON while the target Bluetooth device was already disconnected.
- **Hidden API Reflection Controller (`HotspotController.kt`):**
  Uses `HiddenApiBypass` + reflection on `ConnectivityManager.startTethering` / `stopTethering` with an Android 11–15 fallback to `TetheringManager.startTethering` via dynamic proxy.
- **Explicit Status Color Codes (`MainActivity.kt`):**
  - **Connected / ON / Active:** Green (`#16A34A` / `Color(0xFF16A34A)`, container `#DCFCE7`)
  - **Disconnected / OFF / Paused:** Red (`#DC2626` / `Color(0xFFDC2626)`, container `#FEE2E2`)

---

## Repository Structure

```text
.
├── .github/workflows/
│   └── build-apk.yml                  # Root GitHub Actions workflow compiling /android-app into an APK
├── android-app/                       # Native Android Studio Project (Kotlin 2.0 + Compose Material 3)
│   ├── app/
│   │   ├── build.gradle.kts           # App dependencies (Compose BOM, DataStore, HiddenApiBypass)
│   │   ├── proguard-rules.pro         # R8/ProGuard rules preserving tethering reflection
│   │   └── src/main/
│   │       ├── AndroidManifest.xml    # Permissions & connectedDevice Foreground Service
│   │       ├── java/com/autohotspot/app/
│   │       │   ├── MainActivity.kt
│   │       │   ├── MainViewModel.kt
│   │       │   ├── BluetoothMonitorService.kt
│   │       │   ├── HotspotController.kt
│   │       │   ├── PreferencesRepository.kt
│   │       │   └── BootCompletedReceiver.kt
│   │       └── res/                   # Adaptive launcher icons, strings.xml & themes.xml
│   ├── build.gradle.kts               # Root Android Gradle plugins (AGP 8.7.3, Kotlin 2.0.21)
│   ├── gradle.properties
│   ├── settings.gradle.kts
│   ├── SETUP_GUIDE.md                 # Android 10–15 permissions, WRITE_SETTINGS & ADB/Shizuku guide
│   └── README.md
├── public/                            # PWA icons (192x192, 512x512, maskable, apple-touch-icon)
├── src/                               # Interactive Material 3 Web Preview & Code Explorer
│   ├── App.tsx
│   ├── data/androidProjectFiles.ts
│   └── hooks/usePWAInstall.ts
├── index.html
├── package.json
└── vite.config.ts
```

---

## Android 10–15 Permissions & Optional ADB Commands

When launched on an Android device, **AutoHotspot** displays a **Conditional Setup Banner** only if any required permission is missing, with a one-tap button to open the exact system settings screen:

1. **`BLUETOOTH_CONNECT`** (Android 12+) — Lists paired devices and checks active ACL connection state.
2. **`POST_NOTIFICATIONS`** (Android 13+) — Displays the persistent Foreground Service notification.
3. **`WRITE_SETTINGS`** — Allows toggling Wi-Fi tethering (`Settings → Apps → Special app access → Modify system settings → AutoHotspot → Allow`).
4. **Unrestricted Battery (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`)** — Prevents Android Doze from suspending Bluetooth monitoring while the screen is off.

### Optional One-Time ADB Setup (For Restricted Android 13–15 OEMs)

```bash
adb shell appops set com.autohotspot.app WRITE_SETTINGS allow
adb shell dumpsys deviceidle whitelist +com.autohotspot.app
adb shell pm grant com.autohotspot.app android.permission.BLUETOOTH_CONNECT
adb shell pm grant com.autohotspot.app android.permission.POST_NOTIFICATIONS
```

See [`android-app/SETUP_GUIDE.md`](./android-app/SETUP_GUIDE.md) for complete setup details.

---

## Building Locally

### 1. Native Android App (`/android-app`)
Open the **`android-app`** subdirectory in **Android Studio Ladybug (2024.2.1+)** with JDK 17, sync Gradle, and click **Run** or run:
```bash
cd android-app
gradle assembleDebug
```

### 2. Interactive Web Studio & Companion PWA (`/`)
```bash
npm install
npm run dev
```
