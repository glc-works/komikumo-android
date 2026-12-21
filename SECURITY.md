# Security Policy — MSync

## Trust Model & Security Invariants

1. **Zero-Server User-Owned Cloud Sync**:
   - Reading history, library entries, categories, profiles, and Private Vault snapshots are stored directly in the user's configured storage (GLC Drive via OIDC PKCE, WebDAV, or S3-compatible bucket).
   - Device credentials and tokens are stored encrypted via Android Keystore (AES-256-GCM) and must never appear in logs, crash reports, or UI diagnostics.
   - Private Vault profiles support client-side E2EE (passphrase-derived AES-GCM) and isolate NSFW entries from SFW profiles.

2. **BYOR Non-APK Plugin Sandbox (`.msync-src.json` & Aidoku `.aix`)**:
   - **No bundled copyrighted sources**: MSync never bundles or hardcodes third-party manga site URLs.
   - **Signature & Pinning**: Portable `.msync-src.json` repositories require verified Ed25519 signatures and pinned public keys (`PortablePluginSecurity`).
   - **Network & SSRF Isolation**: Every outbound URL from Tier 1–3 plugins and user-configured mirror overrides must pass `PortablePluginSecurity.validateSandboxedUrl` (HTTPS-only, public routable host, blocking `localhost`, RFC 1918, link-local, loopback, IPv4-mapped IPv6, and unallowed hosts).
   - **Bounded Execution & Memory**: Tier-3 WASM plugins run inside `wasmi` with fuel and memory limits (`msync-core`); image tile descrambling (`PortableTileDescrambler`) caps encoded bytes, decoded dimensions, and pixel counts before allocating bitmaps.
   - **NSFW Isolation**: Plugins marked NSFW are restricted to Private Vault profiles.

3. **Upstream Compatibility Boundary**:
   - Fork changes stay isolated from `:source-api`, `:data` core schemas/migrations, `NetworkHelper`, `MetroInjektRegistrar`, `ExtensionLoader`, `.tachibk`, and `gradle/`.

## Reporting a Vulnerability

Please report vulnerabilities privately via GitHub Security Advisories on `glc-works/komikumo-android`. Do not open public issues for active security bugs.
