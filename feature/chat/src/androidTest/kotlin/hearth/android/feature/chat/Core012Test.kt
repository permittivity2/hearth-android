package hearth.android.feature.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.silverliningsllc.hearth.chat.core.ChatException
import com.silverliningsllc.hearth.chat.core.ChatStore
import com.silverliningsllc.hearth.chat.core.Passcode
import com.silverliningsllc.hearth.chat.core.UnlockWindow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** hearth-chat-core 0.1.2's duties on the emulator, the real core against the relay stub. */
@RunWith(AndroidJUnit4::class)
class Core012Test {
    private val devs = mutableListOf<Dev>()
    private val files = mutableListOf<File>()
    private val boxes = mutableListOf<KeystoreBox>()
    private val run = "c" + System.nanoTime()
    private fun dev(local: String, base: String) = Dev("$local-$run@example.com", base, run).also { devs.add(it) }
    @After fun cleanup() { devs.forEach { it.cleanup() }; files.forEach { it.delete() }; boxes.forEach { it.delete() } }

    private fun keys(d: Dev, clock: () -> Long): AndroidSessionKeys {
        val f = File(d.file.path + ".session").also { files.add(it) }
        val box = KeystoreBox(d.alias + "-session", unlockedDeviceRequired = true).also { boxes.add(it) }
        return AndroidSessionKeys(f, box, d.boot, clock)
    }

    /** The daily window outlives the app's process (a new store object), never a restart, never its deadline. */
    @Test fun theSessionKeysKeepTheWindowAcrossAProcessButNotARestart() = runBlocking {
        val base = RelayRig.need()
        val d = dev("ann", base)
        var t = 1_000_000L
        d.store.setSessionKeys(keys(d, { t }))
        val pin = Passcode.Pin("402917")
        d.engine.create(pin, UnlockWindow.DAILY, 0u)
        assertTrue(File(d.file.path + ".session").exists())
        // the process dies: a new store object over the same file, the same boot
        fun reopen() { d.engine.close(); d.store = ChatStore.open(d.file.path, d.secret, d.boot); d.store.setSessionKeys(keys(d, { t })); d.engine = ChatEngine(d.store, d.transport, d.address, "test phone", "example.com", d.marks) }
        reopen()
        assertTrue("resumable in a new process", d.engine.info().status!!.resumable)
        d.engine.resume()
        assertTrue(d.engine.info().unlocked)
        // without SessionKeys a new process cannot resume (the core's safe default)
        d.engine.close(); d.store = ChatStore.open(d.file.path, d.secret, d.boot); d.engine = ChatEngine(d.store, d.transport, d.address, "test phone", "example.com", d.marks)
        assertFalse(d.engine.info().status!!.resumable)
        // past the deadline on the boot clock: nothing to resume
        reopen(); t += 25L * 3600 * 1000
        assertTrue(runCatching { d.engine.resume() }.exceptionOrNull() is ChatException)
        d.engine.unlock(pin)
        // a restart (another boot id): nothing to resume, the entry gone
        reopen(); d.boot.id = "boot-after-restart"
        assertTrue(runCatching { d.engine.resume() }.exceptionOrNull() is ChatException)
        d.engine.unlock(pin)
        assertTrue(d.engine.info().unlocked)
    }

    /** A store file older than the floor (a restored copy) is refused as changed outside the app. */
    @Test fun theRollbackFloorRefusesAnOlderCopy() = runBlocking {
        val base = RelayRig.need()
        val d = dev("bob", base)
        val ffile = File(d.file.path + ".floor").also { files.add(it) }
        val fbox = KeystoreBox(d.alias + "-floor", unlockedDeviceRequired = false).also { boxes.add(it) }
        d.store.setRollbackFloor(AndroidRollbackFloor(ffile, fbox))
        val pin = Passcode.Pin("402917")
        d.engine.create(pin, UnlockWindow.EVERY_OPEN, 0u)
        val old = File(d.file.path + ".copy").also { files.add(it) }
        d.store.flush(); d.file.copyTo(old, overwrite = true)
        repeat(3) { d.store.put("test", "k$it", ByteArray(8)); d.store.flush() }
        val gen = d.engine.info().status!!.generation
        assertTrue("the floor follows the generation", AndroidRollbackFloor(ffile, fbox).floor() >= gen - 1u)
        d.engine.lockSoft(); d.engine.close()
        old.copyTo(d.file, overwrite = true)
        d.store = ChatStore.open(d.file.path, d.secret, d.boot); d.store.setRollbackFloor(AndroidRollbackFloor(ffile, fbox))
        d.engine = ChatEngine(d.store, d.transport, d.address, "test phone", "example.com", d.marks)
        val e = runCatching { d.engine.unlock(pin) }.exceptionOrNull()
        assertTrue("refused: $e", e is ChatException.Storage && e.reason.contains("changed outside the app"))
    }

