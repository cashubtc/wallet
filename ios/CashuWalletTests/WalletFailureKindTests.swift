import XCTest
import Cdk
@testable import CashuWallet

/// What the wallet does about a failure, and what it tells the user, for the
/// texts CDK and mints are known to report. `WalletFailureKindTest` on Android
/// holds the same table.
///
/// Three of these decisions move or strand funds: `quoteAlreadyIssued` marks a
/// paid quote as minted, `insufficientBalance` picks another way to fund a
/// payment, and a corrupt database is moved aside.
@MainActor
final class WalletFailureKindTests: XCTestCase {
    private enum Decision {
        case quoteAlreadyIssued, insufficientBalance, outputsAlreadySigned
        case lightningAddressNotFound, lightningAddressServiceFailed, invalidLightningAddress
        case mintBackupNotFound, databaseCorrupt
    }

    /// The decision is nil when the text changes nothing but the message. The
    /// message is nil when the reported text is shown as it is.
    private static let reported: [(code: UInt32, text: String, decision: Decision?, message: WalletMessage?)] = [
        // What CDK 0.18.3 reports, with the code it always pairs with the text.
        (20002, "Quote already issued", .quoteAlreadyIssued, .error("Ecash has already been issued for this quote.").terminal()),
        (11001, "Token Already Spent", nil, .error("This token was already redeemed.").terminal()),
        (11003, "Blinded Message is already signed", .outputsAlreadySigned, .error("The wallet fell out of sync with this mint. Tap Try Again to resync and receive.")),
        (11008, "Duplicate outputs", .outputsAlreadySigned, .error("The wallet fell out of sync with this mint. Tap Try Again to resync and receive.")),
        (11005, "Insufficient funds", .insufficientBalance, .error("Not enough balance.")),
        (11005, "Inputs: 0, Outputs: 0, expected_fee: 0. Transaction inputs should equal outputs less fee", nil, nil),
        (11005, "Split Values must be less then or equal to amount", nil, nil),
        (11005, "Cannot issue more than amount paid", nil, nil),
        (11007, "Duplicate Inputs", nil, nil),
        (11002, "Token Pending", nil, nil),
        (11006, "Amount must be between `0` and `0` is `0`", nil, .caution("This amount is outside the mint's limits. Try a different amount.")),
        (11011, "Amount Less Invoice is not allowed", nil, .caution("This mint can't pay invoices without an amount. Choose another mint.")),
        (11011, "Invoice Amount undefined", nil, .caution("This invoice doesn't set an amount. Ask the sender for one with the amount set.")),
        (11012, "Incorrect quote amount", nil, .error("The mint declined the payment amount. Try again or use another mint.")),
        (11013, "Unit unsupported", nil, .caution("This mint doesn't support that unit. Choose another mint.")),
        (10001, "Could not verify DLEQ proof", nil, .error("This token could not be verified. Ask the sender for a new token.")),
        (12001, "Unknown Keyset", nil, .error("This token uses a keyset this mint doesn't recognize. Add the matching mint and try again.")),
        (12001, "Keyset id not known: `009a1f293253e41e`", nil, .error("This token uses a keyset this mint doesn't recognize. Add the matching mint and try again.")),
        (12001, "No Key for Amount", nil, .error("This mint can't issue ecash for that amount right now. Try another mint.")),
        (12002, "Inactive Keyset", nil, .error("This mint no longer accepts this token's keyset.")),
        (12002, "No active keyset", nil, .error("This mint can't issue ecash for that amount right now. Try another mint.")),
        (20001, "Quote not paid", nil, .error("The invoice has not been paid yet.")),
        (20003, "Minting is disabled", nil, .caution("This mint has paused deposits. Choose another mint.")),
        (20003, "Melting is disabled", nil, .caution("This mint has paused payments. Choose another mint.")),
        (20004, "Payment failed", nil, .error("The payment failed. Try again or use another mint.")),
        (20005, "Quote pending", nil, .error("The payment is still pending. Try again shortly.")),
        (20005, "Payment pending", nil, .error("The payment is still pending. Try again shortly.")),
        (20006, "Invoice already paid.", nil, .error("This invoice has already been paid.").terminal()),
        (20006, "Quote is already paid", nil, .error("This invoice has already been paid.").terminal()),
        (20007, "Expired quote: Expired: `0`, Time: `0`", nil, .error("This quote has expired. Create a new request.")),
        (30001, "Clear Auth Required", nil, .error("This mint requires authentication before this action.")),
        (30002, "Clear Auth Failed", nil, .error("Mint authentication failed. Check your mint credentials.")),
        (31001, "Blind Auth Required", nil, .error("This mint requires blind authentication before this action.")),
        (31002, "Blind Auth Failed", nil, .error("Blind authentication failed. Check the mint and try again.")),
        (50000, "Unknown quote", nil, nil),
        (50000, "Max fee exceeded", nil, .caution("The fee is higher than this wallet allows. Lower the amount or try another mint.")),
        (50000, "Invalid payment method", nil, .caution("This mint doesn't support that payment method. Choose another mint.")),
        (50000, "Amountless invoices are not supported for unit `sat` and method `bolt11`", nil, .caution("This mint can't pay invoices without an amount. Choose another mint.")),
        (50000, "Could not parse bolt12", nil, .error("That payment request isn't valid. Check it and try again.")),
        (50000, "Invalid payment request", nil, .error("That payment request isn't valid. Check it and try again.")),
        (50000, "Operation timeout", nil, .error("The mint took too long to respond. Check your connection and try again.")),
        (50000, "Http transport error None: connection refused", nil, .error("Couldn't reach the mint. Check your connection and try again.")),
        (50000, "Http transport error Some(404): Not Found", nil, .error("Couldn't reach the mint. Check your connection and try again.")),
        (50000, "`No backup event found`", .mintBackupNotFound, nil),
        // The recipient's address service, reported before any mint is involved.
        (50000, "Failed to request invoice from Lightning address service: Failed to fetch pay request data: Http transport error Some(404): Not Found", .lightningAddressNotFound, .error("The recipient’s Lightning address service is unavailable (HTTP 404). Try again later.")),
        (50000, "Failed to request invoice from Lightning address service: Failed to fetch pay request data: Http transport error Some(410): Gone", .lightningAddressNotFound, .error("The recipient’s Lightning address service is unavailable (HTTP 410). Try again later.")),
        (50000, "Failed to request invoice from Lightning address service: Failed to fetch pay request data: Http transport error Some(502): Bad Gateway", .lightningAddressServiceFailed, .error("The recipient’s Lightning address service is unavailable (HTTP 502). Try again later.")),
        (50000, "Failed to request invoice from Lightning address service: Http transport error Some(404): callback missing", .lightningAddressServiceFailed, .error("The recipient’s Lightning address service is unavailable (HTTP 404). Try again later.")),
        (50000, "Failed to request invoice from Lightning address service: insufficient funds", .lightningAddressServiceFailed, .error("Couldn't get an invoice from the recipient’s Lightning address service. Check the address or try again later.")),
        (50000, "Failed to parse Lightning address: missing domain", .invalidLightningAddress, .error("That Lightning address does not look valid. Check it and try again.")),
        (50000, "Failed to resolve BIP353 address: DNS timeout", nil, .error("Couldn't resolve the recipient’s BIP-353 address. Check the address or try again later.")),
        (50000, "No BOLT12 offer found in BIP353 payment instructions", nil, .error("Couldn't resolve the recipient’s BIP-353 address. Check the address or try again later.")),
        // Mints whose own code CDK does not know: it reports 50000 and wraps the mint's words.
        (50000, "Unknown error response: `code: 0, detail: tokens already issued for this quote`", .quoteAlreadyIssued, .error("Ecash has already been issued for this quote.").terminal()),
        (50000, "Unknown error response: `code: 11000, detail: quote already minted`", .quoteAlreadyIssued, .error("Ecash has already been issued for this quote.").terminal()),
        (50000, "Unknown error response: `code: 10002, detail: Blinded Message is already signed`", .outputsAlreadySigned, .error("The wallet fell out of sync with this mint. Tap Try Again to resync and receive.")),
        (50000, "Unknown error response: `code: 20000, detail: Lightning payment failed: insufficient balance`", nil, .error("The payment failed. Try again or use another mint.")),
        (50000, "Unknown error response: `code: 0, detail: quote not found`", nil, .error("The mint could not find that quote. Create a new request and try again.")),
        // Issued and not issued read alike, and only the first may mark a quote as minted.
        (50000, "Quote is issued", .quoteAlreadyIssued, .error("Ecash has already been issued for this quote.").terminal()),
        (50000, "mint quote 1f0a state=ISSUED", .quoteAlreadyIssued, nil),
        (50000, "Mint quote is already being minted.", nil, .error("This payment is already being claimed. Give it a moment and refresh.")),
        (50000, "Quote is not issued", nil, nil),
        (50000, "Quote is unissued", nil, nil),
        (50000, "Quote already issued, but not yet signed", nil, .error("Ecash has already been issued for this quote.").terminal()),
        // Not about the balance, but read as such today.
        (50000, "Insufficient blind auth tokens, must reauth", .insufficientBalance, .error("Not enough balance.")),
        // Other wordings the wallet recognises.
        (50000, "not enough proofs", .insufficientBalance, .error("Not enough balance.")),
        (50000, "no spendable proofs", .insufficientBalance, .error("Not enough balance.")),
        (50000, "No available proofs", .insufficientBalance, .error("Not enough balance.")),
        (50000, "balance too low", .insufficientBalance, .error("Not enough balance.")),
        (50000, "outputs already signed", .outputsAlreadySigned, .error("The wallet fell out of sync with this mint. Tap Try Again to resync and receive.")),
        (50000, "Transaction unbalanced", nil, .error("The wallet and mint disagreed on the fee. Try again or use another mint.")),
        (50000, "Inputs: `0`, Outputs: `0`, Expected Fee: `0`", nil, .error("The wallet and mint disagreed on the fee. Try again or use another mint.")),
        (50000, "Mint has not credited this on-chain quote yet (amount_paid=0, amount_issued=0).", nil, .error("The mint has not credited this on-chain payment yet. Try again shortly.")),
        (50000, "proof already used", nil, .error("This token was already redeemed.").terminal()),
        (50000, "token not verified", nil, .error("This token could not be verified. Ask the sender for a new token.")),
        (50000, "No on-chain melt fee options", nil, .caution("This mint can't quote an on-chain payment right now. Try another mint.")),
        (50000, "database is locked", nil, .error("The wallet database could not be opened. Restart the app and try again.")),
        (50000, "file is corrupt", nil, .error("The wallet database could not be opened. Restart the app and try again.")),
    ]

