package hearth.android.feature.calendar

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import hearth.android.core.api.ApiError
import hearth.android.core.api.userMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId

enum class CalendarMode { MONTH, WEEK, DAY, AGENDA }

/** One occurrence as the phone shows it: the row and its span in the phone's zone. */
data class Shown(val row: EventRow, val span: EventTimes.Span)

data class CalendarState(
    val mode: CalendarMode = CalendarMode.MONTH,
    val day: LocalDate = LocalDate.now(),
    val weekStart: DayOfWeek = DayOfWeek.MONDAY,
    val suiteZone: String? = null,
    val calendars: List<CalendarInfo> = emptyList(),
    val hidden: Set<String> = emptySet(),
    val shown: List<Shown> = emptyList(),
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val fetchedAt: Long? = null,
    val error: String? = null,
    val pending: List<EventOp> = emptyList(),
) {
    /** The days the mode shows. */
    val days: List<LocalDate> get() = daysFor(mode, day, weekStart)

    fun on(d: LocalDate): List<Shown> = shown.filter { it.span.on(d) }.sortedWith(compareBy({ !it.span.allDay }, { it.span.start?.toInstant() }, { it.row.title.lowercase() }))

    companion object {
        const val AGENDA_DAYS = 60L
        fun daysFor(mode: CalendarMode, day: LocalDate, weekStart: DayOfWeek): List<LocalDate> = when (mode) {
            CalendarMode.MONTH -> EventTimes.monthGrid(YearMonth.from(day), weekStart)
            CalendarMode.WEEK -> EventTimes.weekOf(day, weekStart)
            CalendarMode.DAY -> listOf(day)
            CalendarMode.AGENDA -> (0 until AGENDA_DAYS).map { day.plusDays(it) }
        }
    }
}

/** The calendar tab: a mode, a day, the occurrences of the days shown (the phone's copy, then the suite's answer). */
class CalendarViewModel(private val repo: CalendarRepository, private val zone: () -> ZoneId = { ZoneId.systemDefault() }) : ViewModel() {
    private val _state = MutableStateFlow(CalendarState())
    val state: StateFlow<CalendarState> = _state.asStateFlow()
    private var refreshJob: Job? = null

    init {
        viewModelScope.launch {
            repo.cachedSettings()?.let { s -> _state.update { it.copy(weekStart = EventTimes.weekStartOf(s.weekStart), suiteZone = s.timezone) } }
            _state.update { it.copy(calendars = repo.cachedCalendars(), hidden = repo.hidden()) }
            reread()
            refresh()
            runCatching { repo.settings() }.onSuccess { s -> _state.update { it.copy(weekStart = EventTimes.weekStartOf(s.weekStart), suiteZone = s.timezone) } }
        }
        viewModelScope.launch { repo.version.drop(1).collect { reread() } }
    }

    /** The suite's days to ask for the phone's days shown: a day more each side, in case the zones differ. */
    private fun range(s: CalendarState = _state.value): Pair<LocalDate, LocalDate> = s.days.first().minusDays(1) to s.days.last().plusDays(1)

    private suspend fun reread() {
        val (from, to) = range()
        val z = zone()
        val hidden = repo.hidden()
        val rows = repo.cachedRows(from, to).filter { it.calendar !in hidden }
        val days = _state.value.days
        val shown = rows.mapNotNull { r -> EventTimes.span(r, z)?.let { Shown(r, it) } }.filter { sh -> !sh.span.lastDay.isBefore(days.first()) && !sh.span.firstDay.isAfter(days.last()) }
        val cov = repo.covered()
        _state.update { it.copy(shown = shown, hidden = hidden, calendars = repo.cachedCalendars().ifEmpty { it.calendars }, pending = repo.pending(),
            fetchedAt = cov?.takeIf { c -> !c.from.isAfter(from) && !c.to.isBefore(to) }?.at) }
    }

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val (from, to) = range()
            _state.update { it.copy(refreshing = true, loading = it.shown.isEmpty() && it.fetchedAt == null, error = null) }
            val run = runCatching { repo.sync() }.getOrNull()
            runCatching { repo.calendars() }
            runCatching { repo.refresh(from, to) }
                .onSuccess { _state.update { it.copy(error = null) } }
                .onFailure { e -> _state.update { it.copy(error = e.userMessage()) } }
            if (run?.changedSeries == true) runCatching { repo.refresh(from, to) }
            reread()
            _state.update { it.copy(refreshing = false, loading = false) }
        }
    }

    private fun moveTo(day: LocalDate, mode: CalendarMode = _state.value.mode) {
        val before = range()
        _state.update { it.copy(day = day, mode = mode) }
        viewModelScope.launch { reread() }
        val after = range()
        if (after != before) refresh()
    }

    fun setMode(m: CalendarMode) = moveTo(_state.value.day, m)
    fun select(day: LocalDate) {
        val s = _state.value
        if (s.mode == CalendarMode.MONTH && YearMonth.from(day) == YearMonth.from(s.day)) { _state.update { it.copy(day = day) }; return }
        moveTo(day)
    }
    fun today() = moveTo(LocalDate.now(zone()))
    fun step(forward: Boolean) {
        val s = _state.value
        val n = if (forward) 1L else -1L
        moveTo(when (s.mode) {
            CalendarMode.MONTH -> s.day.plusMonths(n).withDayOfMonth(1)
            CalendarMode.WEEK -> s.day.plusWeeks(n)
            CalendarMode.DAY -> s.day.plusDays(n)
            CalendarMode.AGENDA -> s.day.plusDays(n * CalendarState.AGENDA_DAYS)
        })
    }
    fun open(day: LocalDate, mode: CalendarMode) = moveTo(day, mode)

    fun setHidden(slug: String, hidden: Boolean) = viewModelScope.launch { repo.setHidden(slug, hidden) }
    fun retry(op: EventOp, force: Boolean) = viewModelScope.launch { repo.retry(op.id, force); refresh() }
    fun discard(op: EventOp) = viewModelScope.launch { repo.discard(op.id); refresh() }
}

