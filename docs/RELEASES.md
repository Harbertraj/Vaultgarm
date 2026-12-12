# TDrive automated releases and delta APK updates

Ported from Beatraxus. Pushing a `v*` tag (or running **Actions → Automated Android Release + Delta Updates** manually) builds signed per-ABI APKs (arm64-v8a, armeabi-v7a, x86_64) plus a universal APK, generates verified BSDIFF delta patches from the previous Release, and publishes everything with `update-manifest.json` and `SHA256SUMS.txt`.

## One-time setup
1. **Settings → Actions → General → Workflow permissions**: Read and write.
2. **Settings → Secrets and variables → Actions**, add:
   - Required: `KEYSTORE_BASE64` (`base64 -w 0 release.jks`), `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`
   - Optional: `TG_API_ID`, `TG_API_HASH`, `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `DROPBOX_APP_KEY`

The job fails if a signing secret is missing; it never publishes debug-signed APKs.

## Publish
Raise `versionCode`/`versionName` in `app/build.gradle.kts` (tag number must match, e.g. `versionName = "4.1"` -> tag `v4.1`), edit `RELEASE_NOTES.md`, then:
```bash
git push origin main
git tag v4.1 && git push origin v4.1
```
Delta patches are only offered to installs with the same signing key and a lower versionCode; the full APK is always published as fallback.
