# Release review

Manual review an agent runs on a real build before a nightly is promoted to stable. It replaces end-to-end tests in
CI: CI only checks format, unit tests, migrations and that the app builds.

Run it on every promotion, and on a dev build when a change touches sign-in, sync, backups or the reader.

## Build under test

- **Nightly**: the APK from the GitHub release `r<N>` that is about to be promoted
  (`mihon-sync-r<N>-arm64-v8a.apk` on Apple Silicon emulators, `-universal.apk` on x86_64). Package
  `id.glcode.mihonsync.debug`.
- **Dev**: `./gradlew :app:assembleDebug`, APK in `app/build/outputs/apk/debug/`. Package `id.glcode.mihonsync.dev`.

Write down the tag or commit and the package before starting.

## Device

- An Android emulator opened in the T3 Device panel; drive it with the `agent-device` command `device_open` returns.
- Uninstall any earlier build of the same package first, so onboarding and sign-in start clean.
- Capture logs for the whole run: `adb logcat -c`, then `adb logcat -v time > review-logcat.txt` in the background.

## Accounts

- A GL account **with an active Drive mailbox**. Free GL IDs have none and stop at "This GL account does not have
  an active Drive mailbox".
- Read the credentials from the team's secret store. Never write them into the report, a commit or an issue.

## Scenarios

Each scenario passes only if its check holds and the log shows no `FATAL EXCEPTION` or `ANR` for the package.

1. **Install and onboarding**: finish onboarding (theme, storage folder, permissions). On nightly builds the
   crash-report and analytics toggles are shown (dev builds have no telemetry). The library opens.
2. **GL ID sign-in**: Settings → Cloud Sync → Sign in with GL Account → allow. The browser returns to the app and
   the status shows the account as connected. The log has no `did not call finish() prior to onResume()` and no
   `Duplicate finish request` for `SyncOAuthCallbackActivity`.
3. **Sync push**: add a manga to the library, read one chapter, then Sync now. The last-sync time updates and no
   error is shown.
4. **Sync pull**: clear the app's data (or use a second emulator), sign in with the same account and sync. The manga,
   its category and the read chapter come back.
5. **Migrate from Mihon**: import a `.tachibk` backup from upstream Mihon. Library, history and categories appear and
   the import triggers a sync.
6. **Reader**: open a chapter, page through it, leave. History and the last-read chapter are updated.
7. **Lifecycle**: background the app for a minute, return; rotate during reading and on the Cloud Sync screen. State
   is kept and nothing crashes.
8. **Updates** (nightly only): More → About → Check for updates finds the newest `r*` release, or reports none if
   this is it.
9. **Move between channels** (stable `id.glcode.mihonsync` and nightly installed side by side, both signed with the
   release key): on stable, add two manga in a category, read a chapter, log in to a tracker and sign in to Cloud
   Sync. Settings → Data and storage → Move data to Komikumo Nightly with the defaults. Nightly asks Merge or Clean:
   - **Merge** on a nightly that already has another manga: both libraries are there, with the category, the read
     chapter in history and the tracker logged in. A toast says to sign in to Cloud Sync. Nightly keeps its own Cloud
     Sync state from before the import, signed in or not.
   - **Clean** on the same nightly: a warning comes first; afterwards only the stable library is there, and chapters
     downloaded on nightly are still in the storage folder.
   - **Clean** on a nightly that has a second profile: that profile still opens with its own titles afterwards. On
     stable, the entry is missing while a profile other than the main one is open.
   - On a nightly that hasn't finished onboarding, the import works and onboarding still runs afterwards.
   - `adb shell am start -n id.glcode.mihonsync.debug/mihon.feature.transfer.ChannelImportActivity` fails with a
     permission denial, and the entry is missing on stable when nightly isn't installed.
10. **Crash reporting** (builds signed with the release key only): with the crash-report toggle on, the app starts
    without Firebase errors in the log. Optionally force a test crash and confirm it reaches Crashlytics for the
    package.

## Report

Post the report where the promotion is decided (the release issue, PR or thread):

- Build: tag or commit, package, APK file name.
- Device: emulator image and API level.
- One line per scenario: pass or fail, with a screenshot path or log excerpt for every failure.
- Log findings: every `FATAL EXCEPTION`, `ANR` and repeated warning for the package, even in passing scenarios.
- Verdict: **promote** or **block**, with the blocking scenarios named.

## Promote

Only after a **promote** verdict:

1. Check `versionName` in `app/build.gradle.kts` (e.g. `0.21.3-sync.3`).
2. Tag the reviewed commit `v<versionName>` and push the tag; `sync-release.yml` refuses a tag that doesn't match.
3. After the release is published, install it over the previous stable on a real device to confirm the update
   installs and keeps its data.
4. Bump the `-sync.N` revision in `versionName` for the next release.
