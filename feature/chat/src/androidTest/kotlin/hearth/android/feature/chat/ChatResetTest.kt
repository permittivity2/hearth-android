package hearth.android.feature.chat

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import hearth.android.core.ui.HearthTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore

/**
 * Chat's reset and first use on the emulator, with the real core and Keystore against the relay stub: the realm's `reset_epoch`
 * (hearthd 0.147.0) is simulated by [EpochRealm], which adds it to every answer and refuses a device-add whose
 * `setup_epoch` is not the current one, exactly as the server report describes.
 */
class EpochRealm(@Volatile var epoch: Int = 1) {
    @Volatile var identity404 = false
    @Volatile var changes409 = false
    val adds = mutableListOf<String>()
    private fun reply(r: okhttp3.Request, code: Int, body: String): Response =
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("test").body(body.toResponseBody(null)).build()

    fun client(address: String): OkHttpClient = OkHttpClient.Builder().addInterceptor { c ->
        val r = c.request(); val path = r.url.encodedPath
        if (changes409 && path.endsWith("/changes")) return@addInterceptor reply(r, 409, """{"error":"Chat has been reset. Set it up again.","code":"chat_reset_required","reset_epoch":$epoch}""")
        if (r.method == "POST" && path.endsWith("/devices")) {
            val b = RelayRig.bodyOf(r); adds.add(b)
            if (!b.contains("\"setup_epoch\":$epoch")) return@addInterceptor reply(r, 409, """{"error":"${ResetWords.OUT_OF_DATE}","code":"chat_reset_required","reset_epoch":$epoch}""")
        }
        if (identity404 && r.method == "GET" && path.contains("/identity/")) return@addInterceptor reply(r, 404, """{"error":"no such identity","reset_epoch":$epoch}""")
        val res = c.proceed(r.newBuilder().header("Authorization", "Bearer $address").build())
        val text = res.body.string()
        val out = if (res.isSuccessful && text.startsWith("{")) (if (text.trim() == "{}") """{"reset_epoch":$epoch}""" else """{"reset_epoch":$epoch,""" + text.trimStart().substring(1)) else text
        res.newBuilder().body(out.toResponseBody(res.body.contentType())).build()
    }.build()
}

