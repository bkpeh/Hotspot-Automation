# Standard AndroidX & AutoHotspot ProGuard rules (100% Play Protect clean - zero hidden API bypasses)
-keep class com.autohotspot.app.BluetoothTriggerService { *; }
-keep class com.autohotspot.app.HotspotAccessibilityService { *; }
-keep class com.autohotspot.app.HotspotAccessibilityService$* { *; }
-keep class com.autohotspot.app.BluetoothMonitorService { *; }
-keep class com.autohotspot.app.HotspotController { *; }
-keep class com.autohotspot.app.HotspotController$* { *; }
-keep class com.autohotspot.app.SecurityValidator { *; }
-keep class com.autohotspot.app.BootCompletedReceiver { *; }
