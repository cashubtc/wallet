import XCTest
@testable import CashuWallet

final class BitchatProtocolAndCryptoTests: XCTestCase {

    func testDeterministicIdentityDerivationFromMnemonic() throws {
        let mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about"
        let id1 = try BitchatIdentity.fromMnemonic(mnemonic)
        let id2 = try BitchatIdentity.fromMnemonic(mnemonic)

        XCTAssertEqual(id1.noisePrivateKey, id2.noisePrivateKey)
        XCTAssertEqual(id1.noisePublicKey, id2.noisePublicKey)
        XCTAssertEqual(id1.signingPrivateKey, id2.signingPrivateKey)
        XCTAssertEqual(id1.signingPublicKey, id2.signingPublicKey)
        XCTAssertEqual(id1.peerId, id2.peerId)
        XCTAssertEqual(id1.peerId.count, 16)
        XCTAssertTrue(BitchatIdentity.matchesPeerId(id1.peerId, noiseStaticPublicKey: id1.noisePublicKey))

        // Cross-platform vector pinned identically in Android BitchatProtocolAndCryptoTest.kt
        XCTAssertEqual(id1.noisePublicKeyHex, "7eb1d7fd488f801d8e9a5fbd86c51928f65073a37db50c5d22170183a682d678")
        XCTAssertEqual(id1.signingPublicKeyHex, "e30451f3652a39ea250a484be68649ce1e1d2ac869d68db6fedf538796490571")
        XCTAssertEqual(id1.peerId, "c0ad52b6bb88958a")
    }

    func testBinaryProtocolPreservesEd25519SignatureAcrossTTLDecrementAndCompression() throws {
        let alice = BitchatIdentity.generateRandom()
        let repeatedPayload = Data(String(repeating: "creqA_repeated_test_payload_", count: 20).utf8)

        let unsigned = BitchatPacket(
            version: 1,
            type: BitchatMessageType.cashuPaymentRequest.rawValue,
            senderID: alice.peerIdBytes,
            recipientID: BitchatSpecialRecipients.broadcast,
            timestamp: 1_750_000_000_000,
            payload: repeatedPayload,
            ttl: 7
        )
        let preimage = try XCTUnwrap(unsigned.toBinaryDataForSigning())
        let sig = try XCTUnwrap(alice.sign(preimage))
        var signed = unsigned
        signed.signature = sig

        let wire = try XCTUnwrap(BitchatBinaryProtocol.encode(signed, padding: true))
        let decoded = try XCTUnwrap(BitchatBinaryProtocol.decode(wire))

        XCTAssertEqual(decoded.type, signed.type)
        XCTAssertEqual(decoded.ttl, signed.ttl)
        XCTAssertEqual(decoded.payload, signed.payload)
        XCTAssertTrue(
            BitchatIdentity.verifyEd25519(
                signature: try XCTUnwrap(decoded.signature),
                data: try XCTUnwrap(decoded.toBinaryDataForSigning()),
                publicKey: alice.signingPublicKey
            )
        )

        // Simulate relay decrementing TTL and re-encoding
        var relayed = decoded
        relayed.ttl = 6
        let relayedWire = try XCTUnwrap(BitchatBinaryProtocol.encode(relayed, padding: false))
        let decodedAfterRelay = try XCTUnwrap(BitchatBinaryProtocol.decode(relayedWire))
        XCTAssertEqual(decodedAfterRelay.ttl, 6)
        XCTAssertTrue(
            BitchatIdentity.verifyEd25519(
                signature: try XCTUnwrap(decodedAfterRelay.signature),
                data: try XCTUnwrap(decodedAfterRelay.toBinaryDataForSigning()),
                publicKey: alice.signingPublicKey
            )
        )
    }

