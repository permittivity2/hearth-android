package hearth.android.app

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import hearth.android.feature.calendar.CalendarApi
import hearth.android.feature.calendar.CalendarDatabase
import hearth.android.feature.calendar.CalendarRepository
import hearth.android.feature.calendar.RoomCalendarStore
import hearth.android.feature.calendar.hasCalendar
import hearth.android.feature.contacts.ContactsAbilities
import hearth.android.feature.contacts.ContactsApi
import hearth.android.feature.contacts.ContactsDatabase
import hearth.android.feature.contacts.ContactsRepository
import hearth.android.feature.contacts.RoomContactsStore
import hearth.android.feature.contacts.RoomPhoneContactsStore
import hearth.android.feature.contacts.hasContacts
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Contacts and calendar per attached account (0.7.0): each account its own repositories over its own database files
 * (`pim-contacts-<bd>.db`, `pim-calendar-<bd>.db`), kept apart from the mail/drive/notes cache so the two grow on
 * their own. Detaching an account deletes both files.
 */
object Pim {
    private class Entry(val contacts: ContactsRepository, val contactsDb: ContactsDatabase, val calendar: CalendarRepository, val calendarDb: CalendarDatabase)
    private val entries = ConcurrentHashMap<String, Entry>()

    fun contactsDbName(baseDomain: String) = "pim-contacts-$baseDomain.db"
    fun calendarDbName(baseDomain: String) = "pim-calendar-$baseDomain.db"

    private fun entry(context: Context, a: AccountGraph): Entry = entries.getOrPut(a.baseDomain) {
        val app = context.applicationContext
        val queued = { PimSyncWorker.enqueue(app) }
        val cdb = ContactsDatabase.open(app, contactsDbName(a.baseDomain))
        val kdb = CalendarDatabase.open(app, calendarDbName(a.baseDomain))
        var contactsApi: ContactsApi? = null
        var calendarApi: CalendarApi? = null
        Entry(
            // 0.8.0: the phone's own imports live in the same file (detach deletes them) but their own table, never sent;
            // photos and deleting for good follow the suite's index
            ContactsRepository({ contactsApi ?: ContactsApi.of(a.client()).also { contactsApi = it } }, RoomContactsStore(cdb),
                phone = RoomPhoneContactsStore(cdb), abilitiesOf = { ContactsAbilities.of(a.index.value) }, onQueued = queued), cdb,
            CalendarRepository({ calendarApi ?: CalendarApi.of(a.client()).also { calendarApi = it } }, RoomCalendarStore(kdb), queued), kdb,
        )
    }

    fun contacts(context: Context, a: AccountGraph): ContactsRepository = entry(context, a).contacts
    fun calendar(context: Context, a: AccountGraph): CalendarRepository = entry(context, a).calendar

    /** Signed out by the suite: the files stay (their waiting changes are that person's), the handles close. */
    fun close(baseDomain: String) {
        entries.remove(baseDomain)?.let { runCatching { it.contactsDb.close() }; runCatching { it.calendarDb.close() } }
    }

    /** Detached: the account's contacts and calendar copies go from the phone; the suite's data is never touched. */
    fun purge(context: Context, baseDomain: String) {
        close(baseDomain)
        runCatching { context.deleteDatabase(contactsDbName(baseDomain)) }
        runCatching { context.deleteDatabase(calendarDbName(baseDomain)) }
    }
}

/** Sends every attached account's waiting contact and calendar changes; tries again with a backoff while a suite is away. */
class PimSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = HearthApp.graph(applicationContext)
        var retry = false
        for (a in graph.accounts.value) {
            if (!a.sessions.isSignedIn) continue
            if (a.index.value.abilities.isEmpty()) a.restoreIndex()
            val idx = a.index.value
            if (idx.hasContacts) runCatching { Pim.contacts(applicationContext, a).sync() }
                .onSuccess { r -> Log.i("Hearth", "contacts ${a.baseDomain}: sent ${r.sent}, failed ${r.failed}, waiting ${r.waiting}"); if (r.shouldRetry) retry = true }
                .onFailure { e -> Log.w("Hearth", "contacts sync ${a.baseDomain}: ${e.message}"); retry = true }
            if (idx.hasCalendar) runCatching { Pim.calendar(applicationContext, a).sync() }
                .onSuccess { r -> Log.i("Hearth", "calendar ${a.baseDomain}: sent ${r.sent}, failed ${r.failed}, waiting ${r.waiting}"); if (r.shouldRetry) retry = true }
                .onFailure { e -> Log.w("Hearth", "calendar sync ${a.baseDomain}: ${e.message}"); retry = true }
        }
        return if (retry) Result.retry() else Result.success()
    }

    companion object {
        const val WORK = "pim-sync"
        /** Run as soon as there is a network; a run already waiting is enough. */
        fun enqueue(context: Context) {
            val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            val request = OneTimeWorkRequestBuilder<PimSyncWorker>().setConstraints(online).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
            runCatching { WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request) }
        }
    }
}
