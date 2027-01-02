import Combine
import XCTest
@testable import CashuWallet

/// Deterministic in-memory mesh transport hub for testing direct and multi-hop Bitchat sessions.
private final class FakeMeshTransport: MeshTransport, @unchecked Sendable {
    private let lock = NSLock()
    private let deliveryQueue = DispatchQueue(label: "test.bitchat.fake-mesh.delivery")
    private weak var listener: MeshTransportListener?
    private var links: [String: (peer: FakeMeshTransport, remoteLinkId: String, rssi: Int)] = [:]
    private var started = false
    var dropNextSendCount = 0
    var dropAllSends = false
    /// Frames leave but never arrive, as when the other phone walked out of range.
    var loseAllSends = false
    /// Frames this says yes to leave but never arrive.
    var loseFrame: ((Data) -> Bool)?
    let frameLimit: Int
    private var _maxObservedFrameBytes = 0

    var maxObservedFrameBytes: Int {
        lock.withLock { _maxObservedFrameBytes }
    }

    init(frameLimit: Int = 182) {
        self.frameLimit = frameLimit
    }

    static func connect(_ a: FakeMeshTransport, _ b: FakeMeshTransport, rssi: Int = -55) {
        let idA = UUID().uuidString
        let idB = UUID().uuidString
        a.lock.withLock { a.links[idA] = (b, idB, rssi) }
        b.lock.withLock { b.links[idB] = (a, idA, rssi) }
        let aStarted = a.lock.withLock { a.started }
        let bStarted = b.lock.withLock { b.started }
        if aStarted && bStarted {
            a.notifyLinkReady(linkId: idA, rssi: rssi)
            b.notifyLinkReady(linkId: idB, rssi: rssi)
        }
    }

    func setListener(_ listener: MeshTransportListener?) {
        lock.withLock { self.listener = listener }
    }

    func start(localPeerId: String) -> Bool {
        let readyPairs = lock.withLock { () -> [(localLinkId: String, peer: FakeMeshTransport, remoteLinkId: String, rssi: Int)] in
            started = true
            return links.map { ($0.key, $0.value.peer, $0.value.remoteLinkId, $0.value.rssi) }
        }
        for pair in readyPairs {
            let peerStarted = pair.peer.lock.withLock { pair.peer.started }
            if peerStarted {
                notifyLinkReady(linkId: pair.localLinkId, rssi: pair.rssi)
                pair.peer.notifyLinkReady(linkId: pair.remoteLinkId, rssi: pair.rssi)
            }
        }
        return true
    }

    private func notifyLinkReady(linkId: String, rssi: Int) {
        let (isStarted, cb) = lock.withLock { (started, listener) }
        guard isStarted else { return }
        deliveryQueue.async {
            cb?.onLinkReady(linkId: linkId, rssi: rssi)
        }
    }

    func stop() {
        lock.withLock { started = false }
    }

    @discardableResult
    func sendToAll(_ data: Data, excludeLinkId: String?) -> Bool {
        let targets = lock.withLock { () -> [(FakeMeshTransport, String, Int)] in
            guard started else { return [] }
            if data.count > _maxObservedFrameBytes { _maxObservedFrameBytes = data.count }
            if data.count > frameLimit { return [] }
            if dropAllSends { return [] }
            if dropNextSendCount > 0 {
                dropNextSendCount -= 1
                return []
            }
            return links.compactMap { id, entry in
                id == excludeLinkId ? nil : entry
            }
        }
        guard !targets.isEmpty else { return false }
        for (peer, remoteLinkId, rssi) in targets {
            if loseAllSends || loseFrame?(data) == true { continue }
            peer.deliverInbound(data: data, linkId: remoteLinkId, rssi: rssi)
        }
        return true
    }

    @discardableResult
    func sendToLink(_ linkId: String, data: Data) -> Bool {
        let target = lock.withLock { () -> (FakeMeshTransport, String, Int)? in
            guard started else { return nil }
            if data.count > _maxObservedFrameBytes { _maxObservedFrameBytes = data.count }
            if data.count > frameLimit { return nil }
            if dropAllSends { return nil }
            if dropNextSendCount > 0 {
                dropNextSendCount -= 1
                return nil
            }
            return links[linkId]
        }
        guard let (peer, remoteLinkId, rssi) = target else { return false }
        if loseAllSends || loseFrame?(data) == true { return true }
        peer.deliverInbound(data: data, linkId: remoteLinkId, rssi: rssi)
        return true
    }

    func connectedLinkCount() -> Int {
        lock.withLock { started ? links.count : 0 }
    }

    func maxFrameBytes() -> Int {
        frameLimit
    }

    func injectInbound(data: Data, linkId: String, rssi: Int = -50) {
        deliverInbound(data: data, linkId: linkId, rssi: rssi)
    }

    private func deliverInbound(data: Data, linkId: String, rssi: Int) {
        let (isStarted, cb) = lock.withLock { (started, listener) }
        guard isStarted else { return }
        deliveryQueue.async {
            cb?.onFrameReceived(InboundMeshFrame(rawBytes: data, linkId: linkId, rssi: rssi))
        }
    }
}

private final class StubSettlementHandler: BitchatTokenSettlementHandler, @unchecked Sendable {
    var result: TokenSettlementResult
    var settleCallCount = 0
    var prevalidateHandler: (@Sendable (String, String) -> PaymentReceiptReason?)?

    init(
        result: TokenSettlementResult,
        prevalidateHandler: (@Sendable (String, String) -> PaymentReceiptReason?)? = nil
    ) {
        self.result = result
        self.prevalidateHandler = prevalidateHandler
    }

    func prevalidateToken(requestId: String, token: String) -> PaymentReceiptReason? {
        if let prevalidateHandler {
            return prevalidateHandler(requestId, token)
        }
        return isPlausibleToken(token) ? nil : .invalidToken
    }

    func settleToken(
        requestId: String,
        token: String,
        onStage: @escaping @Sendable (BitchatReceivePhase, String) -> Void
    ) async -> TokenSettlementResult {
        settleCallCount += 1
        onStage(.validating, "Checking payment")
        onStage(.redeeming, "Securing ecash")
        return result
    }
}

/// How long a test waits before it fails. The sessions announce themselves from low-priority tasks,
/// which a busy CI machine can hold back for several seconds.
private let waitLimitSeconds: TimeInterval = 20

final class BitchatEndToEndSessionTests: XCTestCase {

    func testDirectPaymentEndToEndReportsAmountSentAndPopulatesSenderNickname() async throws {
        let senderId = BitchatIdentity.generateRandom()
        let receiverId = BitchatIdentity.generateRandom()
        let senderTransport = FakeMeshTransport(frameLimit: 182)
        let receiverTransport = FakeMeshTransport(frameLimit: 182)
        FakeMeshTransport.connect(senderTransport, receiverTransport, rssi: -52)

        // Receiver nets 11 after 1 sat mint fee while sender paid 12
        let settlement = StubSettlementHandler(
            result: .accepted(
                amountReceived: 11,
                unit: "sat",
                sourceMint: "https://mint.example",
                settlementMint: "https://mint.example",
                transactionId: "tx-1"
            )
        )
        let peerStore = RememberedPeerStore(persistence: InMemoryRememberedPeerPersistence())

        let receiveSession = BitchatReceiveSession(
            identity: receiverId,
            transport: receiverTransport,
            settlementHandler: settlement,
            controlRetryDelayMs: 40
        )
        let sendSession = BitchatSendSession(
            identity: senderId,
            transport: senderTransport,
            rememberedPeers: peerStore,
            handshakeTimeoutMs: 3_000,
            handshakeRetryIntervalMs: 150,
            receiptTimeoutMs: 3_000,
            tokenRetryIntervalMs: 150
        )
        defer {
            sendSession.stop()
            receiveSession.stop()
        }

        let creq = Nut18BitchatCodec.buildRequest(
            id: "req-42",
            amount: 12,
            unit: "sat",
            mints: ["https://mint.example"],
            description: "Latte",
            noisePublicKeyHex: receiverId.noisePublicKeyHex,
            signingPublicKeyHex: receiverId.signingPublicKeyHex
        )

        XCTAssertTrue(receiveSession.start(requestId: "req-42", encodedRequest: creq, unit: "sat", nickname: "Barista"))
        XCTAssertTrue(sendSession.startScanning(nickname: "Alice"))

        try await waitUntil(timeoutSeconds: 2.5) {
            sendSession.currentState.nearbyRequests.contains(where: { $0.requestId == "req-42" })
        }

        sendSession.selectReceiver(requestId: "req-42")
        try await waitUntil(timeoutSeconds: 2.5) {
            sendSession.currentState.phase == .verifying
        }
        try await waitUntil(timeoutSeconds: 2.5) {
            receiveSession.currentState.phase == .verifying && receiveSession.currentState.senderNickname == "Alice"
        }
        XCTAssertNil(peerStore.findByNoiseKey(receiverId.noisePublicKeyHex), "nothing is remembered before the match")
        XCTAssertTrue(sendSession.confirmEmojiMatch())
        try await waitUntil(timeoutSeconds: 2.5) {
            sendSession.currentState.phase == .readyToConfirm
        }
        try await waitUntil(timeoutSeconds: 2.5) {
            receiveSession.currentState.phase == .connected && receiveSession.currentState.verificationMatched
        }

        let token = "cashuB" + String(repeating: "x", count: 400)
        let ok = try await sendSession.deliverToken(
            token: token,
            amount: 12,
            unit: "sat",
            mintUrl: "https://mint.example"
        )
        XCTAssertTrue(ok)

        try await waitUntil(timeoutSeconds: 2.5) {
            receiveSession.currentState.phase == .success
        }

        // Sender sees the 12 sats that left its wallet (NOT the 11 sats the receiver reported).
        XCTAssertEqual(sendSession.currentState.phase, .success)
        XCTAssertEqual(sendSession.currentState.paidAmount, 12)
        XCTAssertTrue(sendSession.currentState.receiptAcknowledged)
        // Receiver sees its net 11 sats.
        XCTAssertEqual(receiveSession.currentState.amountReceived, 11)
        // Receiver remembered at the match under its advertised name, and dated by the payment.
        XCTAssertEqual(peerStore.findByNoiseKey(receiverId.noisePublicKeyHex)?.savedLabel, "Barista")
        XCTAssertNotNil(peerStore.findByNoiseKey(receiverId.noisePublicKeyHex)?.lastPaidAtEpochMs)
    }

