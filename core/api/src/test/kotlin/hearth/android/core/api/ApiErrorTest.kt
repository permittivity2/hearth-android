package hearth.android.core.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiErrorTest {
    @Test fun `takes the API's sentence as it is`() {
        val e = ApiError.from(404, """{"error": "no such folder"}""")
        assertEquals(404, e.status)
        assertEquals("no such folder", e.message)
        assertTrue(e.isNotFound)
    }

    @Test fun `keeps the rest of the body as details`() {
        val e = ApiError.from(409, """{"error": "stale revision", "current": {"note_id": 12, "revision": 4}}""")
        assertTrue(e.isConflict)
        assertNotNull(e.details?.get("current"))
    }

    @Test fun `says something plain for a body that is not the API's`() {
        assertEquals("not signed in", ApiError.from(401, "<html>nginx</html>").message)
        assertEquals("the suite did not answer (502)", ApiError.from(502, "").message)
        assertEquals("the server answered 418", ApiError.from(418, null).message)
    }
}
