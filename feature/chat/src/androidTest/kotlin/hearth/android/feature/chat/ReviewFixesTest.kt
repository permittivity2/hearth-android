package hearth.android.feature.chat

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.silverliningsllc.hearth.chat.core.ChatException
import com.silverliningsllc.hearth.chat.core.Passcode
import com.silverliningsllc.hearth.chat.core.UnlockWindow
import hearth.android.core.ui.HearthTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore

/** The fixes of the independent review (tracker 2026-12-31_infra_fable-reviews, fable-4), on the emulator with the real core. */
@RunWith(AndroidJUnit4::class)
class ReviewFixesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val run = "f" + System.nanoTime()
    private val cleanups = mutableListOf<() -> Unit>()
    @After fun cleanup() { cleanups.forEach { runCatching(it) } }

    private suspend fun waitPhase(s: ChatSession, ms: Long = 30_000, ok: (ChatPhase) -> Boolean): ChatPhase {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { val p = s.phase.value; if (ok(p)) return p; delay(100) }
        return s.phase.value
    }

    /** (2) The animal passcode: only the count shows and is spoken; "Show my picks" (off by default) shows the order. */
    @Test fun theAnimalPicksAreHiddenUnlessAsked() {
        val picks = mutableStateListOf<String>()
        compose.setContent { HearthTheme { AnimalGrid(picks, 10, "Pick your animals") } }
        for (a in listOf("owl", "frog", "lion")) compose.onNodeWithTag("animal-$a").performClick()
        compose.onNodeWithTag("animal-picks").assertTextContains("3 of", substring = true)
        val line = compose.onNodeWithTag("animal-picks").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)!!.joinToString { it.text }
        assertFalse("no animal named while hidden: $line", line.contains("Owl") || line.contains("Frog") || line.contains("Lion"))
        assertNull("TalkBack hears no pick state", compose.onNodeWithTag("animal-owl").fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        compose.onNodeWithTag("show-picks").performClick()
        compose.onNodeWithTag("animal-picks").assertTextContains("1. Owl", substring = true)
        assertEquals("picked, number 1", compose.onNodeWithTag("animal-owl").fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
    }

    /** (3) An identity check that fails (not a 404) blocks the setup instead of offering a silent new identity. */
    @Test fun anUnansweredIdentityCheckBlocksSetup() = runBlocking {
        val base = RelayRig.need()
        val me = "ann-$run@example.com"
        var outage = true
        val s = ChatSession(RelayRig.context, "example.com", addressOf = { me }, http = { RelayRig.http(me) { r -> if (outage && r.url.encodedPath.contains("/identity/")) 503 else null } },
            marks = MemMarksA(), apiBase = base, liveUrl = "ws://127.0.0.1:1/api/live")
        cleanups.add { s.close(); ChatFiles.erase(RelayRig.context, "example.com", me) }
        s.start()
        val p = waitPhase(s) { it !is ChatPhase.Loading }
        assertTrue("blocked: $p", p is ChatPhase.Failed && p.message.startsWith("Could not check whether chat is already set up"))
        outage = false
        s.start()
        assertEquals(ChatPhase.Setup(false), waitPhase(s) { it is ChatPhase.Setup })
        assertEquals("Android phone", s.defaultLabel)
    }

    /** (4) Forget while the relay cannot be reached: erased here, the removal kept and sent at the next start. */
    @Test fun forgetOfflineIsSentLater() = runBlocking {
        val base = RelayRig.need()
        val me = "bob-$run@example.com"
        var down = false
        val marks = MemMarksA()
        val s = ChatSession(RelayRig.context, "example.com", addressOf = { me }, http = { RelayRig.http(me) { r -> if (down && r.method == "DELETE") 503 else null } },
            marks = marks, apiBase = base, liveUrl = "ws://127.0.0.1:1/api/live")
        cleanups.add { s.close(); ChatFiles.erase(RelayRig.context, "example.com", me) }
        s.start(); waitPhase(s) { it is ChatPhase.Setup }
        s.create(Passcode.Pin("402917"), UnlockWindow.EVERY_OPEN, 0u, "test")
        val id = marks.device("example.com")!!
        down = true
        assertFalse("the relay did not confirm", s.forget())
        assertFalse("the store is gone here", ChatFiles.store(RelayRig.context, "example.com", me).exists())
        assertEquals(setOf(id), marks.pendingRemovals("example.com"))
        assertTrue(s.flash.value!!.contains("could not be reached"))
        down = false
        s.start()
        val end = System.currentTimeMillis() + 20_000
        while (marks.pendingRemovals("example.com").isNotEmpty() && System.currentTimeMillis() < end) delay(100)
        assertTrue("sent at the next start", marks.pendingRemovals("example.com").isEmpty())
        val devices = HttpChatTransport(RelayRig.http(me), base).call("GET", "/devices")
        assertTrue("revoked on the relay: $devices", Regex("\"device_id\":\"$id\"[^}]*\"revoked_at\":\"").containsMatchIn(devices))
    }

    /** (6) The Keystore key gone while the store is here: said plainly, no attempt counted, never a wipe. */
    @Test fun aGoneKeyIsSaidAndNeverCounted() = runBlocking {
        val base = RelayRig.need()
        val d = Dev("cat-$run@example.com", base, run).also { cleanups.add { it.cleanup() } }
        val pin = Passcode.Pin("402917")
        d.engine.create(pin, UnlockWindow.EVERY_OPEN, 5u)
        d.engine.lockSoft()
        assertTrue("the marker was written when the key was made", d.marker.exists())
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(d.alias)
        assertTrue(d.secret.isGone())
        repeat(7) {
            val e = runCatching { d.engine.unlock(pin) }.exceptionOrNull()
            assertTrue("Platform(key gone): $e", e is ChatException.Platform && e.reason.contains(KeystoreSecret.KEY_GONE))
        }
        val st = d.engine.info()
        assertTrue("the store is still there (no wipe)", st.exists)
        assertEquals("no attempt counted", 0u, st.status!!.failed)
        assertFalse("no new key was made", KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(d.alias))
    }
}
