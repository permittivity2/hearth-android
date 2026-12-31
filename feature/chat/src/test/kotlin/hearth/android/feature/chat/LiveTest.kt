package hearth.android.feature.chat

import hearth.android.core.api.ApiError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A clock the test moves by hand: timers fire in time order as it passes them. */
class FakeClock : LiveClock {
    var t = 1_000_000L
    private var n = 0
    private val timers = sortedMapOf<Pair<Long, Int>, () -> Unit>(compareBy({ it.first }, { it.second }))
    override fun now() = t
    override fun after(ms: Long, fn: () -> Unit): Cancel { val k = (t + ms) to n++; timers[k] = fn; return Cancel { timers.remove(k) } }
    fun advance(ms: Long) {
        val end = t + ms
        while (true) {
            val k = timers.keys.firstOrNull { it.first <= end } ?: break
            val fn = timers.remove(k)!!
            t = k.first
            fn()
        }
        t = end
    }
}

class FakeSockets : LiveSocketFactory {
    class S(val url: String, val l: LiveListener, val device: String? = null) : LiveSocket {
        val sent = mutableListOf<String>(); var closedWith: Int? = null
        override fun send(text: String) = sent.add(text)
        override fun close(code: Int) { closedWith = code }
    }
    val opened = mutableListOf<S>()
    override fun open(url: String, device: String?, l: LiveListener): LiveSocket = S(url, l, device).also { opened.add(it) }
    val last get() = opened.last()
}

class FakeHost : LiveHost {
    var cursor = "c1.4"; var syncs = 0; var waits = 0; val frames = mutableListOf<ChangesPage>(); var hook: ((String) -> Unit)? = null
    var syncError: Throwable? = null
    override fun cursor() = cursor
    override fun device() = "dev1"
    override fun syncOnce(onError: (Throwable) -> Unit) { syncs++; syncError?.let(onError) }
    override fun ingestFrame(page: ChangesPage, onError: (Throwable) -> Unit) { frames.add(page) }
    override suspend fun waitOnce() { waits++; awaitCancellation() }
    override fun setAckHook(hook: ((String) -> Unit)?) { this.hook = hook }
}

@OptIn(ExperimentalCoroutinesApi::class)
class LiveTest {
    private class Rig(scope: TestScope) {
        val clock = FakeClock(); val sockets = FakeSockets(); val host = FakeHost()
        val states = mutableListOf<String>(); val trouble = mutableListOf<String>()
        val live = LiveConnection("wss://chat.example.com/api/live", host, sockets, clock, scope.backgroundScope, random = { 0.5 },
            onState = { states.add(it) }, onTrouble = { trouble.add(it) })
    }

    @Test fun theSocketResumesFromTheCursorAndAcksOnIt() = runTest(UnconfinedTestDispatcher()) {
        val r = Rig(this)
        r.live.start()
        assertEquals(1, r.host.syncs)
        assertEquals("the device is never in the URL (access logs)", "wss://chat.example.com/api/live?since=c1.4", r.sockets.last.url)
        assertEquals("dev1", r.sockets.last.device)
        r.sockets.last.l.onOpen()
        assertEquals("live", r.live.state)
        r.host.hook!!("c1.9")
        assertEquals(listOf("""{"type":"ack","cursor":"c1.9"}"""), r.sockets.last.sent)
        r.sockets.last.l.onMessage("""{"type":"items","items":[{"seq":"c1.10"}],"cursor":"c1.10","more":false}""")
        assertEquals(1, r.host.frames.size)
    }

    @Test fun noFrameForSixtySecondsReconnectsAtOnce() = runTest(UnconfinedTestDispatcher()) {
        val r = Rig(this)
        r.live.start(); r.sockets.last.l.onOpen()
        // heartbeats every 25 s keep it
        repeat(8) { r.clock.advance(25_000); r.sockets.last.l.onMessage("""{"type":"heartbeat"}""") }
        assertEquals(1, r.sockets.opened.size)
        // then silence: at 60 s the watchdog closes it and opens a new one at once (no backoff wait)
        r.clock.advance(59_999)
        assertEquals(1, r.sockets.opened.size)
        r.clock.advance(1)
        assertEquals(4000, r.sockets.opened[0].closedWith)
        assertEquals(2, r.sockets.opened.size)
        assertTrue("reconnecting" in r.states)
        // the killed socket's late close schedules nothing
        r.sockets.opened[0].l.onClosed(1006)
        r.clock.advance(120_000)
        assertEquals(2, r.sockets.opened.size)
    }

