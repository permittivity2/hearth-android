package hearth.android.app.entry

import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The Entry Code's pure rules (no Android): what a code is, how it is hashed and checked, how long a wrong try waits, how
 * the entry timeout is typed. The JVM tests drive all of it. The code is a gate on the phone app, not encryption.
 */

/** The kinds of code: typed characters, or pictures picked in order from a grid of 24. Stored by [key]. */
enum class EntryKind(val key: String, val label: String, val pictures: Boolean) {
    TEXT("text", "Characters", false),
    ANIMALS("animals", "Animals", true),
    CARS("cars", "Cars and things that go", true),
    FOODS("foods", "Foods", true);

    companion object { fun of(key: String?): EntryKind? = entries.firstOrNull { it.key == key } }
}

object EntryRules {
    const val MIN = 4
    const val MAX_TEXT = 32
    const val MAX_PICTURES = 10

    /** What to fix, in plain words, or null when the code is fine. [picks] are stable picture names for a picture kind. */
    fun problem(kind: EntryKind, text: String, picks: List<String>, names: Set<String>): String? = if (kind.pictures) when {
        picks.size < MIN -> "Pick at least $MIN pictures."
        picks.size > MAX_PICTURES -> "Pick at most $MAX_PICTURES pictures."
        picks.any { it !in names } -> "Pick pictures from the grid."
        else -> null
    } else {
        val n = normalise(text).let { it.codePointCount(0, it.length) }
        when {
            n < MIN -> "A code has at least $MIN characters."
            n > MAX_TEXT -> "A code has at most $MAX_TEXT characters."
            else -> null
        }
    }

    fun normalise(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)

    /** The bytes that are hashed: the kind's key first, so a typed `a,b,c,d` is never the same as four picks. */
    fun secret(kind: EntryKind, text: String, picks: List<String>): String =
        if (kind.pictures) kind.key + ":" + picks.joinToString(",") else "text:" + normalise(text)
}

/** A stored hash: PBKDF2-HMAC-SHA256, a random salt. Cheap on purpose (it is a gate); the wrong-code wait does the rest. */
data class EntryHash(val salt: ByteArray, val iterations: Int, val hash: ByteArray) {
    fun matches(secret: String): Boolean = MessageDigest.isEqual(hash, EntryHashing.derive(secret, salt, iterations))
}

object EntryHashing {
    const val ITERATIONS = 60_000
    private val random = SecureRandom()

    fun derive(secret: String, salt: ByteArray, iterations: Int): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(secret.toCharArray(), salt, iterations, 256)).encoded

    fun create(secret: String, iterations: Int = ITERATIONS): EntryHash {
        val salt = ByteArray(16).also(random::nextBytes)
        return EntryHash(salt, iterations, derive(secret, salt, iterations))
    }
}

/**
 * What wrong tries cost. Three in a row wait 10 minutes; each wrong try after that waits longer. A right code starts the
 * count again.
 */
object WrongCodeWait {
    private const val MIN = 60_000L
    private const val HOUR = 60 * MIN
    private const val DAY = 24 * HOUR
    /** The wait after the 3rd, 4th, ... wrong try in a row. The last entry stands for every try after it. */
    val SCHEDULE: List<Long> = listOf(10 * MIN, HOUR, 12 * HOUR, DAY, 7 * DAY, 30 * DAY, 365 * DAY, 3650 * DAY, 36500 * DAY)

    const val FREE_TRIES = 2

    /** Milliseconds to wait once [failures] wrong tries in a row have happened (0 for the first two). */
    fun after(failures: Int): Long = if (failures <= FREE_TRIES) 0 else SCHEDULE[minOf(failures - FREE_TRIES, SCHEDULE.size) - 1]

    /**
     * How long is still to wait. The time waited is the LARGER of the wall clock's and the elapsed-realtime clock's, so a
     * wall clock set back cannot shorten a wait; elapsed realtime starts over at a reboot ([sameBoot] false), then only
     * the wall clock counts.
     */
    fun remaining(waitMillis: Long, startWall: Long, startElapsed: Long, sameBoot: Boolean, nowWall: Long, nowElapsed: Long): Long {
        if (waitMillis <= 0) return 0
        val byWall = nowWall - startWall
        val byElapsed = if (sameBoot) nowElapsed - startElapsed else 0L
        val waited = maxOf(byWall, byElapsed, 0L)
        return (waitMillis - waited).coerceAtLeast(0)
    }

