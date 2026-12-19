package fr.brice.maildpad

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.app.Notification
import kotlin.concurrent.thread

// Actualisation périodique économe : alarme inexacte toutes les 30 min,
// pas de service permanent, une seule requête SEARCH UNSEEN, notification
// seulement si le nombre de non-lus augmente.
object MailAlarm {
    private const val INTERVAL_MS = 30L * 60L * 1000L

    fun schedule(ctx: Context) {
        // Déjà programmée : ne pas réarmer, sinon chaque ouverture de
        // l'application repousse le contrôle de 30 minutes et il peut
        // ne jamais avoir lieu. Après redémarrage ou mise à jour,
        // l'alarme n'existe plus et FLAG_NO_CREATE renvoie null.
        val existing = PendingIntent.getBroadcast(
            ctx, 1, Intent(ctx, MailAlarmReceiver::class.java),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (existing != null) return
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
        // Hors ligne (mode avion, pas de réseau) : ne pas réveiller la
        // radio ni attendre le délai de connexion de 20 s pour rien.
        if (!hasNetwork(ctx)) return
        val pending = goAsync()
        thread {
            try {
                val imap = ImapClient(Account.config(ctx), Account.password(ctx))
                val unseen = try {
                    imap.connect()
                    // STATUS seul, sans SELECT ni LOGOUT : le minimum
                    // d'allers-retours et de temps radio éveillé.
                    imap.unseenInbox()
                } finally { imap.closeSocketOnly() }
                if (unseen < 0) return@thread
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

    private fun hasNetwork(ctx: Context): Boolean {
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE)
                as ConnectivityManager
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true // en cas de doute, tenter la connexion comme avant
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
