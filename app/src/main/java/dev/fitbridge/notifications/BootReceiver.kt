package dev.fitbridge.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.fitbridge.band.BandSessionHolder
import dev.fitbridge.ble.BlePermissions

/**
 * Brings the bridge back after a reboot: with the background mode on, the
 * foreground service is restarted and the saved band address reconnected, so
 * notifications reach the band again without opening the app.
 *
 * A boot broadcast may run with runtime permissions revoked (Android 12+
 * BLUETOOTH_CONNECT is revocable), so everything here is guarded: a failing
 * start must never crash the receiver and break the boot.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!Background.enabled(context)) return
        runCatching { BridgeService.start(context) }
        if (!BlePermissions.granted(context)) return
        runCatching { BandSessionHolder.get(context).reconnectLast() }
    }
}
