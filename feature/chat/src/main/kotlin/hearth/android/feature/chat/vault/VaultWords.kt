package hearth.android.feature.chat.vault

import com.silverliningsllc.hearth.chat.core.Passcode

/** The core's four-word calls (unwired from chat since 0.20.0; the Vault enrolment, step V2b, uses them). */
object VaultWords {
    /** The core's normal form of typed words (any separators, any case, a scanned payload too); throws when they are not words of its list. */
    fun normalise(typed: String): String = com.silverliningsllc.hearth.chat.core.normalizePasscodeWords(typed)
    /** Four fresh words from the core's generator. The app never makes words itself. */
    fun generate(): List<String> = com.silverliningsllc.hearth.chat.core.generatePasscodeWords()
    /** The recovery sheet's content, in the core's words and with its QR payload. */
    fun sheet(words: List<String>, address: String, date: String): RecoverySheetData =
        com.silverliningsllc.hearth.chat.core.recoverySheet(words, address, date).let { RecoverySheetData(it.title, it.words, it.wordsLine, it.qrPayload, it.warning, it.madeOn) }
}
