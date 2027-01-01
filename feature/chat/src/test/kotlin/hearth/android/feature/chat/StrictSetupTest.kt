package hearth.android.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The three steps of the strict setup (copy deck 9.1), driven without the native library: the core's normaliser is a stand-in with its documented behaviour. */
class StrictSetupTest {
    private val list = setOf("abacus", "zoning", "hurry", "mango", "river", "lemon")
    /** The core's rule in miniature: split at any non-letter, lowercase, every word on the list, 4 to 16 of them; a scanned payload's prefix is allowed. */
    private val normalise: (String) -> String = { t ->
        val body = t.trim().removePrefix("hearth-words:v1:")
        val w = body.lowercase().split(Regex("[^a-z]+")).filter { it.isNotEmpty() }
        require(w.size in 4..16 && w.all { it in list }) { "not words" }
        w.joinToString(" ")
    }
    private fun setup() = StrictSetup(listOf("abacus", "zoning", "hurry", "mango"), normalise)

    @Test fun threeStepsInOrder() {
        val s = setup()
        assertEquals(SetupStep.WORDS, s.step)
        assertEquals("abacus zoning hurry mango", s.line)
        // typing before "I saved them" does nothing
        assertNull(s.confirm("abacus zoning hurry mango")); assertEquals(SetupStep.WORDS, s.step)
        s.saved(); assertEquals(SetupStep.CONFIRM, s.step)
        assertNull(s.confirm("abacus zoning hurry mango")); assertEquals(SetupStep.READY, s.step)
    }

    @Test fun wrongWordsAreSaidWithTheDecksSentenceAndNeverNameTheWord() {
        val s = setup(); s.saved()
        for (typed in listOf("river lemon hurry mango", "abacus zoning hurry", "abacus zoning hurry mango river", "nonsense words here please", "")) {
            val why = s.confirm(typed)
            assertEquals("Those are not the same words. Look again.", why)
            assertEquals(SetupStep.CONFIRM, s.step)
            assertFalse(why!!.contains("abacus") || why.contains("mango"))
        }
    }

    @Test fun anyCaseAndSeparatorsAndAScannedSheetMatch() {
        for (typed in listOf("ABACUS Zoning hurry MANGO", "abacus, zoning; hurry - mango", "  abacus\nzoning\thurry mango  ", "hearth-words:v1:abacus-zoning-hurry-mango")) {
            val s = setup(); s.saved()
            assertNull(typed, s.confirm(typed)); assertEquals(SetupStep.READY, s.step)
        }
    }

    @Test fun lookAtTheWordsAgainGoesBackOnce() {
        val s = setup(); s.saved(); s.lookAgain()
        assertEquals(SetupStep.WORDS, s.step)
        s.lookAgain(); assertEquals(SetupStep.WORDS, s.step)
    }

    @Test fun theCopyIsTheDecks() {
        assertEquals("Your chat key", StrictCopy.S1_TITLE)
        assertEquals("These four words are the only key to your chats. Hearth cannot reset them.", StrictCopy.S1_BODY)
        assertEquals("Save to password manager", StrictCopy.S1_SAVE)
        assertEquals("Print recovery sheet", StrictCopy.S1_PRINT)
        assertEquals("I saved them", StrictCopy.S1_NEXT)
        assertEquals("Type them once", StrictCopy.S2_TITLE)
        assertEquals("To make sure you have them.", StrictCopy.S2_BODY)
        assertEquals("Chat is ready", StrictCopy.S3_TITLE)
        assertEquals("Without your four words or another device, your old chats cannot be read. You can start again.", StrictCopy.LOST_BODY)
        assertEquals("Start again", StrictCopy.LOST_BUTTON)
        assertEquals("Chat has been reset. Set it up again.", ResetWords.BODY)
        assertEquals("Set up chat", ResetWords.BUTTON)
    }

    @Test fun wordsEntryRefusesWhatIsNotWords() {
        assertEquals("abacus zoning hurry mango", WordsEntry.normalised("Abacus-Zoning-Hurry-Mango", normalise))
        assertNull(WordsEntry.normalised("402917", normalise))
        assertNull(WordsEntry.normalised("", normalise))
    }

    @Test fun thePasscodeRulesSayTenAnimalsWhenMinEqualsMax() {
        assertEquals("10", Passcodes.range(10, 10)); assertEquals("7 to 10", Passcodes.range(7, 10))
        assertEquals("3 of 10 chosen", Passcodes.countWords(3, 10, 10))
        assertNull(Passcodes.problem(PasscodeType.WORDS, "abacus zoning hurry mango", emptyList(), Rules.PHONE, emptyList()))
        assertEquals("Type your four words.", Passcodes.problem(PasscodeType.WORDS, " ", emptyList(), Rules.PHONE, emptyList()))
    }
}

/** What the recovery sheet says and what its QR holds (deck 9.2). The drawing itself is checked on the emulator. */
class SheetContentTest {
    private val sheet = RecoverySheetData(
        title = "Hearth chat recovery sheet", words = listOf("abacus", "zoning", "hurry", "mango"), wordsLine = "abacus zoning hurry mango",
        qrPayload = "hearth-words:v1:abacus-zoning-hurry-mango", warning = "Keep it somewhere safe. Anyone with this sheet and your Hearth password can read your chats.",
        madeOn = "Made on 2026-12-31 for ann@example.com",
    )

    @Test fun theSheetReadsTitleFourNumberedWordsWarningAndDate() {
        val lines = SheetContent.lines(sheet)
        assertEquals("Hearth chat recovery sheet", lines.first())
        assertEquals(listOf("1.  abacus", "2.  zoning", "3.  hurry", "4.  mango"), lines.filter { it.matches(Regex("\\d\\.  .*")) })
        assertTrue(lines.contains(StrictCopy.SHEET_LINE))
        assertEquals("Made on 2026-12-31 for ann@example.com", lines.last())
    }

    @Test fun theQrHoldsExactlyTheCoresPayload() {
        assertEquals("hearth-words:v1:abacus-zoning-hurry-mango", SheetContent.qr(sheet))
        // and nothing else: no address, no date, no password
        assertFalse(SheetContent.qr(sheet).contains("@") || SheetContent.qr(sheet).contains("2026"))
    }

    @Test fun theDateIsIso() { assertEquals("2026-12-31", SheetContent.date(java.time.LocalDate.of(2026, 12, 31))) }
}
