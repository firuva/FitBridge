package dev.fitbridge.band

import android.content.Context

/**
 * Holds the one [BandSession] of the process.
 *
 * The session owns the band link and the bridge the notification listener
 * sends through, so it must outlive the activity: a rotation or returning
 * from the notification shade recreates the activity, and a session tied to
 * it would drop the connection and stop forwarding. It is built on the
 * application context, so holding it never leaks an activity.
 */
object BandSessionHolder {

    @Volatile
    private var session: BandSession? = null

    fun get(context: Context): BandSession {
        session?.let { return it }
        return synchronized(this) {
            session ?: BandSession(context.applicationContext).also { session = it }
        }
    }
}
