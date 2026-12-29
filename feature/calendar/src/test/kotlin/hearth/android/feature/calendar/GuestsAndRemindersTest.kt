package hearth.android.feature.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class GuestsAndRemindersTest {
    private val zone = ZoneId.of("America/Chicago")

    @Test fun `a guest is any address, with or without a name`() {
        assertEquals(AttendeeWrite("ann@example.org"), Guests.parse(" Ann@Example.org, "))
        assertEquals(AttendeeWrite("ann@example.org", "Ann Lee"), Guests.parse("Ann Lee <ann@example.org>"))
        assertEquals(AttendeeWrite("bob@gmail.com", "Bob"), Guests.parse("\"Bob\" <bob@gmail.com>"))
        assertNull(Guests.parse("not an address"))
        assertNull(Guests.parse("ann@localhost"))
        assertNull(Guests.parse(""))
    }

    @Test fun `a list written keeps each guest's answer by address`() {
        val had = listOf(Attendee("ann@example.org", "Ann", rsvpStatus = Attendee.ACCEPTED))
        val now = Guests.merge(listOf(AttendeeWrite("ANN@example.org", role = Attendee.OPTIONAL), AttendeeWrite("new@x.org")), had)
        assertEquals(listOf(Attendee.ACCEPTED, Attendee.NEEDS_ACTION), now.map { it.rsvpStatus })
        assertEquals("Ann", now[0].name); assertEquals(Attendee.OPTIONAL, now[0].role)
        assertEquals(listOf(AttendeeWrite("ann@example.org", "Ann", Attendee.OPTIONAL), AttendeeWrite("new@x.org")), Guests.writes(listOf(now[0].copy(email = "ann@example.org"), now[1])))
    }

    @Test fun `the account's place on a guest list is its address or one at its own alias domain`() {
        val org = Person("boss@mailmasker.dev")
        val row = EventRow(organizer = org, isOrganizer = false, attendees = listOf(Attendee("someone@x.org"), Attendee("shop-1@app-m1.mailmasker.dev")))
        assertEquals("shop-1@app-m1.mailmasker.dev", Guests.myAttendee(row, "app-m1@mailmasker.dev")?.email)
        assertTrue(Guests.isGuest(row, "app-m1@mailmasker.dev"))
        assertFalse(Guests.isGuest(row, "other@mailmasker.dev"))
        assertFalse(Guests.isGuest(row.copy(isOrganizer = true), "app-m1@mailmasker.dev"))
        assertEquals("app-m1@mailmasker.dev", Guests.myAttendee(row.copy(attendees = listOf(Attendee("App-M1@mailmasker.dev"))), "app-m1@mailmasker.dev")?.email?.lowercase())
        assertNull(Guests.myAttendee(row, null))
    }

    @Test fun `what a save mailed and the reminders in words`() {
        assertEquals("Invitation sent to a@x.org and b@x.org. Cancellation sent to 3 guests.", Guests.words(Invitations(sent = listOf("a@x.org", "b@x.org"), cancelled = listOf("c", "d", "e"))))
        assertEquals("Not all was mailed: relay refused", Guests.words(Invitations(error = "relay refused")))
        assertNull(Guests.words(Invitations()))
        assertEquals("15 minutes before", Guests.alarmWords(Alarm(15)))
        assertEquals("At the start", Guests.alarmWords(Alarm(0)))
        assertEquals("1 day before (email)", Guests.alarmWords(Alarm(1440, Alarm.EMAIL)))
        assertEquals("2 hours before", Guests.alarmWords(Alarm(120)))
        assertEquals("1 week before", Guests.alarmWords(Alarm(10080)))
        assertEquals("30 minutes after", Guests.alarmWords(Alarm(-30)))
        assertTrue(Guests.alarmWords(Alarm(null, trigger = "-PT10M", related = "end")).contains("kept"))
    }

    @Test fun `RFC 5545 durations`() {
        assertEquals(Duration.ofMinutes(-15), Reminders.duration("-PT15M"))
        assertEquals(Duration.ofDays(1), Reminders.duration("P1D"))
        assertEquals(Duration.ofDays(-7), Reminders.duration("-P1W"))
        assertEquals(Duration.ofDays(-1).minusHours(2).minusMinutes(30), Reminders.duration("-P1DT2H30M"))
        assertNull(Reminders.duration("P"))
        assertNull(Reminders.duration("15 minutes"))
    }

    @Test fun `the phone's reminders are the display alarms between now and a week ahead`() {
        val now = Instant.parse("2027-01-10T12:00:00Z")   // 06:00 in Chicago
        fun at(h: Int, d: Int = 10) = EventTimes.apiTime(LocalDate.of(2027, 1, d), LocalTime.of(h, 0), zone)
        val rows = listOf(
            EventRow(calendar = "c", file = "a.ics", title = "Dentist", start = at(10), end = at(11), location = "Main St", alarms = listOf(Alarm(15), Alarm(60, Alarm.EMAIL), Alarm(600))),
            EventRow(calendar = "c", file = "b.ics", title = "Trip", start = "2027-01-12", end = "2027-01-13", allDay = true, alarms = listOf(Alarm(1440))),
            EventRow(calendar = "c", file = "c.ics", title = "End", start = at(14), end = at(15), alarms = listOf(Alarm(null, trigger = "-PT5M", related = "end"), Alarm(null, trigger = "20270110T190000Z"))),
            EventRow(calendar = "c", file = "d.ics", title = "Far", start = at(10, 30), end = at(11, 30), alarms = listOf(Alarm(15))),
            EventRow(calendar = "c", file = "e.ics", title = "Old suite", start = at(9), end = at(10), alarms = null),
            EventRow(calendar = "c", file = "f.ics", title = "Series", start = at(16), end = at(17), recurring = true, occurrenceKey = "20270110T160000", alarms = listOf(Alarm(10))),
        )
        val plan = Reminders.plan(rows, now, zone)
        assertEquals(listOf("Dentist", "End", "End", "Series", "Trip"), plan.map { it.title })
        assertEquals(Instant.parse("2027-01-10T15:45:00Z").toEpochMilli(), plan[0].at)       // 09:45 Chicago
        assertEquals(Instant.parse("2027-01-10T19:00:00Z").toEpochMilli(), plan[1].at)       // a fixed time
        assertEquals(Instant.parse("2027-01-10T20:55:00Z").toEpochMilli(), plan[2].at)       // 5 minutes before the end, 14:55
        assertEquals(Instant.parse("2027-01-11T06:00:00Z").toEpochMilli(), plan.last().at)   // the day before the whole day, at midnight in Chicago
        assertTrue(plan[0].text.contains("Main St"))
        assertEquals("20270110T160000", plan.first { it.title == "Series" }.rid)
        assertNull(plan[0].rid)
        assertEquals(plan.size, plan.map { it.key }.toSet().size)
    }
}
