# KERNOX updates

KERNOX updates itself from its own GitHub Releases:

- Repository: `vanzgraphicscreative-dot/KERNOX-Android` (branch `main`)
- Release tag: `v<versionName>` (for example `v0.3.5-beta.5-kernox.2`)
- Release asset for debug installs: `KERNOX-<versionName>-debug.apk` (package `com.kernox.debug`)

## What the app does

1. When KERNOX opens (and when it comes back to the foreground, at most once every
   10 minutes), `AppViewModel.checkForUpdate` reads the Releases list from GitHub.
2. `ReleaseFeed` picks the newest release whose version is newer than
   `BuildConfig.AIMBUDDY_VERSION`. Pre-releases are only offered to builds that
   are themselves pre-releases (all `-kernox.N` builds are).
3. Automatic checks (with **Settings > Check for updates automatically** on, the
   default) also download the APK right away and show progress on the Home row.
4. `AppUpdater` verifies the download before it can be installed: GitHub's
   SHA-256 digest, exact size, package name, a strictly higher `versionCode`, and
   the same signing certificate as the installed app.
5. When the screen is in the foreground and the assist is off, Android's installer
   is opened automatically. Allow KERNOX to install apps the first time; after
   that, Android's own confirmation is all that remains. An update is never
   installed while the assist is running.
6. `AppUpdatedReceiver` reopens KERNOX after Android replaces it.

The updater is a convenience gate, not DRM: Android still checks the signing
certificate itself and refuses a mismatched or downgraded APK.

## Following AimBuddy releases automatically

`.github/workflows/kernox-sync-upstream.yml` runs every 6 hours and can be started
by hand from the Actions tab.

- It reads the latest release of `1337Xcode/AimBuddy`.
- If that tag differs from `.github/upstream-synced.txt`, it merges the upstream
  release tag into `main` with `git merge -X ours` (KERNOX's lines win where
  upstream edited the same lines; all other upstream changes arrive normally).
- It sets `versionName` to `<upstream version>-kernox.1` and increments
  `versionCode` in `gradle.properties`, updates `.github/upstream-synced.txt`,
  runs the unit tests and builds the debug APK.
- On success it commits, tags `v<versionName>`, pushes both to `main` and creates
  a GitHub Release with the APK and GitHub's asset digest. Phones pick it up on
  their next automatically triggered check.
- If the upstream merge or build fails, nothing is pushed or released; fix the
  conflict on `main` locally and push, or run the workflow by hand.

Manual KERNOX-only release: **Actions > KERNOX Sync Upstream & Release > Run
workflow**, set `bump` to true. That increments the `-kernox.N` suffix and
`versionCode` of the current `main` and publishes it without waiting for
AimBuddy.

### Required repository secrets

The workflow signs the APK with the same key as the existing KERNOX installs.
Without them it stops instead of publishing an APK Android would refuse:

| Secret | Meaning |
| --- | --- |
| `KERNOX_KEYSTORE_BASE64` | Base64 of the signing keystore (the debug keystore that signed the published debug APKs) |
| `KERNOX_KEYSTORE_PASSWORD` | Keystore password |
| `KERNOX_KEY_ALIAS` | Key alias |
| `KERNOX_KEY_PASSWORD` | Key password |

`kernox-build.yml` (tests + artifact on every push) uses the same secrets when
present, so its artifact is signed with the same key too.

## Version rules

- `aimbuddy.versionName` must match the release tag without the leading `v`.
- `versionCode` must increase with every published APK, or Android and the
  updater reject it as "not newer".
- Never reuse a release tag with a different `versionCode`: the installed app
  compares the tag version with its own version name and would keep offering the
  release whose APK it cannot accept.
