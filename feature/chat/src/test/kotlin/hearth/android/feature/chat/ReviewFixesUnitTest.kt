package hearth.android.feature.chat

import hearth.android.core.api.ApiError
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fixes of the independent review (fable-4), the parts that need no phone. */
class ReviewFixesUnitTest {
    @Test fun onlyA404SaysThereIsNoIdentity() = runTest {
        assertEquals(IdentityCheck.EXISTS, IdentityCheck.of { true })
        assertEquals(IdentityCheck.NONE, IdentityCheck.of { false })
        assertEquals(IdentityCheck.UNKNOWN, IdentityCheck.of { throw ApiError(503, "the suite did not answer (503)") })
        assertEquals(IdentityCheck.UNKNOWN, IdentityCheck.of { throw ApiError(0, "no connection") })
        assertEquals(IdentityCheck.UNKNOWN, IdentityCheck.of { throw java.io.IOException("timeout") })
        assertTrue(IdentityCheck.WORDS.startsWith("Could not check whether chat is already set up on this account: try again."))
    }

    @Test fun pendingRemovalsAreKeptUntilTheRelayConfirms() = runTest {
        val marks = MemMarks()
        PendingRemovals.add(marks, "example.com", "DEV1")
        PendingRemovals.add(marks, "example.com", "DEV2")
        var mode = "offline"
        val t = FakeTransport { m, p, _ ->
            assertEquals("DELETE", m)
            when (mode) {
                "offline" -> throw ApiError(0, "no connection")
                "gone" -> if (p.endsWith("DEV1")) throw ApiError(404, "no such device") else """{"device_id":"DEV2","revoked":true}"""
                else -> throw ApiError(503, "down")
            }
        }
        assertEquals(setOf("DEV1", "DEV2"), PendingRemovals.retry(marks, "example.com", t))
        mode = "5xx"
        assertEquals("a 5xx keeps them", setOf("DEV1", "DEV2"), PendingRemovals.retry(marks, "example.com", t))
        mode = "gone"
        assertEquals("a 404 (already gone) and a 2xx clear them", emptySet<String>(), PendingRemovals.retry(marks, "example.com", t))
        assertEquals(emptySet<String>(), marks.pendingRemovals("example.com"))
        assertEquals(listOf("DELETE /devices/DEV1", "DELETE /devices/DEV2"), t.calls.takeLast(2))
    }

    @Test fun theDefaultDeviceNameIsNeutral() {
        assertEquals("Android phone", ChatSession.DEFAULT_LABEL)
    }
}
