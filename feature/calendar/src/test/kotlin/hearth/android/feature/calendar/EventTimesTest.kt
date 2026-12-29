package hearth.android.feature.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId

class EventTimesTest {
    private val chicago = ZoneId.of("America/Chicago")
    private val berlin = ZoneId.of("Europe/Berlin")
    private fun row(start: String, end: String?, rid: String? = null, recurring: Boolean = false) = EventRow(calendar = "c", file = "f.ics", title = "t", start = start, end = end, allDay = start.length == 10, recurrenceId = rid, recurring = recurring)

    @Test fun `a timed event shows in the phone's zone, a whole day on its dates anywhere`() {
        val r = row("2026-12-29T23:30:00-06:00", "2026-12-30T00:30:00-06:00")
        val inBerlin = EventTimes.span(r, berlin)!!
        assertEquals(LocalDate.of(2026, 12, 30), inBerlin.firstDay)
        assertEquals(LocalTime.of(6, 30), inBerlin.start!!.toLocalTime())
        val inChicago = EventTimes.span(r, chicago)!!
        assertTrue(inChicago.on(LocalDate.of(2026, 12, 29)) && inChicago.on(LocalDate.of(2026, 12, 30)))
        val day = EventTimes.span(row("2026-12-31", "2027-01-01"), berlin)!!
        assertTrue(day.allDay); assertTrue(day.on(LocalDate.of(2026, 12, 31))); assertFalse(day.on(LocalDate.of(2027, 1, 1)))
        val three = EventTimes.span(row("2026-12-31", "2027-01-03"), berlin)!!
        assertEquals(LocalDate.of(2027, 1, 2), three.lastDay)
    }

    @Test fun `an event ending at midnight does not show on the next day, the suite's days come off the text`() {
        val r = row("2026-12-29T22:00:00-06:00", "2026-12-30T00:00:00-06:00")
        assertFalse(EventTimes.span(r, chicago)!!.on(LocalDate.of(2026, 12, 30)))
        assertEquals(LocalDate.of(2026, 12, 29) to LocalDate.of(2026, 12, 29), EventTimes.suiteDays(r))
        assertEquals(LocalDate.of(2026, 12, 31) to LocalDate.of(2027, 1, 2), EventTimes.suiteDays(row("2026-12-31", "2027-01-03")))
        assertNull(EventTimes.parse("not a time"))
    }

    @Test fun `the series' first occurrence gets its key from its start, the others carry theirs`() {
        assertEquals("20261229T100000", EventTimes.occurrenceKey(row("2026-12-29T10:00:00-06:00", null, recurring = true)))
        assertEquals("20261231", EventTimes.occurrenceKey(row("2026-12-31", "2027-01-01", recurring = true)))
        assertEquals("20270105T100000", EventTimes.occurrenceKey(row("2027-01-05T14:00:00-06:00", null, rid = "20270105T100000", recurring = true)))
        assertNull(EventTimes.occurrenceKey(row("2026-12-29T10:00:00-06:00", null)))
    }

    @Test fun `month grids are whole weeks from the week start, a week starts where the suite says`() {
        val grid = EventTimes.monthGrid(YearMonth.of(2026, 12), DayOfWeek.MONDAY)
        assertEquals(LocalDate.of(2026, 11, 30), grid.first()); assertEquals(LocalDate.of(2027, 1, 3), grid.last()); assertEquals(35, grid.size)
        val sunday = EventTimes.monthGrid(YearMonth.of(2026, 8), DayOfWeek.SUNDAY)
        assertEquals(DayOfWeek.SUNDAY, sunday.first().dayOfWeek); assertEquals(42, sunday.size)
        assertEquals(LocalDate.of(2026, 12, 27), EventTimes.weekOf(LocalDate.of(2026, 12, 29), DayOfWeek.SUNDAY).first())
        assertEquals(DayOfWeek.SUNDAY, EventTimes.weekStartOf("sunday")); assertEquals(DayOfWeek.MONDAY, EventTimes.weekStartOf(null))
    }

    @Test fun `overlapping events sit side by side, the rest full width`() {
        val placed = EventTimes.layoutDay(listOf(Triple("a", 540, 600), Triple("b", 570, 630), Triple("c", 600, 660), Triple("d", 700, 760)))
        val by = placed.associateBy { it.item }
        assertEquals(2, by["a"]!!.cols); assertEquals(0, by["a"]!!.col)
        assertEquals(1, by["b"]!!.col)
        assertEquals(0, by["c"]!!.col)
        assertEquals(1, by["d"]!!.cols)
    }

    @Test fun `the minutes of a day an event covers, cut at midnight`() {
        val sp = EventTimes.span(row("2026-12-29T23:00:00-06:00", "2026-12-30T01:30:00-06:00"), chicago)!!
        assertEquals(1380 to 1440, EventTimes.minutesOn(sp, LocalDate.of(2026, 12, 29)))
        assertEquals(0 to 90, EventTimes.minutesOn(sp, LocalDate.of(2026, 12, 30)))
        val short = EventTimes.span(row("2026-12-29T09:00:00-06:00", "2026-12-29T09:05:00-06:00"), chicago)!!
        assertEquals(540 to 555, EventTimes.minutesOn(short, LocalDate.of(2026, 12, 29)))
    }

    @Test fun `times go out with the phone's offset and whole days with the end the day after`() {
        assertEquals("2027-01-05T14:00:00+01:00", EventTimes.apiTime(LocalDate.of(2027, 1, 5), LocalTime.of(14, 0), berlin))
        val f = EventForm(title = "x", allDay = true, startDate = LocalDate.of(2027, 1, 5), endDate = LocalDate.of(2027, 1, 6))
        assertEquals("2027-01-05", f.startText(berlin)); assertEquals("2027-01-07", f.endText(berlin))
        val there = EventTimes.inSuiteZone(row("2026-12-29T09:00:00-06:00", null), "America/Chicago", berlin)!!
        assertTrue(there, there.contains("9") && there.endsWith(" in America/Chicago"))
        assertNull(EventTimes.inSuiteZone(row("2026-12-29T09:00:00-06:00", null), "America/Chicago", chicago))
    }

    @Test fun `the form sends only what changed`() {
        val loaded = EventForm.of(row("2026-12-29T10:00:00-06:00", "2026-12-29T11:00:00-06:00").copy(title = "Old", repeat = "weekly"), chicago)
        assertEquals(LocalTime.of(10, 0), loaded.startTime)
        val w = EventForm.diff(loaded, loaded.copy(title = "New"), chicago, withRepeat = true, etag = "\"e\"")
        assertEquals(EventWrite(title = "New", etag = "\"e\""), w)
        val moved = EventForm.diff(loaded, loaded.copy(startTime = LocalTime.of(14, 0), endTime = LocalTime.of(15, 0)), chicago, withRepeat = false, etag = null)
        assertEquals("2026-12-29T14:00:00-06:00", moved.start); assertEquals("2026-12-29T15:00:00-06:00", moved.end); assertNull(moved.title)
        assertNull(EventForm.diff(loaded, loaded.copy(repeat = "daily"), chicago, withRepeat = false, etag = null).repeat)
        assertTrue(loaded.copy(endDate = LocalDate.of(2026, 12, 28)).endsBeforeStart)
    }
}
