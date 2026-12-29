package hearth.android.app

import hearth.android.app.home.SpaceText
import hearth.android.core.api.SpaceUse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "Your space" in words (0.9.0). */
class SpaceTextTest {
    @Test fun `used of the limit in binary units`() {
        assertEquals("4.2 GB of 100 GB", SpaceText.line(SpaceUse(usedBytes = (4.2 * 1024 * 1024 * 1024).toLong(), limitMb = 102400)))
        assertEquals("7.2 MB of 1 TB", SpaceText.line(SpaceUse(usedBytes = 7500800, limitMb = 1048576)))
    }
    @Test fun `no limit and not counted`() {
        assertEquals("420 MB · No limit", SpaceText.line(SpaceUse(usedBytes = 440401920, limitMb = 0, unlimited = true)))
        assertEquals("Not counted yet", SpaceText.line(SpaceUse(limitMb = 100)))
        assertNull(SpaceText.fraction(SpaceUse(usedBytes = 5, unlimited = true)))
    }
    @Test fun `the detail line and the bar`() {
        val u = SpaceUse(usedBytes = 50L * 1024 * 1024, limitMb = 100, ownLimit = true, messages = 53, countedAt = "2026-12-29T08:00:00Z")
        val now = java.time.Instant.parse("2026-12-29T08:05:00Z").toEpochMilli()
        assertEquals("53 messages · your own limit · counted " + hearth.android.core.ui.describeAge(java.time.Instant.parse("2026-12-29T08:00:00Z").toEpochMilli(), now), SpaceText.detail(u, now))
        assertEquals(0.5f, SpaceText.fraction(u)!!, 0.001f)
        assertEquals("1 file · the suite's default limit · over the limit", SpaceText.detail(SpaceUse(files = 1, over = true)))
    }
}
