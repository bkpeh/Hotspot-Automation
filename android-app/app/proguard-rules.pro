# Keep HiddenApiBypass and HotspotController reflection targets intact in release builds
-keep class org.lsposed.hiddenapibypass.** { *; }
-keep class com.autohotspot.app.HotspotController { *; }
-keep class com.autohotspot.app.HotspotController$* { *; }
-keep class com.autohotspot.app.BluetoothMonitorService { *; }
-keep class com.autohotspot.app.BootCompletedReceiver { *; }
-dontwarn android.net.TetheringManager**
-dontwarn android.net.ConnectivityManager**
