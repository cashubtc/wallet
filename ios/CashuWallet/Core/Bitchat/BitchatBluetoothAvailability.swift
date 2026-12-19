import CoreBluetooth
import Foundation

enum BitchatBleAvailability: Equatable, Sendable {
    case ready
    case permissionRequired(denied: Bool)
    case bluetoothOff
    case hardwareUnavailable
}

enum BitchatBluetoothAvailability {
    static var hasBleHardware: Bool {
        #if targetEnvironment(simulator)
        return false
        #else
        return true
        #endif
    }

    static func evaluate(centralState: CBManagerState?) -> BitchatBleAvailability {
        guard hasBleHardware else { return .hardwareUnavailable }
        switch CBManager.authorization {
        case .notDetermined:
            return .permissionRequired(denied: false)
        case .denied, .restricted:
            return .permissionRequired(denied: true)
        case .allowedAlways:
            break
        @unknown default:
            return .permissionRequired(denied: false)
        }

        if let centralState {
            switch centralState {
            case .unsupported:
                return .hardwareUnavailable
            case .unauthorized:
                return .permissionRequired(denied: true)
            case .poweredOff:
                return .bluetoothOff
            case .poweredOn, .unknown, .resetting:
                return .ready
            @unknown default:
                return .ready
            }
        }
        return .ready
    }
}

/// Lightweight CoreBluetooth authorization & power-state probe used to trigger
/// iOS's system Bluetooth permission prompt on demand and observe live power changes.
final class BluetoothStateMonitor: NSObject, CBCentralManagerDelegate, @unchecked Sendable {
    private let queue = DispatchQueue(label: "com.cashu.me.bitchat.btmonitor")
    private let lock = NSLock()
    private var manager: CBCentralManager?
    private var _state: CBManagerState?
    var onStateChange: (@Sendable (CBManagerState) -> Void)?

    var currentState: CBManagerState? {
        lock.withLock { _state }
    }

    func startIfNeeded() {
        #if targetEnvironment(simulator)
        return
        #else
        queue.async { [weak self] in
            guard let self else { return }
            if self.manager != nil { return }
            self.manager = CBCentralManager(
                delegate: self,
                queue: self.queue,
                options: [CBCentralManagerOptionShowPowerAlertKey: false]
            )
        }
        #endif
    }

    func stop() {
        queue.async { [weak self] in
            guard let self else { return }
            self.manager?.delegate = nil
            self.manager = nil
        }
    }

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        let state = central.state
        lock.withLock { _state = state }
        onStateChange?(state)
    }
}
