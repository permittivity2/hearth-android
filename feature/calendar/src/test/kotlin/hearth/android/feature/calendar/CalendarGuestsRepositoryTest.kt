package hearth.android.feature.calendar

import hearth.android.core.api.Abilities
import hearth.android.core.api.Ability
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.ApiError
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.Suite
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class CalendarGuestsRepositoryTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }
    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private val all = AbilityIndex(abilities = Abilities.ALL.map { Ability(it.id) })
    private var planned = 0
    private fun repo(store: CalendarStore = InMemoryCalendarStore(), index: AbilityIndex = all): CalendarRepository {
        val api = CalendarApi.of(HearthClient(Suite("example.test", server.url("/"), server.url("/"), server.url("/")), FixedToken("t"), userAgent = "test"))
        return CalendarRepository({ api }, store, abilities = { index }, me = { "app-m1@mailmasker.dev" }, onCopyChanged = { planned++ })
    }
    private fun ev(file: String, cal: String = "work", extra: String = "") =
        """{"calendar":"$cal","calendar_name":"Work","color":"#2E8B57","file":"$file","title":"Lunch","start":"2027-01-20T12:00:00-06:00","end":"2027-01-20T13:00:00-06:00","all_day":false,"recurring":false,"recurrence_id":null,"changed":false,"etag":"\"e\""$extra}"""

    @Test fun `guests and reminders ride on a new event, the answer's mail is the notice`() = runTest {
        val r = repo()
        val local = r.create(EventWrite(calendar = "work", title = "Lunch", start = "2027-01-20T12:00:00-06:00", alarms = listOf(Alarm(15), Alarm(1440, Alarm.EMAIL)),
            attendees = listOf(AttendeeWrite("ann@example.org", "Ann"), AttendeeWrite("bob@gmail.com", role = Attendee.OPTIONAL))))
        assertEquals(2, local.attendees.size); assertEquals(Attendee.NEEDS_ACTION, local.attendees[0].rsvpStatus)
        assertEquals(listOf(15, 1440), local.alarms!!.map { it.minutesBefore })
        assertTrue(planned >= 1)
        server.enqueue(json(201, ev("srv.ics", extra = ""","attendees":[{"email":"ann@example.org","name":"Ann","role":"required","rsvp_status":"needs-action"}],"alarms":[{"minutes_before":15,"action":"display"}],"organizer":{"email":"app-m1@mailmasker.dev","name":null},"is_organizer":true,"invitations":{"sent":["ann@example.org","bob@gmail.com"],"updated":[],"cancelled":[],"error":null}""")))
        assertEquals(1, r.sync().sent)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body, body.contains(""""attendees":[{"email":"ann@example.org","name":"Ann","role":"required"},{"email":"bob@gmail.com","role":"optional"}]"""))
        assertTrue(body, body.contains(""""alarms":[{"minutes_before":15,"action":"display"},{"minutes_before":1440,"action":"email"}]"""))
        assertFalse(body, body.contains("rsvp_status"))
        assertEquals("Invitation sent to ann@example.org and bob@gmail.com.", r.notice.value)
        val stored = r.cachedRows(LocalDate.of(2027, 1, 20), LocalDate.of(2027, 1, 20)).single()
        assertNull(stored.invitations)
        assertEquals("app-m1@mailmasker.dev", stored.organizer?.email)
    }

    @Test fun `an alarm the suite set at a time of its own goes back as it came`() = runTest {
        val store = InMemoryCalendarStore()
        val r = repo(store)
        server.enqueue(json(200, """{"items":[${ev("a.ics", extra = ""","alarms":[{"minutes_before":null,"action":"display","trigger":"-PT10M","related":"end"}]""")}]}"""))
        val row = r.refresh(LocalDate.of(2027, 1, 19), LocalDate.of(2027, 1, 21)).single()
        assertEquals("-PT10M", row.alarms!!.single().trigger)
        r.update(row, Scope.ALL, EventWrite(alarms = row.alarms!! + Alarm(5), etag = row.etag))
        server.takeRequest()
        server.enqueue(json(200, ev("a.ics")))
        r.sync()
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body, body.contains(""""alarms":[{"action":"display","trigger":"-PT10M","related":"end"},{"minutes_before":5,"action":"display"}]"""))
    }

    @Test fun `an event moves whole to another calendar, at once on the phone`() = runTest {
        val store = InMemoryCalendarStore()
        store.putCalendars(listOf(CalendarInfo("work", "Work", "#2E8B57"), CalendarInfo("home", "Home", "#C0392B")))
        val r = repo(store)
        server.enqueue(json(200, """{"items":[${ev("a.ics")}]}"""))
        val row = r.refresh(LocalDate.of(2027, 1, 19), LocalDate.of(2027, 1, 21)).single()
        server.takeRequest()
        r.update(row, Scope.ALL, EventWrite(toCalendar = "home", etag = row.etag))
        val moved = r.cachedRows(LocalDate.of(2027, 1, 20), LocalDate.of(2027, 1, 20)).single()
        assertEquals("home", moved.calendar); assertEquals("#C0392B", moved.color)
        assertEquals("home" to "a.ics", r.current("work", "a.ics"))
        server.enqueue(json(200, ev("a.ics", cal = "home")))
        assertEquals(1, r.sync().sent)
        val p = server.takeRequest()
        assertEquals("/api/v1/calendar/events/work/a.ics", p.path)
        assertTrue(p.body.readUtf8().contains(""""to_calendar":"home""""))
        assertEquals(listOf("home"), r.cachedRows(LocalDate.of(2027, 1, 20), LocalDate.of(2027, 1, 20)).map { it.calendar })
    }

    @Test fun `one occurrence never moves and never changes the guests, and is named by the suite's key`() = runTest {
        val r = repo()
        server.enqueue(json(200, """{"items":[{"calendar":"work","file":"s.ics","title":"Standup","start":"2027-01-04T10:00:00-06:00","end":"2027-01-04T10:15:00-06:00","recurring":true,"recurrence_id":null,"occurrence_key":"20270104T160000Z","etag":"\"e\""}]}"""))
        val row = r.refresh(LocalDate.of(2027, 1, 3), LocalDate.of(2027, 1, 5)).single()
        server.takeRequest()
        assertEquals("20270104T160000Z", EventTimes.occurrenceKey(row))
        r.update(row, Scope.ONE, EventWrite(title = "Moved", toCalendar = "home", attendees = listOf(AttendeeWrite("a@b.org")), alarms = listOf(Alarm(5))))
        server.enqueue(json(200, """{"calendar":"work","file":"s.ics","title":"Moved","start":"2027-01-04T10:00:00-06:00","end":"2027-01-04T10:15:00-06:00","recurring":true,"recurrence_id":"20270104T160000Z","etag":"\"f\""}"""))
        r.sync()
        val p = server.takeRequest()
        assertEquals("/api/v1/calendar/events/work/s.ics?recurrence_id=20270104T160000Z", p.path)
        val body = p.body.readUtf8()
        assertFalse(body, body.contains("to_calendar")); assertFalse(body, body.contains("attendees")); assertTrue(body, body.contains("alarms"))
    }

    @Test fun `a guest answers at the address it was invited at`() = runTest {
        val store = InMemoryCalendarStore()
        val r = repo(store)
        val row = EventRow(calendar = "work", file = "inv.ics", title = "Party", start = "2027-01-20T18:00:00-06:00", end = "2027-01-20T20:00:00-06:00", isOrganizer = false,
            organizer = Person("host@mailmasker.dev"), attendees = listOf(Attendee("other@x.org"), Attendee("party-1@app-m1.mailmasker.dev")))
        store.putRow(row)
        server.enqueue(json(200, ev("inv.ics", extra = ""","attendees":[{"email":"party-1@app-m1.mailmasker.dev","rsvp_status":"accepted"}],"organizer_told":"updated"""")))
        val saved = r.answerAsGuest(row, Attendee.ACCEPTED)
        val req = server.takeRequest()
        assertEquals("/api/v1/calendar/events/work/inv.ics/attendee-status", req.path)
        assertEquals("""{"email":"party-1@app-m1.mailmasker.dev","status":"accepted"}""", req.body.readUtf8())
        assertEquals("updated", saved.organizerTold)
        assertEquals(Attendee.ACCEPTED, store.rowsOfFile("work", "inv.ics").single().attendees.single().rsvpStatus)
        try { r.answerAsGuest(row.copy(attendees = listOf(Attendee("other@x.org"))), Attendee.ACCEPTED); fail() } catch (e: ApiError) { assertEquals(400, e.status) }
    }

    @Test fun `the invitation again, the invitations received and an answer that makes the first calendar`() = runTest {
        val r = repo()
        server.enqueue(json(200, """{"ok":true,"invitations":{"sent":["a@x.org"],"updated":[],"cancelled":[]}}"""))
        assertEquals("Invitation sent to a@x.org.", r.inviteAgain(EventRow(calendar = "work", file = "a.ics")))
        assertEquals("/api/v1/calendar/events/work/a.ics/invite", server.takeRequest().path)
        server.enqueue(json(200, """{"items":[{"invitation_id":7,"state":"new","title":"Party","organizer":{"email":"host@mailmasker.dev"},"start":"2027-01-20T18:00:00-06:00","all_day":false}],"total":1,"waiting":1}"""))
        val inv = r.invitations()
        assertEquals(1, inv.waiting); assertEquals(7L, inv.items.single().id)
        assertEquals("/api/v1/calendar/invitations", server.takeRequest().path)
        server.enqueue(json(404, """{"error":"No calendar yet: make one first."}"""))
        server.enqueue(json(201, """{"slug":"calendar","name":"Calendar"}"""))
        server.enqueue(json(200, """{"invitation_id":7,"state":"accepted","title":"Party","calendar":"calendar","file":"x.ics","organizer_told":true}"""))
        val got = r.answerInvitation(7, Attendee.ACCEPTED)
        assertEquals("accepted", got.state); assertEquals("calendar", got.calendar)
        assertEquals("""{"answer":"accepted"}""", server.takeRequest().body.readUtf8())
        assertEquals("/api/v1/calendar/calendars", server.takeRequest().path)
        assertEquals("""{"answer":"accepted","calendar":"calendar"}""", server.takeRequest().body.readUtf8())
    }

    @Test fun `calendars renamed, recoloured, deleted for good, the last one refused in the suite's words`() = runTest {
        val store = InMemoryCalendarStore()
        store.putCalendars(listOf(CalendarInfo("work", "Work", "#2E8B57"), CalendarInfo("home", "Home", "#C0392B")))
        store.putRow(EventRow(calendar = "home", file = "h.ics", title = "x", start = "2027-01-20", end = "2027-01-21", color = "#C0392B"))
        val r = repo(store)
        server.enqueue(json(200, """{"slug":"home","name":"Family","color":"#8E44AD"}"""))
        r.changeCalendar("home", "Family", "#8E44AD")
        val p = server.takeRequest()
        assertEquals("PATCH", p.method); assertEquals("/api/v1/calendar/calendars/home", p.path); assertEquals("""{"name":"Family","color":"#8E44AD"}""", p.body.readUtf8())
        assertEquals("Family", store.calendars().first { it.slug == "home" }.name)
        assertEquals("#8E44AD", store.rowsOfFile("home", "h.ics").single().color)
        server.enqueue(json(200, """{"ok":true,"deleted":"home","name":"Family","events":1,"cancelled":["a@x.org"]}"""))
        val gone = r.removeCalendar("home")
        val d = server.takeRequest()
        assertEquals("DELETE", d.method); assertEquals("/api/v1/calendar/calendars/home?confirm=true", d.path)
        assertEquals(1, gone.events)
        assertTrue(store.rowsOfFile("home", "h.ics").isEmpty())
        assertEquals(listOf("work"), store.calendars().map { it.slug })
        assertEquals("Cancellation sent to a@x.org.", r.notice.value)
        server.enqueue(json(409, """{"error":"This is your only calendar; make another one before deleting it."}"""))
        try { r.removeCalendar("work"); fail() } catch (e: ApiError) { assertEquals(409, e.status); assertTrue(e.message!!.contains("only calendar")) }
        assertEquals(listOf("work"), store.calendars().map { it.slug })
    }

    @Test fun `the form sends only what changed, guests and reminders and the calendar included`() {
        val z = ZoneId.of("America/Chicago")
        val row = EventRow(calendar = "work", file = "a.ics", title = "Lunch", start = "2027-01-20T12:00:00-06:00", end = "2027-01-20T13:00:00-06:00",
            alarms = listOf(Alarm(15)), attendees = listOf(Attendee("ann@example.org", rsvpStatus = Attendee.ACCEPTED)))
        val before = EventForm.of(row, z)
        assertEquals("work", before.calendar); assertEquals(1, before.guests.size)
        assertEquals(EventWrite(etag = "e"), EventForm.diff(before, before, z, true, "e"))
        val after = before.copy(alarms = before.alarms + Alarm(60), guests = before.guests + Attendee("bob@x.org"), calendar = "home")
        val w = EventForm.diff(before, after, z, true, "e")
        assertEquals(listOf(15, 60), w.alarms!!.map { it.minutesBefore })
        assertEquals(listOf("ann@example.org", "bob@x.org"), w.attendees!!.map { it.email })
        assertEquals("home", w.toCalendar)
        val guestOnly = EventForm.diff(before, after, z, true, "e", withGuests = false, withMove = false)
        assertNull(guestOnly.attendees); assertNull(guestOnly.toCalendar)
        val full = EventForm.full(EventForm.new(LocalDate.of(2027, 1, 20), z).copy(title = "New", alarms = listOf(Alarm(10))), z)
        assertEquals(listOf(10), full.alarms!!.map { it.minutesBefore }); assertNull(full.attendees)
        assertEquals(LocalTime.of(9, 0), EventForm.new(LocalDate.of(2030, 1, 1), z).startTime)
    }

    @Test fun `on an older suite the index gates every new part`() {
        val old = AbilityIndex(abilities = listOf(Abilities.Ids.CALENDARS, Abilities.Ids.CALENDAR_EVENTS, Abilities.Ids.CALENDAR_ADD).map { Ability(it) })
        assertTrue(old.hasCalendar)
        assertFalse(old.hasEventGuests); assertFalse(old.hasEventAlarms); assertFalse(old.hasInvitations); assertFalse(old.canChangeCalendars); assertFalse(old.canRemoveCalendars)
        assertTrue(all.hasEventGuests && all.hasEventAlarms && all.hasInvitations && all.canChangeCalendars && all.canRemoveCalendars)
        assertEquals("20270104T100000", EventTimes.occurrenceKey(EventRow(start = "2027-01-04T10:00:00-06:00", recurring = true)))
    }

    @Test fun `a send cut off by a closed screen stays waiting, never refused`() = runTest {
        val r = repo()
        r.create(EventWrite(calendar = "work", title = "Slow", start = "2027-01-20T12:00:00-06:00"))
        server.enqueue(json(201, ev("slow.ics")).setHeadersDelay(3, java.util.concurrent.TimeUnit.SECONDS))
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { r.sync() }
        server.takeRequest()
        job.cancel(); job.join()
        val op = r.pending().single()
        assertFalse(op.failed); assertNull(op.error)
    }
}
