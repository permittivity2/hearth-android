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
    /** Invitations from accounts of the suite not answered yet (0 on a suite without them). */
    val invitationsWaiting: Int = 0,
    /** What a save mailed, or what a change of a calendar did. */
    val notice: String? = null,
    /** A calendar change refused, in the suite's words. */
    val calendarError: String? = null,
    val calendarBusy: Boolean = false,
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
        viewModelScope.launch { repo.notice.collect { n -> _state.update { it.copy(notice = n) } } }
    }

    val index get() = repo.index
    fun clearNotice() = repo.clearNotice()

    /** The badge of the invitations button: how many wait for an answer. */
    fun countInvitations() = viewModelScope.launch {
        if (!repo.index.hasInvitations) return@launch
        runCatching { repo.invitations() }.onSuccess { a -> _state.update { it.copy(invitationsWaiting = a.waiting) } }
    }

    private fun calendarChange(block: suspend () -> String?) = viewModelScope.launch {
        _state.update { it.copy(calendarBusy = true, calendarError = null) }
        runCatching { block() }
            .onSuccess { words -> _state.update { it.copy(calendarBusy = false, notice = words ?: it.notice) }; refresh() }
            .onFailure { e -> _state.update { it.copy(calendarBusy = false, calendarError = e.userMessage()) } }
    }
    fun changeCalendar(slug: String, name: String?, color: String?) = calendarChange { repo.changeCalendar(slug, name, color); null }
    fun removeCalendar(slug: String) = calendarChange { val r = repo.removeCalendar(slug); "Deleted the calendar \"${r.name ?: slug}\" and its ${r.events} event${if (r.events == 1) "" else "s"}." + (repo.notice.value?.let { " $it" } ?: "") }
    fun makeCalendar(name: String, color: String?) = calendarChange { repo.makeCalendar(name, color); null }
    fun clearCalendarError() = _state.update { it.copy(calendarError = null) }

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
            countInvitations()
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

data class EventState(val row: EventRow? = null, val loading: Boolean = true, val error: String? = null, val deleted: Boolean = false, val suiteZone: String? = null,
                      val busy: Boolean = false, val message: String? = null)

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
    private fun merge(full: EventRow?, row: EventRow): EventRow = full?.copy(calendar = row.calendar, calendarName = row.calendarName, color = row.color, title = row.title, location = row.location,
        description = row.description, start = row.start, end = row.end, allDay = row.allDay, alarms = row.alarms ?: full.alarms, attendees = row.attendees) ?: row

    val index get() = repo.index
    val me: String? get() = repo.myAddress

    fun load() = viewModelScope.launch {
        repo.cachedOccurrence(calendar, file, recurrenceId)?.let { r -> _state.update { it.copy(row = r) } }
        runCatching { repo.event(calendar, file, recurrenceId) }
            .onSuccess { e -> _state.update { it.copy(row = if (repo.pending().any { o -> o.file == file }) merge(e, it.row ?: e) else e.copy(recurrenceId = e.recurrenceId ?: recurrenceId), loading = false, error = null) } }
            .onFailure { e -> _state.update { it.copy(loading = false, error = if (it.row != null && e is ApiError && e.status == 0) null else e.userMessage()) } }
    }

    fun delete(scope: Scope) { val r = _state.value.row ?: return; viewModelScope.launch { repo.delete(r, scope); _state.update { it.copy(deleted = true) }; repo.syncSoon() } }

    private fun online(block: suspend (EventRow) -> String?) {
        val r = _state.value.row ?: return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, message = null) }
            runCatching { block(r) }
                .onSuccess { m -> _state.update { it.copy(busy = false, message = m) } }
                .onFailure { e -> _state.update { it.copy(busy = false, message = e.userMessage()) } }
        }
    }

    /** "Send the invitation again" (the organizer). */
    fun inviteAgain() = online { r -> repo.inviteAgain(r) }

    /** The account's own answer as a guest: accepted, tentative or declined. */
    fun answer(status: String) = online { r ->
        val saved = repo.answerAsGuest(r, status)
        _state.update { it.copy(row = it.row?.copy(attendees = saved.attendees, etag = saved.etag ?: it.row.etag)) }
        "Your answer: ${Guests.answerWords(status).lowercase()}." + when (saved.organizerTold) {
            "updated" -> " The organizer's calendar shows it."
            "mailed" -> " The organizer was told by mail."
            null -> ""
            else -> " The organizer was not told (${saved.organizerTold}${saved.error?.let { ": $it" } ?: ""})."
        }
    }
    fun clearMessage() = _state.update { it.copy(message = null) }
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
    val alarms: List<Alarm> = emptyList(),
    val guests: List<Attendee> = emptyList(),
) {
    fun startText(zone: ZoneId): String = if (allDay) EventTimes.apiDate(startDate) else EventTimes.apiTime(startDate, startTime, zone)
    fun endText(zone: ZoneId): String = if (allDay) EventTimes.apiDate(maxOf(endDate, startDate).plusDays(1)) else EventTimes.apiTime(endDate, endTime, zone)
    val endsBeforeStart: Boolean get() = if (allDay) endDate.isBefore(startDate) else endDate.atTime(endTime).isBefore(startDate.atTime(startTime))

    companion object {
        fun of(r: EventRow, zone: ZoneId): EventForm {
            val sp = EventTimes.span(r, zone)
            val f = if (sp == null) EventForm(title = r.title) else if (sp.allDay) EventForm(r.title, true, sp.startDate, LocalTime.of(9, 0), sp.lastDay, LocalTime.of(10, 0), r.location ?: "", r.description ?: "", r.repeat ?: "none", r.calendar)
            else EventForm(r.title, false, sp.start!!.toLocalDate(), sp.start.toLocalTime().withSecond(0).withNano(0), sp.end!!.toLocalDate(), sp.end.toLocalTime().withSecond(0).withNano(0), r.location ?: "", r.description ?: "", r.repeat ?: "none", r.calendar)
            return f.copy(calendar = r.calendar, alarms = r.alarms.orEmpty(), guests = r.attendees)
        }

        fun new(day: LocalDate, zone: ZoneId): EventForm {
            val next = EventTimes.nextHour(zone)
            val start = if (day == next.toLocalDate()) next.toLocalTime() else LocalTime.of(9, 0)
            val end = start.plusHours(1)
            return EventForm(startDate = day, startTime = start, endDate = if (end.isBefore(start)) day.plusDays(1) else day, endTime = end)
        }

        /** A new form moved to [time] on its start day (an hour long), or made a whole day; unchanged when neither. */
        fun at(f: EventForm, time: LocalTime?, allDay: Boolean): EventForm = when {
            allDay -> f.copy(allDay = true, endDate = f.startDate)
            time != null -> { val end = time.plusHours(1); f.copy(startTime = time, endTime = end, endDate = if (end.isBefore(time)) f.startDate.plusDays(1) else f.startDate) }
            else -> f
        }

        /** What changed between the loaded form and the edited one: only those keys go (the rest is kept by the suite). */
        fun diff(before: EventForm, after: EventForm, zone: ZoneId, withRepeat: Boolean, etag: String?, withGuests: Boolean = true, withMove: Boolean = true): EventWrite {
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
                alarms = after.alarms.takeIf { it != before.alarms },
                attendees = if (withGuests && after.guests != before.guests) Guests.writes(after.guests) else null,
                toCalendar = if (withMove && after.calendar != null && after.calendar != before.calendar) after.calendar else null,
            )
        }

        fun full(f: EventForm, zone: ZoneId): EventWrite = EventWrite(calendar = f.calendar, title = f.title.trim(), start = f.startText(zone), end = f.endText(zone), allDay = f.allDay,
            location = f.location.trim().ifBlank { null }, description = f.description.trim().ifBlank { null }, repeat = f.repeat.takeIf { it != "none" && it != "custom" },
            alarms = f.alarms.ifEmpty { null }, attendees = f.guests.ifEmpty { null }?.let { Guests.writes(it) })
    }
}

