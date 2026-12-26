package hearth.android.core.auth

import hearth.android.core.api.HearthJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * RFC 7591: the app registers itself with a suite once (a public client, PKCE in place of a secret) and keeps the
 * `client_id` per base domain. The redirect URI is the private-use scheme `<applicationId>:/oauth2redirect`
 * (RFC 8252); a login older than hearthd [HEARTHD_WITH_APP_REDIRECTS] refuses it, and the app says so.
 */
class ClientRegistration(private val http: OkHttpClient) {

    suspend fun register(oauth: OAuthMetadata, request: ClientRegistrationRequest): ClientRegistrationResponse = withContext(Dispatchers.IO) {
        val endpoint = oauth.registrationEndpoint
            ?: throw RegistrationRefused("registration_disabled", "this suite does not take app registrations (features.login.oauth.registration is off): ask its administrator to register the app")
        val body = HearthJson.encodeToString(ClientRegistrationRequest.serializer(), request).toRequestBody("application/json".toMediaType())
        val call = Request.Builder().url(endpoint).post(body).header("Accept", "application/json").header("User-Agent", "Hearth-Android").build()
        val (code, text) = try {
            http.newCall(call).execute().use { r -> r.code to runCatching { r.body.string() }.getOrNull() }
        } catch (e: IOException) {
            throw AuthException("the login could not be reached: ${e.message ?: "connection lost"}", e)
        }
        if (code == 201 || code == 200) {
            return@withContext runCatching { HearthJson.decodeFromString(ClientRegistrationResponse.serializer(), text ?: "") }
                .getOrElse { throw AuthException("the registration answered something that is not RFC 7591's document") }
        }
        val err = runCatching { HearthJson.decodeFromString(OAuthErrorBody.serializer(), text ?: "") }.getOrNull()
        val error = err?.error ?: "error_$code"
        val description = err?.errorDescription ?: "the registration answered $code"
        throw RegistrationRefused(error, explain(error, description, request.redirectUris.firstOrNull() ?: "", code))
    }

    companion object {
        /** The sentence the onboarding shows for a refusal; the redirect-scheme case names the hearthd release needed. */
        fun explain(error: String, description: String, redirectUri: String, status: Int): String = when {
            error == "invalid_redirect_uri" && !redirectUri.startsWith("https://") ->
                "This suite's login does not accept an app's redirect address yet ($description). " +
                    "It needs hearthd $HEARTHD_WITH_APP_REDIRECTS or newer, which accepts a private-use scheme like $redirectUri for public clients: ask the suite's administrator to upgrade."
            error == "access_denied" -> "This suite does not let apps register themselves: ask its administrator to register the app ($description)."
            status == 429 || error == "rate_limited" -> "Too many registrations from this network for now: try again in an hour ($description)."
            status == 503 -> "The suite's login is not ready for apps yet: $description"
            else -> description
        }
    }
}
