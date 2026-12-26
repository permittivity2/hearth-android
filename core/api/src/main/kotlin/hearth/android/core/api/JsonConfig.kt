package hearth.android.core.api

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
