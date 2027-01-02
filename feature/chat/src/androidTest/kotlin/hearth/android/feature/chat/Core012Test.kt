package hearth.android.feature.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.silverliningsllc.hearth.chat.core.ChatException
import com.silverliningsllc.hearth.chat.core.ChatStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Relay-level duties of the core (replaced Welcome, second factor for a new identity) on the emulator, the real core against the relay stub. */
@RunWith(AndroidJUnit4::class)
class Core012Test {
    private val devs = mutableListOf<Dev>()
    private val run = "c" + System.nanoTime()
    private fun dev(local: String, base: String) = Dev("$local-$run@example.com", base, run).also { devs.add(it) }
    @After fun cleanup() { devs.forEach { it.cleanup() } }

    /** A Welcome for a conversation this device still has: nothing changes until the person chooses; the choice survives a restart. */
    @Test fun aReplacedWelcomeWaitsForThePerson() = runBlocking {
        val base = RelayRig.need()
        val ann = dev("ann2", base); val bob = dev("bob2", base); val cat = dev("cat2", base)
        for (d in listOf(ann, bob, cat)) d.engine.create()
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
        bob.engine.closeInMemory(); bob.restart(); bob.engine.open()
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
        for (d in listOf(ann, bob, cat)) d.engine.create()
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
        val e1 = runCatching { d.engine.create() }.exceptionOrNull()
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
        val e3 = runCatching { d2.engine.create() }.exceptionOrNull()
        assertTrue("$e3", e3 is ChatProblem && e3.message!!.contains("once an hour") && e3.message!!.contains("Try again in"))
    }
}
