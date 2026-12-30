/// What a Cashu Request's fee estimate was worked out for (Android
/// `CashuRequestFeeEstimateKey`).
struct CashuRequestFeeEstimateKey: Equatable {
    let request: String
    let amountSats: UInt64
    let mintURL: String
}

/// The fee of paying a Cashu Request from held ecash, as far as it is known
/// (Android `CashuRequestFeeEstimate`).
enum CashuRequestFeeEstimate: Equatable {
    /// Nothing to estimate: no amount yet, or no held mint pays.
    case unrequested
    case loading(CashuRequestFeeEstimateKey)
    case noFee(CashuRequestFeeEstimateKey)
    case amount(CashuRequestFeeEstimateKey, sats: UInt64)
    case unavailable(CashuRequestFeeEstimateKey)

    /// The mint's answer for `key`: nil when it gave none.
    init(key: CashuRequestFeeEstimateKey, sats: UInt64?) {
        switch sats {
        case nil: self = .unavailable(key)
        case 0: self = .noFee(key)
        case let sats?: self = .amount(key, sats: sats)
        }
    }

    var key: CashuRequestFeeEstimateKey? {
        switch self {
        case .unrequested: nil
        case .loading(let key), .noFee(let key), .amount(let key, _), .unavailable(let key): key
        }
    }

    /// `result` while its request, amount and mint are still the ones being
    /// estimated, else what is shown now. A backstop for the cancellation that
    /// normally stops an older estimate.
    func acceptIfCurrent(_ result: CashuRequestFeeEstimate) -> CashuRequestFeeEstimate {
        guard case .loading(let key) = self, key == result.key else { return self }
        return result
    }
}
