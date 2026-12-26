package hearth.android.core.api

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class RefreshingAuthenticatorTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    /** A provider that hands out `old`, then `new` after one refresh, and counts the refreshes. */
    private class Rotating : AccessTokenProvider {
        var token = "old"; var refreshes = 0
        override fun currentAccessToken() = token
        override fun refreshAfter401(failed: String?): String? { refreshes++; if (failed == "old") token = "new"; return token }
    }

    @Test fun `a 401 is retried once with the refreshed token`() = runTest {
        server.enqueue(error(401, "not signed in"))
        server.enqueue(json(200, """{"account_id": 1, "email": "you@example.com"}"""))
        val tokens = Rotating()
        val client = HearthClient(server.suite(), tokens, userAgent = "test")
        val a = apiCall { client.api.account() }
        assertEquals("you@example.com", a.email)
        assertEquals("Bearer old", server.takeRequest().getHeader("Authorization"))
        assertEquals("Bearer new", server.takeRequest().getHeader("Authorization"))
        assertEquals(1, tokens.refreshes)
    }

    @Test fun `a second 401 gives up with the API's words`() = runTest {
        server.enqueue(error(401, "not signed in"))
        server.enqueue(error(401, "not signed in"))
        val tokens = Rotating()
        val client = HearthClient(server.suite(), tokens, userAgent = "test")
        val e = try { apiCall { client.api.account() }; null } catch (e: ApiError) { e }
        assertEquals(401, e!!.status)
        assertEquals(2, server.requestCount)
    }

    @Test fun `a refresh that says signed out stops the retry`() = runTest {
        server.enqueue(error(401, "not signed in"))
        val signedOut = object : AccessTokenProvider { override fun currentAccessToken() = "old"; override fun refreshAfter401(failed: String?): String? = null }
        val e = try { apiCall { HearthClient(server.suite(), signedOut, userAgent = "test").api.account() }; null } catch (e: ApiError) { e }
        assertEquals(401, e!!.status)
        assertEquals(1, server.requestCount)
    }
}