    private struct OpaqueError: Error, CustomStringConvertible {
        let description: String
    }

    private func decisions(for error: Error) -> [Decision] {
        var decisions: [Decision] = []
        if error.walletFailureKind == .quoteAlreadyIssued { decisions.append(.quoteAlreadyIssued) }
        if error.isInsufficientBalanceError { decisions.append(.insufficientBalance) }
        if error.walletFailureKind == .outputsAlreadySigned { decisions.append(.outputsAlreadySigned) }
        if LightningAddressResolver.isRecipientError(error) {
            decisions.append(
                error.walletFailureKind == .lightningAddressNotFound ? .lightningAddressNotFound
                    : error.walletFailureKind == .invalidLightningAddress ? .invalidLightningAddress
                    : .lightningAddressServiceFailed
            )
        }
        if error is FfiError, error.walletFailureKind == .mintBackupNotFound { decisions.append(.mintBackupNotFound) }
        if WalletFailureClassifier.databaseOpenKind(of: error) == .databaseCorrupt { decisions.append(.databaseCorrupt) }
        return decisions
    }

    private func assertMessage(
        _ error: Error, _ expected: WalletMessage?, reported text: String, file: StaticString = #filePath, line: UInt = #line
    ) {
        let message = error.walletMessage
        let expected = expected ?? .error(text)
        XCTAssertEqual(message.text, expected.text, "\(error)", file: file, line: line)
        XCTAssertEqual(message.severity, expected.severity, "\(error)", file: file, line: line)
        XCTAssertEqual(message.recoverability, expected.recoverability, "\(error)", file: file, line: line)
    }

