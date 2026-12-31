package hearth.android.core.api

/**
 * Abilities the server is growing for the phone app (hearthd item `api-follow-ups-for-the-phone-app`), spelled here
 * by hand until a suite's index carries them and tools/abilities_to_kotlin.py takes over. The app uses each only
 * when the signed-in suite's index lists its id, and falls back otherwise:
 *
 * - `mail-changes` -- `GET /api/v1/mail/changes?since=<cursor>&mailboxes=a,b` -> `{cursor, mailboxes: [{name, total,
 *   unseen, uidvalidity, uidnext, changed: [{uid, seen, flags, date, from, subject}]}]}`; without it the poll reads
 *   `mail-list` with a small limit and compares UIDs.
 * - `drive-upload-start|part|finish|cancel` -- a chunked upload for files over 64 MB: `POST /api/v1/drive/uploads
 *   {parent_id, name, size, sha256}` -> `{upload_id, part_size, expires}`, `PUT /api/v1/drive/uploads/<id>/<n>` raw
 *   bytes, `POST .../finish` -> the file row, `DELETE .../<id>`; without them a file over 64 MB is refused with a sentence.
 * - `mail-send` with `multipart/form-data`: the record lists a `file` parameter (repeatable `file` parts and
 *   repeatable `drive_id` fields) when the suite takes attachments.
 */
object UpcomingAbilities {
    object Ids {
        const val MAIL_CHANGES = "mail-changes"
        const val DRIVE_UPLOAD_START = "drive-upload-start"
        const val DRIVE_UPLOAD_PART = "drive-upload-part"
        const val DRIVE_UPLOAD_FINISH = "drive-upload-finish"
        const val DRIVE_UPLOAD_CANCEL = "drive-upload-cancel"
        /** hearthd (being built 2026-12-30): the address book and recent correspondents for the compose screen's suggestions. */
        const val MAIL_RECIPIENTS = "mail-recipients"
    }

    object Paths {
        const val MAIL_CHANGES = "/api/v1/mail/changes"
        const val DRIVE_UPLOADS = "/api/v1/drive/uploads"
        const val DRIVE_UPLOAD_PART = "/api/v1/drive/uploads/{id}/{n}"
        const val DRIVE_UPLOAD_FINISH = "/api/v1/drive/uploads/{id}/finish"
        const val DRIVE_UPLOAD_CANCEL = "/api/v1/drive/uploads/{id}"
        const val MAIL_RECIPIENTS = "/api/v1/mail/recipients"
    }

    /** The single request the plain `drive-upload` takes (`docs/api.md`): files over it need the chunked door. */
    const val SINGLE_UPLOAD_LIMIT: Long = 64L * 1024 * 1024
}

val AbilityIndex.hasMailChanges: Boolean get() = has(UpcomingAbilities.Ids.MAIL_CHANGES)
val AbilityIndex.hasChunkedUploads: Boolean get() = hasAll(UpcomingAbilities.Ids.DRIVE_UPLOAD_START, UpcomingAbilities.Ids.DRIVE_UPLOAD_PART, UpcomingAbilities.Ids.DRIVE_UPLOAD_FINISH)
/** 0.15.0: the suite answers recipient suggestions itself (`mail-recipients`); else the app asks contacts-list and its Sent copy. */
val AbilityIndex.hasMailRecipients: Boolean get() = has(UpcomingAbilities.Ids.MAIL_RECIPIENTS)
val AbilityIndex.hasSearch: Boolean get() = has(Abilities.Ids.SEARCH)
/** Whether the suite's `mail-send` takes attachments: its record lists a `file` (or `attachments`) parameter. */
val AbilityIndex.mailSendTakesFiles: Boolean get() = this[Abilities.Ids.MAIL_SEND]?.let { it.takes("file") || it.takes("attachments") } == true
