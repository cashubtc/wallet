import SwiftUI

/// The first-mint step's picks and actions. The onboarding root holds it,
/// because the chassis offers the actions and because the picks must survive a
/// step back to the seed phrase.
@MainActor
@Observable
final class OnboardingFirstMintModel {
    let recommendedMints: [RecommendedMint] = RecommendedMint.suggested
    var selectedMintUrls: Set<String> = []
    private(set) var customMintUrls: [String] = []
    var showCustomMintInput = false
    var customMintInput = ""
    private(set) var isAddingFirstMints = false
    private(set) var currentAddingMint: String?
    private(set) var errorMessage: String?
    private(set) var errorSeverity: ErrorSeverity = .error

    /// Add-first-mint field carries both validation advisories and connect failures.
    private func setNotice(_ message: String?, severity: ErrorSeverity = .error) {
        errorMessage = message
        errorSeverity = severity
    }

    func commitCustomMintInput(restore: RestoreFlowModel, using walletManager: WalletManager) {
        if customMintInput.isEmpty {
            if let pasted = UIPasteboard.general.string {
                customMintInput = pasted.trimmingCharacters(in: .whitespacesAndNewlines)
            }
            return
        }
        guard let normalized = RestoreFlowModel.normalizedMintURL(from: customMintInput) else {
            setNotice("That doesn't look like a mint URL.", severity: .caution)
            return
        }
        if recommendedMints.contains(where: { $0.url == normalized }) || customMintUrls.contains(normalized) {
            setNotice("That mint is already in the list.", severity: .caution)
            return
        }
        HapticFeedback.selection()
        errorMessage = nil
        withAnimation(CashuMotion.settle) {
            customMintUrls.append(normalized)
            selectedMintUrls.insert(normalized)
            customMintInput = ""
            showCustomMintInput = false
        }
        restore.fetchStagedMintInfo(normalized, using: walletManager)
    }

    func continueFromFirstMint(
        restore: RestoreFlowModel,
        using walletManager: WalletManager,
        onFinished: @escaping @MainActor () -> Void
    ) {
        if !customMintInput.isEmpty {
            commitCustomMintInput(restore: restore, using: walletManager)
            return
        }
        guard !selectedMintUrls.isEmpty else { return }
        isAddingFirstMints = true
        errorMessage = nil

        Task { @MainActor in
            // Preserve recommended list order; custom URLs go last in entry order.
            let ordered = recommendedMints.map(\.url).filter { selectedMintUrls.contains($0) }
                + customMintUrls.filter { selectedMintUrls.contains($0) }

            for url in ordered {
                currentAddingMint = url
                do {
                    try await walletManager.addMint(url: url)
                } catch {
                    setNotice("Couldn't connect to \(RestoreFlowModel.shortenedURL(url)). \(error.userFacingWalletMessage)")
                    AppLogger.wallet.error("First-mint add error for \(url): \(error)")
                    isAddingFirstMints = false
                    currentAddingMint = nil
                    return
                }
            }
            currentAddingMint = nil
            isAddingFirstMints = false
            HapticFeedback.notification(.success)
            onFinished()
        }
    }
}

struct OnboardingFirstMintStage: View {
    @EnvironmentObject private var walletManager: WalletManager
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Bindable var firstMint: OnboardingFirstMintModel
    /// Holds the names and logos fetched for mints added by URL.
    let restore: RestoreFlowModel
    let onBack: () -> Void
    @State private var appeared = false

    var body: some View {
        VStack(spacing: 0) {
            OnboardingBackButton {
                guard !firstMint.isAddingFirstMints else { return }
                onBack()
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, OnboardingMetrics.gutter)
            .padding(.top, OnboardingMetrics.barTopInset)

            // At accessibility sizes the header alone fills the room above
            // Continue, which left the mint list no height at all. There it
            // scrolls with the list instead of standing above it.
            if !dynamicTypeSize.isAccessibilitySize {
                firstMintHeader
                    .padding(.top, OnboardingMetrics.titleGap)
            }

            firstMintList
                .padding(.top, dynamicTypeSize.isAccessibilitySize ? 0 : 16)
        }
        .animation(CashuMotion.settle, value: firstMint.errorMessage)
        .onAppear {
            appeared = true
        }
    }

    private var firstMintHeader: some View {
        OnboardingStagger(appeared: appeared, index: 0) {
            OnboardingStepHeader(
                title: "Pick your first mint.",
                subhead: "Mints issue your ecash and redeem it for Bitcoin. Add more anytime in Settings."
            )
        }
    }

