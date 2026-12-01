# The blocks app: full architecture

Status: **plan, waiting for the owner's OK.** No code yet. Working name: **"the core"** for the base app
and **"blocks"** for everything people add to it. The real app name is still open (see the end).

---

## 1. The idea in one paragraph

The app on its own is an empty, very fast music player: a sound engine, a queue, a library, downloads,
settings and a way to draw screens. It has **no music services of its own**. Everything else comes as
**blocks** that people install: where music comes from (YouTube Music, Spotify, home servers…), where
lyrics and song info come from, how the app looks (every page, the player, menus, theme, animations),
and extra sound features. One block can carry all of this at once. The core joins the blocks together:
song info from one, sound from another, lyrics from a third, in an order the user picks.

---

## 2. The layers

```
┌───────────────────────────────────────────────────────────────────────────┐
│  SCREENS  (Kotlin · Compose Multiplatform)                                │
│  phone · tablet · Android TV · Windows/Mac/Linux · iOS later              │
│  ┌─────────────────────────────┐  ┌────────────────────────────────────┐  │
│  │ LOOK ENGINE                 │  │ PROTECTED SCREENS (never replaced) │  │
│  │ reads a block's JSON recipe │  │ blocks manager · sign-in · backup  │  │
│  │ and draws real native parts │  │ permissions · "back to default"    │  │
│  └─────────────────────────────┘  └────────────────────────────────────┘  │
├───────────────────────────────────────────────────────────────────────────┤
│  APP CORE  (Kotlin, shared on every platform)                             │
│  ROUTER: which block does which job, in what order (METH's MusicHub,      │
│  made general) · app state · navigation · settings · player session       │
│  (MediaSession, notification, Android Auto, lock screen)                  │
├──────────────────────────────  UniFFI bridge  ────────────────────────────┤
│  KERNEL  (Rust, one codebase for every platform)                          │
│  ┌────────────┐ ┌────────────┐ ┌──────────┐ ┌───────────┐ ┌───────────┐   │
│  │ SOUND      │ │ BLOCK HOST │ │ LIBRARY  │ │ DOWNLOADS │ │ MATCHER   │   │
│  │ ENGINE     │ │ runs code  │ │ SQLite   │ │ queue,    │ │ same song │   │
│  │ decode→DSP │ │ parts in a │ │ cache    │ │ tags,     │ │ across    │   │
│  │ →output    │ │ sandbox    │ │ secrets  │ │ lyrics    │ │ blocks    │   │
│  └────────────┘ └────────────┘ └──────────┘ └───────────┘ └───────────┘   │
│  NET: one HTTP client for everything (cache, retries, limits per block)   │
├───────────────────────────────────────────────────────────────────────────┤
│  BLOCKS  (installed by the user, signed by their authors)                 │
│  code parts (WebAssembly) · look parts (JSON) · themes · assets · settings│
└───────────────────────────────────────────────────────────────────────────┘
```

**Why this split**

- **Rust** for everything that must be fast and identical everywhere: sound, decoding, the USB driver,
  running blocks, the database, downloads. It never pauses for garbage collection, so sound never
  stutters, and it compiles for Android, Windows, Mac, Linux and iOS.
- **Kotlin + Compose Multiplatform** for screens and the phone's own services (media notification,
  Android Auto, Bluetooth info, USB permission). It's what METH is written in, so our menus, sheets
  and know-how carry over. Echo and Nuvio chose the same.
- **UniFFI** joins the two. Kotlin calls Rust like normal functions; Rust sends events back
  (position, "next song ready", download progress).

---

## 3. What a block is

One file (`.block`, a signed zip). It can hold **any mix** of parts:

```
youtube-spotify.block
├── manifest.json        name, id, version, author, contract version, list of parts, permissions
├── code/main.wasm       CODE part: sources, search, sign-in, sync, streams, downloads
├── look/*.json          LOOK part: page recipes (Home, Search, player, menus, sheets, bar…)
├── theme.json           colours, fonts, shapes, motion
├── audio/               AUDIO part: EQ presets, headphone curves, room files (data, not code)
├── assets/              icons, images, fonts
├── settings.json        its own switches (e.g. YouTube Music on/off, Spotify on/off)
└── signature            the author's signature over all of the above
```

- A block can be big (YouTube + Spotify + its own design) or tiny (only a theme, only lyrics).
- **Every part can be switched off on its own.** Keep a block's music but use another block's look.
- **One signature covers every part**, and updates replace all parts together, so code and design
  never get out of step.
- **Permissions are shown before install**: which websites it talks to, whether it needs sign-in,
  whether it adds downloads. Nothing outside the list is allowed.

