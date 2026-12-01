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

**Downloads → Add download** accepts direct HTTPS audio links with a supported filename extension. Android manages background transfer and stores completed tracks in the app's music directory. Open a completed track from Downloads to play it offline or save a copy to another folder.

## Build a GitHub release

Open **Actions → Android release → Run workflow** in GitHub and enter a version such as `0.3.0`. The workflow assigns an Android version code, builds and verifies a signed APK, and attaches it and `SHA256SUMS` to the matching GitHub release. The release tag points to the selected workflow commit.

For releases that can update an existing installation, configure these repository secrets under **Settings → Secrets and variables → Actions**:

- `BLOCKS_ANDROID_KEYSTORE_BASE64` for the Base64-encoded release keystore.
- `BLOCKS_ANDROID_KEYSTORE_PASSWORD` for its password.
- `BLOCKS_ANDROID_KEY_ALIAS` for the signing key alias.
- `BLOCKS_ANDROID_KEY_PASSWORD` for the signing key password.

Keep using the same signing key across releases. With all four secrets unset, the workflow publishes an installable prerelease signed with a key unique to that run. A build signed with a different key requires a fresh install. Versions with a suffix such as `-rc.1` publish as prereleases.

## Add-ons

Open **Home → Add-ons** to install a signed package, choose an independent Home, player, mini-player, or theme, and restore the default appearance. Verified updates retain one prior release for offline recovery. The guide includes a package you can create with the SDK packer and describes future source, metadata, and download endpoints. [Module author guide](docs/module-author-guide.md)

## Audio

Blocks uses Symphonia in Rust for FLAC and ALAC playback on Android. The portable kernel also exposes file decoding and seeking for common formats such as WAV, AIFF, MP3, AAC, and Vorbis. Media3 manages Android playback, output, and media controls. Playback options can use device-provided Android equalizer presets or bypass app effects. Native sample-rate output, DAC bit-perfect playback, and device-specific gapless behavior still require hardware verification. Desktop and iOS need their own playback hosts.

Run the portable decoder test with `cargo test --locked --manifest-path kernel/Cargo.toml`.

## Project notes

- [Original architecture proposal](docs/architecture-proposal.md)
- [Research and reuse decisions](docs/research.md)
- [Module system specification](docs/module-system.md)
- [Block contract draft](docs/block-contract-draft.md)
- [Module author guide](docs/module-author-guide.md)
- [Repo skills and upstream workflows](docs/codex-skills.md)
