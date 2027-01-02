package hearth.android.core.auth

import android.content.Context
import android.content.Intent
import android.net.Uri
import hearth.android.core.api.Suite
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import net.openid.appauth.browser.BrowserAllowList
import net.openid.appauth.browser.VersionedBrowserMatcher
import net.openid.appauth.AppAuthConfiguration

/** The redirect the app registers and listens on: `<applicationId>:/oauth2redirect` (RFC 8252 private-use scheme). */
fun redirectUriFor(applicationId: String): String = "$applicationId:/oauth2redirect"

/**
 * The browser half of the sign-in (RFC 8252): AppAuth builds the authorization request with PKCE S256, opens the
 * suite's login page in a Custom Tab (the app never sees the password; the second factor, trusted browsers and the
 * consent page are the login's), and reads the code off the redirect. The code exchange is [TokenEndpoint]'s.
 */
class AuthFlow(context: Context) {
    private val service = AuthorizationService(
        context,
        AppAuthConfiguration.Builder()
            .setBrowserMatcher(BrowserAllowList(
                VersionedBrowserMatcher.CHROME_CUSTOM_TAB, VersionedBrowserMatcher.FIREFOX_CUSTOM_TAB, VersionedBrowserMatcher.SAMSUNG_CUSTOM_TAB,
                VersionedBrowserMatcher.CHROME_BROWSER, VersionedBrowserMatcher.FIREFOX_BROWSER, VersionedBrowserMatcher.SAMSUNG_BROWSER,
            ))
            .build(),
    )

    /**
     * The Intent that opens the login in a Custom Tab; launch it for a result and hand the result to [parse].
     * [forceLogin] adds `prompt=login`: the suite is asked to ask for the password (and second factor) again even when
     * the browser holds a session ("Forgot it?" on the Entry Code screen). A suite that ignores the parameter still works.
     */
    fun authorizationIntent(suite: Suite, oauth: OAuthMetadata, clientId: String, redirectUri: String, loginHint: String?, forceLogin: Boolean = false): Intent =
        service.getAuthorizationRequestIntent(buildRequest(suite, oauth, clientId, redirectUri, loginHint, forceLogin))

    /** What came back: the code with its verifier, a denial, or nothing. */
    sealed interface Result {
        data class Code(val code: String, val codeVerifier: String, val redirectUri: String) : Result
        data class Denied(val message: String) : Result
        data object Cancelled : Result
    }

    fun parse(data: Intent?): Result {
        if (data == null) return Result.Cancelled
        val response = AuthorizationResponse.fromIntent(data)
        val error = AuthorizationException.fromIntent(data)
        if (response != null && response.authorizationCode != null) {
            return Result.Code(response.authorizationCode!!, response.request.codeVerifier ?: "", response.request.redirectUri.toString())
        }
        if (error != null) {
            if (error.code == AuthorizationException.GeneralErrors.USER_CANCELED_AUTH_FLOW.code) return Result.Cancelled
            if (error.type == AuthorizationException.TYPE_OAUTH_AUTHORIZATION_ERROR && error.error == "access_denied") return Result.Denied("You did not allow the app on the suite's consent page.")
            return Result.Denied(error.errorDescription ?: error.error ?: error.message ?: "the sign-in did not complete")
        }
        return Result.Cancelled
    }

    fun dispose() = service.dispose()

    companion object {
        /** The authorization request itself (PKCE S256, the API as the resource); pure apart from AppAuth's own builder. */
        fun buildRequest(suite: Suite, oauth: OAuthMetadata, clientId: String, redirectUri: String, loginHint: String?, forceLogin: Boolean = false): AuthorizationRequest {
            val config = AuthorizationServiceConfiguration(Uri.parse(oauth.authorizationEndpoint), Uri.parse(oauth.tokenEndpoint), oauth.registrationEndpoint?.let(Uri::parse))
            val b = AuthorizationRequest.Builder(config, clientId, ResponseTypeValues.CODE, Uri.parse(redirectUri))
                .setScope(Scopes.ASKED)
                .setAdditionalParameters(mapOf("resource" to suite.apiBase.toString().removeSuffix("/")))
            if (!loginHint.isNullOrBlank()) b.setLoginHint(loginHint)
            if (forceLogin) b.setPrompt(AuthorizationRequest.Prompt.LOGIN)
            return b.build()
        }
    }
}