### Kinds of jobs a code part can do (the contract)

The contract is one file (WIT format) that the kernel and every block share. It is versioned: a block
says which version it was built for, and the core keeps old versions working.

| Job | What the block gives the core |
|---|---|
| **Catalog** | Home shelves, search + suggestions, album, artist, playlist, radio, "more like this" |
| **Account** | Sign-in (web page or code), account switch, sign-out |
| **Library** | The user's liked songs, saved albums, playlists, followed artists; and changes to them (like, save, follow, edit playlist) |
| **Sound** | For a song: a list of streams (link + headers, codec, bitrate, sample rate, bit depth, expiry time) |
| **Info** | Extra song info: ISRC, credits, better cover art, genres, release date |
| **Lyrics** | Plain, line-synced or word-synced lyrics, translations |
| **Tracker** | Scrobbles and listening history (Last.fm, ListenBrainz…) |
| **Download** | Best-quality files for downloading, with the right tags |
| **Sync** | Pull and push library changes between the block's services |
| **UI extras** | New pieces and actions the look recipes can use (e.g. "Spotify Canvas", "Switch account") |

Rules for every call:
- Runs off the main thread, with a time limit (default 20 s, sound 8 s). Can be cancelled.
- Results are cached in the kernel. **The app shows what is saved first, then refreshes** (as in METH).
- A block that crashes or hangs is paused and the user is told. The app keeps working.

### What the kernel gives blocks (so blocks stay small and safe)

- **HTTP**: only to the websites in the block's permissions, through the shared client.
- **Storage**: a small private key-value store per block. No access to files.
- **Secrets**: sign-in cookies and tokens are kept by the kernel in the phone's secure store
  (Android Keystore, Windows Credential Manager, macOS Keychain). A block can only use its own.
