package com.dev129.phoneagent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/** Notifications: an ongoing "working" one with Stop, and a high-priority "your turn / allow?" one. */
class Notifier(private val ctx: Context) {

    private val nm = ctx.getSystemService(NotificationManager::class.java)

    init {
        nm.createNotificationChannel(
            NotificationChannel(CH_WORK, "Agent working", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_TURN, "Your turn", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Login, payment and approval requests from the agent"
            }
        )
    }

    fun working(task: String, status: String) {
        val n = Notification.Builder(ctx, CH_WORK)
            .setSmallIcon(R.drawable.ic_stat_agent)
            .setContentTitle("Working: " + task.take(60))
            .setContentText(status)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .addAction(action("Stop", ControlReceiver.STOP))
            .build()
        nm.notify(ID_WORK, n)
    }

    fun yourTurn(title: String, text: String, allowOverride: Boolean) {
        val b = Notification.Builder(ctx, CH_TURN)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setContentIntent(openApp())
            .addAction(action("Continue", ControlReceiver.CONTINUE))
        if (allowOverride) b.addAction(action("Screen is safe", ControlReceiver.SAFE_OVERRIDE))
        b.addAction(action("Stop", ControlReceiver.STOP))
        nm.notify(ID_TURN, b.build())
    }

    fun confirm(title: String, text: String) {
        val n = Notification.Builder(ctx, CH_TURN)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setContentIntent(openApp())
            .addAction(action("Allow", ControlReceiver.ALLOW))
            .addAction(action("Deny", ControlReceiver.DENY))
            .addAction(action("Stop", ControlReceiver.STOP))
            .build()
        nm.notify(ID_TURN, n)
    }

    fun question(text: String) {
        val n = Notification.Builder(ctx, CH_TURN)
            .setSmallIcon(android.R.drawable.ic_menu_help)
            .setContentTitle("Agent has a question")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .addAction(action("Stop", ControlReceiver.STOP))
            .build()
        nm.notify(ID_TURN, n)
    }

    fun done(text: String) {
        nm.cancel(ID_TURN)
        val n = Notification.Builder(ctx, CH_WORK)
            .setSmallIcon(R.drawable.ic_stat_agent)
            .setContentTitle("Done")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        nm.notify(ID_WORK, n)
    }

    /** The model got stuck: tells you plainly what it couldn't do, on the loud channel. */
    fun couldNotFinish(report: String) {
        nm.cancel(ID_TURN)
        val n = Notification.Builder(ctx, CH_TURN)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Couldn't finish – your turn")
            .setContentText(report.lineSequence().firstOrNull().orEmpty())
            .setStyle(Notification.BigTextStyle().bigText(report))
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        nm.notify(ID_WORK, n)
    }

    fun clearTurn() = nm.cancel(ID_TURN)

    /** After the service turned itself off for an app that blocks accessibility. */
    fun turnedOff(appLabel: String, canSelfEnable: Boolean) {
        val text = "So $appLabel can log in. Turn it back on when you're done" +
            (if (canSelfEnable) "." else ", or hold both volume keys if you set up the shortcut.")
        val back: PendingIntent = if (canSelfEnable) {
            PendingIntent.getBroadcast(
                ctx, 7, Intent(ctx, ControlReceiver::class.java).setAction(ControlReceiver.REENABLE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        } else {
            PendingIntent.getActivity(
                ctx, 8,
                Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }
        val n = Notification.Builder(ctx, CH_TURN)
            .setSmallIcon(android.R.drawable.ic_media_pause)
            .setContentTitle("PhoneAgent is off")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(back)
            .addAction(Notification.Action.Builder(null, "Turn back on", back).build())
            .build()
        nm.notify(ID_OFF, n)
    }

    fun clearOff() = nm.cancel(ID_OFF)

    private fun action(title: String, what: String): Notification.Action {
        val i = Intent(ctx, ControlReceiver::class.java).setAction(what)
        val pi = PendingIntent.getBroadcast(
            ctx, what.hashCode(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Action.Builder(null, title, pi).build()
    }

    private fun openApp(): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            ctx, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private companion object {
        const val CH_WORK = "agent_work"
        const val CH_TURN = "agent_turn"
        const val ID_WORK = 1
        const val ID_TURN = 2
        const val ID_OFF = 3
    }
}
