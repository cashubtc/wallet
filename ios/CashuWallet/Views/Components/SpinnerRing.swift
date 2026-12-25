import SwiftUI

/// 64pt loading ring that shares the checkmark's diameter, so the processing →
/// success cross-fade reads as the ring "closing" into the check rather than a
/// small pill spinner jumping to a large glyph.
/// Shared indeterminate ring, sized to the status glyph slot. Internal so the
/// melt confirm can put the same spinner in its hero band while the quote is
/// in flight — one wait animation across the whole pay flow.
struct SpinnerRing: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var spinning = false

    var body: some View {
        Group {
            if reduceMotion {
                // Reduce Motion: hand off to the system indicator rather than a
                // hand-rolled infinite rotation. It still conveys indeterminate
                // progress without the custom repeatForever spin.
                ProgressView()
                    .controlSize(.large)
                    .tint(.accentColor)
            } else {
                Circle()
                    .trim(from: 0.1, to: 1.0)
                    .stroke(Color.accentColor, style: StrokeStyle(lineWidth: 6, lineCap: .round))
                    .rotationEffect(.degrees(spinning ? 360 : 0))
                    .animation(.linear(duration: 0.9).repeatForever(autoreverses: false), value: spinning)
                    .onAppear { spinning = true }
            }
        }
        .frame(width: 64, height: 64)
        .accessibilityLabel("Processing")
    }
}