data class EventState(val row: EventRow? = null, val loading: Boolean = true, val error: String? = null, val deleted: Boolean = false, val suiteZone: String? = null)

/** One occurrence: the copy's row at once, the suite's event after. */
class EventViewModel(private val repo: CalendarRepository, private val calendar: String, private val file: String, private val recurrenceId: String?) : ViewModel() {
    private val _state = MutableStateFlow(EventState())
    val state: StateFlow<EventState> = _state.asStateFlow()
    init {
        load()
        viewModelScope.launch { repo.cachedSettings()?.let { s -> _state.update { it.copy(suiteZone = s.timezone) } } }
        viewModelScope.launch { repo.version.drop(1).collect { val (c, f) = repo.current(calendar, file); repo.cachedOccurrence(c, f, recurrenceId)?.let { r -> _state.update { it.copy(row = if (f != file) r else merge(it.row, r)) } } } }
    }

    /** The copy's row (which carries what the phone changed) over the suite's fuller answer. */
    private fun merge(full: EventRow?, row: EventRow): EventRow = full?.copy(title = row.title, location = row.location, description = row.description, start = row.start, end = row.end, allDay = row.allDay) ?: row

    fun load() = viewModelScope.launch {
        repo.cachedOccurrence(calendar, file, recurrenceId)?.let { r -> _state.update { it.copy(row = r) } }
        runCatching { repo.event(calendar, file, recurrenceId) }
            .onSuccess { e -> _state.update { it.copy(row = if (repo.pending().any { o -> o.file == file }) merge(e, it.row ?: e) else e.copy(recurrenceId = e.recurrenceId ?: recurrenceId), loading = false, error = null) } }
            .onFailure { e -> _state.update { it.copy(loading = false, error = if (it.row != null && e is ApiError && e.status == 0) null else e.userMessage()) } }
    }

    fun delete(scope: Scope) { val r = _state.value.row ?: return; viewModelScope.launch { repo.delete(r, scope); _state.update { it.copy(deleted = true) }; runCatching { repo.sync() } } }
}

/** The form's fields; the end date is the last day for a whole-day event (the API's end is the day after). */
data class EventForm(
    val title: String = "",
    val allDay: Boolean = false,
    val startDate: LocalDate = LocalDate.now(),
    val startTime: LocalTime = LocalTime.of(9, 0),
    val endDate: LocalDate = LocalDate.now(),
    val endTime: LocalTime = LocalTime.of(10, 0),
    val location: String = "",
    val description: String = "",
    val repeat: String = "none",
    val calendar: String? = null,
) {
    fun startText(zone: ZoneId): String = if (allDay) EventTimes.apiDate(startDate) else EventTimes.apiTime(startDate, startTime, zone)
    fun endText(zone: ZoneId): String = if (allDay) EventTimes.apiDate(maxOf(endDate, startDate).plusDays(1)) else EventTimes.apiTime(endDate, endTime, zone)
    val endsBeforeStart: Boolean get() = if (allDay) endDate.isBefore(startDate) else endDate.atTime(endTime).isBefore(startDate.atTime(startTime))

    companion object {
        fun of(r: EventRow, zone: ZoneId): EventForm {
            val sp = EventTimes.span(r, zone)
            return if (sp == null) EventForm(title = r.title) else if (sp.allDay) EventForm(r.title, true, sp.startDate, LocalTime.of(9, 0), sp.lastDay, LocalTime.of(10, 0), r.location ?: "", r.description ?: "", r.repeat ?: "none", r.calendar)
            else EventForm(r.title, false, sp.start!!.toLocalDate(), sp.start.toLocalTime().withSecond(0).withNano(0), sp.end!!.toLocalDate(), sp.end.toLocalTime().withSecond(0).withNano(0), r.location ?: "", r.description ?: "", r.repeat ?: "none", r.calendar)
        }

        fun new(day: LocalDate, zone: ZoneId): EventForm {
            val next = EventTimes.nextHour(zone)
            val start = if (day == next.toLocalDate()) next.toLocalTime() else LocalTime.of(9, 0)
            val end = start.plusHours(1)
            return EventForm(startDate = day, startTime = start, endDate = if (end.isBefore(start)) day.plusDays(1) else day, endTime = end)
        }

        /** What changed between the loaded form and the edited one: only those keys go (the rest is kept by the suite). */
        fun diff(before: EventForm, after: EventForm, zone: ZoneId, withRepeat: Boolean, etag: String?): EventWrite {
            val timesChanged = before.allDay != after.allDay || before.startDate != after.startDate || before.endDate != after.endDate || (!after.allDay && (before.startTime != after.startTime || before.endTime != after.endTime))
            return EventWrite(
                title = after.title.takeIf { it != before.title },
                location = after.location.takeIf { it != before.location },
                description = after.description.takeIf { it != before.description },
                start = if (timesChanged) after.startText(zone) else null,
                end = if (timesChanged) after.endText(zone) else null,
                allDay = if (before.allDay != after.allDay) after.allDay else null,
                repeat = if (withRepeat && after.repeat != before.repeat && after.repeat != "custom") after.repeat else null,
                etag = etag,
            )
        }

        fun full(f: EventForm, zone: ZoneId): EventWrite = EventWrite(calendar = f.calendar, title = f.title.trim(), start = f.startText(zone), end = f.endText(zone), allDay = f.allDay,
            location = f.location.trim().ifBlank { null }, description = f.description.trim().ifBlank { null }, repeat = f.repeat.takeIf { it != "none" && it != "custom" })
    }
}

