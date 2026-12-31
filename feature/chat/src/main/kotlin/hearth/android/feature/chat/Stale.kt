package hearth.android.feature.chat

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Stale devices (hearth-chat-core 0.1.1). Setting chat up again makes a new chat identity whose signed device list
 * names only the new device; the account's other devices the relay still holds are then stale. The rules:
 *  - after the new identity is published, this device asks `chat-devices`, hands the answer AS IT COMES
 *    (`{"devices":[...]}`) to the core (`ChatClient.staleOwnDevices`), and removes each id it answers
 *    (`DELETE /chat/devices/{id}`); a failure anywhere leaves it for the next start;
 *  - a new conversation (or an add) leaves out claimed devices their account's list does not name, and says so;
 *  - a create or add the core refuses because a person has no current device is said in plain words;
 *  - a conversation holding stale members offers "Remove old devices" (`removeStale`, a commit like any).
 * The parts here are plain Kotlin so the JVM tests drive them with the relay's real answer shapes.
 */
object StaleDevices {
    /**
     * Ask the relay for the account's devices, let [staleOf] (the core) pick the stale ones from the answer as it came,
     * remove each. Answers the ids removed; throws on the first failure (the caller tries again at the next start).
     */
    suspend fun prune(api: ChatTransport, staleOf: (String) -> List<String>): List<String> {
        val answer = api.call("GET", "/devices")
        val stale = staleOf(answer)
        for (id in stale) api.call("DELETE", "/devices/" + ChatEngine.enc(id))
        return stale
    }

    /** The addresses of claimed devices the core left out (`skippedDevices`, or a commit body's `skipped_devices`), from the claim answer. */
    fun skippedAddresses(claimJson: String, skipped: List<String>): List<String> {
        if (skipped.isEmpty()) return emptyList()
        val byDevice = HashMap<String, String>()
        runCatching {
            val o = RecordJson.parseToJsonElement(claimJson) as JsonObject
            for (e in (o["key_packages"] as? JsonArray).orEmpty()) {
                val k = e as? JsonObject ?: continue
                val d = (k["device_id"] as? JsonPrimitive)?.contentOrNull ?: continue
                val a = (k["address"] as? JsonPrimitive)?.contentOrNull ?: continue
                byDevice[d] = a
            }
        }
        return skipped.map { byDevice[it] ?: "someone" }.distinct()
    }

    /** `skipped_devices` of a commit body the core made (the add). */
    fun skippedInBody(bodyJson: String): List<String> = runCatching {
        ((RecordJson.parseToJsonElement(bodyJson) as JsonObject)["skipped_devices"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    }.getOrDefault(emptyList())

    fun leftOutLine(address: String) = "$address has an old device that was left out."

    private val NO_CURRENT = Regex("([^\\s:]+@[^\\s:]+) has no current chat device")
    private val NOT_ACCEPTED = Regex("the safety number with (\\S+@\\S+?) changed")

    /**
     * The core's refusal of a create/add in the person's words: someone with no current device "has not set chat up
     * again on any current device", or -- when that person's safety number changed and was not accepted here --
     * "accept the new safety number first". Null: not one of these.
     */
    fun words(reason: String, changedNotAccepted: (String) -> Boolean): String? {
        NO_CURRENT.find(reason)?.let { m ->
            val a = m.groupValues[1]
            return if (changedNotAccepted(a)) notAccepted(a) else "$a has not set chat up again on any current device."
        }
        NOT_ACCEPTED.find(reason)?.let { m -> if (reason.contains("accept it first")) return notAccepted(m.groupValues[1]) }
        return null
    }

    fun notAccepted(a: String) = "The safety number with $a changed (they may have set chat up again): accept the new safety number first (About this conversation, or the person's Safety number)."
}
