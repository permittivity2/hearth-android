package hearth.android.feature.chat

import hearth.android.core.api.ApiError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.URLEncoder
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** A cancellable timer, so the tests drive the connection with a fake clock. */
fun interface Cancel { fun cancel() }

interface LiveClock {
    fun now(): Long
    fun after(ms: Long, fn: () -> Unit): Cancel
}

/** One socket; [send] answers false when it could not be queued. */
interface LiveSocket {
    fun send(text: String): Boolean
    fun close(code: Int)
}

interface LiveListener {
    fun onOpen()
    fun onMessage(text: String)
    /** The socket ended: [code] the close code, or -1 when it failed (never opened, or broke). */
    fun onClosed(code: Int)
}

fun interface LiveSocketFactory { fun open(url: String, device: String?, l: LiveListener): LiveSocket }

/** What the live connection asks of the engine; each answers at once and does its work on the engine's queue. */
interface LiveHost {
    fun cursor(): String
    fun device(): String?
    /** One plain catch-up (`chat-changes`); failures go to [onError]. */
    fun syncOnce(onError: (Throwable) -> Unit)
    /** A socket frame of items, ingested in order; failures go to [onError]. */
    fun ingestFrame(page: ChangesPage, onError: (Throwable) -> Unit)
    /** The long poll: one `chat-wait`, its page ingested (suspends up to 25 s). */
    suspend fun waitOnce()
    fun setAckHook(hook: ((String) -> Unit)?)
}

/**
 * The live connection (docs/chat.md "The live connection"): the WebSocket at `wss://chat.<bd>/api/live?since=<cursor>` (the device in the
 * `X-Hearth-Device` header, never in the URL), else the long
 * poll (`chat-wait` through the API), resumed from the device's cursor every time. The rule for dropped connections is
 * the web client's (hearth: contrib/chat-web/README.md "Dropped connections"), line for line:
 *  - WATCHDOG: the server sends a frame at least every 25 s; NO frame of any kind for 60 s = the socket is dead (a
 *    half-open connection after a sleep, a NAT that forgot it): close it here, reconnect at once, backoff back to 1 s;
 *  - WAKE at once when the network comes back (ConnectivityManager) and when the app comes to the foreground: one plain
 *    catch-up first, the socket reopened without the backoff (a socket that spoke in the last 30 s is kept); in the
 *    long-poll fallback the held request is given up and asked again at once;
 *  - otherwise a drop waits 1, 2, 4 ... 60 s with jitter; two sockets in a row that never open switch to the long poll
 *    for five minutes, then the socket is tried again.
 * States: `live` (socket), `polling` (long poll; the screens say "Connected"), `reconnecting`, `offline` (stopped).
 * Nothing here logs; no frame's content leaves this class but to the engine.
 */
