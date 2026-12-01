---
name: blocks-module-contract
description: Change or review Blocks packages, WIT jobs, permissions, router behavior, module recipes, or author documentation.
---

1. Read [the contract](../../../docs/block-contract-draft.md) and the relevant types in [WIT](../../../sdk/blocks.wit).
2. Preserve older version behavior explicitly. Check package and consent state, including interrupted activation, and match job requests to typed responses.
3. Keep protected screens and service credentials host-owned. Check every external origin and redirect, endpoint identity, cancellation, and resource limits where relevant.
4. Validate WIT with `wasm-tools component wit sdk/blocks.wit`. For behavior changes, exercise a working fixture and the relevant rejected input before reporting completion. Update the [author guide](../../../docs/module-author-guide.md) with any changed author action.
