# Blocks

Blocks is an Android music player for local folders, with signed add-ons for Home, Now Playing, the mini-player, color themes, and offline lyrics. The architecture covers additional sources, metadata, downloads, and audio data. The current interface is a prototype for product review.

## Try it

Build with JDK 17, Android SDK 35, NDK 27.2.12479018, and Rust on your PATH.
Install the Rust targets and then run the Gradle wrapper from the project root.

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
./gradlew :app:android:assembleDebug
```

Install `app/android/build/outputs/apk/debug/android-debug.apk` on Android 8.0 or newer. In **Library → Add folder**, select a music folder. Tap a track to play and use **Queue** to create, duplicate, reorder, and switch independently saved queues. Starting a track from outside Queue uses the main queue. Save any queue as a playlist, then manage or export it from **Library → Playlists**. Open Now Playing from Home or the mini player. **Signal path** shows the file format, decoder, and Android AudioTrack configuration once playback has started. Now Playing also opens local lyrics and playback options for speed and sleep timers.

**Library → Open file** plays a single audio document. Android can also open audio files in Blocks from another app that grants file access. A folder scan reads sibling `.cue` sheets and exposes their audio tracks individually. Use **Options** on a library track or **Share** in Now Playing to share its source audio file through Android. In **Queue → Manage**, select multiple tracks to remove them or clear the active queue. **Undo removal** restores the previous edit until you change the queue again. Visible tracks can be reordered with their drag handles. The track edit menu also has up, down, top, and bottom actions.

The Android layout uses bottom tabs on phones and a navigation rail in wider windows. Large windows show Now Playing and the upcoming order beside the current section. The full player uses side-by-side artwork and controls when the window has room.

Add the **Blocks playback** tile from Android’s Quick Settings editor to play or pause the current track from the notification shade.

Open **Settings** from the app header to manage appearance, playback, music folders, download networks, and backups. **Appearance** lets you change light or dark mode, cover accents, motion, and the look used on each surface. Backups store appearance preferences, the folder index, saved queues and play positions, playlists, favorites, listening history, and compatible add-on selections and offline lyrics priority. Add your music folders before restoring. Restored queues use authorized library tracks and are added beside existing queues. Audio files, account secrets, add-on packages, and their permissions stay outside the backup.

**Downloads → Add download** accepts direct HTTPS audio links with a supported filename extension. The Android background queue supports pause, resume, and retry. Blocks resumes when the server provides a matching strong ETag and a valid byte range. It can restart from the beginning when the server sends a full response. Completed tracks play offline from Downloads and can be saved to another folder.

## Build a GitHub release

Open **Actions → Android release → Run workflow** in GitHub and enter a version such as `0.3.0`. The workflow assigns an Android version code, builds and verifies a signed APK, and attaches it and `SHA256SUMS` to the matching GitHub release. The release tag points to the selected workflow commit.

For releases that can update an existing installation, configure these repository secrets under **Settings → Secrets and variables → Actions**:

- `BLOCKS_ANDROID_KEYSTORE_BASE64` for the Base64-encoded release keystore.
- `BLOCKS_ANDROID_KEYSTORE_PASSWORD` for its password.
- `BLOCKS_ANDROID_KEY_ALIAS` for the signing key alias.
- `BLOCKS_ANDROID_KEY_PASSWORD` for the signing key password.

Keep using the same signing key across releases. With all four secrets unset, the workflow publishes an installable prerelease signed with a key unique to that run. A build signed with a different key requires a fresh install. Versions with a suffix such as `-rc.1` publish as prereleases.

## Add-ons

Open **Home → Add-ons** to install a signed package from a file or HTTPS link. **Blocks Studio** is the bundled appearance. Choose an independent theme, Home, Now Playing, mini-player, Library, Queue, Downloads, or navigation look in **Settings → Appearance**. Verified updates retain one prior release for offline recovery. [Module author guide](docs/module-author-guide.md)

## Audio

Blocks uses Symphonia in Rust for FLAC and ALAC playback on Android. The portable kernel also exposes file decoding and seeking for common formats such as WAV, AIFF, MP3, AAC, and Vorbis. Media3 manages Android playback, output, and media controls. Playback options include speed, pitch, device equalizer presets, and Track or Album ReplayGain from supported file tags. On Android, ReplayGain can attenuate audio to protect peaks. Bypass returns software gain, speed, and pitch to their defaults and disables the app equalizer. The signal path can show USB mixer formats advertised by Android 14 and newer. Native-rate output, DAC bit-perfect playback, and gapless continuity still require device verification. Desktop and iOS are outside this phase.

Run the portable decoder test with `cargo test --locked --manifest-path kernel/Cargo.toml`.

## Project notes

- [Original architecture proposal](docs/architecture-proposal.md)
- [Research and reuse decisions](docs/research.md)
- [Module system specification](docs/module-system.md)
- [Block contract draft](docs/block-contract-draft.md)
- [Module author guide](docs/module-author-guide.md)
- [Repo skills and upstream workflows](docs/codex-skills.md)
