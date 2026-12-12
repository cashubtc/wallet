import SwiftUI
import UIKit

/// Holds a UIKit background-task assertion across an async wallet-DB write so iOS grants a
/// short grace window to finish instead of suspending the app mid-write. A SQLite lock held
/// across suspension is the classic trigger for a `0xdead10cc` termination (which testers
/// experience as a crash). The assertion is always ended via `defer`, including on throw.
@MainActor
func withBackgroundWriteAssertion<T>(
    _ name: String,
    _ work: () async throws -> T
) async rethrows -> T {
    let app = UIApplication.shared
    var taskId: UIBackgroundTaskIdentifier = .invalid
    taskId = app.beginBackgroundTask(withName: name) {
        if taskId != .invalid {
            app.endBackgroundTask(taskId)
            taskId = .invalid
        }
    }
    defer {
        if taskId != .invalid {
            app.endBackgroundTask(taskId)
            taskId = .invalid
        }
    }
    return try await work()
}

/// Tracks whether the app actually entered `.background` before becoming
/// `.active`, so transient `.active -> .inactive -> .active` interruptions
/// (Face ID, Share Sheet, Control Center, Core NFC) do not restart services or
/// fire foreground network bursts.
struct SceneForegroundResumeGate {
    private(set) var needsForegroundResume = false

    mutating func handleTransition(from oldPhase: ScenePhase, to newPhase: ScenePhase) -> Bool {
        switch newPhase {
        case .background:
            needsForegroundResume = true
            return false
        case .active:
            let shouldResume = needsForegroundResume || oldPhase == .background
            needsForegroundResume = false
            return shouldResume
        case .inactive:
            if oldPhase == .background {
                needsForegroundResume = true
            }
            return false
        @unknown default:
            return false
        }
    }
}

@main
struct CashuWalletApp: App {
    @StateObject private var walletManager: WalletManager
    @StateObject private var navigationManager: NavigationManager
    @StateObject private var appLockManager: AppLockManager
    @Environment(\.scenePhase) private var scenePhase
    @State private var foregroundResumeGate = SceneForegroundResumeGate()
    @State private var foregroundResumeTask: Task<Void, Never>?

    init() {
        // Repair stdout/stderr before anything can touch the CDK FFI, so a broken
        // stderr can't turn a Rust log write into a bogus "failed printing to stderr"
        // panic that masks the real error. See AppLogger for the full rationale.
        AppLogger.redirectStandardStreamsIfNeeded()
        if IntegrationTestConfig.shouldDisableAnimations {
            UIView.setAnimationsEnabled(false)
        }
        #if DEBUG
        // A fresh UI-test wallet starts with visible balances and sat entry,
        // even if an earlier test cached a fiat price. Reset before settings
        // or the lock manager is created; persistence relaunches omit
        // RESET_WALLET and keep the saved settings.
        if IntegrationTestConfig.isEnabled && IntegrationTestConfig.shouldResetWallet {
            SettingsStore.shared.appLockEnabled = false
            SettingsStore.shared.hideBalances = false
            SettingsStore.shared.amountDisplayPrimary = AmountDisplayPrimary.sats.rawValue
        }
        #endif
        _walletManager = StateObject(wrappedValue: WalletManager())
        _navigationManager = StateObject(wrappedValue: NavigationManager())
        _appLockManager = StateObject(wrappedValue: AppLockManager.shared)
    }

    var body: some Scene {
        WindowGroup {
            #if DEBUG
            if IntegrationTestConfig.shouldShowComponentCatalog {
                ComponentCatalogView(
                    page: .init(rawValue: IntegrationTestConfig.componentCatalogPage)
                )
                .environmentObject(walletManager)
            } else {
                root
            }
            #else
            root
            #endif
        }
    }

    /// The real app root. Extracted so the debug catalog can stand in for it
    /// without branching inside `some Scene`, where the opaque type won't unify.
    @ViewBuilder
    private var root: some View {
            ZStack {
                ContentView()
                    .environmentObject(walletManager)
                    .environmentObject(navigationManager)
                    .environmentObject(appLockManager)
                    .task {
                        if !IntegrationTestConfig.shouldUseDeterministicUIRuntime {
                            SentryService.initialize()
                        }
                        await walletManager.initialize()
                        BitchatPaymentCoordinator.shared.attach(walletManager: walletManager)
                        // Start price refresh deterministically on cold launch
                        // once initial wallet state is loaded; scenePhase
                        // resume is gated on returning from background.
                        _ = SettingsManager.shared
                        if scenePhase != .background,
                           !IntegrationTestConfig.isEnabled,
                           PriceService.shared.isEnabled {
                            PriceService.shared.startAutoRefresh()
                        }
                        guard IntegrationTestConfig.shouldRunPaymentServices else { return }
                        CashuRequestListener.shared.attach(walletManager: walletManager)
                        CashuRequestListener.shared.requestStart()
                        if SettingsManager.shared.checkSentTokens {
                            await walletManager.checkAllPendingTokens()
                        }
                    }
                    .task(id: walletManager.canReceiveBitcoin) {
                        if scenePhase != .background { await walletManager.syncBitcoinWallet() }
                    }
                    .onOpenURL { url in
                        navigationManager.handleDeepLink(url: url)
                    }

            }
            .background { AppLockWindowBridge(manager: appLockManager).frame(width: 0, height: 0) }
            .transaction { transaction in
                if IntegrationTestConfig.shouldDisableAnimations {
                    transaction.disablesAnimations = true
                }
            }
            .onChange(of: scenePhase) { oldPhase, newPhase in
                guard IntegrationTestConfig.shouldRunPaymentServices else { return }
                let shouldResumeFromBackground = foregroundResumeGate.handleTransition(
                    from: oldPhase,
                    to: newPhase
                )
                switch newPhase {
                case .active:
                    guard shouldResumeFromBackground else { break }
                    CashuRequestListener.shared.requestStart()
                    // Sequence passive foreground sweeps in a single Task so
                    // performIfIdle calls do not race and drop each other.
                    foregroundResumeTask?.cancel()
                    foregroundResumeTask = Task {
                        async let bitcoinSync: Void = walletManager.syncBitcoinWallet()
                        await walletManager.syncPendingMintQuotesIfStale()
                        guard !Task.isCancelled else { return }
                        await walletManager.syncPendingMeltQuotes()
                        guard !Task.isCancelled else { return }
                        if SettingsManager.shared.checkSentTokens {
                            await walletManager.checkAllPendingTokens()
                        }
                        guard !Task.isCancelled else { return }
                        if walletManager.isRuntimeReady {
                            await NWCManager.shared.startIfEnabled()
                        }
                        await bitcoinSync
                    }
                    // Recover enabled services and re-arm polling after backgrounding.
                    if !IntegrationTestConfig.isEnabled {
                        Task { await NPCService.shared.initializeIfEnabled() }
                    }
                    if !IntegrationTestConfig.isEnabled && PriceService.shared.isEnabled {
                        PriceService.shared.startAutoRefresh()
                    }
                    walletManager.startPendingQuoteForegroundPolling()
                case .inactive:
                    break
                case .background:
                    foregroundResumeTask?.cancel()
                    foregroundResumeTask = nil
                    CashuRequestListener.shared.requestStop()
                    // Quiesce the timers so no fresh mint network + wallet-DB write kicks
                    // off during the brief background-transition window before suspension.
                    NPCService.shared.stopBackgroundRefresh()
                    PriceService.shared.stopAutoRefresh()
                    walletManager.stopPendingQuoteForegroundPolling()
                @unknown default:
                    break
                }
            }
    }
}
