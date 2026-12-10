package com.autohotspot.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Restores the [BluetoothMonitorService] automatically after a device reboot or app update
 * and triggers hybrid post-reboot recovery for the built-in UID 2000 hotspot engine.
 */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val validAction = intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (!validAction) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val appCtx = context.applicationContext
                val prefs = PreferencesRepository(appCtx).getSnapshot()

                if (prefs.isAutomationEnabled && prefs.targetDeviceAddress.isNotBlank()) {
                    BluetoothTriggerService.start(appCtx)
                    BluetoothMonitorService.start(appCtx)
                }

                // Hybrid post-reboot recovery: if paired previously and daemon stopped on reboot,
                // post a one-tap reboot reminder notification (BluetoothMonitorService also
                // runs a passive mDNS auto-reconnect listener whenever Wireless Debugging turns ON).
                if (prefs.isBuiltInAdbPaired && !BuiltInAdbManager.isDaemonAliveBlocking(appCtx)) {
                    BluetoothMonitorService.showRebootReminderNotification(appCtx)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
