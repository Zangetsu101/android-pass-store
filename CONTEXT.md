# Domain Context

## Pass Store

Entries are GPG-encrypted files in the standard `pass` format:

- Line 1: the secret (password, card number, etc.), except for OTP-only entries
- Lines 2+: key-value pairs (`key: value`)

**Entry Text**: The decrypted contents of a pass entry: line 1, the notes and any OTP Lines. The type of an entry comes from its path, so login and card entries have the same Entry Text format.

**Recipient**: An identifier in the nearest `.gpg-id` for the entry. An
identifier can be a long key ID, a fingerprint, or an email address. A
folder inherits its parent's recipients when it has no `.gpg-id`.

**Round-trip rule**: An edit preserves each hidden line, including every
**OTP Line**, in its position among the surrounding lines. It also preserves
the original line endings and final newline.

**Generated Password**: A password that the app made with the generator, which the user did not change by hand after that. A commit for it uses the `pass generate` message.

**Generator Default**: The settings that the generator uses until the user changes them. They are the same as the defaults of `pass generate`: the length is 25, and all four sets are on (upper case, lower case, digits and symbols). The symbols are the 32 ASCII characters in `[:punct:]`.

**Note Field**: A line in the notes that matches `key: value`. The key is one word with no space before the colon. At least one space follows the colon, and the value is not empty. So `cvv:123` and `https://x.com` are not Note Fields. Keys ignore case. When the app reads one key, such as `cvv`, the first Note Field with that key wins. Entry detail shows each Note Field as a row with a copy button, and autofill reads card fields from Note Fields.

**Username Line**: The first Note Field with the key `username`, `login` or `user`, in that order of keys.

**Secret Note Field**: A Note Field whose key names a secret: `pin`, `cvv`, `secret`, `answer`, `recovery`, or a key that contains `password`. The key ignores case. Entry detail blurs its value until the user taps it.

**Given Password**: A password that the user typed or changed by hand. A commit for it uses the `pass insert` or `pass edit` message.

**Entry Search**: The search in the entry browser. It never hides an entry. It ranks every entry by the best match of the query with the username, the domain or the path. The search ignores the difference between upper and lower case. An exact match comes first, then a match at the start, then a match inside the text, then the other entries by the fewest changes to the text.
_Avoid_: filter

## Settings

**Session Timeout**: The time that a session stays active with no use. The default is 5 minutes.

**Clipboard Timeout**: The time after which the app removes a copied secret from the clipboard. The default is 45 seconds.

**Default View**: The layout of the entry browser when it opens: `tree` or `flat`. The default is `tree`.

## App Updates

**Update Channel**: The set of GitHub releases that the app offers as updates. `stable` offers tagged releases that are not prereleases. `nightly` offers nightly prereleases and stable releases, whichever has the higher version. The default is `stable`.

**Automatic Update Check**: The check for a new release when the app opens. It runs at most once in 24 hours on each Update Channel. The 24 hours start at the last check that succeeded. It shows no error.
_Avoid_: background check, throttle

**Manual Update Check**: The check that the user starts in settings, or that a change of Update Channel starts. It ignores the 24 hours and shows why it failed.

## OTP Entries

**Password + OTP Entry**: A pass entry with a password on line 1 and an `otpauth://` line below it.

**OTP-only Entry**: A pass entry with an **OTP Line** and no first-line password. It may also contain notes.

**OTP Line**: A line starting with `otpauth://` after leading spaces and tabs are removed. The first OTP Line wins; every OTP Line is excluded from passwords and notes, including invalid and unsupported lines. The entry editor keeps OTP Lines as they are. Only an **OTP Link** can add an OTP Line or replace the first one, as `pass otp append` does. HOTP and OTP in Credential Manager are deferred.

**OTP Link**: An `otpauth://` link that another app opens with pass, for example from a QR code in the camera app. The add otp screen saves its OTP Line to an existing entry or to a new OTP-only Entry. The link label gives the issuer and the account, which the otp card shows above the code.

## Entry Path Convention

Pass entries are `.gpg` files. `domain` and `username` are parsed from the file path at index time — no decryption required.

**Rule:** strip `.gpg`, split by `/`, take the last two segments.

- `username` = filename minus `.gpg` (always the last segment)
- `domain` = immediate parent directory name (second-to-last segment), or `null` if the file is at the store root

