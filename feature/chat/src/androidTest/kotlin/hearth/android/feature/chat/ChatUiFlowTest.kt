package hearth.android.feature.chat

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateListOf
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
import com.silverliningsllc.hearth.chat.core.Passcode
import com.silverliningsllc.hearth.chat.core.UnlockWindow
import hearth.android.core.ui.HearthTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Chat tab's screens on the emulator with the real core, against the relay stub: first use with a PIN and with the
 * animal grid, a new chat by address, a message out and one in (by the long poll), Lock now and the passcode, the
 * alpha page; FLAG_SECURE on the window the whole time.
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

    @Test fun firstUseWithFourWordsThenChatThenLockNow() {
        val base = RelayRig.need()
        val me = "ann-$run@example.com"
        val bob = Dev("bob-$run@example.com", base, run).also { d -> cleanups.add { d.cleanup() } }
        runBlocking { bob.engine.create(TW.words(2), UnlockWindow.DAILY, 0u) }
        val s = session(base, me)
        compose.setContent { HearthTheme { ChatRoot(s) } }
        waitTag("chat-setup")
        compose.onNodeWithTag("alpha-banner").assertIsDisplayed()
        assertTrue("FLAG_SECURE on the chat window", compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        // step 1: the deck's words and four generated words; no PIN, no kind chooser
        compose.onNodeWithTag("strict-1-title").assertTextContains("Your chat key")
        compose.onNodeWithTag("strict-1-body").assertTextContains("These four words are the only key to your chats. Hearth cannot reset them.")
        compose.onNodeWithTag("save-words").assertTextContains("Save to password manager")
        compose.onNodeWithTag("print-sheet").assertTextContains("Print recovery sheet")
        assertEquals(0, compose.onAllNodesWithTag("kind-pin").fetchSemanticsNodes().size)
        val words = compose.shownWords()
        assertEquals(4, words.split(" ").size)
        // hide and show: hidden they are dots
        compose.onNodeWithTag("words-toggle").performClick()
        compose.onNodeWithTag("word-0").assertTextContains("••••••")
        compose.onNodeWithTag("words-toggle").performClick()
        // step 2: wrong words are said plainly, and nothing is made
        compose.onNodeWithTag("words-saved").performScrollTo().performClick()
        waitTag("confirm-words")
        compose.onNodeWithText("Type them once").assertExists()
        compose.onNodeWithTag("confirm-words").performTextInput(TW.text(5))
        compose.onNodeWithTag("confirm-go").performScrollTo().performClick()
        waitTag("confirm-error")
        compose.onNodeWithTag("confirm-error").assertTextContains("Those are not the same words. Look again.")
        assertTrue("no store yet", !ChatFiles.store(RelayRig.context, "example.com", me).exists())
        // the right words (any case, any separators), step 3
        compose.onNodeWithTag("confirm-words").performTextInput(words.uppercase().replace(" ", ",  "))
        compose.onNodeWithTag("confirm-go").performScrollTo().performClick()
        waitTag("chat-ready", 60_000)
        compose.onNodeWithText("Chat is ready").assertIsDisplayed()
        compose.onNodeWithTag("ready-open").performClick()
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

        // Lock now, then the words
        compose.activity.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        waitTag("chat-settings")
        compose.onNodeWithTag("chat-settings").performClick()
        waitTag("lock-now")
        compose.onNodeWithTag("lock-now").performScrollTo().performClick()
        waitTag("chat-lock")
        compose.onNodeWithTag("words-entry").performTextInput(TW.text(9))
        compose.onNodeWithTag("unlock").performClick()
        waitTag("lock-error")
        compose.onNodeWithTag("lock-error").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("That is not the passcode.").assertExists()
        compose.onNodeWithTag("words-entry").performTextInput(words)
        compose.onNodeWithTag("unlock").performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("chat-lock").fetchSemanticsNodes().isEmpty() }

        // the alpha page
        compose.onNodeWithTag("alpha-link").performClick()
        waitTag("alpha-page")
        compose.onNodeWithText(AlphaPage.TITLE).assertIsDisplayed()
    }

    @Test fun tenAnimalsOnlyBehindMoreOptions() {
        val base = RelayRig.need()
        val s = session(base, "cat-$run@example.com")
        compose.setContent { HearthTheme { ChatRoot(s) } }
        waitTag("chat-setup")
        // the animal grid is not on the first screen; the PIN is nowhere
        assertEquals(0, compose.onAllNodesWithTag("animal-grid").fetchSemanticsNodes().size)
        compose.onNodeWithTag("more-options").performScrollTo().performClick()
        compose.onNodeWithTag("opt-animals").performScrollTo().performClick()
        waitTag("animal-grid")
        for (a in CoreFacts.animals) compose.onNodeWithTag("animal-$a").assertExists()
        val picks = TW.TEN
        for (a in picks) compose.onNodeWithTag("animal-$a").performScrollTo().performClick()
        compose.onNodeWithTag("animals-next").performScrollTo().performClick()
        for (a in picks) compose.onNodeWithTag("animal-$a").performScrollTo().performClick()
        compose.onNodeWithTag("setup-go").performScrollTo().performClick()
        waitTag("chat-ready", 60_000)
        compose.onNodeWithTag("ready-open").performClick()
        waitTag("chat-new", 60_000)
        // the same ten animals open it again after Lock now
        runBlocking { s.lockNow() }
        waitTag("chat-lock")
        for (a in picks) compose.onNodeWithTag("animal-$a").performScrollTo().performClick()
        compose.onNodeWithTag("unlock").performScrollTo().performClick()
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("chat-lock").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun theGridShowsTwentyFourNamedAnimalsAndCountsPicks() {
        val picks = mutableStateListOf<String>()
        compose.setContent { HearthTheme { AnimalGrid(picks, 10, "Pick your animals") } }
        for (a in CoreFacts.animals) compose.onNodeWithText(animalLabel(a)).assertExists()
        compose.onNodeWithTag("animal-water-buffalo").performClick()
        compose.onNodeWithTag("animal-black-bear").performClick()
        assertEquals(listOf("water-buffalo", "black-bear"), picks.toList())
        compose.onNodeWithTag("animal-picks").assertTextContains("2 of", substring = true)   // the count only (the review: no picks in clear)
    }
}