    func testRejectedPaymentCarriesReasonCodeOnlyAndNeverPeerText() async throws {
        let senderId = BitchatIdentity.generateRandom()
        let receiverId = BitchatIdentity.generateRandom()
        let senderTransport = FakeMeshTransport(frameLimit: 182)
        let receiverTransport = FakeMeshTransport(frameLimit: 182)
        FakeMeshTransport.connect(senderTransport, receiverTransport, rssi: -55)

        let settlement = StubSettlementHandler(
            result: .rejected(
                message: "Send it again to attacker@evil.example",
                reason: .termsNotMet
            )
        )
        let peerStore = RememberedPeerStore(persistence: InMemoryRememberedPeerPersistence())
        let receiveSession = BitchatReceiveSession(
            identity: receiverId,
            transport: receiverTransport,
            settlementHandler: settlement,
            controlRetryDelayMs: 40
        )
        let sendSession = BitchatSendSession(
            identity: senderId,
            transport: senderTransport,
            rememberedPeers: peerStore,
            handshakeTimeoutMs: 3_000,
            handshakeRetryIntervalMs: 150,
            receiptTimeoutMs: 3_000,
            tokenRetryIntervalMs: 150
        )
        defer {
            sendSession.stop()
            receiveSession.stop()
        }

        let creq = Nut18BitchatCodec.buildRequest(
            id: "req-rej",
            amount: 50,
            unit: "sat",
            mints: ["https://mint.example"],
            noisePublicKeyHex: receiverId.noisePublicKeyHex,
            signingPublicKeyHex: receiverId.signingPublicKeyHex
        )

        XCTAssertTrue(receiveSession.start(requestId: "req-rej", encodedRequest: creq, unit: "sat", nickname: "Shop"))
        XCTAssertTrue(sendSession.startScanning(nickname: "Payer"))

        try await waitUntil(timeoutSeconds: 2.5) {
            sendSession.currentState.nearbyRequests.contains(where: { $0.requestId == "req-rej" })
        }

        sendSession.selectReceiver(requestId: "req-rej")
        try await waitUntil(timeoutSeconds: 2.5) {
            sendSession.currentState.phase == .verifying
        }
        XCTAssertTrue(sendSession.confirmEmojiMatch())
        try await waitUntil(timeoutSeconds: 2.5) {
            sendSession.currentState.phase == .readyToConfirm
        }

        let ok = try await sendSession.deliverToken(
            token: "cashuBvalidtoken",
            amount: 50,
            unit: "sat",
            mintUrl: "https://other.mint"
        )
        XCTAssertFalse(ok)
        XCTAssertEqual(sendSession.currentState.phase, .failure)
        XCTAssertEqual(sendSession.currentState.rejection, .termsNotMet)
        XCTAssertNil(sendSession.currentState.error)
        XCTAssertEqual(
            NearbyPresentation.statusDetail(for: sendSession.currentState),
            NearbyCopy.rejection(.termsNotMet)
        )
        XCTAssertFalse(
            (NearbyPresentation.statusDetail(for: sendSession.currentState) ?? "").contains("attacker")
        )
    }

    func testMultiHopRelayEndToEndPayment() async throws {
        let senderId = BitchatIdentity.generateRandom()
        let relayId = BitchatIdentity.generateRandom()
        let receiverId = BitchatIdentity.generateRandom()

        let senderTransport = FakeMeshTransport(frameLimit: 182)
        let relayTransport = FakeMeshTransport(frameLimit: 182)
        let receiverTransport = FakeMeshTransport(frameLimit: 182)

        // Two hops: Sender <-> Relay <-> Receiver (no direct link)
        FakeMeshTransport.connect(senderTransport, relayTransport, rssi: -60)
        FakeMeshTransport.connect(relayTransport, receiverTransport, rssi: -62)

        final class NoopCallbacks: MeshRouterCallbacks {}
        let relayCallbacks = NoopCallbacks()
        let relayRouter = MeshPacketRouter(
            identity: relayId,
            transport: relayTransport,
            callbacks: relayCallbacks,
            enableRelay: true,
            acceptInboundHandshakes: false
        )
        XCTAssertTrue(relayRouter.start())

        let settlement = StubSettlementHandler(
            result: .accepted(
                amountReceived: 21,
                unit: "sat",
                sourceMint: "https://mint.example",
                settlementMint: "https://mint.example",
                transactionId: "tx-hop"
            )
        )
        let peerStore = RememberedPeerStore(persistence: InMemoryRememberedPeerPersistence())
        let receiveSession = BitchatReceiveSession(
            identity: receiverId,
            transport: receiverTransport,
            settlementHandler: settlement,
            controlRetryDelayMs: 40
        )
        let sendSession = BitchatSendSession(
            identity: senderId,
            transport: senderTransport,
            rememberedPeers: peerStore,
            handshakeTimeoutMs: 3_000,
            handshakeRetryIntervalMs: 150,
            receiptTimeoutMs: 3_000,
            tokenRetryIntervalMs: 150
        )
        defer {
            sendSession.stop()
            receiveSession.stop()
            relayRouter.stop(sendLeave: false)
        }

        let creq = Nut18BitchatCodec.buildRequest(
            id: "req-hop",
            amount: 21,
            unit: "sat",
            mints: ["https://mint.example"],
            noisePublicKeyHex: receiverId.noisePublicKeyHex,
            signingPublicKeyHex: receiverId.signingPublicKeyHex
        )

        XCTAssertTrue(receiveSession.start(requestId: "req-hop", encodedRequest: creq, unit: "sat", nickname: "Merchant"))
        XCTAssertTrue(sendSession.startScanning(nickname: "Traveler"))

        try await waitUntil(timeoutSeconds: 3.0) {
            sendSession.currentState.nearbyRequests.contains(where: { $0.requestId == "req-hop" })
        }
        let discovered = try XCTUnwrap(sendSession.currentState.nearbyRequests.first(where: { $0.requestId == "req-hop" }))
        XCTAssertEqual(discovered.hops, 1)

        sendSession.selectReceiver(requestId: "req-hop")
        try await waitUntil(timeoutSeconds: 3.0) {
            sendSession.currentState.phase == .verifying
        }
        XCTAssertTrue(sendSession.confirmEmojiMatch())
        try await waitUntil(timeoutSeconds: 2.5) {
            sendSession.currentState.phase == .readyToConfirm
        }

        let ok = try await sendSession.deliverToken(
            token: "cashuB" + String(repeating: "z", count: 350),
            amount: 21,
            unit: "sat",
            mintUrl: "https://mint.example"
        )
        XCTAssertTrue(ok)
        XCTAssertEqual(sendSession.currentState.phase, .success)
        XCTAssertEqual(sendSession.currentState.paidAmount, 21)
        XCTAssertTrue(sendSession.currentState.receiptAcknowledged)
    }

    func testIdempotentReceiptReplayWhenFirstReceiptIsDropped() async throws {
        let senderId = BitchatIdentity.generateRandom()
        let receiverId = BitchatIdentity.generateRandom()
        let senderTransport = FakeMeshTransport(frameLimit: 182)
        let receiverTransport = FakeMeshTransport(frameLimit: 182)
        FakeMeshTransport.connect(senderTransport, receiverTransport, rssi: -50)

        let settlement = StubSettlementHandler(
            result: .accepted(
                amountReceived: 9,
                unit: "sat",
                sourceMint: "https://mint.example",
                settlementMint: "https://mint.example",
                transactionId: "tx-idempotent"
            )
        )
        let peerStore = RememberedPeerStore(persistence: InMemoryRememberedPeerPersistence())
        let receiveSession = BitchatReceiveSession(
            identity: receiverId,
            transport: receiverTransport,
            settlementHandler: settlement,
            controlRetryDelayMs: 60
        )
        let sendSession = BitchatSendSession(
            identity: senderId,
            transport: senderTransport,
            rememberedPeers: peerStore,
            handshakeTimeoutMs: 3_000,
            handshakeRetryIntervalMs: 150,
            receiptTimeoutMs: 3_000,
            tokenRetryIntervalMs: 120
        )
        defer {
            sendSession.stop()
            receiveSession.stop()
        }

        let creq = Nut18BitchatCodec.buildRequest(
            id: "req-idem",
            amount: 10,
            unit: "sat",
            mints: ["https://mint.example"],
            noisePublicKeyHex: receiverId.noisePublicKeyHex,
            signingPublicKeyHex: receiverId.signingPublicKeyHex
        )

        XCTAssertTrue(receiveSession.start(requestId: "req-idem", encodedRequest: creq, unit: "sat", nickname: "Cafe"))
        XCTAssertTrue(sendSession.startScanning(nickname: "Bob"))

        try await waitUntil(timeoutSeconds: 2.5) {
            sendSession.currentState.nearbyRequests.contains(where: { $0.requestId == "req-idem" })
        }

        sendSession.selectReceiver(requestId: "req-idem")
        try await waitUntil(timeoutSeconds: 2.5) {
            sendSession.currentState.phase == .verifying
        }
        XCTAssertTrue(sendSession.confirmEmojiMatch())
        try await waitUntil(timeoutSeconds: 2.5) {
            sendSession.currentState.phase == .readyToConfirm
        }

        // Drop the initial receipt (plus its redundant immediate copy) so the sender
        // must retry the token and receive a cached idempotent receipt replay.
        receiverTransport.dropNextSendCount = 2

        let ok = try await sendSession.deliverToken(
            token: "cashuB" + String(repeating: "r", count: 320),
            amount: 10,
            unit: "sat",
            mintUrl: "https://mint.example"
        )
        XCTAssertTrue(ok)
        XCTAssertEqual(sendSession.currentState.phase, .success)
        XCTAssertTrue(sendSession.currentState.receiptAcknowledged)
        XCTAssertEqual(settlement.settleCallCount, 1)
    }

    private struct ConversionFailure: Error {}

    private let claimedPayment = NearbyClaimedPayment(
        amount: 20,
        transactionId: "claim-tx",
        fee: 1,
        sourceMintURL: "https://source.example"
    )

    func testClaimedPaymentThatWasMovedIsReportedAtTheSettlementMint() async {
        let moved = NearbyForeignSettlement(
            amountReceived: 19,
            transactionId: "target-tx",
            feePaid: 2,
            sourceMintURL: "https://source.example",
            settlementMintURL: "https://target.example"
        )
        let settled = await claimedPayment.settled(at: "https://target.example") { onSourcePaid in
            onSourcePaid(19)
            return moved
        }
        XCTAssertEqual(settled, moved)
    }

    func testClaimedPaymentThatCouldNotBeMovedWasStillReceivedAtItsOwnMint() async {
        let settled = await claimedPayment.settled(at: "https://target.example") { _ in
            throw ConversionFailure()
        }
        XCTAssertEqual(settled.amountReceived, 20)
        XCTAssertEqual(settled.transactionId, "claim-tx")
        XCTAssertEqual(settled.settlementMintURL, "https://source.example")
    }

    func testClaimedPaymentNotCreditedYetWasStillReceivedAndIsOnItsWay() async {
        let settled = await claimedPayment.settled(at: "https://target.example") { onSourcePaid in
            onSourcePaid(18)
            throw ConversionFailure()
        }
        XCTAssertEqual(settled.amountReceived, 18)
        XCTAssertEqual(settled.transactionId, "claim-tx")
        XCTAssertEqual(settled.settlementMintURL, "https://target.example")
    }

