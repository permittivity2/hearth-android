package hearth.android.core.auth

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TokenEndpointTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    @Test fun `the code exchange sends the verifier and a public client's id alone`() = runTest {
        server.enqueue(json(200, """{"access_token": "at1", "token_type": "Bearer", "expires_in": 3600, "refresh_token": "rt1", "scope": "read write offline_access"}"""))
        val t = TokenEndpoint(http).exchangeCode(server.metadata(), "app_1", "the-code", "the-verifier", "com.example.hearth:/oauth2redirect")
        assertEquals("at1", t.accessToken); assertEquals("rt1", t.refreshToken); assertEquals(3600L, t.expiresIn)
        val body = server.takeRequest().body.readUtf8()
        assertEquals("grant_type=authorization_code&code=the-code&redirect_uri=com.example.hearth%3A%2Foauth2redirect&client_id=app_1&code_verifier=the-verifier", body)
    }

    @Test fun `a refresh rotates the pair`() = runTest {
        server.enqueue(json(200, """{"access_token": "at2", "token_type": "Bearer", "expires_in": 3600, "refresh_token": "rt2", "scope": "read write offline_access"}"""))
        val t = TokenEndpoint(http).refresh(server.metadata(), "app_1", "rt1")
        assertEquals("at2", t.accessToken); assertEquals("rt2", t.refreshToken)
        assertEquals("grant_type=refresh_token&refresh_token=rt1&client_id=app_1", server.takeRequest().body.readUtf8())
    }

    @Test fun `invalid_grant means the person disconnected the app`() = runTest {
        server.enqueue(json(400, """{"error": "invalid_grant", "error_description": "the refresh token is not valid any more: the person disconnected the app, or it expired -- start the authorization again"}"""))
        val e = try { TokenEndpoint(http).refresh(server.metadata(), "app_1", "rt-dead"); null } catch (e: SignedOutByServer) { e }
        assertTrue(e!!.message!!.contains("disconnected the app"))
    }

    @Test fun `revoke posts the token and never throws`() = runTest {
        server.enqueue(json(200, "{}"))
        TokenEndpoint(http).revoke(server.metadata(), "app_1", "rt1", "refresh_token")
        assertEquals("token=rt1&client_id=app_1&token_type_hint=refresh_token", server.takeRequest().body.readUtf8())
        server.shutdown()
        TokenEndpoint(http).revoke(server.metadata(), "app_1", "rt1")   // the server is gone: still no exception
    }
}
