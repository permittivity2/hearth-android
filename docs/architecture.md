# Architecture

Hearth for Android is a thin client of one Hearth suite's API (`docs/api.md` in hearthd). It holds no copy of the
person's data beyond what they download; every screen asks the API and shows its answer, errors in the API's words.

## Modules
- **core/api** -- `Suite` (the addresses derived from a base domain), `HearthClient` (OkHttp with the bearer
  interceptor and the refreshing authenticator; Retrofit with kotlinx.serialization), `HearthApi` (one suspend
  function per JSON ability, the path from the generated `Abilities.Paths`), `HearthFiles` (downloads with Range
  resumption and progress, multipart uploads with progress, attachments), the models, `AbilityIndex`, `ApiError`
  (`{"error": "..."}` as an exception), `Downloader` (where bytes are saved; the app implements it).
- **core/auth** -- `SuiteDiscovery` (`api.<bd>/api/v1` must answer 401 as JSON; then
  `/.well-known/oauth-protected-resource` names the authorization server; its
  `/.well-known/oauth-authorization-server` names the endpoints), `ClientRegistration` (RFC 7591, the message about
  hearthd 0.106 when the redirect scheme is refused), `TokenEndpoint` (code exchange, refresh, revoke),
  `TokenStore` (`EncryptedTokenStore` over EncryptedSharedPreferences; an in-memory one for tests), `SessionManager`
  (the `AccessTokenProvider`: single-flight refresh after a 401 or ahead of expiry; `invalid_grant` signs out),
  `AuthFlow` (AppAuth: the authorization request with PKCE S256, the Custom Tab, the redirect's code).
- **core/cache** -- Room: the folders, each folder's newest headers, the notes (bodies once read), the drive's
  listings, the outbox and the background check's bookmarks (`HearthDatabase`, `HearthCache`); the models' mappings.
  `docs/offline-and-background.md`.
- **core/ui** -- `HearthTheme` (the stock skin's tokens as Material 3 colour schemes, sharp corners), `ErrorBanner`,
  `LoadingBox`, `EmptyState`, `ListRow`, the dialogs, `formatBytes`/`formatStamp`.
- **feature/mail, feature/drive, feature/notes** -- a repository over `HearthClient` and a cache interface
  (`MailCache`, `DriveCache`, `NotesCache`: Room-backed in the app, in memory in tests), view models holding one
  screen's state as a `StateFlow` (the cache first, then the suite), Compose screens, a navigation graph. Mail
  also holds `OutboxSender` (the queued messages, the server's sentence on a refusal) and `MailPoller`
  (`mail-changes` when the index has it, else `mail-list` by UID), both pure. **Recipient suggestions** (0.15.0,
  `Recipients.kt`, `RecipientLookup.kt`, `RecipientFieldUi.kt`): `RecipientSuggester` asks a `ServerRecipientSource`
  (`ApiRecipientSource`: `mail-recipients`, else contacts-list) and the `DeviceRecipientSource`s side by side, drops
  the account's own addresses (`FromRules`), merges by address and ranks with `RecipientRanking` (pure, JVM-tested);
  `RecipientLookup` debounces 150 ms and cancels a stale lookup; `AccountGraph.recipients` lives as long as the
  account so the suite's answers are cached for the session. 0.16.0: the server is the only source (the Sent copy
  beside contacts-list on a suite without mail-recipients; offline the app's copies of Sent and of the address book,
  `CachedBookRecipients`). `AddressList` reads every To/Cc/Bcc text and header leniently; mail-send gets plain
  addresses. **The phone's contacts into Hearth** (0.16.0, feature/contacts `PhoneUpload.kt`, `PhoneImportScreen.kt`,
  app `ContactsUploadWorker`): `PhoneContactsReader.readBook` (the merged ContactsContract with each contact's
  accounts), `PhoneSelection` (the preview, pure), the Room tables `phone_uploads` (lookup key -> UID + hash) and
  `upload_queue` (the confirmed preview, kept until sent), `PhoneUploader` (contacts-import batches of 100,
  contacts-update for changes). **feature/chat** (0.17.0) -- Hearth
  Chat over hearth-chat-core's `.aar`: `ChatEngine` (the web client's engine in Kotlin: first use, the lock, sync, send,
  groups, safety numbers, settings; one operation at a time on IO), `ChatSession` (one per account: the store in
  `noBackupFilesDir`, `KeystoreSecret`, `AndroidBootId`, the phase the screens show, the lock's lifecycle),
  `LiveConnection` (WebSocket + long poll with the web client's watchdog rule), `BackgroundCheck` (the locked-store
  check), `ChatRoot` and the screens (`docs/chat.md`).
- **app** -- `HearthGraph` (the object graph), `MainActivity` (onboarding or home by the auth state; the connect
  link from an Intent), `OnboardingScreen` (three ways in), `ConnectScreen`/`ConnectViewModel` (the sign-in steps),
  `HomeScreen` (the bottom bar from the index, the nested graphs), `SettingsScreen`/`AboutScreen`,
  `MediaStoreDownloader` (Downloads/Hearth with notifications), `ShareReceiverActivity` (the share sheet),
  `AppSettings` (the poll interval, notifications), `lock/` (`LockPolicy` -- a cold start, the entry timeout
  away, the hidden lock -- and `AppLock`), `entry/` (the Entry Code: `EntryVault`, `EntryLogic`, the screens and
  the picture grids; `docs/entry-code.md`), `work/` (`OutboxWorker`,
  `MailPollWorker`, `BackgroundJobs`, `MailNotifier`: one notification per new message, grouped, opening it).
  `core/ui`'s `QuickViewScreen` shows images and PDFs in the app; `CacheAgeLine` says where a list came from.

## Sign-in
1. `ConnectTarget(baseDomain, email?)` from a QR code, a connect link or the keyboard.
2. `SuiteDiscovery.discover`: is it a Hearth suite, who is its authorization server, where are the endpoints.
3. A `client_id` for this base domain from the store, or `ClientRegistration.register` with
   `redirect_uris: ["<applicationId>:/oauth2redirect"]`, `client_name "<App> for Android"`, `software_id
   "hearth-android"`, `token_endpoint_auth_method none`, scope `read write offline_access` (offline_access is what
   gives the refresh token; without it an app token lives an hour and the phone would sign in hourly).
4. `AuthFlow.authorizationIntent`: AppAuth opens `login.<bd>/oauth/authorize` in a Custom Tab with PKCE, the scope,
   `login_hint` (the address) and `resource=https://api.<bd>`. The person signs in on the suite's page, passes
   its second factor if any, and sees "Allow <App> for Android?".
5. The redirect returns to AppAuth's `RedirectUriReceiverActivity`; `TokenEndpoint.exchangeCode` trades the code
   and verifier for `{access_token, refresh_token, expires_in, scope}`; `SessionManager.signIn` keeps
   `StoredSession` (suite, address, client id, the metadata, the tokens) in the encrypted store.
6. `HearthGraph.loadIndex` fetches `GET /api/v1` and `GET /api/v1/account`; the tabs follow the index. Both answers
   are kept in plain preferences (`hearth-index`), so a cold start without a network opens the tabs from the last
   answer (`restoreIndex`) and the lists from their cache; the live answer replaces them when it comes.

Refresh: OkHttp's authenticator sees a 401, `SessionManager.refresh` posts `grant_type=refresh_token` to the
login once (other callers wait), stores the new pair and the call is retried; a second 401 surfaces. The login
honours a refresh token for five minutes after it was spent, so a lost answer is asked again safely. An
`invalid_grant` (the person disconnected the app on the account page, or ninety days passed) signs the app out.

Sign out: `POST /oauth/revoke` for the refresh and the access token, then the store is cleared. The registration's
client id stays (it is the app's, not the person's).

## What the app does not do
No IMAP, WebDAV or CalDAV: the API relays mail, drive and notes. No admin abilities (an app token can never hold
the admin scope). No calendar/contacts/account administration: the web pages do those; Settings links to the
account page. No push: a WorkManager check every 15 minutes (`docs/offline-and-background.md`); UnifiedPush is M2.

## Tests
JVM unit tests with MockWebServer: `core/api` (the suite, the error words, the index, every family's happy path
and an error sentence, the 401 refresh, downloads with Range, uploads), `core/auth` (discovery, registration
incl. the refused redirect scheme, the token endpoint, the session manager's refresh/sign-out), the features'
repositories (paging by `before`, batches, stale revisions, Markdown, the cache behind each, the outbox's three
outcomes, the poll with `mail-changes` and without, the one-box search, the chunked upload and its refusal), the
connect link, the lock policy, the cache-age words. On a device (`connectedDebugAndroidTest`): the onboarding's three
ways in, the Room DAOs, the lock screen, the cache-age line.

## Several suites at once (0.4.0)
- **The store** (`TokenStore`): `sessions` is a JSON list of `StoredSession`, one per base domain, `active` the base
  domain on the screen, `client.<bd>` the registration of each suite (kept after a detach, so attaching it again
  registers nothing new). A 0.3.x install kept one session under `session`: `PreferencesTokenStore.migrate` moves it
  into the list on the first start of 0.4.0 as the active account, with `cacheName = hearth-cache.db` (the file it
  already had); nothing is asked of the person.
- **Per account** (`AccountGraph` in `HearthApp.kt`): a `SessionManager` (refreshes only its own tokens; a refusal
  signs out only that account), the API client, the Room file `hearth-cache-<bd>.db` (or the 0.3.x one), its own
  `MailLive` bus, the ability index and account answer, `address` and the INBOX `unread` count (a Room flow the list,
  the poll and every read or move keep current; `mail-changes` answers the counts per folder).
- **Global** (`HearthGraph`): the settings (theme, lock, the check's interval), the lock, the notifier, the
  WorkManager jobs. `MailPollWorker` runs `PollAll` over every attached account (one suite down does not stop the
  others; the run is retried only when none answered); `OutboxWorker` drains every account's outbox. Notifications
  are grouped per account, name it in their sub-text and carry `hearth.open_account`; tapping one switches to it.
- **The screens** are keyed by the active account: switching rebuilds the tabs, so every view model is the new
  account's. The switcher (`AccountSwitcher`), `ModifyDomainsScreen` and `AttachScreen` (the first run's three ways
  in) live in `app/home/AccountSwitcher.kt`; `AccountLabel` (the shortening) and `UnreadSummary` are pure and tested.
- **Detach** (`HearthGraph.detach`): out of the list at once, tokens revoked at the suite's login (best effort), the
  Room file deleted, the index forgotten, the account's notifications cancelled. A suite that refuses a refresh signs
  that account out but keeps its file, so a sign-in again finds its copy and its unsent mail.

