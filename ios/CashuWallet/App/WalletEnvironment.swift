import SwiftUI

extension View {
    /// Hands the wallet to the views below: `WalletManager` to act on it, and
    /// its balances, mints and history to show. A screen reads what it shows
    /// from those three, so it redraws for them alone.
    func wallet(_ walletManager: WalletManager) -> some View {
        environmentObject(walletManager)
            .environment(walletManager.balances)
            .environment(walletManager.mintList)
            .environment(walletManager.history)
    }
}
