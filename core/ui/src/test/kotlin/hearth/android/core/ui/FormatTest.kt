package hearth.android.core.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneOffset

class FormatTest {
    @Test fun `a cache's age in words`() {
        val now = 1_766_750_400_000L   // 2026-12-26 12:00 UTC
        assertEquals("never", describeAge(null, now))
        assertEquals("just now", describeAge(now - 20_000, now))
        assertEquals("4 min ago", describeAge(now - 4 * 60_000, now))
        assertEquals("2 h ago", describeAge(now - 2 * 3_600_000, now))
        assertEquals("yesterday", describeAge(now - 30 * 3_600_000, now))
        assertEquals("20 Dec", describeAge(now - 6 * 24 * 3_600_000, now, ZoneOffset.UTC))
    }

    @Test fun `what the quick view takes`() {
        assertEquals("image", quickViewKind("a.JPG", null, null))
        assertEquals("image", quickViewKind("x", "image", null))
        assertEquals("pdf", quickViewKind("report.pdf", null, "application/pdf"))
        assertEquals("pdf", quickViewKind("x", null, "application/pdf"))
        assertEquals(null, quickViewKind("notes.txt", "text", "text/plain"))
        assertEquals(null, quickViewKind("movie.mp4", "video", null))
    }
}
