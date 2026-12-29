import SwiftUI

struct NativeEmptyState: View {
    enum Style {
        case fullScreen
        case section
        case compact

        var iconSize: CGFloat {
            switch self {
            case .fullScreen: return 56
            case .section: return 42
            case .compact: return 30
            }
        }

        var titleFont: Font {
            switch self {
            case .fullScreen: return .title2.weight(.semibold)
            case .section: return .headline.weight(.semibold)
            case .compact: return .subheadline.weight(.semibold)
            }
        }

        var descriptionFont: Font {
            switch self {
            case .fullScreen: return .body
            case .section, .compact: return .subheadline
            }
        }

        var spacing: CGFloat {
            switch self {
            case .fullScreen: return 12
            case .section: return 10
            case .compact: return 8
            }
        }

        var verticalPadding: CGFloat {
            switch self {
            case .fullScreen: return 0
            case .section: return 32
            case .compact: return 24
            }
        }

        var maxHeight: CGFloat? {
            switch self {
            case .fullScreen: return .infinity
            case .section, .compact: return nil
            }
        }
    }

    let title: String
    let systemImage: String
    var description: String?
    var style: Style = .fullScreen
    // Optional text-only glass CTA grouped inside the centered cluster (e.g. Send's
    // zero-balance "Receive"). Both nil by default, so icon+title+description call sites
    // are unaffected.
    var actionTitle: String? = nil
    var action: (() -> Void)? = nil

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var isPresented = false

    private var allowsEntranceMotion: Bool {
        switch style {
        case .fullScreen: return false
        case .section, .compact: return true
        }
    }

    var body: some View {
        VStack(spacing: style.spacing) {
            VStack(spacing: style.spacing) {
                icon

                VStack(spacing: 4) {
                    // Wraps rather than truncates, as the description does: in
                    // Home's fixed-height slot at the largest text sizes the
                    // title was cut to "No Activit…".
                    Text(title)
                        .font(style.titleFont)
                        .multilineTextAlignment(.center)
                        .fixedSize(horizontal: false, vertical: true)

                    if let description {
                        Text(description)
                            .font(style.descriptionFont)
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
            // Combine only the glyph + copy; the CTA below stays a separate,
            // activatable accessibility element.
            .accessibilityElement(children: .combine)

            if let actionTitle, let action {
                Button(actionTitle, action: action)
                    .glassButton()
                    .padding(.top, 8)
            }
        }
        .padding(.horizontal, 32)
        .padding(.vertical, style.verticalPadding)
        .opacity(!allowsEntranceMotion || isPresented ? 1 : 0)
        .scaleEffect(
            reduceMotion || !allowsEntranceMotion ? 1 : (isPresented ? 1 : 0.96)
        )
        .offset(
            y: reduceMotion || !allowsEntranceMotion ? 0 : (isPresented ? 0 : 8)
        )
        // The standard block arrival: no overshoot, so the block settles
        // rather than springs, and the icon holds still.
        .animation(
            allowsEntranceMotion ? (reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow) : nil,
            value: isPresented
        )
        // Centering frame lives OUTSIDE the .animation scope: on a fresh mount
        // (e.g. the History tab remounting) the spring must not interpolate this
        // full-screen frame's origin, or the whole block flies in from the
        // top-left corner while layout settles. Only the content fades/rises.
        .frame(maxWidth: .infinity, maxHeight: style.maxHeight)
        // Full-tab empty states remount during ordinary navigation, so they
        // stay still; the one-shot entrance is for the rarer section and
        // compact states an explicit action causes.
        .task { isPresented = true }
    }

    private var icon: some View {
        Image(systemName: systemImage)
            .font(.system(size: style.iconSize, weight: .semibold))
            .symbolRenderingMode(.hierarchical)
            .foregroundStyle(.secondary)
            .opacity(0.62)
    }
}
