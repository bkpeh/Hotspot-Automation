# AutoHotspot v3.1.0 — Setup & Play Protect Install Guide

This guide covers installing and configuring **AutoHotspot** on **Android 8.0 through Android 15** across all phone brands (Xiaomi HyperOS/MIUI, Samsung One UI, Google Pixel, OnePlus, Oppo, Vivo, Motorola, and Sony).

---

## 1. Installing AutoHotspot APK (Why Play Protect Pauses Sideloading)

AutoHotspot toggles your Mobile Hotspot using **`HotspotAccessibilityService`** (an Android Accessibility Service scoped strictly to `com.android.systemui` Quick Settings). It requests **zero `INTERNET` permission**, runs 100% offline, and needs no external apps, root, or Wireless Debugging.

However, Google Play Protect's **Enhanced Fraud Protection** automatically blocks *any* sideloaded APK (installed outside Google Play) that declares `BIND_ACCESSIBILITY_SERVICE`.

### Option 1: Install Directly on Your Phone (30 Seconds)
1. Open the **Google Play Store** app.
2. Tap your **Profile icon** (top right) → **Play Protect** → **Settings gear (⚙)** (top right).
3. Temporarily switch **Scan apps with Play Protect** to **OFF**.
4. Tap **`AutoHotspot-debug.apk`** in your Downloads / Files app and tap **Install**.
5. Immediately go back to **Play Protect** and turn **Scan apps with Play Protect** back **ON**.

### Option 2: Install via USB from a PC/Mac (No Play Protect Toggle Needed)
```bash
adb install -r AutoHotspot-debug.apk
```

---

## 2. Enabling Accessibility on Android 13, 14 & 15 ("Restricted Setting")

Android 13+ hides Accessibility switches for sideloaded APKs until you unlock them once:
1. Open **AutoHotspot → Setup** and tap **`App Info →`** under Step 2 (or go to `Settings → Apps → AutoHotspot`).
2. Tap the **⋮** (three-dot menu) in the top-right corner and choose **Allow restricted settings**.
3. Return to **AutoHotspot → Setup**, tap **Enable** on **Accessibility Hotspot Engine**, and switch **AutoHotspot** ON.

---

## 3. Quick Settings First-Page Requirement (3-Second Circuit Breaker)

`HotspotAccessibilityService` enforces a strict 5-state Finite State Machine (`IDLE -> EXPANDING_QS -> FINDING_TILE -> TOGGLING -> DISMISSING_QS -> IDLE`) with a **3-second tile search circuit breaker** and **5-second hard global timeout**:
- Swipe down from the top of your phone to open **Quick Settings** (or **Control Center** on Xiaomi HyperOS).
- Tap **Edit** (pencil icon) and drag your **Hotspot** / **Portable hotspot** / **Mobile Hotspot** tile onto the **first page** of Quick Settings.
- On **Xiaomi HyperOS / Samsung One UI**, also disable battery restrictions (**Setup → Step 3**) so `BluetoothTriggerService` stays running reliably in the background.

---

## 4. Running the Built-In Internal Self-Test

- Inside the phone app, open **Page 3 (Status & Logs)** and tap **Self-Test** to verify all 5 internal checks (Offline Play Protect package verification, `BluetoothTriggerService` MAC/ACL filtering, OEM Quick Settings tile matching, state inspection idempotency, and 5-state FSM + 3-second circuit breaker).
- Every GitHub Actions build also runs `./gradlew testDebugUnitTest` automatically before generating `AutoHotspot-debug.apk`.
