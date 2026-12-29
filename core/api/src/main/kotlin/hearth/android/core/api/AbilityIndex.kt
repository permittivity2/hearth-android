package hearth.android.core.api

import kotlinx.serialization.Serializable

/**
 * The live index `GET /api/v1` (`docs/api.md`, "The abilities"): what the token's account may use. The app keeps it
 * from sign-in and shows a feature only when the suite lists its abilities -- that is how the Chat tab appears
 * the day a suite grows a `chat` family.
 */
@Serializable
data class AbilityIndex(
    val version: String = "v1",
    val hearthd: String? = null,
    val abilities: List<Ability> = emptyList(),
) {
    private val byId: Map<String, Ability> by lazy { abilities.associateBy { it.id } }

    operator fun get(id: String): Ability? = byId[id]
    fun has(id: String): Boolean = id in byId
    fun hasAll(vararg ids: String): Boolean = ids.all { it in byId }

    /** The families the index knows: the first path segment under /api/v1 (mail, drive, notes, chat, ...). */
    val families: Set<String> by lazy { abilities.map { it.family }.filter { it.isNotEmpty() }.toSet() }

    fun hasFamily(family: String): Boolean = family in families

    /** The abilities of one family. */
    fun family(family: String): List<Ability> = abilities.filter { it.family == family }

    val hasMail: Boolean get() = hasAll(Abilities.Ids.MAILBOXES, Abilities.Ids.MAIL_LIST, Abilities.Ids.MAIL_READ)
    val hasDrive: Boolean get() = hasAll(Abilities.Ids.DRIVE_LIST, Abilities.Ids.DRIVE_DOWNLOAD)
    val hasNotes: Boolean get() = hasAll(Abilities.Ids.NOTES_LIST, Abilities.Ids.NOTES_GET)
    val hasChat: Boolean get() = hasFamily("chat")
    /** hearthd 0.126.0, the whole message: the .eml (mail-raw), one part by id (mail-part), the header section (mail-headers). */
    val hasMailRaw: Boolean get() = has(Abilities.Ids.MAIL_RAW)
    val hasMailPart: Boolean get() = has(Abilities.Ids.MAIL_PART)
    val hasMailHeaders: Boolean get() = has(Abilities.Ids.MAIL_HEADERS)

    companion object {
        val EMPTY = AbilityIndex()
        fun parse(json: String): AbilityIndex = HearthJson.decodeFromString(serializer(), json)
    }
}

@Serializable
data class Ability(
    val id: String,
    val title: String = "",
    val method: String = "GET",
    val path: String = "",
    val who: String = "signed-in",
    val scope: String? = null,
    val summary: String = "",
    val params: List<AbilityParam> = emptyList(),
) {
    /** The first path segment under /api/v1. */
    val family: String get() = path.removePrefix("/api/v1").removePrefix("/").substringBefore('/')

    fun param(name: String): AbilityParam? = params.firstOrNull { it.name == name }
    fun takes(name: String): Boolean = param(name) != null
}

@Serializable
data class AbilityParam(
    val name: String,
    val `in`: String = "query",
    val required: Boolean = false,
    val about: String = "",
)
