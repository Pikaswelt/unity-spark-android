package de.crazymine.unityspark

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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

class SparkKeepAliveService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var inBackground: Boolean = false
    private var bgFps: Int = DesktopProfile.DEFAULT_BG_FPS

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        isRunning = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISABLE_BG -> {
                releaseWakeLock()
                listener?.onDisableBackgroundFromNotification()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_QUIT_APP -> {
                releaseWakeLock()
                listener?.onQuitAppFromNotification()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                releaseWakeLock()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                inBackground = intent?.getBooleanExtra(EXTRA_IN_BACKGROUND, inBackground) ?: inBackground
                bgFps = intent?.getIntExtra(EXTRA_BG_FPS, bgFps) ?: bgFps
                if (inBackground) {
                    acquireWakeLock()
                } else {
                    releaseWakeLock()
                }
                startForegroundWithNotification(buildNotification())
            }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        releaseWakeLock()
        stopForegroundCompat()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isRunning = false
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundWithNotification(notification: Notification) {
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        } catch (_: Exception) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val existing = nm.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Unity Spark Hintergrund",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Hält Unity Spark im Hintergrund im Sparmodus online."
                    setShowBadge(false)
                    enableLights(false)
                    enableVibration(false)
                    setSound(null, null)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            this,
            100,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val disableIntent = Intent(this, SparkKeepAliveService::class.java).apply {
            action = ACTION_DISABLE_BG
        }
        val disablePi = PendingIntent.getService(
            this,
            101,
            disableIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val quitIntent = Intent(this, SparkKeepAliveService::class.java).apply {
            action = ACTION_QUIT_APP
        }
        val quitPi = PendingIntent.getService(
            this,
            102,
            quitIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (inBackground) {
            "Unity Spark · Online im Sparmodus ($bgFps FPS)"
        } else {
            "Unity Spark · Hintergrund-Schutz aktiv"
        }
        val text = if (inBackground) {
            "Läuft stromsparend weiter – Session bleibt online. Tippen zum Öffnen."
        } else {
            "Wechselt beim Minimieren automatisch in den Online-Sparmodus ($bgFps FPS)."
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "Sparmodus aus", disablePi)
            .addAction(0, "Beenden", quitPi)
            .build()
    }

    private fun acquireWakeLock() {
        try {
            val wl = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "UnitySpark:BgKeepAlive")
                .also {
                    it.setReferenceCounted(false)
                    wakeLock = it
                }
            if (!wl.isHeld) {
                // Safety cap of 6 hours so a forgotten session cannot drain the device indefinitely.
                wl.acquire(6L * 60L * 60L * 1000L)
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let {
                if (it.isHeld) it.release()
            }
        } catch (_: Exception) {
        }
    }

    interface Listener {
        fun onDisableBackgroundFromNotification()
        fun onQuitAppFromNotification()
    }

    companion object {
        private const val CHANNEL_ID = "unity_spark_keep_alive"
        private const val NOTIFICATION_ID = 4201

        private const val ACTION_UPDATE = "de.crazymine.unityspark.action.BG_UPDATE"
        private const val ACTION_STOP = "de.crazymine.unityspark.action.BG_STOP"
        private const val ACTION_DISABLE_BG = "de.crazymine.unityspark.action.BG_DISABLE"
        private const val ACTION_QUIT_APP = "de.crazymine.unityspark.action.QUIT_APP"

        private const val EXTRA_IN_BACKGROUND = "in_background"
        private const val EXTRA_BG_FPS = "bg_fps"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var listener: Listener? = null

        fun startOrUpdate(context: Context, inBackground: Boolean, bgFps: Int) {
            val intent = Intent(context, SparkKeepAliveService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_IN_BACKGROUND, inBackground)
                putExtra(EXTRA_BG_FPS, bgFps)
            }
            try {
                if (isRunning) {
                    context.startService(intent)
                } else {
                    ContextCompat.startForegroundService(context, intent)
                }
            } catch (_: Exception) {
                try {
                    context.startService(intent)
                } catch (_: Exception) {
                }
            }
        }

        fun stop(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, SparkKeepAliveService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
                try {
                    context.stopService(Intent(context, SparkKeepAliveService::class.java))
                } catch (_: Exception) {
                }
            }
        }
    }
}
