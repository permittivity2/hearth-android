package hearth.android.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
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
 * 0.11.0, Gardner's report: a swipe right opened "Archive?" and a tap on it did nothing. The real list screen over a
 * fake mail server (folders, uids, mail-move making a folder that is missing, as hearthd does): the row leaves at once,
 * the message lands in the archive folder, Undo brings it back.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class MailArchiveFlowTest {
    @get:Rule val compose = createComposeRule()

    /** A mail server in memory, answering the three abilities the list uses. */
    class FakeMail(withArchive: Boolean) : Interceptor {
        data class Msg(val uid: Long, val subject: String, val seen: Boolean)
        val folders = LinkedHashMap<String, MutableList<Msg>>()
        val roles = mutableMapOf("INBOX" to "inbox", "Drafts" to "drafts", "Sent" to "sent", "Junk" to "junk")
        private val next = AtomicLong(100)
        init {
            folders["INBOX"] = mutableListOf(Msg(3, "Lunch", false), Msg(2, "Plans", true), Msg(1, "Receipt", true))
            listOf("Drafts", "Sent", "Junk").forEach { folders[it] = mutableListOf() }
            if (withArchive) { folders["Archive"] = mutableListOf(); roles["Archive"] = "archive" }
        }
        fun subjects(folder: String): List<String> = synchronized(this) { folders[folder]?.map { it.subject }.orEmpty() }

        override fun intercept(chain: Interceptor.Chain): Response = synchronized(this) {
            val req = chain.request()
            val path = req.url.encodedPath
            val (code, body) = when {
                req.method == "GET" && path == "/api/v1/mail/mailboxes" -> 200 to JSONObject().put("items", JSONArray().apply {
                    folders.forEach { (name, list) -> put(JSONObject().put("name", name).put("role", roles[name] ?: JSONObject.NULL).put("messages", list.size).put("unseen", list.count { !it.seen })) }
                }).put("total", folders.size).toString()
                req.method == "GET" && path == "/api/v1/mail/messages" -> {
                    val box = req.url.queryParameter("mailbox") ?: "INBOX"
                    val list = folders[box].orEmpty().sortedByDescending { it.uid }
                    200 to JSONObject().put("mailbox", box).put("total", list.size).put("next", JSONObject.NULL).put("items", JSONArray().apply {
                        list.forEach { m -> put(JSONObject().put("uid", m.uid).put("from", "Ann <ann@example.com>").put("subject", m.subject).put("date", "2026-12-29T10:00:00Z").put("flags", JSONObject().put("seen", m.seen))) }
                    }).toString()
                }
                req.method == "POST" && path.matches(Regex("/api/v1/mail/messages/\\d+/move")) -> {
                    val uid = path.split('/')[5].toLong()
                    val b = JSONObject(Buffer().also { req.body!!.writeTo(it) }.readUtf8())
                    val from = b.optString("mailbox", "INBOX"); val to = b.getString("to")
                    val m = folders[from]?.firstOrNull { it.uid == uid }
                    if (m == null) 404 to """{"error": "no such message"}"""
                    else {
                        folders[from]!!.remove(m)
                        val n = next.incrementAndGet()
                        folders.getOrPut(to) { mutableListOf() }.add(m.copy(uid = n))   // the folder is made when missing
                        200 to JSONObject().put("uid", uid).put("mailbox", from).put("to", to).put("new_uid", n).toString()
                    }
                }
                else -> 404 to """{"error": "not here"}"""
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }
    }

    private fun repoOver(fake: FakeMail): MailRepository {
        val base = "https://api.example.test/".toHttpUrl()
        val client = HearthClient(Suite("example.test", base, base, base), FixedToken("t"), OkHttpClient.Builder().addInterceptor(fake).build(), "test")
        return MailRepository(client, { AbilityIndex.EMPTY }, InMemoryMailCache(), MailLive())
    }

    private fun showList(fake: FakeMail) {
        compose.setContent { HearthTheme { MailListScreen(repoOver(fake), onOpen = { _, _ -> }, onCompose = {}) } }
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithText("Lunch").assertExists() }.isSuccess }
    }

    private fun lunchRow() = compose.onNode(hasTestTag("row-unread") and hasAnyDescendant(hasText("Lunch")), useUnmergedTree = true)
    private fun gone(text: String) = runCatching { compose.onNodeWithText(text).assertDoesNotExist() }.isSuccess

    @Test fun aSwipeThenATapOnArchiveMovesItToTheArchiveFolderAndUndoBringsItBack() {
        val fake = FakeMail(withArchive = true)
        showList(fake)
        lunchRow().performTouchInput { swipeRight(startX = left + 10f, endX = left + width * 0.35f) }
        compose.waitForIdle()
        compose.onNodeWithText("Archive?").assertExists()
        compose.onNodeWithTag("archive-confirm").performClick()
        compose.waitUntil(5_000) { gone("Lunch") }
        compose.waitUntil(5_000) { fake.subjects("Archive") == listOf("Lunch") }
        assertEquals(listOf("Plans", "Receipt"), fake.subjects("INBOX"))
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Undo").assertExists() }.isSuccess }
        compose.onNodeWithText("Archived").assertExists()
        compose.onNodeWithText("Undo").performClick()
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Lunch").assertExists() }.isSuccess }
        assertTrue(fake.subjects("INBOX").contains("Lunch"))
        assertEquals(emptyList<String>(), fake.subjects("Archive"))
    }

    @Test fun aFastSwipeLikeAFingerStillLeavesATappableArchive() {
        val fake = FakeMail(withArchive = true)
        showList(fake)
        // a finger on a phone, through the system's input pipeline: the moves come batched per frame and the lift right
        // after them. 0.10.0 settled the row from a position its last moves had not reached yet (they were queued as
        // coroutines): the bar stayed open on "Archive?" and the tap on it did nothing.
        val node = lunchRow().fetchSemanticsNode()
        val at = node.positionOnScreen
        val y = at.y + node.size.height / 2f
        val x0 = at.x + node.size.width * 0.2f   // off the edge: a swipe from the edge is the system's Back
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        val t0 = SystemClock.uptimeMillis()
        fun ev(action: Int, x: Float, t: Long) = MotionEvent.obtain(t0, t, action, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        ui.injectInputEvent(ev(MotionEvent.ACTION_DOWN, x0, t0), true)
        val step = node.size.width * 0.4f / 16
        for (i in 1..4) ui.injectInputEvent(ev(MotionEvent.ACTION_MOVE, x0 + step * i, t0 + i * 8L), true)
        // a busy frame (a long list drawing, a refresh landing): the last moves and the lift reach the app together
        val busy = java.util.concurrent.CountDownLatch(1)
        android.os.Handler(android.os.Looper.getMainLooper()).post { busy.countDown(); Thread.sleep(300) }
        busy.await()
        for (i in 5..16) ui.injectInputEvent(ev(MotionEvent.ACTION_MOVE, x0 + step * i, t0 + i * 8L), false)
        ui.injectInputEvent(ev(MotionEvent.ACTION_UP, x0 + step * 16, t0 + 136L), false)
        Thread.sleep(400)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(800)
        compose.onNodeWithText("Archive?").assertExists()
        compose.onNodeWithTag("archive-confirm").performClick()
        compose.waitUntil(5_000) { gone("Lunch") && fake.subjects("Archive") == listOf("Lunch") }
    }

    @Test fun aFullSwipeArchivesAtOnceAndAnAccountWithoutAnArchiveGetsOne() {
        val fake = FakeMail(withArchive = false)   // app-m1@mailmasker.dev's shape: INBOX, Drafts, Sent, Junk
        showList(fake)
        lunchRow().performTouchInput { swipeRight(startX = left + 10f, endX = left + width * 0.9f) }
        compose.waitUntil(5_000) { gone("Lunch") }
        compose.waitUntil(5_000) { fake.subjects("Archive") == listOf("Lunch") }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithText("Undo").assertExists() }.isSuccess }
    }
}
