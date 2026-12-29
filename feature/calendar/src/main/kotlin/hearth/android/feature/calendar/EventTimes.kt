package hearth.android.feature.calendar

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * The calendar's times. The API speaks ISO 8601 with the suite's offset (`2026-01-20T16:00:00-06:00`) and dates for a
 * whole day (the end exclusive, as iCalendar has it); the phone shows every timed event in the phone's own zone, a
 * whole-day event on its dates wherever the phone is.
 */
object EventTimes {
    /** A date (whole day) or an instant with its offset; null when the text is neither. */
    sealed interface When {
        data class Day(val date: LocalDate) : When
        data class At(val time: OffsetDateTime) : When
    }

    fun parse(s: String?): When? {
        if (s.isNullOrBlank()) return null
        val t = s.trim()
        if (t.length == 10) return runCatching { When.Day(LocalDate.parse(t)) }.getOrNull()
        runCatching { return When.At(OffsetDateTime.parse(t)) }
        runCatching { return When.At(OffsetDateTime.parse(t.replace(' ', 'T'))) }
        return null
    }

    /** When the occurrence starts and ends on the phone: whole days as dates (end exclusive), the rest as zoned times. */
    data class Span(val allDay: Boolean, val startDate: LocalDate, val endDateExclusive: LocalDate, val start: ZonedDateTime?, val end: ZonedDateTime?) {
        /** The phone's days it shows on (a timed event ending at midnight does not show on the next day). */
        val firstDay: LocalDate get() = startDate
        val lastDay: LocalDate get() = if (allDay) endDateExclusive.minusDays(1).let { if (it < startDate) startDate else it }
            else end!!.let { e -> if (e.toLocalTime() == LocalTime.MIDNIGHT && e.toLocalDate() > startDate) e.toLocalDate().minusDays(1) else e.toLocalDate() }
        fun on(day: LocalDate): Boolean = day >= firstDay && day <= lastDay
    }

    fun span(row: EventRow, zone: ZoneId): Span? {
        val s = parse(row.start) ?: return null
        val e = parse(row.end)
        return when (s) {
            is When.Day -> {
                val end = (e as? When.Day)?.date?.takeIf { it > s.date } ?: s.date.plusDays(1)
                Span(true, s.date, end, null, null)
            }
            is When.At -> {
                val start = s.time.atZoneSameInstant(zone)
                val end = ((e as? When.At)?.time?.atZoneSameInstant(zone))?.takeIf { !it.isBefore(start) } ?: start.plusHours(1)
                Span(false, start.toLocalDate(), end.toLocalDate().plusDays(1), start, end)
            }
        }
    }

    /**
     * The suite's days the row touches, read off the text itself (its date part is the suite's date): what the API's
     * `from`/`to` count, so the phone's copy of a range is replaced exactly where the suite answered.
     */
    fun suiteDays(row: EventRow): Pair<LocalDate, LocalDate>? {
        val s = parse(row.start) ?: return null
        val e = parse(row.end)
        return when (s) {
            is When.Day -> s.date to ((e as? When.Day)?.date?.minusDays(1)?.takeIf { it >= s.date } ?: s.date)
            is When.At -> {
                val sd = s.time.toLocalDate()
                val et = (e as? When.At)?.time ?: return sd to sd
                val ed = if (et.toLocalTime() == LocalTime.MIDNIGHT && et.toLocalDate() > sd) et.toLocalDate().minusDays(1) else et.toLocalDate()
                sd to (if (ed < sd) sd else ed)
            }
        }
    }

    /**
     * The key of the series' first occurrence, which `calendar-events` leaves without one: its start as the series
     * writes it, `20260120T100000` (the suite's wall clock) or `20260120` for whole days.
     */
    fun firstKey(row: EventRow): String? = when (val s = parse(row.start)) {
        is When.Day -> s.date.format(DateTimeFormatter.BASIC_ISO_DATE)
        is When.At -> s.time.toLocalDateTime().format(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
        null -> null
    }

    /**
     * The key that names this occurrence for "this event only": the suite's own `occurrence_key` (hearthd 0.120.0 gives
     * every occurrence one, the first too), else its `recurrence_id`, else -- an older suite -- the first's made from its start.
     */
    fun occurrenceKey(row: EventRow): String? = row.recurrenceId ?: row.occurrenceKey?.takeIf { row.recurring } ?: if (row.recurring) firstKey(row) else null

    /** A date-time on the phone as the API takes it, with the phone's offset (the suite honours it). */
    fun apiTime(date: LocalDate, time: LocalTime, zone: ZoneId): String = ZonedDateTime.of(date, time, zone).toOffsetDateTime().withNano(0).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
    fun apiDate(date: LocalDate): String = date.toString()

    /** The week holding [day], starting on [weekStart]. */
    fun weekOf(day: LocalDate, weekStart: DayOfWeek): List<LocalDate> { val first = day.with(TemporalAdjusters.previousOrSame(weekStart)); return (0L until 7L).map { first.plusDays(it) } }

    /** The month's grid: whole weeks from the one holding the 1st to the one holding the last day (5 or 6 rows). */
    fun monthGrid(month: java.time.YearMonth, weekStart: DayOfWeek): List<LocalDate> {
        val first = month.atDay(1).with(TemporalAdjusters.previousOrSame(weekStart))
        val last = month.atEndOfMonth().with(TemporalAdjusters.nextOrSame(weekStart.plus(6)))
        return generateSequence(first) { it.plusDays(1) }.takeWhile { it <= last }.toList()
    }

    fun weekStartOf(setting: String?): DayOfWeek = if (setting.equals("sunday", true)) DayOfWeek.SUNDAY else if (setting.equals("saturday", true)) DayOfWeek.SATURDAY else DayOfWeek.MONDAY

    private val timeFmt: DateTimeFormatter get() = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(Locale.getDefault())
    private val dayFmt: DateTimeFormatter get() = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.getDefault())