    /** A Welcome for a conversation this device still has: nothing changes until the person chooses; the choice survives a restart. */
    @Test fun aReplacedWelcomeWaitsForThePerson() = runBlocking {
        val base = RelayRig.need()
        val ann = dev("ann2", base); val bob = dev("bob2", base); val cat = dev("cat2", base)
        for (d in listOf(ann, bob, cat)) d.engine.create(Passcode.Pin("402917"), UnlockWindow.EVERY_OPEN, 0u)
        val g = ann.engine.newConversation(listOf(bob.address, cat.address), "Fork test")
        bob.engine.sync(); bob.engine.answerRequest(g, "accept"); cat.engine.sync(); cat.engine.answerRequest(g, "accept")
        // bob is removed and added back while his phone never sees the removal (a relay that hid it)
        ann.engine.remove(g, bob.address)
        ann.engine.add(g, listOf(bob.address))
        bob.transport.dropItem = { it["kind"]?.toString()?.trim('"') == "commit" }
        bob.engine.sync()
        bob.transport.dropItem = null
        val reps = bob.engine.replacements()
        assertEquals(listOf(g), reps.map { it.gid })
        assertEquals(ann.address, reps.single().inviter)
        assertNotNull(bob.engine.thread(g)!!.replacement)
        // it survives the app's end
        bob.engine.lockSoft(); bob.restart(); bob.engine.unlock(Passcode.Pin("402917"))
        assertEquals(listOf(g), bob.engine.replacements().map { it.gid })
        // Replace it: the offered copy joined; messages flow
        bob.engine.confirmReplace(g)
        assertTrue(bob.engine.replacements().isEmpty())
        ann.engine.send(g, "after the replace")
        bob.engine.sync()
        assertTrue(bob.engine.thread(g)!!.messages.any { it.text == "after the replace" })
    }

    /** Keep mine: the offered copy goes, the own copy stays. */
    @Test fun keepMineDropsTheOffer() = runBlocking {
        val base = RelayRig.need()
        val ann = dev("ann3", base); val bob = dev("bob3", base); val cat = dev("cat3", base)
        for (d in listOf(ann, bob, cat)) d.engine.create(Passcode.Pin("402917"), UnlockWindow.EVERY_OPEN, 0u)
        val g = ann.engine.newConversation(listOf(bob.address, cat.address))
        bob.engine.sync(); bob.engine.answerRequest(g, "accept"); cat.engine.sync()
        ann.engine.remove(g, bob.address); ann.engine.add(g, listOf(bob.address))
        bob.transport.dropItem = { it["kind"]?.toString()?.trim('"') == "commit" }
        bob.engine.sync(); bob.transport.dropItem = null
        assertEquals(1, bob.engine.replacements().size)
        bob.engine.declineReplace(g)
        assertTrue(bob.engine.replacements().isEmpty())
        assertTrue(bob.engine.thread(g)!!.messages.any { it.text == "You kept your copy of this conversation." })
    }

    /** hearthd 0.144.0: a new identity over an existing one needs a code on an account with a second factor. */
    @Test fun aNewIdentityAsksForTheCode() = runBlocking {
        val base = RelayRig.need()
        val d = dev("dan", base)
        d.transport.identityGate = { body ->
            when {
                body.contains("\"code\":\"123456\"") -> null
                body.contains("\"code\"") -> 403 to """{"error":"that code is not right","reason":"wrong","needs":"code"}"""
                else -> 403 to """{"error":"a second factor confirms a new chat identity","reason":"missing","needs":"code"}"""
            }
        }
        val e1 = runCatching { d.engine.create(Passcode.Pin("402917"), UnlockWindow.EVERY_OPEN, 0u) }.exceptionOrNull()
        assertTrue("$e1", e1 is IdentityCodeNeeded && e1.reason == "missing")
        assertTrue("the store is made", d.engine.info().exists)
        assertFalse(d.engine.isRegistered())
        val e2 = runCatching { d.engine.finishRegistration("000000") }.exceptionOrNull()
        assertTrue(e2 is IdentityCodeNeeded && e2.reason == "wrong" && e2.message!!.startsWith("That code was not right"))
        d.engine.finishRegistration("123456")
        assertTrue(d.engine.isRegistered())
        // without a second factor: once an hour
        val d2 = dev("eve", base)
        d2.transport.identityGate = { 429 to """{"error":"a new chat identity once an hour","retry_after":2400}""" }
        val e3 = runCatching { d2.engine.create(Passcode.Pin("402917"), UnlockWindow.EVERY_OPEN, 0u) }.exceptionOrNull()
        assertTrue("$e3", e3 is ChatProblem && e3.message!!.contains("once an hour") && e3.message!!.contains("Try again in"))
    }
}
