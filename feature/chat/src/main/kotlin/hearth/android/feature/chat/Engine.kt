package hearth.android.feature.chat

import com.silverliningsllc.hearth.chat.core.ChatClient
import com.silverliningsllc.hearth.chat.core.ChatEvent
import com.silverliningsllc.hearth.chat.core.ChatException
import com.silverliningsllc.hearth.chat.core.ChatStore
import com.silverliningsllc.hearth.chat.core.IngestError
import com.silverliningsllc.hearth.chat.core.LockStatus
import com.silverliningsllc.hearth.chat.core.Passcode
import com.silverliningsllc.hearth.chat.core.UnlockWindow
import hearth.android.core.api.ApiError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.net.URLEncoder

/** What the engine tells the screens (never a message's text). */
sealed class ChatSignal {
    /** Conversations changed: draw the lists again. */
    data object Changed : ChatSignal()
    /** [count] messages arrived from others. */
    data class Arrived(val count: Int) : ChatSignal()
    /** Too many wrong passcodes: the store erased itself, as the person had asked. */
    data object Wiped : ChatSignal()
}

data class ChatInfo(val exists: Boolean, val unlocked: Boolean, val status: LockStatus?, val manualLock: Boolean)

/**
 * One chat device of the account on this phone, around hearth-chat-core's [ChatClient] (the MLS device) and its
 * encrypted [ChatStore]: first use, the lock, sync, sending, groups, safety numbers, settings. The Kotlin twin of the
 * web client's engine (hearth: contrib/chat-web/src/engine.js): the same records, the same order of steps (the store
 * written before anything leaves, the cursor acked only after the store is flushed), the same words.
 *
 * Every call into the core blocks (Argon2id for a passcode, MLS for a page): the public suspend functions run one at
 * a time ([run]) on [Dispatchers.IO]. Nothing here logs; a record or an event is never turned into a string.
 */
