package hearth.android.feature.contacts

import hearth.android.core.api.Abilities
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.HearthClient
import hearth.android.core.api.HearthJson
import hearth.android.core.api.LooseBoolean
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/** The suite runs the address book (`contacts-*`, hearthd 0.97.0): the tab shows. */
val AbilityIndex.hasContacts: Boolean get() = hasAll(Abilities.Ids.CONTACTS_LIST, Abilities.Ids.CONTACTS_GET)

// ---- the API's shapes (docs/api.md "Contacts"; Hearth::Contacts::App _card_summary / _card_json) ----------------------

/** An email, a phone or a website: the value, its type (home, work, cell, ...) and whether it is the preferred one. */
@Serializable
data class Typed(
    val value: String = "",
    val type: String? = null,
    @Serializable(with = LooseBoolean::class) val pref: Boolean = false,
    val label: String? = null,
)

@Serializable
data class PostalAddress(
    val type: String? = null,
    val pobox: String? = null,
    val ext: String? = null,
    val street: String? = null,
    val city: String? = null,
    val region: String? = null,
    val code: String? = null,
    val country: String? = null,
    /** The whole address as the suite writes it on an envelope. */
    val text: String? = null,
) {
    /** One line per part, for the screen and for a map search. */
    fun lines(): String = text?.takeIf { it.isNotBlank() }
        ?: listOfNotNull(street?.takeIf { it.isNotBlank() }, listOfNotNull(city, region, code).filter { it.isNotBlank() }.joinToString(" ").takeIf { it.isNotBlank() }, country?.takeIf { it.isNotBlank() }).joinToString("\n")
}

@Serializable
data class NameParts(
    val prefix: String = "",
    val given: String = "",
    val additional: String = "",
    val family: String = "",
    val suffix: String = "",
)

/**
 * A card: the list's summary (uid, name, the first email and phone, every email and phone, org, title, nickname,
 * starred, labels, birthday, book, updated, etag) or, from `contacts-get`, the whole card (name parts, urls,
 * addresses, the note, ...). One class for both: the summary simply lacks the rest.
 */
@Serializable
data class Contact(
    val uid: String = "",
    val name: String = "",
    val email: String? = null,
    val tel: String? = null,
    val emails: List<Typed> = emptyList(),
    val tels: List<Typed> = emptyList(),
    val org: String? = null,
    val title: String? = null,
    val nickname: String? = null,
    @Serializable(with = LooseBoolean::class) val starred: Boolean = false,
    val labels: List<String> = emptyList(),
    val birthday: String? = null,
    @SerialName("has_photo") @Serializable(with = LooseBoolean::class) val hasPhoto: Boolean = false,
    val book: String? = null,
    val updated: String? = null,
    val etag: String? = null,
    val n: NameParts? = null,
    val urls: List<Typed> = emptyList(),
    val addresses: List<PostalAddress> = emptyList(),
    val note: String? = null,
    val trashed: String? = null,
) {
    /** Whether this is the whole card (contacts-get) rather than the list's summary. */
    val isFull: Boolean get() = n != null
    val shownName: String get() = name.ifBlank { firstEmail ?: firstTel ?: "(no name)" }
    val isLocal: Boolean get() = uid.startsWith(LOCAL_PREFIX)
    /** The preferred (else first) phone and email; the summary's `tel`/`email` are "" when there is none. */
    val firstTel: String? get() = (tels.firstOrNull { it.pref } ?: tels.firstOrNull())?.value?.takeIf { it.isNotBlank() } ?: tel?.takeIf { it.isNotBlank() }
    val firstEmail: String? get() = (emails.firstOrNull { it.pref } ?: emails.firstOrNull())?.value?.takeIf { it.isNotBlank() } ?: email?.takeIf { it.isNotBlank() }

    companion object { const val LOCAL_PREFIX = "local-" }
}

@Serializable
data class ContactsPage(
    val items: List<Contact> = emptyList(),
    val total: Int = 0,
    val offset: Int = 0,
    val limit: Int = 0,
    val next: Int? = null,
)

