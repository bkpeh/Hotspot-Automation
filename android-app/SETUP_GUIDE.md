# AutoHotspot — Android 10–15 (API 29–35) Permissions & ADB Setup Guide

Modern Android releases (Android 10 through Android 15 / API 29–35) restrict third-party apps from toggling the Wi-Fi Mobile Hotspot (`ConnectivityManager.startTethering` / `TetheringManager.startTethering`). This guide details the exact steps, runtime permissions, and ADB / Shizuku commands required across stock Pixel/AOSP, Samsung One UI, Xiaomi HyperOS, and OnePlus OxygenOS devices.

---

## 1. Required Runtime & Special App Access Permissions

When you launch **AutoHotspot**, the **Conditional Setup Banner** at the top of the screen checks four requirements and provides a one-tap button to open the exact system settings screen:

1. **Nearby Devices (`android.permission.BLUETOOTH_CONNECT`)** *(Android 12+ / API 31+)*
   - Required to read `BluetoothAdapter.bondedDevices` and verify active ACL connection state.
2. **Notifications (`android.permission.POST_NOTIFICATIONS`)** *(Android 13+ / API 33+)*
   - Required to display the persistent Foreground Service notification (`foregroundServiceType="connectedDevice"`).
3. **Modify System Settings (`android.permission.WRITE_SETTINGS`)**
   - Required by `ConnectivityManager` / `TetheringManager` on many OEM builds to start/stop Wi-Fi tethering.
   - **Settings Path:** `Settings → Apps → Special app access → Modify system settings → AutoHotspot → Allow`.
4. **Battery Optimization Exemption (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`)**
   - Prevents Android Doze and OEM background killers from suspending `BluetoothMonitorService` when the phone is in your pocket or driving.
   - **Settings Path:** `Settings → Apps → AutoHotspot → Battery → Unrestricted`.

---

## 2. How `HotspotController` Bypasses Hidden API Restrictions

Starting in Android 9 (API 28) and tightened in Android 11–15, `ConnectivityManager.startTethering(...)` and `TetheringManager.startTethering(...)` are annotated with `@UnsupportedAppUsage` / greylist-max-p or blacklist.

1. **LSPosed HiddenApiBypass:**
   `HotspotController` initializes `HiddenApiBypass.addHiddenApiExemptions("Landroid/net/ConnectivityManager;", "Landroid/net/TetheringManager;")` at startup so `Class.getDeclaredMethod("startTethering", ...)` is not blocked by ART's hidden-API enforcement.
2. **Dual-Reflection Strategy:**
   - **Primary (`ConnectivityManager#startTethering`):** Invokes `startTethering(TETHERING_WIFI = 0, showProvisioningUi = false, callback, handler)`.
   - **Fallback (`TetheringManager#startTethering`):** On Android 11–15 (API 30–35), constructs a `TetheringManager$TetheringRequest$Builder(0)` with `setShouldShowEntitlementUi(false)` and creates a `java.lang.reflect.Proxy` for `TetheringManager$StartTetheringCallback`.

---

## 3. ADB Commands for OEMs Requiring `TETHER_PRIVILEGED` (Android 13–15)

On some Android 13, 14, and 15 builds (particularly Pixel stock builds and recent Samsung One UI 6/7 security patches), `TetheringManager` enforces `android.permission.TETHER_PRIVILEGED` (a signature|privileged permission) even when `WRITE_SETTINGS` is granted.

### Option A: Grant Permissions via ADB (No Root Required)

Connect your phone to a computer with USB Debugging enabled and run:

```bash
# 1. Grant WRITE_SETTINGS via AppOps
adb shell appops set com.autohotspot.app WRITE_SETTINGS allow

# 2. Grant runtime permissions directly
adb shell pm grant com.autohotspot.app android.permission.BLUETOOTH_CONNECT
adb shell pm grant com.autohotspot.app android.permission.POST_NOTIFICATIONS

# 3. Whitelist AutoHotspot from Doze battery optimization
adb shell dumpsys deviceidle whitelist +com.autohotspot.app

# 4. Verify CLI hotspot toggling supported on Android 11–15:
adb shell cmd connectivity start-tethering wifi
adb shell cmd connectivity stop-tethering wifi
```

### Option B: Shizuku Integration (On-Device ADB Privileges Without PC)

If your device throws `SecurityException: Permission Denial: TETHER_PRIVILEGED` during unprivileged reflection, you can execute Android's built-in connectivity shell command through **Shizuku** (which runs as UID 2000 `shell`, holding `TETHER_PRIVILEGED` on Android 11–15):

```kotlin
// Executed via ShizukuBinderWrapper / IShizukuService.newProcess:
val command = if (enable) {
    "cmd connectivity start-tethering wifi"
} else {
    "cmd connectivity stop-tethering wifi"
}
```
Because UID 2000 (`shell`) is granted `NETWORK_STACK` / `TETHER_PRIVILEGED` capabilities for `cmd connectivity`, this command toggles the Mobile Hotspot reliably on Android 14 and Android 15 without rooting the device.
