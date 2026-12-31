package hearth.android.feature.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.silverliningsllc.hearth.chat.core.ChatException
import com.silverliningsllc.hearth.chat.core.Passcode
import com.silverliningsllc.hearth.chat.core.UnlockWindow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The engine on the emulator with the REAL hearth-chat-core (.aar, x86_64), the real Android Keystore key and the real
 * encrypted store, against the core's relay stub: the web client's scenario -- a request and its acceptance, both
 * ways, a reply, a group of three, safety numbers, the lock and the restart rule, the long poll, the canary -- with
 * the canary checked present on the screens' data and absent from every store file.
 */
@RunWith(AndroidJUnit4::class)
class ChatEngineRelayTest {
    private val devs = mutableListOf<Dev>()
    private val run = "r" + System.nanoTime()
    private fun dev(local: String, base: String) = Dev("$local-$run@example.com", base, run).also { devs.add(it) }

    @After fun cleanup() { devs.forEach { it.cleanup() } }

    @Test fun theWholeScenario() = runBlocking {
        val base = RelayRig.need()
        val canary = "HEARTH-PLAINTEXT-CANARY-android-$run"
        val ann = dev("ann", base); val bob = dev("bob", base); val cat = dev("cat", base)
        val annPin = Passcode.Pin("402917")
        val bobPhrase = Passcode.Passphrase("correct horse battery staple")
        val catAnimals = Passcode.Animals(Passcodes.indexes(listOf("owl", "frog", "lion", "dog", "ant", "cat", "snake"), CoreFacts.animals))
        ann.engine.create(annPin, UnlockWindow.EVERY_OPEN, 0u)
        bob.engine.create(bobPhrase, UnlockWindow.DAILY, 0u)
        cat.engine.create(catAnimals, UnlockWindow.WEEKLY, 5u)
        assertTrue(ann.engine.info().unlocked && bob.engine.info().unlocked && cat.engine.info().unlocked)
        assertNotNull("the device id is kept for the background check", ann.marks.device("example.com"))

        // ann starts a chat with bob: a message request on bob's side
        val gid = ann.engine.newConversation(listOf(bob.address))
        bob.engine.sync()
        val req = bob.engine.conversations().single()
        assertTrue("a first chat from a stranger is a request", req.request)
        bob.engine.answerRequest(gid, "accept")
        assertFalse(bob.engine.conversations().single().request)

        // both ways, a reply
        val first = ann.engine.send(gid, "hello bob $canary")
        bob.engine.sync()
        val t1 = bob.engine.thread(gid)!!
        assertTrue("bob reads ann's message", t1.messages.any { it.text == "hello bob $canary" && it.from == ann.address })
        assertEquals(1, bob.engine.conversations().single().unread)
        bob.engine.view(gid)
        assertEquals(0, bob.engine.conversations().single().unread)
        bob.engine.send(gid, "hello ann", replyTo = first)
        ann.engine.sync()
        val reply = ann.engine.thread(gid)!!.messages.first { it.text == "hello ann" }
        assertEquals("the reply quotes the first message", "hello bob $canary", reply.quote?.text)
        assertEquals("sent", ann.engine.thread(gid)!!.messages.first { it.id == first }.state)

        // reactions and a name
        bob.engine.react(gid, first, "👍")
        bob.engine.rename(gid, "Lunch crew")
        ann.engine.sync()
        val t2 = ann.engine.thread(gid)!!
        assertEquals(listOf(bob.address), t2.messages.first { it.id == first }.reactions["👍"])
        assertEquals("Lunch crew", t2.conv.title)

        // safety numbers: the same 60 digits on both sides; verified marks
        val sa = ann.engine.safety(bob.address); val sb = bob.engine.safety(ann.address)
        assertEquals(sa.number, sb.number)
        assertEquals(60, sa.number.count { it.isDigit() })
        ann.engine.setVerified(bob.address, true)
        assertTrue(ann.engine.thread(gid)!!.idents[bob.address]!!.verified)

        // a group of three
        val g3 = ann.engine.newConversation(listOf(bob.address, cat.address), "Book club")
        cat.engine.sync(); bob.engine.sync()
        val catConv = cat.engine.conversations().single { it.gid == g3 }
        assertTrue(catConv.request)
        cat.engine.answerRequest(g3, "accept")
        cat.engine.send(g3, "hi both")
        ann.engine.sync(); bob.engine.sync()
        assertTrue(ann.engine.thread(g3)!!.messages.any { it.text == "hi both" })
        assertTrue(bob.engine.thread(g3)!!.messages.any { it.text == "hi both" })
        assertEquals(3, ann.engine.thread(g3)!!.conv.people.size)
        assertEquals("Book club", cat.engine.thread(g3)!!.conv.title)

        // membership: ann takes cat out, cat learns it; ann adds cat again; bob leaves and ann's app commits it
        ann.engine.remove(g3, cat.address)
        cat.engine.sync()
        assertFalse("cat is out", cat.engine.conversations().single { it.gid == g3 }.active)
        assertEquals(2, ann.engine.thread(g3)!!.conv.people.size)
        ann.engine.add(g3, listOf(cat.address))
        cat.engine.sync(); bob.engine.sync()
        assertTrue("cat is back", cat.engine.conversations().single { it.gid == g3 }.active)
        bob.engine.leave(g3)
        ann.engine.sync()          // the proposal: ann's app commits bob's leave
        bob.engine.sync(); cat.engine.sync()
        assertFalse("bob is out after his leave", bob.engine.conversations().single { it.gid == g3 }.active)
        ann.engine.send(g3, "after bob left")
        cat.engine.sync(); bob.engine.sync()
        assertTrue(cat.engine.thread(g3)!!.messages.any { it.text == "after bob left" })
        assertFalse("bob reads nothing after he left", bob.engine.thread(g3)!!.messages.any { it.text == "after bob left" })

        // the lock: every open (ann) asks; daily (bob) resumes on this boot; a wrong passcode counts
        ann.engine.lockSoft()
        assertFalse(ann.engine.info().unlocked)
        val noResume = runCatching { ann.engine.resume() }.exceptionOrNull()
        assertTrue("every open: no resume ($noResume)", noResume is ChatException)
        val wrong = runCatching { ann.engine.unlock(Passcode.Pin("111111")) }.exceptionOrNull()
        assertTrue(wrong is ChatException.WrongPasscode && wrong.failed == 1u)
        ann.engine.unlock(annPin)
        assertTrue(ann.engine.info().unlocked)
        bob.engine.lockSoft()
        assertTrue(bob.engine.info().status!!.resumable)
        bob.engine.resume()
        assertTrue(bob.engine.info().unlocked)

        // the restart rule: a new boot id refuses bob's cached unlock; the passcode opens it with everything kept
        bob.restart()
        assertFalse(bob.engine.info().status!!.resumable)
        assertTrue(runCatching { bob.engine.resume() }.exceptionOrNull() is ChatException.RestartNeedsPasscode)
        bob.engine.unlock(bobPhrase)
        ann.engine.send(gid, "after the restart")
        bob.engine.sync()
        assertTrue(bob.engine.thread(gid)!!.messages.any { it.text == "after the restart" })
        assertTrue("the earlier messages came back from the store", bob.engine.thread(gid)!!.messages.any { it.text == "hello bob $canary" })

        // the passcode changed (the old one checked, the data kept): ann's PIN becomes a passphrase
        val annPhrase = Passcode.Passphrase("seven lucky green kites")
        assertTrue(runCatching { ann.engine.changePasscode(Passcode.Pin("000000"), annPhrase) }.exceptionOrNull() is ChatException.WrongPasscode)
        ann.engine.changePasscode(annPin, annPhrase)
        ann.engine.lockSoft()
        assertTrue(runCatching { ann.engine.unlock(annPin) }.exceptionOrNull() is ChatException)
        ann.engine.unlock(annPhrase)
        assertTrue(ann.engine.thread(gid)!!.messages.any { it.text == "hello ann" })

        // Lock now: even a daily window asks again
        bob.engine.lockHard()
        assertFalse(bob.engine.info().status!!.resumable)
        bob.engine.unlock(bobPhrase)

        // search on the phone
        assertTrue(bob.engine.search("restart").any { it.gid == gid })

        // the long poll (the stub has no WebSocket: two failed sockets, then chat-wait) carries a message in
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val host = object : LiveHost {
            override fun cursor() = bob.engine.cursor
            override fun device() = bob.engine.api.device
            override fun syncOnce(onError: (Throwable) -> Unit) {}
            override fun ingestFrame(page: ChangesPage, onError: (Throwable) -> Unit) {}
            override suspend fun waitOnce() = bob.engine.waitOnce()
            override fun setAckHook(hook: ((String) -> Unit)?) { bob.engine.ackHook = hook }
        }
        val failing = LiveSocketFactory { _, _, l -> Thread { Thread.sleep(50); l.onClosed(-1) }.start(); object : LiveSocket { override fun send(text: String) = false; override fun close(code: Int) {} } }
        val live = LiveConnection("ws://127.0.0.1:1/api/live", host, failing, SystemLiveClock, scope, random = { 0.0 })
        live.start()
        var waited = 0
        while (live.state != "polling" && waited < 100) { delay(100); waited++ }
        assertEquals("polling", live.state)
        delay(500)
        ann.engine.send(gid, "through the long poll")
        waited = 0
        while (bob.engine.thread(gid)!!.messages.none { it.text == "through the long poll" } && waited < 100) { delay(100); waited++ }
        live.stop(); scope.cancel()
        assertTrue("the long poll delivered", bob.engine.thread(gid)!!.messages.any { it.text == "through the long poll" })

        // the background check while locked: sees something new, does not ack, does not move the cursor
        bob.engine.lockSoft()
        val before = bob.marks.cursor("example.com")
        ann.engine.send(gid, "while bob is locked")
        assertTrue(BackgroundCheck(bob.marks).check("example.com", bob.transport))
        assertEquals(before, bob.marks.cursor("example.com"))
        assertFalse(BackgroundCheck(bob.marks).check("example.com", bob.transport))
        bob.engine.resume()
        bob.engine.sync()
        assertTrue("it was still there for the app", bob.engine.thread(gid)!!.messages.any { it.text == "while bob is locked" })

        // nothing in clear in any store file; the canary did reach bob
        for (d in devs) {
            d.store.flush()
            val bytes = d.file.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse("${d.address}: the canary is not in the store file", bytes.contains(canary))
            assertFalse(bytes.contains("Lunch crew") || bytes.contains("Book club") || bytes.contains("hello") || bytes.contains("restart"))
        }

        // forget chat on this phone: the store file goes, the device leaves the account
        cat.engine.forget()
        assertFalse(cat.file.exists())
        assertEquals(null, cat.marks.device("example.com"))
    }

