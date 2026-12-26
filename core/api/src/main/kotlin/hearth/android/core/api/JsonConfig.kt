package hearth.android.core.api

import kotlinx.serialization.descriptors.nullable
import kotlinx.serialization.json.Json

/**
 * The one JSON configuration: the API may grow keys, a missing key is a null or a default, nothing is written as
 * null, and a field's default IS written (a registration must say `token_endpoint_auth_method: none` even though it
 * is the default here).
 */
val HearthJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    coerceInputValues = true
    explicitNulls = false
    isLenient = true
}

/**
 * A boolean the server may spell as `true`/`false`, `1`/`0` or `"1"`/`"0"` (a Perl daemon's integers reach the JSON
 * as numbers where the ability did not wrap them): the search answer's `more`, the changes' `gone`.
 */
object LooseBoolean : kotlinx.serialization.KSerializer<Boolean> {
    override val descriptor = kotlinx.serialization.descriptors.PrimitiveSerialDescriptor("LooseBoolean", kotlinx.serialization.descriptors.PrimitiveKind.BOOLEAN)
    override fun serialize(encoder: kotlinx.serialization.encoding.Encoder, value: Boolean) = encoder.encodeBoolean(value)
    override fun deserialize(decoder: kotlinx.serialization.encoding.Decoder): Boolean {
        val element = (decoder as? kotlinx.serialization.json.JsonDecoder)?.decodeJsonElement() ?: return decoder.decodeBoolean()
        val p = element as? kotlinx.serialization.json.JsonPrimitive ?: return false
        return when (p.content.lowercase()) { "true", "1", "yes" -> true; else -> false }
    }
}

/** [LooseBoolean] for a field that may be absent or null. */
object LooseBooleanOrNull : kotlinx.serialization.KSerializer<Boolean?> {
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    override val descriptor = kotlinx.serialization.descriptors.PrimitiveSerialDescriptor("LooseBooleanOrNull", kotlinx.serialization.descriptors.PrimitiveKind.BOOLEAN).nullable
    override fun serialize(encoder: kotlinx.serialization.encoding.Encoder, value: Boolean?) = if (value == null) encoder.encodeNull() else encoder.encodeBoolean(value)
    override fun deserialize(decoder: kotlinx.serialization.encoding.Decoder): Boolean? {
        val element = (decoder as? kotlinx.serialization.json.JsonDecoder)?.decodeJsonElement() ?: return decoder.decodeBoolean()
        val p = element as? kotlinx.serialization.json.JsonPrimitive ?: return null
        if (p is kotlinx.serialization.json.JsonNull) return null
        return when (p.content.lowercase()) { "true", "1", "yes" -> true; "false", "0", "no", "" -> false; else -> null }
    }
}
