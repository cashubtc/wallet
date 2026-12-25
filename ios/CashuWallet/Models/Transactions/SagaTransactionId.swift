import Foundation

/// CDK derives the transaction id of a saga-managed operation from the
/// operation (UUID) id: the id's dash-free ASCII form becomes the 32 id bytes,
/// which the FFI then hex-encodes. Reproduced locally because the FFI helper
/// (`TransactionId.from_saga_id`) is not exported to the bindings.
enum SagaTransactionId {
    /// Operation (saga) UUID string → CDK transaction id hex.
    static func transactionIdHex(operationId: String) -> String? {
        let simple = operationId.lowercased().replacingOccurrences(of: "-", with: "")
        guard simple.count == 32, simple.allSatisfy({ $0.isHexDigit }) else { return nil }
        return Data(simple.utf8).hexEncodedString
    }

    /// CDK transaction id hex → operation (saga) UUID string, as accepted by
    /// `checkSendStatus` / `revokeSend` (UUID parsing tolerates the simple form).
    static func operationId(fromTransactionIdHex txId: String) -> String? {
        guard let bytes = Data(hexString: txId), bytes.count == 32 else { return nil }
        let simple = String(decoding: bytes, as: UTF8.self)
        guard simple.count == 32, simple.allSatisfy({ $0.isHexDigit }) else { return nil }
        return simple
    }
}