    func testReceiveTermsValidation() throws {
        let lockedRequest = CashuRequest(
            id: "r1",
            encoded: "creqA...",
            amount: 100,
            unit: "sat",
            mints: ["https://mint.a"]
        )
        XCTAssertEqual(
            try BitchatReceiveTerms.validate(
                request: lockedRequest,
                sourceMint: "https://mint.a/",
                tokenUnit: "sat",
                grossAmount: 100,
                settlementMint: "https://mint.a"
            ),
            .direct
        )
        XCTAssertThrowsError(
            try BitchatReceiveTerms.validate(
                request: lockedRequest,
                sourceMint: "https://mint.b",
                tokenUnit: "sat",
                grossAmount: 100,
                settlementMint: "https://mint.a"
            )
        )

        let openMintRequest = CashuRequest(
            id: "r2",
            encoded: "creqA...",
            amount: nil,
            unit: "sat",
            mints: []
        )
        XCTAssertEqual(
            try BitchatReceiveTerms.validate(
                request: openMintRequest,
                sourceMint: "https://mint.b",
                tokenUnit: "sat",
                grossAmount: 25,
                settlementMint: "https://mint.a"
            ),
            .foreign
        )

        for blocked in [
            "http://mint.example",
            "https://localhost:3338",
            "https://127.0.0.1",
            "https://10.0.0.1",
            "https://172.16.0.1",
            "https://192.168.1.1",
            "https://169.254.169.254",
            "https://100.64.0.1",
            "https://[::1]",
            "https://[fe80::1]",
            "https://[fd12:3456::1]",
            "https://[::ffff:127.0.0.1]",
            "https://intranet",
            "https://printer.local",
            "https://user:pass@mint.example",
        ] {
            XCTAssertThrowsError(
                try BitchatReceiveTerms.validate(
                    request: openMintRequest,
                    sourceMint: blocked,
                    tokenUnit: "sat",
                    grossAmount: 25,
                    settlementMint: "https://mint.a"
                ),
                "Expected \(blocked) to be rejected"
            )
        }

        XCTAssertEqual(
            try BitchatReceiveTerms.validate(
                request: openMintRequest,
                sourceMint: "http://127.0.0.1:3339",
                tokenUnit: "sat",
                grossAmount: 25,
                settlementMint: "http://127.0.0.1:3338"
            ),
            .foreign
        )

        XCTAssertThrowsError(
            try BitchatReceiveTerms.validate(
                request: openMintRequest,
                sourceMint: "https://mint.b",
                tokenUnit: "sat",
                grossAmount: 25,
                settlementMint: "https://mint.a",
                requireKnownForeignMint: true,
                isMintKnown: { _ in false }
            )
        )
        XCTAssertEqual(
            try BitchatReceiveTerms.validate(
                request: openMintRequest,
                sourceMint: "https://mint.b",
                tokenUnit: "sat",
                grossAmount: 25,
                settlementMint: "https://mint.a",
                requireKnownForeignMint: true,
                isMintKnown: { $0 == "https://mint.b" }
            ),
            .foreign
        )
    }

    // MARK: - Emoji check (docs/product/nearby-pairing.md)

    func testEmojiCheckShowsTheSameCodeOnBothPhonesThenMatchAndPay() async throws {
        let pair = makePair(requestId: "req-sas", receiverName: "Barista", payerName: "Alice")
        defer { pair.stop() }
        try await pair.discoverAndSelect()

        try await waitUntil(timeoutSeconds: 2.5) { pair.send.currentState.phase == .verifying }
        try await waitUntil(timeoutSeconds: 2.5) { pair.receive.currentState.phase == .verifying }

        let payerCode = pair.send.currentState.emojiIndexes
        XCTAssertEqual(payerCode.count, 4)
        XCTAssertEqual(pair.receive.currentState.emojiIndexes, payerCode, "both phones derive one code")
        XCTAssertNil(pair.send.currentState.confirmedOffer, "nothing can be paid before the match")
        XCTAssertTrue(pair.store.currentPeers.isEmpty)
        let denied = try? await pair.send.deliverToken(token: "cashuBx", amount: 1, unit: "sat", mintUrl: nil)
        XCTAssertNil(denied, "a token cannot leave while the check is showing")

        XCTAssertTrue(pair.send.confirmEmojiMatch())
        XCTAssertFalse(pair.send.confirmEmojiMatch(), "a second confirm is a no-op")
        XCTAssertEqual(pair.send.currentState.phase, .readyToConfirm)
        guard case .remembered(let saved) = pair.send.currentState.confirmedOffer?.trustState else {
            return XCTFail("the confirmed offer is remembered")
        }
        XCTAssertEqual(saved.savedLabel, "Barista")
        XCTAssertEqual(pair.store.findByNoiseKey(pair.receiverId.noisePublicKeyHex)?.savedLabel, "Barista")
        XCTAssertNil(pair.store.findByNoiseKey(pair.receiverId.noisePublicKeyHex)?.lastPaidAtEpochMs)

        try await waitUntil(timeoutSeconds: 2.5) {
            pair.receive.currentState.phase == .connected && pair.receive.currentState.verificationMatched
        }

        let ok = try await pair.send.deliverToken(
            token: "cashuB" + String(repeating: "m", count: 300),
            amount: 21,
            unit: "sat",
            mintUrl: "https://mint.example"
        )
        XCTAssertTrue(ok)
        try await waitUntil(timeoutSeconds: 2.5) { pair.receive.currentState.phase == .success }
        XCTAssertNotNil(pair.store.findByNoiseKey(pair.receiverId.noisePublicKeyHex)?.lastPaidAtEpochMs)
        XCTAssertEqual(pair.store.currentPeers.count, 1)
    }

    func testPayerStopsTheCheckAndNothingIsSavedOrSent() async throws {
        let pair = makePair(requestId: "req-stop-payer", receiverName: "Kiosk", payerName: "Bob")
        defer { pair.stop() }
        try await pair.discoverAndSelect()
        try await waitUntil(timeoutSeconds: 2.5) { pair.receive.currentState.phase == .verifying }
        try await waitUntil(timeoutSeconds: 2.5) { pair.send.currentState.phase == .verifying }

        XCTAssertTrue(pair.send.stopEmojiCheck())
        XCTAssertEqual(pair.send.currentState.phase, .failure)
        XCTAssertEqual(pair.send.currentState.verificationStop, .local)
        XCTAssertTrue(pair.send.currentState.emojiIndexes.isEmpty)
        XCTAssertNil(pair.send.currentState.confirmedOffer)
        XCTAssertEqual(NearbyPresentation.statusTitle(for: pair.send.currentState), NearbyCopy.stopped)
        XCTAssertEqual(NearbyPresentation.statusDetail(for: pair.send.currentState), NearbyCopy.stoppedLocally)
        XCTAssertFalse(pair.send.confirmEmojiMatch(), "a stopped check cannot be confirmed")

        // The receiver goes back to being visible with its request still open.
        try await waitUntil(timeoutSeconds: 2.5) { pair.receive.currentState.phase == .broadcasting }
        XCTAssertTrue(pair.receive.currentState.emojiIndexes.isEmpty)
        XCTAssertTrue(pair.store.currentPeers.isEmpty)
        XCTAssertEqual(pair.settlement.settleCallCount, 0)

        // A STARTED still in flight must not bring the check back.
        try await Task.sleep(nanoseconds: 300_000_000)
        XCTAssertEqual(pair.receive.currentState.phase, .broadcasting)
        XCTAssertFalse(pair.receivePhases.contains(.receiving))
    }

    func testReceiverStopsTheCheckAndThePayerSaysSo() async throws {
        let pair = makePair(requestId: "req-stop-recv", receiverName: "Stall", payerName: "Carol")
        defer { pair.stop() }
        try await pair.discoverAndSelect()
        try await waitUntil(timeoutSeconds: 2.5) { pair.receive.currentState.phase == .verifying }
        try await waitUntil(timeoutSeconds: 2.5) { pair.send.currentState.phase == .verifying }

        XCTAssertTrue(pair.receive.stopEmojiCheck())
        XCTAssertFalse(pair.receive.stopEmojiCheck(), "nothing left to stop")
        XCTAssertEqual(pair.receive.currentState.phase, .broadcasting)

        try await waitUntil(timeoutSeconds: 2.5) { pair.send.currentState.phase == .failure }
        XCTAssertEqual(pair.send.currentState.verificationStop, .peer)
        XCTAssertEqual(NearbyPresentation.statusTitle(for: pair.send.currentState), NearbyCopy.stopped)
        XCTAssertEqual(NearbyPresentation.statusDetail(for: pair.send.currentState), NearbyCopy.stoppedByReceiver)
        XCTAssertTrue(pair.store.currentPeers.isEmpty)

        // The payer stops re-sending STARTED: the receiver stays visible.
        try await Task.sleep(nanoseconds: 400_000_000)
        XCTAssertEqual(pair.receive.currentState.phase, .broadcasting)
        XCTAssertEqual(pair.settlement.settleCallCount, 0)
    }

    func testRememberedReceiverSkipsTheCheckOnBothPhones() async throws {
        let store = RememberedPeerStore(persistence: InMemoryRememberedPeerPersistence())
        let receiverId = BitchatIdentity.generateRandom()
        store.remember(
            noisePublicKeyHex: receiverId.noisePublicKeyHex,
            signingPublicKeyHex: receiverId.signingPublicKeyHex,
            label: "My Cafe",
            lastSeenNickname: "Cafe"
        )
        let pair = makePair(requestId: "req-known", receiverName: "Cafe", payerName: "Dan", receiverId: receiverId, store: store)
        defer { pair.stop() }
        try await pair.discoverAndSelect()

        try await waitUntil(timeoutSeconds: 2.5) { pair.send.currentState.phase == .readyToConfirm }
        XCTAssertEqual(pair.send.currentState.confirmedOffer?.displayName, "My Cafe")
        XCTAssertTrue(pair.send.currentState.emojiIndexes.isEmpty)
        try await waitUntil(timeoutSeconds: 2.5) { pair.receive.currentState.phase == .connected }

        let ok = try await pair.send.deliverToken(
            token: "cashuB" + String(repeating: "k", count: 200),
            amount: 5,
            unit: "sat",
            mintUrl: "https://mint.example"
        )
        XCTAssertTrue(ok)
        try await waitUntil(timeoutSeconds: 2.5) { pair.receive.currentState.phase == .success }

        XCTAssertFalse(pair.sendPhases.contains(.verifying), "payer never showed the check")
        XCTAssertFalse(pair.receivePhases.contains(.verifying), "receiver never showed the check")
        XCTAssertEqual(store.findByNoiseKey(receiverId.noisePublicKeyHex)?.savedLabel, "My Cafe", "the saved label is kept")
        XCTAssertNotNil(store.findByNoiseKey(receiverId.noisePublicKeyHex)?.lastPaidAtEpochMs)
    }

