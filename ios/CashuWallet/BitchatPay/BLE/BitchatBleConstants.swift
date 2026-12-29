import CoreBluetooth
import Foundation

/// Shared live bitchat BLE mesh GATT constants (identical to bitchat iOS and Android).
enum BitchatBleConstants {
    static let serviceUUIDString = "F47B5E2D-4A9E-4C5A-9B3F-8E1D2C3A4B5C"
    static let characteristicUUIDString = "A1B2C3D4-E5F6-4A5B-8C9D-0E1F2A3B4C5D"

    static let serviceUUID = CBUUID(string: serviceUUIDString)
    static let characteristicUUID = CBUUID(string: characteristicUUIDString)

    static let defaultTTLHops: UInt8 = 7
    static let messageReplayWindowMs: Int64 = 300_000 // 5 minutes
    static let maxSeenPackets = 4_096
    static let announceIntervalMs: Int64 = 4_000
    static let requestRebroadcastIntervalMs: Int64 = 3_500
    static let nearbyStaleTimeoutMs: Int64 = 25_000
}