@RunWith(AndroidJUnit4::class)
class ChatResetTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val run = "s" + System.nanoTime()
    private val cleanups = mutableListOf<() -> Unit>()
    @After fun cleanup() { cleanups.forEach { runCatching(it) } }
    private fun waitTag(tag: String, ms: Long = 30_000) = compose.waitForTag(tag, ms)

    private fun session(base: String, address: String, realm: EpochRealm, marks: MemMarksA = MemMarksA()): ChatSession {
        val s = ChatSession(RelayRig.context, "example.com", addressOf = { address }, http = { realm.client(address) }, marks = marks, apiBase = base, liveUrl = "ws://127.0.0.1:1/api/live")
        cleanups.add { s.close(); ChatFiles.erase(RelayRig.context, "example.com", address) }
        return s
    }
    private suspend fun waitPhase(s: ChatSession, ms: Long = 30_000, ok: (ChatPhase) -> Boolean): ChatPhase {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { val p = s.phase.value; if (ok(p)) return p; delay(100) }
        return s.phase.value
    }
    private fun keyExists(address: String) = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(ChatFiles.keyAlias("example.com", address))

    @Test fun setupSendsTheEpochAndRecordsItNextToTheStore() = runBlocking {
        val base = RelayRig.need(); val me = "e1-$run@example.com"; val realm = EpochRealm(3); val marks = MemMarksA()
        val s = session(base, me, realm, marks)
        s.start(); waitPhase(s) { it is ChatPhase.Setup }
        s.create()
        assertEquals(1, realm.adds.size)
        assertTrue(realm.adds[0], realm.adds[0].contains("\"setup_epoch\":3"))
        assertEquals(3, marks.epoch("example.com"))
        assertEquals(ChatPhase.Ready, s.phase.value)
    }

    @Test fun aNewerEpochWipesTheStoreAndTheDeviceKeyAndShowsTheResetScreen() {
        val base = RelayRig.need(); val me = "e2-$run@example.com"; val realm = EpochRealm(1); val marks = MemMarksA()
        val s = session(base, me, realm, marks)
        compose.setContent { HearthTheme { ChatRoot(s) } }
        compose.runSetup()
        waitTag("chat-new")
        val store = ChatFiles.store(RelayRig.context, "example.com", me)
        assertTrue(store.exists()); assertTrue("the Keystore key exists", keyExists(me)); assertEquals(1, marks.epoch("example.com"))
        // the server resets (epoch 2): the next answer the phone sees says so
        realm.epoch = 2
        runBlocking { runCatching { s.engine!!.sync() } }
        waitTag("chat-reset")
        compose.onNodeWithTag("reset-body").assertTextContains("Chat has been reset. Set it up again.")
        compose.onNodeWithTag("reset-go").assertTextContains("Set up chat")
        assertFalse("the store file is gone", store.exists())
        assertFalse("the device's own Keystore key is gone", keyExists(me))
        assertFalse("its wrapped key file too", ChatFiles.keyFile(RelayRig.context, "example.com", me).exists())
        assertNull(marks.epoch("example.com")); assertNull(marks.device("example.com")); assertTrue(marks.resetPending("example.com"))
        // Set up chat: straight to the one-button setup, and it works under the new epoch
        compose.onNodeWithTag("reset-go").performClick()
        waitTag("chat-setup")
        assertFalse(marks.resetPending("example.com"))
        compose.runSetup()   // the test realm still holds the first identity: the box about another device is ticked
        waitTag("chat-new")
        assertEquals(2, marks.epoch("example.com"))
        assertTrue(realm.adds.last().contains("\"setup_epoch\":2"))
    }

    @Test fun aChatResetRequiredAnswerResetsToo() = runBlocking {
        val base = RelayRig.need(); val me = "e3-$run@example.com"; val realm = EpochRealm(1); val marks = MemMarksA()
        val s = session(base, me, realm, marks)
        s.start(); waitPhase(s) { it is ChatPhase.Setup }
        s.create()
        assertEquals(ChatPhase.Ready, s.phase.value)
        realm.changes409 = true
        runCatching { s.engine!!.sync() }
        assertEquals(ChatPhase.Reset, waitPhase(s) { it == ChatPhase.Reset })
        assertFalse(ChatFiles.store(RelayRig.context, "example.com", me).exists()); assertFalse(keyExists(me))
    }

    @Test fun anAccountTheServerHasNoIdentityForIsResetAfterTheOpen() = runBlocking {
        val base = RelayRig.need(); val me = "e4-$run@example.com"; val realm = EpochRealm(1); val marks = MemMarksA()
        val s = session(base, me, realm, marks)
        s.start(); waitPhase(s) { it is ChatPhase.Setup }
        s.create()
        s.onBackground()
        delay(500)
        realm.identity404 = true
        s.onForeground()
        assertEquals(ChatPhase.Reset, waitPhase(s) { it == ChatPhase.Reset })
        assertFalse(ChatFiles.store(RelayRig.context, "example.com", me).exists()); assertFalse(keyExists(me))
    }

    @Test fun aStoreFromBeforeTheStrictReleaseRecordsNoEpochAndIsReset() = runBlocking {
        val base = RelayRig.need(); val me = "e5-$run@example.com"; val realm = EpochRealm(1)
        val first = session(base, me, realm)
        first.start(); waitPhase(first) { it is ChatPhase.Setup }
        first.create()
        first.close()
        // the same files, marks that hold no epoch (what the 0.17.x app left): the old format
        val old = session(base, me, realm, MemMarksA())
        old.start()
        assertEquals(ChatPhase.Reset, waitPhase(old) { it == ChatPhase.Reset })
        assertFalse(ChatFiles.store(RelayRig.context, "example.com", me).exists())
    }

    @Test fun aResetFoundInTheBackgroundShowsWhenTheAppOpensAndSurvivesARestart() = runBlocking {
        val base = RelayRig.need(); val me = "e6-$run@example.com"; val realm = EpochRealm(1); val marks = MemMarksA()
        val s = session(base, me, realm, marks)
        s.start(); waitPhase(s) { it is ChatPhase.Setup }
        s.create()
        s.close()
        marks.setResetPending("example.com", true)   // what the 15-minute check does: it only marks
        val next = session(base, me, realm, marks)
        next.start()
        assertEquals(ChatPhase.Reset, waitPhase(next) { it == ChatPhase.Reset })
        assertFalse(ChatFiles.store(RelayRig.context, "example.com", me).exists()); assertFalse(keyExists(me))
        next.close()
        val third = session(base, me, realm, marks)
        third.start()
        assertEquals("still the reset screen until the person taps", ChatPhase.Reset, waitPhase(third) { it == ChatPhase.Reset })
        third.acceptReset()
        assertTrue(waitPhase(third) { it is ChatPhase.Setup } is ChatPhase.Setup)
    }

    @Test fun firstUseIsOneSentenceAndOneButtonAndReopensWithNoTyping() {
        val base = RelayRig.need(); val me = "e8-$run@example.com"; val realm = EpochRealm(1); val marks = MemMarksA()
        val s = session(base, me, realm, marks)
        val current = androidx.compose.runtime.mutableStateOf(s)
        compose.setContent { HearthTheme { ChatRoot(current.value) } }
        waitTag("chat-setup")
        compose.onNodeWithTag("setup-title").assertTextContains("Private chat")
        compose.onNodeWithTag("setup-sentence").assertTextContains("Only the people in a chat can read it. Not even example.com.")
        assertEquals("nothing to type: no text field on the screen", 0, compose.onAllNodes(androidx.compose.ui.test.hasSetTextAction()).fetchSemanticsNodes().size)
        compose.runSetup()
        waitTag("chat-new")
        assertTrue(ChatFiles.keyFile(RelayRig.context, "example.com", me).exists())
        assertTrue(keyExists(me))
        // the process dies (a new session over the same files): chat opens by itself, no typing, no lock screen
        s.close()
        val s2 = session(base, me, realm, marks)
        current.value = s2
        waitTag("chat-new")
        assertEquals(0, compose.onAllNodesWithTag("chat-setup").fetchSemanticsNodes().size)
        assertEquals(ChatPhase.Ready, s2.phase.value)
    }

    @Test fun backgroundAndBackAreInvisible() = runBlocking {
        val base = RelayRig.need(); val me = "e9-$run@example.com"; val realm = EpochRealm(1)
        val s = session(base, me, realm)
        s.start(); waitPhase(s) { it is ChatPhase.Setup }
        s.create()
        assertEquals(ChatPhase.Ready, s.phase.value)
        s.onBackground()
        waitPhase(s) { it == ChatPhase.Loading }
        assertFalse("the store is closed in memory", s.engine!!.info().open)
        s.onForeground()
        assertEquals("open again with no typing", ChatPhase.Ready, waitPhase(s) { it == ChatPhase.Ready })
        assertTrue(s.engine!!.info().open)
    }

    @Test fun startAgainMakesANewDevice() = runBlocking {
        val base = RelayRig.need(); val me = "e10-$run@example.com"; val realm = EpochRealm(1); val marks = MemMarksA()
        val s = session(base, me, realm, marks)
        s.start(); waitPhase(s) { it is ChatPhase.Setup }
        s.create()
        val first = marks.device("example.com")
        s.startAgain()
        assertEquals(ChatPhase.Ready, waitPhase(s) { it == ChatPhase.Ready })
        assertTrue("a new device id", marks.device("example.com") != null && marks.device("example.com") != first)
    }
}
