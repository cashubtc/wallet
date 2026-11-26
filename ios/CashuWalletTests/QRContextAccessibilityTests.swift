import XCTest
@testable import CashuWallet

final class QRContextAccessibilityTests: XCTestCase {
    func testActionNamesMatchContextMenuEntries() {
        XCTAssertEqual(QRContextAccessibility.copyActionName, "Copy")
        XCTAssertEqual(QRContextAccessibility.shareActionName, "Share")
    }

    func testBaseQRViewPromisesNoActionsByDefault() {
        let qr = QRCodeView(content: "cashuAeyJwcm9vZnMiOlt7InByb29mIjoiIn1d")
        XCTAssertNil(qr.onCopy, "Non-actionable QR views must not promise a Copy action")
        XCTAssertNil(qr.onShare, "Non-actionable QR views must not promise a Share action")
    }

    func testActionableQRViewExposesCopyAndShareClosures() {
        var copied = false
        var shared = false
        let qr = QRCodeView(
            content: "lnbc1…",
            onCopy: { copied = true },
            onShare: { shared = true }
        )
        qr.onCopy?()
        qr.onShare?()
        XCTAssertTrue(copied)
        XCTAssertTrue(shared)
    }

    @MainActor
    func testPaymentCodeCardLoadingDefaultsOffAndCanIndicateRegeneration() {
        let idle = PaymentCodeCard(content: "lno1offer", size: 240, onCopy: {}, onShare: {})
        XCTAssertFalse(idle.isLoading)
        let regenerating = PaymentCodeCard(
            content: "lno1offer",
            size: 240,
            isLoading: true,
            onCopy: {},
            onShare: {}
        )
        XCTAssertTrue(regenerating.isLoading)
    }

    func testHistoryPaymentCodeAvailabilityAcrossDirectionsAndStates() {
        for kind in [WalletTransaction.TransactionKind.ecash, .lightning, .onchain] {
            for direction in [WalletTransaction.TransactionType.incoming, .outgoing] {
                for status in [WalletTransaction.TransactionStatus.pending, .completed, .failed, .expired] {
                    let transaction = WalletTransaction(
                        id: "receipt", amount: 21, type: direction, kind: kind, date: .now,
                        status: status, token: kind == .ecash ? "cashu-token" : nil,
                        invoice: kind == .ecash ? nil : "one-shot-request"
                    )
                    // An incoming deposit address keeps its QR only while
                    // unfunded (covered below); a funded one is never reused.
                    let expected = status == .pending &&
                        (kind == .lightning || direction == .outgoing)
                    XCTAssertEqual(transaction.liveReceiveQuoteID,
                                   expected && direction == .incoming && kind != .ecash ? "receipt" : nil)
                    XCTAssertEqual(transaction.hasActionablePaymentCode, expected,
                                   "Unexpected QR availability for \(kind), \(direction), \(status)")
                }
            }
        }
    }

    func testSettledOfferReceiptRetiresCodeAndPendingOutgoingArtifactIsPreserved() {
        var transaction = WalletTransaction(
            id: "offer", amount: 21, type: .incoming, kind: .lightning, date: .now,
            status: .completed, invoice: "LNO1offer"
        )
        XCTAssertFalse(transaction.hasActionablePaymentCode)
        transaction.status = .failed
        XCTAssertFalse(transaction.hasActionablePaymentCode)
        let outgoing = WalletTransaction(
            id: "payment", amount: 21, type: .outgoing, kind: .lightning, date: .now,
            status: .pending, invoice: "lno1offer"
        )
        XCTAssertTrue(outgoing.hasActionablePaymentCode)
    }

    func testDepositAddressKeepsItsCodeOnlyUntilMoneyIsSeen() {
        var address = WalletTransaction(
            id: "address", amount: 0, type: .incoming, kind: .onchain, date: .now,
            status: .pending, invoice: "bc1qdeposit"
        )
        address.isUnfundedAddress = true
        address.quoteId = "address"
        XCTAssertEqual(address.liveReceiveQuoteID, "address")
        XCTAssertTrue(address.hasActionablePaymentCode)
        XCTAssertTrue(address.monitorsMintQuoteWhileOpen)

        var inMempool = WalletTransaction(
            id: "address", amount: 2_317, type: .incoming, kind: .onchain, date: .now,
            status: .pending, statusNote: "In mempool", preimage: "txid", invoice: "bc1qdeposit"
        )
        inMempool.quoteId = "address"
        XCTAssertNil(inMempool.liveReceiveQuoteID)
        XCTAssertFalse(inMempool.hasActionablePaymentCode)
        XCTAssertTrue(inMempool.monitorsMintQuoteWhileOpen, "A deposit on its way keeps being checked")

        var expired = address
        expired.status = .expired
        XCTAssertNil(expired.liveReceiveQuoteID)
        XCTAssertFalse(expired.hasActionablePaymentCode)
        XCTAssertFalse(expired.monitorsMintQuoteWhileOpen)
    }

    func testQRImageRendersAtNativeModuleDimensions() throws {
        XCTAssertNil(QRCodeView.generateQRImage(from: ""))

        let image = try XCTUnwrap(QRCodeView.generateQRImage(from: "lnbc2500n1deterministicpreviewrequest"))
        let cgImage = try XCTUnwrap(image.cgImage)
        XCTAssertEqual(cgImage.width, cgImage.height)
        XCTAssertGreaterThanOrEqual(cgImage.width, 21)
        XCTAssertLessThan(cgImage.width, 100, "Expected 1 px per QR module without CPU upscaling")
    }
}