- **JS sandbox**: a small JavaScript engine (QuickJS) for services that need to run their own scripts
  (YouTube's stream signature, for example). No network or files inside it.
- **Helpers**: JSON, HTML parsing, hashing, time, logs.

### Code language for blocks

**WebAssembly.** Authors can write in Rust, Kotlin, Go, C, AssemblyScript… The same file runs on every
device. On Android, Windows, Mac and Linux it's compiled to fast machine code (wasmtime). On iOS, where
apps may not do that, it runs in an interpreter (wasmi). It's slower there but still fine for network
work. A **block SDK** gives authors templates, the contract, a test runner and the `blockpack` tool
(pack, sign, check).

---

## 4. The router: joining blocks together

This is METH's MusicHub made general. For each job there is an **ordered list of blocks** the user can
re-order in Settings → Sources:

```
Search:  [YouTube+Spotify] → [Home server]
Info:    [YouTube+Spotify (Spotify part)] → [MusicBrainz]
Sound:   [Lossless block] → [YouTube+Spotify (YouTube part)] → [Downloads on this phone]
Lyrics:  [LRCLIB] → [YouTube+Spotify]
```

Ways to combine:
- **First that answers**: lyrics, sound.
- **Merge**: Home shelves from several blocks, side by side; search results with doubles joined.
- **Best quality**: ask every sound block for the song, pick the best stream the output can use.
- **Upgrade**: start playing at once from the fastest source, switch to lossless at the next song if
  a better source is found (never mid-song, never a gap).

**The matcher** (Rust) links the same song across blocks: first by ISRC, then by title + artist +
length (with the rules METH already uses, which prefer "no match" over a wrong match). Links are saved
in the database, so each song is matched only once.

**Downloaded songs always win**: if a song is on the phone, it plays from the phone.

---

## 5. The sound engine

```
 SOURCE ─────────▶ DECODER ────────▶ DSP CHAIN ───────────────▶ OUTPUT
 stream / file /   Symphonia         ReplayGain/R128 · EQ        chosen by the user,
 cache / download  (FLAC, ALAC, MP3,  (up to 31 bands, AutoEQ)   see the table below
 preloads the      AAC, WAV, AIFF,   speed/pitch · crossfade
 next song         Opus, Vorbis,     ── "Pure" mode skips ──
                   DSD: DSF/DFF)        all of this
```

- **Gapless** always. The next song is fetched and decoded before the current one ends.
- **Sample rate follows the song** where the output allows it (no forced 48 kHz).
- **Pure mode**: no EQ, no volume change, no effects. The file's exact bits go out.
- **Signal path screen**: shows every step and says honestly where quality is lost
  ("Resampled by phone to 48 kHz", "Bluetooth LDAC 990 kbps", "Bit-perfect to USB DAC").
- **Audio parts of blocks** are data at first (EQ presets, headphone curves, room files).
  Code effects (WASM, with a strict time budget per audio buffer) come later, only if they stay smooth.

### Outputs

| Output | How | Quality |
|---|---|---|
| **USB DAC / dongle** | (a) Android 14+ bit-perfect mixer mode where the phone supports it; (b) our own USB Audio Class 2 driver in Rust (based on Flick, MIT) for every other phone | Bit-perfect, up to 32-bit/768 kHz, native DSD or DoP |
| **Aux / 3.5 mm / IEM** | AAudio (Oboe) at the song's own rate; exclusive mode on music players (FiiO, HiBy, Sony…) | Hi-res where the phone's chip allows it; the app shows if the phone resamples |
| **Bluetooth** | Normal system output; best signal sent (24-bit, the song's rate); the codec shown where the phone allows; shortcut to the phone's codec setting | Limited by Bluetooth (LDAC up to about 24/96, lossy). Apps can't force the codec. |
| **Speakers / streamers on Wi-Fi** | UPnP/DLNA and Chromecast (AirPlay later): the core serves the file, the speaker plays it | Lossless if the speaker supports it |
| **Windows** | WASAPI shared, or exclusive for bit-perfect | Bit-perfect in exclusive |
| **Mac / iOS** | CoreAudio (exclusive "hog" mode on Mac) | Bit-perfect on Mac |
| **Linux** | PipeWire, or ALSA direct | Bit-perfect on ALSA direct |

---

## 6. The look engine: every element customisable

A look part is a set of **recipes** (JSON). A recipe lists **pieces** in rows, columns and stacks.
The look engine turns them into real Compose components, so a custom design is just as fast as the
default one.

- **Pieces** (built in, grow over time): heading, search bar, shelf, song list, grid, carousel,
  card, cover, title, artist, play/shuffle/like buttons, progress, lyrics, queue, tabs, chips,
  artist banner, stats, spacer, plus the extras that blocks add.
- **Data**: pieces read from named sources (`library.liked`, `queue`, `recent`, `downloads`,
  `block:<id>/home`, `search.results`…). Text can use blanks like `{title}`.
- **Actions**: play, next, like, add to queue, open page, open sheet, run a block action,
  toggle a setting.
- **What can be replaced**: every page (Home, Search, Library, Album, Artist, Playlist), the player
  and mini player, the bottom bar, menus, sheets, pop-ups, settings pages, the theme and the motion.
- **Protected, never replaced**: blocks manager, permissions, sign-in, backup, and a "back to default
  look" button that always works.
- **One recipe, every screen**: a recipe can give extra rules for tablet, TV (remote/D-pad focus) and
  desktop (wide windows, movable panels like fooyin). Without them the engine adapts it itself.
- **Theme and motion tokens**: colours (or colours from the cover), shapes, fonts, spring speeds,
  "breathing" strength. One "less motion" switch turns down every animation.
- **Live preview** for authors: edit the JSON on a PC, see the phone change at once.

### Smooth and light: rules the core enforces

1. Animations only move, scale, fade or clip things (cheap for the graphics chip).
   Springs, not fixed timings.
2. No full-screen blur. Glass or shader effects are opt-in, on one layer at most, with a size limit.
3. Images are loaded at the size they are shown and kept in a memory cache.
4. Long lists are lazy, with stable keys. No work during scrolling that can wait.
5. Target: no dropped frames at 90/120 Hz on a **mid-range phone** (our test phone).
   The core measures each look block. If one drops frames, the user sees a warning and can switch back.
6. Start-up: the core opens on saved data in under a second. Blocks load after the first frame.
7. Limits per look part: pages, pieces per page, nesting depth, file size (like Mochy's).

**"Breathing" in the default design**: the cover very slightly grows and shrinks while music plays,
a soft glow in the cover's colours, springy sheets and menus, lyrics that glide line to line,
and shared-element moves (the cover flies from the list to the player).

**Design references**: Apple Music (player, lyrics), Material 3 Expressive (springs, shape morph),
Gramophone (light and smooth), Mochy (customisation), Spotify (clear navigation), and our own
METH menus and sheets as the starting kit.

---

## 7. Library, storage and downloads (kernel)

- **Database (SQLite)**: songs, albums, artists, playlists from every block; the user's likes and
  saves per block; play history; matcher links; cached pages; download records.
- **Audio cache**: recent songs are kept on disk (size set by the user), so replays don't use data.
- **Downloads**: a queue with resume; picks the best sound block allowed; writes tags, cover and
  `.lrc` lyrics into the file; folder chosen by the user; works offline afterwards.
- **Local and home music**: phone folders, SMB, WebDAV, Subsonic/Navidrome, as built-in sources
  (no block needed), like Mornye.
- **Backup**: one file with settings, block list, the order of sources, and the local library.

---

## 8. Getting blocks

- **Repositories**: anyone can host a `registry.json` on GitHub/Codeberg listing their blocks.
  The user adds a repo by link; the app shows its blocks and checks for updates.
- **Install by link or file**: like Stremio add-ons, or open a `.block` file.
- **Updates**: automatic or manual per block. An update that asks for new permissions waits for the
  user's OK.
- **Trust**: unsigned blocks don't install. The first time a new author is seen, the app shows their
  key's fingerprint and asks.

---

## 9. Staying safe from DMCA

- The core app and its repo contain **no service code, no keys, no links to services**. It is a player
  for the user's own files that can run blocks.
- Service blocks live in **separate repos**, published by their authors. The app ships with no blocks.
  First start: "Add a block repo" (or open the user's own files).
- Our own YouTube Music + Spotify block is a separate project with its own repo, like METH's
  `spotify.kxt` today.
- The core never stores or shares music beyond the user's own cache and downloads.

---

## 10. The first block: "YouTube Music + Spotify"

It works **exactly like METH today**, in one block with two switches:
- YouTube Music: Home, search, library, sign-in, playback (main sound source), radio, lyrics.
- Spotify: sign-in, library, playlists, Home shelves; songs matched to YouTube for sound (as METH
  does now); likes and playlists kept in sync both ways.
- Turn either one off and the other keeps working alone.
- It carries **METH's design** as its look part, so installing it gives a METH-like app straight away.
- Built in Rust (to WebAssembly). The YouTube part can start from **RustyPipe** (a GPL Rust YouTube /
  YouTube Music client, to be checked). The Spotify part is a port of our `extension-spotify` logic.
- **Done when**: side by side with METH, the same account shows the same Home, Library, search
  results and queue, and the same songs play.

---

## 11. Code layout (new private repo)

```
kernel/              Rust workspace
  audio/             decoder, DSP, gapless, outputs (aaudio, usb-uac2, wasapi, coreaudio, alsa)
  host/              block runtime (wasmtime / wasmi), contract, permissions, limits
  library/           SQLite, cache, backup
  download/          queue, tags (lofty), lyrics files
  matcher/           song links across blocks
  net/               shared HTTP client
  ffi/               UniFFI bindings for Kotlin and Swift
app/                 Compose Multiplatform
  core/              router, state, settings, navigation, player session
  look/              look engine + built-in pieces + default design
  android/ tv/ desktop/ ios/
sdk/                 contract (WIT), templates (Rust, Kotlin, JS), blockpack tool, test runner, docs
docs/                architecture, block author guide, look recipe guide, decisions
```

Separate repos: `blocks-youtube-spotify`, `blocks-lyrics` (LRCLIB and others), `blocks-themes`.

**Licence**: GPL-3.0 for the core (lets us learn from BitChord, LastWave and Mochy, and reuse Flick's
MIT code with credit in THIRD_PARTY_NOTICES). Blocks may use any licence their authors choose.

---

## 12. Order of work

| Step | What | Done when | Time (rough) |
|---|---|---|---|
| 0 | Contract draft (block file, jobs, look recipe basics) | Owner approves | 2–3 days |
| 1 | Kernel + screens: local files, gapless, queue, library, downloads, speed rules | Plays a phone folder smoothly on the test phone | 3–4 weeks |
| 2 | Author docs + SDK + a tiny example block | Someone can build a lyrics block from the docs alone | 1 week |
| 3 | YouTube Music + Spotify block | Matches METH side by side | 3–4 weeks |
| 4 | Hi-res: USB bit-perfect + DSD, aux at native rate, Bluetooth codec info, signal path | DAC shows the song's real rate; signal path is honest | 4–6 weeks |
| 5 | Look engine complete + default design with breathing motion | METH's look rebuilt as a look part, no dropped frames | 3–4 weeks |
| 6 | Wi-Fi speakers, then Windows/Mac/Linux and Android TV, then iOS | Each platform plays and draws the same blocks | ongoing |

About 4–5 months to a strong Android + PC app. METH stays the live app (fixes only) the whole time.

---

## 13. Still open (owner to decide)

1. The app's real name, and making its new private repo.
2. "Moon" and "Nick": links, so their ideas can be added.
3. Whether to finish METH menus part 2 and release 0.0.3 before step 0.
4. Small single-purpose blocks (lyrics-only, theme-only) allowed as well as big ones: proposed yes.
