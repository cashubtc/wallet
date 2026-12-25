import SwiftUI

/// Medium-detent picker shown when a Cashu Request can only be paid by adding a
/// mint the user doesn't hold yet. Lists the request's accepted mint URLs as
/// rich rows — real name + icon fetched through CDK
/// (`WalletManager.fetchMintPreviewInfo`), degrading to host + monogram when
/// offline. Tapping a row hands the URL back to the caller, which runs the
/// acquire-then-pay flow (and owns its own haptic). Replaces the old
/// `.confirmationDialog` balloon so this matches the app's other mint pickers.
struct AddMintToPaySheet: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject private var walletManager: WalletManager

    let mints: [String]
    let onSelect: (String) -> Void

    /// CDK mint-info previews keyed by mint URL. Rows show host + monogram
    /// immediately and upgrade to real name + icon as these land.
    @State private var previews: [String: MintPreview] = [:]
    @State private var previewTask: Task<Void, Never>?

    private struct MintPreview {
        let name: String?
        let iconUrl: String?
    }

    /// Measured height of the rows, driving a content-fit detent so the sheet
    /// hugs its mints instead of stretching to `.medium`.
    @State private var rowsHeight: CGFloat = 0

    /// Fixed sheet chrome around the measured rows: drag indicator + inline nav
    /// bar + a little bottom breathing room. Device- and width-independent — it's
    /// system chrome, not per-row or per-device layout padding.
    private static let navChrome: CGFloat = 96

    private var detentHeight: CGFloat {
        // Estimate the first frame (before measurement lands) so the sheet opens
        // near the right size instead of growing up from zero.
        let rows = rowsHeight > 0 ? rowsHeight : CGFloat(mints.count) * 68
        return rows + Self.navChrome
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 0) {
                    ForEach(mints, id: \.self) { url in
                        Button {
                            cancelPreviews()
                            dismiss()
                            onSelect(url)
                        } label: {
                            row(for: url)
                        }
                        .buttonStyle(.plain)
                    }
                }
                .onGeometryChange(for: CGFloat.self) { proxy in
                    proxy.size.height
                } action: { newHeight in
                    rowsHeight = newHeight
                }
            }
            .scrollBounceBehavior(.basedOnSize)
            .navigationTitle("Add a mint to pay")
            .navigationBarTitleDisplayMode(.inline)
        }
        .presentationDetents([.height(detentHeight)])
        .presentationDragIndicator(.visible)
        .compactBottomSheetSurface()
        .onAppear(perform: loadPreviews)
        .onDisappear(perform: cancelPreviews)
    }

    @ViewBuilder
    private func row(for url: String) -> some View {
        let host = mintHost(url)
        let name = resolvedName(for: url)
        HStack(spacing: 12) {
            MintAvatarView(iconUrl: previews[url]?.iconUrl, name: name ?? host, size: 40)

            VStack(alignment: .leading, spacing: 2) {
                Text(name ?? host)
                    .font(.body.weight(.medium))
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .truncationMode(.middle)
                Text(name == nil ? "Not in your wallet yet" : host)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .truncationMode(.middle)
            }

            Spacer()

            Image(systemName: "chevron.right")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(.tertiary)
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityLabel(name ?? host)
        .accessibilityHint("Adds this mint and pays")
    }

    private func resolvedName(for url: String) -> String? {
        guard let name = previews[url]?.name, !name.isEmpty else { return nil }
        return name
    }

    private func mintHost(_ url: String) -> String { URL(string: url)?.host ?? url }

    private func loadPreviews() {
        cancelPreviews()
        let pendingURLs = mints.filter { previews[$0] == nil }
        guard !pendingURLs.isEmpty else { return }
        previewTask = Task { @MainActor in
            for url in pendingURLs {
                guard !Task.isCancelled else { return }
                guard let info = await walletManager.fetchMintPreviewInfo(url: url) else { continue }
                guard !Task.isCancelled else { return }
                previews[url] = MintPreview(name: info.name, iconUrl: info.iconUrl)
            }
        }
    }

    private func cancelPreviews() {
        previewTask?.cancel()
        previewTask = nil
    }
}
