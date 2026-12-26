# Hearth for Android

Mail, drive and notes of a [Hearth](https://github.com/permittivity2/hearth) suite on a phone, through the suite's
API: one sign-in on the suite's own login page, then your mail (folders, read, reply, forward, move, flag), your
drive (browse, download, upload, share links, the system share sheet) and your notes (search, read, edit, write),
and a place kept for chat the day a suite grows it. Native Kotlin, Jetpack Compose, Material 3, in the suite's
dark skin. AGPL-3.0, like hearthd.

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
- **The ability index** `GET /api/v1` is fetched at sign-in: the tabs follow what the suite lists (the Chat tab
  appears when a `chat` family does). Every error on screen is the API's own sentence.
- **No DI framework**: a hand-written graph in `HearthApp` (`HearthGraph`) wires eight classes. No analytics, no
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

The Compose UI tests run on a device or emulator: `./gradlew connectedDebugAndroidTest`.

On **gamer** (the project's build machine): the checkout is `~/git/hearth-android`; the system has JREs only, so point
Gradle at the JDK it provisioned: `export JAVA_HOME=$HOME/.gradle/jdks/eclipse_adoptium-17-amd64-linux.2` (Android
Studio brings its own). The AVD `hearth-m0` (Android 17, API 37, x86_64) is there: `emulator -avd hearth-m0`, then
`adb install -r app/build/outputs/apk/debug/app-debug.apk`; on a phone with USB debugging the same `adb install`.

CI (`.github/workflows/android.yml`) runs the unit tests and builds the debug APK on every push; the APK is the
run's `hearth-debug-apk` artifact.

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
core/ui         the skin as a Material 3 theme, common components, formatters
feature/mail    folders, pages of headers, a message with attachments, compose/reply/forward, move, flag, trash
feature/drive   folders by id with crumbs, download, upload, new folder, rename, trash, share link, the folder picker
feature/notes   list with search, read (Markdown), edit with the revision, new
feature/chat    the stub behind the index's chat family
tools/          abilities_to_kotlin.py
docs/           architecture, the connect link, forking
```
