package hearth.android.feature.chat

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        s.create()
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

    /** The Keystore key gone while the store is here: no typing can help; chat is reset and set up again, never a wipe by surprise. */
    @Test fun aGoneKeyLeadsToTheResetScreen() = runBlocking {
        val base = RelayRig.need()
        val me = "cat-$run@example.com"
        val marks = MemMarksA()
        fun session() = ChatSession(RelayRig.context, "example.com", addressOf = { me }, http = { RelayRig.http(me) }, marks = marks, apiBase = base, liveUrl = "ws://127.0.0.1:1/api/live")
        val s = session()
        cleanups.add { s.close(); ChatFiles.erase(RelayRig.context, "example.com", me) }
        s.start(); waitPhase(s) { it is ChatPhase.Setup }
        s.create()
        assertEquals(ChatPhase.Ready, waitPhase(s) { it == ChatPhase.Ready })
        assertTrue(ChatFiles.keyFile(RelayRig.context, "example.com", me).exists())
        s.close()
        // the phone's Keystore key (and so the wrapped key) is gone: the next start cannot open the store
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ChatFiles.keyAlias("example.com", me))
        val s2 = session()
        cleanups.add { s2.close() }
        s2.start()
        assertEquals(ChatPhase.Reset, waitPhase(s2) { it == ChatPhase.Reset })
        assertFalse("the store is erased", ChatFiles.store(RelayRig.context, "example.com", me).exists())
        assertFalse("and the wrapped key", ChatFiles.keyFile(RelayRig.context, "example.com", me).exists())
        // the one button leads straight to the one-button setup
        s2.acceptReset()
        assertTrue(waitPhase(s2) { it is ChatPhase.Setup } is ChatPhase.Setup)
    }
}
