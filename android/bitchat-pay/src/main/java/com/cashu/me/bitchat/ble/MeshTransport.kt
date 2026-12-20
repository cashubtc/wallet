package com.cashu.me.bitchat.ble

import com.cashu.me.bitchat.protocol.BitchatPacket

/**
 * Inbound frame received over a mesh link.
 */
data class InboundMeshFrame(
    val rawBytes: ByteArray,
    val linkId: String,
    val rssi: Int? = null,
)

/**
 * Callbacks emitted by a [MeshTransport].
 */
interface MeshTransportListener {
    fun onFrameReceived(frame: InboundMeshFrame)
    fun onLinkReady(linkId: String, rssi: Int?)
    fun onLinkClosed(linkId: String)
    fun onTransportError(reason: String)
    fun onBluetoothDisabled() {}
}

/**
 * Transport abstraction separating the bitchat protocol/session engine from Android BLE
 * hardware so multi-hop mesh scenarios can be tested deterministically on the JVM.
 */
interface MeshTransport {
    fun setListener(listener: MeshTransportListener?)
    fun start(localPeerId: String): Boolean
    fun stop()
    fun sendToAll(data: ByteArray, excludeLinkId: String? = null): Boolean
    fun sendToLink(linkId: String, data: ByteArray): Boolean
    fun connectedLinkCount(): Int

    /**
     * Maximum safe single-write/notification wire frame size across currently connected links
     * (derived from negotiated ATT MTU minus 3 bytes ATT overhead).
     */
    fun maxFrameBytes(): Int = DEFAULT_MAX_FRAME_BYTES

    companion object {
        const val DEFAULT_MAX_FRAME_BYTES = 509
    }
}

/**
 * Convenience helper for transmitting a [BitchatPacket] (splitting into fragments when needed).
 * Returns `true` iff every frame was accepted into at least one active link's transmit queue.
 */
internal fun MeshTransport.broadcastRawFrames(
    frames: List<ByteArray>,
    targetLinkId: String? = null,
    excludeLinkId: String? = null,
): Boolean {
    if (frames.isEmpty()) return false
    var allQueued = true
    for (frame in frames) {
        val queued = if (targetLinkId != null) {
            sendToLink(targetLinkId, frame) || sendToAll(frame, excludeLinkId = excludeLinkId)
        } else {
            sendToAll(frame, excludeLinkId = excludeLinkId)
        }
        if (!queued) allQueued = false
    }
    return allQueued
}
