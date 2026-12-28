<div align="center">

<a href="https://msync.glcode.id/">
    <img src="./.github/assets/logo.png" alt="Komikumo logo" title="Komikumo (コミクモ)" width="80"/>
</a>

# Komikumo (コミクモ)

### Seamless multi-device sync & smooth source migration — an independent fork of [Mihon](https://github.com/mihonapp/mihon) (formerly MSync)

Read manga, manhwa, manhua, webtoons, and comics across your Android phone, tablet, desktop, and web with zero-server delta sync and full Mihon extension compatibility.

[![Download](https://img.shields.io/badge/Download-msync.glcode.id-FFC83D?style=for-the-badge&logoColor=202124&labelColor=202124)](https://msync.glcode.id/)
[![Releases](https://img.shields.io/github/v/release/glc-works/komikumo-android?include_prereleases&label=Release&style=for-the-badge&color=24283C)](https://github.com/glc-works/komikumo-android/releases)

[![Build & Test](https://img.shields.io/github/actions/workflow/status/glc-works/komikumo-android/build.yml?branch=main&labelColor=202124)](https://github.com/glc-works/komikumo-android/actions/workflows/build.yml)
[![License: Apache-2.0](https://img.shields.io/github/license/glc-works/komikumo-android?labelColor=202124&color=8A5200)](/LICENSE)

</div>

> **Why Komikumo & fork notice:** **Komikumo (コミクモ)** — formerly **MSync** — is an independent public fork of [mihonapp/mihon](https://github.com/mihonapp/mihon) built around multi-device **Sync** as its signature feature for reading **Manga, Manhwa, Manhua**, and comics. Maintained by [GLC Works](https://github.com/glc-works) — please report bugs or sync-related issues in [this repository's issue tracker](https://github.com/glc-works/komikumo-android/issues) rather than upstream Mihon. Existing MSync users keep full backwards compatibility (`id.glcode.mihonsync`, `msync://` & `komikumo://` deep links, and Sync v1 storage).

## Download

- **Public Hub & Landing page (easiest on Android):** <https://msync.glcode.id/>
- **Web App & Catalog:** <https://msync.glcode.id/app/>
- **GitHub Releases:** <https://github.com/glc-works/komikumo-android/releases>
- **Obtainium 1-click preset:** import [`obtainium.json`](https://msync.glcode.id/obtainium.json) directly into Obtainium for automatic signed updates
- **Package ID:** `id.glcode.mihonsync` (installs cleanly side-by-side with official Mihon `app.mihon` and upgrades existing MSync installs seamlessly)
- **Requires:** Android 8.0 (API 26) or higher

### APK Variants & Privacy Transparency

| Variant | Google / Firebase | Best for |
| :--- | :--- | :--- |
| **`standard`** (`arm64-v8a`, `armeabi-v7a`, `universal`) | Optional Crashlytics, Analytics & an anonymous Umami app-open count (can be turned off in Settings → Security and privacy) | Most Android users who want crash reporting to help improve stability |
| **`clean`** (`clean_arm64-v8a`, `clean_universal`) | **Zero Firebase / zero telemetry** (keeps Android WebView & system APIs) | Privacy-focused FOSS users who want completely telemetry-free builds |
| **`nogms`** (`nogms_arm64-v8a`, `nogms_universal`) | **Zero GMS & zero Firebase** | De-Googled devices (GrapheneOS, LineageOS without GApps, HarmonyOS) |

## What's Added Over Upstream Mihon

### 1. Zero-Server Per-Device Delta Sync (`:sync`)
- **No sync server required:** each device only writes to its own remote folder (`devices/<device_id>/head.json`, `ops/*.jsonl.gz`, and periodic `snapshot-*.jsonl.gz` compaction) — zero cross-device write races and `< 2 KB` gzipped deltas.
- **Storage backends:**
  - **1-tap Free GL ID (`@glmail.id` + 500 MB Drive/Mail)** via OIDC PKCE (`account.glcode.id`, supports Passkey, multi-mailbox selection, and device token revocation on disconnect — sign up with username & password only, no credit card or external email required)
  - **Custom WebDAV** (Basic Auth — Nextcloud, Koofr, Box, rclone)
  - **Custom S3-compatible** (AWS SigV4 — works with Cloudflare R2, MinIO, AWS S3, Backblaze B2, etc.)
- **Encrypted credentials & multi-profile vaults:** tokens, passwords, and secret keys use AndroidKeyStore AES-256-GCM, and optional **MSE2** end-to-end encryption isolates Private Vault profiles completely.
- **Sync Scope:**
  - Reading history (`read_at`, `read_duration`) + delete & clear-all tombstones (anti-zombie)
  - Chapter progress (`read`, debounced mid-chapter `last_page_read`, `bookmark`) + LWW conflict protection + lightweight metadata stubs so history renders immediately on new devices
  - Library favorites (+ un-favorite tombstones), Categories, Extension Stores, Portable WASM repos, and Tracker bindings
  - Which extensions each device has installed, so **Install all missing** (Sources → extension list) can bring them over from the synced repos

### 2. Smooth Source Migration (`MigrateMangaUseCase`)
- Migrates **reading history** and mid-chapter **`last_page_read`** alongside read/bookmark flags and fetch dates.
- Adds **fallback chapter matching** (`ChapterMigrationMatcher`) for unnumbered/special chapters (normalized title matching), single-chapter oneshots, and scanlator tie-breaking.
- Isolates tracker and custom cover failures as non-fatal so chapter/history migration completes reliably.
- Migrates lists of titles **in the background** (`MigrationWorker`): the queue survives closing the app, a title open in the reader waits, and sources that answer 429 or block are given a rest.
- Publishes a single atomic **`MANGA_MIGRATED`** sync event with a `MANGA_MIGRATED_FROM` tombstone so stale deltas from peer devices never resurrect the old source entry as a zombie.

### 3. Low-Conflict Architecture & 100% Extension Compatibility
- **Zero edits** to `:source-api`, `:data` core schemas/migrations, `NetworkHelper`/Cloudflare, `MetroInjektRegistrar` (7 `Injekt` bindings), `ExtensionLoader`, or `.tachibk` backup/restore.
- Isolated into `:sync`, `:i18n-fork`, `gradle/fork.versions.toml`, and a separate local SQLite database (`sync_state.db`) using Metro `@ContributesBinding(replaces = [...])` repository decorators and minimal `// FORK -->` hooks in `:app`.

## Quick Setup

1. Install **Komikumo** from <https://msync.glcode.id/> (or via Obtainium).
2. In Onboarding or **More → GL Account**, tap **Create free GL ID (500 MB)** (or **Sign in** if you already have a GL Account, or choose **WebDAV / S3**).
3. Sign in with the same account on your tablet or second Android device — library, categories, reading history, and exact page progress sync automatically.

## Forking & Self-Building

Want to build your own fork or self-signed APK? Custom WebDAV, S3, and Private Vault work with zero configuration. To enable **Sign in with GL ID** in your own fork, register a free PKCE app at <https://account.glcode.id/developer> (automatically sandboxed to its own Drive folder via `drive.app`) and copy [`local.properties.example`](local.properties.example) to `local.properties`. See [`docs/FORKING.md`](docs/FORKING.md) for the complete guide.

## Upstream & Credits

Komikumo (formerly MSync) builds directly on top of the incredible work of the **[Mihon Open Source Project](https://github.com/mihonapp/mihon)** and its contributors.

<div align="center">

<a href="https://github.com/mihonapp/mihon/graphs/contributors">
    <img src="https://contrib.rocks/image?repo=mihonapp/mihon" alt="Mihon app contributors" title="Mihon app contributors" width="800"/>
</a>

### Disclaimer

The developers of this application have no affiliation with any content providers, and this application hosts zero content.

### License

<pre>
Copyright © 2015 Javier Tomás
Copyright © 2024 Mihon Open Source Project
Copyright © 2026 GLC Works (Komikumo / MSync modifications)

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
</pre>

</div>
