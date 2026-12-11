import SwiftUI

struct MintsListView: View {
    @EnvironmentObject var walletManager: WalletManager
    @ObservedObject private var settings = SettingsManager.shared
    @Environment(\.dynamicTypeSize) private var typeSize

    @State private var mintToRemove: MintInfo?
    @State private var showAddMintSheet = false
    @State private var showDiscoverySheet = false
    @State private var transfer: TransferPresentation?
    @State private var removalError: String?
    @State private var actionError: String?

    var body: some View {
        NavigationStack {
            List {
                if let removalError {
                    Section {
                        InlineNotice(message: removalError, severity: .error)
                    }
                }
                if !walletManager.mints.isEmpty {
                    Section {
                        ForEach(walletManager.mints) { mint in
                            mintRow(mint: mint)
                        }
                    }
                }

                Section {
                    // A transfer needs two ends.
                    if canTransfer {
                        Button {
                            transfer = TransferPresentation(mintURL: nil)
                        } label: {
                            actionRow(title: "Transfer", systemImage: "arrow.left.arrow.right")
                        }
                        .accessibilityIdentifier("mints-transfer-button")
                    }

                    Button {
                        showAddMintSheet = true
                    } label: {
                        actionRow(title: "Add mint", systemImage: "plus")
                    }
                    .accessibilityIdentifier("mints-add-button")

                    Button {
                        showDiscoverySheet = true
                    } label: {
                        actionRow(title: "Discover mints", systemImage: "magnifyingglass")
                    }
                }
            }
            .navigationTitle("Mints")
            .backdropSheet(isPresented: $showAddMintSheet) {
                // Detents live inside AddMintSheet so it hugs the form.
                AddMintSheet()
                    .environmentObject(walletManager)
            }
            .backdropSheet(isPresented: $showDiscoverySheet) {
                MintDiscoverySheet()
                    .environmentObject(walletManager)
                    .walletSheetSurface(fillsScreen: true)
            }
            .backdropSheet(item: $transfer) { presentation in
                MintTransferView(openedFromMintURL: presentation.mintURL)
                    .environmentObject(walletManager)
            }
            .refreshable {
                await walletManager.refreshMintInfo(force: true)
            }
            .task {
                await walletManager.refreshMintInfo()
            }
            .backdropSheet(item: $mintToRemove) { mint in
                ActionConfirmationSheet(
                    title: "Remove mint?",
                    message: MintRemovalPolicy.confirmationMessage(
                        mintName: mint.name,
                        hasUnfinishedTransfer: walletManager.hasUnfinishedMintTransfer(mintURL: mint.url)
                    ),
                    actionLabel: "Remove",
                    destructive: true
                ) {
                    removeMint(mint)
                }
            }
            // Softens this page while any sheet reported from its subtree is
            // up — the same canvas blur Home and History wear.
            .bottomSheetBackdropHost()
        }
        .accessibilityIdentifier("mints-screen")
        .errorBanner($actionError)
    }

    private func actionRow(title: String, systemImage: String) -> some View {
        HStack {
            Label(title, systemImage: systemImage)
                .foregroundStyle(.primary)
            Spacer()
            Image(systemName: "chevron.right")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(.tertiary)
        }
    }

    /// One sheet item for both ways in: the list's Transfer row, or a mint's
    /// menu, which starts the transfer on that mint.
    private struct TransferPresentation: Identifiable {
        let id = UUID()
        let mintURL: String?
    }

    private var canTransfer: Bool { walletManager.mints.count >= 2 }

    private var isActive: (MintInfo) -> Bool {
        { mint in walletManager.activeMint?.url == mint.url }
    }

    private func balanceText(_ mint: MintInfo) -> some View {
        Text(AmountFormatter.sats(mint.balance, useBitcoinSymbol: settings.useBitcoinSymbol))
            .font(.subheadline)
            .foregroundStyle(.secondary)
    }

    private func mintRow(mint: MintInfo) -> some View {
        NavigationLink(destination: MintDetailView(mint: mint)) {
            HStack(spacing: 12) {
                mintIcon(for: mint)
                    .overlay(alignment: .bottomTrailing) {
                        if isActive(mint) {
                            Circle()
                                .fill(.green)
                                .frame(width: 12, height: 12)
                                .overlay(
                                    Circle().stroke(Color(.systemBackground), lineWidth: 2)
                                )
                                .offset(x: 2, y: 2)
                        }
                    }

                // The balance is never split across lines. At the accessibility
                // sizes it moves under the address and the name takes the whole
                // width, as History's rows do; beside the name, the name gives
                // way first.
                VStack(alignment: .leading, spacing: 4) {
                    Text(mint.name)
                        .font(.body)
                    Text(mint.url)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                    if typeSize.isAccessibilitySize {
                        balanceText(mint)
                    }
                }
                if !typeSize.isAccessibilitySize {
                    Spacer()
                    balanceText(mint)
                        .fixedSize()
                        .layoutPriority(1)
                }
            }
            // The green dot marks the default mint by colour alone; surface the
            // same state to VoiceOver so it isn't encoded by colour only
            // (DESIGN.md — never encode state with colour alone).
            .accessibilityElement(children: .combine)
            .accessibilityValue(isActive(mint) ? "Default mint" : "")
        }
        .contextMenu {
            if canTransfer {
                Button { transfer = TransferPresentation(mintURL: mint.url) } label: {
                    Label("Transfer", systemImage: "arrow.left.arrow.right")
                }
            }
            Button { setActive(mint) } label: {
                Label("Set as Default", systemImage: "checkmark.circle")
            }
            Button(role: .destructive) {
                mintToRemove = mint
            } label: {
                Label("Remove", systemImage: "trash")
            }
        }
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            Button {
                mintToRemove = mint
            } label: {
                Label("Remove", systemImage: "trash")
            }
            .tint(.red)
        }
        .swipeActions(edge: .leading, allowsFullSwipe: true) {
            if !isActive(mint) {
                Button {
                    setActive(mint)
                } label: {
                    Label("Set as Default", systemImage: "checkmark.circle.fill")
                }
                .tint(.green)
            }
        }
    }

    @ViewBuilder
    private func mintIcon(for mint: MintInfo) -> some View {
        if let iconUrl = mint.iconUrl, let url = URL(string: iconUrl) {
            CachedAsyncImage(url: url) { image in
                image.resizable().aspectRatio(contentMode: .fill)
            } placeholder: {
                mintIconPlaceholder
            }
            .frame(width: 36, height: 36)
            .clipShape(Circle())
        } else {
            mintIconPlaceholder
        }
    }

    private var mintIconPlaceholder: some View {
        Circle()
            .fill(.quaternary)
            .frame(width: 36, height: 36)
            .overlay(
                Image(systemName: "bitcoinsign.bank.building")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            )
    }

    // MARK: - Actions

    private func setActive(_ mint: MintInfo) {
        actionError = nil
        Task {
            do {
                try await walletManager.setActiveMint(mint)
                ConfirmationToast.show("Default mint updated")
            } catch {
                actionError = error.userFacingWalletMessage
            }
        }
    }

    private func removeMint(_ mint: MintInfo) {
        Task {
            removalError = nil
            let removed = await walletManager.removeMint(mint)
            if !removed, !Task.isCancelled {
                removalError = walletManager.errorMessage
                    ?? "The mint could not be removed. Keep it connected and try again."
            }
        }
    }
}

#Preview {
    MintsListView()
        .environmentObject(WalletManager())
}
