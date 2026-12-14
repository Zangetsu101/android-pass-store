# pass.android

> Modern Android autofill for your [`pass`](https://www.passwordstore.org/) password store - biometric-gated, syncs over SSH.

## Motivation

I use [`pass`](https://www.passwordstore.org/), the standard Unix password store, and I wanted a modern Android client backed by my existing git repo.

Three things pushed me to build this:

- **First-class modern autofill.** I wanted deep integration with the current Android credential stack (`AutofillService`, Credential Manager on Android 14+, and strict `BIOMETRIC_STRONG`-only prompts with no PIN fallback), not a bolt-on.
- **Clean-slate modern codebase.** [Android Password Store (APS)](https://github.com/android-password-store/Android-Password-Store) was archived on **Oct 15, 2024**; [an active fork](https://github.com/agrahn/Android-Password-Store) continues it (including passkeys on Android 14+). I wanted a smaller, clean-slate Jetpack Compose client built around my own security model and workflow rather than inheriting the legacy APS codebase.
- **Built for my flow.** This is a personal project shaped around how I want to use `pass` on a phone: fast biometric autofill first, plus creating, editing, generating passwords for, and deleting entries without waiting to get back to a laptop.

It's a personal-use project first. But if you're a `pass` user looking for a maintained, autofill-first Android client, it may fit you too.

## Objectives

What the app does:

- **Onboard:** generate an on-device SSH keypair for git auth, import your existing GPG key, and optionally reuse an authentication `[A]` subkey if one is available.
- **Sync:** clone, fetch/rebase, and push your `pass` repo over SSH, with local conflict recovery.
- **Create, edit & delete:** add and edit logins and cards (in-app or directly from an autofill prompt when no match exists), generate passwords on device, and delete entries; encrypt, commit, and push to GitHub. The nearest `.gpg-id` must list only the imported key.
- **Browse & search:** list all entries with directory structure preserved; fuzzy, case-insensitive search.
- **Decrypt & view:** GPG-decrypt an entry behind a biometric prompt; view password or card fields, `pass-otp` TOTP codes, structured note fields (with sensitive values blurred), and notes.
- **Autofill:** surface login and card credentials via `AutofillService` (Android 8+, with inline suggestions on Android 11+ and an option to create a missing entry on the spot), and serve logins via Credential Manager (Android 14+).
- **Manage:** session timeout, manual lock, manual sync, in-app updates (stable/nightly channels), clear autofill history, and clear-all-data, in settings.

## Screenshots

| Entry browser | Password & TOTP | New entry & generator | Card entry |
| :-----------: | :-------------: | :-------------------: | :--------: |
| <img src="docs/screenshots/07-entry-browser.png" width="210" alt="Entry browser with search"> | <img src="https://github.com/user-attachments/assets/318123a5-95c9-4469-b7d9-0c392cc47dae" width="210" alt="Entry detail with password and TOTP code"> | <img src="https://github.com/user-attachments/assets/93baf902-7466-4019-9745-ae1057a39a63" width="210" alt="New entry form with generated password and strength bar"> | <img src="https://github.com/user-attachments/assets/3663d648-d110-440d-8b96-b466c7dc2176" width="210" alt="Card entry detail"> |

<details>
<summary>More screenshots (editing, cards, onboarding, settings)</summary>

### Editing, cards & settings

| Edit entry | Customize generator |
| :--------: | :-----------------: |
| <img src="https://github.com/user-attachments/assets/e6692057-82cf-40ae-8800-8103f8edd5a4" width="300" alt="Edit entry form with regenerated password and pass generate -i"> | <img src="https://github.com/user-attachments/assets/1350ee5f-831c-4a34-a3f7-096ea0190bf2" width="300" alt="Password generator customize panel"> |

| New card form | Session start |
| :-----------: | :-----------: |
| <img src="https://github.com/user-attachments/assets/e6bebf6b-7dc8-4357-baad-1cda728c48cc" width="300" alt="New card entry form"> | <img src="docs/screenshots/09-session-start.png" width="300" alt="Biometric session start"> |

| Entry detail (masked) | Password revealed |
| :-------------------: | :---------------: |
| <img src="docs/screenshots/10-entry-detail.png" width="300" alt="Entry detail, secret masked"> | <img src="docs/screenshots/10-entry-detail-revealed.png" width="300" alt="Entry detail, password revealed behind biometric"> |

| Settings |
| :------: |
| <img src="docs/screenshots/08-settings.png" width="300" alt="Settings"> |

### Onboarding

| Welcome | Import GPG key |
| :-----: | :------------: |
| <img src="docs/screenshots/01-welcome.png" width="300" alt="Welcome screen"> | <img src="docs/screenshots/02-gpg-import.png" width="300" alt="GPG key import"> |

| Key loaded | Key imported |
| :--------: | :----------: |
| <img src="docs/screenshots/03-gpg-key-loaded.png" width="300" alt="GPG key loaded"> | <img src="docs/screenshots/04-key-imported.png" width="300" alt="GPG key imported"> |

| Clone repo | Clone progress |
| :--------: | :------------: |
| <img src="docs/screenshots/05-git-clone.png" width="300" alt="Clone git repo over SSH"> | <img src="docs/screenshots/06-clone-progress.png" width="300" alt="Clone progress"> |

</details>

## Goals

Design principles the app is judged against:

- **Security-first:** biometric required per fill, keys wrapped by a hardware-backed Keystore key, decrypted secrets never written to disk, clipboard auto-cleared, timed session lock.
- **Offline-first:** fully functional after the first sync; local git clone, decrypt on demand, commit changes locally when offline and push later.
- **Modern-Android-native:** built on Jetpack Compose, Credential Manager, and hardware-backed `BIOMETRIC_STRONG` auth, not a legacy-API port.
- **`pass`-compatible:** standard store layout, GPG, and git remote; no proprietary format, your existing store works as-is.
- **Terminal-themed:** monospace, terminal-inspired UI that mirrors the `pass` CLI aesthetic.

## Running locally

### Prerequisites

- JDK 17+ (CI uses 21)
- [Android CLI](https://developer.android.com/tools/agents/android-cli/download) (`android`)
- A device: a USB-debugging phone, or an emulator (x86_64 emulators need [hardware acceleration](https://developer.android.com/studio/run/emulator-acceleration))

```bash
android sdk install platforms/android-37.0 platform-tools
echo "sdk.dir=$(android info sdk)" > local.properties   # gitignored; Gradle doesn't find the SDK on its own
android emulator create                 # one-time: downloads the emulator + system image, creates AVD "medium_phone"
android emulator start medium_phone     # returns once booted; skip if you're using a phone
android run :app                        # build, install and launch the debug build
```

On Windows, write `sdk.dir` with forward slashes (`C:/Users/...`). Backslashes are escape characters in `.properties` files.

<details>
<summary>Without the Android CLI</summary>

Install `platforms;android-37.0`, `platform-tools`, `emulator` and a system image (e.g. `system-images;android-36;google_apis;x86_64`) with `sdkmanager` or Android Studio, then:

```bash
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
emulator -avd <your-avd> &      # or plug in a phone
./gradlew installDebug          # build + install on the connected device
```

</details>

### Debug builds use a fixed SSH key

In debug builds, "generate on device" always produces the **same** ed25519 key, derived from a hard-coded seed (`SshKeyStoreImpl.generateTestSshKey`), so e2e runs are deterministic. Consequences:

- The key is public: anyone reading this source can derive its private half. **Never register it on a repo or account you care about.**
- GitHub allows each SSH key to be registered only once, and this one is already the deploy key of [`Zangetsu101/pass-test-store`](https://github.com/Zangetsu101/pass-test-store). Adding it elsewhere fails with _"Key is already in use"_, so **a debug build can only clone `Zangetsu101/pass-test-store.git`**.
- That store is encrypted to the test GPG keys in the same repo (`test-key.asc`, passphrase `testpass`). `./gradlew e2eInstall` pushes them to the device's `Download/` folder for import. See [`e2e/README.md`](e2e/README.md).

To use your own store, install a release build, which generates a random key:

```bash
./gradlew installRelease   # falls back to debug signing when keystore.properties is absent
```

## Limitations & future work

- **OTP:** `pass-otp` TOTP codes are available in entry details. OTP in autofill and Credential Manager, HOTP, and OTP secret creation remain deferred.
- **Git remotes:** GitHub SSH remotes only (pinned host keys); HTTPS git authentication and self-hosted/GitLab/Gitea remotes are not supported.
- **GPG & keys:** writes require a single-recipient `.gpg-id` matching the imported key; multiple GPG keys/recipients and hardware security keys (YubiKey / OpenPGP card) are out of scope.
- **Autofill:** post-submit save/update prompts (`onSaveRequest`), passkeys/FIDO2, and Credential Manager `BiometricPromptData` inline biometric are out of scope.

## Documentation

- [`architecture/architecture.md`](architecture/architecture.md): high-level architecture diagram
- [`CONTEXT.md`](CONTEXT.md): domain vocabulary and store conventions
- [`docs/adr/`](docs/adr/): architecture decision records
- [`docs/releasing.md`](docs/releasing.md): stable releases, nightly/branch builds, and signing secrets
