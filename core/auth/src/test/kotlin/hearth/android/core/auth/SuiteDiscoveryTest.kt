package hearth.android.core.auth

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SuiteDiscoveryTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    @Test fun `a Hearth suite - 401 on the index, the protected resource, the metadata`() = runTest {
        server.enqueue(json(401, """{"error": "not signed in"}""").setHeader("WWW-Authenticate", "Bearer"))
        val api = server.url("/").toString().removeSuffix("/")
        server.enqueue(json(200, """{"resource": "$api", "authorization_servers": ["$api"], "scopes_supported": ["read", "write", "offline_access"], "bearer_methods_supported": ["header"]}"""))
        server.enqueue(json(200, server.metadataJson()))
        val d = SuiteDiscovery(http).discover(server.suite())
        assertEquals("$api/oauth/authorize", d.oauth.authorizationEndpoint)
        assertEquals("$api/oauth/register", d.oauth.registrationEndpoint)
        assertEquals("/api/v1", server.takeRequest().path)
        assertEquals("/.well-known/oauth-protected-resource", server.takeRequest().path)
        assertEquals("/.well-known/oauth-authorization-server", server.takeRequest().path)
    }

    @Test fun `a host that is not a Hearth suite`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setBody("<html>nothing here</html>"))
        val e = try { SuiteDiscovery(http).discover(server.suite()); null } catch (e: NotAHearthSuite) { e }
        assertTrue(e!!.message!!.startsWith("example.test does not answer like a Hearth suite"))
    }

    @Test fun `an API without the protected-resource document names the hearthd needed`() = runTest {
        server.enqueue(json(401, """{"error": "not signed in"}""").setHeader("WWW-Authenticate", "Bearer"))
        server.enqueue(MockResponse().setResponseCode(404).setBody("{\"error\": \"no such ability\"}"))
        val e = try { SuiteDiscovery(http).discover(server.suite()); null } catch (e: NotAHearthSuite) { e }
        assertTrue(e!!.message!!.contains("hearthd 0.99"))
    }
}
