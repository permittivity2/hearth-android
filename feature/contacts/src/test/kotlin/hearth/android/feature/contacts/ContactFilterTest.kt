package hearth.android.feature.contacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactFilterTest {
    private val ann = Contact(uid = "1", name = "Ann Other", org = "Acme", tels = listOf(Typed("+1 (555) 010-0100", "cell")), emails = listOf(Typed("ann@example.com")), labels = listOf("Friends"), starred = true)
    private val zoe = Contact(uid = "2", name = "Zoë Été")
    private val num = Contact(uid = "3", name = "42 Club")
    private val bob = Contact(uid = "4", name = "bob", labels = listOf("Work"))

    @Test fun `search by name, company, email, label and digits of a phone, accents folded`() {
        assertTrue(ContactFilter.matches(ann, "ann acme"))
        assertTrue(ContactFilter.matches(ann, "example.com"))
        assertTrue(ContactFilter.matches(ann, "5550100"))
        assertTrue(ContactFilter.matches(ann, "friends"))
        assertTrue(ContactFilter.matches(zoe, "zoe ete"))
        assertFalse(ContactFilter.matches(ann, "ann bob"))
    }

    @Test fun `filters by label and favorites, sorted with signs and digits last`() {
        val all = listOf(zoe, num, bob, ann)
        assertEquals(listOf("Ann Other", "bob", "Zoë Été", "42 Club"), ContactFilter.apply(all, "", null, false).map { it.name })
        assertEquals(listOf("bob"), ContactFilter.apply(all, "", "Work", false).map { it.name })
        assertEquals(listOf("Ann Other"), ContactFilter.apply(all, "", null, true).map { it.name })
        assertEquals(listOf("Friends" to 1, "Work" to 1), ContactFilter.labels(all + Contact(uid = "s", labels = listOf("Starred"))).map { it.name to it.count })
    }

    @Test fun `sections put favorites first and a header per letter, and the bar jumps to the next letter that has cards`() {
        val sorted = ContactFilter.apply(listOf(zoe, num, bob, ann), "", null, false)
        val s = ContactFilter.sections(sorted, showFavorites = true)
        val titles = s.rows.map { when (it) { is ContactFilter.Row.Header -> "[${it.title}]"; is ContactFilter.Row.Card -> it.contact.name } }
        assertEquals(listOf("[Favorites]", "Ann Other", "[A]", "Ann Other", "[B]", "bob", "[Z]", "Zoë Été", "[#]", "42 Club"), titles)
        val bar = ContactFilter.bar(true)
        assertEquals('★', bar.first()); assertEquals('#', bar.last())
        assertEquals(s.letters['B'], ContactFilter.jumpIndex(s, 'B', bar))
        assertEquals(s.letters['Z'], ContactFilter.jumpIndex(s, 'M', bar))
        assertEquals(0, ContactFilter.jumpIndex(s, '★', bar))
    }

    @Test fun `initials and birthdays in words`() {
        assertEquals("AO", ContactFilter.initials(ann))
        assertEquals("B", ContactFilter.initials(bob))
        assertEquals("?", ContactFilter.initials(Contact(uid = "x")))
        assertTrue(ContactKinds.birthday("1980-05-06")!!.matches(Regex("6 \\S+ 1980")))
        assertTrue(ContactKinds.birthday("--05-06")!!.matches(Regex("6 \\S+")))
        assertEquals("Mobile", ContactKinds.word(ContactKinds.TEL, "cell"))
        assertEquals("Work", ContactKinds.word(ContactKinds.TEL, "WORK,voice"))
    }

    @Test fun `the form round-trips a card and drops empty rows`() {
        val c = Contact(uid = "1", name = "Ann Other", n = NameParts(given = "Ann", family = "Other"), tels = listOf(Typed("1", "cell"), Typed("2", "work")), emails = emptyList(),
            addresses = listOf(PostalAddress(type = "home", street = "1 Main", city = "Austin")), labels = listOf("Friends", "Starred"), birthday = "1980-05-06")
        val f = ContactForm.of(c)
        assertEquals("Ann", f.given); assertEquals("Friends", f.labels); assertEquals(listOf("" to "home"), f.emails)
        val w = f.toWrite("\"e\"")
        assertEquals(listOf("1", "2"), w.tels!!.map { it.value }); assertEquals(true, w.tels!![0].pref); assertEquals(false, w.tels!![1].pref)
        assertEquals(emptyList<TypedWrite>(), w.emails)
        assertEquals("Austin", w.addresses!!.single().city)
        assertEquals(listOf("Friends"), w.labels)
        assertEquals("\"e\"", w.etag)
        assertFalse(f.copy(birthday = "May 6").birthdayOk); assertTrue(f.copy(birthday = "--05-06").birthdayOk)
        assertTrue(ContactForm().isEmpty)
    }

    @Test fun `a write laid over a card renames it from its parts`() {
        val c = ContactOps.applyWrite(Contact(uid = "1", name = "Old"), ContactWrite(given = "New", family = "Name", tels = listOf(TypedWrite("9", "cell", true))))
        assertEquals("New Name", c.name); assertEquals("9", c.tel)
        assertEquals("Solo", ContactOps.applyWrite(Contact(uid = "1"), ContactWrite(name = "Solo")).name)
    }
}
