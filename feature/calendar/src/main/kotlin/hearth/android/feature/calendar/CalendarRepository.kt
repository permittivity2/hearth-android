package hearth.android.feature.calendar

import hearth.android.core.api.ApiError
import hearth.android.core.api.HearthJson
import hearth.android.core.api.apiCall
import hearth.android.core.api.userMessage
import kotlinx.coroutines.flow.Flow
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
) {
    private val api: CalendarApi get() = apiOf()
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

    suspend fun create(w: EventWrite): EventRow {
        val cals = store.calendars()
        val cal = w.calendar ?: cals.firstOrNull()?.slug ?: ""
        val file = EventRow.LOCAL_PREFIX + UUID.randomUUID().toString().replace("-", "") + ".ics"
        val op = EventOp(kind = EventOp.CREATE, calendar = cal, file = file, body = EventOp.bodyOf(w.copy(calendar = w.calendar, etag = null)))
        val row = EventOps.localRow(op, cals)
        store.putRow(row)
        store.addOp(op); onQueued()
        return row
    }

    /** Changes [row] (an occurrence as listed or read): [Scope.ONE] that occurrence alone, [Scope.ALL] the series. */
    suspend fun update(row: EventRow, scope: Scope, w: EventWrite) {
        val rid = if (scope == Scope.ONE && row.recurring) EventTimes.occurrenceKey(row) else null
        val op = EventOp(kind = EventOp.UPDATE, calendar = row.calendar, file = row.file, recurrenceId = rid, body = EventOp.bodyOf(if (row.isLocal) w.copy(etag = null) else w))
        EventOps.apply(store.rowsOfFile(row.calendar, row.file), op).let { (keep, drop) -> drop.forEach { store.removeRow(it) }; keep.forEach { store.putRow(it) } }
        store.addOp(op); onQueued()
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
    }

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
                renamed[op.file] = made.calendar to made.file
                store.removeFile(op.calendar, op.file)
                store.ops().filter { it.file == op.file && it.id != op.id }.forEach { store.updateOp(it.copy(calendar = made.calendar, file = made.file)) }
                store.putRow(made)
                return made.recurring
            }
            EventOp.UPDATE -> {
                val saved = apiCall { api.update(op.calendar, op.file, op.recurrenceId, op.write ?: EventWrite()) }
                if (op.recurrenceId != null) {
                    store.rowsOfFile(op.calendar, op.file).filter { EventTimes.occurrenceKey(it) == op.recurrenceId }.forEach { store.removeRow(it.key) }
                    store.putRow(saved.copy(recurrenceId = op.recurrenceId))
                    return false
                }
                if (!saved.recurring) { store.removeFile(op.calendar, op.file); store.putRow(saved) }
                return saved.recurring
            }
            EventOp.DELETE -> try { apiCall { api.delete(op.calendar, op.file, op.recurrenceId) } } catch (e: ApiError) { if (!e.isNotFound) throw e }
        }
        return false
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
            start = w.start ?: "", end = w.end ?: defaultEnd(w.start, w.allDay == true), allDay = w.allDay == true || (w.start?.length == 10), recurring = (w.repeat ?: "none") != "none")
    }

    /** An end left out: an hour after a time, a day after a date. */
    fun defaultEnd(start: String?, allDay: Boolean): String? = when (val s = EventTimes.parse(start)) {
        is EventTimes.When.Day -> s.date.plusDays(1).toString()
        is EventTimes.When.At -> s.time.plusHours(1).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        null -> null
    }

    private fun EventRow.with(w: EventWrite, times: Boolean): EventRow {
        var r = copy(title = w.title ?: title, location = w.location ?: location, description = w.description ?: description)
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
    fun apply(rows: List<EventRow>, op: EventOp): Pair<List<EventRow>, List<String>> {
        val w = op.write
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
            val (keep, drop) = apply(of, op)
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
