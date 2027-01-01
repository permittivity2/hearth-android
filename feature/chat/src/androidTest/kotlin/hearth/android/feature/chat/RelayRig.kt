package hearth.android.feature.chat

import androidx.test.platform.app.InstrumentationRegistry
import com.silverliningsllc.hearth.chat.core.BootIdProvider
import com.silverliningsllc.hearth.chat.core.ChatStore
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import java.io.File
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * The device tests' relay: hearth-chat-core's relay stub (tests/relay-stub/relay.mjs, plain Node) on the build
 * machine, reached through `adb reverse tcp:PORT tcp:PORT`; its "token" is the account's address. The run passes
 * `-e relay http://127.0.0.1:PORT/api/v1/chat` (tools/chat-device-tests.sh does all of it). Without it these tests skip.
 */
object RelayRig {
    val base: String? get() = InstrumentationRegistry.getArguments().getString("relay")
    fun need(): String { val b = base; assumeTrue("no relay stub given (-e relay ...)", b != null); return b!! }

    fun http(address: String, gate: (okhttp3.Request) -> Int? = { null }): OkHttpClient =
        httpAnswering(address) { r -> gate(r)?.let { it to """{"error":"the test says $it"}""" } }

    /** As [http], the test answering a call itself with a status and a body (the relay's 403 `needs: code` ...). */
    fun httpAnswering(address: String, answer: (okhttp3.Request) -> Pair<Int, String>?): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { c ->
            val r = c.request()
            val a = answer(r)
            if (a != null) okhttp3.Response.Builder().request(r).protocol(okhttp3.Protocol.HTTP_1_1).code(a.first).message("test")
                .header("Retry-After", "120").body(a.second.toResponseBody(null)).build()
            else c.proceed(r.newBuilder().header("Authorization", "Bearer $address").build())
        }
        .build()

    /** The body of a request, read for the test's eyes (never logged). */
    fun bodyOf(r: okhttp3.Request): String = runCatching { okio.Buffer().also { r.body?.writeTo(it) }.readUtf8() }.getOrDefault("")

    val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    fun dir(): File = File(context.noBackupFilesDir, "chat-test").also { it.mkdirs() }
}

class TestBoot(@Volatile var id: String = "boot-1") : BootIdProvider { override fun bootId() = id }

/** One device of the test: the real core and store, the real Keystore key, the relay stub. */
/** A transport whose DELETE can be refused (a removal that fails: tried again at the next start). */
class GateTransport(private val inner: ChatTransport) : ChatTransport {
    @Volatile var refuseDelete = false
    /** Drop items of a `chat-changes`/`chat-wait` page (a relay that hides a commit from this device). */
    @Volatile var dropItem: ((kotlinx.serialization.json.JsonObject) -> Boolean)? = null
    /** Answer `PUT /chat/identity` (body in, a refusal out: status and JSON), as hearthd 0.144.0 does. */
    @Volatile var identityGate: ((String) -> Pair<Int, String>?)? = null
    override var device: String?
        get() = inner.device
        set(v) { inner.device = v }
    override suspend fun call(method: String, path: String, body: String?, longPoll: Boolean): String {
        if (refuseDelete && method == "DELETE") throw hearth.android.core.api.ApiError(0, "no connection")
        if (method == "PUT" && path == "/identity") identityGate?.invoke(body ?: "")?.let { (st, b) -> throw RelayWords.refine(hearth.android.core.api.ApiError.from(st, b), "120") }
        val answer = inner.call(method, path, body, longPoll)
        val drop = dropItem
        if (drop != null && (path.startsWith("/changes") || path.startsWith("/wait"))) {
            val o = kotlinx.serialization.json.Json.parseToJsonElement(answer) as kotlinx.serialization.json.JsonObject
            val items = (o["items"] as? kotlinx.serialization.json.JsonArray).orEmpty().filter { !drop(it as kotlinx.serialization.json.JsonObject) }
            return kotlinx.serialization.json.JsonObject(o + ("items" to kotlinx.serialization.json.JsonArray(items))).toString()
        }
        return answer
    }
}

class Dev(val address: String, base: String, val run: String, suffix: String = "") {
    val boot = TestBoot()
    val alias = "hearth-chat-test-$run-" + address.substringBefore('@') + suffix
    val file = File(RelayRig.dir(), "$run-${address.substringBefore('@')}$suffix.store")
    val marker = File(file.path + ".key-made")
    val secret = KeystoreSecret(alias, marker)
    val marks = MemMarksA()
    var store: ChatStore = ChatStore.open(file.path, secret, boot)
    val transport = GateTransport(HttpChatTransport(RelayRig.http(address), base))
    var engine = ChatEngine(store, transport, address, "test phone", "example.com", marks)

    /** The app ended and the phone restarted: a new store object over the same file, a new boot id. */
    fun restart() {
        engine.close()
        boot.id = "boot-" + System.nanoTime()
        store = ChatStore.open(file.path, secret, boot)
        engine = ChatEngine(store, transport, address, "test phone", "example.com", marks)
    }

    fun cleanup() { runCatching { engine.close() }; file.delete(); secret.delete() }
}

class MemMarksA : ChatMarks {
    private val m = HashMap<String, String>()
    override fun device(realm: String) = m["d$realm"]
    override fun setDevice(realm: String, id: String?) { if (id == null) m.remove("d$realm") else m["d$realm"] = id }
    override fun cursor(realm: String) = m["c$realm"] ?: ""
    override fun setCursor(realm: String, cursor: String) { m["c$realm"] = cursor }
    override fun notified(realm: String) = m["n$realm"]?.toLong() ?: 0L
    override fun setNotified(realm: String, seq: Long) { m["n$realm"] = seq.toString() }
    override var notify = false
    private val pending = HashMap<String, Set<String>>()
    override fun pendingRemovals(realm: String) = pending[realm] ?: emptySet()
    override fun setPendingRemovals(realm: String, ids: Set<String>) { pending[realm] = ids }
    private val epochs = HashMap<String, Int>(); private val resets = HashSet<String>()
    override fun epoch(realm: String): Int? = epochs[realm]
    override fun setEpoch(realm: String, epoch: Int?) { if (epoch == null) epochs.remove(realm) else epochs[realm] = epoch }
    override fun resetPending(realm: String) = realm in resets
    override fun setResetPending(realm: String, pending: Boolean) { if (pending) resets.add(realm) else resets.remove(realm) }
}

/** Deterministic passcodes of four words of the core's list for the tests (the app itself only ever uses generated ones). */
object TW {
    private val list by lazy { com.silverliningsllc.hearth.chat.core.passcodeWordlist() }
    fun text(seed: Int): String = (0 until 4).joinToString(" ") { list[(seed * 1931 + it * 1013 + 7) % list.size] }
    fun words(seed: Int) = com.silverliningsllc.hearth.chat.core.Passcode.Words(text(seed))
    /** Ten animals in a fixed order: the only animal passcode the strict rule accepts. */
    fun tenAnimals(): com.silverliningsllc.hearth.chat.core.Passcode.Animals =
        com.silverliningsllc.hearth.chat.core.Passcode.Animals(Passcodes.indexes(TEN, CoreFacts.animals))
    val TEN = listOf("owl", "frog", "lion", "dog", "ant", "cat", "snake", "camel-spider", "octopus", "raccoon")
}
