---
name: impeccable-native-review
description: Critique or audit rendered Blocks interfaces and their Compose implementation for visual hierarchy, usability, accessibility, theming, or adaptive layout.
license: Apache-2.0
---

1. Pick one concrete screen or flow and identify its primary action. Review real screenshots or a device render when available. Record the evidence used for observations.
2. Use the [Android reference](references/android.md) and [critique rubric](references/critique-rubric.md) for hierarchy, platform fit, and ease of use. For a technical review, use the Android portions of the [native audit](references/audit.native.md). For visual critique, inspect an empty or loading state and one realistic populated state when available.
3. Report the highest-impact findings first. For each finding, identify the screen, the user impact, and the smallest improvement worth testing. An implementation request uses [blocks-interface](../blocks-interface/SKILL.md) to make and verify the fix. Use the current request to decide whether to review only or edit.