    func testIdentityAnnouncementRoundTripAndSanitization() throws {
        let alice = BitchatIdentity.generateRandom()
        let announce = BitchatIdentityAnnouncement(
            nickname: "Alice Coffee",
            noisePublicKey: alice.noisePublicKey,
            signingPublicKey: alice.signingPublicKey,
            unknownTlvs: [BitchatUnknownAnnouncementTlv(type: 0x09, value: Data([0xAA, 0xBB]))]
        )
        let encoded = try XCTUnwrap(announce.encode())
        let decoded = BitchatIdentityAnnouncement.decode(encoded)
        XCTAssertEqual(decoded, announce)

        // Control and bidi override characters are stripped on decode
        let dirty = BitchatIdentityAnnouncement(
            nickname: "Bob\u{202E}\u{0007} Pay",
            noisePublicKey: alice.noisePublicKey,
            signingPublicKey: alice.signingPublicKey
        )
        let decodedDirty = try XCTUnwrap(BitchatIdentityAnnouncement.decode(try XCTUnwrap(dirty.encode())))
        XCTAssertEqual(decodedDirty.nickname, "Bob Pay")
    }

    func testNut18BitchatTransportRoundTrips() throws {
        let alice = BitchatIdentity.generateRandom()
        let fixed = Nut18BitchatCodec.buildRequest(
            id: "req-123",
            amount: 2100,
            unit: "sat",
            mints: ["https://testnut.cashu.space"],
            description: "Espresso",
            noisePublicKeyHex: alice.noisePublicKeyHex,
            signingPublicKeyHex: alice.signingPublicKeyHex
        )
        XCTAssertTrue(fixed.hasPrefix("creqA"))
        let parsed = try XCTUnwrap(Nut18BitchatCodec.decodeRequest(fixed))
        XCTAssertEqual(parsed.id, "req-123")
        XCTAssertEqual(parsed.amount, 2100)
        XCTAssertEqual(parsed.unit, "sat")
        XCTAssertEqual(parsed.mints, ["https://testnut.cashu.space"])
        XCTAssertEqual(parsed.description, "Espresso")
        XCTAssertEqual(parsed.bitchatTransport?.noisePublicKeyHex, alice.noisePublicKeyHex)
        XCTAssertEqual(parsed.bitchatTransport?.signingPublicKeyHex, alice.signingPublicKeyHex)

        let amountless = Nut18BitchatCodec.buildRequest(
            id: "req-any",
            amount: nil,
            unit: "sat",
            noisePublicKeyHex: alice.noisePublicKeyHex,
            signingPublicKeyHex: alice.signingPublicKeyHex
        )
        let parsedAny = try XCTUnwrap(Nut18BitchatCodec.decodeRequest(amountless))
        XCTAssertNil(parsedAny.amount)
        XCTAssertEqual(parsedAny.bitchatTransport?.noisePublicKeyHex, alice.noisePublicKeyHex)
    }

