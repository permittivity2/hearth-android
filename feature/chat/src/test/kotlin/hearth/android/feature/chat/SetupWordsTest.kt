package hearth.android.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/** The words of first use and of the reset (one sentence, one button). */
class SetupWordsTest {
    @Test fun firstUseIsOneSentenceAndOneButton() {
        assertEquals("Private chat", SetupWords.TITLE)
        assertEquals("Only the people in a chat can read it. Not even MailMasker.", SetupWords.sentence("MailMasker"))
        assertEquals("Set up chat", SetupWords.BUTTON)
    }

    @Test fun theResetSentenceLeadsToTheSameButton() {
        assertEquals("Chat has been reset. Set it up again.", ResetWords.BODY)
        assertEquals("Set up chat", ResetWords.BUTTON)
    }
}
