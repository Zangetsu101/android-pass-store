# Releasing

Release and nightly APKs are built and signed in CI via [`build-apk.yml`](../.github/workflows/build-apk.yml). Both channels share a UTC timestamp `versionCode` (`YYMMDDHH`), so a newer build always upgrades an older one cleanly, and both publish `release-meta.json` for the in-app updater.

## Stable releases

The [`Release`](../.github/workflows/release.yml) workflow builds and signs a stable APK from a version tag:

1. Set `versionName` in `app/build.gradle.kts` (`versionCode` is generated in CI). Merge the change to `main`.
2. Tag the commit and push the tag. The tag must be `v` + `versionName`:

   ```bash
   git tag -a v0.3.0 -m "Release v0.3.0"
   git push origin v0.3.0
   ```

3. The workflow builds `pass-android-<version>.apk`, checks that it is not debug-signed, and creates a draft GitHub release with the APK, its `.sha256` file, and `release-meta.json`.
4. Open the draft release, write the "What's changed" section, and publish it.

## Nightly and branch builds

- **Nightly:** [`Nightly`](../.github/workflows/nightly.yml) runs daily (03:17 UTC) and publishes a signed prerelease (`nightly-YYMMDDHH`) from `main` when there are new commits, keeping the latest 7 nightlies. Trigger one manually with `gh workflow run nightly.yml` (pass `-f force=true` to build without new commits).
- **Branch test APK:** run `gh workflow run build-apk.yml --ref <branch>` to download a release-signed APK artifact from any branch that can upgrade an existing install without clearing app data.

## Signing secrets

The workflow reads the release keystore from these repository secrets. If one is missing, the workflow fails. It does not publish a debug-signed APK.

| Secret | Value |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | The keystore file, base64-encoded |
| `RELEASE_STORE_PASSWORD` | `storePassword` from `keystore.properties` |
| `RELEASE_KEY_ALIAS` | `keyAlias` from `keystore.properties` |
| `RELEASE_KEY_PASSWORD` | `keyPassword` from `keystore.properties` |

Use the same keystore as earlier releases. A different key makes Android reject the upgrade. To set the secrets with the GitHub CLI:

```bash
base64 -w0 release.keystore | gh secret set RELEASE_KEYSTORE_BASE64
gh secret set RELEASE_STORE_PASSWORD
gh secret set RELEASE_KEY_ALIAS
gh secret set RELEASE_KEY_PASSWORD
```