    func testCashuWirePayloadsRoundTripAndReasonCodes() throws {
        let req = CashuPaymentRequestBroadcast(requestId: "r1", encodedRequest: "creqAabc", expiresAtEpochSec: 1_900_000_000)
        XCTAssertEqual(CashuPaymentRequestBroadcast.decode(try XCTUnwrap(req.encode())), req)

        let cancel = CashuPaymentCancelBroadcast(requestId: "r1")
        XCTAssertEqual(CashuPaymentCancelBroadcast.decode(try XCTUnwrap(cancel.encode())), cancel)

        let select = CashuPaymentSelectPayload(requestId: "r1")
        XCTAssertEqual(CashuPaymentSelectPayload.decode(try XCTUnwrap(select.encode())), select)

        let offer = CashuPaymentOfferPayload(requestId: "r1", encodedRequest: "creqAabc")
        XCTAssertEqual(CashuPaymentOfferPayload.decode(try XCTUnwrap(offer.encode())), offer)

        let alice = BitchatIdentity.generateRandom()
        let peerState = AuthenticatedPeerStatePayload(signingPublicKey: alice.signingPublicKey)
        let peerStateBody = try XCTUnwrap(peerState.encode())
        XCTAssertEqual(AuthenticatedPeerStatePayload.decode(peerStateBody), peerState)
        let peerStateEnv = BitchatNoisePayload(type: .peerState, body: peerStateBody).encode()
        XCTAssertEqual(peerStateEnv.first, 0x21)
        XCTAssertEqual(BitchatNoisePayload.decode(peerStateEnv)?.type, .peerState)

        let bigToken = "cashuB" + String(repeating: "A", count: 2500)
        let tok = CashuPaymentTokenPayload(requestId: "r1", token: bigToken)
        XCTAssertEqual(CashuPaymentTokenPayload.decode(try XCTUnwrap(tok.encode())), tok)

        let accepted = CashuPaymentReceiptPayload(requestId: "r1", status: .accepted, amountReceived: 420)
        XCTAssertEqual(CashuPaymentReceiptPayload.decode(try XCTUnwrap(accepted.encode())), accepted)

        let rejected = CashuPaymentReceiptPayload(requestId: "r1", status: .rejected, reason: .termsNotMet)
        XCTAssertEqual(CashuPaymentReceiptPayload.decode(try XCTUnwrap(rejected.encode())), rejected)

        // Unknown future reason code (0x7F) decodes safely as .unspecified
        var unknownReasonRaw = Data()
        unknownReasonRaw.append(contentsOf: [0x01, 0x02, UInt8(ascii: "r"), UInt8(ascii: "1")])
        unknownReasonRaw.append(contentsOf: [0x02, 0x01, PaymentReceiptStatus.rejected.rawValue])
        unknownReasonRaw.append(contentsOf: [0x05, 0x01, 0x7F])
        let decodedUnknown = try XCTUnwrap(CashuPaymentReceiptPayload.decode(unknownReasonRaw))
        XCTAssertEqual(decodedUnknown.reason, .unspecified)

        // Retired free-text TLV 0x04 must be rejected outright
        var legacyTextRaw = Data()
        legacyTextRaw.append(contentsOf: [0x01, 0x02, UInt8(ascii: "r"), UInt8(ascii: "1")])
        legacyTextRaw.append(contentsOf: [0x02, 0x01, PaymentReceiptStatus.rejected.rawValue])
        legacyTextRaw.append(contentsOf: [0x04, 0x04, UInt8(ascii: "h"), UInt8(ascii: "a"), UInt8(ascii: "c"), UInt8(ascii: "k")])
        XCTAssertNil(CashuPaymentReceiptPayload.decode(legacyTextRaw))
    }

