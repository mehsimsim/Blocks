# Codex skills for Blocks

The skills in `.agents/skills` follow the [Blocks architecture](architecture-proposal.md). Build the interface directly in Kotlin Compose. Start with the skill for the work at hand and open deeper references as needed. [Codex skills documentation](https://developers.openai.com/codex/skills)

## Blocks workflows

| Skill | When to use it |
| --- | --- |
| [blocks-interface](../.agents/skills/blocks-interface/SKILL.md) | Design and implement Home, Now Playing, the mini-player, Queue, and Downloads. Reuse theme tokens and preserve protected routes when adding look recipes. |
| [blocks-android-playback](../.agents/skills/blocks-android-playback/SKILL.md) | Work on Android library import, the media session, background controls, and queues. Use the normal playback path to verify changes. |
| [blocks-audio-validation](../.agents/skills/blocks-audio-validation/SKILL.md) | Work on Rust audio, gapless transitions, DSP, the signal path, or DAC output. Record the hardware and output route when measuring audio quality. |
| [blocks-module-contract](../.agents/skills/blocks-module-contract/SKILL.md) | Change WIT contracts, signed packages, source routing, permissions, or recipe validation. |

## Installed upstream skills

| Skill | When to use it | Source and revision |
| --- | --- | --- |
| [impeccable-native-review](../.agents/skills/impeccable-native-review/SKILL.md) | Review a concrete Android screen for visual hierarchy, usability, layout, and finish. Uses the native Impeccable references through a focused Blocks entry point. | Apache-2.0. [Impeccable, `e133001`](https://github.com/pbakaus/impeccable/tree/e133001fee028d577d3640aecc107f4d6805cf34/plugin/skills/impeccable) |
| [android-accessibility](../.agents/skills/android-accessibility/SKILL.md) | Check TalkBack, focus order, contrast, and touch targets. Start with transport, scrubbing, and queue editing. | MIT. [Guillem Roca, `68fd141`](https://github.com/GuillemRoca/agent-skills-android/tree/68fd141eec5ad2029ae8393e510dbe46dea48c36/skills/android-accessibility) |
| [jetpack-compose-performance](../.agents/skills/jetpack-compose-performance/SKILL.md) | Diagnose scroll jank, unnecessary recomposition, artwork sizing, and expensive motion. Profile a real device when checking frame-rate targets. | Apache-2.0. [Google, `7f7b217`](https://github.com/android/skills/tree/7f7b21730a605d112ca9f79b6e40105ce7b670ee/jetpack-compose/jetpack-compose-performance) |
| [android-jni-security](../.agents/skills/android-jni-security/SKILL.md) | Review bounds, handle ownership, thread lifetimes, and error handling at the Kotlin–Rust bridge. Apply the boundary checks to the existing Cargo/JNI implementation. | Apache-2.0. [Google, `7f7b217`](https://github.com/android/skills/tree/7f7b21730a605d112ca9f79b6e40105ce7b670ee/security/android-jni-security) |
| [android-emulator-qa](../.agents/skills/android-emulator-qa/SKILL.md) | Launch and verify end-to-end Android flows with ADB. Use a working emulator for folder import, playback, queue restore, and offline download playback. | Apache-2.0 per bundled skill license. [OpenAI, `981b02c`](https://github.com/openai/plugins/tree/981b02c0c44058b595f3b4180002c3ae3c806d40/plugins/test-android-apps/skills/android-emulator-qa) |

## Apply them to the app

- **Interface implementation** starts with `blocks-interface`. For a dedicated review, use `impeccable-native-review`. Use `android-accessibility` when changing screen controls or navigation.
- **Playback verification** starts with `blocks-android-playback`. On a working emulator, use `android-emulator-qa` to exercise the flow. Physical audio quality claims use `blocks-audio-validation`.
- **Block and look changes** use `blocks-module-contract` when they touch compatibility, signed packages, or permissions. Use `blocks-interface` for the Compose rendering and user interaction.

Upstream skills carry their licenses in their folders. The accessibility copy includes the shared Android CLI reference in its own folder and links to it locally. The Impeccable copy includes its Android, native audit, and critique references. Its native audit points to the pinned upstream documents for the iOS and general audit references. When updating a skill, record the new revision here and check that its references and tools still resolve.

The interface skill follows the [Mochy-based design research](mochy-module-research.md). The Material 3 design skill is retired from project discovery.
