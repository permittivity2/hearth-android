package hearth.android.feature.chat

import hearth.android.core.api.ApiError
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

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
