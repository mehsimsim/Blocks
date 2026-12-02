# Authoring Blocks add-ons

Blocks opens local music and downloads with the bundled **Blocks Studio** look. In **Home → Add-ons**, use **Install file** with a local `.block` or **Install from link** with a direct HTTPS download. Select any installed contribution in **Settings → Appearance**. Each surface has its own choice. **Restore bundled look** reselects Blocks Studio for every surface and keeps installed packages.

| Part | Android source support | Authoring contract |
| --- | --- | --- |
| Look | Home and Now Playing recipes, a mini-player row, Library, Queue and Downloads styles, and navigation order and labels. | Native pieces, typed bindings, adaptive layout, explicit actions. |
| Theme | Installs and applies the initial color roles. | Typography, shapes, fonts, cover-derived color and motion are planned. |
| Sources and metadata | Runs opt-in offline lyrics endpoints on 64-bit Android. Lists other declared endpoints. | Networked lyrics, catalog, sound, metadata, accounts, library, tracker, sync, and UI extras require additional host capabilities. |
| Downloads | Reads and displays a separate download-only endpoint declaration. | The download endpoint resolves a file. The core owns transfer, persistence, progress, and storage. |
| Audio | Contract draft. | Declarative EQ and calibration data. The core controls processing and output. |

The [contract draft](block-contract-draft.md) describes the target system and the signing protocol. The [WIT file](../sdk/blocks.wit) defines the component API. The Android host checks signatures through the Rust kernel. Android’s platform Ed25519 provider is a fallback if the native library cannot load.

## Make a theme add-on

Put `manifest.json` and `theme.json` inside a source directory. Use a stable reverse-DNS-style ID you control. The current installer accepts a three-part numerical version such as `1.0.0`.

```json
{
  "format": 1,
  "contract": "0.1.0",
  "id": "example.night",
  "name": "Night",
  "author": "Example",
  "version": "1.0.0",
  "parts": {"theme": {"entry": "theme.json"}}
}
```

```json
{
  "schema": 1,
  "colors": {
    "background": "#101216",
    "surface": "#1B1D25",
    "accent": "#FFBB9E",
    "onAccent": "#281714",
    "text": "#F5EFF3",
    "muted": "#CBC2CC"
  }
}
```

Additional supported roles are `raised` and `accentSurface`. Omitted roles use the built-in palette. Use opaque six-digit RGB values. The installer enforces a 4.5:1 minimum contrast ratio for core text and primary control labels.

Run the SDK packer with Python 3.9+ and OpenSSL 3. Keep the private key and output file outside the package source directory. The packer inserts the public key into the packaged manifest and writes the signature.

```sh
openssl genpkey -algorithm Ed25519 -out night-key.pem
python3 sdk/pack.py ./night --key ./night-key.pem --output ./night.block
```

Open the file in the manager and compare its publisher fingerprint before trusting it. Activate Theme separately. For an update, keep the same signing key and increase the version. An update with a changed key or older version is rejected. Any new code permissions shown by this Android implementation remain inactive.

For separate light and dark appearances, include the optional `lightColors` object with all eight named color roles from the example. The `colors` object remains the palette used for dark appearance. Existing themes with only `colors` keep that palette in every mode. Both palettes must meet the same text contrast checks.

The optional `tokens` object accepts `typeScale` from 0.92 to 1.16, `cornerRadiusDp` from 8 to 32, and `coverMotion` from 0 to 0.05. A cover motion of 0.024 changes size by up to 2.4 percent. Android text scaling and reduced-motion preferences continue to apply.

## Customize Home and Now Playing

Declare `"look": {"pages": {"home": "look/home.json", "player": "look/player.json"}}` inside `parts`. Either page can be omitted. Use one JSON object per page with `schema: 1` and a `column` root.

```json
{
  "schema": 1,
  "root": {
    "type": "column",
    "key": "home",
    "children": [
      {"type": "heading", "key": "title", "text": "Your library"},
      {"type": "song-list", "key": "tracks", "data": "library.tracks",
       "onSelect": {"action": "play", "track": "{item.ref}"}}
    ]
  }
}
```

- Give every sibling a distinct `key` containing lowercase ASCII letters, digits, hyphens, or underscores. The current limits are 128 nodes, 12 levels of nesting, and 32 children per container.
- The Android renderer accepts `column`, `row`, `stack`, `heading`, `spacer`, and `cover` with `data: "player.current"`. Home supports top-level `song-list` using `library.tracks` or `recent`. A top-level `music-shelf` takes a `text` label and one of `library.tracks`, `recent`, `favorites`, or `albums` as its `data`. Use `now-playing` for the active track card and `library-empty` for the folder onboarding card. All these Home pieces use the host music library and playback actions.
- Now Playing recipes must include one top-level `track-title` and one top-level `transport`. Use `progress` for seek, `lyrics` for the local lyrics sheet, and `up-next` for the queue. Add `"wide": "split"` at the top level and include exactly one top-level `cover` to place the cover beside controls in wide windows. Phones keep the declared order.
- The manager and its restore control use host-owned components and default colors. The wider contract reserves permissions, sign-in, backup, and reset surfaces. Third-party settings and protected surface replacements are rejected by the current installer.

