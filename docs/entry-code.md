# The Entry Code (0.19.0)

A short code, or a few pictures, that opens the app. Nothing else does: not the fingerprint, not the face, not the phone's
own screen lock (the phone's lock is the phone's business). It is **optional**, it is for **this phone only**, and it is a
**gate, not encryption**: the chat keeps its own protection (the device key), which this does not touch.

## Setting one
After signing in the app asks once: **Set an Entry Code** or **Not now**. Settings > Entry Code does the same later, and
turns it off (it asks for the code first). **Signing out of the last account by any route (the person's or the suite's) clears
the code**; the next sign-in offers a new one. A person who had the old fingerprint/face lock on is asked once after the update.

You choose the kind when you set it, and type or pick it twice:

The four kinds are an even 2 x 2 of equal buttons: Characters, Animals, Cars and things that go, Foods.

- **Characters**: 4 to 32.
- **Animals**, **Cars and things that go** or **Foods**: 4 to 10 pictures, picked in order, from a grid of 24 (6 across, 4
  down; 4 across on a narrow screen; every tile at least 48 dp). Every tile has a spoken name for TalkBack. The picks show as
  filled dots, never as pictures; **Show my picks** names them while you want to see them. A pick is stored by its name
  (`tiger`, `fire-truck`, `pizza`), never a glyph, because the phone's emoji art differs from maker to maker.

It is kept as a salted PBKDF2-HMAC-SHA256 hash in Keystore-protected storage (never the code itself). A phone whose
Keystore refuses gets plain preferences; the hash is salted either way.

## When it is asked
- after the phone **restarts**, or the app was killed (a cold start always asks);
- after a **time away**: the entry timeout. The realm's default is 15 minutes; you may choose any length up to the realm's
  maximum (28 days) in Settings, typed as minutes (`90`) or with units `w d h m` combined (`2d4h5m`, any case), or with the
  buttons 1 minute, 15 minutes, 1 hour, 1 day, 1 week. Above the maximum the app says so in a sentence. The away time is
  measured with the phone's elapsed-realtime clock, so setting the clock back does not keep the app open;
- after the **hidden lock**.

Never while the app is in front and in use.

## The hidden lock
Press and hold (about 0.8 seconds) the name at the top of any screen. The app locks at once: chat's keys leave memory, the
live connection closes, and the code screen shows. It is never labelled; Settings > Entry Code says where it is, in one
sentence. The press only watches: buttons in the bar keep working.

## Wrong codes
Three wrong tries in a row wait **10 minutes**. Each further wrong try waits longer: 1 hour, 12 hours, 1 day, 1 week,
1 month (30 days), 1 year, 10 years, 100 years. The screen counts down ("Try again in 9 min 40 s"). A right code starts
the count again. The count and the time the wait began are kept in protected storage and survive the app being killed. The
wait is measured with the larger of the wall clock and elapsed realtime, so setting the clock back does not shorten it
(after a phone restart only the wall clock is left, which is the limit of a phone with no trusted time). It keeps a curious
friend out; it is not the protection of the data: anyone who knows the password can choose a new code at once.

## Forgot it?
On the code screen, **Forgot it?** signs in again through the app's ordinary sign-in (the browser: password and second
factor; the request carries `prompt=login`, asking the suite to ask for the password even when the browser still has a
session, and a suite that ignores it behaves as an ordinary sign-in) and then lets you choose a **new** Entry Code. Nothing is lost and the app is not installed again. Until then the
app shows only the code screen.

## While locked
- The recents picture is blank: `FLAG_SECURE` whenever the app is locked or not in front, and
  `setRecentsScreenshotEnabled(false)` on Android 13+ while a code is set.
- A notification for new mail shows no sender, subject or address: **New mail**, "3 new messages", hidden on the phone's own
  lock screen too. Chat's notification already says only "New message". Unlocked, notifications behave as before.

## The realm's name and numbers
The realm's name (`realm_name` in the account answer, for example "MailMasker") is what the code screen shows; the app's own
name is the fallback. The default and the maximum timeout come from `app.entry_code` (`default_timeout_minutes`,
`max_timeout_minutes`); a suite that sends none gets 15 and 40320.

## In the code
`app/.../entry/`: `EntryLogic.kt` (the rules, the hash, the wait schedule, the timeout parser: pure), `EntryVault.kt` (the
stored code and wait; injectable clocks), `EntryPictures.kt` (the three grids), `EntryWidgets.kt` (the grid, the dots, the
hidden-lock modifier), `EntryScreens.kt` (setup, offer, the gate, Settings). `lock/AppLock.kt` decides when it asks.
Tests: `app/src/test/.../entry/` (JVM) and `app/src/androidTest/.../entry/EntryCodeFlowTest.kt` (emulator).

## With chat (0.20.0)
Chat no longer has a lock of its own: its store opens with the phone's device key (`docs/chat.md`), and the Entry Code is
the only thing the person types to get in. While the code is being asked, chat opens nothing (no key in memory); the
hidden lock and the time away close the chat store in memory, and the right code opens it again.
