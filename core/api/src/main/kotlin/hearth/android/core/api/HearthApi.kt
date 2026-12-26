package hearth.android.core.api

import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * The JSON abilities the app uses, one function per ability, the path from the generated [Abilities.Paths] so the
 * index and the client cannot drift apart. Bytes in and out (downloads, uploads, attachments) are [HearthFiles].
 */
interface HearthApi {
    // ---- the index and the account ----
    @GET("/api/v1") suspend fun index(): AbilityIndex
    @GET(Abilities.Paths.ACCOUNT) suspend fun account(): Account
    @GET(Abilities.Paths.LIST_APPS) suspend fun connectedApps(): ConnectedApps

    // ---- mail ----
    @GET(Abilities.Paths.MAILBOXES) suspend fun mailboxes(): MailboxList
    @GET(Abilities.Paths.MAIL_LIST) suspend fun mailList(
        @Query("mailbox") mailbox: String,
        @Query("limit") limit: Int = 50,
        @Query("before") before: Long? = null,
        @Query("q") q: String? = null,
    ): MailPage
    @GET(Abilities.Paths.MAIL_READ) suspend fun mailRead(@Path("uid") uid: Long, @Query("mailbox") mailbox: String): MailMessage
    @POST(Abilities.Paths.MAIL_SEND) suspend fun mailSend(@Body body: SendMailRequest): SendMailResult
    @POST(Abilities.Paths.MAIL_MOVE) suspend fun mailMove(@Path("uid") uid: Long, @Body body: MoveMailRequest): MoveMailResult
    @POST(Abilities.Paths.MAIL_FLAG) suspend fun mailFlag(@Path("uid") uid: Long, @Body body: FlagMailRequest): FlagMailResult
    @DELETE(Abilities.Paths.MAIL_DELETE) suspend fun mailDelete(@Path("uid") uid: Long, @Query("mailbox") mailbox: String): DeleteMailResult

    // ---- drive (by id; the top folder has no id and is asked with none) ----
    @GET(Abilities.Paths.DRIVE_LIST) suspend fun driveList(@Query("id") id: Long? = null): DriveListing
    @POST(Abilities.Paths.DRIVE_MKDIR) suspend fun driveMkdir(@Body body: DriveMkdirRequest): DriveMkdirResult
    @POST(Abilities.Paths.DRIVE_RENAME) suspend fun driveRename(@Body body: DriveRenameRequest): DriveRenameResult
    @DELETE(Abilities.Paths.DRIVE_DELETE) suspend fun driveDelete(@Query("id") id: Long): DriveDeleteResult
    @POST(Abilities.Paths.DRIVE_SHARE) suspend fun driveShare(@Body body: DriveShareRequest): DriveShareResult

    // ---- notes ----
    @GET(Abilities.Paths.NOTES_LIST) suspend fun notesList(
        @Query("q") q: String? = null,
        @Query("notebook") notebook: String? = null,
        @Query("trash") trash: Int? = null,
    ): NotesList
    @GET(Abilities.Paths.NOTES_GET) suspend fun noteGet(@Path("id") id: Long): Note
    @POST(Abilities.Paths.NOTES_CREATE) suspend fun noteCreate(@Body body: NoteCreateRequest): Note
    @PUT(Abilities.Paths.NOTES_UPDATE) suspend fun noteUpdate(@Path("id") id: Long, @Body body: NoteUpdateRequest): Note
    @DELETE(Abilities.Paths.NOTES_DELETE) suspend fun noteDelete(@Path("id") id: Long): Note
    @POST(Abilities.Paths.NOTES_RESTORE) suspend fun noteRestore(@Path("id") id: Long): Note
    @GET(Abilities.Paths.NOTEBOOKS) suspend fun notebooks(): NotebooksList
}
