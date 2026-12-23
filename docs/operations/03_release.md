# Release Operations Runbook — MSync

## Versioning & Tagging

- `app/build.gradle.kts` defines `versionCode` (strictly monotonic integer) and `versionName` (`0.21.3-sync.<N>`).
- Stable release tags must equal `v<versionName>` (for example, `v0.21.3-sync.29`).
- Always create **multi-line annotated tags** (`git tag -a v<versionName> -m "..."`) containing concise **What's New** bullet points; `.github/workflows/sync-release.yml` publishes those notes directly to GitHub Releases and the in-app updater dialog (falling back to `--generate-notes` for single-line tags).

## Parallel Release Pipeline (`.github/workflows/sync-release.yml`)

1. **`validate`**: Verifies tag equals `v<versionName>` before spinning up build runners.
2. **`build` (3-way parallel matrix on `ubuntu-26.04`)**:
   - `standard`: GMS + Firebase (`arm64-v8a`, `armeabi-v7a`, `universal`) + Crashlytics R8 mapping upload.
   - `nogms`: Zero GMS/Firebase (`nogms_arm64-v8a`, `nogms_universal`) for Huawei / HarmonyOS 2–4.
   - `clean`: Zero APK-installer permissions (`clean_arm64-v8a`, `clean_universal`) for Huawei AppGallery / EMUI.
3. **`publish`**:
   - Downloads all 7 signed APKs, creates/updates the GitHub Release, and updates the static `stable.json` asset on the `update-feed` release (bypassing GitHub API rate limits for clients and landing pages).

Set the repository variables `UMAMI_ENDPOINT` and `UMAMI_WEBSITE_ID` to turn on the anonymous app-open count in the `standard` and nightly APKs. Without them no Umami request is sent; `nogms` and `clean` never receive them.

## Nightly Pipeline (`.github/workflows/sync-nightly.yml`)

- Runs on non-meta pushes to `main` and off-minute daily cron (`23 2 * * *`), unless repository variable `PAUSE_NIGHTLY=true` is set.
- Fetches pinned Rust `msync-core` JNI libraries (`scripts/fetch-rust-core.sh`), builds signed `id.glcode.mihonsync.debug` APKs, publishes `r<commit-count>` pre-release, and refreshes `nightly.json` on `update-feed`.

## Rollback & Landing Page Sync

- **Pulling a bad stable/nightly release**: delete the broken GitHub Release/tag and re-upload the last known good `stable.json` or `nightly.json` to the `update-feed` release (`gh release upload update-feed ... --clobber`).
- **Landing page fallback**: update `FALLBACK_TAG` in `gh-pages` (`app.js` / `index.html`) and mirror to `glc-works/komikumo-cloud/apps/web/`.
