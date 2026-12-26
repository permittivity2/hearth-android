package hearth.android.app.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import hearth.android.app.MainActivity
import hearth.android.feature.mail.MailRepository
import hearth.android.feature.mail.NewMessage

/**
 * One notification per new message, grouped under a summary; tapping one opens the message in the app
 * (MainActivity with [MainActivity.EXTRA_OPEN_MAILBOX] and [MainActivity.EXTRA_OPEN_UID]).
 */
class MailNotifier(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    init {
        context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, "New mail", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "A notification for each new message found by the background check" },
        )
    }

    fun allowed(): Boolean = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun notify(messages: List<NewMessage>) {
        if (messages.isEmpty() || !allowed()) return
        for (m in messages) {
            val open = Intent(context, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_MESSAGE
                putExtra(MainActivity.EXTRA_OPEN_MAILBOX, m.mailbox); putExtra(MainActivity.EXTRA_OPEN_UID, m.header.uid)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val id = idOf(m.mailbox, m.header.uid)
            val pending = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(MailRepository.nameOf(m.header.from).ifBlank { "New message" })
                .setContentText(m.header.subject?.takeIf { it.isNotBlank() } ?: "(no subject)")
                .setSubText(m.mailbox.takeIf { it != "INBOX" })
                .setContentIntent(pending).setAutoCancel(true).setGroup(GROUP).setCategory(NotificationCompat.CATEGORY_EMAIL)
                .build()
            runCatching { manager.notify(id, n) }
        }
        val summary = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("New mail")
            .setContentText("${messages.size} new message${if (messages.size == 1) "" else "s"}")
            .setContentIntent(PendingIntent.getActivity(context, SUMMARY_ID, Intent(context, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setGroup(GROUP).setGroupSummary(true).setAutoCancel(true)
            .build()
        runCatching { manager.notify(SUMMARY_ID, summary) }
    }

    /** The message was opened: its notification goes. */
    fun dismiss(mailbox: String, uid: Long) = runCatching { manager.cancel(idOf(mailbox, uid)) }

    companion object {
        const val CHANNEL = "new-mail"
        const val GROUP = "hearth.mail"
        const val SUMMARY_ID = 1
        fun idOf(mailbox: String, uid: Long): Int = (mailbox.hashCode() * 31 + uid.toInt()) and 0x7fffffff or 2
    }
}