    private var firstMintList: some View {
        ScrollView {
            if dynamicTypeSize.isAccessibilitySize {
                firstMintHeader
                    .padding(.top, OnboardingMetrics.titleGap)
                    .padding(.bottom, 4)
            }

            VStack(spacing: 0) {
                let allRows: [String] = firstMint.recommendedMints.map(\.url) + firstMint.customMintUrls

                ForEach(Array(allRows.enumerated()), id: \.element) { index, url in
                    firstMintRow(url: url)
                }
            }
            .padding(.horizontal, 28)
            .padding(.top, 12)

            if firstMint.showCustomMintInput {
                // The row stops taking touches once its mint is added, so a
                // second tap on its button cannot paste the clipboard into a
                // field that is already going.
                customMintInputRow
                    .padding(.horizontal, 28)
                    .padding(.top, 12)
                    .transition((reduceMotion ? AnyTransition.opacity : .opacity.combined(with: .move(edge: .top)))
                        .combined(with: .leavesInert))
            } else {
                Button(action: {
                    HapticFeedback.selection()
                    withAnimation(CashuMotion.settle) { firstMint.showCustomMintInput = true }
                }) {
                    HStack(spacing: 6) {
                        Image(systemName: "plus")
                        Text("Add by URL")
                    }
                    .padding(.vertical, 14)
                    .frame(maxWidth: .infinity)
                }
                .textLinkButton()
                .padding(.top, 4)
                .accessibilityIdentifier("onboarding-add-custom-mint")
            }

            if let error = firstMint.errorMessage {
                InlineNotice(message: error, severity: firstMint.errorSeverity)
                    .padding(.horizontal, 28)
                    .padding(.top, 8)
                    .transition(reduceMotion ? .opacity : .opacity.combined(with: .move(edge: .top)))
            }

            if let current = firstMint.currentAddingMint, firstMint.isAddingFirstMints {
                HStack(spacing: 8) {
                    ProgressView().controlSize(.small)
                    Text("Connecting to \(RestoreFlowModel.shortenedURL(current))…")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                .padding(.top, 8)
            }
        }
    }

    @ViewBuilder
    private func firstMintRow(url: String) -> some View {
        let selected = firstMint.selectedMintUrls.contains(url)
        let recommended = firstMint.recommendedMints.first(where: { $0.url == url })

        Button(action: {
            HapticFeedback.selection()
            withAnimation(CashuMotion.settle) {
                if selected {
                    firstMint.selectedMintUrls.remove(url)
                } else {
                    firstMint.selectedMintUrls.insert(url)
                }
            }
        }) {
            let avatar = MintAvatarView(
                iconUrl: recommended?.iconUrl ?? restore.stagedMintIconUrls[url],
                name: recommended?.name ?? restore.stagedMintName(for: url)
            )
            let check = Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                .font(.title2)
                .foregroundStyle(selected ? .primary : Color.primary.opacity(0.22))
                .symbolRenderingMode(.hierarchical)
                .contentTransition(.symbolEffect(.replace))
            let labels = VStack(alignment: .leading, spacing: 2) {
                Text(recommended?.name ?? restore.stagedMintName(for: url))
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.primary)
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? 2 : 1)

                Text(RestoreFlowModel.shortenedURL(url))
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .truncationMode(.middle)
            }
            Group {
                if dynamicTypeSize.isAccessibilitySize {
                    // The icon and the check share a line above the name, as
                    // the Mints list stacks its rows, so the name has the
                    // whole width instead of ending in "…" or breaking a word.
                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            avatar
                            Spacer()
                            check
                        }
                        labels
                    }
                } else {
                    HStack(spacing: 12) {
                        avatar
                        labels
                        Spacer()
                        check
                    }
                }
            }
            .padding(.vertical, 12)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private var customMintInputRow: some View {
        // Styled to read as the same control as the Recover-funds mint field
        // (`OnboardingRestoreMintsStage`): system font, standard placeholder, 14pt
        // corner. It used to be monospaced with a hand-rolled placeholder
        // overlay — a URL you type is input like any other, not code.
        HStack(spacing: 10) {
            TextField("mint.example.com", text: $firstMint.customMintInput)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .keyboardType(.URL)
                .textContentType(.URL)
                .submitLabel(.done)
                .onSubmit { firstMint.commitCustomMintInput(restore: restore, using: walletManager) }
                .foregroundStyle(.primary)
                .tint(.primary)
                .accessibilityIdentifier("onboarding-custom-mint-field")

            Button(action: { firstMint.commitCustomMintInput(restore: restore, using: walletManager) }) {
                // Padding expands the hit area to 44pt; the negative outer
                // padding cancels the layout growth so the row keeps its height.
                Image(systemName: firstMint.customMintInput.isEmpty ? "doc.on.clipboard" : "arrow.right.circle.fill")
                    .font(.title3.weight(.medium))
                    .foregroundStyle(firstMint.customMintInput.isEmpty ? .secondary : .primary)
                    .padding(10)
                    .contentShape(Rectangle())
                    .padding(-10)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(firstMint.customMintInput.isEmpty ? "Paste from clipboard" : "Add mint")
            .accessibilityHint(firstMint.customMintInput.isEmpty ? "Pastes mint URL from clipboard" : "Adds mint to the list")
            .accessibilityIdentifier("onboarding-commit-custom-mint")
        }
        .padding(.vertical, 14)
        .padding(.horizontal, 14)
        .background(.thinMaterial, in: RoundedRectangle(cornerRadius: 14))
    }
}