    func testConfirmingAnImpersonatorReplacesTheSavedEntryWithItsName() async throws {
        let store = RememberedPeerStore(persistence: InMemoryRememberedPeerPersistence())
        let original = BitchatIdentity.generateRandom()
        let unrelated = BitchatIdentity.generateRandom()
        store.remember(
            noisePublicKeyHex: original.noisePublicKeyHex,
            signingPublicKeyHex: original.signingPublicKeyHex,
            label: "Bakery",
            lastSeenNickname: "Bakery"
        )
        store.remember(
            noisePublicKeyHex: unrelated.noisePublicKeyHex,
            signingPublicKeyHex: unrelated.signingPublicKeyHex,
            label: "Florist",
            lastSeenNickname: "Florist"
        )
        let pair = makePair(requestId: "req-imp", receiverName: "Bakery", payerName: "Eve", store: store)
        defer { pair.stop() }

        try await waitUntil(timeoutSeconds: 2.5) {
            pair.send.currentState.nearbyRequests.contains(where: { $0.requestId == "req-imp" })
        }
        let listed = try XCTUnwrap(pair.send.currentState.nearbyRequests.first(where: { $0.requestId == "req-imp" }))
        XCTAssertEqual(listed.trustState, .possibleImpersonation(conflictingLabel: "Bakery"))

        pair.send.selectReceiver(requestId: "req-imp")
        try await waitUntil(timeoutSeconds: 2.5) { pair.send.currentState.phase == .verifying }
        XCTAssertEqual(
            pair.send.currentState.selectedRequest?.trustState,
            .possibleImpersonation(conflictingLabel: "Bakery"),
            "the check is mandatory and carries the caution"
        )
        try await waitUntil(timeoutSeconds: 2.5) { pair.receive.currentState.phase == .verifying }

        XCTAssertTrue(pair.send.confirmEmojiMatch())
        XCTAssertNil(store.findByNoiseKey(original.noisePublicKeyHex), "the old Bakery is forgotten")
        XCTAssertEqual(store.findByNoiseKey(pair.receiverId.noisePublicKeyHex)?.savedLabel, "Bakery")
        XCTAssertNotNil(store.findByNoiseKey(unrelated.noisePublicKeyHex), "other names are untouched")
        XCTAssertEqual(store.currentPeers.count, 2)
        XCTAssertEqual(
            store.evaluateTrust(noisePublicKeyHex: pair.receiverId.noisePublicKeyHex, advertisedNickname: "Bakery"),
            .remembered(try XCTUnwrap(store.findByNoiseKey(pair.receiverId.noisePublicKeyHex)))
        )
        // The confirmed key now owns the name; the forgotten one is the stranger.
        XCTAssertEqual(
            store.evaluateTrust(noisePublicKeyHex: original.noisePublicKeyHex, advertisedNickname: "Bakery"),
            .possibleImpersonation(conflictingLabel: "Bakery")
        )
        try await waitUntil(timeoutSeconds: 2.5) {
            pair.send.currentState.nearbyRequests.first(where: { $0.requestId == "req-imp" })
                .map { if case .remembered = $0.trustState { return true } else { return false } } ?? false
        }
    }

    func testTokenArrivingWhileTheReceiverIsVerifyingCountsAsMatched() async throws {
        let pair = makePair(requestId: "req-token-verify", receiverName: "Market", payerName: "Frank")
        defer { pair.stop() }
        try await pair.discoverAndSelect()
        try await waitUntil(timeoutSeconds: 2.5) { pair.send.currentState.phase == .verifying }
        try await waitUntil(timeoutSeconds: 2.5) { pair.receive.currentState.phase == .verifying }

        // Lose MATCHED and both of its retries deterministically regardless of
        // any concurrent periodic announce or STARTED retry traffic.
        pair.senderTransport.dropAllSends = true
        XCTAssertTrue(pair.send.confirmEmojiMatch())
        try await Task.sleep(nanoseconds: 200_000_000)
        XCTAssertEqual(pair.receive.currentState.phase, .verifying)
        pair.senderTransport.dropAllSends = false

        let ok = try await pair.send.deliverToken(
            token: "cashuB" + String(repeating: "t", count: 250),
            amount: 8,
            unit: "sat",
            mintUrl: "https://mint.example"
        )
        XCTAssertTrue(ok)
        try await waitUntil(timeoutSeconds: 2.5) { pair.receive.currentState.phase == .success }
        XCTAssertTrue(pair.receive.currentState.verificationMatched)
        XCTAssertEqual(pair.settlement.settleCallCount, 1)
        XCTAssertTrue(pair.receivePhases.contains(.receiving))
    }

    func testReceiverDropsACheckWhenThePayerGoesQuiet() async throws {
        let pair = makePair(
            requestId: "req-quiet",
            receiverName: "Booth",
            payerName: "Gina",
            verifyRetryIntervalMs: 60_000,
            verifyStaleTimeoutMs: 400
        )
        defer { pair.stop() }
        try await pair.discoverAndSelect()
        try await waitUntil(timeoutSeconds: 2.5) { pair.receive.currentState.phase == .verifying }
        try await waitUntil(timeoutSeconds: 2.5) { pair.receive.currentState.phase == .broadcasting }
        XCTAssertTrue(pair.receive.currentState.emojiIndexes.isEmpty)
    }

    func testLeavingTheCheckFreesTheReceiver() async throws {
        let pair = makePair(requestId: "req-back", receiverName: "Cart", payerName: "Hal")
        defer { pair.stop() }
        try await pair.discoverAndSelect()
        try await waitUntil(timeoutSeconds: 2.5) { pair.receive.currentState.phase == .verifying }
        try await waitUntil(timeoutSeconds: 2.5) { pair.send.currentState.phase == .verifying }

        pair.send.returnToNearbyList()
        XCTAssertEqual(pair.send.currentState.phase, .scanning)
        XCTAssertNil(pair.send.currentState.verificationStop)
        try await waitUntil(timeoutSeconds: 2.5) { pair.receive.currentState.phase == .broadcasting }
        XCTAssertTrue(pair.store.currentPeers.isEmpty)
    }

    func testExtremeBroadcastExpiryDoesNotCrashAndMalformedCreqIsRejected() throws {
        // Malformed empty-map creqA ("creqAqA") without a bitchat transport must be rejected.
        XCTAssertNil(PaymentRequestDecoder.cashuPaymentRequestSummary(from: "creqAqA"))

        let senderId = BitchatIdentity.generateRandom()
        let receiverId = BitchatIdentity.generateRandom()
        let transport = FakeMeshTransport(frameLimit: 182)
        let store = RememberedPeerStore(persistence: InMemoryRememberedPeerPersistence())
        let session = BitchatSendSession(
            identity: senderId,
            transport: transport,
            rememberedPeers: store
        )
        defer { session.stop() }
        XCTAssertTrue(session.startScanning(nickname: "Payer"))

        let creq = Nut18BitchatCodec.buildRequest(
            id: "req-max-exp",
            amount: 10,
            unit: "sat",
            mints: ["https://mint.example"],
            noisePublicKeyHex: receiverId.noisePublicKeyHex,
            signingPublicKeyHex: receiverId.signingPublicKeyHex
        )
        let peer = VerifiedPeerInfo(
            peerId: receiverId.peerId,
            nickname: "Peer",
            noisePublicKey: receiverId.noisePublicKey,
            signingPublicKey: receiverId.signingPublicKey,
            lastLinkId: "link-1",
            rssi: -50,
            hops: 0,
            lastSeenMs: 1_000
        )
        let payload = try XCTUnwrap(
            CashuPaymentRequestBroadcast(
                requestId: "req-max-exp",
                encodedRequest: creq,
                expiresAtEpochSec: Int64.max
            ).encode()
        )
        session.onCashuPaymentRequestBroadcast(peer: peer, payload: payload, hops: 0, rssi: -50)
        XCTAssertTrue(session.currentState.nearbyRequests.contains(where: { $0.requestId == "req-max-exp" }))
    }

    func testNonCashuBitchatPeerEstablishingNoiseDoesNotMarkReceiverConnected() async throws {
        let receiverId = BitchatIdentity.generateRandom()
        let chatPeerId = BitchatIdentity.generateRandom()
        let receiverTransport = FakeMeshTransport(frameLimit: 182)
        let chatTransport = FakeMeshTransport(frameLimit: 182)
        FakeMeshTransport.connect(receiverTransport, chatTransport, rssi: -50)

        let receive = BitchatReceiveSession(
            identity: receiverId,
            transport: receiverTransport,
            settlementHandler: StubSettlementHandler(
                result: .accepted(
                    amountReceived: 10,
                    unit: "sat",
                    sourceMint: "https://mint.example",
                    settlementMint: "https://mint.example",
                    transactionId: "tx-coexist"
                )
            ),
            controlRetryDelayMs: 40
        )
        final class ChatPeerObserver: MeshRouterCallbacks, @unchecked Sendable {
            private let lock = NSLock()
            private var _payloads: [BitchatNoisePayload] = []
            var payloads: [BitchatNoisePayload] { lock.withLock { _payloads } }
            func onNoisePayloadReceived(peerId: String, remoteStaticPublicKey: Data, payload: BitchatNoisePayload) {
                lock.withLock { _payloads.append(payload) }
            }
        }
        let observer = ChatPeerObserver()
        let chatRouter = MeshPacketRouter(identity: chatPeerId, transport: chatTransport, callbacks: observer)
        defer {
            chatRouter.stop()
            receive.stop()
        }

        let creq = Nut18BitchatCodec.buildRequest(
            id: "req-mesh-coexist",
            amount: 10,
            unit: "sat",
            mints: ["https://mint.example"],
            noisePublicKeyHex: receiverId.noisePublicKeyHex,
            signingPublicKeyHex: receiverId.signingPublicKeyHex
        )
        XCTAssertTrue(receive.start(requestId: "req-mesh-coexist", encodedRequest: creq, unit: "sat", nickname: "Calm Orchid"))
        XCTAssertTrue(chatRouter.start())
        chatRouter.setNickname("chat-node")
        chatRouter.broadcastAnnounce()
        try await Task.sleep(nanoseconds: 80_000_000)

        _ = try chatRouter.initiateNoiseHandshake(peerId: receiverId.peerId)
        try await waitUntil(timeoutSeconds: 2.5) { chatRouter.hasEstablishedNoise(receiverId.peerId) }
        try await Task.sleep(nanoseconds: 200_000_000)

        XCTAssertEqual(receive.currentState.phase, .broadcasting)
        XCTAssertNil(receive.currentState.senderPeerId)
        XCTAssertNil(receive.currentState.senderNickname)
        XCTAssertFalse(observer.payloads.contains { $0.type == .cashuPaymentOffer })
    }

