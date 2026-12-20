import Foundation

enum NearbySettlementRoute: Equatable, Sendable {
    case direct
    case foreign
}

enum NearbyReceiveValidationError: Error, LocalizedError, Equatable {
    case emptyValue
    case wrongUnit(expected: String, actual: String)
    case insufficientAmount(required: UInt64, unit: String)
    case mintNotAccepted
    case foreignConversionSatOnly

    var errorDescription: String? {
        switch self {
        case .emptyValue:
            return "The received token has no value."
        case .wrongUnit(let expected, let actual):
            return "Expected \(expected.uppercased()) but received \(actual.uppercased())."
        case .insufficientAmount(let required, let unit):
            return "Expected at least \(required) \(unit)."
        case .mintNotAccepted:
            return "This request only accepts ecash from the selected mint."
        case .foreignConversionSatOnly:
            return "Foreign-mint conversion is currently available for sat requests only."
        }
    }
}

extension CashuRequest {
    /// Mirrors Android `CashuRequest.shouldOfferBitchatReceive()`.
    var shouldOfferBitchatReceive: Bool {
        rail == .ecash || receivedPayments.isEmpty
    }
}

enum BitchatReceiveTerms {
    static func normalizeMint(_ url: String) -> String {
        MintURLIdentity.normalized(url)
    }

    static func validate(
        request: CashuRequest,
        sourceMint: String,
        tokenUnit: String,
        grossAmount: UInt64,
        settlementMint: String
    ) throws -> NearbySettlementRoute {
        guard grossAmount > 0 else {
            throw NearbyReceiveValidationError.emptyValue
        }
        guard tokenUnit.caseInsensitiveCompare(request.unit) == .orderedSame else {
            throw NearbyReceiveValidationError.wrongUnit(expected: request.unit, actual: tokenUnit)
        }
        if let required = request.amount, required > 0, grossAmount < required {
            throw NearbyReceiveValidationError.insufficientAmount(required: required, unit: request.unit)
        }
        let source = normalizeMint(sourceMint)
        let target = normalizeMint(settlementMint)
        let allowed = request.mints.map(normalizeMint)
        if !allowed.isEmpty {
            guard allowed.contains(source) else {
                throw NearbyReceiveValidationError.mintNotAccepted
            }
            return .direct
        }
        if source == target {
            return .direct
        }
        guard tokenUnit.caseInsensitiveCompare("sat") == .orderedSame else {
            throw NearbyReceiveValidationError.foreignConversionSatOnly
        }
        return .foreign
    }
}
