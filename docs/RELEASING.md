# Releasing Offline Search

Releases are built and published manually from a maintainer machine. There is no CI workflow.

## Public vs private

**Public, safe to publish**

- Signed release APK (arm64)
- `SHA256SUMS`
- Release notes, changelog, screenshots
- Signing certificate SHA-256 fingerprint:
  `50:98:BC:61:04:15:04:D2:27:61:8E:A5:53:2B:5E:2B:BB:8B:75:2C:03:29:4C:0A:C0:E3:0F:0B:86:D2:13:EC`
- Package name and requested Android permissions

**Private, never publish or commit**

- `keystore/offlinesearch.jks` (private signing key)
- `keystore.properties` (store/key passwords)
- `local.properties` and local SDK paths
- Any file containing `storePassword`, `keyPassword`, or the key itself

The local signing key and properties file are git-ignored. Keep them out of issues, PRs, release
assets, chat, screenshots, and logs. Back up both offline in encrypted storage: losing the key means
existing installs cannot be updated in place. The public certificate fingerprint is safe to share;
it is an identifier, not a secret.

## Manual release checklist

1. Confirm `versionName` and `versionCode` in `app/build.gradle.kts`, the top `docs/CHANGELOG.md`
   entry, and `docs/FEATURES.md` agree.
2. Run `tools/check.sh` and make sure it passes.
3. Build the signed release APK with `./gradlew :app:assembleRelease` using the local
   Android/Java environment (`tools/check.sh` also builds it; do not use `tools/install.sh`,
   which additionally installs to a connected phone).
4. Verify the artifact before upload:
   - `apksigner verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk`
     shows the expected certificate fingerprint above.
   - `tools/verify-offline.sh app/build/outputs/apk/release/app-release.apk` passes (no
     `INTERNET` / `ACCESS_NETWORK_STATE`).
5. Copy the APK to a temporary folder as `offline-search-vX.Y.Z-arm64.apk` and generate
   `SHA256SUMS` for that filename.
6. Publish a GitHub Release for tag `vX.Y.Z` with the APK, `SHA256SUMS`, changelog summary,
   requirements, install steps, and the certificate fingerprint.
7. Check the published release page: exactly the APK and `SHA256SUMS` are attached; no keystore,
   properties file, build log, or local path is present.