class LiveConnection(
    private val url: String,
    private val host: LiveHost,
    private val sockets: LiveSocketFactory,
    private val clock: LiveClock,
    private val scope: CoroutineScope,
    private val random: () -> Double = Math::random,
    private val watchdogMs: Long = WATCHDOG_MS,
    private val onState: (String) -> Unit = {},
    private val onTrouble: (String) -> Unit = {},
) {
    private val lock = Any()
    private var ws: Sock? = null
    private var stopped = true
    var backoff = 1L
        private set
    private var wsFailures = 0
    var mode = "ws"
        private set
    private var pollUntil = 0L
    var state = "offline"
        private set
    private var timer: Cancel? = null
    private var dog: Cancel? = null
    private var lastFrame = 0L
    private var pollJob: Job? = null
    private var pollGen = 0

    private inner class Sock(var socket: LiveSocket? = null) { var killed = false; var opened = false }

    private fun set(s: String) { if (s != state) { state = s; onState(s) } }

    fun start(): Unit = synchronized(lock) {
        if (!stopped) return
        stopped = false
        backoff = 1
        syncOnce()
        connect()
    }

    fun stop(): Unit = synchronized(lock) {
        stopped = true
        host.setAckHook(null)
        kill()
        abortPoll()
        timer?.cancel(); timer = null
        set("offline")
    }

    val running: Boolean get() = synchronized(lock) { !stopped }

    private fun syncOnce() = host.syncOnce { trouble(it) }

    private fun trouble(e: Throwable) {
        if (e is ApiError && e.status == 401) { stop(); onTrouble("signed-out") }
        else if (e is ApiError && e.status == 403) { stop(); onTrouble("device-removed") }
    }

    private fun later(fn: () -> Unit) {
        timer?.cancel()
        timer = clock.after((minOf(60L, backoff) * 1000 * (0.5 + random())).toLong(), fn)
        backoff = minOf(60L, backoff * 2)
    }

    /** The socket ours to close: its close event then schedules nothing. */
    private fun kill() {
        dog?.cancel(); dog = null
        val s = ws ?: return
        ws = null
        s.killed = true
        runCatching { s.socket?.close(4000) }
        host.setAckHook(null)
    }

    private fun heard() {
        lastFrame = clock.now()
        dog?.cancel()
        dog = clock.after(watchdogMs) { synchronized(lock) { watchdog() } }
    }

    private fun watchdog() {
        if (stopped || ws == null) return
        set("reconnecting")
        kill()
        backoff = 1
        connect()
    }

    /** The network came back, or the app is looked at again: catch up now, reopen now. */
    fun wake(): Unit = synchronized(lock) {
        if (stopped) return
        backoff = 1
        syncOnce()
        if (mode == "poll" && clock.now() < pollUntil) { abortPoll(); timer?.cancel(); poll(); return }
        val s = ws
        if (s != null && s.opened && clock.now() - lastFrame < FRESH_MS) return
        set("reconnecting")
        kill()
        timer?.cancel()
        connect()
    }

    private fun connect() {
        if (stopped) return
        if (mode == "poll" && clock.now() < pollUntil) { poll(); return }
        mode = "ws"
        val s = Sock()
        ws = s
        // the device goes in the X-Hearth-Device header only (a query string lands in the web server's access log)
        val u = url + (if ('?' in url) "&" else "?") + "since=" + enc(host.cursor())
        val listener = object : LiveListener {
            override fun onOpen(): Unit = synchronized(lock) {
                if (s.killed) return
                s.opened = true; wsFailures = 0; backoff = 1
                host.setAckHook { cursor -> s.socket?.send("{\"type\":\"ack\",\"cursor\":\"" + cursor.replace("\"", "") + "\"}") }
                heard()
                set("live")
            }
            override fun onMessage(text: String): Unit = synchronized(lock) {
                if (s.killed) return
                heard()
                val f = runCatching { RecordJson.parseToJsonElement(text) }.getOrNull() as? kotlinx.serialization.json.JsonObject ?: return
                val type = (f["type"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                if (type == "items") host.ingestFrame(ChangesPage.parse(text)) { trouble(it) }
                else if (type == "error") {
                    val ra = (f["retry_after"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()
                    if (ra != null) backoff = maxOf(backoff, ra)
                }
            }
            override fun onClosed(code: Int): Unit = synchronized(lock) {
                if (s.killed) return
                if (ws === s) ws = null
                dog?.cancel(); dog = null
                host.setAckHook(null)
                if (stopped) return
                if (code == 4403) { stop(); onTrouble("device-removed"); return }
                set("reconnecting")
                if (!s.opened && ++wsFailures >= 2) { toPoll(); return }
                later { synchronized(lock) { connect() } }
            }
        }
        try {
            s.socket = sockets.open(u, host.device(), listener)
        } catch (e: Exception) {
            ws = null; wsFailures = 2; toPoll()
        }
    }

    private fun toPoll() {
        mode = "poll"
        pollUntil = clock.now() + 5 * 60 * 1000
        poll()
    }

    private fun abortPoll() { pollJob?.cancel(); pollJob = null; pollGen++ }

    private fun poll() {
        val gen = ++pollGen
        set("polling")
        pollJob = scope.launch {
            while (true) {
                val go = synchronized(lock) { !stopped && gen == pollGen && mode == "poll" && clock.now() < pollUntil }
                if (!go) break
                try {
                    host.waitOnce()
                    synchronized(lock) { if (stopped || gen != pollGen) return@launch; backoff = 1; set("polling") }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    synchronized(lock) { if (stopped || gen != pollGen) return@launch }
                    trouble(e)
                    synchronized(lock) { if (stopped) return@launch; set("reconnecting") }
                    suspendCancellableCoroutine<Unit> { cont -> synchronized(lock) { later { cont.resume(Unit) } } }
                }
            }
            synchronized(lock) { if (!stopped && gen == pollGen) { mode = "ws"; wsFailures = 0; connect() } }
        }
    }

    companion object {
        const val WATCHDOG_MS = 60_000L
        const val FRESH_MS = 30_000L
        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    }
}

/** The real clock: one timer thread for every live connection of the app. */
object SystemLiveClock : LiveClock {
    private val timers = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    override fun now(): Long = System.currentTimeMillis()
    override fun after(ms: Long, fn: () -> Unit): Cancel {
        val f = timers.schedule({ runCatching(fn) }, ms, TimeUnit.MILLISECONDS)
        return Cancel { f.cancel(false) }
    }
}

/**
 * Sockets over the account's OkHttp client: its bearer token goes with the handshake (the interceptor), the device in
 * `X-Hearth-Device` too. TCP keepalive is the platform's; the watchdog above is what notices a dead connection.
 */
class OkHttpLiveSockets(private val http: OkHttpClient) : LiveSocketFactory {
    private val client = http.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(0, TimeUnit.MILLISECONDS).build()
    override fun open(url: String, device: String?, l: LiveListener): LiveSocket {
        val b = Request.Builder().url(url)
        device?.let { b.header("X-Hearth-Device", it) }
        val w = client.newWebSocket(b.build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = l.onOpen()
            override fun onMessage(webSocket: WebSocket, text: String) = l.onMessage(text)
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = l.onClosed(code)
            // a refused handshake is a plain failure here: a removed device is told by the API's 403 on the next catch-up
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = l.onClosed(-1)
        })
        return object : LiveSocket {
            override fun send(text: String) = w.send(text)
            override fun close(code: Int) { if (!w.close(code, null)) w.cancel() }
        }
    }
}
