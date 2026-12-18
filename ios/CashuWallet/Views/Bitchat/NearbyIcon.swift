import Foundation

/// The single SF Symbol for Nearby wherever it appears: Send's method row,
/// the receiver's pill on a Cashu Request, and Settings › Nearby payments.
///
/// `target` is the closest built-in match to Android's Material `Radar`
/// (rings around a centre dot; SF Symbols has no radar). It names no
/// transport and shares no arcs with Tap's `wave.3.right`.
enum NearbyIcon {
    static let systemName = "target"
    static let bluetoothOffSystemName = "antenna.radiowaves.left.and.right.slash"
    static let bluetoothPromptSystemName = "antenna.radiowaves.left.and.right"
}
