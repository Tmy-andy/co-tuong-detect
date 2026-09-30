package cotuong.app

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
import android.os.PowerManager

// Keeps recognition running with the screen off: foreground service, CPU wake lock, progress notification
class RunService : Service() {
    private var lock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        lock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cotuong:run")
            .apply { acquire(3 * 60 * 60 * 1000L) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = build(this, "Đang chuẩn bị…", 0, true)
        if (Build.VERSION.SDK_INT >= 29) startForeground(RUNNING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(RUNNING, n)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        lock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        private const val RUNNING = 1
        private const val DONE = 2
        private const val CHANNEL = "run"

        fun start(c: Context) = c.startForegroundService(Intent(c, RunService::class.java))

        fun progress(c: Context, text: String, percent: Int) = manager(c).notify(RUNNING, build(c, text, percent, true))

        // Stops the service and leaves a tappable result notification
        fun finish(c: Context, text: String) {
            c.stopService(Intent(c, RunService::class.java))
            manager(c).notify(DONE, build(c, text, -1, false))
        }

        private fun manager(c: Context) = (c.getSystemService(NOTIFICATION_SERVICE) as NotificationManager).also {
            it.createNotificationChannel(NotificationChannel(CHANNEL, "Nhận diện video", NotificationManager.IMPORTANCE_LOW))
        }

        private fun build(c: Context, text: String, percent: Int, ongoing: Boolean): Notification {
            manager(c)
            val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return Notification.Builder(c, CHANNEL)
                .setSmallIcon(if (ongoing) android.R.drawable.stat_sys_download else android.R.drawable.stat_sys_download_done)
                .setContentTitle(if (ongoing) "Cờ Tướng: đang nhận diện" else "Cờ Tướng: nhận diện xong")
                .setContentText(text)
                .apply { if (percent >= 0) setProgress(100, percent, false) }
                .setOngoing(ongoing).setAutoCancel(!ongoing).setOnlyAlertOnce(true)
                .setContentIntent(open)
                .build()
        }
    }
}