    func testVerifyPayloadRoundTripsWithPinnedBytesAndRejectsUnknowns() throws {
        XCTAssertEqual(BitchatNoisePayloadType.cashuPaymentVerify.rawValue, 0x34)
        XCTAssertEqual(PaymentVerifyStatus.started.rawValue, 0x01)
        XCTAssertEqual(PaymentVerifyStatus.matched.rawValue, 0x02)
        XCTAssertEqual(PaymentVerifyStatus.stopped.rawValue, 0x03)

        let nonce = Data(repeating: 0x22, count: 32)
        for status in PaymentVerifyStatus.allCases {
            let payload = CashuPaymentVerifyPayload(requestId: "r1", status: status)
            XCTAssertEqual(CashuPaymentVerifyPayload.decode(try XCTUnwrap(payload.encode())), payload)
        }
        let startedWithNonce = CashuPaymentVerifyPayload(requestId: "r1", status: .started, nonce: nonce)
        XCTAssertEqual(CashuPaymentVerifyPayload.decode(try XCTUnwrap(startedWithNonce.encode())), startedWithNonce)
        XCTAssertNil(CashuPaymentVerifyPayload(requestId: "r1", status: .matched, nonce: nonce).encode())
        XCTAssertNil(CashuPaymentVerifyPayload(requestId: "r1", status: .stopped, nonce: nonce).encode())

        // Contract bytes, shared with Android: [0x01][len][id][0x02][0x01][status].
        let matched = try XCTUnwrap(CashuPaymentVerifyPayload(requestId: "r1", status: .matched).encode())
        XCTAssertEqual(Array(matched), [0x01, 0x02, UInt8(ascii: "r"), UInt8(ascii: "1"), 0x02, 0x01, 0x02])
        let envelope = BitchatNoisePayload(type: .cashuPaymentVerify, body: matched).encode()
        XCTAssertEqual(envelope.first, 0x34)
        XCTAssertEqual(BitchatNoisePayload.decode(envelope)?.type, .cashuPaymentVerify)

        // Fields in either order decode the same.
        let reordered = Data([0x02, 0x01, 0x03, 0x01, 0x02, UInt8(ascii: "r"), UInt8(ascii: "1")])
        XCTAssertEqual(CashuPaymentVerifyPayload.decode(reordered), CashuPaymentVerifyPayload(requestId: "r1", status: .stopped))

        // Unknown statuses, unknown TLVs, a wrong status/nonce length,
        // a missing field or a truncated value make the payload invalid. No text travels.
        let id: [UInt8] = [0x01, 0x02, UInt8(ascii: "r"), UInt8(ascii: "1")]
        for badStatus: UInt8 in [0x00, 0x04, 0x05, 0x7F, 0xFF] {
            XCTAssertNil(CashuPaymentVerifyPayload.decode(Data(id + [0x02, 0x01, badStatus])), "status \(badStatus)")
        }
        XCTAssertNil(CashuPaymentVerifyPayload.decode(Data(id + [0x02, 0x01, 0x01, 0x03, 0x01, 0x00])))
        XCTAssertNil(CashuPaymentVerifyPayload.decode(Data(id + [0x02, 0x01, 0x01, 0x04, 0x01, 0x00])))
        XCTAssertNil(CashuPaymentVerifyPayload.decode(Data(id + [0x02, 0x02, 0x01, 0x01])))
        XCTAssertNil(CashuPaymentVerifyPayload.decode(Data(id)))
        XCTAssertNil(CashuPaymentVerifyPayload.decode(Data([0x02, 0x01, 0x01])))
        XCTAssertNil(CashuPaymentVerifyPayload.decode(Data([0x01, 0x05, UInt8(ascii: "r"), 0x02, 0x01, 0x01])))
        XCTAssertNil(CashuPaymentVerifyPayload.decode(Data([0x01, 0x01, UInt8(ascii: " "), 0x02, 0x01, 0x01])))
        XCTAssertNil(CashuPaymentVerifyPayload(requestId: "", status: .started).encode())
    }

    func testSelectCommitmentAndOfferNoncePayloadsRoundTrip() throws {
        let commit = Data(repeating: 0x17, count: 32)
        let select = CashuPaymentSelectPayload(requestId: "r1", sasCommit: commit)
        XCTAssertEqual(CashuPaymentSelectPayload.decode(try XCTUnwrap(select.encode())), select)
        XCTAssertNil(CashuPaymentSelectPayload(requestId: "r1", sasCommit: Data(repeating: 0x17, count: 16)).encode())

        let receiverNonce = Data(repeating: 0x29, count: 32)
        let offer = CashuPaymentOfferPayload(requestId: "r1", encodedRequest: "creqAabc", receiverNonce: receiverNonce)
        XCTAssertEqual(CashuPaymentOfferPayload.decode(try XCTUnwrap(offer.encode())), offer)
        XCTAssertNil(
            CashuPaymentOfferPayload(
                requestId: "r1",
                encodedRequest: "creqAabc",
                receiverNonce: Data(repeating: 0x29, count: 16)
            ).encode()
        )
    }

