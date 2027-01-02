package hearth.android.app.entry

import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.down
import androidx.compose.ui.test.up
import androidx.compose.ui.test.center
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import hearth.android.app.lock.AppLock
import hearth.android.app.lock.LockPolicy
import hearth.android.app.work.MailNotifier
import hearth.android.core.api.MailHeader
import hearth.android.core.ui.HearthTheme
import hearth.android.feature.mail.NewMessage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** A clock the tests move by hand. */
class TestClock(var wall: Long = 1_000_000_000_000L, var elapsed: Long = 50_000L, var boot: Int = 3) : EntryClock {
    override fun wall() = wall
    override fun elapsed() = elapsed
    override fun boot() = boot
    fun pass(ms: Long) { wall += ms; elapsed += ms }
}

/** Preferences in memory, so a test never touches the app's real Entry Code. */
class MemPrefs : SharedPreferences {
    val map = java.util.concurrent.ConcurrentHashMap<String, Any>()
    override fun getAll(): MutableMap<String, *> = map
    override fun getString(key: String, defValue: String?) = map[key] as String? ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
    override fun getInt(key: String, defValue: Int) = map[key] as Int? ?: defValue
    override fun getLong(key: String, defValue: Long) = map[key] as Long? ?: defValue
    override fun getFloat(key: String, defValue: Float) = map[key] as Float? ?: defValue
    override fun getBoolean(key: String, defValue: Boolean) = map[key] as Boolean? ?: defValue
    override fun contains(key: String) = map.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val pending = mutableMapOf<String, Any?>()
        override fun putString(key: String, value: String?) = apply { pending[key] = value }
        override fun putStringSet(key: String, values: MutableSet<String>?) = apply { pending[key] = values }
        override fun putInt(key: String, value: Int) = apply { pending[key] = value }
        override fun putLong(key: String, value: Long) = apply { pending[key] = value }
        override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
        override fun remove(key: String) = apply { pending[key] = null }
        override fun clear() = apply { map.clear() }
        override fun commit(): Boolean { apply(); return true }
        override fun apply() { pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v } }
    }
}

/** The Entry Code on the emulator: the screens, the wait, the timeout, the hidden lock, the forgot-it path, the recents flag, the notifications. */
@RunWith(AndroidJUnit4::class)
class EntryCodeFlowTest {
    @get:Rule val compose = createComposeRule()
    private val clock = TestClock()
    private val vault = EntryVault(MemPrefs(), clock)
    private val context: Context = ApplicationProvider.getApplicationContext()

    @After fun cleanup() {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.cancelAll()
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        val dir = File(context.getExternalFilesDir(null), "entry-shots").also { it.mkdirs() }
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun wait(tag: String, ms: Long = 10_000) = compose.waitUntil(ms) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun gone(tag: String, ms: Long = 10_000) = compose.waitUntil(ms) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty() }

    private fun pick(vararg names: String) { names.forEach { compose.onNodeWithTag("pic-$it").performScrollTo().performClick() } }

    // ---- setting a code of each kind ------------------------------------------------------------------------------------

    private fun setup(onSave: (EntryKind, String, List<String>) -> Unit) = compose.setContent { HearthTheme { EntrySetup("Entry Code", "Choose the code that will open this app. Nothing else will.", onSave, onCancel = {}) } }

    @Test fun setACodeOfCharacters() {
        var saved: Triple<EntryKind, String, List<String>>? = null
        setup { k, t, p -> saved = Triple(k, t, p) }
        compose.onNodeWithTag("entry-next").performClick()
        compose.onNodeWithTag("entry-error").assertTextContains("at least 4", substring = true)
        compose.onNodeWithTag("entry-text").performTextInput("blue42")
        shot("01-setup-characters")
        compose.onNodeWithTag("entry-next").performClick()
        compose.onNodeWithTag("again-text").performTextInput("blue43")
        compose.onNodeWithTag("entry-save").performClick()
        compose.onNodeWithTag("entry-error").assertTextContains("not the same", substring = true)
        compose.onNodeWithTag("again-text").performTextInput("2")   // blue432: still not the same
        compose.onNodeWithTag("entry-save").performClick()
        assertNull(saved)
        compose.onNodeWithTag("entry-back").performClick()
        compose.onNodeWithTag("entry-next").performClick()
        compose.onNodeWithTag("again-text").performTextInput("blue42")
        compose.onNodeWithTag("entry-save").performClick()
        assertEquals(Triple(EntryKind.TEXT, "blue42", emptyList<String>()), saved)
    }

