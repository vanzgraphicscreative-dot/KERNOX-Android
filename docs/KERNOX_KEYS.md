# KERNOX product keys

KERNOX asks for a product key (or the one free 24-hour trial) before the main app opens.
Keys are **offline**: the app verifies them with an ECDSA P-256 public key built into the APK, so no
server is needed. The private signing key never leaves the machine you generate keys on.

## Plans

| Plan | Key code | Time from activation |
|---|---|---|
| 1-Day Trial (free trial key or in-app trial button) | `T` | 1 day (24 h) |
| 1 Week | `W` | 7 days |
| 1 Year | `Y` | 365 days |
| Lifetime | `L` | Never expires |

Time starts when a key is **first activated** on the phone, not when it was generated.
A lifetime key upgrades any active plan and never expires; adding a timed key afterwards leaves it
unchanged. Treat lifetime keys as owner/private keys: anyone who has the key string can activate it.
Re-entering the same key never restarts or extends it. Entering a new key while a license is active
extends it from the current expiry date. The in-app free trial starts from the button tap and can
only be used once per install.

## Generate keys

Requires Node.js (already used by the training tools).

```powershell
# One-time: create the signing key pair (private key stays in tools/kernox-keys/, git-ignored)
node tools/kernox-keygen.mjs init

# Show the public key (already embedded in app/src/main/java/com/aimbuddy/license/License.kt)
node tools/kernox-keygen.mjs pubkey

# Generate keys
node tools/kernox-keygen.mjs key --plan trial
node tools/kernox-keygen.mjs key --plan week
node tools/kernox-keygen.mjs key --plan year --count 10
node tools/kernox-keygen.mjs key --plan lifetime   # never expires; keep private

# Check a key
node tools/kernox-keygen.mjs verify KX1.xxxxx.yyyyy
```

`init` saves:

- `tools/kernox-keys/private-key.pem` — **secret**. Never commit, never put it in the APK, never share it.
- `tools/kernox-keys/public-key.txt` — safe to share; its base64 line is `LicenseVerifier.PUBLIC_KEY_BASE64`.

If you run `init --force` or delete the key folder, a new key pair is made and **old keys stop
working** until you paste the new public key into `License.kt` and rebuild the app.

## Key format

`KX1.<payload>.<signature>`

- `payload` — 9 bytes, unpadded base64url: version (`1`), plan letter (`T`/`W`/`Y`/`L`), issue time
  (4 bytes big-endian Unix seconds), 3 random id bytes.
- `signature` — ECDSA P-256 with SHA-256, ASN.1 DER, unpadded base64url, over the ASCII text
  `KX1.<payload>`.

Whitespace and line breaks are ignored when pasting. The key is case-sensitive after the `KX1.` prefix.

## Activating a key on the phone

1. On the PC, copy the **whole** key line (it is about 111-118 characters and has two dots).
2. Send it to the phone as text, or open the key file on the phone.
3. In KERNOX's activation screen, tap **Paste key from clipboard** and then **Activate**. The app
   pulls out `KX1...` itself, so a pasted header, line breaks or trailing note are harmless.

If you paste with the phone keyboard instead of the button, autocorrect can change letters in the
key. The app maps common lookalikes (curly dashes, fullwidth characters, non-breaking spaces) and
tries the few valid signature lengths, but it cannot repair arbitrary substitutions.

## Troubleshooting "not genuine" / "incomplete"

- **Generate keys from this repository folder** (`cd` into the folder that has `tools` and `app`):
  `node tools/kernox-keygen.mjs key --plan week`.
- **Check a key the way the app does:** `node tools/kernox-keygen.mjs verify KX1...`. It now
  verifies against the public key embedded in
  `app/src/main/java/com/aimbuddy/license/License.kt` and says `valid for this app` only when the
  installed app will accept it.
- **Never run `init` or `init --force` on a working setup.** That creates a new key pair; keys from
  the old private key then stop working. `key` and `verify` now refuse/warn when
  `tools/kernox-keys/private-key.pem` does not match the public key in `License.kt`.
- If you lose `private-key.pem`, restore it from your backup. If you really must replace the key
  pair, paste the new base64 line from `public-key.txt` into `License.kt` and rebuild/reinstall the
  APK before handing out keys.
- An `incomplete` error means only part of the key was pasted; copy the full line and use the Paste
  button. A `not genuine` error on a full key usually means the key belongs to a different key pair
  (see the previous point) or a character was changed.

## Enforcement and limits

- Time left is counted with Android's monotonic boot clock (`SystemClock.elapsedRealtime()`).
  Moving the phone's date/time forwards or backwards while it stays on does not shorten or extend a
  timed key or the free trial. After a reboot the wall clock accounts for the time the phone was
  off; moving the clock back across a reboot never adds time, though time before that reboot may go
  uncounted.
- `AssistService` checks the license before starting and every 5 seconds while the assist runs, so
  an expired key/trial stops the assist even when the app's screen is closed.
- Used-key fingerprints and the trial-start marker are stored twice (in `kernox_license` and
  `kernox_license_records`), and activation/trial writes are committed synchronously, so losing or
  corrupting one preference file does not give out a fresh trial or make a spent key work again.
- Offline keys are not tied to a phone. Anyone who receives a key can use it on another phone.
- Someone with root access or who clears the app's data (Settings -> Apps -> KERNOX -> Storage ->
  Clear data) can still erase both records. For per-device limits or real anti-piracy you need an
  activation server; this implementation is an offline gate suitable for beta testers, giveaways
  and casual distribution.

## License warning

AimBuddy's license (`LICENSE`) forbids selling, renting, sublicensing for a fee, or otherwise
commercially monetizing the software or a derivative. KERNOX is a derivative, so **do not sell these
keys** or charge for access to the app. Distribute keys for free, keep the `LICENSE` file, keep the
"Based on AimBuddy" credit and link, and stay open source under the same license. If you want to
monetize an app like this, build on a codebase whose license permits commercial use.