## Customize the mini-player

Declare `"mini-player": "look/mini-player.json"` under `parts.look.pages`. The recipe uses `schema: 1` and a single `row` with distinct node keys. Supply exactly one `track-title` or `track-details` piece and one `play-pause` piece. An optional `next` button appears when room and the queue allow it. The order of the children determines the order beside the built-in artwork. Tapping the track opens Now Playing. The installer shows a read-only preview before activation. [Example manifest](../sdk/examples/mini-player/manifest.json) · [Example recipe](../sdk/examples/mini-player/look/mini-player.json)

Sign the example using the same key-generation and packer workflow above. In **Home → Add-ons**, install it and select **Mini-player**. Start a track to see the selected recipe. Choose **Blocks Studio** for Mini-player in Appearance to restore that surface by itself.

## Customize Library, Queue, Downloads, or navigation

Use `library`, `queue`, or `downloads` in `parts.look.pages` to supply a page style. Its recipe accepts `schema: 1`, a `style` of `editorial`, `compact`, or `gallery`, and an optional `heading` of up to 40 characters. The host provides browsing, transport, download, and management controls. Editorial uses spaced rows, compact uses the page background, and gallery adds track artwork or download icons and enables cover grids for Library groups.

The `navigation` recipe accepts `schema: 1`, a `style` of `icons-and-labels` or `labels`, and an `order` array containing `home`, `library`, `queue`, and `downloads` exactly once. The same order applies to phone tabs and the tablet rail. Settings and add-on management remain reachable from the native app header.

Blocks Studio uses these schemas as bundled assets, with `app.blocks.studio` reserved for the app. To use them as a starting point, give the add-on your own package ID and sign it through the standard packer. [Bundled manifest and recipes](../app/android/src/main/assets/studio)

## Define a source or metadata endpoint

Use one signed component per package and a stable ID for each independent endpoint. A source can advertise `catalog` and `sound` for browsing and playback. A metadata-only endpoint can advertise `info` or `lyrics`. Add library access or sign-in only when the integration needs it. Declare the HTTPS origins each endpoint requests. The platform will scope consent separately from trust in the signing key.

```json
{
  "code": {
    "entry": "code/main.wasm",
    "endpoints": [{
      "id": "lyrics",
      "label": "Example Lyrics",
      "jobs": ["lyrics"],
      "permissions": {
        "networkOrigins": ["https://lyrics.example"],
        "signIn": false,
        "downloads": false,
        "javascript": false
      }
    }]
  }
}
```

Export `implementation.dispatch` from WIT world `blocks:plugin/block@0.1.0`. Check the endpoint and request variant before handling it. Start with a no-network fixture. Return the matching response variant and typed `missing` when there is no answer. Return timing as integer milliseconds and limit timed lyrics to the identified recording. Providers can supply separate translations. Cursor values belong to the endpoint, account and originating query. Repeated playlist occurrences need independent IDs. Tracker, library mutation, and sync retries use stable event or operation IDs.

The target router uses the user’s endpoint order for lyrics and metadata, and merges catalog results across enabled endpoints. An available local download takes priority for playback. Quality comparison considers the output route and the stream’s capabilities. A better source can take effect at the next track boundary. Use verified ISRC where available and be conservative about matching by title, artist, and duration. Keep metadata provenance so the core can show where values came from.

## Run the offline lyrics example

The first executable module job is offline lyrics. Eligible endpoints declare the `lyrics` job, an empty `networkOrigins` list, and `false` for `signIn`, `downloads`, and `javascript`. The host sends the track title, artist, album, and known duration. The component can return plain or line-timed lyrics. Embedded and sidecar lyrics take priority. Enable an eligible endpoint from **Home → Add-ons** and adjust its priority with **Move earlier**. The Now Playing lyrics sheet displays the selected module's name when the module supplies the result.

The native host limits component size, Wasm memory, fuel, and result size. Host HTTP, storage, secrets, and JavaScript are unavailable to this job. Calls that fail or return incompatible output allow the next eligible endpoint to answer. This initial runtime is configured for 64-bit Android and the same component can be exercised on a supported desktop host.

The following commands build the SDK example component and prepare a signed test package from the repository root. Use Python 3.9+, OpenSSL 3, the Rust `wasm32-unknown-unknown` target, and `wasm-tools`.

```sh
cargo build --locked --manifest-path sdk/examples/offline-lyrics/Cargo.toml --target wasm32-unknown-unknown --release
mkdir -p /tmp/blocks-offline-example/package/code
cp sdk/examples/offline-lyrics/manifest.json /tmp/blocks-offline-example/package/
wasm-tools component new sdk/examples/offline-lyrics/target/wasm32-unknown-unknown/release/blocks_offline_lyrics_example.wasm -o /tmp/blocks-offline-example/package/code/main.wasm
cargo run --locked --manifest-path kernel/Cargo.toml --features offline-modules --example check_offline_lyrics -- /tmp/blocks-offline-example/package/code/main.wasm
openssl genpkey -algorithm Ed25519 -out /tmp/blocks-offline-example/demo-key.pem
python3 sdk/pack.py /tmp/blocks-offline-example/package --key /tmp/blocks-offline-example/demo-key.pem --output /tmp/blocks-offline-example/lyrics.block
```

