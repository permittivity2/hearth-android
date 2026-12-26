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
- **core/ui** -- `HearthTheme` (the stock skin's tokens as Material 3 colour schemes, sharp corners), `ErrorBanner`,
  `LoadingBox`, `EmptyState`, `ListRow`, the dialogs, `formatBytes`/`formatStamp`.
- **feature/mail, feature/drive, feature/notes** -- a repository over `HearthClient`, view models holding one
  screen's state as a `StateFlow`, Compose screens, a navigation graph. **feature/chat** -- `ChatRepository`
  (a stub over the index) and a screen that says what the suite offers.
- **app** -- `HearthGraph` (the object graph), `MainActivity` (onboarding or home by the auth state; the connect
  link from an Intent), `OnboardingScreen` (three ways in), `ConnectScreen`/`ConnectViewModel` (the sign-in steps),
  `HomeScreen` (the bottom bar from the index, the nested graphs), `SettingsScreen`/`AboutScreen`,
  `MediaStoreDownloader` (Downloads/Hearth with notifications), `ShareReceiverActivity` (the share sheet).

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
6. `HearthGraph.loadIndex` fetches `GET /api/v1` and `GET /api/v1/account`; the tabs follow the index.

Refresh: OkHttp's authenticator sees a 401, `SessionManager.refresh` posts `grant_type=refresh_token` to the
login once (other callers wait), stores the new pair and the call is retried; a second 401 surfaces. The login
honours a refresh token for five minutes after it was spent, so a lost answer is asked again safely. An
`invalid_grant` (the person disconnected the app on the account page, or ninety days passed) signs the app out.

Sign out: `POST /oauth/revoke` for the refresh and the access token, then the store is cleared. The registration's
client id stays (it is the app's, not the person's).

## What the app does not do
No IMAP, WebDAV or CalDAV: the API relays mail, drive and notes. No admin abilities (an app token can never hold
the admin scope). No calendar/contacts/account administration: the web pages do those; Settings links to the
account page. No offline cache yet (M1), no push (M1/M2: WorkManager polling, then UnifiedPush).

## Tests
JVM unit tests with MockWebServer: `core/api` (the suite, the error words, the index, every family's happy path
and an error sentence, the 401 refresh, downloads with Range, uploads), `core/auth` (discovery, registration
incl. the refused redirect scheme, the token endpoint, the session manager's refresh/sign-out), the features'
repositories (paging by `before`, batches, stale revisions, Markdown), the connect link. A Compose UI test for the
onboarding's three ways in runs on a device (`connectedDebugAndroidTest`).
