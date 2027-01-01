# Delta Base Alerts

Android app for Delta Exchange India market charts, Base Strategy alerts and opt-in Demo/Live trading.

## Stable Android app identity

- Package: `com.deltabasealerts.app.v2`
- Baseline version: `1.0.5` (versionCode `6`)
- Stable update branch: `stable-signing-baseline`
- Permanent signing certificate SHA-256: `DA:F8:FB:AE:79:BD:09:FF:A0:1C:15:44:0D:8E:D8:69:85:91:2E:D3:94:B2:AB:B8:BC:26:66:0E:6A:F5:43:4A`

**Signing safety:** The private keystore and passwords are not stored in this repository. They must be preserved in the owner's secure backup and GitHub Actions repository secrets. Never generate a replacement keystore for an update release. Future release APKs must use the same keystore, alias and passwords, retain the same applicationId, and increment versionCode.

## Build the stable signed APK

Configure these GitHub Actions repository secrets from the owner's private signing backup:

- `DELTA_KEYSTORE_BASE64`
- `DELTA_KEYSTORE_PASSWORD`
- `DELTA_KEY_ALIAS`
- `DELTA_KEY_PASSWORD`

Then run **Actions → Stable signed Delta Base Alerts APK → Run workflow** on `stable-signing-baseline`. The workflow runs the JavaScript strategy/contract tests, Android unit tests and lint, builds the release APK, verifies its signature and package identity, and uploads the installable APK artifact.

Do not commit the keystore, base64 keystore, or passwords. Do not publish the signing backup.
