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
 * (MainActivity with [MainActivity.EXTRA_OPEN_ACCOUNT], [MainActivity.EXTRA_OPEN_MAILBOX] and [MainActivity.EXTRA_OPEN_UID]).
 */
class MailNotifier(private val context: Context, private val token: String = "") {
    private val manager = NotificationManagerCompat.from(context)

    init {
        context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, "New mail", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "A notification for each new message found by the background check" },
        )
    }

    fun allowed(): Boolean = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /**
     * The new messages of one account: one notification each, grouped under a summary per account; each names the
     * account ([address]) so two suites' mail is told apart, and tapping one switches to that account and opens it.
     */
    @android.annotation.SuppressLint("MissingPermission") // allowed() checks POST_NOTIFICATIONS first
    fun notify(baseDomain: String, address: String, messages: List<NewMessage>) {
        if (messages.isEmpty() || !allowed()) return
        val group = groupOf(baseDomain)
        for (m in messages) {
            val open = Intent(context, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_MESSAGE
                putExtra(MainActivity.EXTRA_OPEN_ACCOUNT, baseDomain)
                putExtra(MainActivity.EXTRA_OPEN_MAILBOX, m.mailbox); putExtra(MainActivity.EXTRA_OPEN_UID, m.header.uid)
                putExtra(hearth.android.app.IntentToken.EXTRA, token)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val id = idOf(baseDomain, m.mailbox, m.header.uid)
            val pending = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(MailRepository.nameOf(m.header.from).ifBlank { "New message" })
                .setContentText(m.header.subject?.takeIf { it.isNotBlank() } ?: "(no subject)")
                .setSubText(if (m.mailbox == "INBOX") address else "$address, ${m.mailbox}")
                .setContentIntent(pending).setAutoCancel(true).setGroup(group).setCategory(NotificationCompat.CATEGORY_EMAIL)
                .build()
            runCatching { manager.notify(id, n) }
        }
        val summaryId = summaryIdOf(baseDomain)
        val openAccount = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_ACCOUNT
            putExtra(MainActivity.EXTRA_OPEN_ACCOUNT, baseDomain)
            putExtra(hearth.android.app.IntentToken.EXTRA, token)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val summary = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("New mail")
            .setContentText("${messages.size} new message${if (messages.size == 1) "" else "s"} for $address")
            .setSubText(address)
            .setContentIntent(PendingIntent.getActivity(context, summaryId, openAccount, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setGroup(group).setGroupSummary(true).setAutoCancel(true)
            .build()
        runCatching { manager.notify(summaryId, summary) }
    }

    /** The message was opened: its notification goes. */
    fun dismiss(baseDomain: String, mailbox: String, uid: Long) = runCatching { manager.cancel(idOf(baseDomain, mailbox, uid)) }

    /** A detached account: every notification of its group goes. */
    fun cancelAccount(baseDomain: String) {
        val group = groupOf(baseDomain)
        runCatching {
            context.getSystemService(NotificationManager::class.java)?.activeNotifications?.filter { it.notification.group == group }?.forEach { manager.cancel(it.id) }
        }
        runCatching { manager.cancel(summaryIdOf(baseDomain)) }
    }

    companion object {
        const val CHANNEL = "new-mail"
        const val GROUP = "hearth.mail"
        fun groupOf(baseDomain: String) = "$GROUP.$baseDomain"
        /** Never 0 or 1 (0 is refused by the system); differs per account. */
        fun summaryIdOf(baseDomain: String): Int = ((baseDomain.hashCode() * 31) and 0x7ffffffe) or 1
        fun idOf(baseDomain: String, mailbox: String, uid: Long): Int = ((baseDomain.hashCode() * 31 + mailbox.hashCode()) * 31 + uid.toInt()) and 0x7ffffffe
    }
}
