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
import hearth.android.feature.mail.MailPoller
import hearth.android.feature.mail.OutboxAttachment
import hearth.android.feature.mail.OutboxSender
import java.util.concurrent.TimeUnit

/** Sends what the outbox holds; retries with a backoff while the network or the suite is away. */
class OutboxWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = HearthApp.graph(applicationContext)
        if (!graph.sessions.isSignedIn) return Result.success()
        val resolver = applicationContext.contentResolver
        val sender = OutboxSender(graph.mail) { a -> openAttachment(resolver, a) }
        val run = runCatching { sender.drain() }.getOrElse { e -> Log.w("Hearth", "outbox run failed: ${e.message}"); return Result.retry() }
        Log.i("Hearth", "outbox: sent ${run.sent}, failed ${run.failed}, waiting ${run.waiting}")
        return if (run.shouldRetry) Result.retry() else Result.success()
    }

    companion object {
        fun openAttachment(resolver: android.content.ContentResolver, a: OutboxAttachment): UploadPart? {
            val uri = Uri.parse(a.uri)
            runCatching { resolver.openInputStream(uri)?.close() }.getOrElse { return null } ?: return null
            return UploadPart(fileName = a.name, mimeType = a.type, size = a.size) { resolver.openInputStream(uri) ?: throw IllegalStateException("cannot open ${a.name}") }
        }
    }
}

/** Looks for new mail and raises the notifications. */
class MailPollWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = HearthApp.graph(applicationContext)
        if (!graph.sessions.isSignedIn) return Result.success()
        if (graph.index.value.abilities.isEmpty()) runCatching { graph.loadIndex() }.onFailure { return Result.retry() }
        val outcome = runCatching { MailPoller(graph.mail).poll() }.getOrElse { e -> Log.w("Hearth", "poll failed: ${e.message}"); return Result.retry() }
        Log.i("Hearth", "poll (${outcome.how}): ${outcome.newMessages.size} new" + if (outcome.firstRun) ", first run" else "")
        if (graph.settings.current.notifyNewMail) graph.notifier.notify(outcome.newMessages)
        return Result.success()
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

    fun cancelAll() { work.cancelUniqueWork(OUTBOX); work.cancelUniqueWork(POLL); work.cancelUniqueWork(POLL_NOW) }

    companion object {
        const val OUTBOX = "outbox"
        const val POLL = "mail-poll"
        const val POLL_NOW = "mail-poll-now"
    }
}