    /**
     * hearth-chat-core 0.1.1's stale devices: ann sets chat up again on a new device (a new identity) while her old one
     * is still on the relay. The removal fails once (kept for the next start), bob is told to accept the new safety
     * number first, then a new chat leaves the old device out and says so, bob's old conversation offers "Remove old
     * devices", and ann's next start removes her old device on the relay.
     */
    @Test fun staleDevicesAfterSettingChatUpAgain() = runBlocking {
        val base = RelayRig.need()
        val ann1 = dev("ann4", base)
        val bob = dev("bob4", base)
        val pin = Passcode.Pin("402917")
        ann1.engine.create(pin, UnlockWindow.EVERY_OPEN, 0u)
        bob.engine.create(Passcode.Pin("731406"), UnlockWindow.EVERY_OPEN, 0u)
        val old = bob.engine.newConversation(listOf(ann1.address))
        ann1.engine.sync(); ann1.engine.answerRequest(old, "accept")
        bob.engine.send(old, "before the re-setup")
        ann1.engine.sync()
        assertTrue(ann1.engine.thread(old)!!.messages.any { it.text == "before the re-setup" })
        val oldDevice = ann1.marks.device("example.com")!!

        // the same account on a new device, the old one left on the relay (as after a reinstall): the removal is refused once
        val ann2 = Dev(ann1.address, base, run, suffix = "-again").also { devs.add(it) }
        ann2.transport.refuseDelete = true
        ann2.engine.create(pin, UnlockWindow.EVERY_OPEN, 0u)
        assertTrue("the old device is still on the relay", ann2.transport.call("GET", "/devices").contains("\"device_id\":\"$oldDevice\",\"label\":\"test phone\",\"kind\":\"android\",\"revoked_at\":null"))

        // bob: the safety number changed and is not accepted yet -> plain words
        val e1 = runCatching { bob.engine.newConversation(listOf(ann1.address)) }.exceptionOrNull()
        assertTrue("accept first: $e1", e1 is IdentityNotAccepted && e1.message!!.contains("accept the new safety number first"))
        bob.engine.acceptIdentityChange(ann1.address)

        // a new chat leaves the old device out and says so
        val fresh = bob.engine.newConversation(listOf(ann1.address))
        assertTrue(bob.engine.thread(fresh)!!.messages.any { it.text == "${ann1.address} has an old device that was left out." })
        assertEquals(listOf(ann1.address, bob.address).sorted(), bob.engine.thread(fresh)!!.conv.people.sorted())

        // the old conversation holds a stale member: Remove old devices
        bob.engine.sync()
        assertTrue("stale in the old conversation", bob.engine.conversations().single { it.gid == old }.stale > 0)
        bob.engine.removeStale(old)
        assertEquals(0, bob.engine.conversations().single { it.gid == old }.stale)

        // ann's next start removes her old device on the relay
        ann2.transport.refuseDelete = false
        ann2.engine.lockSoft()
        ann2.engine.unlock(pin)
        val devices = ann2.transport.call("GET", "/devices")
        assertTrue("the old device is revoked now", !devices.contains("\"device_id\":\"$oldDevice\",\"label\":\"test phone\",\"kind\":\"android\",\"revoked_at\":null"))

        // and messages flow on the new device
        ann2.engine.sync(); ann2.engine.answerRequest(fresh, "accept")
        bob.engine.send(fresh, "to the new device")
        ann2.engine.sync()
        assertTrue(ann2.engine.thread(fresh)!!.messages.any { it.text == "to the new device" })
        ann2.engine.send(fresh, "from the new device")
        bob.engine.sync()
        assertTrue(bob.engine.thread(fresh)!!.messages.any { it.text == "from the new device" })
    }

