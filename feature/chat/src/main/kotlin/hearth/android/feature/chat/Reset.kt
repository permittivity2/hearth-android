package hearth.android.feature.chat

import hearth.android.core.api.ApiError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The chat reset of the strict release (hearthd 0.147.0, design D.5 REPLACED): every alpha account's chat setup was
 * dumped on the server. A device learns it three ways -- any answer carrying a `reset_epoch` greater than the one
 * recorded at its setup, any call answered `409 chat_reset_required`, or (checked after an unlock) the relay having no
 * identity for an account this device thinks is set up -- and a store made before this release records no epoch at
 * all, which is the same thing (the old format). The reaction is always the same: erase the local chat store AND the
 * device's own key, then show [ResetWords.BODY] and lead into the strict setup.
 * Pure Kotlin: the JVM tests drive every rule here without the native library.
 */
object ResetRule {
    /** What the relay's `reset_epoch` is when an answer carries it (`"reset_epoch": 3`), else null. Cheap: no JSON parse of a big page. */
    private val EPOCH = Regex("\"reset_epoch\"\\s*:\\s*(\\d{1,9})")
    fun epochIn(body: String?): Int? = body?.let { EPOCH.find(it)?.groupValues?.get(1)?.toIntOrNull() }

    /** A device set up at [recorded] (null = not set up under an epoch) must reset when the server is ahead of it. */
    fun behind(recorded: Int?, server: Int?): Boolean = recorded != null && server != null && server > recorded

    /** `409` with `"code": "chat_reset_required"` (a device-add without or with a wrong `setup_epoch`, or a device id the realm never had). */
    fun isResetRequired(e: ApiError): Boolean =
        e.status == 409 && (e.details?.get("code") as? JsonPrimitive)?.contentOrNull == "chat_reset_required"

    /** The epoch a 409 body names, if it does. */
    fun epochOf(e: ApiError): Int? = (e.details?.get("reset_epoch") as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

    /** A store with no recorded epoch is from before the strict release: the old format, reset like the rest. */
    fun oldFormat(storeExists: Boolean, recorded: Int?): Boolean = storeExists && recorded == null
}

/**
 * Sits in the transport: sees every answer and every refusal. Only a device that is set up (an epoch recorded) reacts;
 * during setup the engine handles a 409 itself (it reads the epoch again and retries).
 */
class ResetWatch(private val recorded: () -> Int?, private val onReset: () -> Unit) {
    fun answered(body: String) {
        if (ResetRule.behind(recorded(), ResetRule.epochIn(body))) onReset()
    }
    fun refused(e: ApiError) {
        if (recorded() != null && ResetRule.isResetRequired(e)) onReset()
    }
}

/** The words of the reset screen (copy deck 9.5) and of the setup's relay sentences. */
object ResetWords {
    const val BODY = "Chat has been reset. Set it up again."
    const val BUTTON = "Set up chat"
    /** The relay's sentence for a client that does not send `setup_epoch` (an app from before this release). */
    const val OUT_OF_DATE = "This version of chat is out of date: update the app, then set chat up again."
}

/**
 * The device-add of hearthd 0.147.0: read the realm's `reset_epoch` (`GET /devices` needs no device header), send it
 * back as `setup_epoch`. A 409 `chat_reset_required` (a second reset in between) reads it again, once. A realm
 * without the epoch (an older hearthd) answers none: nothing is sent and 0 is recorded. Answers the device id and
 * the epoch recorded. Pure over [ChatTransport]: the JVM tests drive it with a mock relay.
 */
object DeviceAdd {
    suspend fun add(api: ChatTransport, label: String, kind: String): Pair<String, Int> {
        var refused: ApiError? = null
        repeat(2) {
            val epoch = try { ResetRule.epochIn(api.call("GET", "/devices")) } catch (e: ApiError) { if (e.status == 0) throw e else null }
            val body = buildJsonObject { put("label", label); put("kind", kind); if (epoch != null) put("setup_epoch", epoch) }.toString()
            try {
                val answer = api.call("POST", "/devices", body)
                val id = Json.parseToJsonElement(answer).jsonObject["device_id"]?.jsonPrimitive?.contentOrNull ?: throw ApiError(0, "the realm gave no device id")
                return id to (ResetRule.epochIn(answer) ?: epoch ?: 0)
            } catch (e: ApiError) {
                if (!ResetRule.isResetRequired(e)) throw e
                refused = e
            }
        }
        throw ChatProblem(refused?.message ?: ResetWords.OUT_OF_DATE)
    }
}