class ChatEngine(
    private val store: ChatStore,
    val api: ChatTransport,
    address: String,
    /** The name the person gives this phone (the people they chat with see it as one of their devices). */
    var label: String,
    private val realm: String,
    private val marks: ChatMarks? = null,
    private val kind: String = "android",
    private val now: () -> Long = System::currentTimeMillis,
    private val emit: (ChatSignal) -> Unit = {},
) {
    val address: String = address.trim().lowercase()
    private var client: ChatClient? = null
    @Volatile var cursor: String = ""
        private set
    @Volatile var viewing: String? = null
        private set
    @Volatile var manualLock: Boolean = false
        private set
    /** The live connection's ack (a frame on the socket) instead of `chat-ack`, while a socket is open. */
    @Volatile var ackHook: ((String) -> Unit)? = null
    private val mutex = Mutex()

    /** One operation at a time: the MLS state and the store are never shared between two operations. */
    suspend fun <T> run(block: suspend () -> T): T = mutex.withLock { withContext(Dispatchers.IO) { block() } }

    // ---- the store's records -------------------------------------------------------------------------------------
    private inline fun <reified T> getJ(ns: String, key: String): T? =
        store.get(ns, key)?.let { runCatching { RecordJson.decodeFromString<T>(String(it, Charsets.UTF_8)) }.getOrNull() }
    private inline fun <reified T> putJ(ns: String, key: String, v: T) = store.put(ns, key, RecordJson.encodeToString(v).toByteArray(Charsets.UTF_8))
    private fun keysOf(ns: String): List<String> = runCatching { store.keys(ns) }.getOrDefault(emptyList())
    private fun del(ns: String, key: String) = runCatching { store.delete(ns, key) }

    private fun cl(): ChatClient = client ?: throw ChatException.Locked()

    /** The device's MLS state and every record written so far, durable (the file is replaced whole). */
    private fun persist() {
        val c = client
        if (c != null && store.exists() && !store.isLocked()) store.saveClient(c) else if (store.exists() && !store.isLocked()) store.flush()
    }

    fun info(): ChatInfo {
        val exists = store.exists()
        val status = if (exists) runCatching { store.status() }.getOrNull() else null
        return ChatInfo(exists, exists && !store.isLocked() && client != null, status, manualLock)
    }

    // ---- first use: the passcode, the device, the identity -------------------------------------------------------
    /** Does the account have a chat identity already (another browser or app made one)? */
    suspend fun existingIdentity(): Boolean = run {
        try { api.call("GET", "/identity/" + enc(address)); true } catch (e: ApiError) { if (e.status == 404) false else throw e }
    }

    /** First use: the store under [passcode] (Argon2id, mixed with the Keystore's key), then the device on the realm. */
    suspend fun create(passcode: Passcode, window: UnlockWindow, wipeAfter: UInt): ChatInfo = run {
        if (store.exists()) throw ChatException.StoreExists()
        store.create(passcode, window, wipeAfter)
        manualLock = false
        register()
        info()
    }

    /** The realm's half of first use (again after a failure: the records say how far it got). */
    private suspend fun register(code: String? = null) {
        var me = getJ<Me>("state", "me")
        if (me == null) {
            val (id, epoch) = addDevice()
            me = Me(address = address, device_id = id, label = label, created = now(), setup_epoch = epoch)
            putJ("state", "me", me)
            persist()
            marks?.setEpoch(realm, epoch)
        }
        api.device = me.device_id
        marks?.setDevice(realm, me.device_id)
        if (client == null) client = store.loadClient() ?: ChatClient(address, me.device_id)
        if (!me.published) {
            var m: Me = me
            if (m.identity == null) {
                m = m.copy(identity = cl().createIdentity(kind, label))
                putJ("state", "me", m)
                persist()
            }
            putIdentity(m.identity!!, code)
            api.call("POST", "/keypackages", cl().keyPackagesBody(KEY_PACKAGES.toUInt()))
            m = m.copy(published = true, identity = null)
            putJ("state", "me", m)
            persist()
        }
        cursor = getJ<String>("state", "cursor") ?: ""
        marks?.setCursor(realm, cursor)
        pruneOwnStale()
    }

    /**
     * The device-add of hearthd 0.147.0: read the realm's `reset_epoch` (`GET /devices` needs no device header), send it
     * back as `setup_epoch`. A 409 `chat_reset_required` (a second reset in between) reads it again, once. A realm
     * without the epoch (an older hearthd) answers none: nothing is sent and 0 is recorded. Answers the device id and
     * the epoch recorded.
     */
    private suspend fun addDevice(): Pair<String, Int> {
        var refused: ApiError? = null
        repeat(2) {
            val epoch = try { ResetRule.epochIn(api.call("GET", "/devices")) } catch (e: ApiError) { if (e.status == 0) throw e else null }
            val body = buildJsonObject { put("label", label); put("kind", kind); if (epoch != null) put("setup_epoch", epoch) }.toString()
            try {
                val d = RecordJson.parseToJsonElement(api.call("POST", "/devices", body)).jsonObject
                val id = d["device_id"]?.jsonPrimitive?.contentOrNull ?: throw ApiError(0, "the realm gave no device id")
                return id to (ResetRule.epochIn(d.toString()) ?: epoch ?: 0)
            } catch (e: ApiError) {
                if (!ResetRule.isResetRequired(e)) throw e
                refused = e
            }
        }
        throw ChatProblem(refused?.message ?: ResetWords.OUT_OF_DATE)
    }

    /**
     * After an unlock, for a device that thinks it is set up: does the relay still hold this account's chat identity?
     * Only a plain 404 says no (anything else -- offline, a 5xx -- says nothing and is not a reset).
     */
    suspend fun serverForgotMe(): Boolean = run {
        val me = getJ<Me>("state", "me")
        if (me == null || !me.published) return@run false
        try { api.call("GET", "/identity/" + enc(address)); false } catch (e: ApiError) { e.status == 404 } catch (e: Exception) { false }
    }

    /**
     * `chat-identity-set` (hearthd 0.144.0): a NEW key over an account's existing one needs a second-factor `code` when
     * the account has one (403 `needs: code`, reason missing|wrong|reused|expired) -- the same body is sent again with
     * `code`; without a second factor it is limited to once an hour (429 Retry-After).
     */
    private suspend fun putIdentity(identity: String, code: String?) {
        val body = if (code.isNullOrBlank()) identity else
            kotlinx.serialization.json.JsonObject(RecordJson.parseToJsonElement(identity).jsonObject + ("code" to JsonPrimitive(code.trim()))).toString()
        try {
            api.call("PUT", "/identity", body)
        } catch (e: ApiError) {
            val needs = (e.details?.get("needs") as? JsonPrimitive)?.contentOrNull
            if (e.status == 403 && needs == "code") throw IdentityCodeNeeded((e.details?.get("reason") as? JsonPrimitive)?.contentOrNull ?: "missing", e.message ?: "")
            if (e.status == 429) throw ChatProblem(RelayWords.identityTooSoon(e))
            throw e
        }
    }

    /** Whether this device's identity and key packages are on the relay (first use, or a re-setup, finished). */
    fun isRegistered(): Boolean = runCatching { getJ<Me>("state", "me")?.published == true }.getOrDefault(true)

    /** Finish first use: publish the identity (again), with the person's second-factor [code] when the relay asked. */
    suspend fun finishRegistration(code: String? = null) = run { register(code) }

    /**
     * The account's devices that the new identity's signed list does not name (left over from before chat was set up
     * again here) are removed from the relay; until that worked once, it is tried again at every start.
     */
    private suspend fun pruneOwnStale() {
        val me = getJ<Me>("state", "me") ?: return
        if (!me.published || me.stale_pruned) return
        // 0.1.2: the core wants this account's own signed list taken in first
        runCatching { fetchTrust(address) }
        val ok = runCatching { StaleDevices.prune(api) { answer -> cl().staleOwnDevices(answer) } }.isSuccess
        if (ok) { putJ("state", "me", me.copy(stale_pruned = true)); persist() }
    }

    // ---- the lock ----------------------------------------------------------------------------------------------------
    /** The passcode: opens the store (a wrong one is counted in the store's header and written at once). */
    suspend fun unlock(passcode: Passcode): ChatInfo = run {
        try {
            store.unlock(passcode)
        } catch (e: ChatException) {
            if (e is ChatException.Wiped || !store.exists()) wiped()
            throw e
        }
        manualLock = false
        afterUnlock()
        info()
    }

    /** Within the unlock window and the same boot: no passcode (never after a restart, never after "Lock now"). */
    suspend fun resume(): ChatInfo = run {
        store.resume()
        afterUnlock()
        info()
    }

    private suspend fun afterUnlock() {
        client?.close()
        client = store.loadClient()
        val me = getJ<Me>("state", "me")
        if (me != null) { api.device = me.device_id; marks?.setDevice(realm, me.device_id) }
        if (me == null || !me.published || client == null) register()
        cursor = getJ<String>("state", "cursor") ?: ""
        pruneOwnStale()
        refillKeyPackages()
    }

    /** Keeps the realm's directory stocked: under 20 left, 30 more (best effort: offline is fine). */
    private suspend fun refillKeyPackages() {
        runCatching {
            val n = RecordJson.parseToJsonElement(api.call("GET", "/keypackages")).jsonObject["count"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: return
            if (n < 20) {
                api.call("POST", "/keypackages", cl().keyPackagesBody(KEY_PACKAGES.toUInt()))
                persist()
            }
        }
    }

    private fun wiped() {
        client?.close(); client = null
        // the store erased itself: the device must leave the account too (sent by the session, retried until confirmed)
        marks?.let { m -> m.device(realm)?.let { PendingRemovals.add(m, realm, it) } }
        marks?.setDevice(realm, null)
        marks?.setEpoch(realm, null)
        emit(ChatSignal.Wiped)
    }

    /** The app went to the background: the keys in memory are overwritten; a daily/weekly unlock may resume. */
    suspend fun lockSoft(): ChatInfo = run {
        client?.let { runCatching { if (!store.isLocked()) store.saveClient(it) } }
        client?.close(); client = null
        ackHook = null
        runCatching { store.lock() }
        info()
    }

    /** "Lock now": as above, and the cached unlock goes too -- the next open needs the passcode whatever the window. */
    suspend fun lockHard(): ChatInfo = run {
        client?.let { runCatching { if (!store.isLocked()) store.saveClient(it) } }
        client?.close(); client = null
        ackHook = null
        runCatching { store.lockHard() }
        manualLock = true
        info()
    }

    // ---- delivery ------------------------------------------------------------------------------------------------------
    /** Catch up: every page after the cursor (the screens' "check now", the live connection's wake). */
    suspend fun sync() = run { syncInner() }

    private suspend fun syncInner() {
        if (client == null) return
        syncPages({ cursor }, { c -> api.call("GET", "/changes?since=" + enc(c) + "&limit=200") }, { p -> ingestInner(p) })
    }

    /** A page of `chat-wait` or a live frame's items. */
    suspend fun ingest(page: ChangesPage) = run { ingestInner(page) }

    /** The long poll: one `chat-wait`, its page ingested. */
    suspend fun waitOnce() {
        val c = cursor
        val page = ChangesPage.parse(api.call("GET", "/wait?since=" + enc(c) + "&timeout=25", longPoll = true))
        run { ingestInner(page) }
    }

    private suspend fun ingestInner(page: ChangesPage) {
        val c = client ?: return
        val have = seqOf(cursor)
        val items = page.after(have)
        if (items.isEmpty()) {
            val pc = page.cursor
            if (pc != null && (have == null || (seqOf(pc) ?: 0L) >= have)) cursor = pc
            return
        }
        val r = c.ingest(page.withItems(items))
        for (a in r.listsNeeded) fetchTrust(a)
        val out = applyEvents(r.events, r.errors)
        cursor = r.cursor ?: page.cursor ?: ChangesPage.itemSeq(items.last()) ?: cursor
        putJ("state", "cursor", cursor)
        persist()                                   // flushed BEFORE the ack: the relay deletes what every device acked
        marks?.setCursor(realm, cursor)
        val hook = ackHook
        if (hook != null) hook(cursor) else api.call("POST", "/ack", buildJsonObject { put("cursor", cursor) }.toString())
        for (gid in out.commitFor) commitPending(gid)
        if (out.touched.isNotEmpty()) emit(ChatSignal.Changed)
        if (out.arrived > 0) emit(ChatSignal.Arrived(out.arrived))
    }

    /** An account's signed device list, taken in (first use: trusted; a new identity key: the "safety number changed" notice). */
    private suspend fun fetchTrust(address: String): String {
        val answer = try { api.call("GET", "/identity/" + enc(address)) } catch (e: ApiError) { if (e.status == 404) return "none" else throw e }
        val key = runCatching { RecordJson.parseToJsonElement(answer).jsonObject["identity_key"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        return try {
            val res = cl().trustIdentity(address, answer)
            val seen = getJ<IdentRec>("ident", address)
            if (seen == null || seen.key != key) putJ("ident", address, IdentRec(key = key, changed = false))
            res.name.lowercase()
        } catch (e: ChatException.IdentityChanged) {
            putJ("ident", address, IdentRec(key = key, changed = true))
            emit(ChatSignal.Changed)
            "changed"
        } catch (e: ChatException) {
            putJ("ident", address, (getJ<IdentRec>("ident", address) ?: IdentRec()).copy(problem = e.reasonText()))
            "refused"
        }
    }

    private fun addSystem(gid: String, text: String, ts: Long = now()) {
        val id = "sys-$ts-" + java.lang.Long.toString(rnd.nextLong() and 0xffffffL, 36)
        putJ("msg:$gid", msgKey(ts, id), MsgRec(id = id, ts = ts, kind = "system", text = text))
    }

    private fun meta(gid: String): ConvMeta = getJ<ConvMeta>("conv", gid) ?: ConvMeta(gid = gid, created_ts = now(), last_ts = now())

    private fun people(gid: String): List<String> =
        runCatching { cl().conversations().firstOrNull { it.groupId == gid }?.members?.map { it.address }?.distinct() ?: emptyList() }.getOrDefault(emptyList())

    private class Applied(val touched: Set<String>, val commitFor: Set<String>, val arrived: Int)

    private suspend fun applyEvents(events: List<ChatEvent>, errors: List<IngestError>): Applied {
        val touched = linkedSetOf<String>()
        val commitFor = linkedSetOf<String>()
        var arrived = 0
        val metas = linkedMapOf<String, ConvMeta>()
        fun m(gid: String): ConvMeta { touched.add(gid); return metas.getOrPut(gid) { meta(gid) } }
        fun set(gid: String, v: ConvMeta) { metas[gid] = v }
        for (e in events) {
            when (e) {
                is ChatEvent.Joined -> {
                    val gid = e.groupId
                    val r = e.replaced
                    when {
                        // 0.1.2: an offered copy of a conversation this device still has: nothing changed yet; the
                        // person chooses (the thread's banner: Replace it / Keep mine; the core keeps it across restarts)
                        r != null && r.needsConfirmation -> {
                            m(gid)
                            addSystem(gid, "${e.inviter ?: "Someone"} offers another copy of this conversation. Nothing changed yet: choose above.")
                        }
                        r != null -> {
                            set(gid, m(gid).copy(inviter = e.inviter, last_ts = now(), active = true))
                            addSystem(gid, "You were added back to this conversation${e.inviter?.let { " by $it" } ?: ""}.")
                        }
                        else -> {
                            set(gid, m(gid).copy(request = e.request, inviter = e.inviter, last_ts = now(), active = true))
                            addSystem(gid, if (e.inviter != null && e.inviter != address) "${e.inviter} started this conversation with you." else "You joined.")
                            if (e.inviter != address) arrived++
                        }
                    }
                }
                is ChatEvent.Message -> {
                    val gid = e.groupId
                    val cur = m(gid)
                    val from = e.sender.address
                    val mine = from == address
                    val ts = e.ts.toLong().takeIf { it > 0 } ?: now()
                    when (e.kind) {
                        "text", "reply" -> {
                            val key = msgKey(ts, e.id)
                            putJ("msg:$gid", key, MsgRec(id = e.id, ts = ts, from = from, kind = e.kind, text = e.text, to = e.to, state = "received"))
                            putJ("mid", e.id, MidRec(gid, key))
                            e.text?.takeIf { it.isNotEmpty() }?.let { store.index(e.id, it) }
                            var next = cur.copy(last_ts = maxOf(cur.last_ts, ts), preview = (e.text ?: "").take(120), preview_from = from)
                            if (!mine) { if (viewing != gid) next = next.copy(unread = next.unread + 1); arrived++ }
                            set(gid, next)
                        }
                        "reaction" -> {
                            val k = "${e.to}|$from"
                            val emoji = e.emoji ?: ""
                            if (emoji.isNotEmpty() && e.to != null) putJ("react:$gid", k, ReactRec(emoji, from, e.to!!, ts)) else del("react:$gid", k)
                        }
                        "group-meta" -> {
                            val name = e.name ?: ""
                            set(gid, cur.copy(name = name))
                            addSystem(gid, if (name.isNotEmpty()) "$from named the conversation “$name”." else "$from removed the conversation's name.", ts)
                        }
                        "edit", "delete" -> {
                            val where = e.to?.let { getJ<MidRec>("mid", it) }
                            val rec = where?.let { getJ<MsgRec>("msg:$gid", it.key) }
                            if (where != null && rec != null && rec.from == from) {
                                val next = if (e.kind == "edit") rec.copy(text = e.text, edited = true).also { store.index(rec.id, e.text ?: "") } else rec.copy(text = null, deleted = true)
                                putJ("msg:$gid", where.key, next)
                            }
                        }
                        else -> addSystem(gid, "Someone sent something this version of the app cannot show yet.", ts)
                    }
                }
                is ChatEvent.Commit -> {
                    val gid = e.groupId
                    val cur = m(gid)
                    val before = cur.people.toSet()
                    val nowPeople = people(gid).toSet()
                    for (a in e.added.map { it.address }.distinct()) addSystem(gid, if (a in before) "$a added a device." else "$a joined.")
                    for (a in e.removed.map { it.address }.distinct()) {
                        if (a == address && e.removedMe) continue
                        addSystem(gid, if (a in nowPeople) "$a removed a device." else "$a left the conversation.")
                    }
                    if (e.removedMe) { set(gid, cur.copy(active = false)); addSystem(gid, "You are no longer in this conversation.") }
                    for (p in e.problems) addSystem(gid, "Warning: a change was refused: $p")
                }
                is ChatEvent.Proposal -> commitFor.add(e.groupId)
                is ChatEvent.Ignored -> {}
            }
        }
        val warn = Regex("not.*member|unlisted|ghost|forged", RegexOption.IGNORE_CASE)
        for (err in errors) if (err.groupId.isNotEmpty() && warn.containsMatchIn(err.error)) addSystem(err.groupId, "Warning: ${err.error}")
        for ((gid, v) in metas) {
            var cur = v.copy(people = people(gid))
            // every member is checked against its account's signed device list: fetch the lists this device lacks first
            for (a in cur.people) if (getJ<IdentRec>("ident", a) == null) runCatching { fetchTrust(a) }
            runCatching {
                val probs = cl().checkGroup(gid)
                val sig = probs.joinToString("|")
                if (probs.isNotEmpty() && sig != cur.problems) for (p in probs) addSystem(gid, "Warning: $p")
                cur = cur.copy(problems = sig)
            }
            putJ("conv", gid, cur)
        }
        return Applied(touched, commitFor, arrived)
    }

    /** A member's leave waits for a commit: whichever member sees it first makes it (a 409: another did). */
    private suspend fun commitPending(gid: String) {
        val body = runCatching { cl().commitPending(gid) }.getOrNull() ?: return
        try {
            api.call("POST", "/conversations/$gid/commits", body)
            cl().commitAccepted(gid)
        } catch (e: ApiError) {
            runCatching { cl().commitRefused(gid) }
            if (e.status != 409) { persist(); throw e }
        }
        persist()
    }

    /** Post a commit made by [make]; a 409 (the conversation moved on) fetches, applies and makes it again. */
    private suspend fun postCommit(gid: String, make: () -> String) {
        repeat(4) {
            val body = make()
            persist()
            try {
                api.call("POST", "/conversations/$gid/commits", body)
                cl().commitAccepted(gid)
                persist()
                return
            } catch (e: ApiError) {
                runCatching { cl().commitRefused(gid) }
                persist()
                if (e.status != 409) throw e
                syncInner()
            }
        }
        throw ChatProblem("The conversation kept changing; try again in a moment.")
    }

    // ---- what the screens show ---------------------------------------------------------------------------------------
    private fun title(name: String, people: List<String>): String {
        val others = people.filter { it != address }
        return name.ifEmpty { if (others.isNotEmpty()) others.joinToString(", ") else "Only you" }
    }

    private fun rows(): List<ConversationRow> {
        val c = client ?: return emptyList()
        return c.conversations().map { g ->
            val m = meta(g.groupId)
            val people = g.members.map { it.address }.distinct()
            // the member view holds current devices only: someone whose new safety number is not accepted yet is in
            // allMembers alone -- named in the title and flagged, never "Only you"
            val others = people.filter { it != address }.ifEmpty { g.allMembers.map { it.address }.distinct().filter { it != address } }
            val name = g.name.ifEmpty { m.name }
            ConversationRow(
                gid = g.groupId, title = title(name, (people + others).distinct()), named = name.isNotEmpty(), request = g.request, active = g.active,
                people = people, others = others, unread = m.unread, lastTs = if (m.last_ts > 0) m.last_ts else m.created_ts,
                preview = m.preview, previewMine = m.preview_from == address, group = others.size > 1 || name.isNotEmpty(),
                changed = others.any { getJ<IdentRec>("ident", it)?.changed == true },
                stale = g.staleDevices.size,
            )
        }.sortedByDescending { it.lastTs }
    }

    suspend fun conversations(): List<ConversationRow> = run { rows() }

    suspend fun thread(gid: String, limit: Int = 300): ChatThread? = run {
        val conv = rows().firstOrNull { it.gid == gid } ?: return@run null
        val reacts = HashMap<String, MutableMap<String, MutableList<String>>>()
        for (k in keysOf("react:$gid")) {
            val r = getJ<ReactRec>("react:$gid", k) ?: continue
            reacts.getOrPut(r.to) { linkedMapOf() }.getOrPut(r.emoji) { mutableListOf() }.add(r.from)
        }
        val messages = keysOf("msg:$gid").sorted().takeLast(limit).mapNotNull { getJ<MsgRec>("msg:$gid", it) }.map { m ->
            val quote = m.to?.let { to ->
                val where = getJ<MidRec>("mid", to)
                val q = where?.let { getJ<MsgRec>("msg:${it.gid}", it.key) }
                if (q != null) Quote(q.from ?: "", if (q.deleted) "deleted" else (q.text ?: "")) else Quote("", "an earlier message")
            }
            ThreadMessage(m.id, m.ts, m.from, m.from == address, m.kind, m.text, m.deleted, m.edited, m.state, quote, reacts[m.id] ?: emptyMap())
        }
        val idents = conv.others.associateWith { a -> PersonTrust(verified = runCatching { cl().isVerified(a) }.getOrDefault(false), changed = getJ<IdentRec>("ident", a)?.changed == true) }
        val rep = runCatching { cl().pendingReplacements() }.getOrDefault(emptyList()).firstOrNull { it.groupId == gid }?.let { p ->
            Replacement(gid, p.inviter?.address, p.members.map { it.address }.distinct(), conv.people)
        }
        ChatThread(conv, messages, idents, rep)
    }

    /** The conversation on the screen (its unread count goes to 0); null: none. */
    suspend fun view(gid: String?) = run {
        viewing = gid
        if (gid != null) {
            val m = getJ<ConvMeta>("conv", gid)
            if (m != null && m.unread > 0) { putJ("conv", gid, m.copy(unread = 0)); persist() }
        }
    }

    suspend fun unreadTotal(): Int = run { keysOf("conv").sumOf { getJ<ConvMeta>("conv", it)?.unread ?: 0 } + (client?.let { c -> runCatching { c.requests().size }.getOrDefault(0) } ?: 0) }

    /** Search what this phone holds (the core's index, inside the encrypted store). */
    suspend fun search(q: String): List<SearchHit> = run {
        if (q.isBlank()) return@run emptyList()
        val ids = runCatching { store.search(q) }.getOrDefault(emptyList())
        ids.take(50).mapNotNull { id ->
            val w = getJ<MidRec>("mid", id) ?: return@mapNotNull null
            val m = getJ<MsgRec>("msg:${w.gid}", w.key) ?: return@mapNotNull null
            if (m.deleted) null else SearchHit(w.gid, id, m.ts, m.from, m.text ?: "")
        }.sortedByDescending { it.ts }
    }

    // ---- sending -------------------------------------------------------------------------------------------------------
    private suspend fun postMessage(gid: String, key: String, rec0: MsgRec): Boolean {
        var rec = rec0
        repeat(3) {
            try {
                api.call("POST", "/conversations/$gid/messages", rec.out)
                putJ("msg:$gid", key, rec.copy(state = "sent", out = null, error = null))
                persist()
                return true
            } catch (e: ApiError) {
                if (e.status == 409) {
                    // made at an epoch the relay no longer takes: catch up, encrypt again
                    syncInner()
                    val again = cl().sendText(gid, rec.text ?: "", if (rec.kind == "reply") rec.to else null)
                    rec = rec.copy(out = again.bodyJson)
                    putJ("msg:$gid", key, rec)
                    putJ("mid", again.messageId, MidRec(gid, key))
                    persist()
                    return@repeat
                }
                putJ("msg:$gid", key, rec.copy(state = "failed", error = e.message))
                persist()
                throw e
            }
        }
        putJ("msg:$gid", key, rec.copy(state = "failed", error = "the conversation kept changing"))
        persist()
        return false
    }

    /**
     * Send [text]: encrypted by the core, kept (with the ciphertext) and flushed before it leaves -- the ratchet moved --
     * then posted. v1 needs the network: offline it is kept as "not sent" with Retry; nothing is queued behind it.
     */
    suspend fun send(gid: String, text: String, replyTo: String? = null): String = run {
        if (text.isBlank()) throw ChatProblem("Nothing to send.")
        val out = cl().sendText(gid, text, replyTo)
        val ts = now()
        val key = msgKey(ts, out.messageId)
        val rec = MsgRec(id = out.messageId, ts = ts, from = address, kind = if (replyTo != null) "reply" else "text", text = text, to = replyTo, state = "sending", out = out.bodyJson)
        putJ("msg:$gid", key, rec)
        putJ("mid", out.messageId, MidRec(gid, key))
        store.index(out.messageId, text)
        putJ("conv", gid, meta(gid).let { it.copy(last_ts = ts, preview = text.take(120), preview_from = address, request = false) })
        persist()
        emit(ChatSignal.Changed)
        runCatching { postMessage(gid, key, rec) }
        emit(ChatSignal.Changed)
        out.messageId
    }

    suspend fun retry(gid: String, id: String) = run {
        val w = getJ<MidRec>("mid", id) ?: return@run
        val rec = getJ<MsgRec>("msg:$gid", w.key) ?: return@run
        if (rec.state != "failed" || rec.out == null) return@run
        putJ("msg:$gid", w.key, rec.copy(state = "sending"))
        try { postMessage(gid, w.key, rec.copy(state = "sending")) } finally { emit(ChatSignal.Changed) }
    }

    suspend fun react(gid: String, to: String, emoji: String) = run {
        val mineKey = "$to|$address"
        val cur = getJ<ReactRec>("react:$gid", mineKey)
        val next = if (cur != null && cur.emoji == emoji) "" else emoji
        val out = cl().react(gid, to, next)
        if (next.isNotEmpty()) putJ("react:$gid", mineKey, ReactRec(next, address, to, now())) else del("react:$gid", mineKey)
        persist()
        api.call("POST", "/conversations/$gid/messages", out.bodyJson)
        emit(ChatSignal.Changed)
    }

    suspend fun rename(gid: String, name: String) = run { renameInner(gid, name) }

    private suspend fun renameInner(gid: String, name0: String) {
        val name = name0.trim().take(100)
        val out = cl().rename(gid, name)
        putJ("conv", gid, meta(gid).copy(name = name))
        addSystem(gid, if (name.isNotEmpty()) "You named the conversation “$name”." else "You removed the conversation's name.")
        persist()
        api.call("POST", "/conversations/$gid/messages", out.bodyJson)
        emit(ChatSignal.Changed)
    }

    // ---- starting conversations, membership ---------------------------------------------------------------------------
    private fun cleanAddresses(list: List<String>): List<String> {
        val out = list.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct().filter { it != address }
        val bad = out.filter { !ADDR.matches(it) }
        if (bad.isNotEmpty()) throw ChatProblem("${bad.joinToString(", ")} ${if (bad.size == 1) "is not an address" else "are not addresses"}.")
        return out
    }

    private suspend fun lookupInner(a: String): Boolean {
        val r = RecordJson.parseToJsonElement(api.call("GET", "/lookup?address=" + enc(a))).jsonObject
        r["available"]?.let { v -> (v as? JsonPrimitive)?.booleanOrNull?.let { return it } }
        fun b(k: String) = (r[k] as? JsonPrimitive)?.booleanOrNull
        return b("exists") == true && b("accepts") != false && b("has_identity") != false
    }

    private fun unreachable(list: List<String>) =
        "${list.joinToString(", ")}: no one there can be reached by chat. The address may not be on this realm, may not have set up chat yet, or may not take chats from you."

    private suspend fun claim(addresses: List<String>): Pair<String, List<String>> {
        val body = buildJsonObject { putJsonArray("addresses") { addresses.forEach { add(JsonPrimitive(it)) } } }.toString()
        val c = api.call("POST", "/keypackages/claim", body)
        val o = RecordJson.parseToJsonElement(c).jsonObject
        fun list(k: String) = (o[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
        val missing = (list("missing") + list("refused")).distinct().filter { it != address }
        return c to missing
    }

    /** A conversation with [list] (one address: a chat; more: a group, 50 people at most), named [name] if given. */
    suspend fun newConversation(list: List<String>, name: String = ""): String = run {
        val addresses = cleanAddresses(list)
        if (addresses.isEmpty()) throw ChatProblem("Type the address of the person to chat with.")
        if (addresses.size + 1 > MAX_PEOPLE) throw ChatProblem("A conversation holds $MAX_PEOPLE people at most.")
        val no = addresses.filter { !lookupInner(it) }
        if (no.isNotEmpty()) throw ChatProblem(unreachable(no))
        for (a in addresses + address) fetchTrust(a)
        requireAccepted(addresses)
        val (c, missing) = claim(addresses + address)
        if (missing.isNotEmpty()) throw ChatProblem(unreachable(missing))
        val created = coreRefusal { cl().createConversation(c) }
        val gid = created.groupId
        persist()
        try {
            api.call("POST", "/conversations", created.bodyJson)
        } catch (e: Exception) {
            runCatching { cl().forget(gid) }
            persist()
            throw e
        }
        putJ("conv", gid, meta(gid).copy(people = people(gid), active = true, request = false))
        addSystem(gid, if (addresses.size > 1) "You started a group with ${addresses.joinToString(", ")}." else "You started a conversation with ${addresses[0]}.")
        for (a in StaleDevices.skippedAddresses(c, created.skippedDevices)) addSystem(gid, StaleDevices.leftOutLine(a))
        persist()
        if (name.isNotBlank()) renameInner(gid, name)
        emit(ChatSignal.Changed)
        gid
    }

    suspend fun add(gid: String, list: List<String>) = run {
        val present = people(gid)
        val addresses = cleanAddresses(list).filter { it !in present }
        if (addresses.isEmpty()) throw ChatProblem("They are in the conversation already.")
        if (present.size + addresses.size > MAX_PEOPLE) throw ChatProblem("A conversation holds $MAX_PEOPLE people at most.")
        val no = addresses.filter { !lookupInner(it) }
        if (no.isNotEmpty()) throw ChatProblem(unreachable(no))
        for (a in addresses) fetchTrust(a)
        requireAccepted(addresses)
        syncInner()
        val (c, missing) = claim(addresses)
        if (missing.isNotEmpty()) throw ChatProblem(unreachable(missing))
        var skipped = emptyList<String>()
        postCommit(gid) { coreRefusal { cl().add(gid, c) }.also { skipped = StaleDevices.skippedInBody(it) } }
        val before = meta(gid).people
        putJ("conv", gid, meta(gid).copy(people = people(gid)))
        for (a in addresses) if (a !in before) addSystem(gid, "You added $a.")
        for (a in StaleDevices.skippedAddresses(c, skipped)) addSystem(gid, StaleDevices.leftOutLine(a))
        persist()
        emit(ChatSignal.Changed)
    }

    suspend fun remove(gid: String, who: String) = run {
        val a = who.trim().lowercase()
        syncInner()
        postCommit(gid) { cl().removeAccount(gid, a) }
        putJ("conv", gid, meta(gid).copy(people = people(gid)))
        addSystem(gid, "You removed $a.")
        persist()
        emit(ChatSignal.Changed)
    }

    suspend fun leave(gid: String) = run {
        syncInner()
        val props = cl().leave(gid)
        persist()
        for (p in props) api.call("POST", "/conversations/$gid/proposals", p)
        putJ("conv", gid, meta(gid).copy(leaving = true))
        addSystem(gid, "You left. The others’ apps take you out when they next connect.")
        persist()
        emit(ChatSignal.Changed)
    }

    /** A message request: accept, decline or block (the realm's record first; the choice holds here either way). */
    suspend fun answerRequest(gid: String, answer: String) = run {
        try { api.call("POST", "/requests/$gid/$answer") } catch (e: ApiError) { if (e.status != 404 && e.status != 405) throw e }
        if (answer == "accept") {
            cl().accept(gid)
            putJ("conv", gid, meta(gid).copy(request = false))
        } else forgetConversation(gid)
        persist()
        emit(ChatSignal.Changed)
    }

    private fun forgetConversation(gid: String) {
        runCatching { cl().forget(gid) }
        for (ns in listOf("msg:$gid", "react:$gid")) for (k in keysOf(ns)) del(ns, k)
        del("conv", gid)
    }

    suspend fun removeConversation(gid: String) = run { forgetConversation(gid); persist(); emit(ChatSignal.Changed) }

    /** The offered copies waiting for the person's choice (0.1.2; kept by the core across restarts). */
    suspend fun replacements(): List<Replacement> = run {
        runCatching { cl().pendingReplacements() }.getOrDefault(emptyList()).map { p ->
            val mine = cl().conversations().firstOrNull { it.groupId == p.groupId }?.members?.map { it.address }?.distinct().orEmpty()
            Replacement(p.groupId, p.inviter?.address, p.members.map { it.address }.distinct(), mine)
        }
    }

    /** "Replace it": the offered copy is joined, this phone's own state of the conversation dropped. */
    suspend fun confirmReplace(gid: String) = run {
        val ev = cl().confirmReplace(gid)
        applyEvents(listOf(ev), emptyList())
        persist()
        emit(ChatSignal.Changed)
    }

    /** "Keep mine": the offered copy is dropped. */
    suspend fun declineReplace(gid: String) = run {
        cl().declineReplace(gid)
        addSystem(gid, "You kept your copy of this conversation.")
        persist()
        emit(ChatSignal.Changed)
    }

    /** Nobody is started with or added while their new safety number waits to be accepted on this phone. */
    private fun requireAccepted(addresses: List<String>) {
        for (a in addresses) if (getJ<IdentRec>("ident", a)?.changed == true) throw IdentityNotAccepted(a, StaleDevices.notAccepted(a))
    }

    /** "Remove old devices": commit the removal of the members their account's current list does not name. */
    suspend fun removeStale(gid: String) = run {
        syncInner()
        val stale = cl().conversations().firstOrNull { it.groupId == gid }?.staleDevices.orEmpty()
        if (stale.isEmpty()) return@run
        // 0.1.2: each stale member's account list is fetched again first (from this button, never a timer): a relay
        // that withheld a newer list must not make this phone remove a device the person approved
        for (a in stale.map { it.address }.distinct()) fetchTrust(a)
        postCommit(gid) { cl().removeStale(gid) ?: throw ChatProblem("No old devices are left in this conversation.") }
        addSystem(gid, "You removed old devices from the conversation.")
        persist()
        emit(ChatSignal.Changed)
    }

    /** The core's refusal of a create/add, in the person's words when it is about stale devices or a new safety number. */
    private inline fun <T> coreRefusal(block: () -> T): T = try { block() } catch (e: ChatException.Core) {
        val words = StaleDevices.words(e.reason) { a -> getJ<IdentRec>("ident", a)?.changed == true }
        if (words == null) throw e
        val changed = Regex("with (\\S+@\\S+?) changed").find(words)?.groupValues?.get(1)
        throw if (changed != null) IdentityNotAccepted(changed, words) else ChatProblem(words)
    }

    // ---- verifying people -----------------------------------------------------------------------------------------------
    suspend fun safety(address0: String): SafetyInfo = run {
        val a = address0.trim().lowercase()
        if (getJ<IdentRec>("ident", a) == null) runCatching { fetchTrust(a) }
        val number = cl().safetyNumber(a)
        SafetyInfo(a, number, "hcsn1:" + number.replace(Regex("\\s+"), ""), cl().isVerified(a), getJ<IdentRec>("ident", a)?.changed == true)
    }

    suspend fun setVerified(address0: String, yes: Boolean) = run {
        val a = address0.trim().lowercase()
        val ident = getJ<IdentRec>("ident", a)
        if (yes && (ident == null || ident.changed)) throw ChatProblem("Accept the new safety number first.")
        cl().setVerified(a, yes)
        persist()
        emit(ChatSignal.Changed)
    }

    suspend fun acceptIdentityChange(address0: String) = run {
        val a = address0.trim().lowercase()
        val ans = api.call("GET", "/identity/" + enc(a))
        cl().acceptIdentityChange(a, ans)
        val key = runCatching { RecordJson.parseToJsonElement(ans).jsonObject["identity_key"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        putJ("ident", a, IdentRec(key = key, changed = false))
        persist()
        syncInner()
        emit(ChatSignal.Changed)
    }

    // ---- settings -----------------------------------------------------------------------------------------------------
    suspend fun settings(): ChatSettings = run { settingsInner() }

    private suspend fun settingsInner(): ChatSettings {
        val s = RecordJson.parseToJsonElement(api.call("GET", "/settings")).jsonObject
        val w = (s["who_may_start"] as? JsonPrimitive)?.contentOrNull ?: "anyone"
        val mr = (s["message_requests"] as? JsonPrimitive)?.let { it.booleanOrNull ?: (it.contentOrNull != "0") } ?: true
        return ChatSettings(if (w == "known" || w == "contacts_or_chatted") "known" else "anyone", mr, if ('_' in w) "realm" else "short")
    }

    suspend fun setSettings(whoMayStart: String?, messageRequests: Boolean?): ChatSettings = run {
        val cur = settingsInner()
        val body = buildJsonObject {
            if (whoMayStart != null) put("who_may_start", if (cur.vocab == "realm") (if (whoMayStart == "known") "contacts_or_chatted" else "anyone_in_realm") else whoMayStart)
            if (messageRequests != null) put("message_requests", messageRequests)
        }.toString()
        api.call("PUT", "/settings", body)
        settingsInner()
    }

    suspend fun devices(): List<DeviceRow> = run {
        val o = RecordJson.parseToJsonElement(api.call("GET", "/devices")).jsonObject
        val list = (o["devices"] ?: o["items"])?.jsonArray ?: JsonArray(emptyList())
        val me = getJ<Me>("state", "me")
        list.mapNotNull { (it as? JsonObject) }.map { d ->
            fun s(k: String) = (d[k] as? JsonPrimitive)?.contentOrNull
            val id = s("device_id") ?: ""
            DeviceRow(id, s("label") ?: "", s("kind") ?: "", s("last_seen_at"), id == me?.device_id)
        }
    }

    fun lockStatus(): LockStatus? = runCatching { store.status() }.getOrNull()

    /** The lock setting changes in place (the cached unlock is written again for the new window by the core). */
    suspend fun setLock(window: UnlockWindow, wipeAfter: UInt) = run { store.setPolicy(window, wipeAfter); store.status() }

    /** A new passcode: the old one checked (a wrong one counts), the data key wrapped again, nothing rebuilt. */
    suspend fun changePasscode(old: Passcode, new: Passcode) = run {
        try { store.changePasscode(old, new) } catch (e: ChatException) { if (e is ChatException.Wiped || !store.exists()) wiped(); throw e }
        store.status()
    }

    /**
     * Forget chat on this phone: the device leaves the account (the realm stops delivering to it at once) and the store
     * goes, file and all; the caller deletes the Keystore key.
     */
    suspend fun forget(): Boolean = run {
        val me = if (store.exists() && !store.isLocked()) getJ<Me>("state", "me") else null
        val id = me?.device_id ?: marks?.device(realm)
        // the removal is recorded OUTSIDE the store first: if the relay cannot be reached now, it is sent later
        if (id != null) marks?.let { PendingRemovals.add(it, realm, id) }
        val left = marks?.let { PendingRemovals.retry(it, realm, api) } ?: emptySet()
        client?.close(); client = null
        runCatching { store.erase() }
        marks?.setDevice(realm, null)
        marks?.setCursor(realm, "")
        marks?.setEpoch(realm, null)
        api.device = null
        id == null || id !in left
    }

    fun close() { client?.close(); client = null; runCatching { store.close() } }

    companion object {
        const val MAX_PEOPLE = 50
        const val KEY_PACKAGES = 30
        private val ADDR = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
        private val rnd = java.security.SecureRandom()
        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    }
}

/** A plain sentence for the person (an address that is not one, nothing to send ...). */
open class ChatProblem(message: String) : Exception(message)

/** The relay asks for a second-factor code before it takes a new identity key (hearthd 0.144.0). */
class IdentityCodeNeeded(val reason: String, val relayWords: String) : ChatProblem(RelayWords.codeWords(reason))

/** [address]'s safety number changed and was not accepted on this phone: the screen offers its Safety number page. */
class IdentityNotAccepted(val address: String, message: String) : ChatProblem(message)

/** The core's reason, without the generated `reason=` prefix. */
fun ChatException.reasonText(): String = when (this) {
    is ChatException.Invalid -> reason
    is ChatException.Core -> reason
    is ChatException.UnknownConversation -> reason
    is ChatException.Passcode -> reason
    is ChatException.Storage -> reason
    is ChatException.Platform -> reason
    is ChatException.Sequence -> reason
    is ChatException.Internal -> reason
    else -> javaClass.simpleName
}

/** What a failure says to the person: the realm's sentence, the lock's words, the core's reason. */
fun Throwable.chatWords(): String = when (this) {
    is ApiError -> message ?: "the realm answered ${status}"
    is ChatProblem -> message ?: "something went wrong"
    is ChatException.WrongPasscode -> "That is not the passcode."
    is ChatException.TooSoon -> "Too many wrong passcodes: wait a little."
    is ChatException.Wiped -> "Too many wrong passcodes: chat on this phone was erased, as you had asked."
    is ChatException.Locked, is ChatException.NoSession, is ChatException.WindowExpired, is ChatException.RestartNeedsPasscode -> "Chat is locked."
    is ChatException.IdentityChanged -> "$address's safety number changed: review it before you go on."
    is ChatException.Passcode -> reason
    is ChatException -> reasonText()
    else -> message ?: javaClass.simpleName
}
