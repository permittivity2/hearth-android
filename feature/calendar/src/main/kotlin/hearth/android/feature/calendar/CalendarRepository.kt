package hearth.android.feature.calendar

import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.ApiError
import hearth.android.core.api.HearthJson
import hearth.android.core.api.apiCall
import hearth.android.core.api.userMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID

/** What a drain did; [changedSeries]: a series was made or changed, so the screen asks the suite for its days again. */
data class CalendarSyncRun(val sent: Int = 0, val failed: Int = 0, val waiting: Int = 0, val changedSeries: Boolean = false) {
    val shouldRetry: Boolean get() = waiting > 0
}

/** Which events a change of a repeating event touches: the one occurrence, or the whole series. */
enum class Scope { ONE, ALL }

/**
 * The calendar through the API's `calendar-*` family, the phone's copy first: a range opens from the copy and is
 * replaced by the suite's answer; a new event, a change or a delete is made on the copy at once, written down as an
 * [EventOp] and sent by [sync] (now, or by the background job once there is a network).
 */
class CalendarRepository(
    private val apiOf: () -> CalendarApi,
    val store: CalendarStore,
    private val onQueued: () -> Unit = {},
    /** The suite's ability index: what this suite's calendar can do (guests, reminders, invitations, calendars changed). */
    private val abilities: () -> AbilityIndex = { AbilityIndex.EMPTY },
    /** The account's own address (`name@domain`): its answer as a guest is given at it or at a masked address of its own. */
    private val me: () -> String? = { null },
    /** The copy changed (a refresh, a sync, a change made here): the phone's reminders are planned again from it. */
    private val onCopyChanged: suspend (CalendarRepository) -> Unit = {},
) {
    private val api: CalendarApi get() = apiOf()
    val index: AbilityIndex get() = abilities()
    val myAddress: String? get() = me()

    private val _notice = MutableStateFlow<String?>(null)
    /** A short line for the calendar's screens: what a save mailed (invitations sent, updated, cancelled), set by [sync]. */
    val notice: StateFlow<String?> = _notice.asStateFlow()
    fun clearNotice() { _notice.value = null }
    private fun tell(n: Invitations?) { n?.let { Guests.words(it) }?.let { _notice.value = it } }
    private suspend fun changed() { runCatching { onCopyChanged(this) } }

    /** The repository's own scope: a send started from a screen outlives the screen (closing a form never cancels its save). */
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    /** Sends the waiting changes now, beside the screen; the background job tries again when this cannot. */
    fun syncSoon() { scope.launch { runCatching { sync() } } }
    /** A new event by the calendar and file the suite gave it once sent: screens still holding the local name follow it. */
    private val renamed = java.util.concurrent.ConcurrentHashMap<String, Pair<String, String>>()
    fun current(calendar: String, file: String): Pair<String, String> = renamed[file] ?: (calendar to file)
    val version: Flow<Long> get() = store.version

    suspend fun cachedCalendars(): List<CalendarInfo> = store.calendars()
    suspend fun calendars(): List<CalendarInfo> = apiCall { api.calendars() }.items.also { store.putCalendars(it) }
    suspend fun hidden(): Set<String> = store.hidden()
    suspend fun setHidden(slug: String, hidden: Boolean) = store.setHidden(slug, hidden)

    /** The suite's zone and week start, kept for a start without a network. */
    suspend fun cachedSettings(): CalendarSettings? = store.text(SETTINGS)?.let { runCatching { HearthJson.decodeFromString(CalendarSettings.serializer(), it) }.getOrNull() }
    suspend fun settings(): CalendarSettings = apiCall { api.settings() }.also { store.putText(SETTINGS, HearthJson.encodeToString(CalendarSettings.serializer(), it)) }

    suspend fun cachedRows(from: LocalDate, to: LocalDate): List<EventRow> = store.rows(from, to)
    suspend fun covered(): Covered? = store.covered()

    /** The suite's occurrences of the days [from]..[to] (asked 400 days at a time), the waiting changes laid over them. */
    suspend fun refresh(from: LocalDate, to: LocalDate): List<EventRow> {
        var a = from
        while (!a.isAfter(to)) {
            val b = minOf(to, a.plusDays(MAX_DAYS - 1))
            val answer = apiCall { api.events(from = a.toString(), to = b.toString()) }
            store.replaceRange(a, b, EventOps.applyPending(answer.items, store.ops(), store.calendars()))
            a = b.plusDays(1)
        }
        changed()
        return store.rows(from, to)
    }

    /** One event or one occurrence, from the suite (a new event still waiting is the phone's own row). */
    suspend fun event(calendar: String, file: String, recurrenceId: String?): EventRow {
        if (file.startsWith(EventRow.LOCAL_PREFIX)) return store.rowsOfFile(calendar, file).firstOrNull() ?: throw ApiError(404, "not found")
        return apiCall { api.event(calendar, file, recurrenceId) }
    }

    suspend fun cachedOccurrence(calendar: String, file: String, recurrenceId: String?): EventRow? =
        store.rowsOfFile(calendar, file).let { rows -> rows.firstOrNull { it.recurrenceId == recurrenceId } ?: rows.firstOrNull { recurrenceId != null && it.recurrenceId == null && EventTimes.firstKey(it) == recurrenceId } ?: rows.firstOrNull { recurrenceId == null } }

    // ---- changes ----

    /**
     * "Edit calendar entry" (0.10.0): the suite's proposal [token] saved with the form's fields (save-suggestion), so the
     * event is recorded against the mail it came from and leaves the pending list. Online only; the copy follows by sync.
     */
    suspend fun saveSuggestion(token: String, w: EventWrite) {
        apiCall { api.saveSuggestion(token, SuggestionSave.of(w, withCalendar = savesSuggestionToCalendar)) }
        syncSoon()
    }

    /** Whether the suite saves an edited proposal (save-suggestion takes the fields since hearthd 0.122.0). */
    val savesEditedSuggestions: Boolean get() = index[hearth.android.core.api.Abilities.Ids.SAVE_SUGGESTION]?.takes("start") == true

    /** Whether save-suggestion takes the calendar the person picked (hearthd 0.124.0); before, it saved into the first. */
    val savesSuggestionToCalendar: Boolean get() = index[hearth.android.core.api.Abilities.Ids.SAVE_SUGGESTION]?.takes("calendar") == true

    suspend fun create(w: EventWrite): EventRow {
        val cals = store.calendars()
        val cal = w.calendar ?: cals.firstOrNull()?.slug ?: ""
        val file = EventRow.LOCAL_PREFIX + UUID.randomUUID().toString().replace("-", "") + ".ics"
        val op = EventOp(kind = EventOp.CREATE, calendar = cal, file = file, body = EventOp.bodyOf(w.copy(calendar = w.calendar, etag = null)))
        val row = EventOps.localRow(op, cals)
        store.putRow(row)
        store.addOp(op); onQueued()
        changed()
        return row
    }

    /** Changes [row] (an occurrence as listed or read): [Scope.ONE] that occurrence alone, [Scope.ALL] the series. */
    suspend fun update(row: EventRow, scope: Scope, w0: EventWrite) {
        val rid = if (scope == Scope.ONE && row.recurring) EventTimes.occurrenceKey(row) else null
        // one occurrence never moves alone, and its guests are the series'
        val w = if (rid != null) w0.copy(toCalendar = null, attendees = null) else w0.copy(toCalendar = w0.toCalendar?.takeIf { it != row.calendar })
        val to = w.toCalendar
        val op = EventOp(kind = EventOp.UPDATE, calendar = row.calendar, file = row.file, recurrenceId = rid, body = EventOp.bodyOf(if (row.isLocal) w.copy(etag = null) else w))
        // the copy shows the change (and the move) at once
        EventOps.apply(store.rowsOfFile(row.calendar, row.file), op, store.calendars()).let { (keep, drop) -> drop.forEach { store.removeRow(it) }; keep.forEach { store.putRow(it) } }
        if (to != null) renamed[row.file] = to to row.file
        if (row.isLocal && to != null) {
            // a new event not sent yet is simply made in the other calendar: its waiting changes follow it
            store.ops().filter { it.file == row.file }.forEach { o ->
                store.updateOp(if (o.kind == EventOp.CREATE) o.copy(calendar = to, body = EventOp.bodyOf((o.write ?: EventWrite()).copy(calendar = to))) else o.copy(calendar = to))
            }
            store.addOp(op.copy(calendar = to, body = EventOp.bodyOf(w.copy(etag = null, toCalendar = null))))
        } else store.addOp(op)
        onQueued()
        changed()
    }

    suspend fun delete(row: EventRow, scope: Scope) {
        if (row.isLocal) {
            store.removeFile(row.calendar, row.file)
            store.ops().filter { it.file == row.file }.forEach { store.removeOp(it.id) }
            return
        }
        val rid = if (scope == Scope.ONE && row.recurring) EventTimes.occurrenceKey(row) else null
        val op = EventOp(kind = EventOp.DELETE, calendar = row.calendar, file = row.file, recurrenceId = rid)
        EventOps.apply(store.rowsOfFile(row.calendar, row.file), op).let { (keep, drop) -> drop.forEach { store.removeRow(it) }; keep.forEach { store.putRow(it) } }
        store.addOp(op); onQueued()
        changed()
    }

    suspend fun pending(): List<EventOp> = store.ops()

    suspend fun retry(id: Long, force: Boolean = false) {
        val op = store.ops().firstOrNull { it.id == id } ?: return
        val body = if (force) op.write?.copy(etag = null)?.let { EventOp.bodyOf(it) } ?: op.body else op.body
        store.updateOp(op.copy(state = EventOp.QUEUED, error = null, conflict = false, body = body))
        onQueued()
    }

    suspend fun discard(id: Long) {
        val op = store.ops().firstOrNull { it.id == id } ?: return
        store.removeOp(id)
        if (op.kind == EventOp.CREATE) { store.removeFile(op.calendar, op.file); store.ops().filter { it.file == op.file }.forEach { store.removeOp(it.id) } }
    }

    suspend fun sync(): CalendarSyncRun = store.syncLock.withLock {
        var run = CalendarSyncRun()
        val blocked = mutableSetOf<String>()
        for (op0 in store.ops()) {
            val op = store.ops().firstOrNull { it.id == op0.id } ?: continue
            if (op.failed) { blocked += op.file; continue }
            if (op.file in blocked) continue
            try {
                val series = send(op)
                store.removeOp(op.id)
                run = run.copy(sent = run.sent + 1, changedSeries = run.changedSeries || series)
            } catch (e: Throwable) {
                // a screen closed (its scope cancelled) is no refusal: the change stays waiting
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (isTransient(e)) {
                    store.updateOp(op.copy(attempts = op.attempts + 1, error = e.userMessage()))
                    return@withLock run.copy(waiting = store.ops().count { !it.failed })
                }
                val conflict = e is ApiError && e.isConflict
                store.updateOp(op.copy(state = EventOp.FAILED, attempts = op.attempts + 1, error = if (conflict) "Changed elsewhere meanwhile: ${e.userMessage()}" else e.userMessage(), conflict = conflict))
                blocked += op.file
                run = run.copy(failed = run.failed + 1)
            }
        }
        run
    }.also { if (it.sent > 0 || it.failed > 0) changed() }

    /** Sends one change; true when the copy should ask the suite again (a series was made or changed). */
    private suspend fun send(op: EventOp): Boolean {
        when (op.kind) {
            EventOp.CREATE -> {
                val w = op.write ?: EventWrite()
                val made = try { apiCall { api.add(w) } } catch (e: ApiError) {
                    // an account without a calendar yet: make the first one, as the page offers, and add again
                    if (e.isNotFound && (e.message ?: "").contains("calendar", true) && store.calendars().isEmpty()) {
                        val c = apiCall { api.makeCalendar(NewCalendar(FIRST_CALENDAR)) }
                        store.putCalendars(listOf(c))
                        apiCall { api.add(w.copy(calendar = c.slug)) }
                    } else throw e
                }
                tell(made.invitations)
                renamed[op.file] = made.calendar to made.file
                store.removeFile(op.calendar, op.file)
                store.ops().filter { it.file == op.file && it.id != op.id }.forEach { store.updateOp(it.copy(calendar = made.calendar, file = made.file)) }
                store.putRow(made.stored())
                return made.recurring
            }
            EventOp.UPDATE -> {
                val saved = apiCall { api.update(op.calendar, op.file, op.recurrenceId, op.write ?: EventWrite()) }
                tell(saved.invitations)
                if (op.recurrenceId != null) {
                    store.rowsOfFile(op.calendar, op.file).filter { EventTimes.occurrenceKey(it) == op.recurrenceId }.forEach { store.removeRow(it.key) }
                    store.putRow(saved.stored().copy(recurrenceId = op.recurrenceId))
                    return false
                }
                if (saved.calendar.isNotEmpty() && (saved.calendar != op.calendar || (saved.file.isNotEmpty() && saved.file != op.file))) {
                    // moved to another calendar: the old rows go, the waiting changes after this one follow it
                    renamed[op.file] = saved.calendar to saved.file
                    store.removeFile(op.calendar, op.file)
                    store.ops().filter { it.file == op.file && it.id != op.id }.forEach { store.updateOp(it.copy(calendar = saved.calendar, file = saved.file)) }
                    if (saved.recurring) store.removeFile(saved.calendar, op.file) else store.putRow(saved.stored())
                    return saved.recurring
                }
                if (!saved.recurring) { store.removeFile(op.calendar, op.file); store.putRow(saved.stored()) }
                return saved.recurring
            }
            EventOp.DELETE -> try { tell(apiCall { api.delete(op.calendar, op.file, op.recurrenceId) }.invitations) } catch (e: ApiError) { if (!e.isNotFound) throw e }
        }
        return false
    }

    // ---- online only: guests, invitations, calendars ----

    /** The invitation again, to every guest (or to [to]); the answer's words are the notice. */
    suspend fun inviteAgain(row: EventRow, to: List<String>? = null): String {
        val a = apiCall { api.inviteAgain(row.calendar, row.file, InviteAgain(to)) }
        val words = a.invitations?.let { Guests.words(it) } ?: "Sent again."
        _notice.value = words
        return words
    }

    /**
     * The account's own answer as a guest of [row] (its organizer someone else), at the address it was invited at:
     * the event with the answer on it, and how the organizer was told.
     */
    suspend fun answerAsGuest(row: EventRow, status: String): EventRow {
        val mine = Guests.myAttendee(row, myAddress) ?: throw ApiError(400, "You are not on this event's guest list.")
        val saved = apiCall { api.attendeeStatus(row.calendar, row.file, AttendeeStatus(mine.email, status)) }
        store.rowsOfFile(row.calendar, row.file).forEach { r -> store.putRow(r.copy(attendees = saved.attendees, etag = if (r.recurrenceId == null) saved.etag else r.etag)) }
        changed()
        return saved
    }

    /** Invitations received from accounts of the suite: the new ones, or every one with [all]. */
    suspend fun invitations(all: Boolean = false): InvitationsAnswer = apiCall { api.invitations(if (all) true else null) }

    /**
     * Yes, maybe or no to an invitation; yes or maybe put the event in [calendar] (else the one it is in, else the first).
     * A suite before 0.120.1 answers 404 "No calendar yet" to an account without one: "Calendar" is made and the answer sent again.
     */
    suspend fun answerInvitation(id: Long, answer: String, calendar: String? = null): Invitation {
        val body = InvitationAnswer(answer, calendar)
        return try { apiCall { api.answerInvitation(id, body) } } catch (e: ApiError) {
            if (e.isNotFound && (e.message ?: "").contains("calendar", true) && calendar == null) {
                val c = apiCall { api.makeCalendar(NewCalendar(FIRST_CALENDAR)) }
                store.putCalendars(store.calendars() + c)
                apiCall { api.answerInvitation(id, body.copy(calendar = c.slug)) }
            } else throw e
        }
    }

    suspend fun makeCalendar(name: String, color: String?): CalendarInfo =
        apiCall { api.makeCalendar(NewCalendar(name.trim(), color)) }.also { runCatching { calendars() }.onFailure { _ -> store.putCalendars(store.calendars() + it) } }

    /** A new name or colour; the rows of the copy take it at once. */
    suspend fun changeCalendar(slug: String, name: String?, color: String?): CalendarInfo {
        val c = apiCall { api.changeCalendar(slug, CalendarChange(name?.trim(), color)) }
        store.putCalendars(store.calendars().map { if (it.slug == slug) it.copy(name = c.name.ifBlank { it.name }, color = c.color ?: it.color) else it })
        store.renameCalendarRows(slug, c.name.ifBlank { null }, c.color)
        return c
    }

    /** The calendar and every event in it, for good (the suite keeps no trash); a 409 (the only one) comes back as the suite's sentence. */
    suspend fun removeCalendar(slug: String): CalendarRemoved {
        val r = apiCall { api.removeCalendar(slug, true) }
        store.putCalendars(store.calendars().filter { it.slug != slug })
        store.setHidden(slug, false)
        store.removeCalendarRows(slug)
        if (r.cancelled.isNotEmpty() || r.error != null) tell(Invitations(cancelled = r.cancelled, error = r.error))
        changed()
        return r
    }

    companion object {
        const val MAX_DAYS = 400L
        const val SETTINGS = "settings"
        const val FIRST_CALENDAR = "Calendar"
        fun isTransient(e: Throwable): Boolean = when (e) {
            is ApiError -> e.status == 0 || e.status == 429 || e.status >= 500
            is java.io.IOException -> true
            else -> false
        }
    }
}