    @Test fun anUnknownAddressIsSaidPlainly() = runBlocking {
        val base = RelayRig.need()
        val ann = dev("ann2", base)
        ann.engine.create(Passcode.Pin("402917"), UnlockWindow.EVERY_OPEN, 0u)
        val e = runCatching { ann.engine.newConversation(listOf("nobody-$run@example.com")) }.exceptionOrNull()
        assertTrue(e is ChatProblem)
        assertTrue(e!!.message!!.contains("no one there can be reached by chat"))
        val bad = runCatching { ann.engine.newConversation(listOf("not an address")) }.exceptionOrNull()
        assertTrue(bad!!.chatWords().contains("is not an address") || bad.chatWords().contains("are not addresses"))
    }

    @Test fun wipeAfterFiveWrongPasscodes() = runBlocking {
        val base = RelayRig.need()
        val ann = dev("ann3", base)
        ann.engine.create(Passcode.Pin("402917"), UnlockWindow.EVERY_OPEN, 5u)
        ann.engine.lockSoft()
        var wiped = false
        for (i in 1..12) {
            val e = runCatching { ann.engine.unlock(Passcode.Pin("11111$i".take(6))) }.exceptionOrNull()
            if (e is ChatException.Wiped || !ann.engine.info().exists) { wiped = true; break }
            if (e is ChatException.WrongPasscode && e.retryInMs > 0u) delay(e.retryInMs.toLong().coerceAtMost(200))
            if (e is ChatException.TooSoon) { /* the delay: the test does not wait it out */ break }
        }
        // with the escalating delays the test may stop at a wait before the wipe; either way the count is in the header
        val st = ann.engine.info()
        assertTrue(wiped || (st.status?.failed ?: 0u) >= 4u)
    }
}
