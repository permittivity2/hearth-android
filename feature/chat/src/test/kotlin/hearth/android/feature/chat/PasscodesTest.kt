package hearth.android.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The passcode rules as the screens use them (the core's numbers for the phones: 6 / 12 / 7-10). */
class PasscodesTest {
    private val rules = Rules.PHONE
    private val animals = ANIMAL_ICONS.keys.toList()
    private fun pin(t: String) = Passcodes.problem(PasscodeType.PIN, t, emptyList(), rules, animals)
    private fun phrase(t: String) = Passcodes.problem(PasscodeType.PASSPHRASE, t, emptyList(), rules, animals)
    private fun picks(p: List<String>) = Passcodes.problem(PasscodeType.ANIMALS, "", p, rules, animals)

    @Test fun theTwentyFourAnimalsInTheCoresOrder() {
        assertEquals(listOf("dog", "cat", "gerbil", "hamster", "monkey", "elephant", "giraffe", "penguin", "badger", "lion", "water-buffalo", "snake",
            "butterfly", "ant", "grasshopper", "scorpion", "raccoon", "marmot", "turkey", "black-bear", "camel-spider", "octopus", "owl", "frog"), animals)
        assertEquals("Water buffalo", animalLabel("water-buffalo"))
        assertEquals("Black bear", animalLabel("black-bear"))
        // every drawing has its own ground colour (the look-alikes are told apart by colour and an object)
        assertEquals(24, ANIMAL_ICONS.values.map { it.ground }.toSet().size)
    }

    @Test fun aPinIsSixDigitsOrMore() {
        assertEquals("A PIN has at least 6 digits.", pin("12345"))
        assertEquals("A PIN is digits only.", pin("12345a"))
        assertNull(pin("402917"))
        assertNull(pin("4029173355"))
    }

    @Test fun aPassphraseIsTwelveCharactersCountedAsPeopleSeeThem() {
        assertEquals("A passphrase has at least 12 characters.", phrase("short words"))
        assertNull(phrase("correct horse"))
        // é typed as e + combining accent counts once after NFC
        assertEquals("A passphrase has at least 12 characters.", phrase("café au lai"))
        assertNull(phrase("café au lait"))
    }

    @Test fun animalsSevenToTenInOrderNoRepeats() {
        assertEquals("Pick at least 7 animals, in an order you will remember.", picks(animals.take(6)))
        assertNull(picks(animals.take(7)))
        assertNull(picks(animals.take(10)))
        assertEquals("Pick at most 10 animals.", picks(animals.take(11)))
        assertEquals("Each animal at most once.", picks(listOf("dog", "cat", "dog", "owl", "frog", "lion", "ant")))
        assertEquals("Pick animals from the grid.", picks(listOf("dog", "cat", "unicorn", "owl", "frog", "lion", "ant")))
    }

    @Test fun thePicksAreTheCoresIndexesInTheOrderPicked() {
        val b = Passcodes.indexes(listOf("frog", "dog", "water-buffalo", "owl", "cat", "ant", "lion"), animals)
        assertEquals(listOf(23, 0, 10, 22, 1, 13, 9), b.map { it.toInt() })
    }

    @Test fun theGridIsAPermutationAndShufflesEveryTime() {
        val seen = HashSet<List<Int>>()
        repeat(50) {
            val o = Passcodes.shuffle(24)
            assertEquals((0 until 24).toList(), o.sorted())
            seen.add(o)
        }
        assertTrue("50 shuffles of 24 should all differ", seen.size >= 49)
        // every animal reaches the first place sometimes (no fixed position)
        val first = (1..2000).map { Passcodes.shuffle(24)[0] }.toSet()
        assertEquals(24, first.size)
    }

    @Test fun theWordsOfStrengthAndWaiting() {
        assertEquals("weak", Passcodes.strength(19.9)); assertEquals("fair", Passcodes.strength(25.0))
        assertEquals("good", Passcodes.strength(30.7)); assertEquals("strong", Passcodes.strength(45.0))
        assertEquals("30 s", Passcodes.duration(30_000)); assertEquals("5 min", Passcodes.duration(300_000)); assertEquals("1 h", Passcodes.duration(3_600_000))
        assertNotEquals(Passcodes.words(PasscodeType.ANIMALS, rules).second, Passcodes.words(PasscodeType.PIN, rules).second)
        assertEquals("7 to 10 animals from a grid, in order", Passcodes.words(PasscodeType.ANIMALS, rules).second)
    }

    @Test fun theAlphaWordsAreTheCoresVerbatim() {
        assertEquals("Hearth Chat is alpha software. Use it at your own risk: messages can be lost, and it can change or break without notice.", AlphaPage.NOTICE_FALLBACK)
        assertEquals("What does alpha mean?", AlphaPage.LINK_FALLBACK)
    }
}
