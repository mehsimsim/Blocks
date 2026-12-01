# Blocks contract · v0.1.0 draft

The [module system specification](module-system.md) covers product behavior, lifecycle, permissions, and the implementation sequence. The [Mochy source audit](mochy-module-research.md) records the upstream evidence.

This draft describes the target contract. The [author guide](module-author-guide.md) documents the implemented Android subset, packer, and install flow. It defines the package, the [WIT job interface](../sdk/blocks.wit), and the initial look recipe format. The core can open local music with zero installed blocks. A block may provide any combination of code, look, theme, and audio data, including a single-purpose lyrics or theme block.

## Package and manifest

A `.block` is a ZIP archive with a UTF-8 `manifest.json`, a root `signature` entry, and the files referenced by the manifest. Use relative paths, forward slashes, and lowercase ASCII path segments containing letters, digits, underscores, hyphens, or dots. Reject empty segments, `.`, `..`, duplicate paths, symlinks, encrypted entries, unsupported compression methods, and non-regular entries. Authors omit directory entries. Validate the archive and its references before installation. Proposed initial limits are 512 files, 32 MiB compressed, 128 MiB expanded, and 32 MiB per entry.

A combined lyrics and look package could use this manifest. The signing key value is illustrative.

```json
{
  "format": 1,
  "id": "example.notes",
  "name": "Notes",
  "author": "Example",
  "version": "0.1.0",
  "contract": "0.1.0",
  "signingKey": "<base64 Ed25519 public key>",
  "parts": {
    "code": {
      "entry": "code/main.wasm",
      "endpoints": [{
        "id": "lyrics",
        "label": "Notes Lyrics",
        "jobs": ["lyrics"],
        "permissions": {
          "networkOrigins": ["https://lyrics.example"],
          "signIn": false,
          "downloads": false,
          "javascript": false
        }
      }]
    },
    "look": {"pages": {"home": "look/home.json"}},
    "theme": {"entry": "theme.json"}
  },
  "assets": ["assets/placeholder.webp"]
}
```

- `format` versions the package envelope. `contract` selects an exact WIT version from the host's supported contracts. Version strings use SemVer, with WIT and manifest contract versions matching.
- IDs are lowercase reverse-DNS-style block names and lowercase endpoint slugs. The router stores a block ID and endpoint ID together. Endpoints expose independent job lists and user switches. Each advertised job must be implemented by that endpoint. Code, look, theme, audio, and individual endpoints each have their own enable state. An endpoint advertising `ui-extras` may declare `ui.actions` and `ui.data` maps from names to JSON Schema argument definitions. A recipe can call only names declared by the target endpoint.
- `parts` has at least one member. `look` maps core surface IDs to recipe paths. `theme` points to a token document. `audio` can list named EQ presets, headphone curves, and room files. Audio entries in this draft are data. Optional `settings` points to a schema of labeled boolean, number, and choice values with defaults. Optional `assets` lists assets addressable by recipes.
- All references resolve inside the package. Validate IDs, unique endpoints, job and permission consistency, and each referenced file against its part's schema. Require explicit sign-in and download permissions for endpoints that declare the corresponding jobs. Strict JSON parsing rejects duplicate keys.

## Signing, install, and update

The author signs a byte sequence with Ed25519. Begin with the ASCII string `blocks-package-v1` followed by a zero byte. Append a four-byte big-endian entry count, then include every entry except the root `signature` in ascending path byte order. For each entry append a two-byte big-endian UTF-8 path length, the path bytes, an eight-byte big-endian uncompressed byte length, and the 32 raw bytes of the SHA-256 hash of the uncompressed contents. The root `signature` contains the raw 64-byte signature. The manifest with the public key is included in the signed entries. ZIP metadata and compression choices are outside the signed sequence.

On first install, verify the signature, then show the block ID, author label, SHA-256 fingerprint of the 32-byte public key, and the requested permissions. Record trust for that block ID and key. Repositories supply discovery and version hints. The downloaded and verified package determines the publisher key and permissions. A fresh install registers the package with its parts and endpoints disabled. An explicit user action enables them.

A normal update uses the pinned key and a higher version. A new key requires an explicit trust decision. New origins or capabilities require renewed permission approval before activation. Stage and validate the entire update, then activate all parts together. Preserve switches and source order for matching endpoint IDs and preserve compatible settings by key. An invalid or declined update leaves the active version available.

## Runtime contract and routing

A code part declares one WebAssembly component exporting the WIT `block` world. The host dispatches only enabled, declared jobs to the specified endpoint. Calls run off the UI thread with a 20-second default deadline and an 8-second sound deadline. The host interrupts timed-out or cancelled calls and their outstanding requests. A trap or timeout pauses the failing endpoint for the session and surfaces recovery in the protected manager.