    func test509ByteAttLimitCompletesPaymentWithoutOversizedFrames() async throws {
        let receiverId = BitchatIdentity.generateRandom()
        let senderId = BitchatIdentity.generateRandom()
        let receiverTransport = FakeMeshTransport(frameLimit: 509)
        let senderTransport = FakeMeshTransport(frameLimit: 509)
        FakeMeshTransport.connect(receiverTransport, senderTransport, rssi: -50)

        let settlement = StubSettlementHandler(
            result: .accepted(
                amountReceived: 100,
                unit: "sat",
                sourceMint: "https://mint.example.com/bitcoin",
                settlementMint: "https://mint.example.com/bitcoin",
                transactionId: "tx-509"
            )
        )
        let receive = BitchatReceiveSession(
            identity: receiverId,
            transport: receiverTransport,
            settlementHandler: settlement,
            controlRetryDelayMs: 40
        )
        let send = BitchatSendSession(
            identity: senderId,
            transport: senderTransport,
            rememberedPeers: RememberedPeerStore(persistence: InMemoryRememberedPeerPersistence()),
            handshakeTimeoutMs: 3_000,
            handshakeRetryIntervalMs: 150,
            receiptTimeoutMs: 3_000,
            tokenRetryIntervalMs: 150,
            controlRetryDelayMs: 40
        )
        defer {
            receive.stop()
            send.stop()
        }

        let reqId = "req-mtu-509-offer-test"
        let creq = Nut18BitchatCodec.buildRequest(
            id: reqId,
            amount: 100,
            unit: "sat",
            mints: ["https://mint.example.com/bitcoin"],
            description: "Espresso and croissant",
            noisePublicKeyHex: receiverId.noisePublicKeyHex,
            signingPublicKeyHex: receiverId.signingPublicKeyHex
        )
        XCTAssertTrue(send.startScanning(nickname: "Bob"))
        XCTAssertTrue(receive.start(requestId: reqId, encodedRequest: creq, unit: "sat", nickname: "Cafe iOS"))
        try await waitUntil(timeoutSeconds: 3.0) {
            send.currentState.nearbyRequests.contains(where: { $0.requestId == reqId })
        }
        send.selectReceiver(requestId: reqId)
        try await waitUntil(timeoutSeconds: 3.0) { send.currentState.phase == .verifying }
        XCTAssertTrue(send.confirmEmojiMatch())
        try await waitUntil(timeoutSeconds: 3.0) { send.currentState.phase == .readyToConfirm }

        let ok = try await send.deliverToken(
            token: "cashuBo2F0_509_test",
            amount: 100,
            unit: "sat",
            mintUrl: "https://mint.example.com/bitcoin"
        )
        XCTAssertTrue(ok)
        try await waitUntil(timeoutSeconds: 2.5) { receive.currentState.phase == .success }
        XCTAssertGreaterThan(receiverTransport.maxObservedFrameBytes, 0)
        XCTAssertLessThanOrEqual(receiverTransport.maxObservedFrameBytes, 509)
        XCTAssertGreaterThan(senderTransport.maxObservedFrameBytes, 0)
        XCTAssertLessThanOrEqual(senderTransport.maxObservedFrameBytes, 509)
    }

    // MARK: - Pair fixture

    private final class PhaseLog<Phase: Equatable>: @unchecked Sendable {
        private let lock = NSLock()
        private var phases: [Phase] = []
        func append(_ phase: Phase) { lock.withLock { if phases.last != phase { phases.append(phase) } } }
        func contains(_ phase: Phase) -> Bool { lock.withLock { phases.contains(phase) } }
    }

    private struct NearbyPair {
        let receiverId: BitchatIdentity
        let receiverTransport: FakeMeshTransport
        let senderTransport: FakeMeshTransport
        let settlement: StubSettlementHandler
        let store: RememberedPeerStore
        let receive: BitchatReceiveSession
        let send: BitchatSendSession
        let requestId: String
        let payerName: String
        let receiverName: String
        let encodedRequest: String
        let sendLog = PhaseLog<BitchatSendPhase>()
        let receiveLog = PhaseLog<BitchatReceivePhase>()
        var cancellables: [AnyCancellable] = []

        var sendPhases: PhaseLog<BitchatSendPhase> { sendLog }
        var receivePhases: PhaseLog<BitchatReceivePhase> { receiveLog }

        func discoverAndSelect() async throws {
            let deadline = Date().addingTimeInterval(waitLimitSeconds)
            while !send.currentState.nearbyRequests.contains(where: { $0.requestId == requestId }) {
                guard Date() < deadline else {
                    XCTFail("receiver never appeared")
                    return
                }
                try await Task.sleep(nanoseconds: 25_000_000)
            }
            send.selectReceiver(requestId: requestId)
        }

        func stop() {
            cancellables.forEach { $0.cancel() }
            send.stop()
            receive.stop()
        }
    }

    private func makePair(
        requestId: String,
        receiverName: String,
        payerName: String,
        receiverId: BitchatIdentity = BitchatIdentity.generateRandom(),
        store: RememberedPeerStore = RememberedPeerStore(persistence: InMemoryRememberedPeerPersistence()),
        verifyRetryIntervalMs: Int64 = 150,
        verifyStaleTimeoutMs: Int64 = 4_000,
        handshakeTimeoutMs: Int64 = 3_000,
        handshakeRetryIntervalMs: Int64 = 150,
        clockMs: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
    ) -> NearbyPair {
        let senderId = BitchatIdentity.generateRandom()
        let senderTransport = FakeMeshTransport(frameLimit: 182)
        let receiverTransport = FakeMeshTransport(frameLimit: 182)
        FakeMeshTransport.connect(senderTransport, receiverTransport, rssi: -50)
        let settlement = StubSettlementHandler(
            result: .accepted(
                amountReceived: 1,
                unit: "sat",
                sourceMint: "https://mint.example",
                settlementMint: "https://mint.example",
                transactionId: "tx-\(requestId)"
            )
        )
        let receive = BitchatReceiveSession(
            identity: receiverId,
            transport: receiverTransport,
            settlementHandler: settlement,
            controlRetryDelayMs: 40,
            verifyStaleTimeoutMs: verifyStaleTimeoutMs,
            clockMs: clockMs
        )
        let send = BitchatSendSession(
            identity: senderId,
            transport: senderTransport,
            rememberedPeers: store,
            handshakeTimeoutMs: handshakeTimeoutMs,
            handshakeRetryIntervalMs: handshakeRetryIntervalMs,
            receiptTimeoutMs: 3_000,
            tokenRetryIntervalMs: 150,
            verifyRetryIntervalMs: verifyRetryIntervalMs,
            controlRetryDelayMs: 40,
            clockMs: clockMs
        )
        let creq = Nut18BitchatCodec.buildRequest(
            id: requestId,
            amount: nil,
            unit: "sat",
            mints: ["https://mint.example"],
            noisePublicKeyHex: receiverId.noisePublicKeyHex,
            signingPublicKeyHex: receiverId.signingPublicKeyHex
        )
        var pair = NearbyPair(
            receiverId: receiverId,
            receiverTransport: receiverTransport,
            senderTransport: senderTransport,
            settlement: settlement,
            store: store,
            receive: receive,
            send: send,
            requestId: requestId,
            payerName: payerName,
            receiverName: receiverName,
            encodedRequest: creq
        )
        let sendLog = pair.sendLog
        let receiveLog = pair.receiveLog
        pair.cancellables.append(send.statePublisher.sink { sendLog.append($0.phase) })
        pair.cancellables.append(receive.statePublisher.sink { receiveLog.append($0.phase) })
        XCTAssertTrue(receive.start(requestId: requestId, encodedRequest: creq, unit: "sat", nickname: receiverName))
        XCTAssertTrue(send.startScanning(nickname: payerName))
        return pair
    }

    func testChoosingTheSameReceiverAgainConnectsWithoutWaitingForARetry() async throws {
        let pair = makePair(
            requestId: "req-again",
            receiverName: "Barista",
            payerName: "Alice",
            handshakeTimeoutMs: 12_000,
            handshakeRetryIntervalMs: 30_000
        )
        defer { pair.stop() }
        try await matchAndSettle(pair)

        pair.send.returnToNearbyList()
        pair.send.selectReceiver(requestId: pair.requestId)

        // waitUntil allows 20 s, less than one retry interval.
        try await waitUntil(timeoutSeconds: 2.5) { pair.send.currentState.phase == .readyToConfirm }
        let ok = try await pair.send.deliverToken(token: "cashuBagain", amount: 21, unit: "sat", mintUrl: nil)
        XCTAssertTrue(ok)
        XCTAssertEqual(pair.settlement.settleCallCount, 1)
    }

    // MARK: - Waiting before paying

    /// The wall clock plus an offset a test can move, or stop.
    private final class OffsetClock: @unchecked Sendable {
        private let lock = NSLock()
        private var offsetMs: Int64 = 0
        private var stoppedAtMs: Int64?
        private var wallMs: Int64 { Int64(Date().timeIntervalSince1970 * 1000) + offsetMs }
        func now() -> Int64 { lock.withLock { stoppedAtMs ?? wallMs } }
        func advance(by deltaMs: Int64) { lock.withLock { offsetMs += deltaMs } }
        func stop() { lock.withLock { stoppedAtMs = wallMs } }
    }

    private func matchAndSettle(_ pair: NearbyPair) async throws {
        try await pair.discoverAndSelect()
        try await waitUntil(timeoutSeconds: 2.5) { pair.receive.currentState.phase == .verifying }
        XCTAssertTrue(pair.send.confirmEmojiMatch())
        // MATCHED is repeated a few times; those must not land after the clock moved and look like activity.
        try await Task.sleep(nanoseconds: 400_000_000)
    }

    /// Lets the receiver's housekeeping run once after the clock moved.
    private func awaitReceiverHousekeeping() async throws {
        try await Task.sleep(nanoseconds: UInt64(BitchatBleConstants.requestRebroadcastIntervalMs + 500) * 1_000_000)
    }

    func testPayerWaitingOnThePayScreenKeepsItsSessionAndThePaymentArrives() async throws {
        let clock = OffsetClock()
        let pair = makePair(requestId: "req-wait", receiverName: "Barista", payerName: "Alice", clockMs: { clock.now() })
        defer { pair.stop() }
        try await matchAndSettle(pair)

        clock.advance(by: 30_000)
        try await awaitReceiverHousekeeping()

        let ok = try await pair.send.deliverToken(token: "cashuBwaited", amount: 21, unit: "sat", mintUrl: nil)
        XCTAssertTrue(ok)
        XCTAssertTrue(pair.send.currentState.receiptAcknowledged)
        XCTAssertEqual(pair.settlement.settleCallCount, 1)
    }

    func testPayerReconnectsBeforeSendingWhenTheReceiverDroppedItsSession() async throws {
        let clock = OffsetClock()
        let pair = makePair(requestId: "req-dropped", receiverName: "Barista", payerName: "Alice", clockMs: { clock.now() })
        defer { pair.stop() }
        try await matchAndSettle(pair)

        // Past the receiver's limit for a selected payer: its side of the session is gone.
        clock.advance(by: 300_000)
        try await awaitReceiverHousekeeping()

        let ok = try await pair.send.deliverToken(token: "cashuBreconnected", amount: 21, unit: "sat", mintUrl: nil)
        XCTAssertTrue(ok)
        XCTAssertTrue(pair.send.currentState.receiptAcknowledged)
        XCTAssertEqual(pair.settlement.settleCallCount, 1)
    }

    func testNoEcashIsSentWhenAQuietReceiverCannotBeReached() async throws {
        let clock = OffsetClock()
        let pair = makePair(
            requestId: "req-gone",
            receiverName: "Barista",
            payerName: "Alice",
            handshakeTimeoutMs: 1_500,
            clockMs: { clock.now() }
        )
        defer { pair.stop() }
        try await matchAndSettle(pair)

        clock.advance(by: 30_000)
        pair.senderTransport.loseAllSends = true

        let ok = try await pair.send.deliverToken(token: "cashuBunsent", amount: 21, unit: "sat", mintUrl: nil)
        XCTAssertFalse(ok)
        XCTAssertEqual(pair.send.currentState.phase, .failure)
        pair.senderTransport.loseAllSends = false
        try await Task.sleep(nanoseconds: 500_000_000)
        XCTAssertEqual(pair.settlement.settleCallCount, 0)
    }

