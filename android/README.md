# Cashu Wallet Android

This folder is the Kotlin/Android rewrite of the Swift Cashu Wallet app.

## Implementation State

The Android app is a native Jetpack Compose implementation. Its packages, under `com.cashu.me`:

- `App` — the application, `MainActivity` and the objects built at launch
- `wallet` — the wallet manager and everything that moves money; `cdk` — the gateway to the CDK wallet
- `requests`, `quotes`, `mints`, `history` — what a scan or paste holds, the state of a payment, choosing a mint, past activity
- `nostr`, `nfc`, `nearby` — the ways a payment travels
- `rails` — where a payment comes from and goes to: ecash at a mint (`rails.cashu`), the wallet's own on-chain
  Savings (`rails.onchain`, the only code that imports BDK), and the router that picks between them
- `storage`, `security`, `settings`, `format`, `diagnostics` — stored data, seed phrase and app lock, preferences, amounts and dates, logs and crash reports
- `model` — data types used by all of the above
- `ui` — every screen, by feature, with shared views in `ui.components`, tokens in `ui.theme` and routes in `ui.navigation`

A file's folder is always its package. Code outside `ui` and `App` does not import Compose or anything from `ui`.
`App.MainActivity` and `Core.NfcReceive.CashuNfcHostApduService` keep their names, capitals included: Android remembers
an app's components by name, for home-screen shortcuts and for the tap-to-pay service. Because of them, no package may be
called `app` or `core`; the two spellings would share a folder on a Mac.

Implemented runtime coverage includes:

- CDK-backed wallet creation, restore, delete, mint management, mint quotes, melts, token send/receive, transaction loading, and payment request handling.
- Android Keystore-backed secure storage, DataStore-backed app settings, wallet-scoped reset boundaries, and CDK database migration/recovery helpers.
- Compose flows for onboarding, wallet home, history, mints, receive, send/pay, scanner, contactless NFC, and settings.
- Android manifest permissions for internet, camera, NFC, vibration, optional hardware features, backup exclusions, and `cashu:` deep links.
- Product/design parity tokens from `../docs/product/PRODUCT.md`, `../docs/product/DESIGN.md`, `../docs/product/DESIGN.json`, and the button prompt files through `CashuTheme`, shared action buttons, quiet cards, semantic state colors, and amount display controls.

## Build

For a paid deposit whose quote key was lost, use **Settings → Backup & Restore →
Recover a deposit**. See the [deposit recovery guide](../docs/product/deposit-recovery.md)
for requirements and supported payment methods.

Use JDK 17 and a local Android SDK:

```sh
cd android
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
export PATH="$JAVA_HOME/bin:$PATH"
export ANDROID_HOME="$HOME/Library/Android/sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
./gradlew --no-daemon :app:assembleDebug
```

Useful verification targets:

```sh
./gradlew --no-daemon :app:testDebugUnitTest
./gradlew --no-daemon :app:lintDebug
./gradlew --no-daemon :app:assembleRelease
```

For emulator UI journeys, deterministic fixtures, local-mint tests, screenshot
goldens, and CI tiers, see [`../docs/android/TESTING.md`](../docs/android/TESTING.md).

The CDK dependency is managed by Gradle as `org.cashudevkit:cdk-kotlin` in `gradle/libs.versions.toml`.