/** The pure part: a waiting change laid over the rows of its event. */
object EventOps {
    /** The row a new event shows as until the suite took it. */
    fun localRow(op: EventOp, calendars: List<CalendarInfo>): EventRow {
        val w = op.write ?: EventWrite()
        val cal = calendars.firstOrNull { it.slug == op.calendar }
        return EventRow(calendar = op.calendar, calendarName = cal?.name, color = cal?.color, file = op.file, title = w.title ?: "", location = w.location, description = w.description,
            start = w.start ?: "", end = w.end ?: defaultEnd(w.start, w.allDay == true), allDay = w.allDay == true || (w.start?.length == 10), recurring = (w.repeat ?: "none") != "none",
            alarms = w.alarms, attendees = Guests.merge(w.attendees, emptyList()))
    }

    /** An end left out: an hour after a time, a day after a date. */
    fun defaultEnd(start: String?, allDay: Boolean): String? = when (val s = EventTimes.parse(start)) {
        is EventTimes.When.Day -> s.date.plusDays(1).toString()
        is EventTimes.When.At -> s.time.plusHours(1).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        null -> null
    }

    private fun EventRow.with(w: EventWrite, times: Boolean): EventRow {
        var r = copy(title = w.title ?: title, location = w.location ?: location, description = w.description ?: description,
            alarms = w.alarms ?: alarms, attendees = w.attendees?.let { Guests.merge(it, attendees) } ?: attendees)
        if (times && (w.start != null || w.end != null || w.allDay != null)) {
            val start = w.start ?: r.start
            val end = w.end ?: if (w.start != null) shifted(r.start, r.end, w.start) else r.end
            r = r.copy(start = start, end = end, allDay = w.allDay ?: (start.length == 10))
        }
        return r
    }

