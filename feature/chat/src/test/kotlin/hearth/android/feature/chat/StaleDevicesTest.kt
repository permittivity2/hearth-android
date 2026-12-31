package hearth.android.feature.chat

import hearth.android.core.api.ApiError
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The stale-device rules of hearth-chat-core 0.1.1, with the relay's real answer shapes (hearth: lib/Hearth/Chat/App.pm). */
class StaleDevicesTest {
    // chat-devices as hearthd 0.141 answers it (device_out): every device of the account, revoked ones with revoked_at
    private val devicesAnswer = """{"devices":[""" +
        """{"device_id":"NEWdev","label":"Pixel","kind":"android","created_at":"2026-12-31T17:00:00Z","last_seen_at":"2026-12-31T17:01:00Z","revoked_at":null,"current":true},""" +
        """{"device_id":"OLDdev","label":"Pixel","kind":"android","created_at":"2026-12-30T10:00:00Z","last_seen_at":"2026-12-30T11:00:00Z","revoked_at":null,"current":false},""" +
        """{"device_id":"GONEdev","label":"Firefox on Linux","kind":"web","created_at":"2026-12-29T10:00:00Z","last_seen_at":null,"revoked_at":"2026-12-29T12:00:00Z","current":false}]}"""

    @Test fun theAnswerGoesToTheCoreAsItCameAndEachStaleIdIsRemoved() = runTest {
        val t = FakeTransport { m, p, _ -> if (m == "GET" && p == "/devices") devicesAnswer else if (m == "DELETE") """{"device_id":"OLDdev","revoked":true}""" else throw AssertionError("$m $p") }
        t.device = "NEWdev"
        var given: String? = null
        val removed = StaleDevices.prune(t) { answer -> given = answer; listOf("OLDdev") }
        assertEquals("the core gets the relay's answer byte for byte", devicesAnswer, given)
        assertEquals(listOf("OLDdev"), removed)
        assertEquals(listOf("GET /devices [NEWdev]", "DELETE /devices/OLDdev [NEWdev]"), t.calls)
    }

    @Test fun nothingStaleNothingRemoved() = runTest {
        val t = FakeTransport { m, _, _ -> if (m == "GET") devicesAnswer else throw AssertionError("no DELETE expected") }
        assertEquals(emptyList<String>(), StaleDevices.prune(t) { emptyList() })
        assertEquals(1, t.calls.size)
    }

    @Test fun aFailureIsThrownSoTheNextStartTriesAgain() = runTest {
        val t = FakeTransport { m, _, _ -> if (m == "GET") devicesAnswer else throw ApiError(0, "no connection") }
        val e = runCatching { StaleDevices.prune(t) { listOf("OLDdev", "OTHER") } }.exceptionOrNull()
        assertTrue(e is ApiError)
        assertEquals("it stops at the first failure", 2, t.calls.size)
    }

    @Test fun leftOutDevicesAreNamedByTheirAddress() {
        // chat-keypackages-claim as the relay answers it
        val claim = """{"key_packages":[{"address":"bob@example.com","device_id":"B1","key_package":"AAAA","last_resort":false},""" +
            """{"address":"bob@example.com","device_id":"B0","key_package":"AAAB","last_resort":true},{"address":"cat@example.com","device_id":"C1","key_package":"AAAC","last_resort":false}],"missing":[],"refused":[]}"""
        assertEquals(listOf("bob@example.com"), StaleDevices.skippedAddresses(claim, listOf("B0")))
        assertEquals(emptyList<String>(), StaleDevices.skippedAddresses(claim, emptyList()))
        assertEquals("bob@example.com has an old device that was left out.", StaleDevices.leftOutLine("bob@example.com"))
        // the add's commit body carries them as skipped_devices
        assertEquals(listOf("B0"), StaleDevices.skippedInBody("""{"epoch":3,"body":"AA==","added_devices":["C1"],"removed_devices":[],"welcomes":[],"skipped_devices":["B0"]}"""))
        assertEquals(emptyList<String>(), StaleDevices.skippedInBody("""{"epoch":3,"body":"AA=="}"""))
    }

    @Test fun theCoresRefusalsInPlainWords() {
        val reason = "refused: bob@example.com has no current chat device: none of the devices the relay holds for them is on their signed device list (they must set chat up again)"
        assertEquals("bob@example.com has not set chat up again on any current device.", StaleDevices.words(reason) { false })
        assertTrue(StaleDevices.words(reason) { it == "bob@example.com" }!!.contains("accept the new safety number first"))
        // the newer core names a new, unaccepted safety number itself
        assertTrue(StaleDevices.words("the safety number with bob@example.com changed (they may have set chat up again): accept it first, hearth-cli chat verify bob@example.com --accept-new-identity") { false }!!
            .startsWith("The safety number with bob@example.com changed"))
        assertNull(StaleDevices.words("mls: something else") { false })
    }
}
