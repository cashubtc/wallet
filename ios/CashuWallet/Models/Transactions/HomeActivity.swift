import Foundation

/// Recent includes completed payments and funds awaiting settlement or reclaim.
enum HomeActivity {
    static func recentTransactions(
        from transactions: [WalletTransaction],
        limit: Int
    ) -> [WalletTransaction] {
        transactions
            // An in-flight deposit is money moving; an address nothing has
            // reached yet is only a request, like an unpaid invoice.
            .filter {
                $0.status == .completed
                    || ($0.kind == .ecash && $0.type == .outgoing && $0.status == .pending)
                    || ($0.kind == .onchain && $0.status == .pending && !$0.isUnfundedAddress)
            }
            .sorted { $0.date > $1.date }
            .prefix(max(0, limit))
            .map { $0 }
    }
}
