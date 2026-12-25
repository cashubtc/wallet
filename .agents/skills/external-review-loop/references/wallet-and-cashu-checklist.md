# Cashu Wallet & Protocol Review Checklist

Use this checklist when assembling the round context (`--context`) for an external review and when triaging findings across the iOS (`ios/`) and Android (`android/`) apps. Include only the sections triggered by the PR diff.

## 1. Platform and document routing

Inspect `git diff --name-only <base>...<head>` and select the matching standards sources:

- **Always include**: `AGENTS.md` (PII redaction, `gh` workflow, cross-platform parity, security disclosure).
- **iOS changes (`ios/`, `CashuWallet/`)**: `docs/product/PRODUCT.md`, `docs/product/DESIGN.md`, `docs/product/copy-guidance.md`, and `docs/ios/ICLOUD_RECOVERY.md` (for backup/restore/Keychain) or `docs/ios/WALLET_REVIEW.md` (for payment/CDK/lifecycle invariants).
- **Android changes (`android/`)**: `docs/product/PRODUCT.md`, `docs/android/DESIGN-ANDROID.md`, `docs/android/UX_SPEC.md`, `docs/product/copy-guidance.md`, and `docs/android/TESTING.md` (for test/fixture rules).
- **Shared user-facing flows or single-platform UI/behavior changes**: `docs/product/ios-android-parity-checklist.md`. Explicitly record in `--context` whether single-platform scope is intentional (with the user's decision) or a parity gap so the reviewer flags unintended divergence without looping on approved scope.
- **Payment, quote, restore, or security-sensitive changes**: `SECURITY.md`, `docs/product/deposit-recovery.md`, `docs/product/lightning-address-resolution.md`, `docs/product/confirmation-and-error-consistency.md`, or `docs/product/wallet-restore-redesign.md` as applicable.

## 2. Cashu protocol and CDK correctness

Include these review checks whenever the diff touches ecash, Lightning, on-chain, mints, CDK bindings, persistence, or recovery:

- **Quote lifecycle, reservations, and recovery**:
  - Run CDK recovery before retrying mint/melt issuance; never delete or overwrite an active reservation or force-update a stale quote row.
  - Never present a receive or payment as confirmed before actual ecash issuance or settlement completes.
  - Guard against duplicate issuance, replayed melt/swap retries, and overlapping pending-ecash vs. new-send operations.
- **Proofs, keysets, and deterministic restore**:
  - Preserve proof states (`unspent`/`pending`/`spent`), spent-proof checks, and safe reclaim/cancel behavior without losing funds.
  - Keep NUT-09 seed restore and keyset counter progression intact, including recovery of locally stored accounts for currencies no longer advertised by a mint.
- **Exact fee and currency-unit arithmetic**:
  - Use checked integer arithmetic (no silent overflow/underflow) and exact keyset fee rounding.
  - Never present unknown fees as zero/free; surface a retry or unavailable state.
  - Never mix, sum, or compare balances across distinct currency units (e.g., `sat`, `msat`, `usd`, `eur`) without explicit conversion rules.
- **Mint URL identity and routing**:
  - Preserve URL scheme and path boundaries during normalization.
  - Honor the explicitly requested mint for quotes, receives, on-chain addresses, and requests instead of silently reading a mutable active mint; reject removed/unknown mints.
- **Cashu extensions and transports**:
  - **P2PK (NUT-10/11)**: lock/unlock key validation, witness handling, and spendability checks.
  - **Cashu Requests (NUT-18) & Nostr inbox**: relay subscription lifecycle, delivery recovery, deduplication, and privacy (no mint/sender leakage).
  - **BOLT11 / BOLT12 / on-chain / Lightning address (npub.cash)**: amountless quote recovery, invoice/offer parsing, and mint-capability checks.
  - **NFC contactless & NWC**: spend limits, mint allowlists, session lifecycle/cancellation, and scoped NWC permissions.
- **Privacy and untrusted-mint boundaries**:
  - Assume mints and relays are untrusted; never leak seed material, private keys, unrelated mint URLs, PII, or unredacted tokens in logs, crash reports, or UI diagnostics.

## 3. iOS and Android native wallet standards

- **Platform-native UI only**: native SwiftUI on iOS and native Jetpack Compose on Android (no cross-platform UI frameworks or web-based substitutes).
- **Design and accessibility**: honor Quiet · Precise · Native restraint, tabular non-jumping numeric updates, Dynamic Type / font scaling without truncating money values, VoiceOver / TalkBack labels and announcements, Reduce Motion, and WCAG light/dark contrast.
- **Concurrency and UI state**: cancel superseded async quote/price/network tasks; prevent stale results from overwriting newer user selections; keep UI state mutations main-thread safe (Swift structured concurrency / Kotlin coroutines).
- **Mobile lifecycle and native FFI boundaries**:
  - Survive app backgrounding, foreground resume, sheet dismissal, and Android process death without corrupting in-flight quotes or pending ecash.
  - Drain listeners, quote pollers, and NWC services across wallet create, restore, and delete boundaries.
  - Preserve CDK FFI / SQLite teardown lifetime safety (no native runtime destruction on unsafe callback threads).
  - Protect seed phrases, Keychain / Android Keystore secrets, clipboard handling, and App Lock / biometric overlays (including over presented sheets and app-switcher snapshots).

## 4. Test tiers and sibling skills

- **Match test cost to defect layer**:
  - Prefer fast Swift unit tests and Android JVM unit tests (`android/app/src/test`) for protocol, arithmetic, state-machine, parsing, and ViewModel/service defects.
  - Use XCUITest, Android instrumentation/emulator tests (`android/app/src/androidTest`), or local-mint (`Nutshell` / `CDK`) integration tests only when the defect actually manifests at the UI, lifecycle, Keychain/Keystore, or real-mint boundary.
- **Local-only test rule**: tests must never contact public mints, public Nostr relays, telemetry, or real financial infrastructure.
- **Pair with sibling skills when needed**:
  - For visual layout, animation, or iOS/Android UI parity findings, verify with `$wallet-ui-visual-review` instead of guessing layout behavior from code alone.
  - For multi-step payment, quote-recovery, or mint-interop findings, verify with `$wallet-simulation-testing`.
