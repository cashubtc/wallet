import SwiftUI

/// Preflight caution, in the status screens' hero anatomy — glyph, message,
/// secondary detail — centered where the amount hero sits. Always the orange
/// warning triangle: a quote failure or balance shortfall spends nothing, so
/// it never wears the terminal failures' red. Shared by the pay confirm and
/// the transfer review (Android renders the identical `ConfirmCautionFace`).
struct ConfirmCautionFace: View {
    let message: String
    var detail: String?

    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.statusGlyph)
                .foregroundStyle(.orange)
                // The status screen's icon slot, so its title lands where theirs does.
                .frame(width: 72, height: 72)

            VStack(spacing: 8) {
                Text(message)
                    .font(.title2.weight(.semibold))
                    .multilineTextAlignment(.center)

                if let detail {
                    Text(detail)
                        .font(.body)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                }
            }
            .padding(.horizontal, 32)
        }
        .accessibilityElement(children: .combine)
    }
}
