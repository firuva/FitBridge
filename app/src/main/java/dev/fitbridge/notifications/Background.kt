package dev.fitbridge.notifications

import android.content.Context

/**
 * Options that decide how far notification forwarding works without the app
 * on screen. Stored in the same prefs file the status notification uses.
 *
 * - background: hold a foreground service, so the process (band link and
 *   listener callbacks) survives leaving the app and is restarted after boot.
 * - forwarding: hand phone notifications to the band at all. The listener is
 *   bound by the system regardless; this switch stops the forwarding itself.
 */
object Background {

    private const val PREFS = "fitbridge_settings"
    private const val KEY_BACKGROUND = "background_mode"
    private const val KEY_FORWARDING = "forwarding"

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_BACKGROUND, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BACKGROUND, enabled).apply()
        if (enabled) BridgeService.start(context) else BridgeService.stop(context)
    }

    /** Forwarding defaults to on: the notification access grant is the real gate. */
    fun forwarding(context: Context): Boolean = prefs(context).getBoolean(KEY_FORWARDING, true)

    fun setForwarding(context: Context, forwarding: Boolean) {
        prefs(context).edit().putBoolean(KEY_FORWARDING, forwarding).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
