package dev.fitbridge.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import dev.fitbridge.MainActivity

/**
 * Persistent status notification ("Подключено · заряд 65%"). It is shown
 * while the toggle in the band tab is on and is refreshed whenever the
 * connection or battery state changes.
 */
object StatusNotification {

    private const val CHANNEL = "fitbridge_status"
    private const val ID = 100
    private const val PREFS = "fitbridge_settings"
    private const val KEY_ENABLED = "status_notification"

    /** Whether the user enabled the status notification. */
    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (!enabled) cancel(context)
    }

    /**
     * Shows or updates the notification with the current state, or removes it
     * when the toggle is off.
     */
    fun update(context: Context, connected: Boolean, battery: Int?, charging: Int) {
        if (!enabled(context)) {
            cancel(context)
            return
        }
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "FitBridge status", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val openApp = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val state = if (connected) "Подключено" else "Не подключено"
        val batteryText = battery?.let {
            " · заряд $it%" + if (charging > 0) " ⚡" else ""
        }.orEmpty()
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        val notification = builder
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("FitBridge")
            .setContentText(state + batteryText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp)
            .build()
        manager.notify(ID, notification)
    }

    fun cancel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.cancel(ID)
    }
}