The example answers for **Night Drive** by **Example Artist**. Its host check exercises successful dispatch, unrecognized tracks and endpoints, malformed components, and oversized inputs. Keep your real publisher key separate from the example key. [SDK fixture source](../sdk/examples/offline-lyrics/src/lib.rs)

## Define a separate download endpoint

Give the download job a dedicated endpoint ID, advertise only `download`, and set `permissions.downloads` to `true`. Declare the origin used to resolve the download and the origin of the returned file. The endpoint returns a WIT `download-file` with an authorized `audio-stream`, any expiry and required headers, and a suggested extension. A package can provide this endpoint independently of playback and catalog providers. It receives the track identity the router can resolve for it, including normalized metadata when the source uses a different ID.

The intended host rechecks the returned URL and redirects when opening the file. It owns the destination grant, retry/range validation, integrity checks, tagging, and final file registration. Plan on expired URLs and duplicate requests. Endpoints receive no filesystem path or file handle. The direct HTTPS transfers already available in the standalone Android app use the platform DownloadManager.

## Publish and update a release

Ship the signed `.block` as a file or at a direct HTTPS download URL. A GitHub release asset URL works when it resolves to the signed archive over HTTPS. Blocks accepts up to four HTTPS redirects and 32 MiB of archive data. Both install paths show the publisher fingerprint and requested capabilities for confirmation. Publish the block ID, release version, and signing key fingerprint through a channel your users can authenticate. Retain the key for future updates. If a key is lost or changed, the current manager requires the user to remove the old installation and review the new publisher. A fresh install starts with its look and theme choices disabled. A same-key update preserves selected surfaces it still supplies. **Restore version** reactivates the previous verified copy offline. An update after restoration must exceed the highest installed version.

The target registry system discovers signed downloads from a user-added HTTPS index. An index entry needs the block ID, display name, release version and HTTPS package URL so the core can present a release and fetch it. Index data is discovery metadata. The package signature, pinned key, declared endpoints, and explicit capability approvals govern activation. Automatic updates will be a per-module choice. New origins and capabilities require consent before the host activates the update.

## Use protected host features

| Request | Host behavior in the target contract |
| --- | --- |
| Sign in | Launch authorization from the built-in account screen. Bind callbacks and device codes to the selected endpoint and one active attempt. Store credentials in the platform vault. |
| Read or modify a library | Use the selected account. Read using an endpoint-scoped cursor. Supply stable operation IDs for mutations. |
| Add UI data or actions | Declare named bindings and argument schemas. Recipes resolve approved data through the core and render native widgets. Keep account and permission controls in the built-in shell. |
| Track or sync plays | Report stable event IDs for retries. Keep endpoint timeouts and failures isolated from local playback. |
| Customize other surfaces | The broader look contract covers Library, Search, collection pages, navigation, menus, sheets and ordinary settings. Default views stay available when the selected recipe is unavailable. |
| Add audio data | The planned audio part carries EQ, headphone and room calibration. The host decides which devices can apply the data and reports active processing in the signal path. |

## Package and runtime rules

- **Archive.** Use a single ordinary ZIP volume with no comments and only regular files. The Android reader accepts stored and deflated entries, at most 512 files including the signature, 32 MiB compressed and per entry, 128 MiB expanded, and 256 KiB per JSON file. Avoid duplicate archive entries, JSON keys, symlinks, encrypted files, traversal, and references outside the package. The installer verifies signatures before making referenced data available.
- **Trust and updates.** Trust binds the block ID to its Ed25519 public key. The Android manager writes a private verified archive, then atomically commits the active release and its compatible look choices. It keeps one prior verified archive and checks it if the active archive fails at startup. The broader contract separately tracks approvals for every endpoint capability and origin, supports staged updates, and keeps declined updates from changing the active package.
- **Runtime isolation.** The future Wasm host will enforce typed request and response variants, bounded execution and memory, cancellation, and per-endpoint scoped storage. Host calls cover permitted network, storage, secret access, time and logging. The component has no direct system, filesystem, socket, or raw WASI access. Runtime availability on iOS is still an implementation decision.
- **Network and secrets.** The proposed host validates HTTPS origin, redirects, resolved destinations, and credentials per endpoint and account. Use the protected sign-in flow and platform vault. Never place credentials in the manifest, logs, recipe data, ordinary backups, or cache.
- **Validation.** Validate the component interface with `wasm-tools component wit`. Exercise a legitimate package, a tampered file, an older version, an interrupted update, and new-permission consent. Test provider errors, cancellation, unavailable origins, and fallback when the code host is available.

The app currently verifies the Wasm component header during installation and executes eligible offline lyrics endpoints through the bounded host. Network and account grants, other executable jobs, registries, install-by-link, additional customizable surfaces, audio data, and module settings remain specified by the [contract draft](block-contract-draft.md).
