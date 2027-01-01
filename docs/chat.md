# Hearth Chat in the app (0.18.0, ALPHA)

> Hearth Chat is alpha software. Use it at your own risk: messages can be lost, and it can change or break without notice.

The Chat tab is Hearth Chat: end-to-end encrypted conversations (MLS, RFC 9420) with people of the same realm, one to
one and in groups of up to 50. All the cryptography runs on the phone in **hearth-chat-core** (0.1.2) (Rust, OpenMLS), the
same library the web client and `hearth-cli chat` use, here as an Android library (`.aar`, UniFFI Kotlin bindings,
package `com.silverliningsllc.hearth.chat.core`). The realm only stores and forwards ciphertext it has no key for
(hearth: `docs/chat.md`). The app talks to the realm's API only (`api.<bd>/api/v1/chat/...`) plus the live connection
at `wss://chat.<bd>/api/live`, with the account's OAuth token.

## What the person sees
- **First use**: a passcode (a PIN of 6+ digits, a passphrase of 12+ characters, or the **animal grid**: 7 to 10 of 24
  animals in order, no repeats), its strength line from the core, when to ask for it (every open -- the default --,
  once a day, once a week; always after the phone restarts), "erase after N wrong passcodes" (off by default), the plain
  warning that a forgotten passcode loses the messages on this phone and the server cannot recover them (a box to tick),
  and the name of this phone as the people one chats with see it. If the account already has chat on another device,
  the warning says that this starts a new chat identity (linking devices comes later).
- **The lock**: the passcode of the kind set up; wrong ones wait longer and longer (the core's delays, shown as a
  countdown); "Forgot your passcode?" explains and offers to erase chat on this phone. "Lock now" in the settings
  forgets the cached unlock. The app going to the background locks the store (every window); a daily/weekly unlock
  resumes on return within its window and the same boot; the first open after a phone restart always asks.
- **Conversations**: Chats and Requests (a badge with the count), a search box over what this phone holds (the core's
  index, inside the encrypted store), each row with the unread count, the time, a preview, "safety number changed".
