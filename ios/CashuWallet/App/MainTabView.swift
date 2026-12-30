import SwiftUI

struct MainTabView: View {
    @EnvironmentObject var navigationManager: NavigationManager
    @State private var selectedTab: Tab

    enum Tab {
        case wallet
        case history
        case mints
    }

    /// `initialTab` is for the debug catalog's `tabs-history`; the app opens on
    /// the wallet.
    init(initialTab: Tab = .wallet) {
        _selectedTab = State(initialValue: initialTab)
    }
    
    var body: some View {
        TabView(selection: $selectedTab) {
            MainWalletView(
                onViewAllHistory: { selectedTab = .history },
                isHistoryTabSelected: selectedTab == .history
            )
                .tabItem {
                    Label("Wallet", systemImage: "creditcard.fill")
                }
                .tag(Tab.wallet)
            
            tabContent(for: .history) {
                HistoryView()
            }
                .tabItem {
                    Label("History", systemImage: "clock.fill")
                }
                .tag(Tab.history)
            
            tabContent(for: .mints) {
                MintsListView()
            }
                .tabItem {
                    Label("Mints", systemImage: "bitcoinsign.bank.building.fill")
                }
                .tag(Tab.mints)
            
        }
        // Leaving the wallet (the History tab, View all activity) while a
        // sheet hands off drops the page it was handing off to, so it does
        // not open on the way back to the wallet.
        .onChange(of: selectedTab) { _, tab in
            if tab != .wallet { navigationManager.cancelPendingSurface() }
        }
        // Host flow sheets at the TabView level so deep links (such as
        // `cashu:creq...`) can present Send over whichever tab is active
        // instead of failing silently when Wallet is not selected.
        .walletFlowSheets(onViewHistory: { selectedTab = .history })
        // Sheets deeper in a tab (Settings → Savings → Move) open History too.
        .environment(\.openHistory, { selectedTab = .history })
    }

    @ViewBuilder
    private func tabContent<Content: View>(
        for tab: Tab,
        @ViewBuilder content: () -> Content
    ) -> some View {
        if selectedTab == tab {
            content()
        } else {
            Color.clear
        }
    }
}