After decryption, a **Username Line** wins over the file name. The app reads the keys `username`, `login` and `user` in that order, and the first key that it finds wins. Autofill fills the Username Line, and the entry detail header shows it. The autofill suggestion list still shows the file name, because the app cannot decrypt before the user picks an entry.

**Flat Store**: A store that keeps each login in one file at the root, with the site as the file name, such as `github.com.gpg`. An entry path with no `/` and with a `.` is a Flat Store path. The path gives the URL, so the notes editor has no `url:` chip for it.

Any path segments above the parent directory are organizational and are discarded. Both of these resolve identically:

```
github.com/alice.gpg          → domain=github.com  username=alice
web/github.com/alice.gpg      → domain=github.com  username=alice
```

For **Card Entries**, the first directory segment named exactly the lowercase `cards` or `credit-cards`, and every segment before it, are stripped first. The same rule then applies:

```
cards/visa/my-card.gpg                → domain=visa        username=my-card
cards/my-card.gpg                     → domain=null         username=my-card
finance/cards/visa/my-card.gpg        → domain=visa        username=my-card
finance/cards/my-card.gpg             → domain=null         username=my-card
```

**`domain` semantics differ by entry type:**

| Entry type               | `domain` used for                                                                                                         |
| ------------------------ | ------------------------------------------------------------------------------------------------------------------------- |
| Login entry              | Autofill matching (DNS subdomain + package name reversal) AND display label                                               |
| Card entry               | Display label only — cards match all card forms regardless of domain                                                      |
| Login entry, `domain=null` | Skipped by domain and package matching. Reachable through search, the entry browser, or Autofill History |

The `domain` field is expected to be a DNS domain name for login entries. Non-DNS parent directories (e.g. `personal/`, `work/`) must not be the immediate parent of a login entry or they will be treated as the domain.

Package name matching uses only a `domain` that has a dot. For example, `github.com/alice.gpg` matches the app `com.github.android`, but `github/alice.gpg` matches no app. The add otp screen depends on this rule. Its default path for a new **OTP-only Entry** is `otp/<issuer>/<account>`. It changes the dots in the issuer to `-`, so login autofill does not offer the entry; OTP autofill still matches entries under `otp/` by issuer folder. An OTP-only Entry that the user saves under a DNS folder, such as `github.com/`, still matches.

## Git Sync

The app syncs the pass store via JGit over SSH. Key constraints:

- **GitHub only.** Host verification accepts only GitHub's known SSH fingerprints (ed25519, ecdsa-nistp256, rsa). Any other host (GitLab, self-hosted, etc.) will fail host verification.
- **Sync.** Fetch the tracked branch, rebase local commits onto it, then push any unpushed commits. With no local commits, the working copy fast-forwards. When you create, edit, or delete an entry, the app commits locally and tries to push in the background. The user starts a sync. A push after a save also starts one sync if the remote has new commits.
- Sync returns a `SyncResult` with `newEntries` (added + modified `.gpg` paths), `removedEntries` (deleted `.gpg` paths), and `pushedCommits` (the number of pushed commits). The result lists a rename as a deletion and an addition.

**Unpushed Commit** — a commit reachable from the device branch and absent from the fetched remote branch. It remains local until a push succeeds.

**Conflict** — a sync cannot replay local changes safely, such as when both branches change the same encrypted entry. The local commits stay available. The user can explicitly discard them and start again from the fetched remote branch. The app compares the device branch with the last fetched remote branch, so it finds the Conflict again after a restart and without a network.

### SSH Auth Source

The SSH key used for git remote access has one of two **sources**, chosen during onboarding (clone step, 2/2):

- **Device key** — an ed25519 keypair generated on device. Default when the imported GPG key carries no usable auth subkey.
- **GPG auth subkey (derived key)** — when the imported GPG key carries an ed25519 subkey flagged for **Authentication**, its private material is extracted (once, at clone time, after a GPG passphrase prompt) and stored as the SSH key. Only ed25519 auth subkeys qualify; RSA/ECDSA auth subkeys are ignored (treated as no usable key). The newest qualifying subkey is chosen automatically.

Regardless of source, the resulting keypair is stored identically in `SshKeyStore` (Keystore-wrapped, no passphrase at sync time), so all downstream git sync is source-agnostic. The chosen source is persisted (provenance) for display in Settings. The derived key is **not** auto-registered on GitHub by uploading the GPG key — the `ssh-ed25519` public key must be added under GitHub → SSH keys separately.

