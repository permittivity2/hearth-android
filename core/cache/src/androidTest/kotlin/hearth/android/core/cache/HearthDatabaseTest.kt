package hearth.android.core.cache

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import hearth.android.core.api.MailFlags
import hearth.android.core.api.MailHeader
import hearth.android.core.api.Mailbox
import hearth.android.core.api.Note
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The Room side of the cache, on a device: the DAOs' transactions and queries. */
@RunWith(AndroidJUnit4::class)
class HearthDatabaseTest {
    private lateinit var cache: HearthCache
    @Before fun up() { cache = HearthCache.inMemory(InstrumentationRegistry.getInstrumentation().targetContext) }
    @After fun down() { cache.db.close() }

    @Test fun mailHeadersReplaceFlagTrimAndStamp() = runTest {
        cache.mail.replaceMailboxes(listOf(Mailbox("INBOX", "inbox", 10, 2), Mailbox("Sent", "sent", 3, 0)).mapIndexed { i, m -> m.toEntity(i) })
        assertEquals(listOf("INBOX", "Sent"), cache.mail.mailboxes().map { it.name })
        cache.mail.replaceHeaders("INBOX", (1L..5L).map { MailHeader(uid = it, subject = "s$it").toEntity("INBOX") })
        cache.stamp(HearthCache.mailKey("INBOX"), 1234L)
        assertEquals(listOf(5L, 4L, 3L, 2L, 1L), cache.mail.headers("INBOX").map { it.uid })
        assertEquals(1234L, cache.fetchedAt(HearthCache.mailKey("INBOX")))
        cache.mail.updateFlags("INBOX", 3, seen = true, flagged = null)
        cache.mail.updateFlags("INBOX", 3, seen = null, flagged = true)
        val h = cache.mail.headers("INBOX").first { it.uid == 3L }.toModel()
        assertEquals(MailFlags(seen = true, flagged = true), h.flags)
        cache.mail.insertHeaders(listOf(MailHeader(uid = 9, subject = "new").toEntity("INBOX")))
        cache.mail.trimTo("INBOX", 3)
        assertEquals(listOf(9L, 5L, 4L), cache.mail.headers("INBOX").map { it.uid })
        assertEquals(9L, cache.mail.newestUid("INBOX"))
        cache.mail.remove("INBOX", 9)
        assertEquals(5L, cache.mail.newestUid("INBOX"))
        cache.mail.replaceHeaders("INBOX", emptyList())
        assertTrue(cache.mail.headers("INBOX").isEmpty())
    }

    @Test fun notesListKeepsBodiesAlreadyRead() = runTest {
        cache.notes.replaceList(listOf(Note(noteId = 1, title = "a", preview = "p"), Note(noteId = 2, title = "b")).map { it.toEntity() })
        cache.notes.upsert(Note(noteId = 1, title = "a", body = "the body").toEntity(bodyFetchedAt = 99L))
        cache.notes.replaceList(listOf(Note(noteId = 1, title = "a renamed", preview = "p2"), Note(noteId = 3, title = "c")).map { it.toEntity() })
        val rows = cache.notes.list()
        assertEquals(setOf(1L, 3L), rows.map { it.noteId }.toSet())
        val one = cache.notes.get(1)!!
        assertEquals("a renamed", one.title); assertEquals("the body", one.body); assertEquals(99L, one.bodyFetchedAt)
        assertNull(cache.notes.get(2))
        cache.notes.replaceList(emptyList())
        assertTrue(cache.notes.list().isEmpty())
    }

    @Test fun outboxStatesAndWatch() = runTest {
        val id = cache.outbox.insert(OutboxEntity(to = "[\"a@x\"]", cc = "[]", bcc = "[]", subject = "s", text = "t", sender = null, inReplyTo = null, attachments = "[]", driveIds = "[]",
            createdAt = 1, state = OutboxEntity.QUEUED, error = null, attempts = 0, lastTriedAt = null, messageId = null, savedTo = null))
        assertEquals(1, cache.outbox.pending().size)
        assertEquals(1, cache.outbox.watchPendingCount().first())
        cache.outbox.setState(id, OutboxEntity.SENDING, null, 1, 5)
        assertEquals(1, cache.outbox.get(id)!!.attempts)
        cache.outbox.setState(id, OutboxEntity.FAILED, "nope", 0, 6)
        assertTrue(cache.outbox.pending().isEmpty()); assertEquals("nope", cache.outbox.get(id)!!.error)
        cache.outbox.markSent(id, "<m@x>", "Sent", 7)
        assertEquals(0, cache.outbox.watchPendingCount().first())
        assertEquals("Sent", cache.outbox.watch().first().single().savedTo)
        cache.outbox.forgetSentBefore(8)
        assertTrue(cache.outbox.all().isEmpty())
    }

    @Test fun driveFoldersPollAndClear() = runTest {
        cache.drive.replaceFolder("top", listOf(DriveItemEntity("top", 1, null, "Photos", "folder", null, true, null, null, 0), DriveItemEntity("top", 2, null, "a.txt", "text", 3, false, null, null, 1)))
        cache.drive.replaceFolder("1", listOf(DriveItemEntity("1", 5, 1, "x.jpg", "image", 9, false, null, null, 0)))
        assertEquals(listOf("Photos", "a.txt"), cache.drive.listing("top").map { it.name })
        assertEquals(listOf("x.jpg"), cache.drive.listing("1").map { it.toModel().name })
        cache.poll.put(PollStateEntity("INBOX", 42, "c1", 7))
        assertEquals(42L, cache.poll.get("INBOX")!!.lastUid)
        cache.clear()
        assertTrue(cache.drive.listing("top").isEmpty()); assertNull(cache.poll.get("INBOX")); assertTrue(cache.mail.mailboxes().isEmpty())
    }
}
