# The connect link

A person connecting the app needs two things the suite knows and they may not have at hand: the suite's base
domain and their address. The suite hands both over as a **connect link**, shown as text and as a QR code on the
account page ("Get the app") and in the welcome mail (hearthd 0.106; `docs/login.md` there).

## The two forms
| form | example | who opens it |
|---|---|---|
| https | `https://account.example.com/app/connect?u=you%40example.com` | a phone with the app installed opens the app (an Android App Link once the suite publishes `/.well-known/assetlinks.json` with the app's package and signing fingerprints; a choice between browser and app before that); a phone without it opens the page, which says what the app is and links the store and GitHub |
| scheme | `hearth://connect?bd=example.com&u=you%40example.com` | only the app; what the QR code carries as a fallback and what the in-app scanner reads |

`u` is optional in both: without it the app asks for the suite only and the login page asks for the address.

## What the app does with it
`ConnectLink.parse` (app module) takes either form and yields `ConnectTarget(baseDomain, email?)`:
- https: the host must start with `account.` (or `login.`), the path must be `/app/connect`; the base domain is the
  host without that prefix.
- hearth: the authority must be `connect`; `bd` must look like a domain.

The target goes to `ConnectScreen`: discovery, registration if needed, the Custom Tab with `login_hint=<email>`.
The password is typed on the suite's login page, never in the app. The link never carries a secret: knowing it
proves nothing and grants nothing.

## The manifest
```xml
<intent-filter android:autoVerify="true">   https://*/app/connect  (any suite)
<intent-filter>                             hearth://connect
```
The https filter names every host, so Android cannot verify it as an App Link by itself; a suite that lists the
package in its `assetlinks.json` turns the link into a verified one for that suite (M2 of the plan).
