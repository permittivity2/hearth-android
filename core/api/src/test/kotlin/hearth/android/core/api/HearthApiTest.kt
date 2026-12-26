package hearth.android.core.api

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class HearthApiTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    private suspend fun <T> expectError(status: Int, sentence: String, block: suspend () -> T): ApiError {
        try { block(); fail("expected an ApiError") } catch (e: ApiError) { assertEquals(status, e.status); assertEquals(sentence, e.message); return e }
        throw IllegalStateException()
    }

    // ---- account ----
    @Test fun `account - happy path and the bearer header`() = runTest {
        server.enqueue(json(200, """{"account_id": 12, "email": "you@example.com", "display_name": "You", "roles": ["user"], "status": "active", "domain": "you.example.com",
            "limits": {"mail": {"limit_mb": 1048576, "own_limit": false, "over": false}}, "usage": {"mail": {"bytes": 3145728, "messages": 12, "counted_ago": 60}},
            "drive": {"webdav_url": "https://webdav.example.com/"}, "token": {"kind": "app", "scope": "write", "name": "Hearth for Android", "expires_at": "2026-12-25T09:00:00Z"}}"""))
        val a = apiCall { server.client().api.account() }
        assertEquals("you@example.com", a.email)
        assertEquals(3145728L, a.usage["mail"]?.bytes)
        assertEquals("app", a.token?.kind)
        val req = server.takeRequest()
        assertEquals("Bearer tok-1", req.getHeader("Authorization"))
        assertEquals("/api/v1/account", req.path)
    }

    @Test fun `account - not signed in`() = runTest {
        server.enqueue(error(401, "not signed in").setHeader("WWW-Authenticate", "Bearer"))
        val e = expectError(401, "not signed in") { apiCall { server.client(null).api.account() } }
        assertTrue(e.isNotSignedIn)
    }

    // ---- mail ----
    @Test fun `mail - mailboxes and a page of headers`() = runTest {
        server.enqueue(json(200, """{"items": [{"name": "INBOX", "role": "inbox", "messages": 120, "unseen": 3}, {"name": "Trash", "role": "trash", "messages": 7, "unseen": 0}], "total": 2}"""))
        server.enqueue(json(200, """{"mailbox": "INBOX", "items": [{"uid": 4120, "from": "Ann <ann@example.com>", "to": "you@example.com", "cc": null, "subject": "Lunch on Friday?", "date": "2026-12-24T10:40:12Z",
            "flags": {"seen": false, "flagged": false, "answered": false, "draft": false}, "size": 4812, "has_attachments": false}], "total": 120, "next": 4120}"""))
        val api = server.client().api
        val boxes = apiCall { api.mailboxes() }
        assertEquals("inbox", boxes.items.first().role)
        val page = apiCall { api.mailList("INBOX", limit = 50, before = 5000L) }
        assertEquals(4120L, page.items.single().uid)
        assertEquals(4120L, page.next)
        assertEquals("/api/v1/mail/messages?mailbox=INBOX&limit=50&before=5000", server.let { it.takeRequest(); it.takeRequest().path })
    }

    @Test fun `mail - a folder that does not exist`() = runTest {
        server.enqueue(error(404, "no such mailbox"))
        expectError(404, "no such mailbox") { apiCall { server.client().api.mailList("Nope") } }
    }

    @Test fun `mail - read, flag, move, delete, send`() = runTest {
        val api = server.client().api
        server.enqueue(json(200, """{"uid": 4120, "mailbox": "INBOX", "from": "Ann <ann@example.com>", "from_address": "ann@example.com", "to": "you@example.com", "subject": "Lunch", "date": "2026-12-24T10:40:12Z",
            "message_id": "<a1b2c3@example.com>", "flags": {"seen": true}, "size": 4812, "text": "Are you free at noon?\n", "text_from": "plain", "attachments": [{"index": 1, "name": "menu.pdf", "type": "application/pdf", "size": 20480}]}"""))
        val m = apiCall { api.mailRead(4120, "INBOX") }
        assertEquals("menu.pdf", m.attachments.single().name)
        assertEquals("/api/v1/mail/messages/4120?mailbox=INBOX", server.takeRequest().path)

        server.enqueue(json(200, """{"uid": 4120, "mailbox": "INBOX", "flags": {"seen": true, "flagged": true}}"""))
        assertTrue(apiCall { api.mailFlag(4120, FlagMailRequest("INBOX", flagged = true)) }.flags.flagged)
        assertEquals("""{"mailbox":"INBOX","flagged":true}""", server.takeRequest().body.readUtf8())

        server.enqueue(json(200, """{"uid": 4120, "mailbox": "INBOX", "to": "Archive", "new_uid": 88}"""))
        assertEquals(88L, apiCall { api.mailMove(4120, MoveMailRequest("INBOX", "Archive")) }.newUid)
        server.takeRequest()

        server.enqueue(json(200, """{"uid": 4120, "mailbox": "INBOX", "trashed": true, "to": "Trash", "new_uid": 9, "deleted": false}"""))
        assertTrue(apiCall { api.mailDelete(4120, "INBOX") }.trashed)
        assertEquals("DELETE", server.takeRequest().method)

        server.enqueue(json(202, """{"message_id": "<x@you.example.com>", "from": "you@example.com", "to": ["ann@example.com"], "queued": "2.0.0 Ok", "saved_to": "Sent"}"""))
        val sent = apiCall { api.mailSend(SendMailRequest(to = listOf("ann@example.com"), subject = "Re: Lunch", text = "Yes", inReplyTo = "<a1b2c3@example.com>")) }
        assertEquals("Sent", sent.savedTo)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body, body.contains(""""in_reply_to":"<a1b2c3@example.com>""""))
        assertTrue(body, !body.contains("\"from\""))   // a null is left out, not written as null
    }

    @Test fun `mail - a send the server refuses comes back in its words`() = runTest {
        server.enqueue(error(400, "nobody is not an address"))
        expectError(400, "nobody is not an address") { apiCall { server.client().api.mailSend(SendMailRequest(to = listOf("nobody"))) } }
    }

    // ---- drive ----
    @Test fun `drive - list by id, mkdir, rename, delete, share`() = runTest {
        val api = server.client().api
        server.enqueue(json(200, """{"total": 2, "truncated": false, "items": [{"id": 41, "parent_id": 12, "name": "2026", "rel": "Photos/2026", "kind": "folder", "size": null, "is_dir": true, "modified": "2026-12-01T09:12:44Z"},
            {"id": 57, "parent_id": 12, "name": "a.jpg", "rel": "Photos/a.jpg", "kind": "image", "size": 123456, "is_dir": false, "modified": "2026-12-20T18:03:10Z"}]}"""))
        val l = apiCall { api.driveList(12) }
        assertEquals(listOf(true, false), l.items.map { it.isDir })
        assertEquals("/api/v1/drive/list?id=12", server.takeRequest().path)

        server.enqueue(json(200, """{"total": 0, "items": []}"""))
        apiCall { api.driveList(null) }
        assertEquals("/api/v1/drive/list", server.takeRequest().path)

        server.enqueue(json(200, """{"ok": true, "path": "Photos/2027", "id": 61, "parent_id": 12, "notice": "Folder 2027 created."}"""))
        assertEquals(61L, apiCall { api.driveMkdir(DriveMkdirRequest(id = 12, name = "2027")) }.id)
        assertEquals("""{"id":12,"name":"2027"}""", server.takeRequest().body.readUtf8())

        server.enqueue(json(200, """{"ok": true, "path": "Photos/b.jpg", "id": 57, "notice": "Renamed to b.jpg."}"""))
        assertEquals("Renamed to b.jpg.", apiCall { api.driveRename(DriveRenameRequest(57, "b.jpg")) }.notice)
        server.takeRequest()

        server.enqueue(json(200, """{"ok": true, "done": ["Photos/a.jpg"], "ids": [57], "count": 1, "failed": [], "notice": "a.jpg moved to the trash.", "trashed": 1}"""))
        assertEquals(listOf(57L), apiCall { api.driveDelete(57) }.ids)
        val del = server.takeRequest()
        assertEquals("DELETE", del.method); assertEquals("/api/v1/drive/item?id=57", del.path)

        server.enqueue(json(200, """{"ok": true, "id": 12, "token": "t", "url": "https://drive.example.com/s/t", "notice": "Link made."}"""))
        assertEquals("https://drive.example.com/s/t", apiCall { api.driveShare(DriveShareRequest(12, 7)) }.url)
        assertEquals("""{"id":12,"expires_days":7}""", server.takeRequest().body.readUtf8())
    }

    @Test fun `drive - a name already taken`() = runTest {
        server.enqueue(error(409, "there is already something called 2027 here"))
        val e = expectError(409, "there is already something called 2027 here") { apiCall { server.client().api.driveMkdir(DriveMkdirRequest(id = 12, name = "2027")) } }
        assertTrue(e.isConflict)
    }

    // ---- notes ----
    @Test fun `notes - list, get, create, update, notebooks`() = runTest {
        val api = server.client().api
        server.enqueue(json(200, """{"notes": [{"note_id": 12, "title": "Plans", "format": "markdown", "notebook": "Work", "folder": "", "pinned": false, "revision": 3, "created_at": "2026-12-20 10:00:00+00", "updated_at": "2026-12-21 09:30:00+00", "preview": "The first lines", "size": 1234}]}"""))
        assertEquals("Plans", apiCall { api.notesList(q = "plans") }.notes.single().title)
        assertEquals("/api/v1/notes?q=plans", server.takeRequest().path)

        server.enqueue(json(200, """{"note_id": 12, "title": "Plans", "format": "markdown", "revision": 3, "body": "Call the bank."}"""))
        assertEquals("Call the bank.", apiCall { api.noteGet(12) }.body)
        server.takeRequest()

        server.enqueue(json(201, """{"note_id": 13, "title": "New", "format": "markdown", "revision": 1, "body": "x"}"""))
        assertEquals(13L, apiCall { api.noteCreate(NoteCreateRequest(title = "New", body = "x")) }.noteId)
        assertEquals("""{"title":"New","body":"x","format":"markdown"}""", server.takeRequest().body.readUtf8())

        server.enqueue(json(200, """{"note_id": 12, "title": "Plans", "revision": 4, "body": "Done."}"""))
        assertEquals(4L, apiCall { api.noteUpdate(12, NoteUpdateRequest(revision = 3, title = "Plans", body = "Done.")) }.revision)
        val put = server.takeRequest()
        assertEquals("PUT", put.method); assertEquals("""{"revision":3,"title":"Plans","body":"Done."}""", put.body.readUtf8())

        server.enqueue(json(200, """{"notebooks": [{"name": "Work", "notes": 3, "folders": ["Taxes", "Taxes/2025"]}]}"""))
        assertEquals(listOf("Taxes", "Taxes/2025"), apiCall { api.notebooks() }.notebooks.single().folders)
    }

    @Test fun `notes - a stale revision carries the current note`() = runTest {
        server.enqueue(json(409, """{"error": "stale revision", "current": {"note_id": 12, "title": "Plans", "revision": 5, "body": "Changed elsewhere"}}"""))
        val e = expectError(409, "stale revision") { apiCall { server.client().api.noteUpdate(12, NoteUpdateRequest(revision = 3, body = "mine")) } }
        assertTrue(e.details!!.containsKey("current"))
    }

    @Test fun `a dropped connection reads as no connection`() = runTest {
        server.shutdown()
        val e = try { apiCall { server.client().api.account() }; null } catch (e: ApiError) { e }
        assertEquals(0, e!!.status)
        assertTrue(e.message!!.startsWith("no connection"))
        assertNull(e.details)
    }
}
