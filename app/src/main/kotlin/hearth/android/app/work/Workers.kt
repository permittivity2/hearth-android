package hearth.android.app.work

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import hearth.android.app.HearthApp
import hearth.android.core.api.UploadPart
import hearth.android.feature.mail.PollAll
import hearth.android.feature.mail.PolledAccount
import hearth.android.feature.mail.OutboxAttachment
import hearth.android.feature.mail.OutboxSender
import java.util.concurrent.TimeUnit

/** Sends what every attached account's outbox holds, each through its own suite; retries with a backoff while one is away. */
class OutboxWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = HearthApp.graph(applicationContext)
        val resolver = applicationContext.contentResolver
        var retry = false
        for (account in graph.accounts.value) {
            if (!account.sessions.isSignedIn) continue
            val sender = OutboxSender(account.mail) { a -> openAttachment(resolver, a) }
            val run = runCatching { sender.drain() }.getOrElse { e -> Log.w("Hearth", "outbox run failed for ${account.baseDomain}: ${e.message}"); retry = true; continue }
            Log.i("Hearth", "outbox ${account.baseDomain}: sent ${run.sent}, failed ${run.failed}, waiting ${run.waiting}")
            if (run.shouldRetry) retry = true
        }
        return if (retry) Result.retry() else Result.success()
    }

    companion object {
        fun openAttachment(resolver: android.content.ContentResolver, a: OutboxAttachment): UploadPart? {
            val uri = Uri.parse(a.uri)
            runCatching { resolver.openInputStream(uri)?.close() }.getOrElse { return null } ?: return null
            return UploadPart(fileName = a.name, mimeType = a.type, size = a.size) { resolver.openInputStream(uri) ?: throw IllegalStateException("cannot open ${a.name}") }
        }
    }
}

/** Looks for new mail in every attached account and raises the notifications, each naming its account. */
class MailPollWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = HearthApp.graph(applicationContext)
        val accounts = graph.accounts.value.filter { it.sessions.isSignedIn }
        if (accounts.isEmpty()) return Result.success()
        val byKey = accounts.associateBy { it.baseDomain }
        val targets = accounts.mapNotNull { a -> runCatching { PolledAccount(a.baseDomain, a.address.value, a.mail) }.getOrNull() }
        val results = PollAll.run(targets) { t ->
            val a = byKey.getValue(t.key)
            if (a.index.value.abilities.isEmpty() && !a.restoreIndex()) a.loadIndex()
        }
        for (r in results) {
            r.error?.let { e -> Log.w("Hearth", "poll ${r.account.key} failed: ${e.message}"); continue }
            val o = r.outcome ?: continue
            Log.i("Hearth", "poll ${r.account.key} (${o.how}): ${o.newMessages.size} new" + if (o.firstRun) ", first run" else "")
            if (graph.settings.current.notifyNewMail) graph.notifier.notify(r.account.key, byKey[r.account.key]?.address?.value ?: r.account.address, o.newMessages)
        }
        return if (PollAll.shouldRetry(results)) Result.retry() else Result.success()
    }
}

/** Where the app schedules its background work. */
class BackgroundJobs(private val context: Context) {
    private val work: WorkManager get() = WorkManager.getInstance(context)
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Run the outbox now (or as soon as there is a network); a run already waiting is enough. */
    fun runOutbox() {
        val request = OneTimeWorkRequestBuilder<OutboxWorker>().setConstraints(online).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
        work.enqueueUniqueWork(OUTBOX, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** The periodic check for new mail at [minutes] (15 at least, WorkManager's floor); 0 cancels it. */
    fun schedulePoll(minutes: Int) {
        if (minutes <= 0) { work.cancelUniqueWork(POLL); return }
        val request = PeriodicWorkRequestBuilder<MailPollWorker>(minutes.coerceAtLeast(15).toLong(), TimeUnit.MINUTES).setConstraints(online)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES).build()
        work.enqueueUniquePeriodicWork(POLL, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** One check now (Settings' "Check now", and right after a sign-in to set the bookmark). */
    fun pollNow() {
        work.enqueueUniqueWork(POLL_NOW, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<MailPollWorker>().setConstraints(online).build())
    }

    /** Chat's background check (0.17.0): every 15 minutes while its notification switch is on; [on] false cancels it. */
    fun scheduleChatPoll(on: Boolean) {
        if (!on) { work.cancelUniqueWork(CHAT_POLL); return }
        val request = PeriodicWorkRequestBuilder<ChatPollWorker>(15, TimeUnit.MINUTES).setConstraints(online)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES).build()
        work.enqueueUniquePeriodicWork(CHAT_POLL, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun cancelAll() { work.cancelUniqueWork(OUTBOX); work.cancelUniqueWork(POLL); work.cancelUniqueWork(POLL_NOW); work.cancelUniqueWork(CHAT_POLL) }

    companion object {
        const val OUTBOX = "outbox"
        const val POLL = "mail-poll"
        const val POLL_NOW = "mail-poll-now"
        const val CHAT_POLL = "chat-poll"
    }
}
