package hearth.android.feature.chat

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.silverliningsllc.hearth.chat.core.UnlockWindow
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore

/**
 * Chat release 1 on the emulator, with the real core and Keystore against the relay stub: the realm's `reset_epoch`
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
class StrictResetTest {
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
        s.create(TW.words(1), UnlockWindow.EVERY_OPEN, 0u, "test")
        assertEquals(1, realm.adds.size)
        assertTrue(realm.adds[0], realm.adds[0].contains("\"setup_epoch\":3"))
        assertEquals(3, marks.epoch("example.com"))
        assertTrue(s.welcome.value)
        assertEquals(ChatPhase.Ready, s.phase.value)
    }

    @Test fun aNewerEpochWipesTheStoreAndTheDeviceKeyAndShowsTheResetScreen() {
        val base = RelayRig.need(); val me = "e2-$run@example.com"; val realm = EpochRealm(1); val marks = MemMarksA()
        val s = session(base, me, realm, marks)
        compose.setContent { HearthTheme { ChatRoot(s) } }
        waitTag("chat-setup")
        val words = compose.runStrictSetup()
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
        assertFalse("its marker too", ChatFiles.keyMarker(RelayRig.context, "example.com", me).exists())
        assertNull(marks.epoch("example.com")); assertNull(marks.device("example.com")); assertTrue(marks.resetPending("example.com"))
        // Set up chat: into the strict setup, and it works under the new epoch
        compose.onNodeWithTag("reset-go").performClick()
        waitTag("chat-setup")
        assertFalse(marks.resetPending("example.com"))
        val again = compose.runStrictSetup()
        assertTrue("new words, not the old ones", again != words)
        waitTag("chat-new")
        assertEquals(2, marks.epoch("example.com"))
        assertTrue(realm.adds.last().contains("\"setup_epoch\":2"))
    }

    @Test fun aChatResetRequiredAnswerResetsToo() = runBlocking {
        val base = RelayRig.need(); val me = "e3-$run@example.com"; val realm = EpochRealm(1); val marks = MemMarksA()
        val s = session(base, me, realm, marks)
        s.start(); waitPhase(s) { it is ChatPhase.Setup }
        s.create(TW.words(1), UnlockWindow.EVERY_OPEN, 0u, "t")
        assertEquals(ChatPhase.Ready, s.phase.value)
        realm.changes409 = true
        runCatching { s.engine!!.sync() }
        assertEquals(ChatPhase.Reset, waitPhase(s) { it == ChatPhase.Reset })
        assertFalse(ChatFiles.store(RelayRig.context, "example.com", me).exists()); assertFalse(keyExists(me))
    }

    @Test fun anAccountTheServerHasNoIdentityForIsResetAfterTheUnlock() = runBlocking {
        val base = RelayRig.need(); val me = "e4-$run@example.com"; val realm = EpochRealm(1); val marks = MemMarksA()
        val s = session(base, me, realm, marks)
        s.start(); waitPhase(s) { it is ChatPhase.Setup }
        s.create(TW.words(1), UnlockWindow.EVERY_OPEN, 0u, "t")
        s.lockNow()
        realm.identity404 = true
        runCatching { s.unlock(TW.words(1)) }
        assertEquals(ChatPhase.Reset, waitPhase(s) { it == ChatPhase.Reset })
        assertFalse(ChatFiles.store(RelayRig.context, "example.com", me).exists()); assertFalse(keyExists(me))
    }

    @Test fun aStoreFromBeforeTheStrictReleaseRecordsNoEpochAndIsReset() = runBlocking {
        val base = RelayRig.need(); val me = "e5-$run@example.com"; val realm = EpochRealm(1)
        val first = session(base, me, realm)
        first.start(); waitPhase(first) { it is ChatPhase.Setup }
        first.create(TW.words(1), UnlockWindow.EVERY_OPEN, 0u, "t")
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
        s.create(TW.words(1), UnlockWindow.EVERY_OPEN, 0u, "t")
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

    @Test fun theTwoButtonsAskTheSystemForTheWordsAndTheSheet() {
        val base = RelayRig.need(); val me = "e7-$run@example.com"; val realm = EpochRealm(1)
        val s = session(base, me, realm)
        var saved: Pair<String, String>? = null; var printed: RecoverySheetData? = null
        val fake = object : RecoveryActions {
            override suspend fun save(activity: android.app.Activity, address: String, line: String): SaveResult { saved = address to line; return SaveResult.SAVED }
            override fun print(activity: android.app.Activity, sheet: RecoverySheetData) { printed = sheet }
        }
        compose.setContent { HearthTheme { CompositionLocalProvider(LocalRecoveryActions provides fake) { ChatRoot(s) } } }
        waitTag("chat-setup")
        val words = compose.shownWords()
        compose.onNodeWithTag("save-words").performScrollTo().performClick()
        compose.waitUntil(10_000) { saved != null }
        assertEquals(me to words, saved)
        waitTag("save-said"); compose.onNodeWithTag("save-said").assertTextContains("Saved.", substring = true)
        compose.onNodeWithTag("print-sheet").performScrollTo().performClick()
        compose.waitUntil(10_000) { printed != null }
        val sheet = printed!!
        assertEquals("Hearth chat recovery sheet", sheet.title)
        assertEquals(words.split(" "), sheet.words)
        assertEquals("hearth-words:v1:" + words.replace(" ", "-"), sheet.qrPayload)
        assertTrue(sheet.madeOn, sheet.madeOn.contains(me) && sheet.madeOn.startsWith("Made on "))
        // the words are never put anywhere else by the screen: no "save as a note", no share to a chat app
        assertEquals(0, compose.onAllNodesWithText("Save as a note").fetchSemanticsNodes().size)
    }

    @Test fun thePrintedSheetHoldsTheWordsAndAQrThatReadsBackAsThePayload() {
        val words = TW.text(7).split(" ")
        val sheet = CoreFacts.sheet(words, "ann@example.com", "2026-12-31")
        assertEquals("hearth-words:v1:" + words.joinToString("-"), sheet.qrPayload)
        val bmp = Bitmap.createBitmap(595, 842, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.WHITE) }
        SheetDraw.draw(Canvas(bmp), 595f, sheet)
        val px = IntArray(bmp.width * bmp.height); bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val read = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(bmp.width, bmp.height, px))))
        assertEquals("the QR on the sheet reads back as exactly the payload", sheet.qrPayload, read.text)
        // and the PDF a share or print service gets is a real PDF
        val pdf = SheetDraw.pdfBytes(sheet)
        assertEquals("%PDF", String(pdf, 0, 4)); assertTrue(pdf.size > 1000)
        // the payload scans back into the same words through the core
        assertEquals(words, com.silverliningsllc.hearth.chat.core.parseRecoveryQr(read.text))
    }

    @Test fun savingWithNoPasswordManagerCopiesTheWordsMarkedSensitiveAndSaysSo() {
        var result: SaveResult? = null
        compose.setContent { HearthTheme { } }
        compose.runOnIdle { }
        runBlocking { result = SystemRecoveryActions.save(compose.activity, "ann@example.com", TW.text(3)) }
        // on an emulator without a provider: COPIED; with one: SAVED or CANCELLED. Never a crash, never a note.
        assertNotNull(result)
        if (result == SaveResult.COPIED) {
            var clip: String? = null
            compose.activity.runOnUiThread {
                val cm = compose.activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clip = cm.primaryClip?.getItemAt(0)?.text?.toString()
                if (android.os.Build.VERSION.SDK_INT >= 33) assertTrue(cm.primaryClipDescription?.extras?.getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE) == true)
                cm.clearPrimaryClip()
            }
            compose.waitUntil(5_000) { clip != null }
            assertEquals(TW.text(3), clip)
        }
        println("save result on this emulator: $result")
    }
}