    func testReceiverThatStoppedAskingTurnsAWaitingPayerDown() async throws {
        let clock = OffsetClock()
        let pair = makePair(requestId: "req-old", receiverName: "Barista", payerName: "Alice", clockMs: { clock.now() })
        defer { pair.stop() }
        try await matchAndSettle(pair)
        let replacement = Nut18BitchatCodec.buildRequest(
            id: "req-new",
            amount: 30,
            unit: "sat",
            mints: ["https://mint.example"],
            noisePublicKeyHex: pair.receiverId.noisePublicKeyHex,
            signingPublicKeyHex: pair.receiverId.signingPublicKeyHex
        )
        // The withdrawal itself is lost on the way: only asking the receiver finds out.
        pair.receiverTransport.loseFrame = { Self.type(of: $0) == .cashuPaymentCancel }
        XCTAssertTrue(pair.receive.start(requestId: "req-new", encodedRequest: replacement, unit: "sat", nickname: "Barista"))

        clock.advance(by: 12_000)

        let ok = try await pair.send.deliverToken(token: "cashuBstale", amount: 21, unit: "sat", mintUrl: nil)
        XCTAssertFalse(ok)
        XCTAssertEqual(pair.send.currentState.phase, .failure)
        XCTAssertEqual(pair.send.currentState.rejection, .requestInactive)
        XCTAssertEqual(pair.settlement.settleCallCount, 0)
    }

    private static func type(of frame: Data) -> BitchatMessageType? {
        BitchatBinaryProtocol.decode(frame).flatMap { BitchatMessageType(rawValue: $0.type) }
    }

    func testPayerOnThePayScreenIsToldWhenTheReceiverClosesItsRequest() async throws {
        let pair = makePair(requestId: "req-closed", receiverName: "Barista", payerName: "Alice")
        defer { pair.stop() }
        try await matchAndSettle(pair)

        pair.receive.stop()

        try await waitUntil(timeoutSeconds: 1) { pair.send.currentState.phase == .failure }
        XCTAssertEqual(pair.send.currentState.rejection, .requestInactive)
        XCTAssertNil(pair.send.currentState.verificationStop)
        XCTAssertTrue(pair.send.currentState.nearbyRequests.isEmpty)
    }

    func testRequestWithdrawnWhileTheTokenIsPreparedNamesTheReasonOnceTheEcashIsBack() async throws {
        let pair = makePair(requestId: "req-late", receiverName: "Barista", payerName: "Alice")
        defer { pair.stop() }
        try await matchAndSettle(pair)

        pair.receive.stop()
        try await waitUntil(timeoutSeconds: 1) { pair.send.currentState.phase == .failure }
        do {
            _ = try await pair.send.deliverToken(
                token: "cashuBlate", amount: 21, unit: "sat", mintUrl: nil, deferRejection: true
            )
            XCTFail("a withdrawn request must not be paid")
        } catch {}
        pair.send.finalizeRejectedDelivery(outcome: .reclaimed)

        XCTAssertEqual(pair.send.currentState.rejection, .requestInactive)
        XCTAssertTrue(pair.send.currentState.fundsReclaimed)
        XCTAssertEqual(pair.settlement.settleCallCount, 0)
    }

    func testReceiverThatClosesAfterTheEcashWentOutDoesNotTurnItIntoAFailure() async throws {
        let pair = makePair(requestId: "req-sent", receiverName: "Barista", payerName: "Alice")
        defer { pair.stop() }
        try await matchAndSettle(pair)
        pair.receiverTransport.loseFrame = { Self.type(of: $0) == .noiseEncrypted }
        let delivery = Task {
            try await pair.send.deliverToken(token: "cashuBsent", amount: 21, unit: "sat", mintUrl: nil)
        }
        try await waitUntil(timeoutSeconds: 2) { pair.settlement.settleCallCount == 1 }
        pair.receive.stop()
        try await Task.sleep(nanoseconds: 200_000_000)

        XCTAssertEqual(pair.send.currentState.phase, .waitingReceipt)
        delivery.cancel()
    }

    func testReceiverThatClosesWhileTheEcashGoesOutDoesNotTurnItIntoAFailure() async throws {
        let pair = makePair(requestId: "req-crossing", receiverName: "Barista", payerName: "Alice")
        defer { pair.stop() }
        try await matchAndSettle(pair)
        // The request is withdrawn while the first token packet is on the air.
        var closed = false
        pair.senderTransport.loseFrame = { frame in
            if !closed, Self.type(of: frame) == .noiseEncrypted {
                closed = true
                pair.receive.stop()
                Thread.sleep(forTimeInterval: 0.15)
            }
            return false
        }
        let delivery = Task {
            try await pair.send.deliverToken(token: "cashuBsent", amount: 21, unit: "sat", mintUrl: nil)
        }
        try await waitUntil(timeoutSeconds: 2) { closed && pair.send.currentState.phase != .sending }
        try await Task.sleep(nanoseconds: 200_000_000)

        XCTAssertEqual(pair.send.currentState.phase, .waitingReceipt)
        XCTAssertNil(pair.send.currentState.rejection)
        delivery.cancel()
    }

    func testLeavingThePayScreenFreesTheReceiverAtOnce() async throws {
        let clock = OffsetClock()
        let pair = makePair(requestId: "req-leave", receiverName: "Barista", payerName: "Alice", clockMs: { clock.now() })
        defer { pair.stop() }
        try await matchAndSettle(pair)
        try await waitUntil(timeoutSeconds: 1) { pair.receive.currentState.phase == .connected }

        // The release of a silent payer runs on this clock, so only being told can free the receiver.
        clock.stop()
        pair.send.returnToNearbyList()

        try await waitUntil(timeoutSeconds: 1) { pair.receive.currentState.phase == .broadcasting }
        XCTAssertNil(pair.receive.currentState.senderPeerId)
    }

    func testClosingTheSheetOnThePayScreenFreesTheReceiverAtOnce() async throws {
        let clock = OffsetClock()
        let pair = makePair(requestId: "req-shut", receiverName: "Barista", payerName: "Alice", clockMs: { clock.now() })
        defer { pair.stop() }
        try await matchAndSettle(pair)
        try await waitUntil(timeoutSeconds: 1) { pair.receive.currentState.phase == .connected }

        // The release of a silent payer runs on this clock, so only being told can free the receiver.
        clock.stop()
        pair.send.stop()

        try await waitUntil(timeoutSeconds: 1) { pair.receive.currentState.phase == .broadcasting }
    }

    func testPayerThatVanishedIsNoLongerShownAsConnectedAndOneThatWaitsStillIs() async throws {
        let clock = OffsetClock()
        let pair = makePair(requestId: "req-vanish", receiverName: "Barista", payerName: "Alice", clockMs: { clock.now() })
        defer { pair.stop() }
        try await matchAndSettle(pair)
        try await waitUntil(timeoutSeconds: 1) { pair.receive.currentState.phase == .connected }

        try await Task.sleep(nanoseconds: UInt64(
            BitchatBleConstants.announceIntervalMs + BitchatBleConstants.requestRebroadcastIntervalMs
        ) * 1_000_000)
        XCTAssertEqual(pair.receive.currentState.phase, .connected)

        pair.senderTransport.loseAllSends = true
        clock.advance(by: 16_000)
        try await waitUntil(timeoutSeconds: 5) { pair.receive.currentState.phase == .broadcasting }

        // It was only out of reach: its payment is still taken.
        pair.senderTransport.loseAllSends = false
        let ok = try await pair.send.deliverToken(token: "cashuBback", amount: 21, unit: "sat", mintUrl: nil)
        XCTAssertTrue(ok)
        XCTAssertEqual(pair.settlement.settleCallCount, 1)
    }

    private func waitUntil(timeoutSeconds: TimeInterval, condition: @escaping () -> Bool) async throws {
        let deadline = Date().addingTimeInterval(max(timeoutSeconds, waitLimitSeconds))
        while !condition() {
            if Date() >= deadline {
                XCTFail("Timed out waiting for condition")
                return
            }
            try await Task.sleep(nanoseconds: 25_000_000)
        }
    }

    func testDeferredRejectionRespectsReclaimOutcome() async throws {
        let receiverId = BitchatIdentity.generateRandom()
        let senderId = BitchatIdentity.generateRandom()
        let receiverTransport = FakeMeshTransport(frameLimit: 509)
        let senderTransport = FakeMeshTransport(frameLimit: 509)
        FakeMeshTransport.connect(receiverTransport, senderTransport, rssi: -50)

        let settlement = StubSettlementHandler(
            result: .rejected(message: "Could not claim", reason: .notClaimed)
        )
        let receive = BitchatReceiveSession(
            identity: receiverId,
            transport: receiverTransport,
            settlementHandler: settlement,
            controlRetryDelayMs: 40
        )
        let send = BitchatSendSession(
            identity: senderId,
            transport: senderTransport,
            rememberedPeers: RememberedPeerStore(persistence: InMemoryRememberedPeerPersistence()),
            handshakeTimeoutMs: 3_000,
            handshakeRetryIntervalMs: 150,
            receiptTimeoutMs: 3_000,
            tokenRetryIntervalMs: 150,
            controlRetryDelayMs: 40
        )
        defer {
            receive.stop()
            send.stop()
        }

        let reqId = "req-defer-reclaim"
        let creq = Nut18BitchatCodec.buildRequest(
            id: reqId,
            amount: 50,
            unit: "sat",
            noisePublicKeyHex: receiverId.noisePublicKeyHex,
            signingPublicKeyHex: receiverId.signingPublicKeyHex
        )
        XCTAssertTrue(send.startScanning(nickname: "Payer"))
        XCTAssertTrue(receive.start(requestId: reqId, encodedRequest: creq, unit: "sat", nickname: "Merchant"))
        try await waitUntil(timeoutSeconds: 3.0) { send.currentState.nearbyRequests.contains(where: { $0.requestId == reqId }) }
        send.selectReceiver(requestId: reqId)
        try await waitUntil(timeoutSeconds: 3.0) { send.currentState.phase == .verifying }
        XCTAssertTrue(send.confirmEmojiMatch())
        try await waitUntil(timeoutSeconds: 3.0) { send.currentState.phase == .readyToConfirm }

        let ok = try await send.deliverToken(
            token: "cashuB_claimed_then_rejected",
            amount: 50,
            unit: "sat",
            mintUrl: "https://mint.example",
            deferRejection: true
        )
        XCTAssertFalse(ok)
        XCTAssertEqual(send.currentState.phase, .waitingReceipt)
        XCTAssertNil(send.currentState.rejection)

        send.finalizeRejectedDelivery(outcome: .alreadyClaimed)
        XCTAssertEqual(send.currentState.phase, .failure)
        XCTAssertTrue(send.currentState.fundsAlreadyClaimed)
        XCTAssertFalse(send.currentState.fundsReclaimed)
        XCTAssertNil(send.currentState.rejection)
        XCTAssertEqual(NearbyPresentation.statusTitle(for: send.currentState), NearbyCopy.alreadyClaimed)
        XCTAssertTrue(NearbyPresentation.isTerminalFailure(send.currentState))
    }