- **A thread**: bubbles with day separators and a time after an hour's gap, the sender's address once per run in
  groups, replies (quoted), reactions (six emoji, toggled), a "not sent · Retry" state, the request banner (Accept /
  Decline / Block), the "safety number changed" banner with Review, a plain note when there is no connection ("Sending
  needs a connection: a message that could not go stays here as “not sent” with Retry"). Long press a bubble: Reply or
  React.
- **About a conversation**: its name (encrypted like the messages), the people with their marks, Safety number, Add
  someone (exact address), Remove (groups), Leave.
- **Safety number**: the 60 digits in groups of five and the same as a QR (`hcsn1:<digits>`, drawn with ZXing's
  encoder), "They match: mark as verified", the new-identity notice with "Accept the new safety number".
- **New chat / New group**: exact addresses only (nobody can be found by name); the Hearth address book's suggestions
  (`mail-recipients`, else contacts-list) under the field, with the note that only an address of this realm can be
  reached by chat. Plain words when an address cannot be reached.
- **Settings**: who may start a chat (anyone / only people I have chatted with or have in my contacts), message
  requests on/off (`chat-settings`), the app lock (window, wipe, change the passcode, Lock now), notifications, the
  account's chat devices, this phone's facts, "Forget chat on this phone".
- **The alpha banner** on every chat screen, the core's sentence verbatim (`alphaNotice()`), and "What does alpha
  mean?" (`alphaLink()`) opening the short page of the web client, word for word.

## How the phone keeps it
- **The store**: one file per account, `noBackupFilesDir/chat/<realm>/<sha256(address)[:12]>.store` (mode 0600; never
  in Auto Backup or a phone-to-phone transfer: `allowBackup="false"` and `res/xml/data_extraction_rules.xml` exclude
  everything). Every record -- the MLS state, messages, names, previews, reactions, verified marks, the search index,
  the cursor -- is encrypted by the core (XChaCha20-Poly1305) under a data key wrapped by Argon2id(passcode) **mixed with
  a device secret**: an HMAC-SHA-256 key in the **Android Keystore** (StrongBox when the phone has one, else the TEE),
  `setUserAuthenticationRequired(false)`, alias `hearth-chat-<hash>` (`KeystoreSecret`). A copy of the file without this
  phone's Keystore opens nowhere, whatever the passcode.
- **The boot id** (`AndroidBootId`): `Settings.Global.BOOT_COUNT`, else the boot time to the minute. A cached unlock is
  bound to it: a restart always asks for the passcode.
- **Plain, on purpose** (`shared_prefs/hearth-chat-marks.xml`): this phone's chat device id and the cursor it last
  processed per realm, the last item number a notification was raised for, the notification switch. The relay knows
  all of them; none says who wrote or what.
- **Never**: message text or a conversation's name in a log, a crash report (the app has none), an analytics call (none),
  a notification, a URL, the clipboard (no automatic copy; no copy button in v1), Android's backup. The composer and
  every chat field ask the keyboard not to learn (`IME_FLAG_NO_PERSONALIZED_LEARNING`), autofill is kept away from the
  chat screens, and the window is `FLAG_SECURE` while chat is on screen (no screenshots, no screen recording, a blank
  thumbnail in Recents). The animal grid is not drawn while the window has lost focus and is shuffled again on return.
  The generated Kotlin classes of the core print their fields in `toString()`: the app never logs an event or a record.
- **Forget chat on this phone** (and detaching the account) removes this device from the account on the realm first,
  then erases the store file and deletes the Keystore key.

## hearth-chat-core 0.1.2 and hearthd 0.144.0 (0.17.1)
- **The daily/weekly window outlives the app's process** (`SessionKeys`, `AndroidSessionKeys`): the store's session
  secret is kept in `noBackupFilesDir/chat/<realm>/<hash>.session`, sealed (AES-256-GCM) by its own Android Keystore key
  (`<alias>-session`, hardware-backed, no user authentication, `setUnlockedDeviceRequired(true)`), with the boot id
  bound into the encryption and a deadline on the boot clock (`elapsedRealtime`, which a changed wall clock does not
  move). `get` answers nothing -- and deletes the entry -- after a restart or past the deadline: the passcode is asked
  (Gardner's restart rule holds). Without it (0.1.2's safe default) a window would end with the app's process.
- **Rollback floor** (`RollbackFloor`, `AndroidRollbackFloor`): the highest store generation seen, sealed by another
  Keystore key (`<alias>-floor`) in `<hash>.floor`; an older store file (a restored copy) is refused as "changed outside
  the app". It goes with the store (forget, erase, a new store).
- **Counter key**: not needed: this app's device key answers without a prompt (no biometric key), so the core checks the
  counters' MAC itself (`setCounterKey` is for apps whose every `mix` needs the person).
- **A replaced Welcome** (`Joined.replaced`): `needsConfirmation == false` (this phone had been removed and is back):
  "You were added back to this conversation". `needsConfirmation == true` (this phone never saw a removal: it looks
  exactly like another member's fork): nothing changes; the thread shows "<inviter> added you to a conversation that
  replaces the one you have with <members>. The new one is with <members>. Nothing changed yet." with **Replace it**
  (`confirmReplace`) and **Keep mine** (`declineReplace`); the list says "Another copy of this conversation waits for
  your choice". The choice waits across restarts (`pendingReplacements`, saved with the client).
- **Remove old devices** fetches every stale member's signed list again first (the core refuses otherwise), from the
  button only.
- **"Changed outside the app"** (a `Storage` error: a rolled-back copy, or an edit of the counters): a plain screen
  says what it means and that the next attempt waits longer (up to 3 hours); "Back to the lock" or erase.
- **Store format v2**: a 0.1.1 store is upgraded at its first unlock; the cached unlock goes, so the passcode is asked
  once after the update.
- **A new identity over an existing one** (hearthd 0.144.0): with a second factor the relay answers 403 `needs: code`;
  the app shows a code box (authenticator, a mailed code, or a recovery code) and sends the same body again with `code`
  ("That code was not right", "used already", "expired" in words). Without a second factor it is allowed once an hour:
  "Chat was set up again on this account less than an hour ago ... Try again in N minutes." The store is kept meanwhile;
  the next start or "Try again" finishes it.
- **Waits and sizes**: every 429 of the relay (claims, sends, the identity, the undelivered-bytes quota) keeps the relay's
  sentence and adds "Try again in N minutes" from `Retry-After`/`retry_after`; a 413 says "Too large for chat: a message
  may be 256 KiB at most".

## After the independent review (2026-12-31, fable-4)
- **The animal passcode is not shown while it is entered**: the line above the grid says only "3 of 7 to 10 chosen";
  a picked tile gets a plain check mark, no number; TalkBack hears the count, never which animal or its place.
  "Show my picks" (off by default, like "Show what I type") shows the order and lets TalkBack name the picks.
- **First use never replaces an identity blindly**: whether the account already has a chat identity is asked first;
  only a 404 means "none". A timeout, a 5xx or no connection blocks the setup ("Could not check whether chat is already
  set up on this account: try again").
- **Forget and erase-after-N always tell the relay**: the device id is kept outside the store as a pending removal
  BEFORE the store is erased, and `DELETE /chat/devices/{id}` is retried at every start, when the network comes back
  and in the background check, until the relay confirms (2xx, or 404: already gone). The dialog and the note after it
  say which happened.
- **A gone Keystore key is said, never counted**: a marker beside the store records that the device key was made; if
  the Keystore later has no key, no new one is made (it would make the right passcode look wrong and could set off
  erase-after-N): the core answers `Platform`, nothing is counted, and the screen says "This phone's secure key is gone
  (restored, or its screen lock changed?). The chat on this phone cannot be opened: set chat up again."
- **The device id is never in the WebSocket URL** (web servers log URLs): `X-Hearth-Device` only.
- **Chat is off when the sign-in tokens could not be kept encrypted** (the Keystore refused EncryptedSharedPreferences):
  such tokens could replace the chat identity.
- **The default device name is "Android phone"** (the model is only offered as an example).
- **The notification actions** of the exported MainActivity (open the chat, the account, a message) count only with this
  install's random token, which only the app's own notifications carry.

## Stale devices (hearth-chat-core 0.1.1)
Setting chat up again on a phone (after "Forget chat on this phone", a reinstall, or a cleared app) makes a **new chat
identity** whose signed device list names only the new device. What the app does about the devices left over:
- **Its own**: right after the new identity is published (`chat-identity-set`), the engine asks `chat-devices`, hands
  the answer to the core **as it comes** (`{"devices":[...]}`, `ChatClient.staleOwnDevices`) and removes each id the
  core answers (`DELETE /chat/devices/{id}`). If any step fails, it is tried again at the next start (the record
  `state/me` keeps `stale_pruned` until it worked). The setup's warning says it: "Your other chat devices are removed
  from your account".
- **Other people's**: a person whose safety number changed and was not accepted here is neither started with nor
  added ("The safety number with <address> changed (they may have set chat up again): accept the new safety number
  first", with a button to their Safety number page). A new chat or an add leaves out claimed devices their account's
  list does not name (`CreatedConversation.skippedDevices`, `skipped_devices` in the add's commit body) and says
  "<address> has an old device that was left out." A refusal of the core because someone "has no current chat device"
  reads "<address> has not set chat up again on any current device."
- **In a conversation**: the member list is `Conversation.members` (current devices only; a title falls back to every
  MLS member's address so it never reads "Only you" while a new safety number waits). When `staleDevices` is not empty
  the thread says "Old devices are still in this conversation" and About offers **Remove old devices**
  (`removeStale(groupId)`, posted like any commit, 409 retried).

## Delivery
- **The live connection** (`LiveConnection`): the WebSocket at `wss://chat.<bd>/api/live?since=<cursor>` (the device id in the `X-Hearth-Device` header only, never in the URL, which web servers log)
  with the bearer token and `X-Hearth-Device`, resumed from the cursor; acks go as frames on the socket. The web
  client's rule for dropped connections, line for line: no frame for 60 s = the socket is dead: close and reconnect at
  once (backoff back to 1 s); a drop otherwise waits 1, 2, 4 ... 60 s with jitter; two sockets in a row that never
  open switch to the long poll (`chat-wait` through the API) for five minutes; a network that comes back
  (`ConnectivityManager` default-network callback) and the app coming to the foreground wake it at once (one plain
  catch-up first; a socket that spoke in the last 30 s is kept). The list's badge says Live, Connected (long poll),
  Reconnecting... or Offline.
- **The order of steps** (`ChatEngine`): a page is ingested by the core, the store saved and flushed, and only then is
  the cursor acked (the relay deletes what every device acked). A message is encrypted, written to the store (the
  ratchet moved) and only then posted; a 409 (the conversation moved on) catches up and encrypts again.
- **No push in v1.** While chat is closed, a WorkManager job (`ChatPollWorker`, every 15 minutes, only while the
  notification switch is on -- off by default; Android 13's permission is asked when the switch is turned on, not at
  launch) runs `BackgroundCheck`:
  - It **never opens the store and never decrypts.** It calls `chat-changes?since=<the cursor the app last processed>`
    as this phone's device (both from the plain marks above) and looks only at whether items are there and at their
    numbers.
  - It **does not ack and does not move the cursor**: the items stay on the relay, untouched, for the app to fetch,
    decrypt and ack when the person opens chat and unlocks it.
  - When the highest item number is above the last one notified, it raises **one** notification: title "New message",
    no sender, no text, no conversation, no count; channel `chat`, lock-screen visibility SECRET (channel and
    notification). Tapping it opens the app on the Chat tab, where the lock asks as usual.
  - An account whose chat is open on the screen is skipped (its live connection has them).
- **Offline**: v1 sends only with a connection. A message that could not go stays in the thread as "not sent" with
  Retry (its ciphertext kept, so Retry posts the very same bytes); there is no queue behind it. Unlocking works offline.

## Building against the core
The core's repository is private and its releases are not hosted yet, so the `.aar` is **not** in this repository:
`tools/fetch-chat-core.sh` puts `hearth-chat-core-<v>.aar` and its `.pom` into `third_party/maven/` (git-ignored) from
`HEARTH_CHAT_CORE_URL` (a directory, a `file://` URL, or an `https://` base URL) -- by default
`~/hearth-core-art/<version>`, the core's `tools/build-android.sh` output copied to the build machine -- and refuses
any bytes whose sha256 differs from `third_party/hearth-chat-core.pin`. The Gradle build of `:feature:chat` checks the
same hashes again (`verifyChatCore`, before `preBuild`), and JNA's `.aar` (the core's one dependency, from Maven
Central) against its pinned sha256 too. Bumping the core = a new version and new hashes in the pin file, in one
commit. When the hosting is decided (the plan's static Maven at `https://projects.silverliningsllc.com/maven/`, or
GitHub release assets), CI sets `HEARTH_CHAT_CORE_URL` (the workflow's repository variable) and the fetch step works
there too; until then CI fails at that step.

## Tests
- JVM (`./gradlew :feature:chat:testDebugUnitTest`): the passcode rules and the animal grid's order and shuffle
  (`PasscodesTest`), the catch-up loop and the background check with a fake relay -- never an ack, never a moved
  cursor, one notification per new item number (`SyncTest`), the live connection's watchdog, backoff, long-poll
  fallback and wake with a fake clock and fake sockets (`LiveTest`).
- Device (`RELAY_JS=<core>/tests/relay-stub/relay.mjs tools/chat-device-tests.sh`): the REAL core (x86_64 on the
  emulator), the real Keystore key and store, against the core's relay stub on the build machine through `adb reverse`
  (cleartext to 127.0.0.1 is allowed for the test APK only). `ChatEngineRelayTest`: a request and its acceptance, both
  ways, a reply, a reaction, a name, equal safety numbers and the verified mark, a group of three, the lock windows, a
  wrong passcode counted, the restart rule, Lock now, search, the long poll carrying a message, the background check
  while locked (no ack, the item still there for the app), the canary absent from every store file, forget; plain words
  for an unknown address; wipe-after counting. `ChatUiFlowTest`: first use with a PIN (the unticked box refused in
  words), FLAG_SECURE on the window, a new chat by address, a message out and one in, Lock now and the PIN, the alpha
  page; first use with the animal grid and unlocking with it; the grid's 24 named tiles.

## Strict setup and the reset (0.18.0: hearth-chat-core 0.2.0, hearthd 0.147.0)
Chat release 1 (design `2026-12-31_feature_one-passcode-multidevice-chat`, copy deck `setup-copy.md` section 9).
- **Hearth makes the passcode.** First use shows **four random words** from the core's generator
  (`generatePasscodeWords()`: the OS random source, the 7,772-word list, 51.7 bits; the app never makes words itself)
  on three screens: **Your chat key** (the words large, tap to hide, *Save to password manager*, *Print recovery
  sheet*, *I saved them*), **Type them once** (the core's normaliser: any case, any separators, a scanned sheet's
  payload too; a wrong entry says "Those are not the same words. Look again." and never which word), **Chat is ready**.
  Unlocking the chat store is the same four words typed; the app lock's timing (every open, daily, weekly), "always
  after a restart" and erase-after-N are unchanged and sit under *More options*, with the phone's name and -- only
  there -- the **10-animal grid** as the one alternative. PIN, passphrase and 7 to 9 animals are gone from every screen.
- **Save to password manager** = the platform's Credential Manager (`androidx.credentials`, `CreatePasswordRequest`:
  the account's address is the user name, the words the password), so Google Password Manager, 1Password, Bitwarden
  and the like offer to store it. Where no provider takes it (an emulator, a phone with none) the words are copied to
  the clipboard marked sensitive and the screen says to paste them into a password manager now. Never a Hearth note, a
  file, or a share sheet.
- **Print recovery sheet** = Android's print dialog (which also offers *Save as PDF*) for one page drawn by
  `SheetDraw`: the core's `recoverySheet` title, the four words, the **QR of `hearth-words:v1:<word-word-word-word>`**
  (zxing, drawn as vectors), the core's warning line and "Made on <date> for <address>". Nothing is stored.
- **The reset** (hearthd 0.147.0 dumped every account's chat setup). The phone records the relay's `reset_epoch` next to
  its store (`Me.setup_epoch` inside the encrypted store, and `ChatMarks.epoch` in plain preferences so a locked
  phone and the background check can read it) and sends it as `setup_epoch` on the device-add (`GET /devices` first,
  a second `409 chat_reset_required` reads it again once). It resets on: an answer with a greater `reset_epoch`; any
  `409 chat_reset_required`; no chat identity on the relay for this account after an unlock (`GET identity/<me>` 404);
  or a store that records no epoch (the alpha's format). Reset = the core's `wipeLocalChatStore(path)`, then what only
  the app can delete -- the **Android Keystore key and its marker, the session key, the rollback floor** -- and the
  plain marks; then "Chat has been reset. Set it up again." with one button, *Set up chat*, into the strict setup. The
  background check never erases; it marks `resetPending` and the app erases and shows the screen when it opens.
- Order with the server: the new client works against a hearthd without the epoch (no `setup_epoch` is sent, 0 is
  recorded) but erases an alpha store it finds; hearthd 0.147.0 refuses an app that does not send `setup_epoch`, so the
  app ships first or together.
