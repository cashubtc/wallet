package com.cashu.me.bitchat.ble

import java.util.UUID

/**
 * Shared live bitchat BLE mesh GATT constants (identical to bitchat iOS and Android).
 */
object BitchatBleConstants {
    val SERVICE_UUID: UUID = UUID.fromString("F47B5E2D-4A9E-4C5A-9B3F-8E1D2C3A4B5C")
    val CHARACTERISTIC_UUID: UUID = UUID.fromString("A1B2C3D4-E5F6-4A5B-8C9D-0E1F2A3B4C5D")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    val DEFAULT_TTL_HOPS: UByte = 7u
    const val REQUESTED_MTU = 517
    const val MESSAGE_REPLAY_WINDOW_MS = 300_000L // 5 minutes
    const val MAX_SEEN_PACKETS = 4_096
    const val ANNOUNCE_INTERVAL_MS = 4_000L
    const val REQUEST_REBROADCAST_INTERVAL_MS = 3_500L
    const val NEARBY_STALE_TIMEOUT_MS = 25_000L
}
