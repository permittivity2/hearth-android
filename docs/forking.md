# Forking

Hearth for Android is generic: nothing in the code names a suite. A fork changes `gradle.properties`:

```properties
hearth.appName=Acme Mail                 # the launcher name, the "<App> for Android" the consent page shows
hearth.applicationId=com.acme.mail       # the package AND the OAuth redirect scheme: must differ from the stock one
hearth.defaultBaseDomain=acme.example    # pre-filled on the onboarding screen; empty = the person types or scans
hearth.accent=#9a4a2e                    # the accent colour of the theme
hearth.sourceUrl=https://github.com/acme/mail-android
```

Then:
- **Icon**: `app/src/main/res/drawable/ic_launcher_foreground.xml` and `colors.xml`'s `ic_launcher_background`.
- **Theme**: `core/ui/.../Theme.kt` holds the stock skin's tokens (hearthd's `share/theme/default/theme.css`); a
  fork may replace the palette wholesale.
- **Signing**: never in the repository. A release build takes a keystore from outside the tree (a `keystore.properties`
  the `.gitignore` already excludes, or CI secrets).
- **Registration**: the app registers itself with every suite as `<appName> for Android`, `software_id hearth-android`;
  a fork may change `software_id` in `ConnectViewModel` to its own name so administrators tell the apps apart on
  the suite's OAuth clients page.
- **The connect link**: the scheme form is `hearth://connect`; a fork that wants its own scheme changes the manifest's
  second `intent-filter` and `ConnectLink.parse`. The https form works for any suite as it is.
- **Licence**: AGPL-3.0. A fork that ships to users publishes its source.

The API the app talks to is hearthd's (`docs/api.md`); a fork that adds abilities server-side regenerates
`core/api/.../Abilities.kt` with `tools/abilities_to_kotlin.py` and adds the Retrofit functions and models.