    fun time(t: ZonedDateTime): String = t.format(timeFmt)

    /** "All day", "09:00 - 10:00", "Tue 20 Jan 09:00 - Wed 21 Jan 10:00", for the row's day [on] or in full. */
    fun describe(span: Span, on: LocalDate? = null): String {
        if (span.allDay) {
            val days = Duration.between(span.startDate.atStartOfDay(), span.endDateExclusive.atStartOfDay()).toDays()
            return if (days <= 1) (if (on != null) "All day" else "${span.startDate.format(dayFmt)}, all day") else "${span.startDate.format(dayFmt)} - ${span.lastDay.format(dayFmt)}, all day"
        }
        val s = span.start!!; val e = span.end!!
        return if (s.toLocalDate() == e.toLocalDate() || span.lastDay == span.firstDay) {
            (if (on == null) "${s.toLocalDate().format(dayFmt)}, " else "") + "${time(s)} - ${time(e)}"
        } else {
            when {
                on != null && on == s.toLocalDate() -> "from ${time(s)}"
                on != null && on == span.lastDay -> "until ${time(e)}"
                on != null -> "All day"
                else -> "${s.toLocalDate().format(dayFmt)} ${time(s)} - ${e.toLocalDate().format(dayFmt)} ${time(e)}"
            }
        }
    }

    /** The suite's zone when it is not the phone's, for a line under the time ("09:00 in America/Chicago"). */
    fun inSuiteZone(row: EventRow, suiteZone: String?, phone: ZoneId): String? {
        if (suiteZone.isNullOrBlank()) return null
        val z = runCatching { ZoneId.of(suiteZone) }.getOrNull() ?: return null
        val s = parse(row.start) as? When.At ?: return null
        if (z.rules.getOffset(s.time.toInstant()) == phone.rules.getOffset(s.time.toInstant())) return null
        return "${time(s.time.atZoneSameInstant(z))} in $suiteZone"
    }

    /** The minutes of [day] the occurrence covers on the phone, for the day and week grids: [start, end) within 0..1440. */
    fun minutesOn(span: Span, day: LocalDate): Pair<Int, Int>? {
        if (span.allDay || !span.on(day)) return null
        val zone = span.start!!.zone
        val dayStart = day.atStartOfDay(zone)
        val dayEnd = day.plusDays(1).atStartOfDay(zone)
        val s = if (span.start.isBefore(dayStart)) dayStart else span.start
        val e = if (span.end!!.isAfter(dayEnd)) dayEnd else span.end
        val sm = Duration.between(dayStart, s).toMinutes().toInt().coerceIn(0, 1440)
        val em = Duration.between(dayStart, e).toMinutes().toInt().coerceIn(sm, 1440)
        return sm to maxOf(em, minOf(sm + 15, 1440))
    }

    /** Placed boxes of one day: [col] of [cols] side by side where events overlap. */
    data class Placed<T>(val item: T, val startMin: Int, val endMin: Int, val col: Int, val cols: Int)

    fun <T> layoutDay(items: List<Triple<T, Int, Int>>): List<Placed<T>> {
        val sorted = items.sortedWith(compareBy({ it.second }, { -it.third }))
        val out = mutableListOf<Placed<T>>()
        var cluster = mutableListOf<Triple<T, Int, Int>>()
        var clusterEnd = -1
        fun flush() {
            if (cluster.isEmpty()) return
            val colEnds = mutableListOf<Int>()
            val cols = cluster.map { (it2, s, e) ->
                val c = colEnds.indexOfFirst { it <= s }.let { if (it < 0) { colEnds += e; colEnds.size - 1 } else { colEnds[it] = e; it } }
                Triple(it2, s, e) to c
            }
            cols.forEach { (t, c) -> out += Placed(t.first, t.second, t.third, c, colEnds.size) }
            cluster = mutableListOf()
        }
        for (it in sorted) {
            if (cluster.isNotEmpty() && it.second >= clusterEnd) flush()
            cluster += it
            clusterEnd = maxOf(clusterEnd.takeIf { cluster.size > 1 } ?: it.third, it.third)
        }
        flush()
        return out
    }

    fun now(): Instant = Instant.now()
    fun nextHour(zone: ZoneId): LocalDateTime = LocalDateTime.now(zone).withMinute(0).withSecond(0).withNano(0).plusHours(1)
}
