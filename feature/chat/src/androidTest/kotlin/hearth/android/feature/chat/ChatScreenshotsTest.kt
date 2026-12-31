package hearth.android.feature.chat

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.silverliningsllc.hearth.chat.core.Passcode
import com.silverliningsllc.hearth.chat.core.UnlockWindow
import hearth.android.core.ui.HearthTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Pictures of the chat screens for a person to look at (the window is FLAG_SECURE, so screencap shows black; the test
 * copies its own window). Only with `-e shots 1`; the PNGs land in the test app's files directory
 * (`/sdcard/Android/data/hearth.android.feature.chat.test/files/shots/`). Run with the relay stub like the other tests.
 */
@RunWith(AndroidJUnit4::class)
class ChatScreenshotsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val run = "s" + System.nanoTime()
    private val cleanups = mutableListOf<() -> Unit>()
    @After fun cleanup() { cleanups.forEach { runCatching(it) } }

    private fun shot(name: String) {
        compose.waitForIdle()
        val dir = File(compose.activity.getExternalFilesDir(null), "shots").also { it.mkdirs() }
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun waitTag(tag: String, ms: Long = 30_000) = compose.waitUntil(ms) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun waitText(t: String, ms: Long = 30_000) = compose.waitUntil(ms) { compose.onAllNodes(hasText(t, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    @Test fun pictures() {
        val base = RelayRig.need()
        org.junit.Assume.assumeTrue("pictures only with -e shots 1", androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("shots") == "1")
        val darkState = androidx.compose.runtime.mutableStateOf(false)
        val sessionState = androidx.compose.runtime.mutableStateOf<ChatSession?>(null)
        compose.setContent { HearthTheme(darkTheme = darkState.value) { sessionState.value?.let { cur -> androidx.compose.runtime.key(cur) { ChatRoot(cur) } } } }
        for (dark in listOf(false, true)) {
            val tag = if (dark) "dark" else "light"
            val me = "ann-$tag-$run@example.com"
            val bob = Dev("bob-$tag-$run@example.com", base, run).also { d -> cleanups.add { d.cleanup() } }
            val cat = Dev("cat-$tag-$run@example.com", base, run).also { d -> cleanups.add { d.cleanup() } }
            runBlocking { bob.engine.create(Passcode.Pin("731406"), UnlockWindow.DAILY, 0u); cat.engine.create(Passcode.Pin("731407"), UnlockWindow.DAILY, 0u) }
            val s = ChatSession(RelayRig.context, "example.com", addressOf = { me }, http = { RelayRig.http(me) }, marks = MemMarksA(), apiBase = base, liveUrl = "ws://127.0.0.1:1/api/live")
            cleanups.add { s.close(); ChatFiles.erase(RelayRig.context, "example.com", me) }
            compose.runOnUiThread { darkState.value = dark; sessionState.value = s }
            waitTag("chat-setup"); shot("$tag-01-setup")
            compose.onNodeWithTag("kind-animals").performScrollTo().performClick()
            waitTag("animal-grid")
            for (a in listOf("owl", "frog", "lion")) compose.onNodeWithTag("animal-$a").performScrollTo().performClick()
            compose.onNodeWithTag("animal-grid").performScrollTo(); shot("$tag-02-animal-grid")
            compose.onNodeWithTag("kind-pin").performScrollTo().performClick()
            compose.onNodeWithTag("passcode-1").performScrollTo().performTextInput("402917")
            compose.onNodeWithTag("passcode-2").performScrollTo().performTextInput("402917")
            compose.onNodeWithTag("ack-forget").performScrollTo().performClick()
            compose.onNodeWithTag("setup-go").performScrollTo().performClick()
            waitTag("chat-new"); shot("$tag-03-empty-list")
            // a chat with bob (a request on his side), a group with bob and cat; messages, a reply, a reaction
            val gid = runBlocking { s.engine!!.newConversation(listOf(bob.address)) }
            runBlocking {
                val e = s.engine!!
                val first = e.send(gid, "Lunch on Friday? The new place by the river.")
                bob.engine.sync(); bob.engine.answerRequest(gid, "accept")
                bob.engine.send(gid, "Yes! 12:30 works for me.", replyTo = first)
                bob.engine.react(gid, first, "👍")
                cat.engine.newConversation(listOf(me), "")
                val g3 = e.newConversation(listOf(bob.address, cat.address), "Book club")
                bob.engine.sync(); cat.engine.sync(); cat.engine.answerRequest(g3, "accept")
                cat.engine.send(g3, "Chapter 4 for next week?")
                e.sync()
            }
            compose.waitUntil(30_000) { runBlocking { s.engine!!.conversations().size >= 3 } }
            runBlocking { s.engine!!.sync() }
            waitText("Book club"); shot("$tag-04-list")
            compose.onNodeWithTag("tab-requests").performClick(); waitText("Wants to chat", 20_000); shot("$tag-05-requests")
            compose.onAllNodesWithTag("conv-row")[0].performClick(); waitTag("request-banner"); shot("$tag-06-request")
            compose.activity.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.activity.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            waitTag("chat-new")
            compose.onNodeWithTag("tab-chats").performClick()
            compose.onAllNodes(hasText(bob.address, substring = true))[0].performClick()
            waitText("12:30 works"); shot("$tag-07-thread")
            compose.onNodeWithTag("thread-about").performClick(); waitTag("about"); shot("$tag-08-about")
            compose.onNodeWithTag("safety-${bob.address}").performClick(); waitTag("safety-number"); shot("$tag-09-safety-number")
            repeat(3) { compose.activity.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() } }
            waitTag("chat-settings"); compose.onNodeWithTag("chat-settings").performClick(); waitTag("chat-settings-page"); shot("$tag-10-settings")
            compose.onNodeWithTag("lock-now").performScrollTo().performClick(); waitTag("chat-lock")
            compose.onNodeWithTag("passcode-1").performTextInput("111111"); compose.onNodeWithTag("unlock").performClick(); waitTag("lock-error"); shot("$tag-11-lock-wrong")
            compose.onNodeWithTag("passcode-1").performTextInput("402917"); compose.onNodeWithTag("unlock").performClick()
            compose.waitUntil(30_000) { compose.onAllNodesWithTag("chat-lock").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag("alpha-link").performClick(); waitTag("alpha-page"); shot("$tag-12-alpha")
            compose.activity.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
            runBlocking { s.engine?.let { s.forget() } }
        }
    }
}