    func testBothEndsOfANoiseHandshakeShareTheHandshakeHashAndEmojis() throws {
        let alice = BitchatIdentity.generateRandom()
        let bob = BitchatIdentity.generateRandom()
        let initiator = NoiseXXSession(
            peerId: bob.peerId,
            isInitiator: true,
            localStaticPrivateKey: alice.noisePrivateKey,
            localStaticPublicKey: alice.noisePublicKey
        )
        let responder = NoiseXXSession(
            peerId: alice.peerId,
            isInitiator: false,
            localStaticPrivateKey: bob.noisePrivateKey,
            localStaticPublicKey: bob.noisePublicKey
        )
        XCTAssertNil(initiator.establishedHandshakeHash)
        let msg2 = try XCTUnwrap(responder.processHandshakeMessage(try initiator.startHandshake()))
        let msg3 = try XCTUnwrap(initiator.processHandshakeMessage(msg2))
        XCTAssertNil(responder.establishedHandshakeHash)
        _ = try responder.processHandshakeMessage(msg3)

        let h1 = try XCTUnwrap(initiator.establishedHandshakeHash)
        let h2 = try XCTUnwrap(responder.establishedHandshakeHash)
        XCTAssertEqual(h1.count, 32)
        XCTAssertEqual(h1, h2)
        XCTAssertEqual(NearbyEmojiCode.indexes(for: h1), NearbyEmojiCode.indexes(for: h2))

        // A second handshake between the same keys yields a different hash.
        let again = NoiseXXSession(
            peerId: bob.peerId,
            isInitiator: true,
            localStaticPrivateKey: alice.noisePrivateKey,
            localStaticPublicKey: alice.noisePublicKey
        )
        let responder2 = NoiseXXSession(
            peerId: alice.peerId,
            isInitiator: false,
            localStaticPrivateKey: bob.noisePrivateKey,
            localStaticPublicKey: bob.noisePublicKey
        )
        let m2 = try XCTUnwrap(responder2.processHandshakeMessage(try again.startHandshake()))
        _ = try again.processHandshakeMessage(m2)
        XCTAssertNotEqual(try XCTUnwrap(again.establishedHandshakeHash), h1)

        initiator.destroy()
        XCTAssertNil(initiator.establishedHandshakeHash)
    }

    func testFragmentSplitAndReassemblyRespectsLowIOSMTU() throws {
        let alice = BitchatIdentity.generateRandom()
        let bigPayload = Data((0..<900).map { UInt8($0 & 0xFF) })
        let packet = BitchatPacket(
            version: 1,
            type: BitchatMessageType.noiseEncrypted.rawValue,
            senderID: alice.peerIdBytes,
            recipientID: BitchatSpecialRecipients.broadcast,
            timestamp: 1_750_000_000_000,
            payload: bigPayload,
            ttl: 7
        )

        let reassembler = BitchatFragmentReassembler()
        let parts = reassembler.fragmentIfNeeded(packet, mtuThresholdBytes: 182)
        XCTAssertGreaterThan(parts.count, 4)

        for part in parts {
            let encoded = try XCTUnwrap(BitchatBinaryProtocol.encode(part, padding: false))
            XCTAssertLessThanOrEqual(encoded.count, 182)
        }

        var assembled: BitchatPacket?
        for part in parts.reversed() {
            assembled = reassembler.onFragment(part)
        }
        let result = try XCTUnwrap(assembled)
        XCTAssertEqual(result.type, packet.type)
        XCTAssertEqual(result.payload, bigPayload)
    }

