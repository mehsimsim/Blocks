---
name: blocks-android-playback
description: Implement or verify Android library import, queues, player controls, background playback, or Compose performance in Blocks.
---

1. Read the relevant Android source under `app/android` and the [README](../../../README.md). Treat the media session as the active-queue owner. Keep file scanning off the UI thread.
2. Build with `./gradlew :app:android:assembleDebug`. For queue updates, exercise duplicate tracks, play-next and append, reorder/remove, seek, and process restart on a device when available. For transport changes, check system controls and headphone disconnect.
3. For UI performance tasks, start with release-build measurements on the target device. Use Google's [Compose performance skill](https://github.com/android/skills/tree/main/jetpack-compose/jetpack-compose-performance) for the relevant diagnosis and [Macrobenchmark metrics](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-metrics) for frame timing.
4. Keep prototype visual choices easy to replace with the owner's design. Preserve reduced motion and accessibility semantics when adding motion or custom controls.