    func testReceiverRejectsUnsolicitedAndPrevalidationFailedTokensAndStaysArmed() async throws {
        let receiverId = BitchatIdentity.generateRandom()
        let unsolicitedId = BitchatIdentity.generateRandom()
        let legitSenderId = BitchatIdentity.generateRandom()

        let receiverTransport = FakeMeshTransport(frameLimit: 509)
        let unsolicitedTransport = FakeMeshTransport(frameLimit: 509)
        let legitTransport = FakeMeshTransport(frameLimit: 509)
        FakeMeshTransport.connect(receiverTransport, unsolicitedTransport, rssi: -50)

        let settlement = StubSettlementHandler(
            result: .accepted(
                amountReceived: 50,
                unit: "sat",
                sourceMint: "https://mint.example",
                settlementMint: "https://mint.example",
                transactionId: "tx-ok"
            ),
            prevalidateHandler: { _, token in
                token.contains("unknown-mint") ? .termsNotMet : nil
            }
        )
        let receive = BitchatReceiveSession(
            identity: receiverId,
            transport: receiverTransport,
            settlementHandler: settlement,
            controlRetryDelayMs: 40
        )

        final class ReceiptCollector: MeshRouterCallbacks, @unchecked Sendable {
            private let lock = NSLock()
            private var _reasons: [PaymentReceiptReason?] = []
            var reasons: [PaymentReceiptReason?] { lock.withLock { _reasons } }
            func onNoisePayloadReceived(peerId: String, remoteStaticPublicKey: Data, payload: BitchatNoisePayload) {
                if payload.type == .cashuPaymentReceipt,
                   let r = CashuPaymentReceiptPayload.decode(payload.body) {
                    lock.withLock { _reasons.append(r.reason) }
                }
            }
        }
        let collector = ReceiptCollector()
        let unsolicitedRouter = MeshPacketRouter(
            identity: unsolicitedId,
            transport: unsolicitedTransport,
            callbacks: collector
        )
        let send = BitchatSendSession(
            identity: legitSenderId,
            transport: legitTransport,
            rememberedPeers: RememberedPeerStore(persistence: InMemoryRememberedPeerPersistence()),
            handshakeTimeoutMs: 3_000,
            handshakeRetryIntervalMs: 150,
            receiptTimeoutMs: 3_000,
            tokenRetryIntervalMs: 150,
            controlRetryDelayMs: 40
        )
        defer {
            unsolicitedRouter.stop()
            send.stop()
            receive.stop()
        }

        let reqId = "req-unsolicited-guard"
        let creq = Nut18BitchatCodec.buildRequest(
            id: reqId,
            amount: 50,
            unit: "sat",
            noisePublicKeyHex: receiverId.noisePublicKeyHex,
            signingPublicKeyHex: receiverId.signingPublicKeyHex
        )
        XCTAssertTrue(receive.start(requestId: reqId, encodedRequest: creq, unit: "sat", nickname: "Shop"))
        XCTAssertTrue(unsolicitedRouter.start())
        _ = try unsolicitedRouter.initiateNoiseHandshake(peerId: receiverId.peerId)
        try await waitUntil(timeoutSeconds: 2.5) { unsolicitedRouter.hasEstablishedNoise(receiverId.peerId) }

        let tok1 = try XCTUnwrap(CashuPaymentTokenPayload(requestId: reqId, token: "cashuB_unsolicited").encode())
        _ = unsolicitedRouter.sendNoisePayload(peerId: receiverId.peerId, payload: BitchatNoisePayload(type: .cashuPaymentToken, body: tok1))
        try await waitUntil(timeoutSeconds: 2.5) { collector.reasons.contains(.requestInactive) }
        XCTAssertEqual(settlement.settleCallCount, 0)
        XCTAssertEqual(receive.currentState.phase, .broadcasting)

        let sel = try XCTUnwrap(CashuPaymentSelectPayload(requestId: reqId).encode())
        _ = unsolicitedRouter.sendNoisePayload(peerId: receiverId.peerId, payload: BitchatNoisePayload(type: .cashuPaymentSelect, body: sel))
        try await Task.sleep(nanoseconds: 100_000_000)
        let tok2 = try XCTUnwrap(CashuPaymentTokenPayload(requestId: reqId, token: "cashuB_unknown-mint").encode())
        _ = unsolicitedRouter.sendNoisePayload(peerId: receiverId.peerId, payload: BitchatNoisePayload(type: .cashuPaymentToken, body: tok2))
        try await waitUntil(timeoutSeconds: 2.5) { collector.reasons.contains(.termsNotMet) }
        XCTAssertEqual(settlement.settleCallCount, 0)

        XCTAssertTrue(send.startScanning(nickname: "Legit"))
        FakeMeshTransport.connect(receiverTransport, legitTransport, rssi: -52)
        try await waitUntil(timeoutSeconds: 3.0) { send.currentState.nearbyRequests.contains(where: { $0.requestId == reqId }) }
        send.selectReceiver(requestId: reqId)
        try await waitUntil(timeoutSeconds: 3.0) { send.currentState.phase == .verifying }
        XCTAssertTrue(send.confirmEmojiMatch())
        try await waitUntil(timeoutSeconds: 3.0) { send.currentState.phase == .readyToConfirm }
        let ok = try await send.deliverToken(token: "cashuB_legit", amount: 50, unit: "sat", mintUrl: "https://mint.example")
        XCTAssertTrue(ok)
        try await waitUntil(timeoutSeconds: 2.5) { receive.currentState.phase == .success }
        XCTAssertEqual(settlement.settleCallCount, 1)
    }

    func testMismatchedSigningKeyAnnounceAndLeaveDoNotDisruptAuthenticatedPeer() async throws {
        let receiverId = BitchatIdentity.generateRandom()
        let otherSigner = BitchatIdentity.generateRandom()
        let senderId = BitchatIdentity.generateRandom()
        let receiverTransport = FakeMeshTransport(frameLimit: 509)
        let senderTransport = FakeMeshTransport(frameLimit: 509)
        FakeMeshTransport.connect(receiverTransport, senderTransport, rssi: -50)

        let settlement = StubSettlementHandler(
            result: .accepted(
                amountReceived: 33,
                unit: "sat",
                sourceMint: "https://mint.example",
                settlementMint: "https://mint.example",
                transactionId: "tx-auth"
            )
        )
        let store = RememberedPeerStore(persistence: InMemoryRememberedPeerPersistence())
        let receive = BitchatReceiveSession(
            identity: receiverId,
            transport: receiverTransport,
            settlementHandler: settlement,
            controlRetryDelayMs: 40
        )
        let send = BitchatSendSession(
            identity: senderId,
            transport: senderTransport,
            rememberedPeers: store,
            handshakeTimeoutMs: 3_000,
            handshakeRetryIntervalMs: 150,
            receiptTimeoutMs: 3_000,
            tokenRetryIntervalMs: 150,
            controlRetryDelayMs: 40
        )
        defer {
            receive.stop()
            send.stop()
        }

        XCTAssertTrue(send.startScanning(nickname: "Payer"))

        let mismatchedAnnouncePayload = try XCTUnwrap(
            BitchatIdentityAnnouncement(
                nickname: "Other",
                noisePublicKey: receiverId.noisePublicKey,
                signingPublicKey: otherSigner.signingPublicKey
            ).encode()
        )
        var mismatchedAnnounce = BitchatPacket(
            version: 1,
            type: BitchatMessageType.announce.rawValue,
            senderID: receiverId.peerIdBytes,
            recipientID: nil,
            timestamp: UInt64(Date().timeIntervalSince1970 * 1000),
            payload: mismatchedAnnouncePayload,
            ttl: 7
        )
        mismatchedAnnounce.signature = try XCTUnwrap(otherSigner.sign(try XCTUnwrap(mismatchedAnnounce.toBinaryDataForSigning())))
        senderTransport.injectInbound(data: try XCTUnwrap(BitchatBinaryProtocol.encode(mismatchedAnnounce, padding: false)), linkId: "other-link")
        try await Task.sleep(nanoseconds: 80_000_000)

        let realReqId = "req-real-peer"
        let realCreq = Nut18BitchatCodec.buildRequest(
            id: realReqId,
            amount: 33,
            unit: "sat",
            noisePublicKeyHex: receiverId.noisePublicKeyHex,
            signingPublicKeyHex: receiverId.signingPublicKeyHex
        )
        XCTAssertTrue(receive.start(requestId: realReqId, encodedRequest: realCreq, unit: "sat", nickname: "Real Peer"))
        try await waitUntil(timeoutSeconds: 3.0) { send.currentState.nearbyRequests.contains(where: { $0.requestId == realReqId }) }

        send.selectReceiver(requestId: realReqId)
        try await waitUntil(timeoutSeconds: 3.0) { send.currentState.phase == .verifying }
        XCTAssertTrue(send.confirmEmojiMatch())
        try await waitUntil(timeoutSeconds: 3.0) { send.currentState.phase == .readyToConfirm }
        XCTAssertEqual(send.currentState.confirmedOffer?.displayName, "Real Peer")

        var mismatchedLeave = BitchatPacket(
            version: 1,
            type: BitchatMessageType.leave.rawValue,
            senderID: receiverId.peerIdBytes,
            recipientID: nil,
            timestamp: UInt64(Date().timeIntervalSince1970 * 1000),
            payload: Data(),
            ttl: 7
        )
        mismatchedLeave.signature = try XCTUnwrap(otherSigner.sign(try XCTUnwrap(mismatchedLeave.toBinaryDataForSigning())))
        senderTransport.injectInbound(data: try XCTUnwrap(BitchatBinaryProtocol.encode(mismatchedLeave, padding: false)), linkId: "other-link")
        try await Task.sleep(nanoseconds: 100_000_000)

        let ok = try await send.deliverToken(token: "cashuB_after_leave", amount: 33, unit: "sat", mintUrl: "https://mint.example")
        XCTAssertTrue(ok)
        try await waitUntil(timeoutSeconds: 2.5) { receive.currentState.phase == .success }
    }

