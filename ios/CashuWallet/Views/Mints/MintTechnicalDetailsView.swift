import Cdk
import SwiftUI

/// What a mint reports about itself for support and developers: its address,
/// software, units, payment methods and the protocol features it supports.
/// Opened from the mint page's Technical details chip.
struct MintTechnicalDetailsView: View {
    let mint: MintInfo
    /// Nil until the mint has answered once; its own fields wait for it.
    let info: Cdk.MintInfo?
    let receiveMethods: [PaymentMethodKind]
    let sendMethods: [PaymentMethodKind]
    /// The NUT code column grows with the text, so "NUT-04" never wraps.
    @ScaledMetric(relativeTo: .caption) private var nutCodeWidth: CGFloat = 60

    var body: some View {
        ScrollView {
            VStack(spacing: 24) {
                section("Mint") {
                    DetailRowGroup {
                        DetailFactRow(label: "Address", value: mint.url, hint: "Copies the mint URL to clipboard") {
                            Clipboard.copy(mint.url, confirmation: "Copied mint URL")
                        }
                        if let version = info?.version {
                            DetailFactRow(label: "Software", value: "\(version.name) \(version.version)")
                        }
                        if !mint.units.isEmpty {
                            DetailFactRow(
                                label: mint.units.count > 1 ? "Units" : "Unit",
                                value: mint.units.joined(separator: ", ").uppercased()
                            )
                        }
                    }
                }

                if !receiveMethods.isEmpty || !sendMethods.isEmpty {
                    section("Payment methods") {
                        DetailRowGroup {
                            if !receiveMethods.isEmpty {
                                DetailFactRow(label: "Receive", value: names(receiveMethods))
                            }
                            if !sendMethods.isEmpty {
                                DetailFactRow(label: "Send", value: names(sendMethods))
                            }
                        }
                    }
                }

                if let nuts = info?.nuts {
                    section("Supported features") {
                        features(nuts)
                            .padding(.top, 4)
                            .detailRowColumn()
                    }
                }
            }
            .padding(.horizontal)
            .padding(.vertical, 16)
        }
        .scrollBounceBehavior(.basedOnSize)
        .navigationTitle("Technical details")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func names(_ methods: [PaymentMethodKind]) -> String {
        methods.map(\.displayName).joined(separator: ", ")
    }

    private func section<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            SectionHeader(title: title)
                .padding(.bottom, 2)
                .detailRowColumn()
                .accessibilityAddTraits(.isHeader)
            content()
        }
    }

    // MARK: - Protocol features

    /// A list on purpose: it is read down, feature by feature.
    private func features(_ nuts: Cdk.Nuts) -> some View {
        VStack(spacing: 0) {
            nutRow("NUT-04", "Mint", true)
            nutRow("NUT-05", "Melt", true)
            nutRow("NUT-07", "Token state check", nuts.nut07Supported)
            nutRow("NUT-08", "Lightning fee return", nuts.nut08Supported)
            nutRow("NUT-09", "Restore from seed", nuts.nut09Supported)
            nutRow("NUT-10", "Spending conditions", nuts.nut10Supported)
            nutRow("NUT-11", "P2PK locking", nuts.nut11Supported)
            nutRow("NUT-12", "DLEQ proofs", nuts.nut12Supported)
            nutRow("NUT-14", "HTLCs", nuts.nut14Supported)
            nutRow("NUT-20", "WebSocket updates", nuts.nut20Supported)
        }
    }

    private func nutRow(_ code: String, _ label: String, _ supported: Bool) -> some View {
        HStack(spacing: 10) {
            Text(code)
                .font(.system(.caption, design: .monospaced))
                .foregroundStyle(.secondary)
                .frame(minWidth: nutCodeWidth, alignment: .leading)
                .fixedSize()
            Text(label)
                .font(.caption)
                .foregroundStyle(supported ? .primary : .secondary)
            Spacer()
            Image(systemName: supported ? "checkmark" : "minus")
                .font(.caption)
                .foregroundStyle(.secondary)
        }
        .padding(.vertical, 7)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(label), \(code)")
        .accessibilityValue(supported ? "Supported" : "Not supported")
    }
}
