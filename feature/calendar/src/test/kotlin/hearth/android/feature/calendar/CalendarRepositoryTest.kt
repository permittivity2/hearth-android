package hearth.android.feature.calendar

import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.Suite
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate

class CalendarRepositoryTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }
    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun repo(store: CalendarStore = InMemoryCalendarStore()): CalendarRepository {
        val api = CalendarApi.of(HearthClient(Suite("example.test", server.url("/"), server.url("/"), server.url("/")), FixedToken("t"), userAgent = "test"))
        return CalendarRepository({ api }, store)
    }
    private fun ev(file: String, start: String, end: String, rid: String? = null, recurring: Boolean = false, title: String = "Standup") =
        """{"calendar":"work","calendar_name":"Work","color":"#2E8B57","file":"$file","title":"$title","start":"$start","end":"$end","all_day":${start.length == 10},"recurring":$recurring,"recurrence_id":${rid?.let { "\"$it\"" } ?: "null"},"changed":false,"etag":"\"e\""}"""

    @Test fun `a range over 400 days is asked in pieces and replaces only its own days`() = runTest {
        val store = InMemoryCalendarStore()
        val r = repo(store)
        store.putRow(EventRow(calendar = "work", file = "old.ics", title = "gone", start = "2026-03-01T10:00:00-06:00", end = "2026-03-01T11:00:00-06:00"))
        store.putRow(EventRow(calendar = "work", file = "keep.ics", title = "outside", start = "2028-06-01T10:00:00-06:00", end = "2028-06-01T11:00:00-06:00"))
        server.enqueue(json(200, """{"items":[${ev("a.ics", "2026-02-01T09:00:00-06:00", "2026-02-01T10:00:00-06:00")}]}"""))
        server.enqueue(json(200, """{"items":[]}"""))
        val rows = r.refresh(LocalDate.of(2026, 1, 1), LocalDate.of(2027, 3, 1))
        assertEquals("/api/v1/calendar/events?from=2026-01-01&to=2027-02-04", server.takeRequest().path)
        assertEquals("/api/v1/calendar/events?from=2027-02-05&to=2027-03-01", server.takeRequest().path)
        assertEquals(listOf("Standup"), rows.map { it.title })
        assertEquals(1, store.rows(LocalDate.of(2028, 1, 1), LocalDate.of(2028, 12, 31)).size)
        assertEquals(LocalDate.of(2026, 1, 1), store.covered()!!.from)
    }

    @Test fun `a new event shows at once, an account without a calendar gets its first one on the way`() = runTest {
        val r = repo()
        val local = r.create(EventWrite(title = "Dentist", start = "2027-01-20T16:00:00-06:00"))
        assertTrue(local.isLocal); assertEquals("2027-01-20T17:00:00-06:00", local.end)
        assertEquals(1, r.cachedRows(LocalDate.of(2027, 1, 20), LocalDate.of(2027, 1, 20)).size)
        server.enqueue(json(404, """{"error":"No calendar yet: make one first (POST /app/api/calendars)."}"""))
        server.enqueue(json(201, """{"slug":"calendar","name":"Calendar"}"""))
        server.enqueue(json(201, ev("srv.ics", "2027-01-20T16:00:00-06:00", "2027-01-20T17:00:00-06:00", title = "Dentist")))
        val run = r.sync()
        assertEquals(1, run.sent)
        server.takeRequest()
        val mk = server.takeRequest(); assertEquals("/api/v1/calendar/calendars", mk.path); assertTrue(mk.body.readUtf8().contains("Calendar"))
        assertTrue(server.takeRequest().body.readUtf8().contains("\"calendar\":\"calendar\""))
        val rows = r.cachedRows(LocalDate.of(2027, 1, 20), LocalDate.of(2027, 1, 20))
        assertEquals(listOf("srv.ics"), rows.map { it.file })
        assertTrue(r.pending().isEmpty())
    }

    @Test fun `this occurrence only names it by its key, the first one too, all events name the series`() = runTest {
        val store = InMemoryCalendarStore()
        val r = repo(store)
        server.enqueue(json(200, """{"items":[${ev("s.ics", "2026-12-29T10:00:00-06:00", "2026-12-29T11:00:00-06:00", recurring = true)},${ev("s.ics", "2027-01-05T10:00:00-06:00", "2027-01-05T11:00:00-06:00", rid = "20270105T100000", recurring = true)}]}"""))
        val rows = r.refresh(LocalDate.of(2026, 12, 28), LocalDate.of(2027, 1, 10))
        r.update(rows.first { it.recurrenceId == null }, Scope.ONE, EventWrite(title = "Moved", start = "2026-12-29T14:00:00-06:00"))
        r.delete(rows.first { it.recurrenceId != null }, Scope.ONE)
        val shown = r.cachedRows(LocalDate.of(2026, 12, 28), LocalDate.of(2027, 1, 10))
        assertEquals(listOf("Moved"), shown.map { it.title })
        assertEquals("2026-12-29T15:00:00-06:00", shown.single().end)
        server.takeRequest()
        server.enqueue(json(200, ev("s.ics", "2026-12-29T14:00:00-06:00", "2026-12-29T15:00:00-06:00", rid = "20261229T100000", recurring = true, title = "Moved")))
        server.enqueue(json(200, """{"ok":true,"deleted":"occurrence"}"""))
        assertEquals(2, r.sync().sent)
        val p = server.takeRequest(); assertEquals("PATCH", p.method); assertEquals("/api/v1/calendar/events/work/s.ics?recurrence_id=20261229T100000", p.path)
        val d = server.takeRequest(); assertEquals("DELETE", d.method); assertEquals("/api/v1/calendar/events/work/s.ics?recurrence_id=20270105T100000", d.path)
        r.update(shown.single(), Scope.ALL, EventWrite(title = "Renamed"))
        server.enqueue(json(200, ev("s.ics", "2026-12-29T10:00:00-06:00", "2026-12-29T11:00:00-06:00", recurring = true, title = "Renamed")))
        val run = r.sync()
        assertTrue(run.changedSeries)
        assertEquals("/api/v1/calendar/events/work/s.ics", server.takeRequest().path)
    }

    @Test fun `waiting changes stay on top of a refresh, a conflict can be sent over`() = runTest {
        val r = repo()
        server.enqueue(json(200, """{"items":[${ev("a.ics", "2027-01-02T09:00:00-06:00", "2027-01-02T10:00:00-06:00")},${ev("b.ics", "2027-01-03T09:00:00-06:00", "2027-01-03T10:00:00-06:00")}]}"""))
        val rows = r.refresh(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 7))
        r.update(rows.first { it.file == "a.ics" }, Scope.ALL, EventWrite(title = "Mine", etag = "\"e\""))
        r.delete(rows.first { it.file == "b.ics" }, Scope.ALL)
        server.takeRequest()
        server.enqueue(json(200, """{"items":[${ev("a.ics", "2027-01-02T09:00:00-06:00", "2027-01-02T10:00:00-06:00")},${ev("b.ics", "2027-01-03T09:00:00-06:00", "2027-01-03T10:00:00-06:00")}]}"""))
        val again = r.refresh(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 7))
        assertEquals(listOf("Mine"), again.map { it.title })
        server.takeRequest()
        server.enqueue(json(409, """{"error":"changed meanwhile","current":{}}"""))
        server.enqueue(json(200, """{"ok":true,"deleted":"event"}"""))
        val run = r.sync()
        assertEquals(1, run.failed); assertEquals(1, run.sent)
        val op = r.pending().single()
        assertTrue(op.conflict)
        r.retry(op.id, force = true)
        assertNull(r.pending().single().write?.etag)
        assertFalse(r.pending().single().failed)
    }

    @Test fun `a refused change is discarded and a new event never sent goes with it`() = runTest {
        val r = repo()
        r.create(EventWrite(calendar = "work", title = "x", start = "2027-01-20"))
        server.enqueue(json(400, """{"error":"title is required"}"""))
        r.sync()
        val op = r.pending().single()
        assertEquals("title is required", op.error)
        r.discard(op.id)
        assertTrue(r.cachedRows(LocalDate.of(2027, 1, 19), LocalDate.of(2027, 1, 21)).isEmpty())
    }
}

/** 0.10.0: save-suggestion takes the edited fields and nothing else. */
class SuggestionSaveTest {
    @Test fun `only the fields save-suggestion reads are sent`() {
        val w = EventWrite(calendar = "personal", title = "Lunch", start = "2027-01-01T13:00", end = "2027-01-01T14:00", allDay = false, location = "", description = "From mail", repeat = "none", alarms = emptyList())
        assertEquals("""{"title":"Lunch","start":"2027-01-01T13:00","end":"2027-01-01T14:00","all_day":false,"description":"From mail"}""",
            hearth.android.core.api.HearthJson.encodeToString(SuggestionSave.serializer(), SuggestionSave.of(w)))
    }
}
