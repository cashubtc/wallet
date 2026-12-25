import Foundation

/// BOLT12 counters are cumulative. Preserve the acknowledged total across
/// receipt dismissal and ignore stale snapshots or already-paid saved offers.
struct ReusableMintPaymentObservation {
    private var quoteID: String?
    private var amountIssued: UInt64 = 0

    mutating func startObserving(quoteID: String, amountIssued: UInt64) {
        guard self.quoteID != quoteID else { return }
        self.quoteID = quoteID
        self.amountIssued = amountIssued
    }

    mutating func newlyIssuedAmount(_ currentAmountIssued: UInt64) -> UInt64? {
        guard currentAmountIssued > amountIssued else { return nil }
        let received = currentAmountIssued - amountIssued
        amountIssued = currentAmountIssued
        return received
    }
}
