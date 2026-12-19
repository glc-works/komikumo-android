# Portable Non-APK Plugin Sandbox Architecture

Mihon Sync supports non-APK BYOR source repositories in two formats:

1. **Portable JSON / WASM (`.msync-src.json`)** — signed Ed25519 repositories built with `glc-works/msync-plugin-repo-template`:
   - **Tier 1 (`declarative_json`)**: JSON API templates including native `responseFormat: "heancms"` (HeanCMS/Iken).
   - **Tier 2 (`declarative_html`)**: CSS selector templates including MangaThemesia (`ts_reader.run`), Madara (`POST /ajax/chapters/`), and MangaBox (`Referer`).
   - **Tier 3 (`wasm_sandbox`)**: Zero-import WebAssembly executed inside `msync-core` (`wasmi`) with bounded fuel & memory pages.
2. **Sandboxed WASM (`.aix`)** — community WASM ABI v0.7+ sources executed via `AidokuHttpSource` + `RustCoreBridge`.

## Mandatory Security & Parity Rules

- **SSRF & HTTPS Enforcement**: Every request URL, resolved thumbnail/page URL, and user mirror URL must pass `PortablePluginSecurity.validateSandboxedUrl` / `extractHttpsHost`.
- **Mirror URL Rewriting**: `PortablePluginParser.applyMirrorBaseUrl` matches full origin + path boundary and rewrites saved absolute manga/chapter URLs at request time without mutating stored DB IDs.
- **Image Tile Descrambling (`PortableTileDescrambler`)**:
  - Triggered only by `#msync-tile=grid:...` or `#msync-tile=vstrips:...` fragments.
  - Strips `Range` headers on tile fetches (never decodes HTTP 206 partial slices).
  - Caps encoded payload bytes (`25 MiB`), validates `inJustDecodeBounds` (`<= 16384px`, `<= 40M` pixels) before allocating bitmaps, preserves edge remainders without scaling, and checks `Bitmap.compress` success before rewriting response headers.
- **No Hardcoded Pirate Sources**: Keep all sample fixtures strictly on `.example` / `.example.org` domains.
