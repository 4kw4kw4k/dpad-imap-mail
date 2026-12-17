package fr.brice.maildpad

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.app.Notification
import kotlin.concurrent.thread

// Actualisation périodique économe : alarme inexacte toutes les 30 min,
// pas de service permanent, une seule requête SEARCH UNSEEN, notification
// seulement si le nombre de non-lus augmente.
object MailAlarm {
    private const val INTERVAL_MS = 30L * 60L * 1000L

    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getBroadcast(
            ctx, 1, Intent(ctx, MailAlarmReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.setInexactRepeating(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + INTERVAL_MS,
            INTERVAL_MS, pi
        )
    }
}

class MailAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        if (!Account.hasAccount(ctx)) return
        val pending = goAsync()
        thread {
            try {
                val imap = ImapClient(Account.config(ctx), Account.password(ctx))
                val unseen = try {
                    imap.connect()
                    imap.selectInbox().second
                } finally { imap.close() }
                val prefs = ctx.getSharedPreferences("maildpad", Context.MODE_PRIVATE)
                val previous = prefs.getInt("last_unseen", 0)
                prefs.edit().putInt("last_unseen", unseen).apply()
                if (unseen > previous) notifyNewMail(ctx, unseen)
            } catch (_: Exception) {
                // Silencieux : pas de notification d'erreur toutes les 30 min.
            } finally {
                pending.finish()
            }
        }
    }

    private fun notifyNewMail(ctx: Context, unseen: Int) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel("mail", "Nouveaux messages", NotificationManager.IMPORTANCE_DEFAULT)
        )
        val open = PendingIntent.getActivity(
            ctx, 2, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = Notification.Builder(ctx, "mail")
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle("Mail D-pad")
            .setContentText("$unseen message(s) non lu(s)")
            .setNumber(unseen)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        nm.notify(1, notif)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        MailAlarm.schedule(ctx)
    }
}
