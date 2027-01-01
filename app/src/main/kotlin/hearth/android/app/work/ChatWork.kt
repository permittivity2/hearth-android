package hearth.android.app.work

import android.Manifest
import android.app.Notification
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
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import hearth.android.app.HearthApp
import hearth.android.app.MainActivity
import hearth.android.feature.chat.BackgroundCheck
import hearth.android.feature.chat.HttpChatTransport
import hearth.android.feature.chat.PendingRemovals

/**
 * Chat's one notification: "New message" -- no sender, no text, no conversation, no count -- on its own channel
 * `chat`, hidden from the lock screen (VISIBILITY_SECRET on the channel and on the notification). Tapping it opens
 * the app on the Chat tab, where the lock asks for the passcode as usual.
 */
class ChatNotifier(private val context: Context, private val token: String = "") {
    private val manager = NotificationManagerCompat.from(context)

    init {
        context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, "Chat", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "One notification when new chat messages are waiting. It never shows who wrote or what."
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            },
        )
    }

    fun allowed(): Boolean = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    @android.annotation.SuppressLint("MissingPermission") // allowed() checks POST_NOTIFICATIONS first
    fun newMessage(baseDomain: String) {
        if (!allowed()) return
        val open = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_CHAT
            putExtra(MainActivity.EXTRA_OPEN_ACCOUNT, baseDomain)
            putExtra(hearth.android.app.IntentToken.EXTRA, token)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("New message")
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(PendingIntent.getActivity(context, idOf(baseDomain), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(idOf(baseDomain), n) }
    }

    fun cancel(baseDomain: String) { runCatching { manager.cancel(idOf(baseDomain)) } }

    companion object {
        const val CHANNEL = "chat"
        fun idOf(baseDomain: String): Int = ((baseDomain.hashCode() * 31 + 7) and 0x7ffffffe) or 2
    }
}

/**
 * The background check for chat (every 15 minutes while the switch is on; v1 has no push). It never opens the store:
 * [BackgroundCheck] asks `chat-changes` as this phone's device from the cursor the app last processed, does not ack,
 * and only says whether items arrived that no notification was raised for yet. An account whose chat is open on the
 * screen is skipped (its live connection has them).
 */
class ChatPollWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = HearthApp.graph(applicationContext)
        if (!graph.chatMarks.notify) return Result.success()
        var failed = false
        for (a in graph.accounts.value) {
            if (!a.sessions.isSignedIn || !a.tokensSafe) continue
            // a reset the check sees is only marked (it never opens or erases a store): the app erases and says so when it opens
            val transport = HttpChatTransport(a.client().http, "https://api.${a.baseDomain}/api/v1/chat",
                hearth.android.feature.chat.ResetWatch({ graph.chatMarks.epoch(a.baseDomain) }, { graph.chatMarks.setResetPending(a.baseDomain, true) }))
            // device removals still owed to the relay (a forget or a wipe while it could not be reached)
            if (graph.chatMarks.pendingRemovals(a.baseDomain).isNotEmpty()) runCatching { PendingRemovals.retry(graph.chatMarks, a.baseDomain, transport) }
            if (a.chatIfStarted?.isOpen == true) continue
            runCatching { BackgroundCheck(graph.chatMarks).check(a.baseDomain, transport) }
                .onSuccess { if (it) graph.chatNotifier.newMessage(a.baseDomain) }
                .onFailure { failed = true }
        }
        return if (failed) Result.retry() else Result.success()
    }
}
