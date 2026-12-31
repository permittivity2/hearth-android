package hearth.android.core.api

import kotlinx.serialization.json.JsonElement
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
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

    // ---- invites (Invites.kt) ----
    @GET(Abilities.Paths.INVITES) suspend fun invites(): InvitesAnswer
    @POST(Abilities.Paths.INVITE_SEND) suspend fun inviteSend(@Body body: InviteSendRequest): InviteSendResult
    @DELETE(Abilities.Paths.INVITE_REVOKE) suspend fun inviteRevoke(@Path("id") id: Long): InviteRevokeResult

    // ---- mail ----
    @GET(Abilities.Paths.MAILBOXES) suspend fun mailboxes(): MailboxList
    @GET(Abilities.Paths.MAIL_LIST) suspend fun mailList(
        @Query("mailbox") mailbox: String,
        @Query("limit") limit: Int = 50,
        @Query("before") before: Long? = null,
        @Query("q") q: String? = null,
        /** hearthd 0.122.0: 1 lists the unread ones only (IMAP UNSEEN); sent only when the index lists the parameter. */
        @Query("unseen") unseen: Int? = null,
    ): MailPage
    @GET(Abilities.Paths.MAIL_READ) suspend fun mailRead(@Path("uid") uid: Long, @Query("mailbox") mailbox: String): MailMessage
    /** `mail-headers` (hearthd 0.126.0): the header section alone, without the body; used only when the index lists it. */
    @GET(Abilities.Paths.MAIL_HEADERS) suspend fun mailHeaders(@Path("uid") uid: Long, @Query("mailbox") mailbox: String): MailHeadersAnswer
    @POST(Abilities.Paths.MAIL_SEND) suspend fun mailSend(@Body body: SendMailRequest): SendMailResult
    /** `mail-identities` (Identities.kt): the addresses the account may write from. */
    @GET(Abilities.Paths.MAIL_IDENTITIES) suspend fun mailIdentities(): MailIdentities
    @POST(Abilities.Paths.MAIL_DRAFT_SAVE) suspend fun mailDraftSave(@Body body: DraftSaveRequest): DraftSaveResult
    @DELETE(Abilities.Paths.MAIL_DRAFT_DELETE) suspend fun mailDraftDelete(@Path("uid") uid: Long): JsonElement
    @POST(Abilities.Paths.MAIL_MOVE) suspend fun mailMove(@Path("uid") uid: Long, @Body body: MoveMailRequest): MoveMailResult
    @POST(Abilities.Paths.MAIL_FLAG) suspend fun mailFlag(@Path("uid") uid: Long, @Body body: FlagMailRequest): FlagMailResult
    @DELETE(Abilities.Paths.MAIL_DELETE) suspend fun mailDelete(@Path("uid") uid: Long, @Query("mailbox") mailbox: String): DeleteMailResult
    /** `mail-changes` (UpcomingAbilities): what changed in the folders since the cursor; used only when the index lists it. */
    /** 0.15.0: recipient suggestions; only what the person typed goes as `q`. */
    @GET(UpcomingAbilities.Paths.MAIL_RECIPIENTS) suspend fun mailRecipients(@Query("q") q: String, @Query("limit") limit: Int? = null): RecipientsAnswer
    /** contacts-list searched by `q` (the suggestions' fallback on a suite without mail-recipients). */
    @GET(Abilities.Paths.CONTACTS_LIST) suspend fun contactsFind(@Query("q") q: String, @Query("limit") limit: Int? = null): ContactHits
    @GET(UpcomingAbilities.Paths.MAIL_CHANGES) suspend fun mailChanges(@Query("since") since: String? = null, @Query("mailboxes") mailboxes: String? = null): MailChanges

    // ---- search (one box over everything; `in` narrows to a source; `ai=1` is Ask, hearthd 0.120.0) ----
    @GET(Abilities.Paths.SEARCH) suspend fun search(@Query("q") q: String, @Query("in") sources: List<String>? = null, @Query("from") from: String? = null, @Query("to") to: String? = null, @Query("ai") ai: Int? = null): SearchAnswer

    // ---- the account's settings (AccountSettings.kt) ----
    @GET(Abilities.Paths.BLOCKED_LIST) suspend fun blockedList(@Query("q") q: String? = null): BlockedList
    @POST(Abilities.Paths.BLOCK_ADDRESS) suspend fun blockAddress(@Body body: BlockRequest): BlockResult
    @DELETE(Abilities.Paths.UNBLOCK_ADDRESS) suspend fun unblockAddress(@Path("address") address: String): BlockResult
    @GET(Abilities.Paths.MAIL_IDENTITY_LIST) suspend fun identityList(@Query("q") q: String? = null, @Query("limit") limit: Int? = null, @Query("offset") offset: Int? = null): IdentityList
    @POST(Abilities.Paths.MAIL_IDENTITY_CREATE) suspend fun identityCreate(@Body body: IdentityWrite): IdentityRow
    @PATCH(Abilities.Paths.MAIL_IDENTITY_UPDATE) suspend fun identityUpdate(@Path("id") id: Long, @Body body: IdentityWrite): IdentityRow
    @DELETE(Abilities.Paths.MAIL_IDENTITY_DELETE) suspend fun identityDelete(@Path("id") id: Long): JsonElement
    @GET(Abilities.Paths.AI_CONSENTS) suspend fun aiConsents(): AiConsents
    @POST(Abilities.Paths.AI_CONSENT_AGREE) suspend fun aiConsentAgree(@Path("use") use: String, @Body body: AiAgreeRequest): AiConsent
    @DELETE(Abilities.Paths.AI_CONSENT_WITHDRAW) suspend fun aiConsentWithdraw(@Path("use") use: String): AiConsent

    // ---- drive (by id; the top folder has no id and is asked with none) ----
    @GET(Abilities.Paths.DRIVE_LIST) suspend fun driveList(@Query("id") id: Long? = null): DriveListing
    @POST(Abilities.Paths.DRIVE_MKDIR) suspend fun driveMkdir(@Body body: DriveMkdirRequest): DriveMkdirResult
    @POST(Abilities.Paths.DRIVE_RENAME) suspend fun driveRename(@Body body: DriveRenameRequest): DriveRenameResult
    @DELETE(Abilities.Paths.DRIVE_DELETE) suspend fun driveDelete(@Query("id") id: Long): DriveDeleteResult
    @POST(Abilities.Paths.DRIVE_SHARE) suspend fun driveShare(@Body body: DriveShareRequest): DriveShareResult
    /** hearthd 0.123.0: a new parent for the items (same ids); 409 on a name taken unless on_conflict=rename. */
    @POST(Abilities.Paths.DRIVE_MOVE) suspend fun driveMove(@Body body: DriveMoveRequest): DriveMoveResult
    /** hearthd 0.123.0: new items (new ids) in the folder; 507 over the quota, 413 too big for one copy. */
    @POST(Abilities.Paths.DRIVE_COPY) suspend fun driveCopy(@Body body: DriveCopyRequest): DriveMoveResult
    // the chunked upload (UpcomingAbilities): start and finish are JSON, the parts are bytes in HearthFiles
    @POST(UpcomingAbilities.Paths.DRIVE_UPLOADS) suspend fun driveUploadStart(@Body body: UploadStartRequest): UploadStartResult
    @POST(UpcomingAbilities.Paths.DRIVE_UPLOAD_FINISH) suspend fun driveUploadFinish(@Path("id") uploadId: String, @Body body: UploadFinishRequest = UploadFinishRequest()): DriveItem
    @DELETE(UpcomingAbilities.Paths.DRIVE_UPLOAD_CANCEL) suspend fun driveUploadCancel(@Path("id") uploadId: String): JsonElement

    // ---- the calendar's AI proposals from mail (404 with a sentence while the suite's calendar AI is off) ----
    /** hearthd 0.124.0 filters to one message by [messageId] or [uid] + [mailbox]; an older suite ignores them and answers all. */
    @GET(Abilities.Paths.CALENDAR_SUGGESTIONS) suspend fun calendarSuggestions(@Query("message_id") messageId: String? = null, @Query("uid") uid: Long? = null, @Query("mailbox") mailbox: String? = null): CalendarSuggestions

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
