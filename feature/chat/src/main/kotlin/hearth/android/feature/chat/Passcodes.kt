package hearth.android.feature.chat

import java.security.SecureRandom
import java.text.Normalizer

/**
 * The Hearth passcode on the phone (Gardner, 2026-12-30): a PIN (6+ digits), a passphrase (12+ characters) or the
 * animal grid (7 to 10 of the 24 animals, in order, no repeats). The numbers come from the core
 * (`passcodeRules()`); the store enforces them itself, this only says in words what to fix before asking it.
 * Pure Kotlin: the JVM tests drive it without the native library.
 */
enum class PasscodeType { PIN, PASSPHRASE, ANIMALS, WORDS }

/** The minimums (the core's `PasscodeRules`, copied so the screens and the tests need no native call to read them). */
data class Rules(val minPin: Int, val minPassphrase: Int, val minAnimals: Int, val maxAnimals: Int, val freeAttempts: Int = 4, val minWipeAfter: Int = 3) {
    companion object {
        /** The phones' rules as hearth-chat-core 0.1.0 states them; the app reads the core's own at run time. */
        val PHONE = Rules(minPin = 6, minPassphrase = 12, minAnimals = 7, maxAnimals = 10, minWipeAfter = 5)
    }
}

object Passcodes {
    /** What the person must fix, in words, or null when the store will take it. */
    fun problem(type: PasscodeType, text: String, picks: List<String>, rules: Rules, animals: List<String>): String? = when (type) {
        // the core's own check (its list, its shape) runs where the words are read (PasscodeEntryState); here only "nothing typed"
        PasscodeType.WORDS -> if (text.isBlank()) "Type your four words." else null
        PasscodeType.PIN -> when {
            !text.all { it in '0'..'9' } -> "A PIN is digits only."
            text.length < rules.minPin -> "A PIN has at least ${rules.minPin} digits."
            else -> null
        }
        PasscodeType.PASSPHRASE -> {
            val n = Normalizer.normalize(text, Normalizer.Form.NFC).codePointCount(0, Normalizer.normalize(text, Normalizer.Form.NFC).length)
            if (n < rules.minPassphrase) "A passphrase has at least ${rules.minPassphrase} characters." else null
        }
        PasscodeType.ANIMALS -> when {
            picks.toSet().size != picks.size -> "Each animal at most once."
            picks.any { it !in animals } -> "Pick animals from the grid."
            picks.size < rules.minAnimals -> "Pick at least ${rules.minAnimals} animals, in an order you will remember."
            picks.size > rules.maxAnimals -> "Pick at most ${rules.maxAnimals} animals."
            else -> null
        }
    }

    /** The kinds as the setup offers them, each with its hint. */
    fun words(type: PasscodeType, rules: Rules): Pair<String, String> = when (type) {
        PasscodeType.WORDS -> "Four words" to "the four words Hearth made for you"

        PasscodeType.PIN -> "PIN" to "${rules.minPin} or more digits"
        PasscodeType.PASSPHRASE -> "Passphrase" to "${rules.minPassphrase} or more characters; a few unrelated words are easy to remember"
        PasscodeType.ANIMALS -> "Animals" to "${rules.minAnimals} to ${rules.maxAnimals} animals from a grid, in order"
    }

    /** The words of the strength line (the web client's thresholds). */
    fun strength(bits: Double): String = when {
        bits < 20 -> "weak"
        bits < 30 -> "fair"
        bits < 45 -> "good"
        else -> "strong"
    }

    /** The picks as the core wants them: indexes into its fixed animal order. */
    fun indexes(picks: List<String>, animals: List<String>): ByteArray = ByteArray(picks.size) { animals.indexOf(picks[it]).toByte() }

    /** A uniformly random order of 0 until n (Fisher-Yates on SecureRandom): the grid is shuffled every time it is shown. */
    fun shuffle(n: Int, random: java.util.Random = SecureRandom()): List<Int> {
        val a = MutableList(n) { it }
        for (i in n - 1 downTo 1) { val j = random.nextInt(i + 1); val t = a[i]; a[i] = a[j]; a[j] = t }
        return a
    }

    /** "3 of 7 to 10 chosen": what the grid says (and TalkBack reads) about the picks while they are hidden. */
    fun countWords(n: Int, min: Int, max: Int): String = if (n == 0) "No animals chosen yet" else "$n of ${range(min, max)} chosen"
    /** "10" when the rule is exactly ten (the strict rule), else "7 to 10". */
    fun range(min: Int, max: Int): String = if (min == max) "$min" else "$min to $max"

    /** The line above the grid: the count, or -- only with "Show my picks" -- the picks in order. */
    fun picksLine(picks: List<String>, show: Boolean, min: Int, max: Int): String =
        if (show && picks.isNotEmpty()) countWords(picks.size, min, max) + ": " + picks.mapIndexed { i, a -> "${i + 1}. ${animalLabel(a)}" }.joinToString("   ")
        else countWords(picks.size, min, max)

    /** "30 s", "5 min", "1 h": the wait after wrong passcodes. */
    fun duration(ms: Long): String {
        val s = (ms + 999) / 1000
        return when {
            s < 60 -> "$s s"
            s < 3600 -> "${(s + 59) / 60} min"
            else -> "${(s + 3599) / 3600} h"
        }
    }
}

/** The windows of the app lock, in the person's words. */
object LockWords {
    val WINDOWS = listOf("every-open" to "Every time I open chat", "daily" to "Once a day", "weekly" to "Once a week")
    /** "Erase chat on this phone after wrong passcodes": off by default. */
    val WIPES = listOf(0 to "Never (wrong guesses only wait longer and longer)", 5 to "After 5 wrong passcodes in a row", 10 to "After 10", 20 to "After 20")
}
