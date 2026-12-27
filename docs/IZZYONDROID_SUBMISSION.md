# IzzyOnDroid Submission Checklist (`nogms` Variant)

MSync publishes a dedicated **`nogms`** build (`mihon-sync-v*-nogms_arm64-v8a.apk` & `nogms_universal.apk`) with **zero Google Play Services and zero Firebase SDKs**, making it clean for IzzyOnDroid inclusion without proprietary tracking blobs.

## Pre-Submission Checklist
- [x] License: Apache-2.0 (`LICENSE`)
- [x] Fastlane metadata (`en-US` & `id`): `fastlane/metadata/android/{en-US,id}/{title,short_description,full_description}.txt` and `changelogs/88.txt`
- [x] Zero GMS / Firebase in `nogms` & `clean` flavors (`Config.includeTelemetry = false`)
- [x] Separate package ID (`id.glcode.mihonsync`) — installs side-by-side with official Mihon
- [x] Obtainium 1-click preset (`obtainium-preset.json`)
- [ ] Optional: Add 2–4 PNG phone screenshots under `fastlane/metadata/android/en-US/images/phoneScreenshots/` captured on a real device before submitting to IzzyOnDroid
- [ ] Verify release `v0.21.3-sync.52` end-to-end on a physical Android device + live `account.glcode.id` & `msync-api.glcode.id`

## IzzyOnDroid Issue Template (Copy-Paste to `IzzyOnDroid/repo`)
- **App Name**: MSync
- **Package ID**: `id.glcode.mihonsync`
- **Repository**: `https://github.com/glc-works/komikumo-android`
- **License**: Apache-2.0
- **Recommended APK Asset Filter**: `nogms_universal\.apk$` (or split `nogms_arm64-v8a\.apk$`)
- **Summary**: Isolated fork of Mihon with zero-server multi-device cloud sync (GLC Drive, WebDAV, S3), encrypted Private Vaults, batch source migration, and opt-in spoiler-safe chapter comments.
- **Anti-Feature Notes**:
  - `nogms` builds strip Google Play Services and Firebase completely.
  - Community catalog and comments (`msync-cloud`) ask on first run and stay off until the user says yes. Vault, hidden and locked profiles never send titles.
  - Anonymous usage statistics (Umami) can be turned off in Settings → Security and privacy.
  - No bundled manga sources (BYOR — Bring Your Own Repository).
