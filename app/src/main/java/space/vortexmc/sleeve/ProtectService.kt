package space.vortexmc.sleeve

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

/**
 * Keeps Sleeve running, and the phone awake, while [Locked.protect] works, and shows how far it is. The notification says
 * nothing about what is being protected: no names and no pictures.
 */
class ProtectService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var awake: PowerManager.WakeLock? = null
    private val notes get() = getSystemService(NotificationManager::class.java)

    private val watch = object : Runnable {
        override fun run() {
            val p = Locked.protecting ?: return end()
            notes.notify(RUNNING, progress(p))
            main.postDelayed(this, 1000)
        }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        notes.createNotificationChannel(NotificationChannel(CHANNEL, "Protecting videos", NotificationManager.IMPORTANCE_LOW))
        // Android wants this every time the service is started, even if there turns out to be nothing left to do.
        val first = progress(Locked.protecting)
        if (Build.VERSION.SDK_INT >= 29) startForeground(RUNNING, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(RUNNING, first)
        if (intent?.action == STOP) Locked.stopProtecting(true) else notes.cancel(ENDED)
        if (awake == null) awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Sleeve:protect").apply { setReferenceCounted(false); acquire(LONGEST) }
        Locked.finished = { said -> if (said != null) notes.notify(ENDED, note(said).setAutoCancel(true).build()) }
        main.removeCallbacks(watch)
        main.post(watch)
        return START_NOT_STICKY
    }

    /** Android gives this kind of work a limited time each day. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Locked.stopProtecting()
        notes.notify(ENDED, note("Protecting is paused. Open Locked to carry on.").setAutoCancel(true).build())
        end()
    }

    private fun end() {
        main.removeCallbacks(watch)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        main.removeCallbacks(watch)
        awake?.let { if (it.isHeld) it.release() }
        awake = null
        super.onDestroy()
    }

    private fun note(title: String) = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_mark).setContentTitle(title)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, LockedActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE))

    private fun progress(p: Locked.Protecting?): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, ProtectService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return note("Protecting videos").setOngoing(true).setOnlyAlertOnce(true)
            .setContentText(if (p == null) "Finishing" else "${p.at} of ${p.of}, ${p.percent}%")
            .setProgress(100, p?.percent ?: 0, p == null)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_lock), "Stop", stop).build())
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()
    }

    companion object {
        private const val CHANNEL = "protect"
        private const val STOP = "space.vortexmc.sleeve.STOP_PROTECTING"
        private const val RUNNING = 1
        private const val ENDED = 2
        private const val LONGEST = 6 * 3_600_000L

        /** Only works while a screen of Sleeve is in front, which it is when the work is started. */
        fun start(c: Context) {
            try { c.startForegroundService(Intent(c, ProtectService::class.java)) } catch (e: Exception) { Locked.warn("Staying awake for protecting failed", e) }
        }
    }
}
