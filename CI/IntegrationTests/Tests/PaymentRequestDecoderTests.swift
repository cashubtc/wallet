import XCTest
import Cdk
@testable import CashuWallet

final class PaymentRequestDecoderTests: XCTestCase {

    private let amountlessBolt12Offer =
        "lno1pgqpvggr25nht4nyqrgtnhxltctkdsfrf3myhj008f6fyulf4tplmarx8hxq"

    // MARK: - carriesAmount (opens Send on confirm instead of amount entry)

    func testCarriesAmountBolt11WithAmount() {
        XCTAssertTrue(SendAmountDestination.melt(request: "request", mode: .lightning, decoded: .bolt11(amountSats: 1000, description: nil)).carriesAmount)
    }

    func testCarriesAmountBolt11WithZeroAmount() {
        XCTAssertTrue(SendAmountDestination.melt(request: "request", mode: .lightning, decoded: .bolt11(amountSats: 0, description: nil)).carriesAmount)
    }

    func testCarriesAmountBolt11NoAmount() {
        XCTAssertFalse(SendAmountDestination.melt(request: "request", mode: .lightning, decoded: .bolt11(amountSats: nil, description: nil)).carriesAmount)
    }

    func testCarriesAmountBolt12WithAmount() {
        XCTAssertTrue(SendAmountDestination.melt(request: "request", mode: .lightning, decoded: .bolt12(amountSats: 500, description: nil)).carriesAmount)
    }

    func testCarriesAmountBolt12NoAmount() {
        XCTAssertFalse(SendAmountDestination.melt(request: "request", mode: .lightning, decoded: .bolt12(amountSats: nil, description: nil)).carriesAmount)
    }

    func testCarriesAmountLightningAddressAlwaysFalse() {
        XCTAssertFalse(SendAmountDestination.melt(request: "request", mode: .lightning, decoded: .lightningAddress("user@example.com")).carriesAmount)
    }

    func testCarriesAmountOnchainAlwaysFalse() {
        XCTAssertFalse(SendAmountDestination.melt(request: "request", mode: .lightning, decoded: .onchain("1A1z")).carriesAmount)
    }

    func testCarriesAmountUnrecognizedAlwaysFalse() {
        XCTAssertFalse(SendAmountDestination.melt(request: "request", mode: .lightning, decoded: .unrecognized).carriesAmount)
    }

    // MARK: - displayRequest

    func testDisplayRequestLightningAddressFullValue() {
        let address = "user@example.com"
        let result = PaymentRequestDecoder.displayRequest(address, result: .lightningAddress(address))
        XCTAssertEqual(result, address)
    }

    func testDisplayRequestShortStringNotTruncated() {
        let short = "lnbc123"
        let result = PaymentRequestDecoder.displayRequest(short, result: .bolt11(amountSats: nil, description: nil))
        XCTAssertEqual(result, short)
    }

    func testDisplayRequestLongStringTruncated() {
        let long = "lnbc1234567890abcdefghijklmnopqrstuvwxyz0123456789"
        let result = PaymentRequestDecoder.displayRequest(long, result: .bolt11(amountSats: nil, description: nil))
        XCTAssertTrue(result.contains("…"), "Long string should be truncated with ellipsis")
        XCTAssertTrue(result.hasPrefix(String(long.prefix(8))), "Should start with first 8 chars")
        XCTAssertTrue(result.hasSuffix(String(long.suffix(6))), "Should end with last 6 chars")
    }

    func testDisplayRequestExactly16CharsNotTruncated() {
        let exact16 = "1234567890123456"
        XCTAssertEqual(exact16.count, 16)
        let result = PaymentRequestDecoder.displayRequest(exact16, result: .unrecognized)
        XCTAssertEqual(result, exact16)
    }

    // MARK: - decode — empty / whitespace

    func testDecodeEmptyStringIsUnrecognized() {
        XCTAssertEqual(PaymentRequestDecoder.decode(""), .unrecognized)
    }

    func testDecodeWhitespaceOnlyIsUnrecognized() {
        XCTAssertEqual(PaymentRequestDecoder.decode("   "), .unrecognized)
    }

    // MARK: - decode — lightning address

    func testDecodeLightningAddress() {
        let result = PaymentRequestDecoder.decode("user@example.com")
        XCTAssertEqual(result, .lightningAddress("user@example.com"))
    }

    func testDecodeLightningAddressWithSubdomain() {
        let result = PaymentRequestDecoder.decode("alice@wallet.example.com")
        XCTAssertEqual(result, .lightningAddress("alice@wallet.example.com"))
    }

