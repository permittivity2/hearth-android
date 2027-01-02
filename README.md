# Hearth for Android

Mail, drive and notes of a [Hearth](https://github.com/permittivity2/hearth) suite on a phone, through the suite's
API: one sign-in on the suite's own login page, then your mail (folders, read, reply, forward, move, flag, search
across folders, an outbox that sends when the network is back, attachments where the suite takes them; a long
press selects several for read/unread/archive/delete, a swipe right archives after an "Archive?", unread mail
carries a dot, and every such change shows at once while the suite confirms it), your drive (browse, download,
upload -- big files in parts where the suite takes them -- share links through Android's share sheet, files sent
to it from other apps, images and PDFs opened in the app) and your notes (search, read, edit, write, share as
text; text sent from other apps becomes a note), your contacts and your calendar (0.7.0, below), the suite's one search as its own tab, each list kept on the phone
so it opens at once; a check for new mail in the background with one notification per message; an optional Entry Code (code or pictures) that opens the app;
a Dark / Light / as-the-phone theme; and **Hearth Chat** (0.17.0, ALPHA): end-to-end encrypted conversations with its
own passcode lock (below, and `docs/chat.md`). Native Kotlin, Jetpack
Compose, Material 3, in the suite's skin. AGPL-3.0, like hearthd.

The stock build is Gardner's (`com.silverliningsllc.hearth`, Google Play later); nothing else in the code names a
suite -- a fork sets its own name, colours, default suite and package in one file (below).

## How it works
- **The suite is named by its base domain**: `api.<bd>` is the API, `login.<bd>` the OAuth 2.1 authorization server,
  `account.<bd>` the account page. The app learns everything else from the suite's own `.well-known` documents.
- **Sign-in is OAuth 2.1 with PKCE in a Custom Tab** (AppAuth, RFC 8252): the app registers itself with each suite
  once (RFC 7591, a public client, redirect `<applicationId>:/oauth2redirect`), opens `login.<bd>` in the browser
  tab, the person signs in there (the second factor and the consent page are the login's), and the app trades the
  code for tokens. The password never passes through the app. Tokens live in EncryptedSharedPreferences under a
  Keystore key and refresh themselves (the suite rotates the refresh token; the app follows). Sign out revokes
  them at the suite.
- **The connect link** `https://account.<bd>/app/connect?u=<email>` (and `hearth://connect?bd=<bd>&u=<email>`) from
  the account page or the welcome mail opens the app with the suite and the address filled in; a QR code of it is
  scanned in the app. Typing the base domain by hand works too. See `docs/connect-link.md`.
- **The ability index** `GET /api/v1` is fetched at sign-in and once per start: the tabs follow what the suite
  lists. Every error on screen is the API's own sentence.
- **On the phone**: Room keeps each list's last answer (the newest headers per folder, the notes, the drive's
  listings), the outbox and the background check's bookmarks; WorkManager sends the outbox and checks for new mail
  every 15 minutes (`mail-changes` when the suite has it, else `mail-list` by UID); the optional Entry Code
  is asked after the entry timeout away (`docs/entry-code.md`). `docs/offline-and-background.md`.
- **Changes show at once**: reading, marking unread, moving, archiving and deleting mail change the list, the
  folder's unread badge and the phone's copy before the suite answers (`MailLive`, a bus the mail screens share);
  the suite is asked after, and a refusal puts the message back with the suite's sentence.
- **Several suites at once** (0.4.0): each attached base domain is an account with its own registration, tokens,
  copy of the lists (a Room file of its own), outbox, unread state and bookmarks. The mail list's bar shows the
  active one as `name@domain` (shortened to `nam..@domai..org` when narrow), a drop-down lists every account with
  its unread and ends with "Modify Hearth Domains" (attach another, detach one: detaching forgets it on the phone
  and revokes its tokens, never touches the suite), and a red number counts the other accounts' unread. The
  background check and the outbox run for every account; a notification names its account and opens it.
  Mail, Drive, Notes and Search follow the active account. A 0.3.x install keeps its one account as it was.