## GPG Key Import

The keypair imported during onboarding (step 1/3) and stored as the full armored secret ring. Recommended export is `gpg --armor --export-secret-subkeys` — which keeps the master key offline as a **stub**.

**Usable Encryption Key**:
A subkey that is encrypt-capable, valid (not expired, not revoked), **and** carries private key material. Import requires at least one — without it the store can never be decrypted.
_Avoid_: "encryption key" alone (ambiguous — a stub advertises encrypt capability via its public flags but cannot decrypt).

**Stub Key** (public-only):
A key present in the secret ring with no private material — a gnu-dummy master (from `--export-secret-subkeys`) or a smartcard-diverted subkey. Reports capability and a passphrase state, but cannot extract a private key. Stubs are excluded from both the usable-encryption check and the passphrase check.

**Import is rejected when** (checked in this order):

1. **Malformed** — not parseable as a secret key ring (e.g. a public-only `gpg --export`).
2. **NoEncryptionKey** — no encrypt-capable subkey at all.
3. **ExpiredEncryptionKey** — an encrypt-capable subkey exists but all such keys are expired/revoked.
4. **PublicKeyOnly** — a valid encrypt-capable subkey exists but has no private material (stub/smartcard).
5. **NoPassphrase** — any private-bearing key is unprotected (S2K). Required by [ADR 0002](docs/adr/0002-threat-model.md): the at-rest ring's security reduces to S2K passphrase strength, for every secret it contains.

**Recipient mismatch** cannot be detected at import (no ciphertext or passphrase available then). A ring that passes all checks can still fail every decrypt if the store was encrypted to a different key — surfaced only at decrypt time as a "couldn't decrypt with the imported keyring" message.

## Credential Access

**External Credential Surface**:
A system-mediated flow that can release a secret to another app, currently AutofillService and Credential Manager.
_Avoid_: Autofill only, credential UI

Relationships:

- An **External Credential Surface** always requires fresh biometric confirmation before releasing a secret.
- The internal app browser may use the active session/passphrase cache; external credential surfaces may not.
- An open editor draft is not an **Unlocked Entry**.

**Unlocked Entry**:
The **Entry Text** of one entry that a screen holds in memory after a decrypt. A screen hides it when the app goes out of view, checks **Auto-lock** when it comes back into view, and keeps showing it when it is in view but not in focus.
_Avoid_: session, held entry

**Auto-lock**:
The app forgets an Unlocked Entry 60 seconds after the decrypt, when the session ends, when the user leaves the screen, or when the user locks it. A reveal or a copy does not extend the 60 seconds.
_Avoid_: session timeout (that term is for the passphrase cache)

**Fill Target**:
The place that asks for an autofill. It is the web domain of a browser form, or the package name of a native app.

**Autofill History**:
The record on the device of the entry that the user filled last on each **Fill Target**. It holds entry paths, never secrets.

Relationships:

- For a login form, the last login filled on that Fill Target is suggested first if it still exists in the index, even if domain or package matching misses it.
- For an OTP form, the last OTP entry filled on that Fill Target is suggested first, followed by the last login filled on that Fill Target, then domain, package, and `otp/` folder matches.
- For a card form, **Autofill History** only sorts the suggestions.
- Every fill still requires biometric confirmation.

## Card Entry

A **Card Entry** is a pass entry whose path contains a directory segment named exactly the lowercase `cards` or `credit-cards`; that segment marks the root of the card subtree. It is detected at index time from the file path — no decryption required.

**Card Folder**: A folder named exactly `cards` or `credit-cards`, or any folder below it. An entry in a Card Folder is a Card Entry. The new-entry form switches to `card` when the user types a path that enters a Card Folder.

**File format:**

```
4532015112830366
cvv: 123
expiry: 12/27
cardholder: John Smith
```

- Line 1: card number
- `cvv`: security code
- `expiry`: expiry date as `MM/YY`
- `cardholder`: name as it appears on the card

The app saves a new or changed card number as digits only, with no spaces. An edit that keeps the number writes it back as it was.

A user can write line 1 by hand with spaces or dashes, such as `4532 0151 1283 0366`. When line 1 has only digits, spaces and dashes, autofill and copy use the digits, and entry detail shows them in groups. Any other line 1 is used as it is written.

Card entries are filled as a unit — selecting one fills all card fields in the target form simultaneously.
