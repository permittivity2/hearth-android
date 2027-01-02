package hearth.android.feature.chat

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import hearth.android.core.ui.HearthTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Chat tab's screens on the emulator with the real core, against the relay stub: first use (one sentence, one button), a new
 * chat by address, a message out and one in (by the long poll), going to the background and back with nothing typed, the
 * alpha page; FLAG_SECURE on the chat window the whole time.
 */
@RunWith(AndroidJUnit4::class)
class ChatUiFlowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val run = "u" + System.nanoTime()
    private val cleanups = mutableListOf<() -> Unit>()
    @After fun cleanup() { cleanups.forEach { runCatching(it) } }

    private fun session(base: String, address: String): ChatSession {
        val s = ChatSession(RelayRig.context, "example.com", addressOf = { address }, http = { RelayRig.http(address) }, marks = MemMarksA(),
            apiBase = base, liveUrl = "ws://127.0.0.1:1/api/live")
        cleanups.add { s.close(); ChatFiles.erase(RelayRig.context, "example.com", address) }
        return s
    }

    private fun waitTag(tag: String, ms: Long = 30_000) = compose.waitUntil(ms) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun waitText(text: String, ms: Long = 30_000) = compose.waitUntil(ms) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    @Test fun firstUseWithOneButtonThenChatThenBackgroundAndBack() {
        val base = RelayRig.need()
        val me = "ann-$run@example.com"
        val bob = Dev("bob-$run@example.com", base, run).also { d -> cleanups.add { d.cleanup() } }
        runBlocking { bob.engine.create() }
        val s = session(base, me)
        compose.setContent { HearthTheme { ChatRoot(s) } }
        waitTag("chat-setup")
        compose.onNodeWithTag("alpha-banner").assertIsDisplayed()
        assertTrue("FLAG_SECURE on the chat window", compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        // one sentence, one button: nothing to type, no words, no kind chooser
        compose.onNodeWithTag("setup-title").assertTextContains("Private chat")
        compose.onNodeWithTag("setup-sentence").assertTextContains("Only the people in a chat can read it. Not even example.com.")
        compose.onNodeWithTag("setup-go").assertTextContains("Set up chat")
        assertEquals(0, compose.onAllNodes(androidx.compose.ui.test.hasSetTextAction()).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag("words-block").fetchSemanticsNodes().size)
        assertTrue("no store yet", !ChatFiles.store(RelayRig.context, "example.com", me).exists())
        compose.runSetup()
        waitTag("chat-new")
        compose.onNodeWithText("No conversations yet", substring = true).assertIsDisplayed()

        // a new chat by address, a message out
        compose.onNodeWithTag("chat-new").performClick()
        compose.onNodeWithTag("new-address").performTextInput(bob.address)
        compose.onNodeWithTag("new-go").performClick()
        waitTag("composer")
        compose.onNodeWithTag("composer").performTextInput("hello from the phone")
        compose.onNodeWithTag("send").performClick()
        // bob (the relay stub's other device) gets the request and the message
        compose.waitUntil(30_000) { runBlocking { bob.engine.sync(); bob.engine.conversations().firstOrNull()?.let { c -> bob.engine.thread(c.gid)!!.messages.any { it.text == "hello from the phone" } } == true } }
        val gid = runBlocking { bob.engine.conversations().single().gid }
        assertTrue(runBlocking { bob.engine.conversations().single().request })
        runBlocking { bob.engine.answerRequest(gid, "accept") }

        // one in: the long poll brings it to the open thread
        runBlocking { bob.engine.send(gid, "hello back from bob") }
        waitText("hello back from bob", 45_000)

        // the app goes to the background and comes back: the store closes in memory and opens again, nothing is asked
        s.onBackground()
        compose.waitUntil(10_000) { s.phase.value == ChatPhase.Loading }
        s.onForeground()
        compose.waitUntil(30_000) { s.phase.value == ChatPhase.Ready }
        waitTag("composer")   // the thread is on the screen again (and Back is enabled)
        compose.waitForIdle()
        compose.activity.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitTag("chat-new")
        assertEquals(0, compose.onAllNodesWithTag("chat-lock").fetchSemanticsNodes().size)

        // Settings > chat: no lock items any more; the device name, Forget chat on this phone, Start again
        compose.onNodeWithTag("chat-settings").performClick()
        waitTag("forget")
        assertEquals(0, compose.onAllNodesWithTag("lock-now").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag("lock-setting").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag("change-passcode").fetchSemanticsNodes().size)
        compose.onNodeWithTag("device-name").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("start-again").performScrollTo().assertIsDisplayed()
        compose.activity.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitTag("chat-new")

        // the alpha page
        compose.onNodeWithTag("alpha-link").performClick()
        waitTag("alpha-page")
        compose.onNodeWithText(AlphaPage.TITLE).assertIsDisplayed()
    }
}
