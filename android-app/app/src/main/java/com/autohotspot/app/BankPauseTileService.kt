package com.autohotspot.app

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * 1-Tap Quick Settings Tile ("Bank Pause") for Android 8.0–15:
 *  - When AutoHotspot Accessibility is ON: 1 tap immediately pauses it (`disableSelf()`) so
 *    even the strictest banking apps open with zero warning.
 *  - When AutoHotspot Accessibility is OFF: 1 tap opens Android Accessibility Settings directly
 *    to flip AutoHotspot back ON.
 */
class BankPauseTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTileState()
    }

    override fun onClick() {
        super.onClick()
        val isActive = HotspotAccessibilityService.isServiceConnected() ||
            HotspotAccessibilityService.isAccessibilityServiceEnabled(applicationContext)

        if (isActive) {
            BankAppGuard.handleManualBankPause(applicationContext)
            updateTileUi(isAccessibilityActive = false)
        } else {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this,
                    430,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                runCatching { startActivityAndCollapse(pi) }
            } else {
                @Suppress("DEPRECATION")
                runCatching { startActivityAndCollapse(intent) }
            }
        }
    }

    private fun refreshTileState() {
        val active = HotspotAccessibilityService.isServiceConnected() ||
            HotspotAccessibilityService.isAccessibilityServiceEnabled(applicationContext)
        updateTileUi(active)
    }

    private fun updateTileUi(isAccessibilityActive: Boolean) {
        val tile = qsTile ?: return
        tile.label = "Bank Pause"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (isAccessibilityActive) "Tap to Pause" else "Paused · Tap ON"
        }
        tile.state = if (isAccessibilityActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        runCatching { tile.updateTile() }
    }
}