- **The invite box** (0.5.0, hearthd 0.113.0's `invites` / `invite-send`): the suite's pages carry a box to invite
  someone from outside; the app carries the same one, for the active account -- under the INBOX title on the mail
  list (a field whose words say "You have 5 invites left" and an Invite button), and folded into an icon right of
  the title on Drive, Notes, Search, Chat and Settings (a tap unfolds the field). While the account may not invite
  the box is greyed and says why ("Invites open in 12 days", "No invites left", "Invites are paused"); a refusal
  shows the suite's own sentence; the count is asked again after every send. A suite without the abilities shows
  no box. The stored ability index is refreshed from the suite once per start, so a suite's upgrade shows at once.
- **Reply from the right address** (0.6.0, hearthd 0.117.0's `mail-identities`): a reply, a reply-all and a
  forward start From the address the message was sent to when it is one of the account's -- its own address, any
  address at its own domain `<local>.<bd>` (a masked address), an alias, any address at a catch-all domain of its
  (To, then Cc, matched without regard to case); else the account's own address, as a new message does. Reply-all
  leaves the account's own addresses out of Cc. The compose screen's **From** row opens a picker: the suite's list
  (lazy, with a search box -- an account may have a thousand aliases), "Any address at <own domain>" starting a typed
  address at that domain, and **Use another address** for one typed; an address that is none of the account's is
  refused in words, and a refusal of the suite at sending shows its own sentence in the Outbox, whose row can be
  opened again (Edit) to pick another From. The From belongs to that message only: kept with its outbox row (offline
  too) and its draft (**Save** in the compose bar, "Save draft" on leaving; a draft in the Drafts folder opens with
  "Go on writing", its From kept). A suite before 0.117.0 still gets the own address and the own domain.
  The invite box reads 0.117.0's numbers: "Invites: unlimited" for an unlimited account (never 999), "Next invite in
  N days" when the rolling window is used up.
- **Contacts and calendar** (0.7.0, the suite's `contacts-*` and `calendar-*` abilities, hearthd 0.97.0 on): two tabs
  that open from the phone's copy (a Room file per account and per area, `pim-contacts-<bd>.db` and
  `pim-calendar-<bd>.db`) and refresh. Contacts: search as you type (names, emails, labels, the digits of a phone),
  Favorites first, an A-Z bar, label chips; a card with call, text, mail (the app's compose screen) and map; new, edit,
  delete to the trash, the trash with Restore, a .vcf or Google CSV imported from the phone. Calendar: month (with the
  chosen day's events under it, beside it on a tablet), week and day (a time grid), agenda; Today; calendars shown or not
  on this phone; new, edit and delete, a repeating event's "This event only" or "All events in the series"; timed
  events in the phone's zone with the suite's under them when it differs. Every change shows at once and waits in the
  account's queue until the suite takes it (`PimSyncWorker`, with the network); a refusal keeps the suite's sentence with
  Retry (Keep mine for "changed elsewhere") and Discard. The suite's search opens calendar and contacts hits in the app.
  A phone shows five tabs and More (Search, Chat, Settings) once the suite offers more than six; a tablet a rail with all.
- **0.8.0** (hearthd 0.119.0-0.120.0): a reply starts From the suite's `reply_from` and a From picked in the menu goes as
  `from_chosen` (the suite keeps it); the tabs move by a long press (Search, Mail, Chat, Calendar, Drive, Contacts, Notes,
  Settings by default; kept per account; Mail is where the app opens); Settings has Identities (every From line, paged,
  edit/new/delete, the default kept), Blocked addresses (with why; block, unblock, search) and AI approvals (agree to the
  notice read, withdraw); Search has "Use AI" when the search's notice is agreed, with the answer and its sources; a
  mail's web addresses are links: the suite's click-to-block link opens a sheet in the app (block-address), "Add this to
  your calendar" the event form filled from the mail, another page of the account's own suite an in-app page, the rest
  the browser. Calendar: guests to any address with their answers, reminders with notifications on the phone,
  invitations received with Yes/Maybe/No, calendars renamed/recoloured/deleted, an event moved. Contacts: photos (shown,
  set from the phone, removed), the trash emptied or one card deleted for good, and "Import from this phone": those
  contacts stay on this phone only, in a table of their own, never sent to the server.
- **0.9.0** (hearthd 0.120.x): the mail list's **All | Unread** beside the "Updated" line (kept per folder and account;
  the suite's mail-list has no unread filter, so it filters the phone's pages and loads older ones by itself up to 600
  rows; the unread count stays in the title); **HTML mail** in a sandboxed WebView (no JavaScript, no files, nothing from
  the network until "Load images" or "Always from <sender>", tracking pixels dropped, `cid:` parts from mail-attachment,
  the app's dark colours where the mail sets none, the width fitted, pinch zoom, links handled as the text's) -- used the
  day the suite's mail-read carries the HTML part (`html`, with `content_id` on attachments; hearthd 0.120.1 gives the
  text only, and the app then shows the text with links, quoted lines quieter, and the unnamed image parts as pictures
  under it); **Save to Drive** on each attachment and **Save all to Drive** (the folder "Email Attachments" or the one
  set in Settings, made when missing, a name already there numbered, big files in parts; progress, then "Open in
  Drive"); Settings' **Your space** (mail and drive: a bar each, "7.2 MB of 1 TB" or "No limit", own or default limit,
  when counted); a **long press** on a message selects it as before and offers **Add to Notes**, **Add to Notes and
  edit** and **Create calendar entry** (filled by plain rules: "tomorrow 3pm", 12/31, 31 Dec 2026, a weekday and a time;
  else today at the next hour) or **Edit calendar entry** when the suite's calendar AI proposed one for that message.
- **0.10.0** (hearthd 0.123.0): **HTML mail fixed** -- 0.9.0's request filter answered the page itself (Chromium loads it
  as `data:text/html;base64,`) with 403 while images were held back, so every HTML mail showed "Webpage not available";
  now the page and `data:` loads pass, a `cid:` part comes from mail-attachment, any other http(s) piece is an empty 200
  until "Load images", and a page that still fails falls back to the text with why; the suite's `html`, `content_id` and
  `inline` (0.122.0) are used. **The bottom tabs**: a tab always opens at its root (never the message, note or page left
  open in it), keeps its root's scroll and the drive's folder, and a tap on the tab on the screen goes back to its top;
  "Open in Drive" after Save to Drive is the Drive tab at that folder, as is a folder hit of the search. **Drive: Move
  to... and Copy to...** (drive-move, drive-copy) from a row's menu or a long-press selection (Select all, Move, Copy,
  Trash), a folder picker with New folder, a name clash on a move asked as Keep both / Cancel, the server's sentences
  on a refusal (over the quota, too big). **Attachments**: Download saves into Downloads/Hearth (a taken name numbered
  "name (2).ext") and says so with an Open action; Open opens it from the app's cache through the chooser. **Unread**
  asks the suite (`mail-list unseen=1`) where it can, the phone's filter otherwise. **Edit calendar entry** saves the
  suite's proposal with the edited fields (save-suggestion), matched to the mail by its mailbox and uid or Message-ID.
