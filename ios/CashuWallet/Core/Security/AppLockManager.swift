import LocalAuthentication
import SwiftUI

/// Owns the biometric/passcode app-lock gate. A UI gate only — it never touches
/// the Keychain or token storage, so funds can't be bricked by a failed unlock.
@MainActor
final class AppLockManager: ObservableObject {
    static let shared = AppLockManager()

    /// Drives the full-screen lock gate.
    @Published private(set) var isLocked: Bool
    /// True while a biometric/passcode evaluation is in flight.
    @Published private(set) var isAuthenticating = false
    /// Drives the app-switcher privacy cover, independent of `isLocked`.
    @Published private(set) var isObscured = false

    /// Wall-clock time the app last resigned active; consumed on return.
    private var backgroundedAt: Date?
    /// Quick app-switches shorter than this don't re-lock.
    private let gracePeriod: TimeInterval = 30

    private let enabled: @MainActor () -> Bool
    private let now: () -> Date
    private let evaluation: ((String) async -> Bool)?
    private var isEnabled: Bool { enabled() }

    init(
        enabled: @escaping @MainActor () -> Bool = { SettingsManager.shared.appLockEnabled },
        available: @escaping @MainActor () -> Bool = { AppLockManager.canEvaluate() },
        now: @escaping () -> Date = Date.init,
        evaluation: ((String) async -> Bool)? = nil
    ) {
        self.enabled = enabled
        self.now = now
        self.evaluation = evaluation
        isLocked = enabled() && available()
    }

    /// Whether `deviceOwnerAuthentication` (biometrics OR passcode) is available.
    /// False only when no device passcode is set at all.
    static func canEvaluate() -> Bool {
        #if DEBUG
        if let outcome = authenticationFixture {
            return outcome != "unavailable"
        }
        #endif
        var error: NSError?
        let ok = LAContext().canEvaluatePolicy(.deviceOwnerAuthentication, error: &error)
        if !ok {
            AppLogger.security.warning("App lock unavailable: \(error?.localizedDescription ?? "unknown")")
        }
        return ok
    }

    /// Runs one biometric/passcode evaluation. Returns `true` on success.
    @discardableResult
    func authenticate(reason: String = "Unlock your wallet") async -> Bool {
        await authenticate(reason: reason, succeedWhenUnavailable: true)
    }

    /// Enabling a lock must require a successful device-owner challenge.
    /// Runtime unlocking may still recover when device authentication disappears.
    func authenticateForAppLockEnablement() async -> Bool {
        await authenticate(reason: "Confirm to enable App Lock", succeedWhenUnavailable: false)
    }

    func authenticateContactless(reason: String) async -> Bool {
        await authenticate(reason: reason, succeedWhenUnavailable: false)
    }

    #if DEBUG
    private static var authenticationFixture: String? {
        AppRuntime.current.test.authenticationOutcome
    }
    #endif

    private func authenticate(reason: String, succeedWhenUnavailable: Bool) async -> Bool {
        guard !isAuthenticating else { return false }
        isAuthenticating = true
        defer { isAuthenticating = false }

        if let evaluation {
            let success = await evaluation(reason)
            if success { unlock() }
            return success
        }

        #if DEBUG
        if let outcome = Self.authenticationFixture {
            let success = outcome == "allow" || (outcome == "unavailable" && succeedWhenUnavailable)
            if success { unlock() }
            return success
        }
        #endif

        // A fresh context per evaluation is mandatory: reusing one short-circuits
        // auth and caches stale enrollment / biometryType.
        let context = LAContext()
        context.localizedFallbackTitle = ""

        var policyError: NSError?
        guard context.canEvaluatePolicy(.deviceOwnerAuthentication, error: &policyError) else {
            // Runtime recovery can allow access without a passcode, but a new
            // App Lock must never be enabled without a successful challenge.
            AppLogger.security.warning("Device-owner authentication unavailable: \(policyError?.localizedDescription ?? "unknown")")
            if succeedWhenUnavailable { unlock() }
            return succeedWhenUnavailable
        }

        do {
            let success = try await context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason)
            if success { unlock() }
            return success
        } catch {
            // User cancelled / failed → stay locked; the lock view offers a retry.
            AppLogger.security.info("Authentication not completed")
            return false
        }
    }

    private func unlock() {
        isLocked = false
        isObscured = false
        backgroundedAt = nil
    }

    // MARK: Scene phase

    /// Call on `.inactive` and `.background`. Raises the privacy cover and starts
    /// the grace clock. Ignored while we're driving our own auth sheet.
    func appResignedActive() {
        guard isEnabled, !isAuthenticating else { return }
        if backgroundedAt == nil { backgroundedAt = now() }
        isObscured = true
    }

    /// Call on `.active`. Locks if the grace window elapsed; otherwise drops the
    /// cover. Ignored while our own auth sheet is up (it also cycles scene phase).
    func appBecameActive() {
        guard isEnabled, !isAuthenticating else { return }
        if isLocked { isObscured = true; return }

        if let backgroundedAt, now().timeIntervalSince(backgroundedAt) >= gracePeriod {
            isLocked = true
            isObscured = true
        } else {
            isObscured = false
        }
        backgroundedAt = nil
    }

    /// Called when the Settings toggle flips. Disabling clears any active gate.
    func setEnabled(_ enabled: Bool) {
        if !enabled { unlock() }
    }
}