    private fun setPictures(kind: EntryKind, picks: Array<String>, shotName: String) {
        var saved: Triple<EntryKind, String, List<String>>? = null
        setup { k, t, p -> saved = Triple(k, t, p) }
        compose.onNodeWithTag("kind-${kind.key}").performClick()
        // three is too few
        pick(*picks.take(3).toTypedArray())
        compose.onNodeWithTag("entry-next").performScrollTo().performClick()
        compose.onNodeWithTag("entry-error").assertTextContains("at least 4", substring = true)
        pick(*picks.drop(3).toTypedArray())
        // the picks show as dots, never as pictures or names, until "Show my picks"
        compose.onNodeWithTag("pick-dots").assertTextEquals("●".repeat(picks.size))
        assertEquals(0, compose.onAllNodesWithTag("pick-names").fetchSemanticsNodes().size)
        compose.onNodeWithTag("show-picks").performScrollTo().performClick()
        compose.onNodeWithTag("pick-names").assertIsDisplayed()
        compose.onNodeWithTag("show-picks").performClick()
        gone("pick-names")
        shot(shotName)
        compose.onNodeWithTag("entry-next").performScrollTo().performClick()
        compose.onNodeWithText("Now the same again.").assertIsDisplayed()
        pick(*picks)
        compose.onNodeWithTag("entry-save").performScrollTo().performClick()
        assertEquals(Triple(kind, "", picks.toList()), saved)
    }

    @Test fun setACodeOfAnimals() = setPictures(EntryKind.ANIMALS, arrayOf("dog", "cat", "frog", "owl"), "02-setup-animals")
    @Test fun setACodeOfCars() = setPictures(EntryKind.CARS, arrayOf("fire-truck", "car", "rocket", "canoe", "tram"), "03-setup-cars")
    @Test fun setACodeOfFoods() = setPictures(EntryKind.FOODS, arrayOf("pizza", "apple", "cake", "corn"), "04-setup-foods")

