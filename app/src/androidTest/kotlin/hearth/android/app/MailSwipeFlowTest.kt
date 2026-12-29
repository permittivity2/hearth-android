package hearth.android.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.Suite
import hearth.android.core.ui.HearthTheme
import hearth.android.feature.mail.InMemoryMailCache
import hearth.android.feature.mail.MailListScreen
import hearth.android.feature.mail.MailLive
import hearth.android.feature.mail.MailRepository
import hearth.android.feature.mail.InMemoryMailPrefs
import hearth.android.feature.mail.SwipeKind
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicLong

/**
 * 0.12.0, swipe-left parity with iOS: the real list screen over a fake mail server that also trashes (mail-delete answers
 * `to` and `new_uid`, as hearthd does) and flags. Left = Trash with Undo by default; Settings' choice puts read/unread
 * or star on a side.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class MailSwipeFlowTest {
    @get:Rule val compose = createComposeRule()

    class FakeMail : Interceptor {
        data class Msg(val uid: Long, val subject: String, val seen: Boolean, val flagged: Boolean = false)
        val folders = LinkedHashMap<String, MutableList<Msg>>()
        val roles = mutableMapOf("INBOX" to "inbox", "Trash" to "trash", "Archive" to "archive")
        private val next = AtomicLong(200)
        init {
            folders["INBOX"] = mutableListOf(Msg(3, "Lunch", false), Msg(2, "Plans", true), Msg(1, "Receipt", true))
            folders["Trash"] = mutableListOf(); folders["Archive"] = mutableListOf()
        }
        fun subjects(folder: String): List<String> = synchronized(this) { folders[folder]?.map { it.subject }.orEmpty() }
        fun msg(folder: String, subject: String): Msg? = synchronized(this) { folders[folder]?.firstOrNull { it.subject == subject } }

        override fun intercept(chain: Interceptor.Chain): Response = synchronized(this) {
            val req = chain.request()
            val path = req.url.encodedPath
            fun bodyJson() = JSONObject(Buffer().also { req.body!!.writeTo(it) }.readUtf8())
            val (code, body) = when {
                req.method == "GET" && path == "/api/v1/mail/mailboxes" -> 200 to JSONObject().put("items", JSONArray().apply {
                    folders.forEach { (name, list) -> put(JSONObject().put("name", name).put("role", roles[name] ?: JSONObject.NULL).put("messages", list.size).put("unseen", list.count { !it.seen })) }
                }).put("total", folders.size).toString()
                req.method == "GET" && path == "/api/v1/mail/messages" -> {
                    val box = req.url.queryParameter("mailbox") ?: "INBOX"
                    val list = folders[box].orEmpty().sortedByDescending { it.uid }
                    200 to JSONObject().put("mailbox", box).put("total", list.size).put("next", JSONObject.NULL).put("items", JSONArray().apply {
                        list.forEach { m -> put(JSONObject().put("uid", m.uid).put("from", "Ann <ann@example.com>").put("subject", m.subject).put("date", "2026-12-29T10:00:00Z").put("flags", JSONObject().put("seen", m.seen).put("flagged", m.flagged))) }
                    }).toString()
                }
                req.method == "DELETE" && path.matches(Regex("/api/v1/mail/messages/\\d+")) -> {
                    val uid = path.split('/').last().toLong()
                    val from = req.url.queryParameter("mailbox") ?: "INBOX"
                    val m = folders[from]?.firstOrNull { it.uid == uid }
                    when {
                        m == null -> 404 to """{"error": "no such message"}"""
                        from == "Trash" -> { folders[from]!!.remove(m); 200 to JSONObject().put("uid", uid).put("mailbox", from).put("trashed", false).put("to", JSONObject.NULL).put("new_uid", JSONObject.NULL).put("deleted", true).toString() }
                        else -> {
                            folders[from]!!.remove(m); val n = next.incrementAndGet(); folders["Trash"]!!.add(m.copy(uid = n))
                            200 to JSONObject().put("uid", uid).put("mailbox", from).put("trashed", true).put("to", "Trash").put("new_uid", n).put("deleted", false).toString()
                        }
                    }
                }
                req.method == "POST" && path.matches(Regex("/api/v1/mail/messages/\\d+/move")) -> {
                    val uid = path.split('/')[5].toLong()
                    val b = bodyJson()
                    val from = b.optString("mailbox", "INBOX"); val to = b.getString("to")
                    val m = folders[from]?.firstOrNull { it.uid == uid }
                    if (m == null) 404 to """{"error": "no such message"}"""
                    else { folders[from]!!.remove(m); val n = next.incrementAndGet(); folders.getOrPut(to) { mutableListOf() }.add(m.copy(uid = n))
                        200 to JSONObject().put("uid", uid).put("mailbox", from).put("to", to).put("new_uid", n).toString() }
                }
                req.method == "POST" && path.matches(Regex("/api/v1/mail/messages/\\d+/flags")) -> {
                    val uid = path.split('/')[5].toLong()
                    val b = bodyJson()
                    val box = b.optString("mailbox", "INBOX")
                    val list = folders[box]; val i = list?.indexOfFirst { it.uid == uid } ?: -1
                    if (i < 0) 404 to """{"error": "no such message"}"""
                    else {
                        var m = list!![i]
                        if (b.has("seen")) m = m.copy(seen = b.getBoolean("seen"))
                        if (b.has("flagged")) m = m.copy(flagged = b.getBoolean("flagged"))
                        list[i] = m
                        200 to JSONObject().put("uid", uid).put("mailbox", box).toString()
                    }
                }
                else -> 404 to """{"error": "not here"}"""
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }
    }

    private fun showList(fake: FakeMail, right: SwipeKind = SwipeKind.ARCHIVE, left: SwipeKind = SwipeKind.TRASH) {
        val base = "https://api.example.test/".toHttpUrl()
        val client = HearthClient(Suite("example.test", base, base, base), FixedToken("t"), OkHttpClient.Builder().addInterceptor(fake).build(), "test")
        val prefs = InMemoryMailPrefs().apply { setSwipe(right, left) }
        val repo = MailRepository(client, { AbilityIndex.EMPTY }, InMemoryMailCache(), MailLive(), prefs = prefs)
        compose.setContent { HearthTheme { MailListScreen(repo, onOpen = { _, _ -> }, onCompose = {}) } }
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithText("Lunch").assertExists() }.isSuccess }
    }

    private fun lunchRow() = compose.onNode(hasAnyDescendant(hasText("Lunch")) and (hasTestTag("row-unread") or hasTestTag("row-read")), useUnmergedTree = true)
    private fun gone(text: String) = runCatching { compose.onNodeWithText(text).assertDoesNotExist() }.isSuccess
    private fun shows(text: String) = runCatching { compose.onNodeWithText(text).assertExists() }.isSuccess

    @Test fun aSwipeLeftThenATapOnTrashMovesItToTheTrashAndUndoBringsItBack() {
        val fake = FakeMail()
        showList(fake)
        lunchRow().performTouchInput { swipeLeft(startX = right - 10f, endX = right - width * 0.35f) }
        compose.waitForIdle()
        compose.onNodeWithText("Trash?").assertExists()
        compose.onNodeWithTag("trash-confirm").performClick()
        compose.waitUntil(5_000) { gone("Lunch") }
        compose.waitUntil(5_000) { fake.subjects("Trash") == listOf("Lunch") }
        compose.waitUntil(5_000) { shows("Undo") }
        compose.onNodeWithText("Moved to Trash").assertExists()
        compose.onNodeWithText("Undo").performClick()
        compose.waitUntil(5_000) { shows("Lunch") }
        assertTrue(fake.subjects("INBOX").contains("Lunch"))
        assertEquals(emptyList<String>(), fake.subjects("Trash"))
    }

    @Test fun aFullSwipeLeftTrashesAtOnce() {
        val fake = FakeMail()
        showList(fake)
        lunchRow().performTouchInput { swipeLeft(startX = right - 10f, endX = right - width * 0.9f) }
        compose.waitUntil(5_000) { gone("Lunch") && fake.subjects("Trash") == listOf("Lunch") }
        compose.waitUntil(5_000) { shows("Undo") }
    }

    @Test fun theSwipeRightStillArchives() {
        val fake = FakeMail()
        showList(fake)
        lunchRow().performTouchInput { swipeRight(startX = left + 10f, endX = left + width * 0.35f) }
        compose.waitForIdle()
        compose.onNodeWithTag("archive-confirm").performClick()
        compose.waitUntil(5_000) { gone("Lunch") && fake.subjects("Archive") == listOf("Lunch") }
    }

    @Test fun readAndStarOnTheSidesSettingsPicked() {
        val fake = FakeMail()
        showList(fake, right = SwipeKind.FLAG, left = SwipeKind.READ)
        lunchRow().performTouchInput { swipeLeft(startX = right - 10f, endX = right - width * 0.35f) }
        compose.waitForIdle()
        compose.onNodeWithText("Mark read?").assertExists()
        compose.onNodeWithTag("read-confirm").performClick()
        compose.waitUntil(5_000) { fake.msg("INBOX", "Lunch")?.seen == true }
        compose.waitUntil(5_000) { shows("Marked read") }
        compose.onNodeWithText("Undo").performClick()
        compose.waitUntil(5_000) { fake.msg("INBOX", "Lunch")?.seen == false }
        // a full swipe right stars it at once; the row stays
        lunchRow().performTouchInput { swipeRight(startX = left + 10f, endX = left + width * 0.9f) }
        compose.waitUntil(5_000) { fake.msg("INBOX", "Lunch")?.flagged == true }
        assertTrue(shows("Lunch"))
    }

    @Test fun inTheTrashALeftSwipeOnlyAsksAndNeverDeletesOnAFullSwipe() {
        val fake = FakeMail()
        showList(fake)
        lunchRow().performTouchInput { swipeLeft(startX = right - 10f, endX = right - width * 0.35f) }
        compose.onNodeWithTag("trash-confirm").performClick()
        compose.waitUntil(5_000) { fake.subjects("Trash") == listOf("Lunch") }
        // open the Trash through the folder list
        compose.onNodeWithText("Undo").assertExists()
        compose.onNode(androidx.compose.ui.test.hasContentDescription("Folders")).performClick()
        compose.waitUntil(5_000) { runCatching { compose.onAllNodesWithText("Trash")[0].assertExists() }.isSuccess }
        compose.onAllNodesWithText("Trash").fetchSemanticsNodes().size.let { n -> compose.onAllNodesWithText("Trash")[n - 1].performClick() }
        compose.waitUntil(10_000) { shows("Lunch") }
        lunchRow().performTouchInput { swipeLeft(startX = right - 10f, endX = right - width * 0.9f) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(600)
        // not deleted by the full swipe: the question stays for a tap
        assertEquals(listOf("Lunch"), fake.subjects("Trash"))
        compose.waitUntil(5_000) { shows("Delete for good?") }
        compose.onNodeWithTag("trash-confirm").performClick()
        compose.waitUntil(5_000) { fake.subjects("Trash").isEmpty() }
    }
}
