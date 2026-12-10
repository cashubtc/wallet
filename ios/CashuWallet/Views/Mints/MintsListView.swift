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

    /// The icon beside the title, and above it at the accessibility text
    /// sizes, where beside it the title gets so little width that a word
    /// breaks mid-word ("Discov-er"). Above, the title has the row's width
    /// and wraps between words.
    @ViewBuilder
    private func actionRow(title: String, systemImage: String) -> some View {
        if typeSize.isAccessibilitySize {
            VStack(alignment: .leading, spacing: 4) {
                Image(systemName: systemImage)
                    .accessibilityHidden(true)
                HStack {
                    Text(title)
                        .fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 8)
                    actionChevron
                }
            }
            .foregroundStyle(.primary)
        } else {
            HStack {
                Label(title, systemImage: systemImage)
                    .foregroundStyle(.primary)
                Spacer()
                actionChevron
            }
        }
    }

    private var actionChevron: some View {
        Image(systemName: "chevron.right")
            .font(.footnote.weight(.semibold))
            .foregroundStyle(.tertiary)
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

    private func mintRow(mint: MintInfo) -> some View {
        NavigationLink(destination: MintDetailView(mint: mint)) {
            // At the accessibility sizes the icon sits above the name, so the
            // name, address and balance get the row's whole width.
            let layout = typeSize.isAccessibilitySize
                ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
                : AnyLayout(HStackLayout(spacing: 12))
            layout {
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

                // At the accessibility sizes the balance always sits under
                // the address, as History's amounts do; below them it moves
                // there only when it would leave the name too little room.
                BalanceBesideOrBelow(alwaysBelow: typeSize.isAccessibilitySize) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(mint.name)
                            .font(.body)
                        // The host and path without the scheme. Mints served
                        // under one host differ at the end of their URLs
                        // (LNbits puts each under its own path), so cut the
                        // middle and keep both ends.
                        Text(mint.listAddress)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                            .truncationMode(.middle)
                    }
                    mintBalance(mint)
                        .modifier(WholeAmountLine(fitted: true))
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
            // Already the default: shown but off, as the swipe action hides
            // it, so the menu keeps its shape and the tap can't announce a
            // change that didn't happen.
            Button { setActive(mint) } label: {
                Label("Set as Default", systemImage: "checkmark.circle")
            }
            .disabled(isActive(mint))
            Button(role: .destructive) {
                mintToRemove = mint
            } label: {
                Label("Remove", systemImage: "trash")
            }
        }
        // A full swipe runs the action, as on Android. Remove is safe to
        // reach that way: it opens the confirmation, it never removes by
        // itself.
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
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

    private func mintBalance(_ mint: MintInfo) -> some View {
        Text(AmountFormatter.sats(mint.balance, useBitcoinSymbol: settings.useBitcoinSymbol))
            .font(.subheadline)
            .monospacedDigit()
            .foregroundStyle(.secondary)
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

/// A mint row's name and address, with its balance beside them while the
/// name keeps at least as much room as the balance, and under the address
/// once it would not (a long balance, the largest text sizes, a narrow phone),
/// so the name is never squeezed to a sliver. The balance is never split: on
/// its own line it scales down if it still outruns the width.
private struct BalanceBesideOrBelow: Layout {
    /// The balance goes under the text whatever its width.
    var alwaysBelow = false
    var spacing: CGFloat = 12
    var belowSpacing: CGFloat = 4

    private func fitsBeside(_ width: CGFloat, balance: LayoutSubview) -> Bool {
        !alwaysBelow && balance.sizeThatFits(.unspecified).width <= (width - spacing) / 2
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard subviews.count == 2 else { return .zero }
        let text = subviews[0], balance = subviews[1]
        let balanceIdeal = balance.sizeThatFits(.unspecified)
        guard let width = proposal.width, width.isFinite else {
            let textIdeal = text.sizeThatFits(.unspecified)
            return CGSize(width: textIdeal.width + spacing + balanceIdeal.width,
                          height: max(textIdeal.height, balanceIdeal.height))
        }
        if fitsBeside(width, balance: balance) {
            let textSize = text.sizeThatFits(ProposedViewSize(width: width - balanceIdeal.width - spacing, height: nil))
            return CGSize(width: width, height: max(textSize.height, balanceIdeal.height))
        }
        let textSize = text.sizeThatFits(ProposedViewSize(width: width, height: nil))
        let balanceSize = balance.sizeThatFits(ProposedViewSize(width: width, height: nil))
        return CGSize(width: width, height: textSize.height + belowSpacing + balanceSize.height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        guard subviews.count == 2 else { return }
        let text = subviews[0], balance = subviews[1]
        let balanceIdeal = balance.sizeThatFits(.unspecified)
        if fitsBeside(bounds.width, balance: balance) {
            text.place(at: CGPoint(x: bounds.minX, y: bounds.midY), anchor: .leading,
                       proposal: ProposedViewSize(width: bounds.width - balanceIdeal.width - spacing, height: nil))
            balance.place(at: CGPoint(x: bounds.maxX, y: bounds.midY), anchor: .trailing,
                          proposal: ProposedViewSize(balanceIdeal))
        } else {
            let textSize = text.sizeThatFits(ProposedViewSize(width: bounds.width, height: nil))
            text.place(at: CGPoint(x: bounds.minX, y: bounds.minY), anchor: .topLeading,
                       proposal: ProposedViewSize(width: bounds.width, height: nil))
            balance.place(at: CGPoint(x: bounds.minX, y: bounds.minY + textSize.height + belowSpacing),
                          anchor: .topLeading, proposal: ProposedViewSize(width: bounds.width, height: nil))
        }
    }
}

#Preview {
    MintsListView()
        .environmentObject(WalletManager())
}
