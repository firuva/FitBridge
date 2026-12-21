package dev.fitbridge.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import dev.fitbridge.MainActivity

/**
 * Keeps FitBridge alive in the background so notifications keep reaching the
 * band and the link survives the activity being closed.
 *
 * On Android 8+ a plain background process is killed soon after the user
 * leaves it; a foreground service with an ongoing notification is not. The
 * service starts when the "фоновый режим" option is on: on boot, when the
 * activity opens and when the option is switched on. Turning the option off
 * stops it.
 *
 * It holds no state of its own: the band session is the process-wide one from
 * BandSessionHolder, and the notification listener is bound by the system;
 * this service only keeps the process alive.
 */
class BridgeService : Service() {

    override fun onCreate() {
        super.onCreate()
        // After a kill/restart with the option off there is nothing to keep
        // alive: do not flash a notification for a service that stops at once.
        if (Background.enabled(this)) showForegroundNotification()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Background.enabled(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Restarted by the system after a kill: drop a stale notification and
        // re-show ours, so the process comes back with a foreground service.
        if (!showForegroundNotification()) return START_NOT_STICKY
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Posts the ongoing notification and enters the foreground state.
     * Returns false when the system refused (e.g. a revoked permission or a
     * forbidden start): the service then stops instead of crashing.
     */
    private fun showForegroundNotification(): Boolean {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "FitBridge в фоне", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("FitBridge")
            .setContentText("Уведомления пересылаются на часы")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp)
            .build()
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(ID, notification)
            }
            true
        }.getOrElse {
            stopSelf()
            false
        }
    }

    companion object {
        const val CHANNEL = "fitbridge_service"
        const val ID = 101

        /** Starts the service unless it is already running. */
        fun start(context: Context) {
            val intent = Intent(context, BridgeService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BridgeService::class.java))
        }
    }
}