data class EventEditState(val loaded: EventForm? = null, val form: EventForm = EventForm(), val row: EventRow? = null, val calendars: List<CalendarInfo> = emptyList(),
                          val loading: Boolean = false, val saved: Boolean = false, val error: String? = null, val guestError: String? = null)

/**
 * The form: a new event ([file] null, on [day]), one occurrence of a series ([scope] ONE), or the series or a single
 * event ([scope] ALL). A series edited from one of its occurrences shows the series' own start, as the page does.
 */
class EventEditViewModel(private val repo: CalendarRepository, private val calendar: String?, private val file: String?, private val recurrenceId: String?, private val scope: Scope,
                         day: LocalDate?, private val zone: () -> ZoneId = { ZoneId.systemDefault() }, title: String? = null, notes: String? = null,
                         time: java.time.LocalTime? = null, allDay: Boolean = false, location: String? = null,
                         /** The suite's proposal this form completes (0.10.0, "Edit calendar entry"): Save saves it as edited. */
                         private val suggestion: String? = null) : ViewModel() {
    private val _state = MutableStateFlow(EventEditState(loading = file != null, form = EventForm.new(day ?: LocalDate.now(zone()), zone()).let { f ->
        f.copy(title = title?.trim()?.take(250) ?: f.title, description = notes ?: f.description, location = location?.trim() ?: f.location).let { g -> EventForm.at(g, time, allDay) }
    }))
    val state: StateFlow<EventEditState> = _state.asStateFlow()
    val isNew: Boolean get() = file == null
    val showsRepeat: Boolean get() = file == null || scope == Scope.ALL
    private val index get() = repo.index
    /** Reminders on the form: a suite that keeps them (0.120.0). */
    val showsAlarms: Boolean get() = index.hasEventAlarms
    /** Guests: the series or a single event, never one occurrence; on a suite that keeps them. */
    val showsGuests: Boolean get() = index.hasEventGuests && (file == null || scope == Scope.ALL)
    /** Guests changed only by the organizer (the account, or nobody yet). */
    val editsGuests: Boolean get() = showsGuests && (_state.value.row?.isOrganizer ?: true)
    /** Another calendar: a new event anywhere; a saved event moves whole (the series), on a suite that moves them. */
    val movesCalendar: Boolean get() = file == null || (scope == Scope.ALL && index.canChangeCalendars)

    fun addGuest(text: String): Boolean {
        val g = Guests.parse(text) ?: run { _state.update { it.copy(guestError = "'${text.trim()}' is not an email address.") }; return false }
        val f = _state.value.form
        if (f.guests.any { it.email.equals(g.email, true) }) { _state.update { it.copy(guestError = "${g.email} is on the list already.") }; return false }
        if (f.guests.size >= 100) { _state.update { it.copy(guestError = "100 guests at most.") }; return false }
        edit { it.copy(guests = it.guests + Guests.merge(listOf(g), _state.value.loaded?.guests.orEmpty())) }
        _state.update { it.copy(guestError = null) }
        return true
    }
    fun removeGuest(email: String) = edit { it.copy(guests = it.guests.filter { g -> g.email != email }) }
    fun toggleRole(email: String) = edit { it.copy(guests = it.guests.map { g -> if (g.email == email) g.copy(role = if (g.role == Attendee.OPTIONAL) Attendee.REQUIRED else Attendee.OPTIONAL) else g }) }
    fun addAlarm(minutes: Int, action: String = Alarm.DISPLAY) = edit { f -> if (f.alarms.any { it.minutesBefore == minutes && it.action == action }) f else f.copy(alarms = f.alarms + Alarm(minutes, action)) }
    fun removeAlarm(i: Int) = edit { f -> f.copy(alarms = f.alarms.filterIndexed { j, _ -> j != i }) }
    fun setAlarmAction(i: Int, action: String) = edit { f -> f.copy(alarms = f.alarms.mapIndexed { j, a -> if (j == i && a.isPlain) a.copy(action = action) else a }) }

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
            val full = EventForm.full(f, z)
            // an older suite saves a proposal into its first calendar only: another calendar picked gets a plain new event there
            val pickedOther = !repo.savesSuggestionToCalendar && full.calendar != null && full.calendar != s.calendars.firstOrNull()?.slug
            if (isNew && suggestion != null && repo.savesEditedSuggestions && !pickedOther) {
                // the proposal saved as edited; a suite that refuses it (the proposal gone meanwhile) still gets the event
                val r = runCatching { repo.saveSuggestion(suggestion, full) }
                if (r.isFailure) { repo.create(full); _state.update { it.copy(error = "Saved as a new event: the suite's proposal could not be completed (${r.exceptionOrNull()?.userMessage()}).") } }
            }
            else if (isNew) repo.create(full)
            else {
                val row = s.row ?: return@launch
                val w = EventForm.diff(s.loaded ?: f, f, z, withRepeat = showsRepeat, etag = row.etag, withGuests = editsGuests, withMove = movesCalendar)
                if (w.copy(etag = null) == EventWrite()) { _state.update { it.copy(saved = true) }; return@launch }
                repo.update(row.copy(recurrenceId = if (scope == Scope.ONE) (recurrenceId ?: row.recurrenceId) else row.recurrenceId), scope, w)
            }
            _state.update { it.copy(saved = true) }
            repo.syncSoon()
        }
    }
}

