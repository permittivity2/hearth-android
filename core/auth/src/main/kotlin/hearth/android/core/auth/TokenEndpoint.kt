package hearth.android.core.auth

import hearth.android.core.api.HearthJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * `POST /oauth/token` and `POST /oauth/revoke` of the suite's login (`docs/login.md`, "Apps and AI clients"): the code
 * exchange with the PKCE verifier, the refresh that rotates the pair (the old refresh token is honoured for five
 * minutes after use, so a lost answer may be asked again), and the revocation at sign-out. A public client sends
 * its id alone.
 */
class TokenEndpoint(private val http: OkHttpClient) {

    suspend fun exchangeCode(oauth: OAuthMetadata, clientId: String, code: String, codeVerifier: String, redirectUri: String): TokenResponse =
        post(oauth.tokenEndpoint, FormBody.Builder()
            .add("grant_type", "authorization_code").add("code", code).add("redirect_uri", redirectUri)
            .add("client_id", clientId).add("code_verifier", codeVerifier).build())

    /** A new pair for the refresh token; [SignedOutByServer] when the login says it is not valid any more. */
    suspend fun refresh(oauth: OAuthMetadata, clientId: String, refreshToken: String): TokenResponse =
        post(oauth.tokenEndpoint, FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refreshToken).add("client_id", clientId).build())

    /** RFC 7009: ends one token; 200 whatever the token was, so a failure here is only logged by the caller. */
    suspend fun revoke(oauth: OAuthMetadata, clientId: String, token: String, hint: String? = null) = withContext(Dispatchers.IO) {
        val endpoint = oauth.revocationEndpoint ?: oauth.tokenEndpoint.replace(Regex("/token$"), "/revoke")
        val form = FormBody.Builder().add("token", token).add("client_id", clientId)
        if (hint != null) form.add("token_type_hint", hint)
        val request = Request.Builder().url(endpoint).post(form.build()).header("Accept", "application/json").build()
        try { http.newCall(request).execute().close() } catch (_: IOException) { }
    }

    private suspend fun post(url: String, form: FormBody): TokenResponse = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).post(form).header("Accept", "application/json").header("User-Agent", "Hearth-Android").build()
        val (code, text) = try {
            http.newCall(request).execute().use { r -> r.code to runCatching { r.body.string() }.getOrNull() }
        } catch (e: IOException) {
            throw AuthException("the login could not be reached: ${e.message ?: "connection lost"}", e)
        }
        if (code in 200..299) {
            return@withContext runCatching { HearthJson.decodeFromString(TokenResponse.serializer(), text ?: "") }
                .getOrElse { throw AuthException("the token endpoint answered something that is not a token") }
        }
        val err = runCatching { HearthJson.decodeFromString(OAuthErrorBody.serializer(), text ?: "") }.getOrNull()
        val description = err?.errorDescription ?: "the login answered $code"
        // a dead refresh token, or the app's registration removed at the suite ("no such client"): signed out either way
        if (err?.error == "invalid_grant" || err?.error == "invalid_client") throw SignedOutByServer(description)
        throw AuthException(description)
    }
}
