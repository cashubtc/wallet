import Foundation

/// Inbound frame received over a mesh link.
struct InboundMeshFrame: Sendable {
    let rawBytes: Data
    let linkId: String
    let rssi: Int?
}

/// Callbacks emitted by a `MeshTransport`.
protocol MeshTransportListener: AnyObject {
    func onFrameReceived(_ frame: InboundMeshFrame)
    func onLinkReady(linkId: String, rssi: Int?)
    func onLinkClosed(linkId: String)
    func onTransportError(reason: String)
    func onBluetoothDisabled()
}

extension MeshTransportListener {
    func onBluetoothDisabled() {}
}

/// Transport abstraction separating the bitchat protocol/session engine from CoreBluetooth
/// hardware so multi-hop mesh scenarios can be tested deterministically in unit tests.
protocol MeshTransport: AnyObject {
    func setListener(_ listener: MeshTransportListener?)
    func start(localPeerId: String) -> Bool
    func stop()
    @discardableResult
    func sendToAll(_ data: Data, excludeLinkId: String?) -> Bool
    @discardableResult
    func sendToLink(_ linkId: String, data: Data) -> Bool
    func connectedLinkCount() -> Int

    /// Maximum safe single-write/notification wire frame size across currently connected links
    /// (derived from negotiated ATT MTU minus 3 bytes ATT overhead).
    func maxFrameBytes() -> Int
}

extension MeshTransport {
    func maxFrameBytes() -> Int { 509 }

    @discardableResult
    func broadcastRawFrames(
        _ frames: [Data],
        targetLinkId: String? = nil,
        excludeLinkId: String? = nil
    ) -> Bool {
        guard !frames.isEmpty else { return false }
        var allQueued = true
        for frame in frames {
            let queued: Bool
            if let targetLinkId {
                queued = sendToLink(targetLinkId, data: frame) || sendToAll(frame, excludeLinkId: excludeLinkId)
            } else {
                queued = sendToAll(frame, excludeLinkId: excludeLinkId)
            }
            if !queued { allQueued = false }
        }
        return allQueued
    }
}
