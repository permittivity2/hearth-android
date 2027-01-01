package hearth.android.feature.chat

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What this phone keeps of its chat, as records in the core's encrypted store (namespaces as the web client's engine
 * uses them, so the two read alike): `state/me`, `state/cursor`, `conv/<gid>`, `msg:<gid>/<ts:id>`, `mid/<id>`,
 * `react:<gid>/<to|from>`, `ident/<address>`. Every value is JSON inside the store's encryption: nothing of it is ever
 * on the phone in clear. Field names stay short and snake_case like the browser's.
 */
internal val RecordJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

@Serializable
internal data class Me(
    val address: String,
    val device_id: String,
    val label: String,
    val created: Long,
    val published: Boolean = false,
    /** the chat-identity-set body made once, kept until it is published (a retry sends the same identity) */
    val identity: String? = null,
    /** 0.1.1: the account's stale devices (left over from before this identity) removed on the relay; retried at each start until done */
    val stale_pruned: Boolean = false,
    /** hearthd 0.147.0: the relay's `reset_epoch` this device was set up under (the same number is in the plain marks). */
    val setup_epoch: Int? = null,
)

@Serializable
internal data class ConvMeta(
    val gid: String,
    val created_ts: Long = 0,
    val last_ts: Long = 0,
    val unread: Int = 0,
    val preview: String = "",
    val preview_from: String? = null,
    val people: List<String> = emptyList(),
    val name: String = "",
    val request: Boolean = false,
    val inviter: String? = null,
    val active: Boolean = true,
    val problems: String = "",
    val leaving: Boolean = false,
)

@Serializable
internal data class MsgRec(
    val id: String,
    val ts: Long,
    val from: String? = null,
    /** text | reply | system */
    val kind: String,
    val text: String? = null,
    val to: String? = null,
    /** received | sending | sent | failed */
    val state: String? = null,
    val edited: Boolean = false,
    val deleted: Boolean = false,
    /** the chat-send body while it has not gone (a retry posts the very same ciphertext) */
    val out: String? = null,
    val error: String? = null,
)

@Serializable internal data class MidRec(val gid: String, val key: String)
@Serializable internal data class ReactRec(val emoji: String, val from: String, val to: String, val ts: Long)
@Serializable internal data class IdentRec(val key: String? = null, val changed: Boolean = false, val problem: String? = null)

/** The key of a message in its conversation's namespace: the time first, so the keys sort in the order they were written. */
internal fun msgKey(ts: Long, id: String) = "%015d:%s".format(maxOf(0L, ts), id)

// ---- what the screens show (never logged: toString would print text) ----------------------------------------------

data class ConversationRow(
    val gid: String,
    val title: String,
    val named: Boolean,
    val request: Boolean,
    val active: Boolean,
    val people: List<String>,
    val others: List<String>,
    val unread: Int,
    val lastTs: Long,
    val preview: String,
    val previewMine: Boolean,
    val group: Boolean,
    val changed: Boolean,
    /** members their account's current signed list does not name (old devices): "Remove old devices" */
    val stale: Int = 0,
) { override fun toString() = "ConversationRow(${gid.take(6)})" }

data class Quote(val from: String, val text: String)

data class ThreadMessage(
    val id: String,
    val ts: Long,
    val from: String?,
    val mine: Boolean,
    val kind: String,
    val text: String?,
    val deleted: Boolean,
    val edited: Boolean,
    val state: String?,
    val quote: Quote?,
    /** emoji -> who */
    val reactions: Map<String, List<String>>,
) { override fun toString() = "ThreadMessage(${id.take(6)}, $kind)" }

data class PersonTrust(val verified: Boolean, val changed: Boolean)

data class ChatThread(
    val conv: ConversationRow,
    val messages: List<ThreadMessage>,
    val idents: Map<String, PersonTrust>,
    /** an offered copy waiting for "Replace it" / "Keep mine" (0.1.2) */
    val replacement: Replacement? = null,
) { override fun toString() = "ChatThread(${conv.gid.take(6)}, ${messages.size})" }

data class SearchHit(val gid: String, val id: String, val ts: Long, val from: String?, val text: String) { override fun toString() = "SearchHit" }

data class SafetyInfo(val address: String, val number: String, val qr: String, val verified: Boolean, val changed: Boolean)

data class DeviceRow(val id: String, val label: String, val kind: String, val lastSeen: String?, val current: Boolean)

data class ChatSettings(val whoMayStart: String, val messageRequests: Boolean, val vocab: String)

/** An offered copy of a conversation (0.1.2 `PendingReplacementInfo`), as the screens show it. */
data class Replacement(val gid: String, val inviter: String?, val offered: List<String>, val mine: List<String>) { override fun toString() = "Replacement(${gid.take(6)})" }
