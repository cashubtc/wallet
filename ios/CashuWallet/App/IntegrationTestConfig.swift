#if DEBUG
import Foundation

/// Configuration for integration testing mode, detected via environment
/// variables the UI tests and capture tools set at launch.
///
/// Debug builds only. Production code asks `AppRuntime` instead; debug-only
/// code reads this through `AppRuntime.current.test`.
struct IntegrationTestConfig: Sendable {
    private let environment: [String: String]

    init(environment: [String: String]) {
        self.environment = environment
    }

    /// Whether we're running in integration test mode
    var isEnabled: Bool {
        environment["CI_INTEGRATION_TEST"] == "1"
    }

    /// Whether to reset wallet state for fresh test runs
    var shouldResetWallet: Bool {
        isEnabled && environment["RESET_WALLET"] == "1"
    }

    /// Explicit live-payment tests retain real recovery and local relay listeners.
    var usesLivePayments: Bool {
        isEnabled && environment["UITEST_LIVE_PAYMENTS"] == "1"
    }

    var localPaymentTestRelay: String? {
        guard usesLivePayments,
              let value = environment["UITEST_PAYMENT_RELAY"],
              let url = URL(string: value), url.scheme == "ws",
              ["localhost", "127.0.0.1"].contains(url.host ?? "") else { return nil }
        return value
    }

    var shouldDisableAnimations: Bool {
        environment["UITEST_DISABLE_ANIMATIONS"] == "1"
    }

    /// `ASCII_FIELD_STATIC_TIME=2.5` freezes the onboarding field at that moment
    /// (the docs/screenshots strips).
    var asciiFieldStaticTime: Double? {
        environment["ASCII_FIELD_STATIC_TIME"].flatMap(Double.init)
    }

    /// Whether UI tests should skip onboarding and start from a deterministic
    /// empty wallet. This keeps feature tests fast while the onboarding tests
    /// still exercise the real setup flow.
    var shouldSeedWallet: Bool {
        environment["UITEST_SEED_WALLET"] == "1"
    }

    /// Whether the seeded UI-test wallet should include a placeholder active
    /// mint. This avoids live network setup for tests that only need receive UI.
    var shouldSeedMint: Bool {
        environment["UITEST_SEED_MINT"] == "1"
    }

    /// Deterministic test-only mnemonic. Never use this wallet for real funds.
    var seedMnemonic: String {
        environment["UITEST_SEED_MNEMONIC"]
            ?? "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
    }

    /// Falls back to the Nutshell mint URL (typically http://localhost:3338).
    var seedMintURL: String? {
        environment["UITEST_SEED_MINT_URL"] ?? environment["NUTSHELL_MINT_URL"]
    }

    /// The seeded placeholder mint also advertises on-chain minting and
    /// melting, so a Bitcoin address can go either way (Private switch).
    var shouldSeedOnchainMint: Bool {
        environment["UITEST_SEED_MINT_ONCHAIN"] == "1"
    }

    /// The on-chain rail runs on an in-memory wallet holding this many
    /// confirmed sats, with no BDK and no chain server. Pair it with
    /// `-onchainDebugForceNetwork signet` to make the rail available without
    /// an on-chain mint.
    var fakeOnchainBalanceSat: UInt64? {
        guard isEnabled, let raw = environment["UITEST_FAKE_ONCHAIN_SAT"] else { return nil }
        return UInt64(raw)
    }

    /// The mint hands out this on-chain deposit address without being asked,
    /// so Receive can show the mint's address next to the wallet's own
    /// (Private switch) with no live mint.
    var fakeMintDepositAddress: String? {
        guard isEnabled else { return nil }
        return environment["UITEST_FAKE_MINT_DEPOSIT_ADDRESS"]
    }

    /// Savings starts off in UI tests, so they never reach a real chain
    /// server; a test opts in with `UITEST_SAVINGS_DEFAULT_ON=1`.
    var savingsOnByDefault: Bool {
        environment["UITEST_SAVINGS_DEFAULT_ON"] == "1"
    }

    /// Inactive mints added after the seeded one.
    var seedExtraMintURLs: [String] {
        environment["UITEST_SEED_EXTRA_MINT_URLS"]?
            .split(separator: ",").map(String.init) ?? []
    }

    /// The result device authentication reports instead of asking the system.
    var authenticationOutcome: String? {
        isEnabled ? environment["UITEST_AUTHENTICATION"] : nil
    }

    /// Replaces the app root with the debug component catalog. Used to capture
    /// every inline-error variant for cross-platform comparison.
    ///
    /// The value names the page — `matrix` (the shared contract) or `variants`
    /// (the hand-rolled facsimiles) — matching the two Android catalog previews
    /// so the platforms pair up one screenshot at a time. Anything else falls
    /// back to `matrix`.
    var componentCatalogPage: String? {
        environment["SHOW_COMPONENT_CATALOG"]
            .flatMap { $0.isEmpty ? nil : $0 }
    }

    var shouldShowComponentCatalog: Bool {
        componentCatalogPage != nil
    }

    // Variants of the catalog's activity page.

    var showsDetailsUpdates: Bool {
        environment["UITEST_DETAILS_UPDATES"] == "1"
    }

    var showsReceiveQuote: Bool {
        environment["UITEST_RECEIVE_QUOTE"] == "1"
    }

    var allowsRequestCurrencyEdits: Bool {
        environment["UITEST_REQUEST_CURRENCY_EDITS"] == "1"
    }
}
#endif
