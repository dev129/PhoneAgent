package com.dev129.phoneagent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock

/**
 * Runs the model download in the background with a progress notification, so it keeps going
 * when you leave the app or the screen turns off, and never runs on the screen thread.
 * The download itself and its state live in [ModelSetup]; this service only keeps it alive.
 */
class DownloadService : Service() {

    private val app get() = application as PhoneAgentApp
    private val nm by lazy { getSystemService(NotificationManager::class.java) }
    @Volatile private var worker: Thread? = null
    private var lastNotify = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try { nm.createNotificationChannel(NotificationChannel(CHANNEL, "Model download", NotificationManager.IMPORTANCE_LOW)) }
        catch (e: Throwable) { app.crashLog.caught("download notification channel", e) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must be called within a few seconds of starting, or Android closes the app.
        val n = progressNotification("Starting the download…", -1f)
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(ID, n)
        } catch (e: Throwable) {
            // Without its notification the service would be closed by Android, taking the app with it.
            // Stop it now and download in a plain thread instead.
            app.crashLog.caught("starting the download notification", e)
            stopSelf()
            if (intent?.action != ACTION_CANCEL) app.modelSetup.downloadWithoutService()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_CANCEL) {
            app.modelSetup.cancel()
            if (worker?.isAlive != true) finishWith(app.modelSetup)
            return START_NOT_STICKY
        }
        if (worker?.isAlive == true) return START_NOT_STICKY
        val w = Thread({ runDownload() }, "PhoneAgent-download")
        worker = w
        w.start()
        return START_NOT_STICKY
    }

    private fun runDownload() {
        val wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PhoneAgent:download")
        @Suppress("DEPRECATION")
        val wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
            ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PhoneAgent:download")
        try {
            try { wake.acquire(3 * 60 * 60 * 1000L) } catch (_: Throwable) {}
            try { wifi?.acquire() } catch (_: Throwable) {}
            app.modelSetup.runPendingDownload { line, fraction -> maybeNotify(line, fraction) }
        } catch (e: Throwable) {
            app.crashLog.caught("model download service", e)
        } finally {
            try { if (wake.isHeld) wake.release() } catch (_: Throwable) {}
            try { if (wifi?.isHeld == true) wifi.release() } catch (_: Throwable) {}
            finishWith(app.modelSetup)
        }
    }

    private fun maybeNotify(line: String, fraction: Float) {
        val now = SystemClock.uptimeMillis()
        if (now - lastNotify < 1000) return
        lastNotify = now
        try { nm.notify(ID, progressNotification(line, fraction)) } catch (_: Throwable) {}
    }

    private fun finishWith(ms: ModelSetup) {
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) {}
        val title = when {
            ms.ready -> "AI model ready"
            ms.failed -> "Model download stopped"
            else -> null
        }
        if (title != null) {
            val done = Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_agent)
                .setContentTitle(title)
                .setContentText(ms.line)
                .setStyle(Notification.BigTextStyle().bigText(ms.line))
                .setAutoCancel(true)
                .setContentIntent(openApp())
                .build()
            try { nm.notify(ID_DONE, done) } catch (_: Throwable) {}
        }
        stopSelf()
    }

    private fun progressNotification(line: String, fraction: Float): Notification {
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_agent)
            .setContentTitle("Downloading the AI model")
            .setContentText(line)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .addAction(Notification.Action.Builder(null, "Cancel",
                PendingIntent.getService(this, 1, Intent(this, DownloadService::class.java).setAction(ACTION_CANCEL),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
        if (fraction >= 0) b.setProgress(1000, (fraction * 1000).toInt(), false) else b.setProgress(0, 0, true)
        return b.build()
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val CHANNEL = "model_download"
        const val ID = 41
        const val ID_DONE = 42
        const val ACTION_CANCEL = "com.dev129.phoneagent.CANCEL_DOWNLOAD"

        /** Starts the service. Returns false if Android refused, so the caller can run it in a plain thread. */
        fun start(ctx: Context): Boolean = try {
            val i = Intent(ctx, DownloadService::class.java)
            ctx.startForegroundService(i)
            true
        } catch (e: Throwable) {
            PhoneAgentApp.instance.crashLog.caught("starting the download service", e)
            false
        }
    }
}