data class EventEditState(val loaded: EventForm? = null, val form: EventForm = EventForm(), val row: EventRow? = null, val calendars: List<CalendarInfo> = emptyList(),
                          val loading: Boolean = false, val saved: Boolean = false, val error: String? = null)

/**
 * The form: a new event ([file] null, on [day]), one occurrence of a series ([scope] ONE), or the series or a single
 * event ([scope] ALL). A series edited from one of its occurrences shows the series' own start, as the page does.
 */
class EventEditViewModel(private val repo: CalendarRepository, private val calendar: String?, private val file: String?, private val recurrenceId: String?, private val scope: Scope,
                         day: LocalDate?, private val zone: () -> ZoneId = { ZoneId.systemDefault() }) : ViewModel() {
    private val _state = MutableStateFlow(EventEditState(loading = file != null, form = EventForm.new(day ?: LocalDate.now(zone()), zone())))
    val state: StateFlow<EventEditState> = _state.asStateFlow()
    val isNew: Boolean get() = file == null
    val showsRepeat: Boolean get() = file == null || scope == Scope.ALL

    init {
        viewModelScope.launch {
            val cals = repo.cachedCalendars().ifEmpty { runCatching { repo.calendars() }.getOrDefault(emptyList()) }
            _state.update { s -> s.copy(calendars = cals, form = if (isNew) s.form.copy(calendar = cals.firstOrNull()?.slug) else s.form) }
            if (file != null && calendar != null) {
                val rid = if (scope == Scope.ONE) recurrenceId else null
                val local = repo.cachedOccurrence(calendar, file, recurrenceId)
                val row = runCatching { repo.event(calendar, file, rid) }.getOrNull()?.let { e -> if (repo.pending().any { it.file == file } && local != null && scope == Scope.ONE) local.copy(etag = e.etag, repeat = e.repeat) else e }
                    ?: local?.takeIf { scope == Scope.ONE || !it.recurring }
                if (row == null) _state.update { it.copy(loading = false, error = "The suite did not answer, and the series' own times are not on this phone.") }
                else { val f = EventForm.of(row, zone()); _state.update { it.copy(row = row, loaded = f, form = f, loading = false) } }
            }
        }
    }

    fun edit(f: (EventForm) -> EventForm) = _state.update { s ->
        val old = s.form; var n = f(old)
        // the end follows a moved start, the length kept
        if (n.startDate != old.startDate || n.startTime != old.startTime) {
            val len = java.time.Duration.between(old.startDate.atTime(old.startTime), old.endDate.atTime(old.endTime))
            val end = n.startDate.atTime(n.startTime).plus(if (len.isNegative) java.time.Duration.ofHours(1) else len)
            n = n.copy(endDate = end.toLocalDate(), endTime = end.toLocalTime())
        }
        s.copy(form = n, error = null)
    }

    fun save() {
        val s = _state.value
        val f = s.form
        if (f.title.isBlank()) { _state.update { it.copy(error = "Give the event a title.") }; return }
        if (f.endsBeforeStart) { _state.update { it.copy(error = "The end is before the start.") }; return }
        viewModelScope.launch {
            val z = zone()
            if (isNew) repo.create(EventForm.full(f, z))
            else {
                val row = s.row ?: return@launch
                val w = EventForm.diff(s.loaded ?: f, f, z, withRepeat = showsRepeat, etag = row.etag)
                if (w.copy(etag = null) == EventWrite()) { _state.update { it.copy(saved = true) }; return@launch }
                repo.update(row.copy(recurrenceId = if (scope == Scope.ONE) (recurrenceId ?: row.recurrenceId) else row.recurrenceId), scope, w)
            }
            _state.update { it.copy(saved = true) }
            runCatching { repo.sync() }
        }
    }
}