    func testNoiseXXHandshakePeerBindingRollbackAndReplayProtection() throws {
        let alice = BitchatIdentity.generateRandom()
        let bob = BitchatIdentity.generateRandom()
        let mallory = BitchatIdentity.generateRandom()

        let initiator = NoiseXXSession(
            peerId: bob.peerId,
            isInitiator: true,
            localStaticPrivateKey: alice.noisePrivateKey,
            localStaticPublicKey: alice.noisePublicKey
        )
        let responder = NoiseXXSession(
            peerId: alice.peerId,
            isInitiator: false,
            localStaticPrivateKey: bob.noisePrivateKey,
            localStaticPublicKey: bob.noisePublicKey
        )

        let msg1 = try initiator.startHandshake()
        XCTAssertEqual(msg1.count, 32)

        // Spoofed msg2 from Mallory fails peerId binding and MUST NOT destroy initiator state!
        let malloryResponder = NoiseXXSession(
            peerId: alice.peerId,
            isInitiator: false,
            localStaticPrivateKey: mallory.noisePrivateKey,
            localStaticPublicKey: mallory.noisePublicKey
        )
        let spoofedMsg2 = try XCTUnwrap(malloryResponder.processHandshakeMessage(msg1))
        XCTAssertThrowsError(try initiator.processHandshakeMessage(spoofedMsg2))
        XCTAssertEqual(initiator.currentState, .handshaking)

        // Real responder's msg2 still succeeds cleanly after rollback!
        let msg2 = try XCTUnwrap(responder.processHandshakeMessage(msg1))
        XCTAssertEqual(msg2.count, 96)

        let msg3 = try XCTUnwrap(initiator.processHandshakeMessage(msg2))
        XCTAssertEqual(msg3.count, 64)
        XCTAssertTrue(initiator.isEstablished)
        XCTAssertEqual(initiator.authenticatedRemoteStaticKey, bob.noisePublicKey)

        XCTAssertNil(try responder.processHandshakeMessage(msg3))
        XCTAssertTrue(responder.isEstablished)
        XCTAssertEqual(responder.authenticatedRemoteStaticKey, alice.noisePublicKey)

        // Encrypted transport + out-of-order + replay rejection
        let ct0 = try initiator.encrypt(Data("msg-0".utf8))
        let ct1 = try initiator.encrypt(Data("msg-1".utf8))
        let ct2 = try initiator.encrypt(Data("msg-2".utf8))

        XCTAssertEqual(try responder.decrypt(ct2), Data("msg-2".utf8))
        XCTAssertEqual(try responder.decrypt(ct0), Data("msg-0".utf8))
        XCTAssertEqual(try responder.decrypt(ct1), Data("msg-1".utf8))
        XCTAssertThrowsError(try responder.decrypt(ct1))
        XCTAssertThrowsError(try responder.decrypt(ct2))
    }

    func testNotificationStreamAssemblerReassemblesChunkedFrames() throws {
        let alice = BitchatIdentity.generateRandom()
        let packet = BitchatPacket(
            version: 1,
            type: BitchatMessageType.announce.rawValue,
            senderID: alice.peerIdBytes,
            recipientID: nil,
            timestamp: 1_750_000_000_000,
            payload: Data(repeating: 0x42, count: 80),
            ttl: 7
        )
        let wire = try XCTUnwrap(BitchatBinaryProtocol.encode(packet, padding: true))
        var assembler = BitchatNotificationStreamAssembler()

        var collected: [Data] = []
        var offset = 0
        while offset < wire.count {
            let end = min(offset + 20, wire.count)
            collected.append(contentsOf: assembler.append(wire.subdata(in: offset..<end)))
            offset = end
        }
        XCTAssertEqual(collected.count, 1)
        let decoded = try XCTUnwrap(BitchatBinaryProtocol.decode(collected[0]))
        XCTAssertEqual(decoded.payload, packet.payload)
    }

    func testCoreBluetoothTransportListenerAndBleQueueAreReentrantSafe() {
        let transport = CoreBluetoothMeshTransport()
        let exp = expectation(description: "listener called off bleQueue and can safely call sendToLink")

        final class ReentrantListener: MeshTransportListener {
            let transport: CoreBluetoothMeshTransport
            let exp: XCTestExpectation
            init(transport: CoreBluetoothMeshTransport, exp: XCTestExpectation) {
                self.transport = transport
                self.exp = exp
            }
            func onFrameReceived(_ frame: InboundMeshFrame) {}
            func onLinkReady(linkId: String, rssi: Int?) {
                _ = transport.sendToLink(linkId, data: Data([0x01, 0x02]))
                _ = transport.sendToAll(Data([0x03, 0x04]), excludeLinkId: nil)
                exp.fulfill()
            }
            func onLinkClosed(linkId: String) {}
            func onTransportError(reason: String) {}
            func onBluetoothDisabled() {}
        }

        let listener = ReentrantListener(transport: transport, exp: exp)
        transport.setListener(listener)

        // Direct re-entrant call from inside bleQueue must never trap
        transport.onBleQueue {
            _ = transport.sendToLink("p:none", data: Data([0x01]))
            _ = transport.sendToAll(Data([0x02]), excludeLinkId: nil)
            transport.notifyListener { $0.onLinkReady(linkId: "p:test", rssi: -55) }
        }

        wait(for: [exp], timeout: 2.0)
        withExtendedLifetime(listener) {}
    }

