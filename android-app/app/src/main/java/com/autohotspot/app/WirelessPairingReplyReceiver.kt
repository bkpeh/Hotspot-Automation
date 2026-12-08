package com.autohotspot.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput

/**
 * Internal non-exported [BroadcastReceiver] that captures the 6-digit Wireless Debugging pairing
 * code submitted from the [WirelessPairingService] notification Quick-Reply input.
 */
class WirelessPairingReplyReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_PAIRING_REPLY = "com.autohotspot.app.action.WIRELESS_PAIRING_REPLY"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_PAIRING_REPLY) return
        val remoteResults = RemoteInput.getResultsFromIntent(intent) ?: return
        val rawCode = remoteResults
            .getCharSequence(WirelessPairingService.KEY_PAIRING_CODE)
            ?.toString()
            ?.trim()
            .orEmpty()

        WirelessPairingService.submitPairingCode(context.applicationContext, rawCode)
    }
}