    func testDecodeRealAmountlessBolt12Offer() {
        guard case .bolt12(let amountSats, _) = PaymentRequestDecoder.decode(amountlessBolt12Offer) else {
            return XCTFail("Expected a real amountless BOLT12 offer to be recognized")
        }

        XCTAssertNil(amountSats)
        XCTAssertEqual(
            PaymentRequestDecoder.encodedLightningRequest(from: "lightning:\(amountlessBolt12Offer)"),
            amountlessBolt12Offer
        )
    }

    func testBolt12TextEnvelopeNormalizesUppercaseAndContinuation() {
        let split = amountlessBolt12Offer.index(amountlessBolt12Offer.startIndex, offsetBy: 32)
        let continued = "\(amountlessBolt12Offer[..<split])+\n \(amountlessBolt12Offer[split...])"
        let compactContinuation = "\(amountlessBolt12Offer[..<split])+\(amountlessBolt12Offer[split...])"

        XCTAssertEqual(
            PaymentRequestDecoder.encodedLightningRequest(from: amountlessBolt12Offer.uppercased()),
            amountlessBolt12Offer
        )
        XCTAssertEqual(
            PaymentRequestDecoder.encodedLightningRequest(from: continued),
            amountlessBolt12Offer
        )
        XCTAssertEqual(
            PaymentRequestDecoder.encodedLightningRequest(from: compactContinuation),
            amountlessBolt12Offer
        )
        XCTAssertNil(
            PaymentRequestDecoder.encodedLightningRequest(
                from: "L\(amountlessBolt12Offer.dropFirst())"
            )
        )
    }

    func testAmountlessBolt12DestinationRequiresAmountEntry() {
        let destination = SendAmountDestination.melt(
            request: amountlessBolt12Offer,
            mode: .lightning,
            decoded: .bolt12(amountSats: nil, description: nil)
        )

        XCTAssertFalse(destination.carriesAmount)
    }

    func testAmountlessMeltOptionsCarryEnteredAmountInMillisatoshis() throws {
        guard case .amountless(let amountMsat) = try meltOptionsForLightningRequest(
            requestAmountMsat: nil,
            amountSats: 21
        ) else {
            return XCTFail("Expected amountless melt options")
        }

        XCTAssertEqual(amountMsat.value, 21_000)
        XCTAssertNil(
            try meltOptionsForLightningRequest(requestAmountMsat: 5_000, amountSats: 21),
            "A request carrying its own amount must not be overridden"
        )
    }

    // MARK: - decode — onchain

    func testDecodeP2PKHBitcoinAddress() {
        let result = PaymentRequestDecoder.decode("1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa")
        if case .onchain = result {
            // pass
        } else {
            XCTFail("Expected .onchain, got \(result)")
        }
    }

    // MARK: - Locked receive request (NUT-10 P2PK lock in a NUT-18 request)

    private func bytesContain(_ data: Data, _ needle: String) -> Bool {
        let hay = Array(data)
        let pin = Array(needle.utf8)
        guard !pin.isEmpty, hay.count >= pin.count else { return false }
        for start in 0...(hay.count - pin.count) where Array(hay[start..<start + pin.count]) == pin {
            return true
        }
        return false
    }

    func testLockedReceiveRequestEncodesNut10AndParses() throws {
        let pubkey = "02" + String(repeating: "a", count: 64)   // 66-char compressed P2PK key
        let encoded = try PaymentRequestBuilder.build(
            id: "testid01",
            amount: 21,
            unit: "sat",
            mints: [],
            description: nil,
            nostrPubkeyHex: String(repeating: "b", count: 64),
            relays: ["wss://relay.example.com"],
            p2pkPubkeyHex: pubkey
        )
        XCTAssertTrue(encoded.hasPrefix("creqA"))

        // 1) Our own CBOR carries the lock.
        let myBytes = try XCTUnwrap(Base64URL.decode(String(encoded.dropFirst("creqA".count))))
        XCTAssertTrue(bytesContain(myBytes, "nut10"), "request CBOR should carry a nut10 field")
        XCTAssertTrue(bytesContain(myBytes, "P2PK"), "request CBOR should name the P2PK kind")
        XCTAssertTrue(bytesContain(myBytes, pubkey), "request CBOR should carry the locking pubkey")

        // 2) Adding the lock must not break the Nostr transport: CDK still parses
        // the request and the core fields round-trip.
        let parsed = try PaymentRequestDecoder.parseCashuPaymentRequest(encoded)
        XCTAssertEqual(parsed.amount()?.value, 21)
        XCTAssertFalse(parsed.transports().isEmpty)
    }
}
