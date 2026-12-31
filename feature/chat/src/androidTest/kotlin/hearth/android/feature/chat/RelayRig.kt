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

    fun http(address: String, gate: (okhttp3.Request) -> Int? = { null }): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { c ->
            // a test may answer a call itself (a status) instead of the relay: an outage on one path
            val r = c.request()
            val status = gate(r)
            if (status != null) okhttp3.Response.Builder().request(r).protocol(okhttp3.Protocol.HTTP_1_1).code(status).message("test")
                .body(okhttp3.ResponseBody.Companion.run { """{"error":"the test says $status"}""".toResponseBody(null) }).build()
            else c.proceed(r.newBuilder().header("Authorization", "Bearer $address").build())
        }
        .build()

    val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    fun dir(): File = File(context.noBackupFilesDir, "chat-test").also { it.mkdirs() }
}

class TestBoot(@Volatile var id: String = "boot-1") : BootIdProvider { override fun bootId() = id }

/** One device of the test: the real core and store, the real Keystore key, the relay stub. */
/** A transport whose DELETE can be refused (a removal that fails: tried again at the next start). */
class GateTransport(private val inner: ChatTransport) : ChatTransport {
    @Volatile var refuseDelete = false
    override var device: String?
        get() = inner.device
        set(v) { inner.device = v }
    override suspend fun call(method: String, path: String, body: String?, longPoll: Boolean): String {
        if (refuseDelete && method == "DELETE") throw hearth.android.core.api.ApiError(0, "no connection")
        return inner.call(method, path, body, longPoll)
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
}
