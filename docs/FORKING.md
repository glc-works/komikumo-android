# Forking & Self-Building Mihon Sync

Mihon Sync is licensed under Apache-2.0 and is designed so you can clone, build, and customize it cleanly without needing any private GLC Works secrets.

This guide explains what works out of the box and what you should configure if you publish your own fork or self-signed APK.

## Feature Matrix: Zero-Config vs. Needs Your Own Config

| Feature | Works out of the box? | What to configure for your own fork |
| :--- | :---: | :--- |
| Reading, library, trackers, extensions, portable WASM sources | Yes | Nothing |
| Cloud Sync via **Custom WebDAV** or **Custom S3** | Yes | Nothing |
| Private Vault (MSE2 end-to-end encryption) | Yes | Nothing |
| **1-tap Sign in with GLC (`account.glcode.id`)** | Official signed builds only | Register your own free Public (PKCE) OIDC app at <https://account.glcode.id/developer> and set `glc.oidc.clientId` in `local.properties` |
| **Verified Android App Links** (`https://msync.glcode.id/oauth/callback`) | Official signed builds only | Host your own `/.well-known/assetlinks.json` matching your release keystore SHA-256 and set `glc.oidc.redirectUri`, or use your reverse-DNS custom scheme (`<your.package>:/oauth/callback`) |
| **Firebase Crashlytics & Analytics** | Official signed builds only | Build with `-PincludeTelemetry=false` (recommended for forks / F-Droid / IzzyOnDroid), or supply your own `app/google-services.json` |
| **Anonymous Umami Telemetry** | Disabled by default | Leave `umami.endpoint` and `umami.website.id` blank (or point to your own Umami instance) |

## Quick Start for Forkers

1. **Copy the local configuration template:**
   ```bash
   cp local.properties.example local.properties
   ```
2. **Choose your package ID & signing keystore:**
   - Update `applicationId` in `app/build.gradle.kts` (e.g. `com.example.myreader`) so your fork installs side-by-side with official Mihon Sync (`id.glcode.mihonsync`).
   - Create `keystore.properties` (git-ignored) if building signed release APKs.
3. **Optional — Enable "Sign in with GLC" + Folder-Scoped GLC Drive (`drive.app`):**
   - Sign in to <https://account.glcode.id/developer> with your free GLC ID.
   - Click **Register a new application** and pick **Public client (PKCE, no secret)**.
   - Add your callback URI:
     - Either reverse-DNS custom scheme: `com.example.myreader:/oauth/callback`
     - Or a verified HTTPS Android App Link you control: `https://yourdomain.example/oauth/callback` (requires serving `/.well-known/assetlinks.json` with your keystore's SHA-256 fingerprint).
   - Copy the generated **Client ID** into `local.properties`:
     ```properties
     glc.oidc.clientId=YOUR_CLIENT_ID
     glc.oidc.redirectUri=com.example.myreader:/oauth/callback
     ```
   - **Automatic Drive folder isolation (`drive.app`):** All third-party developer apps registered on `account.glcode.id/developer` are automatically restricted by the GLC Drive server to their own dedicated app folder (`/apps/<slug>-<id>`). Users see the exact folder path on the consent screen, and Mihon Sync automatically adopts the `scoped_path` returned by the server as its WebDAV sync prefix.
4. **Build without Firebase/GMS telemetry (recommended for FOSS forks):**
   ```bash
   ./gradlew :app:assembleStandardRelease -PincludeTelemetry=false
   ```

## Why You May See a Notice in Cloud Sync Settings

When an APK is **not** signed with the official GLC Works release key and still uses the default `glc.oidc.clientId`, Mihon Sync shows a build-time Gradle notice and a non-blocking banner in **Settings → Cloud Sync** reminding you to register your own OIDC client at `https://account.glcode.id/developer` (or use Custom WebDAV / S3). Once you set your own `glc.oidc.clientId`, the notice disappears automatically.