- **0.11.0**: **Archive by swipe fixed** -- on a phone, a swipe right left "Archive?" open and a tap on it did nothing
  (the finger's last moves could cancel the settling step that made the bar tappable); now the bar is tappable whenever
  it shows, a swipe past 60 % of the row archives at once, and every archive or move says "Archived" with **Undo** (the
  message goes back by its new uid). The message goes to the account's archive folder (the folder the suite marks
  `archive`, else one named Archive); an account without one gets it made by the suite on the first archive. A row moved
  away never comes back from a list answer asked before the move. The images bar's button reads "Always show images /
  from <sender>" on two lines.
- **0.12.0** (hearthd 0.124.0): **swipe either way** -- a swipe left trashes (with Undo: the message comes back from the
  Trash by its new uid), and **Settings > Mail on this phone > Swipe actions** picks what each side does (Archive, Trash,
  Read / unread, Star / unstar or nothing; defaults right Archive, left Trash, as on iOS). Each side works like 0.11.0's
  archive: stop part way and tap the question ("Trash?", "Mark read?", "Star?"), or swipe across to do it at once; every
  change shows at once with Undo, and a refusal is said in the suite's words. In the Trash a left swipe asks "Delete for
  good?" and only a tap does it. **The suite's new fields**: a mail's parts the suite marks `inline` with a `content_id`
  are shown in place and never listed as attachments (the app's own `cid:` search kept for older suites); "Edit
  calendar entry" saves into the calendar picked in the form (save-suggestion's `calendar`); the long press asks
  calendar-suggestions for that message alone (`uid` + `mailbox`); uploads and Save to Drive send `on_conflict=rename`,
  so the suite numbers a taken name at the moment it writes ("a (2).jpg") and the drive's upload says which files got
  a new name (an older suite: the app numbers the name itself, as before).
- **0.13.0** (hearthd 0.124.0+): **HTML mail the way Roundcube shows it** (Gardner's preference). Nothing remote is
  fetched until you allow it: remote images become neutral boxes of their declared size (the layout holds), remote
  style sheets, `@import`, CSS `url()`s, web fonts, `srcset`, posters and `background=` are held back, a
  Content-Security-Policy and the WebView's request filter refuse whatever slips past, tracking pixels never load. An
  amber banner "To protect your privacy remote content has been blocked." with **Allow** and a menu (Allow once /
  Always allow from <sender>) shows only when something was blocked. **Settings > Mail on this phone > Remote content**:
  Never / From my contacts (the suite's contacts) / From trusted senders (the default) / Always; **Trusted senders** to
  review and remove; **Show messages as** HTML or plain text. Under the sender: **Details** (To, Cc, Reply-To, the date),
  **Headers** (every header field the suite gives) and **Plain text / HTML** for that message. The mail's own dark-mode
  CSS is turned off (it painted white text on the light card on a dark phone). An outside link first shows where it
  goes (the host, large) and opens without `utm_*`, `fbclid`, `gclid`, `mc_eid`, ... (**Open as is** keeps them).
- **0.14.0** (hearthd 0.126.0+): **the entire email**. **Headers** shows the message's header block as received
  (Received, DKIM-Signature, Authentication-Results ...: mail-read's `headers`, else mail-headers), monospace, with
  **Copy**, **Find in text** (every match marked, "n of m", up/down) and **As received / Decoded** (`headers_list`).
  **View source** (the message menu): the message exactly as stored (mail-raw), streamed into the app's cache and
  checked against the suite's `X-Hearth-Sha256`; the first 64 KB at once, **Show all** up to 4 MB, Find; **Share** and
  **Save .eml** (the system's create-document) send the whole file. **Forward as attachment**: the .eml (checked the same
  way) attached to a new message as `<subject>.eml`, message/rfc822, kept in the app's files until the outbox has sent
  it. **All parts** under Details: every MIME part (id, type, size, name; containers indented) -- an image opens in
  the app's quick view, a text part or an attached message in the viewer, anything else Open with / Save to Downloads
  (mail-part). An attached message opens with its From/To/Subject/Date, its text and its own parts (read by the app),
  or its source. The HTML viewer takes a `cid:` image from `parts` when the attachments list leaves it out and reads
  the whole HTML part when mail-read cut it at 1 MiB. An older suite: the fields-only Headers, no source, no parts.
- **0.15.0**: **recipient suggestions** in To, Cc and Bcc (0.16.0 replaced the phone-side sources below, see 0.16.0). A dropdown under the field (one `RecipientSuggester` merges
  and ranks every source) shows name, address and a small icon for where it came from: the suite's **address book**,
  **recent** correspondents, or **this phone**. Sources: the suite's `mail-recipients` (only what was typed goes as
  `q`, 150 ms after the last key, a stale lookup cancelled, answers kept for the session); on a suite without it,
  contacts-list searched by the typed text plus the recent recipients counted from the app's copy of Sent and its
  sent outbox; the contacts imported **On this phone only** (matched on the phone, never sent, never logged, never in
  a query string); and, only when **Settings > Mail on this phone > Suggest from my phone's contacts** is switched on
  (off by default; READ_CONTACTS is asked then), the phone's live address book through ContactsContract (Google,
  Samsung, SIM merged by Android), matched on the phone too. One row per address; the order: a prefix match before a
  match inside, starred, how often x how recently written to, phone-only last, then the name -- the same input always
  gives the same list; accents do not matter (`jur` finds Jürgen). The account's masked addresses, aliases and
  catch-all domains are never suggested. Tap a row, or from a hardware keyboard arrows + Enter/Tab (Escape closes);
  the keyboard's Next key takes the first row. TalkBack reads each row (name, address, source) and "N suggestions".
  Offline the phone's sources and the Sent copy still answer. The field keeps its plain text: a pasted list works as
  before, a suggestion replaces only the entry being typed (`Name <address>, `).
- **0.16.0** (Gardner's decision, 2026-12-31: the phone's contacts go INTO the Hearth address book). **Contacts > menu >
  Import my phone's contacts into Hearth** (later "Update Hearth from my phone's contacts"): READ_CONTACTS is asked
  only then; the phone's merged address book (Google, Samsung, SIM ... as Android merges them) is shown as a preview:
  first the sentence "These contacts will be stored on your Hearth server in your address book.", the accounts with
  their counts (each can be left out), Include photos (off by default), a search, every contact ticked with All /
  None, each marked new / update / already in Hearth. **Nothing is uploaded before Upload is pressed.** The upload runs
  as a WorkManager job (survives rotation and the background, resumes after a lost connection, Cancel stops it between
  batches) with a progress bar: new cards go by `contacts-import` as vCard 3.0 in batches of 100 (a batch with a
  refusal is sent again card by card to name the refused one), changed ones by `contacts-update`. Each card's UID is
  `android-<sha1 of the phone's lookup key>` and the phone keeps a table of lookup key -> UID + content hash, so running
  it again updates instead of duplicating (a card deleted in Hearth stays deleted: the import does not bring it
  back while the phone remembers it as uploaded). The contacts earlier versions kept "On this phone only" are offered
  once ("You have N contacts saved only on this phone. Upload them to Hearth?") with the same preview, and removed
  from the phone once uploaded; the old promise text is gone. **Suggestions come from the server only**:
  `mail-recipients` (its `favorite` read as starred), else contacts-list `q=` plus the app's Sent copy; offline, the
  app's copy of the Hearth address book and of Sent. The 0.15.0 switch "Suggest from my phone's contacts" and the
  phone-side sources are removed. **Addresses read leniently** (`AddressList`): To/Cc/Bcc and headers as Outlook,
  Gmail, Apple Mail and Thunderbird write and paste them (`Gardner, Jeff <jeff@x.com>; Other <o@y.com>`, quoted names,
  `<addr>`, `addr (Name)`, encoded words, duplicates, trailing separators); mail-send gets plain addresses (0.15.0
  sent `Name <address>` and the server refused it); what is not an address is said under the field while typing and
  Send refuses it; outbox messages refused for that reason are queued again once after the update, the person's text
  kept; names show whole in the message details and the list (`from_parsed`/`to_list`/`cc_list`/`reply_to_list`
  used when a suite sends them).
- **Hearth Chat** (0.18.0, ALPHA -- "Hearth Chat is alpha software. Use it at your own risk: messages can be lost, and it
  can change or break without notice.", the banner on every chat screen): the Chat tab is end-to-end encrypted chat
  (MLS) through hearth-chat-core, the shared Rust library, as an `.aar` (`feature/chat`). First use (0.18.0: hearth-chat-core
  0.2.0) gives you **four words Hearth generates** -- save them to your password manager or print a recovery sheet with
  a QR, type them once to prove you have them -- or, under *More options*, **10 animals** from the drawn grid; that key, mixed with an Android Keystore key (StrongBox where present), encrypts everything chat keeps on
  the phone (`noBackupFilesDir`, out of every backup); the **app lock** asks every open (default), once a day or once a
  week, always after a restart, waits longer after each wrong guess, can erase after N (off by default), "Lock now".
  Conversations and Requests (accept / decline / block), a thread with replies and reactions, groups up to 50 (name,
  add, remove, leave), safety numbers (60 digits and a QR) with a verified mark, new chats by exact address with the
  address book's suggestions, the realm's chat settings, devices, "Forget chat on this phone"; setting chat up again
  removes the account's old devices, and conversations offer "Remove old devices" (core 0.1.1). 0.17.1 (core 0.1.2,
  hearthd 0.144.0): the daily/weekly unlock survives the app's process (Keystore-sealed, per boot), a rollback floor,
  "Replace it / Keep mine" for an offered copy of a conversation, the second-factor code when chat is set up again,
  plain words for the relay's waits and limits. 0.18.0 is chat release 1: the strict setup above and the **reset**
  (hearthd 0.147.0 dumped every alpha chat setup: the phone erases its store and its Keystore key and says "Chat has been
  reset. Set it up again."). Live by WebSocket at
  `wss://chat.<bd>/api/live` with the web client's watchdog and backoff, the long poll as fallback; while closed, an
  optional 15-minute check raises one "New message" notification with nothing in it, and never opens the store
  (`docs/chat.md`). `FLAG_SECURE` on every chat screen, no keyboard learning, no autofill, no text in a log or a
  notification.
- **No DI framework**: a hand-written graph in `HearthApp` (`HearthGraph`) wires a dozen classes. No analytics, no
  crash reporting, no Google Play Services (the QR scanner is ZXing).

More in `docs/architecture.md`.

## Building
Requirements: JDK 17 or newer with a compiler, the Android SDK with platform `android-37.0` and build-tools 37
(Android Studio installs them), Gradle through the wrapper (9.1).

```sh
export ANDROID_HOME=$HOME/Android/Sdk          # or sdk.dir in local.properties
./gradlew assembleDebug testDebugUnitTest      # app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The device tests (the onboarding's Compose UI, the Room DAOs, the lock screen and the cache-age line) run on a device or
emulator: `./gradlew connectedDebugAndroidTest`.

On **gamer** (the project's build machine): the checkout is `~/git/hearth-android`; the system has JREs only, so point
Gradle at the JDK it provisioned: `export JAVA_HOME=$HOME/.gradle/jdks/eclipse_adoptium-17-amd64-linux.2` (Android
Studio brings its own). The AVD `hearth-m0` (Android 17, API 37, x86_64) is there: `emulator -avd hearth-m0`, then
`adb install -r app/build/outputs/apk/debug/app-debug.apk`; on a phone with USB debugging the same `adb install`.

**Chat's core** ([hearth-chat-core](https://github.com/permittivity2/hearth-chat-core), public) is not committed here:
run `tools/fetch-chat-core.sh` once; it downloads `hearth-chat-core-<v>.aar` and `.pom` from the core's GitHub release
(`url=` in the pin; a directory or another https URL as the argument or `HEARTH_CHAT_CORE_URL` instead). It checks both files against `third_party/hearth-chat-core.pin`, and Gradle checks
them again. Chat's device tests run the real core against the core's relay stub:
`RELAY_JS=<hearth-chat-core>/tests/relay-stub/relay.mjs tools/chat-device-tests.sh` (`docs/chat.md`).

CI (`.github/workflows/android.yml`) runs the unit tests and builds the debug APK on every push; the APK is the
run's `hearth-debug-apk` artifact. Its "hearth-chat-core" step downloads the pinned core from its public release.

## Forking
`gradle.properties` holds the knobs (`docs/forking.md`):

| key | stock | what |
|---|---|---|
| `hearth.appName` | `Hearth` | the launcher name |
| `hearth.applicationId` | `com.silverliningsllc.hearth` | the package and the OAuth redirect scheme -- change it |
| `hearth.defaultBaseDomain` | empty | the suite offered first on the onboarding screen |
| `hearth.accent` | `#4a5d6e` | the accent colour |
| `hearth.sourceUrl` | this repository | where About points |

## Keeping up with the API
`tools/abilities_to_kotlin.py` turns a suite's ability index (`GET /api/v1`, hearthd's `cli/abilities.json`, or the
reference's `reference.json`) into `core/api/.../Abilities.kt`: the ids and the paths the Retrofit interface names.
Regenerate when the server grows: `tools/abilities_to_kotlin.py abilities.json -o core/api/src/main/kotlin/hearth/android/core/api/Abilities.kt`.

## Layout
```
app/            the shell: onboarding, the connect link, home with the tabs, settings, the share receiver, downloads
core/api        OkHttp + Retrofit + kotlinx.serialization: the client, the models, the ability index, bytes in and out
core/auth       discovery, RFC 7591 registration, the token endpoint, the Keystore-backed store, the session, AppAuth
core/cache      Room: the lists' copies, the outbox, the poll's bookmarks
core/ui         the skin as a Material 3 theme, common components, formatters, the quick view, the cache-age line
feature/mail    folders, pages of headers (cached), a message with attachments, compose/reply/forward into the outbox, move, flag, trash, search, the poller
feature/drive   folders by id with crumbs (cached), download, upload (chunked over 64 MB), new folder, rename, trash, share link, the folder and file pickers
feature/notes   list with search, read (Markdown), edit with the revision, new
feature/contacts  the address book: its own Room copy and queue, list/search/A-Z, card, form, trash, import
feature/calendar  month/week/day/agenda over its own Room copy and queue, event, form, this-or-all for a series
feature/chat    Hearth Chat: the engine around hearth-chat-core, the store and its Keystore key, the live connection, the screens
tools/          abilities_to_kotlin.py, fetch-chat-core.sh, chat-device-tests.sh
third_party/    hearth-chat-core.pin (the core's version and sha256s; the files themselves are fetched, never committed)
docs/           architecture, chat, the connect link, forking, offline and background
```
