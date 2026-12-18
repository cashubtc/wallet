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
    let frameLimit: Int

    init(frameLimit: Int = 182) {
        self.frameLimit = frameLimit
    }

    static func connect(_ a: FakeMeshTransport, _ b: FakeMeshTransport, rssi: Int = -55) {
        let idA = UUID().uuidString
        let idB = UUID().uuidString
        a.lock.withLock { a.links[idA] = (b, idB, rssi) }
        b.lock.withLock { b.links[idB] = (a, idA, rssi) }
        if a.lock.withLock({ a.started }) { a.listener?.onLinkReady(linkId: idA, rssi: rssi) }
        if b.lock.withLock({ b.started }) { b.listener?.onLinkReady(linkId: idB, rssi: rssi) }
    }

    func setListener(_ listener: MeshTransportListener?) {
        lock.withLock { self.listener = listener }
    }

    func start(localPeerId: String) -> Bool {
        let currentLinks = lock.withLock { () -> [(String, Int)] in
            started = true
            return links.map { ($0.key, $0.value.rssi) }
        }
        for (linkId, rssi) in currentLinks {
            listener?.onLinkReady(linkId: linkId, rssi: rssi)
        }
        return true
    }

    func stop() {
        lock.withLock { started = false }
    }

    @discardableResult
    func sendToAll(_ data: Data, excludeLinkId: String?) -> Bool {
        let targets = lock.withLock { () -> [(FakeMeshTransport, String, Int)] in
            guard started else { return [] }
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
            peer.deliverInbound(data: data, linkId: remoteLinkId, rssi: rssi)
        }
        return true
    }

    @discardableResult
    func sendToLink(_ linkId: String, data: Data) -> Bool {
        let target = lock.withLock { () -> (FakeMeshTransport, String, Int)? in
            guard started else { return nil }
            if dropNextSendCount > 0 {
                dropNextSendCount -= 1
                return nil
            }
            return links[linkId]
        }
        guard let (peer, remoteLinkId, rssi) = target else { return false }
        peer.deliverInbound(data: data, linkId: remoteLinkId, rssi: rssi)
        return true
    }

    func connectedLinkCount() -> Int {
        lock.withLock { started ? links.count : 0 }
    }

    func maxFrameBytes() -> Int {
        frameLimit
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

    init(result: TokenSettlementResult) {
        self.result = result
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
            sendSession.currentState.phase == .readyToConfirm
        }
        try await waitUntil(timeoutSeconds: 2.5) {
            receiveSession.currentState.phase == .connected && receiveSession.currentState.senderNickname == "Alice"
        }

        let token = "cashuB" + String(repeating: "x", count: 400)
        let ok = try await sendSession.deliverToken(
            token: token,
            amount: 12,
            unit: "sat",
            mintUrl: "https://mint.example",
            rememberLabel: "Barista"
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
        // Receiver remembered in store
        XCTAssertEqual(peerStore.findByNoiseKey(receiverId.noisePublicKeyHex)?.savedLabel, "Barista")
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
            sendSession.currentState.phase == .readyToConfirm
        }

        let ok = try await sendSession.deliverToken(
            token: "cashuBvalidtoken",
            amount: 50,
            unit: "sat",
            mintUrl: "https://other.mint",
            rememberLabel: nil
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
            sendSession.currentState.phase == .readyToConfirm
        }

        let ok = try await sendSession.deliverToken(
            token: "cashuB" + String(repeating: "z", count: 350),
            amount: 21,
            unit: "sat",
            mintUrl: "https://mint.example",
            rememberLabel: nil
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
            sendSession.currentState.phase == .readyToConfirm
        }

        // Drop the initial receipt (plus its redundant immediate copy) so the sender
        // must retry the token and receive a cached idempotent receipt replay.
        receiverTransport.dropNextSendCount = 2

        let ok = try await sendSession.deliverToken(
            token: "cashuB" + String(repeating: "r", count: 320),
            amount: 10,
            unit: "sat",
            mintUrl: "https://mint.example",
            rememberLabel: nil
        )
        XCTAssertTrue(ok)
        XCTAssertEqual(sendSession.currentState.phase, .success)
        XCTAssertTrue(sendSession.currentState.receiptAcknowledged)
        XCTAssertEqual(settlement.settleCallCount, 1)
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
    }

    private func waitUntil(timeoutSeconds: TimeInterval, condition: @escaping () -> Bool) async throws {
        let deadline = Date().addingTimeInterval(timeoutSeconds)
        while !condition() {
            if Date() >= deadline {
                XCTFail("Timed out waiting for condition")
                return
            }
            try await Task.sleep(nanoseconds: 25_000_000)
        }
    }
}
