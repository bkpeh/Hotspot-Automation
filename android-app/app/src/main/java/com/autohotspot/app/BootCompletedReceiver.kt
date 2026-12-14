package com.autohotspot.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Restores [BluetoothTriggerService] and [BluetoothMonitorService] automatically after a device
 * reboot or app update when automation is enabled.
 */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val validAction = intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (!validAction) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                runCatching {
                    val appCtx = context.applicationContext
                    val prefs = PreferencesRepository(appCtx).getSnapshot()

                    if (prefs.isAutomationEnabled && prefs.targetDeviceAddress.isNotBlank()) {
                        BluetoothTriggerService.start(appCtx)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
