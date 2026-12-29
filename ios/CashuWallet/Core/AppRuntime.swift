import Foundation

/// How this process runs, decided once at app start and fixed until it exits.
///
/// Every value defaults to production. Only debug builds can start with
/// anything else, from the launch's `IntegrationTestConfig`.
struct AppRuntime: Sendable {
    #if DEBUG
    static let current = AppRuntime(
        testLaunch: IntegrationTestConfig(environment: ProcessInfo.processInfo.environment)
    )
    #else
    static let current = AppRuntime()
    #endif

    private(set) var animationsEnabled = true

    /// Payment recovery, quote polling and the payment request listener.
    private(set) var runsPaymentServices = true

    /// Network services outside the payment flow: telemetry, prices, the
    /// Lightning address service and iCloud backup.
    private(set) var usesExternalServices = true

    /// Freezes the onboarding character field at one moment, for screenshots.
    private(set) var asciiFieldStaticTime: Double?

    #if DEBUG
    /// What a test asked of this launch. Read it only from debug-only code.
    private(set) var test = IntegrationTestConfig(environment: [:])
    #endif
}

#if DEBUG
extension AppRuntime {
    /// UI tests need a quiescent process: monitoring, relay listeners,
    /// foreground reconciliation and animations make XCTest wait for unrelated
    /// work and depend on external networks. Live-payment tests keep the real
    /// recovery and listeners, independently of animations and telemetry.
    init(testLaunch test: IntegrationTestConfig) {
        self.init()
        self.test = test
        animationsEnabled = !test.shouldDisableAnimations
        runsPaymentServices = !test.isEnabled || test.usesLivePayments
        usesExternalServices = !test.isEnabled
        asciiFieldStaticTime = test.asciiFieldStaticTime
    }
}
#endif