| Jobs | Response handling |
|---|---|
| Catalog | Request shelves, suggestions, or a paginated list. Preserve configured endpoint order for merged shelves and deduplicate matched results. |
| Sound and lyrics | Try endpoints in configured order until one returns a usable answer. For best-quality sound, compare compatible streams across endpoints. Play an available local download first. |
| Info | Fill missing metadata in endpoint order, retaining provenance for each field. |
| Account and library | Use the selected endpoint and account. Login starts from the protected sign-in screen, which owns browser launch, callback handling, and cancellation. Require an approved origin for external authentication URLs and correlate callbacks with the active attempt. |
| Download | Resolve an authorized file through an enabled download endpoint. The core owns scheduling, writing, metadata, and progress. |
| Tracker and sync | Use configured endpoints. Send stable event and mutation IDs for retry deduplication. The core owns cross-endpoint matching, scheduling, and conflict handling. |
| UI extras | Recipes refer to registered data and actions by endpoint and name. The core validates arguments and renders the result through built-in components. |

Entity references are scoped to the calling block and their named endpoint. A cross-block lookup sends normalized track metadata and sets `known` only when the core has a reference for the receiving endpoint. Use ISRC first, then conservative title, artist, and duration matching. Cursor strings belong to the endpoint, account, and query that issued them. A playlist occurrence ID identifies one entry even when the same track appears twice. All times are integer milliseconds. Timestamp fields use Unix time, while lyric and duration fields use offsets.

The host checks that the response variant matches the request and validates payload bounds. `missing` and `unsupported` allow fallback. Account and permission errors stay visible in the core. Retry transient reads within the caller's deadline and honor `retry-after-ms`. Mutations need stable IDs and deduplication before automatic retry. Serve cached read results first, then refresh. Cache keys include block version, endpoint, account, and request. Keep credentials and short-lived stream headers out of the page cache and diagnostics.

The shared HTTP client accepts only explicitly approved HTTPS origins, matched by scheme, host, and port. Apply that policy again on redirects, artwork fetches, stream opens, and download opens. Bound request and response sizes, enforce connection limits, and keep endpoint credentials isolated. Resolve and validate addresses at connection time, deny loopback, private, and link-local destinations for block networking, and strip sensitive headers on cross-origin redirects. Built-in local and home-server sources use the core's own access settings. Code receives key-value storage scoped to its block and endpoint, and optional access to platform-backed secrets scoped to its block, endpoint, and account or active sign-in attempt. The JavaScript helper requires approval and runs under its own time and memory limits. Components have no direct filesystem, socket, or WASI access.

The portable component binary is the proposed SDK target. The architecture's iOS interpreter choice remains open at the ABI level. Validate support for this component world in an interpreter or define a compatible lowering before committing to iOS binaries.

## Look recipes

Each recipe has `schema: 1` and a single root node. Nodes have a `type`, stable sibling `key`, and type-specific fields. The initial node set is `column`, `row`, `stack`, `heading`, `search-bar`, `song-list`, `cover`, `button`, `progress`, `lyrics`, and `spacer`. Containers own `children`. Lists own a named `data` binding and use core-provided item IDs for stable keys.

```json
{
  "schema": 1,
  "root": {
    "type": "column",
    "key": "home",
    "children": [
      {"type": "heading", "key": "title", "text": "Recently played"},
      {
        "type": "song-list",
        "key": "recent",
        "data": "recent",
        "onSelect": {"action": "play", "track": "{item.ref}"}
      }
    ]
  }
}
```

- Initial data bindings are `recent`, `library.liked`, `queue`, `downloads`, `search.results`, and `player.current`. A block binding uses `block:<block-id>/<endpoint-id>/<name>`. Resolve data through the core with the same permissions as a direct route.
- Interpolation uses field paths in braces. Text fields render substitutions as plain text. An entire placeholder used for an action parameter preserves the bound value's type. Recipes have no expressions or executable code.
- Initial core actions include `play`, `next`, `like`, `add-to-queue`, `open-page`, `open-sheet`, and `toggle-setting`. Validate action arguments and dispatch through the core. Generic navigation and settings actions address an explicit allowlist of destinations and setting keys. Block actions require an enabled endpoint and registered action name.
- The initial replaceable surfaces are Home, Search, Library, Album, Artist, Playlist, player, mini player, navigation, menus, sheets, pop-ups, and ordinary settings. The core owns the blocks manager, permissions, sign-in, backup, and reset to default look. Reserved protected surface IDs are invalid as recipe targets.
- Theme tokens cover color roles, type scale, fonts, shapes, and motion. Recipes may use breakpoint overrides for tablet, TV, and desktop. The renderer supplies focus behavior and adaptive layout when overrides are absent. The core's reduced-motion setting applies to all themes.
- Proposed initial limits are 32 recipes per block, 256 KiB per recipe, 256 nodes per recipe, and 16 levels of nesting. Reject malformed recipes before activation. If an active surface cannot render at runtime, open its default appearance and record the reason in the manager.

## Owner review

Approve the package and signing format, the job and host interface, and the initial recipe rules before the Step 1 build. The architecture also leaves the app name, private repo, Moon and Nick references, and the timing of the METH 0.0.3 release open. This draft uses `Blocks` as the working name and provisionally supports single-purpose blocks.