    /** "9 min 40 s", "1 h 5 min", "3 days 2 h", "10 years" -- the countdown line. */
    fun say(ms: Long): String {
        val total = (ms + 999) / 1000
        if (total <= 0) return "a moment"
        val d = total / 86_400; val h = total % 86_400 / 3600; val m = total % 3600 / 60; val s = total % 60
        return when {
            d >= 365 * 2 -> "${d / 365} years"
            d >= 365 -> "1 year"
            d >= 60 -> "${d / 30} months"
            d >= 1 -> "$d day${if (d == 1L) "" else "s"}" + if (h > 0 && d < 7) " $h h" else ""
            h >= 1 -> "$h h" + if (m > 0) " $m min" else ""
            m >= 1 -> "$m min" + if (s > 0 && m < 10) " $s s" else ""
            else -> "$s s"
        }
    }
}

/** The entry timeout as a person types it: plain minutes (`90`) or units `w d h m` combined (`2d4h5m`), any case. */
object EntryTimeout {
    const val DEFAULT_MINUTES = 15L
    const val MAX_MINUTES = 40_320L   // 28 days
    /** The quick buttons. */
    val PRESETS: List<Pair<String, Long>> = listOf("1 minute" to 1L, "15 minutes" to 15L, "1 hour" to 60L, "1 day" to 1440L, "1 week" to 10_080L)

    sealed interface Parsed {
        data class Ok(val minutes: Long) : Parsed
        data class Bad(val why: String) : Parsed
    }

    fun parse(input: String, maxMinutes: Long = MAX_MINUTES): Parsed {
        val t = input.trim().lowercase().replace(" ", "")
        if (t.isEmpty()) return Parsed.Bad("Type how long, for example 90, 2h30m or 1d.")
        val minutes: Long
        if (t.all { it.isDigit() }) {
            minutes = t.toLongOrNull() ?: return Parsed.Bad("That is too long. The most is ${say(maxMinutes)}.")
        } else {
            val m = Regex("""(\d+)([wdhm])""")
            var pos = 0; var sum = 0L; val seen = HashSet<Char>()
            for (x in m.findAll(t)) {
                if (x.range.first != pos) return Parsed.Bad(BAD_SHAPE)
                val unit = x.groupValues[2][0]
                if (!seen.add(unit)) return Parsed.Bad("Each unit only once, for example 2d4h5m.")
                val n = x.groupValues[1].toLongOrNull() ?: return Parsed.Bad("That is too long. The most is ${say(maxMinutes)}.")
                val per = when (unit) { 'w' -> 10_080L; 'd' -> 1_440L; 'h' -> 60L; else -> 1L }
                if (n > maxMinutes) return Parsed.Bad("That is too long. The most is ${say(maxMinutes)}.")
                sum += n * per
                pos = x.range.last + 1
            }
            if (pos != t.length || seen.isEmpty()) return Parsed.Bad(BAD_SHAPE)
            minutes = sum
        }
        if (minutes < 1) return Parsed.Bad("At least 1 minute.")
        if (minutes > maxMinutes) return Parsed.Bad("That is too long. The most is ${say(maxMinutes)}.")
        return Parsed.Ok(minutes)
    }

    private const val BAD_SHAPE = "Use minutes (90) or units w, d, h, m (2d4h5m)."

    /** 20160 -> "2 weeks", 90 -> "1 h 30 min". */
    fun say(minutes: Long): String {
        val w = minutes / 10_080; val d = minutes % 10_080 / 1_440; val h = minutes % 1_440 / 60; val m = minutes % 60
        val parts = buildList {
            if (w > 0) add("$w week${if (w == 1L) "" else "s"}")
            if (d > 0) add("$d day${if (d == 1L) "" else "s"}")
            if (h > 0) add("$h h")
            if (m > 0) add("$m min")
        }
        return if (parts.isEmpty()) "0 min" else parts.joinToString(" ")
    }
}
