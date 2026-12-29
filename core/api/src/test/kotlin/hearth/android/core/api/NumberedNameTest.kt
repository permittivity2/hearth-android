package hearth.android.core.api

import org.junit.Assert.assertEquals
import org.junit.Test

class NumberedNameTest {
    @Test fun `a free name is kept, a taken one numbered like the suite`() {
        assertEquals("chart.png", NumberedName.free("chart.png", emptyList()))
        assertEquals("chart (2).png", NumberedName.free("chart.png", listOf("chart.png")))
        assertEquals("chart (3).png", NumberedName.free("chart.png", listOf("CHART.png", "chart (2).png")))
        assertEquals("README (2)", NumberedName.free("README", listOf("readme")))
        assertEquals(".env (2)", NumberedName.free(".env", listOf(".env")))
    }

    @Test fun `move and copy answers read the server's rows and failures`() {
        val r = HearthJson.decodeFromString(DriveMoveResult.serializer(), """{"ok": 1, "count": 1, "ids": [88], "source_ids": [57], "failed": [{"path": "Photos/b.jpg", "why": "there is already something called b.jpg there"}],
            "items": [{"id": 88, "parent_id": 12, "name": "a (2).jpg", "is_dir": false, "renamed": true, "source_id": 57}], "notice": "a.jpg copied to Albums."}""")
        assertEquals(true, r.ok); assertEquals(listOf(57L), r.sourceIds); assertEquals(true, r.items.single().renamed)
        assertEquals("b.jpg", r.failed.single().name); assertEquals(true, r.failed.single().nameTaken)
        assertEquals("""{"ids":[1,2],"to":"/","on_conflict":"rename"}""", HearthJson.encodeToString(DriveMoveRequest.serializer(), DriveMoveRequest(listOf(1, 2), null, "/", "rename")))
    }
}
