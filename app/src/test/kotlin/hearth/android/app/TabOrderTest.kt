package hearth.android.app

import hearth.android.app.home.TabOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabOrderTest {
    private val all = listOf("mail", "calendar", "contacts", "drive", "notes", "search", "chat", "settings")

    @Test fun `the default order, Settings last`() {
        assertEquals(listOf("search", "mail", "chat", "calendar", "drive", "contacts", "notes", "settings"), TabOrder.arrange(all, null))
        // a suite without some features: the rest in the same order
        assertEquals(listOf("mail", "chat", "drive", "notes", "settings"), TabOrder.arrange(listOf("mail", "drive", "notes", "chat", "settings"), null))
    }

    @Test fun `a saved order is kept, a tab the suite dropped skipped, a new one added`() {
        val saved = listOf("mail", "notes", "search", "gone")
        assertEquals(listOf("mail", "notes", "search", "chat", "calendar", "drive", "contacts", "settings"), TabOrder.arrange(all, saved))
    }

    @Test fun `moving left and right, Settings never moves and nothing passes it`() {
        val shown = TabOrder.arrange(all, null)
        val m = TabOrder.move(shown, null, "mail", -1)
        assertEquals(listOf("mail", "search", "chat", "calendar", "drive", "contacts", "notes"), m)
        assertEquals(m + "settings", TabOrder.arrange(all, m))
        assertFalse(TabOrder.canMove(shown, "search", -1))
        assertFalse(TabOrder.canMove(shown, "notes", 1))
        assertFalse(TabOrder.canMove(shown, "settings", -1))
        assertTrue(TabOrder.canMove(shown, "notes", -1))
        // a refused move saves the order unchanged
        assertEquals(shown - "settings", TabOrder.move(shown, null, "notes", 1))
    }

    @Test fun `a tab hidden today keeps its memory`() {
        val saved = listOf("notes", "mail", "calendar")
        val shown = TabOrder.arrange(listOf("mail", "notes", "settings"), saved)
        assertEquals(listOf("notes", "mail", "settings"), shown)
        assertEquals(listOf("mail", "notes", "calendar"), TabOrder.move(shown, saved, "mail", -1))
    }

    @Test fun `encoded as a line`() {
        assertEquals(listOf("mail", "search"), TabOrder.decode(TabOrder.encode(listOf("mail", "search"))))
        assertNull(TabOrder.decode(""))
        assertNull(TabOrder.decode(null))
    }
}
