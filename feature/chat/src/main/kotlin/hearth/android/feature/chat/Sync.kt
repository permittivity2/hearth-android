package hearth.android.feature.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** The relay's cursors are `c1.<seq>`: the number, or null for anything else. */
fun seqOf(cursor: String?): Long? = cursor?.let { Regex("^c1\\.(\\d+)$").find(it)?.groupValues?.get(1)?.toLongOrNull() }

/** A `chat-changes` / `chat-wait` page or a live frame, read for its shape only (the items stay opaque bytes). */
class ChangesPage(val items: List<JsonElement>, val cursor: String?, val more: Boolean, private val raw: JsonObject) {
    /** The items after [have] (a frame that repeats what a poll already took is not ingested twice). */
    fun after(have: Long?): List<JsonElement> = if (have == null) items else items.filter { (seqOf(itemSeq(it)) ?: Long.MAX_VALUE) > have }

    /** The page again with only [keep] as its items: what goes into the core's ingest. */
    fun withItems(keep: List<JsonElement>): String = JsonObject(raw + ("items" to JsonArray(keep))).toString()

    /** The highest item number on the page (the background check's "something new" mark), or null. */
    fun maxSeq(): Long? = items.mapNotNull { seqOf(itemSeq(it)) }.maxOrNull()

    companion object {
        fun parse(json: String): ChangesPage {
            val o = RecordJson.parseToJsonElement(json).jsonObject
            val items = (o["items"] as? JsonArray)?.toList() ?: emptyList()
            val cursor = (o["cursor"] as? JsonPrimitive)?.contentOrNull
            val more = (o["more"] as? JsonPrimitive)?.let { it.booleanOrNull ?: (it.contentOrNull == "1") } ?: false
            return ChangesPage(items, cursor, more, o)
        }
        fun itemSeq(it: JsonElement): String? = runCatching { it.jsonObject["seq"]?.jsonPrimitive?.contentOrNull }.getOrNull()
    }
}

/**
 * The catch-up loop: `chat-changes` from the cursor, each page into [ingest], until the relay says there is no more
 * (at most [maxPages] at once). [ingest] decrypts, saves the store (flushed) and only then acks: the relay deletes what
 * every device has acked, so an ack before the save could lose a message for good.
 */
suspend fun syncPages(cursor: () -> String, fetch: suspend (String) -> String, ingest: suspend (ChangesPage) -> Unit, maxPages: Int = 50): Int {
    var n = 0
    while (n < maxPages) {
        val page = ChangesPage.parse(fetch(cursor()))
        ingest(page)
        n++
        if (!page.more) break
    }
    return n
}

/**
 * The plain things the background check needs while the store is locked (Gardner's rule: a locked store is never
 * opened in the background): this phone's chat device id and the cursor the app last processed, per realm, and the
 * last item number a notification was raised for. None of it is secret -- the relay knows every one of them -- and
 * none of it says who wrote or what. [notify] is the person's switch (off by default).
 */
interface ChatMarks {
    fun device(realm: String): String?
    fun setDevice(realm: String, id: String?)
    fun cursor(realm: String): String
    fun setCursor(realm: String, cursor: String)
    fun notified(realm: String): Long
    fun setNotified(realm: String, seq: Long)
    var notify: Boolean
}

class PrefsChatMarks(private val p: android.content.SharedPreferences) : ChatMarks {
    override fun device(realm: String) = p.getString("$realm|device", null)
    override fun setDevice(realm: String, id: String?) { p.edit().apply { if (id == null) remove("$realm|device") else putString("$realm|device", id) }.apply() }
    override fun cursor(realm: String) = p.getString("$realm|cursor", "") ?: ""
    override fun setCursor(realm: String, cursor: String) { p.edit().putString("$realm|cursor", cursor).apply() }
    override fun notified(realm: String) = p.getLong("$realm|notified", 0L)
    override fun setNotified(realm: String, seq: Long) { p.edit().putLong("$realm|notified", seq).apply() }
    override var notify: Boolean
        get() = p.getBoolean("notify", false)
        set(v) { p.edit().putBoolean("notify", v).apply() }

    companion object { const val FILE = "hearth-chat-marks" }
}

/**
 * The background check (WorkManager, every 15 minutes; v1 has no push). It never opens the store and never decrypts:
 * it asks `chat-changes` from the cursor the app last processed, as this device, and looks only at whether items are
 * there and at their numbers. It does NOT ack and does NOT move the cursor: the items stay on the relay for the app
 * to fetch, decrypt and ack when the person opens chat. Answers true when something arrived that no notification was
 * raised for yet (then one content-free "New message" is shown).
 */
class BackgroundCheck(private val marks: ChatMarks) {
    suspend fun check(realm: String, transport: ChatTransport): Boolean {
        val device = marks.device(realm) ?: return false   // chat was never set up on this phone for this realm
        transport.device = device
        val since = marks.cursor(realm)
        val page = ChangesPage.parse(transport.call("GET", "/changes?since=" + java.net.URLEncoder.encode(since, "UTF-8") + "&limit=50"))
        if (page.items.isEmpty()) return false
        val top = page.maxSeq() ?: ((seqOf(since) ?: 0L) + page.items.size)
        if (top <= marks.notified(realm)) return false
        marks.setNotified(realm, top)
        return true
    }
}
