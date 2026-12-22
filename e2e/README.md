# Maestro UI Tests

End-to-end flows for android-pass-store using [Maestro](https://maestro.mobile.dev).

## Install Maestro

```bash
curl -Ls "https://get.maestro.mobile.dev" | bash
```

## Prerequisites

- ADB connected to a running emulator (`adb devices` should show a device)

### Test store

Repo: `Zangetsu101/pass-test-store` — keys are fetched automatically by `e2eInstall`.

GPG passphrase: `testpass`

| File                | Key type                                   | Auth subkey |
| ------------------- | ------------------------------------------ | ----------- |
| `test-key.asc`      | ed25519 master + cv25519 [E]               | No          |
| `test-key-auth.asc` | ed25519 master + cv25519 [E] + ed25519 [A] | Yes         |

### Entries

| Entry          | Path                              |
| -------------- | --------------------------------- |
| `alex.dev`     | `dev/github.com/alex.dev`         |
| `alex`         | `dev/gitlab.com/alex`             |
| `alexm`        | `dev/npmjs.com/alexm`             |
| `alex.morgan`  | `work/slack.com/alex.morgan`      |
| `alex`         | `work/notion.so/alex`             |
| `alex`         | `work/linear.app/alex`            |
| `alex`         | `finance/chase.com/alex`          |
| `alex.morgan`  | `finance/paypal.com/alex.morgan`  |
| `alex`         | `finance/wise.com/alex`           |
| `alex`         | `shopping/amazon.com/alex`        |
| `alexm`        | `shopping/etsy.com/alexm`         |
| `alex`         | `entertainment/netflix.com/alex`  |
| `alex`         | `entertainment/spotify.com/alex`  |
| `alex`         | `travel/airbnb.com/alex`          |
| `alex`         | `travel/uber.com/alex`            |
| `personal`     | `cards/visa/personal`             |
| `travel`       | `cards/mastercard/travel`         |
| `alex.morgan`  | `work/aws.amazon.com/alex.morgan` |
| `alex.morgan`  | `otp/google.com/alex.morgan`      |
| `alex.morgan`  | `work/okta.com/alex.morgan`       |
| `alex.morgan`  | `finance/coinbase.com/alex.morgan`|

Onboarding flow waits until `alex.dev` is visible — that's the readiness signal. Entry tap flow uses `testpass` as the session passphrase.

The last four entries have `otpauth://` lines: password with TOTP, TOTP only, `hotp`,
and a TOTP secret with a typo. The test store README describes them.

## Run locally or in CI

Use a dedicated test emulator. Each scenario clears the Pass Store app data.
The API 36 AOSP (`default`) image with the Pixel 6 profile is the CI baseline.
Install Maestro 2.12.1 and have `adb`, `curl`, and `jq` on PATH.
Maestro is found on PATH, then at `~/.maestro/bin/maestro`; `MAESTRO_BIN`
can override its location. Set `ANDROID_SERIAL` when several devices are connected.

```bash
# Build, install, prepare device, and run every scenario
./gradlew e2e

# Run a scenario independently, including its onboarding prerequisite
./gradlew e2e -Pflow=onboarding
./gradlew e2e -Pflow=onboarding_gpg_auth
./gradlew e2e -Pflow=entry_tap
./gradlew e2e -Pflow=otp
./gradlew e2e -Pflow=edit_login
./gradlew e2e -Pflow=new_login
./gradlew e2e -Pflow=new_login_path
./gradlew e2e -Pflow=generate_login
./gradlew e2e -Pflow=note_fields
./gradlew e2e -Pflow=new_card
./gradlew e2e -Pflow=delete_entry
./gradlew e2e -Pflow=session_force_stop

# Build, install, and push fixture keys only
./gradlew e2eInstall
```

## Structure

- `scripts/install.sh` installs the debug APK and downloads pinned public fixture keys.
  It tries each key push again for up to 60 seconds while the shared storage on the device refuses writes.
- `scripts/prepare-device.sh` checks enrollment for the current Android user. If a
  fingerprint exists, it preserves the device credentials and skips enrollment.
  Otherwise it enrolls a fingerprint on an emulator using test PIN `1234` and
  `shared/` Settings flows. When Settings stays blank before sensor discovery, the script
  restarts Settings and tries again, up to three times. Sensor discovery receives one touch; further input waits
  until the enrollment screen is ready. An existing different credential is preserved:
  enroll manually or use a fresh test emulator. Unrecognized fingerprint diagnostics
  fail explicitly rather than being treated as an empty enrollment.
- `scripts/run.sh` prepares the device and runs the selected scenarios (or a balanced
  `--shard <index>/<total>` slice of `scenarios/*.yaml`) with the same reports and
  diagnostics locally and in CI. Analytics are disabled.
- `scripts/accept-biometric-prompts.sh` runs during the scenarios, because Maestro cannot
  touch the fingerprint sensor. When the app's biometric prompt stays open for 5 seconds,
  it touches the emulator sensor. The delay lets `entry_tap` assert the prompt first.
  Its log is `build/e2e/biometric-helper.log`.
- `scripts/wait-for-apk.sh` polls the current GitHub Actions run for the debug APK
  artifact uploaded by the parallel `build` job, fails fast if `build` fails, and
  extracts `app-debug.apk`.
- `shared/setup_store.yaml` resets the app, imports the chosen GPG key, clones the
  test store, and waits for `alex.dev` through the onboarding UI.
- `shared/seed_store.yaml` resets the app, auto-grants runtime permissions, and launches
  the debug-only `E2eSeedActivity` (`pass-e2e://seed`) to import the fixture key,
  configure SSH, and clone the test store in-process. Non-onboarding scenarios use it
  so only `onboarding`, `onboarding_gpg_auth`, and `entry_tap` drive the onboarding UI.
- `scenarios/` contains only independently runnable tests. Helpers are outside this
  directory so Maestro cannot accidentally discover and run them as scenarios.

| Scenario | Coverage |
| --- | --- |
| `onboarding` | GPG import without auth subkey, device SSH key, clone |
| `onboarding_gpg_auth` | GPG import with auth subkey, extraction with passphrase, clone |
| `entry_tap` | Fresh GPG-auth onboarding, entry tap, session passphrase, biometric prompt |
| `otp` | OTP card for the four OTP entries: code, copy, caption, no password card, errors |
| `edit_login` | Edit a decrypted login, verify the saved value, sync with no change, then check the rejected push and try it again |
| `new_login` | Add a login in a new folder and verify that Home selects it |
| `new_login_path` | Check folder suggestions, existing-entry suggestions, and empty-segment path validation on the new-entry form |
| `generate_login` | Open the form with a generated password, choose length 32, check the state of the chips, save, and verify that Home selects the entry |
| `note_fields` | Add `username:` and `pin:` lines with the chips, check the state of the `copy after saving` toggle, then open the entry, check its `details` rows and the blurred `pin`, and copy the username |
| `new_card` | Add a card outside `cards/`, fix the path with `add cards/`, add `cvv:` and `expiry:` lines, then open the entry and check the card view |
| `delete_entry` | Cancel a delete, then confirm it. Check that Home removes the entry and shows the rejected push. |
| `add_otp` | Open an `hotp` link and check its error. Open a second link that matches `alex.dev`, rotate the device, and check that the form keeps that link. Add its otp after the passphrase and a decrypt. Then save a third link as a new OTP-only Entry. Replace the OTP Line of `alex.dev` through the confirmation dialog, after one cancel. Check entry detail after each save |
| `session_force_stop` | Start a session and decrypt `alex.dev`. Force-stop the app, open it again, and check that the entry decrypts with no new session |

Every scenario starts with a freshly reset store; suite order does not matter. Add future
scenarios to `scenarios/` and call `shared/seed_store.yaml` (or `shared/setup_store.yaml`
with `KEY_FILE` and `USE_GPG_AUTH` for onboarding coverage). Tests must not rely on another
scenario's session or navigation state.

Both SSH paths work in debug builds: the device SSH key uses a fixed seed, and the
GPG auth key comes from the public fixture. The `edit_login`, `new_login`,
`generate_login`, `note_fields`, `new_card`, `delete_entry` and `add_otp` scenarios must use
`test-key-auth.asc` with `USE_GPG_AUTH` enabled. Its SSH auth subkey is a
read-only deploy key for the test store, so
the push fails and the commit stays local. Using `test-key.asc` selects
`pass-android-e2e-ed25519`, which has write access and would change the shared
fixture for later runs. Release device keys are random.
These are public test keys: never grant them access to private stores.

## GitHub Actions

`.github/workflows/e2e.yml` runs on pull requests, on pushes to `main` (including merges), and on manual dispatch.
Three job groups run in parallel from the start: `safeguards` (Python script checks),
`build` (builds and uploads the debug APK once with incremental Gradle caching), and
`avd-cache` (discovers `e2e/scenarios/*.yaml` for the matrix and verifies the cached
API 36 AVD snapshot via `lookup-only`, warming and saving it only on a cold cache)
followed by one parallel `maestro` job per scenario. Each job restores the cached AVD
snapshot with fingerprint already enrolled, boots it directly with KVM, downloads the
APK via `e2e/scripts/wait-for-apk.sh`, installs it via `e2e/scripts/install.sh`, and runs
`e2e/scripts/run.sh <scenario>` with cached Maestro 2.12.1 and no release signing secrets.

Local output is in `build/e2e/`. CI uploads each scenario's directory as
`maestro-results-<SHA>-<scenario>` for seven days, including the JUnit report and Maestro
failure screenshots, hierarchy, and logs. Test assertions are not retried.

```bash
gh workflow run e2e.yml --ref <branch>
```

Runner checks for credential preservation, fixture pushes, and scenario sharding (no device required):

```bash
python3 e2e/scripts/test_prepare_device.py
python3 e2e/scripts/test_install.py
python3 e2e/scripts/test_run.py
python3 e2e/scripts/test_wait_for_apk.py
```
