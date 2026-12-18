import Foundation

/// The single SF Symbol for Nearby wherever it appears: Send's method row,
/// the receiver's pill on a Cashu Request, and Settings › Nearby payments.
///
/// `dot.scope` reads as a radar searching around you, matches SF Pro's optical
/// metrics, names no transport, and shares no arcs with Tap's `wave.3.right`.
enum NearbyIcon {
    static let systemName = "dot.scope"
    static let bluetoothOffSystemName = "antenna.radiowaves.left.and.right.slash"
    static let bluetoothPromptSystemName = "antenna.radiowaves.left.and.right"
}
