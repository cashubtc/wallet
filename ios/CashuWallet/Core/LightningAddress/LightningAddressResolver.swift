import Cdk
import Foundation

enum LightningAddressResolver {
    /// Preserve LNURL-first behavior independently of the mint's BOLT12 support.
    static func quote<T>(
        lnurl: () async throws -> T,
        bip353: () async throws -> T
    ) async throws -> T {
        do { return try await lnurl() }
        catch {
            guard case FfiError.Cdk = error,
                  error.walletFailureKind == .lightningAddressNotFound else { throw error }
            return try await bip353()
        }
    }

    static func isRecipientError(_ error: Error) -> Bool {
        guard case FfiError.Cdk = error else { return false }
        switch error.walletFailureKind {
        case .lightningAddressNotFound, .lightningAddressServiceFailed, .invalidLightningAddress: return true
        default: return false
        }
    }
}