    func testBinaryProtocolMaxPaddedBytesRespects509AttLimit() throws {
        let alice = BitchatIdentity.generateRandom()
        let bob = BitchatIdentity.generateRandom()
        // Unpadded size ~320 bytes: optimal block size is 512, which exceeds a 509-byte ATT limit.
        let payload = Data((0..<290).map { UInt8(($0 &* 37) & 0xFF) })
        let packet = BitchatPacket(
            version: 1,
            type: BitchatMessageType.noiseEncrypted.rawValue,
            senderID: alice.peerIdBytes,
            recipientID: bob.peerIdBytes,
            timestamp: 1_750_000_000_000,
            payload: payload,
            ttl: 7
        )

        let capped509 = try XCTUnwrap(BitchatBinaryProtocol.encode(packet, padding: true, maxPaddedBytes: 509))
        XCTAssertLessThanOrEqual(capped509.count, 509)
        XCTAssertEqual(BitchatBinaryProtocol.decode(capped509)?.payload, payload)

        let capped514 = try XCTUnwrap(BitchatBinaryProtocol.encode(packet, padding: true, maxPaddedBytes: 514))
        XCTAssertEqual(capped514.count, 512)
        XCTAssertEqual(BitchatBinaryProtocol.decode(capped514)?.payload, payload)
    }

    func testNoiseSessionManagerCapsActiveSessionsAndPrunesIdleSessions() throws {
        let nowLock = NSLock()
        var now: Int64 = 1_000
        let responderId = BitchatIdentity.generateRandom()
        let manager = NoiseSessionManager(
            localIdentity: responderId,
            maxActiveSessions: 4,
            maxResponderCandidates: 4,
            clockMs: { nowLock.withLock { now } }
        )

        let peers = (0..<5).map { _ in BitchatIdentity.generateRandom() }
        let protectedPeerId = peers[0].peerId

        for peer in peers {
            let initiator = NoiseXXSession(
                peerId: responderId.peerId,
                isInitiator: true,
                localStaticPrivateKey: peer.noisePrivateKey,
                localStaticPublicKey: peer.noisePublicKey
            )
            let msg1 = try initiator.startHandshake()
            let r1 = try manager.processHandshakeMessage(
                peerId: peer.peerId,
                payload: msg1,
                acceptInboundResponder: true,
                isProtectedPeer: { $0 == protectedPeerId }
            )
            let msg3 = try XCTUnwrap(initiator.processHandshakeMessage(try XCTUnwrap(r1.outboundMessage)))
            let r2 = try manager.processHandshakeMessage(
                peerId: peer.peerId,
                payload: msg3,
                acceptInboundResponder: true,
                isProtectedPeer: { $0 == protectedPeerId }
            )
            XCTAssertTrue(r2.establishedNow)
        }

        XCTAssertTrue(manager.hasEstablishedSession(peerId: protectedPeerId))
        let establishedCount = peers.filter { manager.hasEstablishedSession(peerId: $0.peerId) }.count
        XCTAssertEqual(establishedCount, 4)

        nowLock.withLock { now += 20_000 }
        let pruned = manager.pruneIdleSessions(maxIdleMs: 15_000, isProtectedPeer: { $0 == protectedPeerId })
        XCTAssertEqual(pruned, 3)
        XCTAssertTrue(manager.hasEstablishedSession(peerId: protectedPeerId))
    }
}
