package hearth.android.feature.chat

/**
 * Chat release 1, strict setup (copy deck `setup-copy.md` section 9): Hearth makes the passcode -- four random words
 * from the core's generator, never typed in by the person, never stored by Hearth anywhere (not in a note, not on the
 * server, not in a backup). Three steps, one idea each. Pure Kotlin: the core's calls come in as functions, so the JVM
 * tests drive the whole sequence without the native library.
 */
object StrictCopy {
    const val S1_TITLE = "Your chat key"
    const val S1_BODY = "These four words are the only key to your chats. Hearth cannot reset them."
    const val S1_SAVE = "Save to password manager"
    const val S1_PRINT = "Print recovery sheet"
    const val S1_NEXT = "I saved them"
    const val S2_TITLE = "Type them once"
    const val S2_BODY = "To make sure you have them."
    const val S2_ERR = "Those are not the same words. Look again."
    const val S3_TITLE = "Chat is ready"
    /** Deck 9.3 says "Face ID (or your phone's lock) opens it from now on"; that lock is release 4. Until then the words open it. */
    const val S3_BODY = "Chat asks for your four words when you open it, as often as you chose. Face ID or your phone's lock comes in a later version."
    const val LOST_BODY = "Without your four words or another device, your old chats cannot be read. You can start again."
    const val LOST_BUTTON = "Start again"
    const val SHEET_TITLE = "Hearth chat recovery sheet"
    const val SHEET_LINE = "Keep it somewhere safe. Anyone with this sheet and your Hearth password can read your chats."

    /** What the save button says after it ran (the words are never named). */
    const val SAVED_OK = "Saved. Keep the recovery sheet too."
    const val SAVE_FALLBACK = "Your phone has no password manager that takes this directly. The words were copied: paste them into your password manager now, then clear the clipboard."
    const val SHOW = "Show the words"
    const val HIDE = "Hide the words"
}

enum class SetupStep { WORDS, CONFIRM, READY }

/**
 * The state of one strict setup. [words] come from the core's generator; [normalise] is the core's normaliser (it
 * throws on text that is not words of the list). The typed check compares the normalised text with the words.
 */
class StrictSetup(
    val words: List<String>,
    private val normalise: (String) -> String,
    step: SetupStep = SetupStep.WORDS,
) {
    var step: SetupStep = step
        private set
    /** The words on one line, as the passcode text and as a password manager gets them. */
    val line: String get() = words.joinToString(" ")

    /** "I saved them": on to typing them once. Only from the first step. */
    fun saved() { if (step == SetupStep.WORDS) step = SetupStep.CONFIRM }

    /** Back to the words (the person wants to look again). */
    fun lookAgain() { if (step == SetupStep.CONFIRM) step = SetupStep.WORDS }

    /** True when what was typed is these words (any separators, any case, a scanned sheet's payload too). */
    fun matches(typed: String): Boolean = try { normalise(typed) == line } catch (e: Throwable) { false }

    /** The typed check: on a match the step moves on and null comes back; else the deck's sentence (never the words). */
    fun confirm(typed: String): String? {
        if (step != SetupStep.CONFIRM) return null
        if (!matches(typed)) return StrictCopy.S2_ERR
        step = SetupStep.READY
        return null
    }
}

/** The passcode text for a typed entry of words ("Use my words"): the core's normal form, or null when it is not words. */
object WordsEntry {
    fun normalised(typed: String, normalise: (String) -> String): String? = try { normalise(typed).takeIf { it.isNotBlank() } } catch (e: Throwable) { null }
    const val NOT_WORDS = "These are not the four words. Check them against your recovery sheet or password manager."
}

/**
 * What the recovery sheet says (deck 9.2): the core's [RecoverySheetData] (its own wording and QR payload) laid out as
 * text lines, plus the QR's payload to draw. The print path and the tests share it, so what is tested is what prints.
 */
data class RecoverySheetData(
    val title: String,
    val words: List<String>,
    val wordsLine: String,
    val qrPayload: String,
    val warning: String,
    val madeOn: String,
)

object SheetContent {
    /** The printed text in order, the QR aside. */
    fun lines(s: RecoverySheetData): List<String> = listOf(s.title, "") + s.words.mapIndexed { i, w -> "${i + 1}.  $w" } + listOf("", s.warning, "", s.madeOn)

    /** The exact text the QR holds: only the core's payload (`hearth-words:v1:` and the words, hyphenated). */
    fun qr(s: RecoverySheetData): String = s.qrPayload

    /** The day the sheet is made, as the core wants it. */
    fun date(now: java.time.LocalDate = java.time.LocalDate.now()): String = now.toString()
}