    @Test fun aDropWaitsOneSecondThenTwo() = runTest(UnconfinedTestDispatcher()) {
        val r = Rig(this)
        r.live.start(); r.sockets.last.l.onOpen()
        r.sockets.last.l.onClosed(1006)                     // a working socket dropped: 1 s (jitter 0.5..1.5; here 1.0)
        r.clock.advance(999); assertEquals(1, r.sockets.opened.size)
        r.clock.advance(1); assertEquals(2, r.sockets.opened.size)
        r.sockets.last.l.onClosed(-1)                        // that one never opened: 2 s
        r.clock.advance(1_999); assertEquals(2, r.sockets.opened.size)
        r.clock.advance(1); assertEquals(3, r.sockets.opened.size)
        r.sockets.last.l.onOpen()                            // one that works resets the backoff
        assertEquals(1L, r.live.backoff)
    }

    @Test fun socketsThatNeverOpenBackOffThenFallToTheLongPoll() = runTest(UnconfinedTestDispatcher()) {
        val r = Rig(this)
        r.live.start()
        r.sockets.last.l.onClosed(-1)                       // never opened: wait 1 s
        r.clock.advance(1_000)
        assertEquals(2, r.sockets.opened.size)
        r.sockets.last.l.onClosed(-1)                       // the second one too: the long poll for five minutes
        assertEquals("polling", r.live.state)
        assertEquals("poll", r.live.mode)
        assertEquals(1, r.host.waits)
        // after five minutes the socket is tried again (the long poll ends its round)
        r.clock.advance(5 * 60_000 + 1)
        r.live.wake()
    }

    @Test fun wakeKeepsAFreshSocketAndReopensAStaleOne() = runTest(UnconfinedTestDispatcher()) {
        val r = Rig(this)
        r.live.start(); r.sockets.last.l.onOpen()
        r.clock.advance(10_000)
        r.live.wake()                                        // spoke 10 s ago: kept
        assertEquals(1, r.sockets.opened.size)
        assertEquals(2, r.host.syncs)                        // but one plain catch-up first
        r.clock.advance(35_000)
        r.live.wake()                                        // silent for 35 s (the network changed): reopened at once
        assertEquals(2, r.sockets.opened.size)
        assertEquals(4000, r.sockets.opened[0].closedWith)
        assertEquals(3, r.host.syncs)
    }

    @Test fun aRemovedDeviceStopsEverything() = runTest(UnconfinedTestDispatcher()) {
        val r = Rig(this)
        r.live.start(); r.sockets.last.l.onOpen()
        r.sockets.last.l.onClosed(4403)
        assertEquals(listOf("device-removed"), r.trouble)
        assertEquals("offline", r.live.state)
        assertFalse(r.live.running)
        r.clock.advance(600_000)
        assertEquals(1, r.sockets.opened.size)
    }

    @Test fun aSignedOutCatchUpStops() = runTest(UnconfinedTestDispatcher()) {
        val r = Rig(this)
        r.host.syncError = ApiError(401, "not signed in")
        r.live.start()
        assertEquals(listOf("signed-out"), r.trouble)
        assertFalse(r.live.running)
    }

    @Test fun stopClosesAndForgetsTheAckHook() = runTest(UnconfinedTestDispatcher()) {
        val r = Rig(this)
        r.live.start(); r.sockets.last.l.onOpen()
        r.live.stop()
        assertEquals(4000, r.sockets.last.closedWith)
        assertEquals(null, r.host.hook)
        assertEquals("offline", r.live.state)
    }
}