    @Test fun everyGridHas24SpokenTilesAtLeast48dp() {
        setup { _, _, _ -> }
        for (k in listOf(EntryKind.ANIMALS, EntryKind.CARS, EntryKind.FOODS)) {
            compose.onNodeWithTag("kind-${k.key}").performClick()
            val names = EntryPictures.names(k)
            for (n in names) {
                val node = compose.onNodeWithTag("pic-$n", useUnmergedTree = false).performScrollTo()
                node.assertIsDisplayed()
                // the spoken name is the tile's description
                val desc = node.fetchSemanticsNode().config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription)
                assertEquals(listOf(EntryPictures.label(n)), desc)
                val size = node.fetchSemanticsNode().size
                val min = with(androidx.compose.ui.unit.Density(context)) { 48.dp.roundToPx() }
                assertTrue("$n is ${size.width}x${size.height}px, less than 48 dp ($min px)", size.width >= min && size.height >= min)
            }
        }
    }

    // ---- the gate, the wait, the right code -----------------------------------------------------------------------------------

    private fun gate(opened: () -> Unit = {}, signIn: @androidx.compose.runtime.Composable (() -> Unit, () -> Unit) -> Unit = { _, _ -> }) =
        compose.setContent { HearthTheme { EntryGate(vault, "Hearth", "MailMasker", "mailmasker.org", onOpened = opened, signIn = signIn) } }

    private fun typeAndOpen(text: String) {
        compose.onNodeWithTag("gate-text").performTextInput(text)
        compose.onNodeWithTag("entry-open").performClick()
    }

    @Test fun wrongCodesWaitAndTheRightOneOpens() {
        vault.set(EntryKind.TEXT, "blue42", emptyList())
        var opened = 0
        gate(opened = { opened++ })
        compose.onNodeWithText("MailMasker").assertIsDisplayed()
        shot("05-locked-screen")
        typeAndOpen("nope1"); wait("entry-wrong")
        typeAndOpen("nope2"); compose.waitForIdle()
        typeAndOpen("nope3")
        wait("entry-wait")
        compose.onNodeWithTag("entry-wait").assertTextContains("Try again in 10 min", substring = true)
        shot("06-locked-waiting")
        assertEquals(0, opened)
        // 9 min 40 s later: 20 s to go, the countdown says so, a right code still waits
        clock.pass(9 * 60_000L + 40_000L)
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("entry-wait") and hasText("20 s", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        // the clock set back a day does not give the time back
        clock.wall -= 24 * 3600_000L
        compose.waitForIdle(); Thread.sleep(700)
        compose.onNodeWithTag("entry-wait").assertTextContains("20 s", substring = true)
        clock.pass(21_000)
        wait("gate-text")
        // the fourth wrong try waits an hour
        typeAndOpen("nope4"); wait("entry-wait")
        compose.onNodeWithTag("entry-wait").assertTextContains("1 h", substring = true)
        clock.pass(3600_000L + 1000)
        wait("gate-text")
        typeAndOpen("blue42")
        compose.waitUntil(5_000) { opened == 1 }
        assertEquals(0, vault.failures())
    }

    @Test fun theWaitSurvivesTheApp() {
        vault.set(EntryKind.TEXT, "blue42", emptyList())
        repeat(3) { vault.check(EntryKind.TEXT, "no$it", emptyList()) }
        // a new gate over the same storage (the process was killed) shows the wait at once
        gate()
        wait("entry-wait")
        compose.onNodeWithTag("entry-wait").assertTextContains("Try again in", substring = true)
    }

    @Test fun aPictureCodeOpensTheGate() {
        vault.set(EntryKind.CARS, "", listOf("car", "bus", "train", "ship"))
        var opened = 0
        gate(opened = { opened++ })
        pick("ship", "bus", "train", "car")
        compose.onNodeWithTag("entry-open").performClick()
        compose.onNodeWithTag("entry-wrong").assertIsDisplayed()
        assertEquals(0, opened)
        pick("car", "bus", "train", "ship")
        shot("07-gate-cars")
        compose.onNodeWithTag("entry-open").performClick()
        compose.waitUntil(5_000) { opened == 1 }
    }

    // ---- when it asks ---------------------------------------------------------------------------------------------------------

    @Test fun theTimeoutAsksAgainAndAColdStartAlwaysAsks() {
        vault.set(EntryKind.TEXT, "blue42", emptyList())
        vault.setTimeoutMinutes(90)
        var now = 0L
        val lock = AppLock(LockPolicy { vault.effectiveTimeoutMinutes(15, 40_320) * 60_000L }, enabled = { vault.hasCode() }, clock = { now })
        var opened = 0
        compose.setContent {
            val locked by lock.locked.collectAsState()
            HearthTheme { Box(Modifier.fillMaxSize()) {
                Text("the app", Modifier.testTag("app-content"))
                if (locked) EntryGate(vault, "Hearth", null, null, onOpened = { opened++; lock.unlocked() }, signIn = { _, _ -> })
            } }
        }
        // a cold start: the process has not been opened yet
        compose.runOnUiThread { lock.onForeground() }
        wait("lock-screen")
        typeAndOpen("blue42"); gone("lock-screen")
        // away 89 minutes: kept open; away 90: asks
        compose.runOnUiThread { lock.onBackground(); now += 89 * 60_000L; lock.onForeground() }
        compose.waitForIdle(); assertEquals(0, compose.onAllNodesWithTag("lock-screen").fetchSemanticsNodes().size)
        compose.runOnUiThread { lock.onBackground(); now += 90 * 60_000L; lock.onForeground() }
        wait("lock-screen")
        typeAndOpen("blue42"); gone("lock-screen")
        // the timeout is the person's to change: one minute
        vault.setTimeoutMinutes(1)
        compose.runOnUiThread { lock.onBackground(); now += 61_000L; lock.onForeground() }
        wait("lock-screen")
        assertEquals(2, opened)
        // a new process (a restart or a kill): a fresh lock asks at the first foreground
        val fresh = AppLock(LockPolicy(15 * 60_000L), enabled = { vault.hasCode() }, clock = { now })
        fresh.onForeground()
        assertTrue(fresh.locked.value)
    }

    // ---- the hidden lock ----------------------------------------------------------------------------------------------------

    @Test fun aLongPressOnTheTitleLocksAtOnceAndAShortOneDoesNot() {
        var locks = 0
        compose.setContent {
            HearthTheme {
                androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().hiddenLock(zone = { Rect(0f, 0f, 2000f, 200f) }, onLock = { locks++ }).testTag("root")) {
                    Box(Modifier.size(300.dp, 60.dp).testTag("title")) { Text("Inbox") }
                    androidx.compose.foundation.layout.Spacer(Modifier.size(100.dp))
                    Button(onClick = {}, modifier = Modifier.testTag("below")) { Text("Below the bar") }
                }
            }
        }
        // a tap and a short hold: nothing
        compose.onNodeWithTag("title").performTouchInput { down(center); advanceEventTime(300); up() }
        compose.waitForIdle(); assertEquals(0, locks)
        // a hold of about 0.8 s on the title locks
        compose.onNodeWithTag("title").performTouchInput { down(center); advanceEventTime(1000) }
        compose.waitUntil(5_000) { locks == 1 }
        compose.onNodeWithTag("title").performTouchInput { up() }
        // a long hold outside the zone does not
        compose.onNodeWithTag("below").performTouchInput { down(center); advanceEventTime(1500); up() }
        compose.waitForIdle(); assertEquals(1, locks)
        // a hold that wanders off does not
        compose.onNodeWithTag("title").performTouchInput { down(center); moveBy(androidx.compose.ui.geometry.Offset(150f, 0f)); advanceEventTime(1200); up() }
        compose.waitForIdle(); assertEquals(1, locks)
    }

    @Test fun theHiddenLockMakesTheGateAskWhateverTheTime() {
        vault.set(EntryKind.TEXT, "blue42", emptyList())
        var now = 0L
        val lock = AppLock(LockPolicy(15 * 60_000L), enabled = { vault.hasCode() }, clock = { now })
        compose.setContent {
            val locked by lock.locked.collectAsState()
            HearthTheme { Box(Modifier.fillMaxSize().hiddenLock(zone = { Rect(0f, 0f, 2000f, 400f) }, onLock = { lock.lockNow() })) {
                Text("the app", Modifier.testTag("app-content").size(200.dp, 100.dp))
                if (locked) EntryGate(vault, "Hearth", null, null, onOpened = { lock.unlocked() }, signIn = { _, _ -> })
            } }
        }
        compose.runOnUiThread { lock.onForeground() }; wait("lock-screen"); typeAndOpen("blue42"); gone("lock-screen")
        compose.onNodeWithTag("app-content").performTouchInput { down(center); advanceEventTime(1000) }
        wait("lock-screen")
        compose.onNodeWithTag("app-content").performTouchInput { up() }
    }

    @Test fun theOfferAsksOnceAndNotNowIsAnAnswer() {
        var set = 0; var later = 0
        compose.setContent { HearthTheme { EntryOffer(oldLockWasOn = true, onSet = { set++ }, onNotNow = { later++ }) } }
        compose.onNodeWithText("The fingerprint and face lock is gone", substring = true).assertIsDisplayed()
        shot("00-offer")
        compose.onNodeWithTag("offer-later").performClick(); assertEquals(1, later)
        compose.onNodeWithTag("offer-set").performClick(); assertEquals(1, set)
    }

    // ---- forgot it ----------------------------------------------------------------------------------------------------------

    @Test fun forgotItSignsInAgainAndChoosesANewCode() {
        vault.set(EntryKind.TEXT, "blue42", emptyList())
        var opened = 0; var signIns = 0
        gate(opened = { opened++ }, signIn = { onDone, onCancel ->
            signIns++
            Box(Modifier.fillMaxSize()) {
                Text("mock sign-in page", Modifier.testTag("mock-signin"))
                Button(onClick = onDone, modifier = Modifier.testTag("mock-done")) { Text("Password and second factor entered") }
                Button(onClick = onCancel, modifier = Modifier.testTag("mock-cancel")) { Text("Cancel") }
            }
        })
        compose.onNodeWithTag("entry-forgot").performClick()
        compose.onNodeWithText("Nothing is lost", substring = true).assertIsDisplayed()
        shot("08-forgot-it")
        // until signed in again, only the code screen: the app is not open
        assertEquals(0, opened)
        compose.onNodeWithTag("forgot-signin").performClick()
        wait("mock-signin")
        compose.onNodeWithTag("mock-cancel").performClick()
        wait("forgot-signin")
        compose.onNodeWithTag("forgot-signin").performClick()
        wait("mock-done"); compose.onNodeWithTag("mock-done").performClick()
        // signed in: choose a NEW code (of another kind, to show it is free to)
        compose.onNodeWithText("Choose a new Entry Code").assertIsDisplayed()
        assertEquals(0, opened)
        compose.onNodeWithTag("kind-foods").performClick()
        pick("pizza", "apple", "cake", "corn")
        compose.onNodeWithTag("entry-next").performScrollTo().performClick()
        pick("pizza", "apple", "cake", "corn")
        compose.onNodeWithTag("entry-save").performScrollTo().performClick()
        compose.waitUntil(5_000) { opened == 1 }
        assertEquals(2, signIns)
        // the old code is gone, the new one is the code, and the wrong-try count started over
        assertEquals(EntryKind.FOODS, vault.kind())
        assertEquals(0, vault.failures())
        assertEquals(EntryResult.Opened, vault.check(EntryKind.FOODS, "", listOf("pizza", "apple", "cake", "corn")))
    }

    @Test fun theKindChooserIsAnEvenTwoByTwo() {
        setup { _, _, _ -> }
        val r = EntryKind.entries.map { compose.onNodeWithTag("kind-${it.key}").fetchSemanticsNode().boundsInRoot }
        val w = r.map { it.width }; val h = r.map { it.height }
        assertTrue("four equal widths (within a pixel): $w", w.max() - w.min() <= 1.5f)
        assertTrue("four equal heights: $h", h.max() - h.min() <= 1.5f)
        assertEquals("two rows", 2, r.map { Math.round(it.top) }.toSet().size)
        assertEquals("two columns", 2, r.map { Math.round(it.left) }.toSet().size)
        assertEquals(listOf("Characters", "Animals", "Cars and things that go", "Foods"), EntryKind.entries.map { it.label })
    }

    @Test fun forgotItAsksTheSuiteForThePasswordAgainAndAnIgnoringSuiteStillWorks() {
        val suite = hearth.android.core.api.Suite.of("example.com")
        val oauth = hearth.android.core.auth.OAuthMetadata(issuer = "https://login.example.com", authorizationEndpoint = "https://login.example.com/oauth/authorize", tokenEndpoint = "https://login.example.com/oauth/token")
        val plain = hearth.android.core.auth.AuthFlow.buildRequest(suite, oauth, "client1", "com.x:/cb", "ann@example.com").toUri()
        assertNull("an ordinary sign-in sends no prompt", plain.getQueryParameter("prompt"))
        val forced = hearth.android.core.auth.AuthFlow.buildRequest(suite, oauth, "client1", "com.x:/cb", "ann@example.com", forceLogin = true).toUri()
        assertEquals("login", forced.getQueryParameter("prompt"))
        // everything else is the same request (PKCE, the resource, the hint): a suite that ignores `prompt` sees an ordinary one
        assertEquals(plain.getQueryParameter("code_challenge_method"), forced.getQueryParameter("code_challenge_method"))
        assertEquals("S256", forced.getQueryParameter("code_challenge_method"))
        assertEquals(plain.getQueryParameter("resource"), forced.getQueryParameter("resource"))
        assertEquals("ann@example.com", forced.getQueryParameter("login_hint"))
    }

    // ---- Settings ---------------------------------------------------------------------------------------------------------------

    @Test fun settingsShowsTheSwitchTheTimeoutAndTheHiddenLockSentence() {
        compose.setContent { HearthTheme { EntryCodeScreen(vault, 15, 40_320, onBack = {}, onChanged = {}) } }
        compose.onNodeWithText("Press and hold the name at the top to lock the app at once.").assertIsDisplayed()
        // off: turn it on, make a code
        compose.onNodeWithTag("entry-switch").performClick()
        compose.onNodeWithTag("entry-text").performTextInput("blue42"); compose.onNodeWithTag("entry-next").performClick()
        compose.onNodeWithTag("again-text").performTextInput("blue42"); compose.onNodeWithTag("entry-save").performClick()
        wait("timeout-input")
        assertTrue(vault.hasCode())
        shot("09-settings-entry-code")
        // the timeout: a preset, then typed units, then above the maximum
        compose.onNodeWithTag("timeout-60").performScrollTo().performClick()
        compose.onNodeWithTag("timeout-current").assertTextContains("1 h", substring = true)
        assertEquals(60, vault.timeoutMinutes())
        compose.onNodeWithTag("timeout-input").performScrollTo().performTextInput("2d4h5m"); compose.onNodeWithTag("timeout-set").performClick()
        assertEquals(2L * 1440 + 4 * 60 + 5, vault.timeoutMinutes())
        compose.onNodeWithTag("timeout-input").performTextInput("5w"); compose.onNodeWithTag("timeout-set").performClick()
        compose.onNodeWithText("That is too long. The most is 4 weeks.").assertIsDisplayed()
        assertEquals(2L * 1440 + 4 * 60 + 5, vault.timeoutMinutes())
        // off asks for the code
        compose.onNodeWithTag("entry-switch").performScrollTo().performClick()
        wait("entry-verify")
        compose.onNodeWithTag("verify-text").performTextInput("wrong!"); compose.onNodeWithTag("verify-go").performClick()
        compose.onNodeWithTag("entry-wrong").assertIsDisplayed(); assertTrue(vault.hasCode())
        compose.onNodeWithTag("verify-text").performTextInput("blue42"); compose.onNodeWithTag("verify-go").performClick()
        compose.waitUntil(5_000) { !vault.hasCode() }
    }

    // ---- the recents picture and notifications -----------------------------------------------------------------------------------------

    @Test fun theWindowIsSecureWhileNotInFrontOnceACodeIsSet() {
        val graph = hearth.android.app.HearthApp.graph(context)
        val had = graph.entry.hasCode()
        androidx.test.core.app.ActivityScenario.launch(hearth.android.app.MainActivity::class.java).use { sc ->
            try {
                if (!had) graph.entry.set(EntryKind.TEXT, "blue42", emptyList())
                var inFront: Int? = null
                sc.onActivity { inFront = it.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE }
                assertEquals("in front and open: no flag", 0, inFront)
                sc.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)   // onPause: the recents snapshot is taken after this
                var paused: Int? = null
                sc.onActivity { paused = it.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE }
                assertTrue("paused with a code set: FLAG_SECURE", paused != 0)
                sc.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                sc.onActivity { inFront = it.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE }
                assertEquals("back in front: the flag is gone", 0, inFront)
                if (!had) {
                    // no code: never secure, paused or not
                    graph.entry.clear()
                    sc.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                    sc.onActivity { paused = it.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE }
                    assertEquals("no code: no flag", 0, paused)
                }
            } finally { if (!had) graph.entry.reset() }
        }
    }

    private fun header(uid: Long) = MailHeader(uid = uid, from = "Alice Secret <alice@secret.example>", subject = "The merger is on Tuesday")

    private fun posted(): List<android.app.Notification> {
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, "android.permission.POST_NOTIFICATIONS")
        Thread.sleep(300)
        return context.getSystemService(NotificationManager::class.java).activeNotifications.map { it.notification }
    }

    private fun text(n: android.app.Notification): String = listOf(android.app.Notification.EXTRA_TITLE, android.app.Notification.EXTRA_TEXT, android.app.Notification.EXTRA_SUB_TEXT, android.app.Notification.EXTRA_BIG_TEXT, android.app.Notification.EXTRA_INFO_TEXT)
        .joinToString(" | ") { n.extras.getCharSequence(it)?.toString() ?: "" } + " | public: " + (n.publicVersion?.extras?.getCharSequence(android.app.Notification.EXTRA_TITLE) ?: "") + (n.publicVersion?.extras?.getCharSequence(android.app.Notification.EXTRA_TEXT) ?: "")

    @Test fun notificationsShowNoMessageTextWhileLockedAndBehaveAsBeforeWhileUnlocked() {
        InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(context.packageName, "android.permission.POST_NOTIFICATIONS")
        var locked = true
        val notifier = MailNotifier(context, "tok", locked = { locked })
        notifier.cancelAccount("secret.example"); notifier.clearPrivate()
        notifier.notify("secret.example", "me@secret.example", listOf(NewMessage("INBOX", header(1))))
        notifier.notify("secret.example", "me@secret.example", listOf(NewMessage("INBOX", header(2)), NewMessage("INBOX", header(3))))
        val l = posted().filter { it.channelId == MailNotifier.CHANNEL }
        assertEquals("one notification for the account while locked", 1, l.size)
        val t = text(l.single())
        assertTrue(t, t.contains("New mail") && t.contains("3 new messages"))
        for (secret in listOf("Alice", "alice@secret.example", "merger", "Tuesday", "me@secret.example")) assertFalse("$secret leaked into: $t", t.contains(secret))
        assertEquals(android.app.Notification.VISIBILITY_PRIVATE, l.single().visibility)
        assertTrue(l.single().publicVersion != null)
        // unlocked: as before (the sender, the subject)
        notifier.clearPrivate(); locked = false
        notifier.notify("secret.example", "me@secret.example", listOf(NewMessage("INBOX", header(4))))
        val u = posted().filter { it.channelId == MailNotifier.CHANNEL }.joinToString(" / ") { text(it) }
        assertTrue(u, u.contains("The merger is on Tuesday"))
        notifier.cancelAccount("secret.example")
    }
}