@Serializable data class ContactsTrash(val items: List<Contact> = emptyList(), val days: Int? = null)
@Serializable data class LabelCount(val name: String = "", val count: Int = 0)
@Serializable data class LabelsAnswer(val items: List<LabelCount> = emptyList(), val total: Int = 0)
@Serializable data class AddressBook(val slug: String = "", val name: String = "", val contacts: Int = 0)
@Serializable data class BooksAnswer(val items: List<AddressBook> = emptyList(), val total: Int = 0)
@Serializable data class StarAnswer(val uid: String = "", @Serializable(with = LooseBoolean::class) val starred: Boolean = false, val etag: String? = null)

@Serializable
data class TypedWrite(val value: String, val type: String? = null, val pref: Boolean? = null)

@Serializable
data class AddressWrite(
    val street: String? = null,
    val city: String? = null,
    val region: String? = null,
    val code: String? = null,
    val country: String? = null,
    val type: String? = null,
)

/**
 * The body of contacts-create and contacts-update: a key left null is not sent (the API keeps what the card has), a
 * list given replaces its list. [etag] refuses a change over a phone's with 409.
 */
@Serializable
data class ContactWrite(
    val given: String? = null,
    val family: String? = null,
    val prefix: String? = null,
    val additional: String? = null,
    val suffix: String? = null,
    val name: String? = null,
    val nickname: String? = null,
    val org: String? = null,
    val title: String? = null,
    val birthday: String? = null,
    val note: String? = null,
    val emails: List<TypedWrite>? = null,
    val tels: List<TypedWrite>? = null,
    val urls: List<TypedWrite>? = null,
    val addresses: List<AddressWrite>? = null,
    val labels: List<String>? = null,
    val starred: Boolean? = null,
    val etag: String? = null,
)

@Serializable data class ImportRequest(val text: String, val name: String? = null, val book: String? = null)
@Serializable
data class ImportResult(
    @Serializable(with = LooseBoolean::class) val ok: Boolean = false,
    val cards: Int = 0,
    val added: Int = 0,
    val existed: Int = 0,
    val failed: Int = 0,
    val book: String? = null,
)

/** The `contacts-*` abilities the app uses, the paths from the generated index. */
interface ContactsApi {
    @GET(Abilities.Paths.CONTACTS_LIST) suspend fun list(
        @Query("q") q: String? = null,
        @Query("label") label: String? = null,
        @Query("starred") starred: Int? = null,
        @Query("limit") limit: Int? = null,
        @Query("offset") offset: Int? = null,
    ): ContactsPage
    @GET(Abilities.Paths.CONTACTS_GET) suspend fun get(@Path("uid") uid: String): Contact
    @POST(Abilities.Paths.CONTACTS_CREATE) suspend fun create(@Body body: ContactWrite): Contact
    @PATCH(Abilities.Paths.CONTACTS_UPDATE) suspend fun update(@Path("uid") uid: String, @Body body: ContactWrite): Contact
    @DELETE(Abilities.Paths.CONTACTS_DELETE) suspend fun delete(@Path("uid") uid: String): JsonElement
    @GET(Abilities.Paths.CONTACTS_TRASH) suspend fun trash(): ContactsTrash
    @POST(Abilities.Paths.CONTACTS_RESTORE) suspend fun restore(@Path("uid") uid: String): Contact
    @GET(Abilities.Paths.CONTACTS_LABELS) suspend fun labels(): LabelsAnswer
    @GET(Abilities.Paths.ADDRESS_BOOKS) suspend fun books(): BooksAnswer
    @POST(Abilities.Paths.CONTACTS_STAR) suspend fun star(@Path("uid") uid: String): StarAnswer
    @DELETE(Abilities.Paths.CONTACTS_UNSTAR) suspend fun unstar(@Path("uid") uid: String): StarAnswer
    @POST(Abilities.Paths.CONTACTS_IMPORT) suspend fun import(@Body body: ImportRequest): ImportResult

    companion object {
        /** This module's Retrofit over the account's client (its bearer token and refresh included). */
        fun of(client: HearthClient): ContactsApi = Retrofit.Builder()
            .baseUrl(client.suite.apiBase)
            .client(client.http)
            .addConverterFactory(HearthJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(ContactsApi::class.java)
    }
}