    func testReceiverRejectsVerifyStartedWithoutPriorSelectOrOnStaleSession() async throws {
        final class FakeClock: @unchecked Sendable {
            private let lock = NSLock()
            private var nowMs: Int64
            init(_ initial: Int64) { self.nowMs = initial }
            func now() -> Int64 { lock.withLock { nowMs } }
            func advance(by deltaMs: Int64) { lock.withLock { nowMs += deltaMs } }
        }
        final class NoopCallbacks: MeshRouterCallbacks, @unchecked Sendable {}

        let clock = FakeClock(10_000)
        let receiverId = BitchatIdentity.generateRandom()
        let peerId = BitchatIdentity.generateRandom()
        let receiverTransport = FakeMeshTransport(frameLimit: 182)
        let peerTransport = FakeMeshTransport(frameLimit: 182)
        FakeMeshTransport.connect(receiverTransport, peerTransport, rssi: -50)

        let receiveSession = BitchatReceiveSession(
            identity: receiverId,
            transport: receiverTransport,
            settlementHandler: StubSettlementHandler(result: .rejected(message: "unused")),
            maxVerifySessionAgeMs: 5_000,
            clockMs: { clock.now() }
        )
        let noopCallbacks = NoopCallbacks()
        let peerRouter = MeshPacketRouter(
            identity: peerId,
            transport: peerTransport,
            callbacks: noopCallbacks,
            clockMs: { clock.now() }
        )
        defer {
            peerRouter.stop()
            receiveSession.stop()
        }

        let reqId = "req-verify-freshness"
        let creq = Nut18BitchatCodec.buildRequest(
            id: reqId,
            amount: 10,
            unit: "sat",
            mints: ["https://mint.example"],
            noisePublicKeyHex: receiverId.noisePublicKeyHex,
            signingPublicKeyHex: receiverId.signingPublicKeyHex
        )
        XCTAssertTrue(receiveSession.start(requestId: reqId, encodedRequest: creq, unit: "sat", nickname: "Merchant"))
        XCTAssertTrue(peerRouter.start())
        _ = try peerRouter.initiateNoiseHandshake(peerId: receiverId.peerId)
        try await waitUntil(timeoutSeconds: 2.5) { peerRouter.hasEstablishedNoise(receiverId.peerId) }

        let payerNonce = NearbyEmojiCode.generateNonce()
        let handshakeHash = try XCTUnwrap(peerRouter.handshakeHash(receiverId.peerId))
        let sasCommit = NearbyEmojiCode.commitment(handshakeHash: handshakeHash, requestId: reqId, payerNonce: payerNonce)
        let startedBody = try XCTUnwrap(
            CashuPaymentVerifyPayload(
                requestId: reqId,
                status: .started,
                nonce: payerNonce
            ).encode()
        )
        peerRouter.sendNoisePayload(
            peerId: receiverId.peerId,
            payload: BitchatNoisePayload(type: .cashuPaymentVerify, body: startedBody)
        )
        try await Task.sleep(nanoseconds: 150_000_000)
        XCTAssertEqual(receiveSession.currentState.phase, .broadcasting)

        clock.advance(by: 6_000)
        let selectBody = try XCTUnwrap(CashuPaymentSelectPayload(requestId: reqId, sasCommit: sasCommit).encode())
        peerRouter.sendNoisePayload(
            peerId: receiverId.peerId,
            payload: BitchatNoisePayload(type: .cashuPaymentSelect, body: selectBody)
        )
        try await Task.sleep(nanoseconds: 100_000_000)
        peerRouter.sendNoisePayload(
            peerId: receiverId.peerId,
            payload: BitchatNoisePayload(type: .cashuPaymentVerify, body: startedBody)
        )
        try await Task.sleep(nanoseconds: 150_000_000)
        XCTAssertNotEqual(receiveSession.currentState.phase, .verifying)
    }

    func testReceiverRejectsMismatchedPayerNonceRevealAndIgnoresRecommit() async throws {
        final class OfferObserver: MeshRouterCallbacks, @unchecked Sendable {
            private let lock = NSLock()
            private var _offers: [CashuPaymentOfferPayload] = []
            var offers: [CashuPaymentOfferPayload] { lock.withLock { _offers } }

            func onNoisePayloadReceived(peerId: String, remoteStaticPublicKey: Data, payload: BitchatNoisePayload) {
                guard payload.type == .cashuPaymentOffer,
                      let offer = CashuPaymentOfferPayload.decode(payload.body)
                else { return }
                lock.withLock { _offers.append(offer) }
            }
        }

        let receiverId = BitchatIdentity.generateRandom()
        let peerId = BitchatIdentity.generateRandom()
        let receiverTransport = FakeMeshTransport(frameLimit: 182)
        let peerTransport = FakeMeshTransport(frameLimit: 182)
        FakeMeshTransport.connect(receiverTransport, peerTransport, rssi: -50)

        let receiveSession = BitchatReceiveSession(
            identity: receiverId,
            transport: receiverTransport,
            settlementHandler: StubSettlementHandler(result: .rejected(message: "unused"))
        )
        let observer = OfferObserver()
        let peerRouter = MeshPacketRouter(
            identity: peerId,
            transport: peerTransport,
            callbacks: observer
        )
        defer {
            peerRouter.stop()
            receiveSession.stop()
            withExtendedLifetime(observer) {}
        }

        let reqId = "req-payer-commit"
        let creq = Nut18BitchatCodec.buildRequest(
            id: reqId,
            amount: 21,
            unit: "sat",
            mints: ["https://mint.example"],
            noisePublicKeyHex: receiverId.noisePublicKeyHex,
            signingPublicKeyHex: receiverId.signingPublicKeyHex
        )
        XCTAssertTrue(receiveSession.start(requestId: reqId, encodedRequest: creq, unit: "sat", nickname: "Merchant"))
        XCTAssertTrue(peerRouter.start())
        _ = try peerRouter.initiateNoiseHandshake(peerId: receiverId.peerId)
        try await waitUntil(timeoutSeconds: 2.5) { peerRouter.hasEstablishedNoise(receiverId.peerId) }

        let handshakeHash = try XCTUnwrap(peerRouter.handshakeHash(receiverId.peerId))
        let originalNonce = Data(repeating: 0x11, count: 32)
        let alternateNonce = Data(repeating: 0x22, count: 32)
        let originalCommit = NearbyEmojiCode.commitment(handshakeHash: handshakeHash, requestId: reqId, payerNonce: originalNonce)
        let alternateCommit = NearbyEmojiCode.commitment(handshakeHash: handshakeHash, requestId: reqId, payerNonce: alternateNonce)

        let select1 = try XCTUnwrap(CashuPaymentSelectPayload(requestId: reqId, sasCommit: originalCommit).encode())
        peerRouter.sendNoisePayload(
            peerId: receiverId.peerId,
            payload: BitchatNoisePayload(type: .cashuPaymentSelect, body: select1)
        )
        try await waitUntil(timeoutSeconds: 2.5) { observer.offers.count == 1 }
        let receiverNonce = try XCTUnwrap(observer.offers[0].receiverNonce)
        XCTAssertEqual(receiverNonce.count, 32)

        // Attempting to overwrite the commitment on the same handshake must be ignored.
        let select2 = try XCTUnwrap(CashuPaymentSelectPayload(requestId: reqId, sasCommit: alternateCommit).encode())
        peerRouter.sendNoisePayload(
            peerId: receiverId.peerId,
            payload: BitchatNoisePayload(type: .cashuPaymentSelect, body: select2)
        )
        try await Task.sleep(nanoseconds: 150_000_000)
        XCTAssertEqual(observer.offers.count, 1)

        // Revealing a nonce that does not match the locked commitment must not enter .verifying.
        let badStarted = try XCTUnwrap(
            CashuPaymentVerifyPayload(requestId: reqId, status: .started, nonce: alternateNonce).encode()
        )
        peerRouter.sendNoisePayload(
            peerId: receiverId.peerId,
            payload: BitchatNoisePayload(type: .cashuPaymentVerify, body: badStarted)
        )
        try await Task.sleep(nanoseconds: 150_000_000)
        XCTAssertNotEqual(receiveSession.currentState.phase, .verifying)

        // Revealing the originally committed nonce enters .verifying with the expected emojis.
        let goodStarted = try XCTUnwrap(
            CashuPaymentVerifyPayload(requestId: reqId, status: .started, nonce: originalNonce).encode()
        )
        peerRouter.sendNoisePayload(
            peerId: receiverId.peerId,
            payload: BitchatNoisePayload(type: .cashuPaymentVerify, body: goodStarted)
        )
        try await waitUntil(timeoutSeconds: 2.5) { receiveSession.currentState.phase == .verifying }
        XCTAssertEqual(
            receiveSession.currentState.emojiIndexes,
            NearbyEmojiCode.indexes(
                for: handshakeHash,
                requestId: reqId,
                payerNonce: originalNonce,
                receiverNonce: receiverNonce
            )
        )
    }

    func testSenderFailsEmojiCheckWhenUnrememberedReceiverOmitsReceiverNonce() async throws {
        final class MissingNonceCallbacks: MeshRouterCallbacks, @unchecked Sendable {
            let requestId: String
            let encodedRequest: String
            weak var router: MeshPacketRouter?

            init(requestId: String, encodedRequest: String) {
                self.requestId = requestId
                self.encodedRequest = encodedRequest
            }

            func onNoisePayloadReceived(peerId: String, remoteStaticPublicKey: Data, payload: BitchatNoisePayload) {
                guard let router, payload.type == .cashuPaymentSelect else { return }
                guard let offerBody = CashuPaymentOfferPayload(
                    requestId: requestId,
                    encodedRequest: encodedRequest,
                    receiverNonce: nil
                ).encode() else { return }
                router.sendNoisePayload(
                    peerId: peerId,
                    payload: BitchatNoisePayload(type: .cashuPaymentOffer, body: offerBody)
                )
            }
        }

        let fakeReceiverId = BitchatIdentity.generateRandom()
        let senderId = BitchatIdentity.generateRandom()
        let receiverTransport = FakeMeshTransport(frameLimit: 182)
        let senderTransport = FakeMeshTransport(frameLimit: 182)
        FakeMeshTransport.connect(receiverTransport, senderTransport, rssi: -50)

        let reqId = "req-missing-nonce"
        let creq = Nut18BitchatCodec.buildRequest(
            id: reqId,
            amount: 21,
            unit: "sat",
            mints: ["https://mint.example"],
            noisePublicKeyHex: fakeReceiverId.noisePublicKeyHex,
            signingPublicKeyHex: fakeReceiverId.signingPublicKeyHex
        )
        let callbacks = MissingNonceCallbacks(requestId: reqId, encodedRequest: creq)
        let fakeRouter = MeshPacketRouter(
            identity: fakeReceiverId,
            transport: receiverTransport,
            callbacks: callbacks
        )
        callbacks.router = fakeRouter
        let sendSession = BitchatSendSession(
            identity: senderId,
            transport: senderTransport,
            rememberedPeers: RememberedPeerStore(persistence: InMemoryRememberedPeerPersistence()),
            handshakeTimeoutMs: 3_000,
            handshakeRetryIntervalMs: 150
        )
        defer {
            fakeRouter.stop()
            sendSession.stop()
            withExtendedLifetime(callbacks) {}
        }

        XCTAssertTrue(fakeRouter.start())
        XCTAssertTrue(sendSession.startScanning(nickname: "Payer"))
        fakeRouter.broadcastAnnounce()
        let reqBody = try XCTUnwrap(CashuPaymentRequestBroadcast(requestId: reqId, encodedRequest: creq).encode())
        fakeRouter.broadcastSignedCashuPacket(type: .cashuPaymentRequest, payload: reqBody)
        try await waitUntil(timeoutSeconds: 2.5) {
            sendSession.currentState.nearbyRequests.contains(where: { $0.requestId == reqId })
        }

        sendSession.selectReceiver(requestId: reqId)
        try await waitUntil(timeoutSeconds: 2.5) { sendSession.currentState.phase == .failure }
        XCTAssertTrue(sendSession.currentState.emojiIndexes.isEmpty)
        XCTAssertNil(sendSession.currentState.confirmedOffer)
    }
}
