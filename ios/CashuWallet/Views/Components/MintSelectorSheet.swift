import SwiftUI

struct MintSelectorSheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var walletManager: WalletManager
    @Environment(WalletMints.self) private var walletMints
    @Binding private var selectedMint: MintInfo?
    private let mints: [MintInfo]?
    private let paymentMethod: PaymentMethodKind?
    private let amountlessBolt11: Bool
    private let minimumAmount: UInt64?
    private let title: LocalizedStringKey
    /// Why a listed mint cannot be chosen, or nil when it can. Such a mint
    /// stays in the list, dimmed, with the reason in place of its balance, so
    /// the user can see why it is not on offer.
    private let unavailableReason: ((MintInfo) -> String?)?
    private let onSelect: ((MintInfo) -> Void)?

    /// A stable viewport for the title and roughly four mint rows. Additional
    /// mints scroll within the picker rather than increasing the sheet height.
    private static let pickerHeight: CGFloat = 368

    init(
        selectedMint: Binding<MintInfo?>,
        mints: [MintInfo]? = nil,
        paymentMethod: PaymentMethodKind? = nil,
        amountlessBolt11: Bool = false,
        minimumAmount: UInt64? = nil,
        title: LocalizedStringKey = "Choose mint",
        unavailableReason: ((MintInfo) -> String?)? = nil,
        onSelect: ((MintInfo) -> Void)? = nil
    ) {
        _selectedMint = selectedMint
        self.mints = mints
        self.paymentMethod = paymentMethod
        self.amountlessBolt11 = amountlessBolt11
        self.minimumAmount = minimumAmount
        self.title = title
        self.unavailableReason = unavailableReason
        self.onSelect = onSelect
    }

    var body: some View {
        NavigationStack {
            Group {
                if sourceMints.isEmpty {
                    emptyStateView
                } else {
                    mintListView
                }
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
        }
        .presentationDetents([.height(Self.pickerHeight)])
        .presentationDragIndicator(.visible)
        .compactBottomSheetSurface()
    }

    private var emptyStateView: some View {
        NativeEmptyState(
            title: "No Mints Available",
            systemImage: "bitcoinsign.bank.building",
            description: "Add a mint from Settings to get started."
        )
    }

    /// A mint that can't pay with `paymentMethod` stays listed, dimmed, with
    /// the reason in place of its balance, so the user sees why it is not on
    /// offer rather than finding it missing.
    private func reason(for mint: MintInfo) -> String? {
        if let reason = unavailableReason?(mint) { return reason }
        guard let paymentMethod, !mint.canMelt(paymentMethod, amountless: amountlessBolt11) else { return nil }
        return paymentMethod.meltUnavailableReason(amountless: amountlessBolt11)
    }

    private var displayMints: [MintInfo] {
        MintSelection.sorted(
            sourceMints,
            selectedID: selectedMint?.id,
            isAvailable: unavailableReason != nil || paymentMethod != nil
                ? { reason(for: $0) == nil }
                : nil,
            minimumAmount: minimumAmount
        )
    }

    private var sourceMints: [MintInfo] {
        mints ?? walletMints.all
    }

    private var mintListView: some View {
        ScrollView {
            VStack(spacing: 0) {
                ForEach(displayMints) { mint in
                    let reason = reason(for: mint)
                    Button(action: { selectMint(mint) }) {
                        MintPickerRow(mint: mint, subtitle: reason ?? mintSubtitle(for: mint), isSelected: selectedMint?.id == mint.id, showsSelectionBadge: true,
                                      subtitleIsAmount: reason == nil && mintSubtitle(for: mint) == balanceSubtitle(for: mint),
                                      address: MintInfo.distinguishingAddress(for: mint, among: displayMints))
                        .padding(.horizontal, 20)
                        .padding(.vertical, 12)
                        .contentShape(Rectangle())
                        .opacity(reason == nil ? 1 : DisabledControlOpacity.content)
                    }
                    .buttonStyle(.plain)
                    .disabled(reason != nil)
                }
            }
        }
        .scrollBounceBehavior(.basedOnSize)
    }

    private func balanceSubtitle(for mint: MintInfo) -> String {
        SettingsManager.shared.formatAmountBalance(mint.balance) + " sat"
    }

    private func mintSubtitle(for mint: MintInfo) -> String {
        let balance = balanceSubtitle(for: mint)
        if let minimumAmount, mint.balance < minimumAmount {
            return "\(balance) - below amount"
        }

        guard paymentMethod != nil else {
            return balance
        }

        let methods = mint.supportedMeltMethods
            .sorted { $0.sortOrder < $1.sortOrder }
            .map(\.displayName)
            .joined(separator: ", ")
        return "\(balance) - \(methods)"
    }

    private func selectMint(_ mint: MintInfo) {
        if let onSelect {
            selectedMint = mint
            onSelect(mint)
            dismiss()
            return
        }

        Task {
            do {
                try await walletManager.setActiveMint(mint)
                await MainActor.run {
                    selectedMint = mint
                    dismiss()
                }
            } catch {
                print("Failed to set active mint: \(error)")
                await MainActor.run {
                    selectedMint = mint
                    dismiss()
                }
            }
        }
    }
}
