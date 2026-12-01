---
name: blocks-audio-validation
description: Research, implement, or verify Rust audio, gapless or hi-res playback, USB DAC, DSP, and signal path reporting for Blocks.
---

1. Read the relevant output and verification stage in [research](../../../docs/research.md). For borrowed code, verify the specific upstream version and license and carry required notices.
2. Record requested and observed codec, sample rate, sample format, channel count, route, DSP, and conversion. Use the Android output APIs or backend observations to distinguish source and output.
3. Keep allocation, logging, locks, and network or file I/O out of real-time output callbacks. Exercise route changes and detach and report audio glitches from observed tests.
4. Check same-format gapless with continuous audio split into tracks. Use known PCM material and an eligible USB DAC for high-resolution tests. Claim bit-perfect only with a verified platform guarantee or a digital comparison.