    func testReportedByTheBinding() {
        for row in Self.reported {
            // CDK reports 50000 for a code it does not know, so no decision may
            // rest on the code alone.
            for code in [row.code, 50000] {
                let error = FfiError.Cdk(code: code, errorMessage: row.text)
                XCTAssertEqual(decisions(for: error), row.decision.map { [$0] } ?? [], "\(error)")
                assertMessage(error, row.message, reported: row.text)
            }
        }
    }

    /// The binding reports failures outside the protocol without a code. Only a
    /// protocol error may say what went wrong at a Lightning address.
    func testReportedByTheBindingWithoutACode() {
        for row in Self.reported {
            let error = FfiError.Internal(errorMessage: row.text)
            let decision = row.decision.flatMap { Self.concernsLightningAddress($0) ? nil : $0 }
            XCTAssertEqual(decisions(for: error), decision.map { [$0] } ?? [], "\(error)")
            assertMessage(error, row.message, reported: row.text)
        }
    }

    func testReportedByTheAppItself() {
        for row in Self.reported {
            let decision = row.decision.flatMap {
                Self.concernsLightningAddress($0) || $0 == .mintBackupNotFound ? nil : $0
            }
            let carried = WalletError.networkError(row.text)
            XCTAssertEqual(decisions(for: carried), decision.map { [$0] } ?? [], "\(carried)")
            assertMessage(carried, row.message, reported: row.text)

            let opaque = OpaqueError(description: row.text)
            XCTAssertEqual(decisions(for: opaque), decision.map { [$0] } ?? [], "\(opaque)")
            if let message = row.message { assertMessage(opaque, message, reported: row.text) }
        }
    }