data class InvitationsState(val items: List<Invitation> = emptyList(), val all: Boolean = false, val loading: Boolean = true, val error: String? = null,
                            val busy: Long? = null, val message: String? = null, val calendars: List<CalendarInfo> = emptyList())

/** Invitations received from accounts of the suite, each answered Yes, Maybe or No (online). */
class InvitationsViewModel(private val repo: CalendarRepository) : ViewModel() {
    private val _state = MutableStateFlow(InvitationsState())
    val state: StateFlow<InvitationsState> = _state.asStateFlow()
    init {
        viewModelScope.launch { _state.update { it.copy(calendars = repo.cachedCalendars()) } }
        load()
    }

    fun load(all: Boolean = _state.value.all) = viewModelScope.launch {
        _state.update { it.copy(loading = true, all = all, error = null) }
        runCatching { repo.invitations(all) }
            .onSuccess { a -> _state.update { it.copy(items = a.items, loading = false) } }
            .onFailure { e -> _state.update { it.copy(loading = false, error = e.userMessage()) } }
    }

    fun answer(inv: Invitation, answer: String, calendar: String?) = viewModelScope.launch {
        _state.update { it.copy(busy = inv.id, message = null) }
        runCatching { repo.answerInvitation(inv.id, answer, calendar) }
            .onSuccess { got ->
                _state.update { s -> s.copy(busy = null, items = s.items.map { if (it.id == got.id) got else it }, calendars = repo.cachedCalendars(),
                    message = "Your answer to \"${got.title}\": ${Guests.answerWords(answer).lowercase()}." + if (answer == Attendee.DECLINED) "" else " It is in your calendar.") }
            }
            .onFailure { e -> _state.update { it.copy(busy = null, message = e.userMessage()) } }
    }
    fun clearMessage() = _state.update { it.copy(message = null) }
}