    /** The end moved with a new start, the length kept (as the suite does with a start given alone). */
    private fun shifted(oldStart: String, oldEnd: String?, newStart: String): String? {
        val a = EventTimes.parse(oldStart); val b = EventTimes.parse(oldEnd); val n = EventTimes.parse(newStart)
        if (a is EventTimes.When.At && b is EventTimes.When.At && n is EventTimes.When.At) return n.time.plus(java.time.Duration.between(a.time, b.time)).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        if (a is EventTimes.When.Day && b is EventTimes.When.Day && n is EventTimes.When.Day) return n.date.plusDays(b.date.toEpochDay() - a.date.toEpochDay()).toString()
        return defaultEnd(newStart, n is EventTimes.When.Day)
    }

    /** The rows of one event after [op]: (rows to keep or write, keys to remove). */
    fun apply(rows: List<EventRow>, op: EventOp, calendars: List<CalendarInfo> = emptyList()): Pair<List<EventRow>, List<String>> {
        val w = op.write
        val to = w?.toCalendar?.takeIf { it != op.calendar && op.kind == EventOp.UPDATE && op.recurrenceId == null }
        if (w != null && to != null) {
            // the whole event to another calendar: every row under its new key, the old keys gone
            val cal = calendars.firstOrNull { it.slug == to }
            return rows.map { r -> r.with(w, times = !r.recurring).copy(calendar = to, calendarName = cal?.name ?: to, color = cal?.color ?: r.color) } to rows.map { it.key }
        }
        return when (op.kind) {
            EventOp.UPDATE -> if (w == null) rows to emptyList() else if (op.recurrenceId != null) {
                // the occurrence keeps its key even when it moves (the series' first one gets it written out)
                val hit = rows.filter { EventTimes.occurrenceKey(it) == op.recurrenceId }
                rows.map { r -> if (r in hit) r.with(w, times = true).copy(changed = true, recurrenceId = op.recurrenceId) else r } to hit.filter { it.recurrenceId != op.recurrenceId }.map { it.key }
            } else rows.map { r -> r.with(w, times = !r.recurring) } to emptyList()
            EventOp.DELETE -> if (op.recurrenceId != null) emptyList<EventRow>() to rows.filter { EventTimes.occurrenceKey(it) == op.recurrenceId }.map { it.key }
                else emptyList<EventRow>() to rows.map { it.key }
            else -> rows to emptyList()
        }
    }

    /** The suite's rows with every waiting change laid over them, the waiting new events added. */
    fun applyPending(rows: List<EventRow>, ops: List<EventOp>, calendars: List<CalendarInfo>): List<EventRow> {
        val out = LinkedHashMap<String, EventRow>().apply { rows.forEach { put(it.key, it) } }
        for (op in ops) {
            if (op.kind == EventOp.CREATE) { localRow(op, calendars).let { out[it.key] = it }; continue }
            val of = out.values.filter { it.calendar == op.calendar && it.file == op.file }
            val (keep, drop) = apply(of, op, calendars)
            drop.forEach { out.remove(it) }
            keep.forEach { out[it.key] = it }
        }
        return out.values.toList()
    }

    /** "2026-12-29T10:00:00-06:00" -> the instant's offset date-time; for sorting rows. */
    fun sortKey(r: EventRow): String = when (val s = EventTimes.parse(r.start)) {
        is EventTimes.When.Day -> s.date.toString() + "T00:00"
        is EventTimes.When.At -> s.time.toInstant().toString()
        null -> r.start
    }
}

/** A row as the copy keeps it: what only a save's answer carries left out. */
fun EventRow.stored(): EventRow = copy(invitations = null, organizerTold = null, error = null)
