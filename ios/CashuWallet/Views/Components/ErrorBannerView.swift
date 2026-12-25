import SwiftUI

// MARK: - Banner presentation (the transient channel)

extension View {
    /// Pins a floating error banner to the bottom safe area while `message` is
    /// non-nil. For failures that already happened and have nothing to fix in
    /// place — a backup that failed, a delete that didn't take.
    ///
    /// Do NOT use on screens whose bottom safe area is owned by a primary CTA
    /// (Send/Pay); those use `InlineNotice`.
    func errorBanner(
        _ message: Binding<String?>,
        severity: ErrorSeverity = .error,
        retry: (() -> Void)? = nil
    ) -> some View {
        modifier(ErrorBannerModifier(message: message, severity: severity, retry: retry))
    }
}

/// The floating banner. Not a general-purpose inline component — reach it only
/// through `.errorBanner(_:)`.
///
/// This is the one error surface that genuinely floats over content, so it is
/// the one that takes a material rather than a flat tint, matching the material
/// vocabulary in DESIGN.md. Colour stays on the icon.
struct ErrorBannerView: View {
    let message: String
    var severity: ErrorSeverity
    var retry: (() -> Void)? = nil
    var onDismiss: (() -> Void)? = nil

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 10) {
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                Image(systemName: severity.icon)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(severity.foreground)
                    .accessibilityHidden(true)

                // Selectable, so a mint's own error can be copied into a
                // support message with a long press. Dismiss stays its own
                // button, so the two never compete.
                Text(message)
                    .font(.subheadline)
                    .foregroundStyle(.primary)
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .textSelection(.enabled)
            }
            .accessibilityElement(children: .combine)
            .accessibilityLabel(severity.announcementPrefix + message)

            if let retry {
                // The 44pt frame sits inside the label: outside the button it
                // grew the layout but left the tappable area at the word.
                Button(action: retry) {
                    Text("Retry")
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .font(.subheadline.weight(.semibold))
                .buttonStyle(.plain)
                .foregroundStyle(severity.foreground)
            }

            if let onDismiss {
                Button(action: onDismiss) {
                    Image(systemName: "xmark")
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(.secondary)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Dismiss")
            }
        }
        .padding(12)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .onAppear {
            guard severity != .info else { return }
            AccessibilityNotification.Announcement(message).post()
        }
    }
}

private struct ErrorBannerModifier: ViewModifier {
    @Binding var message: String?
    var severity: ErrorSeverity
    var retry: (() -> Void)?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func body(content: Content) -> some View {
        content
            .safeAreaInset(edge: .bottom) {
                if let message {
                    ErrorBannerView(
                        message: message,
                        severity: severity,
                        retry: retry,
                        onDismiss: { withAnimation(CashuMotion.settle) { self.message = nil } }
                    )
                    .padding(.horizontal)
                    .padding(.bottom, 8)
                    // Enter slides up from the bottom edge; exit is a quiet fade
                    // only — the user's focus has already moved on. The fading
                    // banner lets taps through to whatever it uncovers.
                    .transition(
                        reduceMotion
                            ? AnyTransition.opacity.combined(with: .leavesInert)
                            : .asymmetric(
                                insertion: .move(edge: .bottom).combined(with: .opacity),
                                removal: AnyTransition.opacity.combined(with: .leavesInert)
                            )
                    )
                }
            }
            // Reduce Motion fades the banner rather than cutting it in: the
            // transition is opacity alone there, and a fade still says it arrived.
            .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.settle, value: message)
    }
}
