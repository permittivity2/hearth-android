# Offline, the outbox, the background check, the lock, the quick view

What M1 added, and what the person sees of it.

## The cache (`core/cache`, Room)
The phone keeps a copy of the suite's lists so each screen opens at once and the API refreshes it:

| what | how much | replaced when |
|---|---|---|
| the folders (`mail-mailboxes`) | all, with counts | every list refresh |
| a folder's headers (`mail-list`) | the newest page (50), plus what the background check adds, 200 at most | the folder's first page is fetched |
| the notes (`notes-list`) | the whole list (previews); a note's body once it was opened | every unfiltered list; each read of a note |
| a drive folder (`drive-list`) | the listing | every listing of that folder |

Every list shows a line under its bar: *From this phone, as of 4 min ago. Refreshing* while the suite is asked,
*Updated just now* when it answered, *Showing what was here 2 h ago: no connection* when it did not (the API's
sentence after the colon). Flags, moves and the trash update the copy at once. A search of the notes while the
suite is away runs over the copy (titles and previews). Message bodies are not cached: a message opens live.
Settings shows the cache's size and clears it; a sign-out clears it too.

The Room database is `hearth-cache.db` (`HearthDatabase`, version 1, destructive on a schema change: it is a copy).
The feature modules see it through small interfaces (`MailCache`, `NotesCache`, `DriveCache`) with Room and in-memory
implementations, so the repositories' tests run on the JVM and the DAOs' tests on a device.

## The outbox (compose offline)
Send puts the message in the outbox (a Room row) and asks WorkManager for a run (`OutboxWorker`, network required,
exponential backoff from 30 s). With a connection the message goes within seconds; without one it waits for the
network. The API appends the copy to Sent itself (`saved_to` in its answer); the row keeps where. The outbox
(the Outbox entry in the folder sheet, and a badge on the mail bar while something waits) lists what waits, what
failed and why -- the server's sentence as it came (*nobody@invalid is not an address*) -- with Retry and Discard;
sent rows stay a day. A message the server refuses (4xx) is failed and left for the person; one that could not
reach the server (no connection, 5xx, 429) stays queued.

Attachments: the Attach button shows when the suite's `mail-send` record lists a `file` parameter. Files picked on
the phone are kept as persistable content URIs in the row and streamed at send time as `multipart/form-data` (one
`file` part each); a file from the drive is attached by id (`drive_id` fields). 25 MB of files in one message.

## The background check and notifications
`MailPollWorker` runs every 15 minutes by default (Settings: off, 15, 30, 60 minutes, 3 hours; WorkManager's floor is
15). With `mail-changes` in the suite's index it asks `GET /api/v1/mail/changes?since=<cursor>&mailboxes=INBOX` and
keeps the cursor; otherwise it reads the newest 20 headers with `mail-list` and compares UIDs with the newest it had.
The first run of a folder only sets the bookmark (an install is not forty notifications). Each new unseen message is
one notification (sender, subject), grouped under *New mail*; tapping one opens the message. A changed UIDVALIDITY
resets the bookmark quietly. The check also puts the new headers in the cache. *Check now* in Settings runs one.

## The lock
The app's lock is the **Entry Code** (0.19.0; `docs/entry-code.md`): optional, a short code or a few pictures, and
nothing else opens the app (the old fingerprint/face/phone-PIN lock is gone). It is asked at a cold start, after the
entry timeout away (15 minutes by default) and after the hidden lock. While locked, a notification for new mail says
only "New mail" and a count.

## The quick view
An image or a PDF in the drive, or an attachment of a message, opens in the app: the bytes are streamed once into the
app's cache directory, an image shows with pinch-to-zoom (double-tap zooms), a PDF page by page (`PdfRenderer`).
The bar keeps *Save to Downloads* and *Open with* (the system's chooser). Everything else downloads to
`Downloads/Hearth/` and opens with the system, as before.

## Search
With `search` in the index, the mail list's search box runs the suite's one-box search over all folders
(`GET /api/v1/search?q=&in=mail`) and shows the hits (subject, who, folder, when); each opens its message. Without
it the box searches the open folder with `mail-list`'s `q`, as before. The suite's mail hits carry the folder and a
webmail link; the UID is read off the link (`_uid=`) until the suite spells a `uid` field.

## The second factor in the Custom Tab
The sign-in is the suite's own page in a Custom Tab (Chrome's, as a rule), so the second factor is entirely the
login's: after the password the page asks for the authenticator's six digits, a recovery code, or sends a code by
mail with an approve link, and offers *Trust this browser for 30 days*. Ticking it sets the login's `hearth_browser`
cookie in the browser's own cookie jar -- a Custom Tab shares it with the browser -- so the next sign-in from this
phone (the app's, or the browser's) skips the factor for 30 days; the account page lists the device ("Chrome on
Android") with *Forget*. The app sees none of this: it gets the authorization code when the page redirects to
`<applicationId>:/oauth2redirect` and trades it for tokens. Leaving the tab (Back, or the X) returns *The sign-in
was cancelled*; a denied consent returns the login's words. Nothing to set up in the app; a different browser or a
cleared cookie jar means the factor is asked again, which is the login's rule, not the app's.
