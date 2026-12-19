package dev.fitbridge.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.fitbridge.band.BandSessionHolder

/**
 * Brings the bridge back after a reboot: with the background mode on, the
 * foreground service is restarted and the saved band address reconnected, so
 * notifications reach the band again without opening the app.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!Background.enabled(context)) return
        BridgeService.start(context)
        BandSessionHolder.get(context).reconnectLast()
    }
}