    private static func concernsLightningAddress(_ decision: Decision) -> Bool {
        [.lightningAddressNotFound, .lightningAddressServiceFailed, .invalidLightningAddress].contains(decision)
    }

    /// 20002 stands for one failure, so it holds when CDK or a mint rewords the
    /// text. A text that says something else still wins: marking a paid quote as
    /// minted gives up its ecash.
    func testOnlyTheUnambiguousCodeCountsAndOnlyWithoutAKnownText() {
        func kind(_ code: UInt32, _ text: String) -> WalletFailureKind? {
            FfiError.Cdk(code: code, errorMessage: text).walletFailureKind
        }
        XCTAssertEqual(kind(20002, "Reworded"), .quoteAlreadyIssued)
        XCTAssertNil(kind(20002, "Quote is not issued"))
        XCTAssertNil(kind(20002, "Quote already issued, but not yet signed"))
        XCTAssertEqual(kind(20002, "Insufficient funds"), .insufficientBalance)
        XCTAssertEqual(kind(20002, "Blinded Message is already signed"), .outputsAlreadySigned)
        for code: UInt32 in [0, 10002, 11001, 11003, 11005, 11008, 20001, 20005, 50000] {
            XCTAssertNil(kind(code, "Reworded"), "\(code)")
        }
        // Messages never rest on a code.
        XCTAssertEqual(FfiError.Cdk(code: 20002, errorMessage: "Reworded").userFacingWalletMessage, "Reworded")
    }

    /// An error has one kind, so a text that names two takes the first of these.
    func testATextThatNamesTwoFailures() {
        func kind(_ text: String) -> WalletFailureKind? {
            FfiError.Cdk(code: 50000, errorMessage: text).walletFailureKind
        }
        XCTAssertEqual(kind("Failed to parse Lightning address: quote already issued"), .invalidLightningAddress)
        XCTAssertEqual(kind("state=ISSUED, already signed, insufficient"), .quoteAlreadyIssued)
        XCTAssertEqual(kind("Insufficient funds: outputs already signed"), .outputsAlreadySigned)
        XCTAssertEqual(kind("Payment failed: insufficient balance"), .paymentFailed)
        XCTAssertEqual(kind("Http transport error Some(404): Not Found"), .mintUnreachable)
    }

    func testTypedErrorsKeepTheirMeaning() {
        XCTAssertEqual(decisions(for: WalletError.insufficientBalance), [.insufficientBalance])
        XCTAssertEqual(decisions(for: MintTransferError.insufficientBalance(required: 42, available: 40)), [.insufficientBalance])
        XCTAssertEqual(decisions(for: NFCPaymentError.insufficientBalance(required: 42, available: 40)), [.insufficientBalance])
        // A mint's address is no evidence, whatever it spells.
        for error: Error in [
            MeltPaymentRecoveryError.compensated(operationID: "insufficient"),
            MeltPaymentRecoveryError.unresolved(quoteID: "1", mintURL: "https://insufficient.example", operationID: "2"),
            PendingSendRecovery(mintURL: "https://insufficient.example", unit: "sat"),
            MintTransferError.nothingToTransfer, MintTransferError.planExpired, CashuRequestDeliveryReturned(),
            FfiError.PaymentRequestDeliveryFailed(operationId: "1", errorMessage: "insufficient"),
            WalletCheckpointError.busy, KeychainError.loadFailed(-25308), WalletError.notInitialized,
        ] {
            XCTAssertEqual(decisions(for: error), [], "\(error)")
        }
    }

    /// The live database is moved aside only when SQLite itself finds it damaged,
    /// so this uses the errors the binding really produces.
    func testOnlyAFileThatIsNoDatabaseCountsAsCorrupt() throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }

        let garbage = folder.appendingPathComponent("garbage.db")
        try Data(repeating: 0x5A, count: 8192).write(to: garbage)
        XCTAssertThrowsError(try WalletSqliteDatabase(filePath: garbage.path)) {
            XCTAssertEqual(decisions(for: $0), [.databaseCorrupt], "\($0)")
        }

        let missingFolder = folder.appendingPathComponent("missing/wallet.db")
        XCTAssertThrowsError(try WalletSqliteDatabase(filePath: missingFolder.path)) {
            XCTAssertEqual(decisions(for: $0), [], "\($0)")
        }
    }
}
