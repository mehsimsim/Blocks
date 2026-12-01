# Blocks

Blocks is an Android-first local player with optional modules. Keep the local library and playback usable with zero installed modules. Keep service implementations out of the core. The Android app uses Compose and Media3. FLAC decoding lives in the portable Rust kernel, with Android JNI kept in its own adapter.

Use [the README](README.md) for build commands. Open [the research](docs/research.md) before making dependency or upstream reuse decisions. Keep input sources, playback state, and UI concerns separate. Verify user-visible behavior through its normal entry point. Record the actual hardware and route for any audio quality claim.

Implement interface changes directly in Compose. Start with [blocks-interface](.agents/skills/blocks-interface/SKILL.md) for screen, theme, or look recipe work.

Use the [skill registry](docs/codex-skills.md) to choose the workflow that matches the task. Load related skills only when their checks apply.
