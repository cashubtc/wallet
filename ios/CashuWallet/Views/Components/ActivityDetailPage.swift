import SwiftUI

/// A receipt or stored request pushed on Home's or History's stack. Each body
/// keeps its adaptive QR, status cues and pinned actions; the page adds the
/// title, the one trailing Share control and the canvas.
struct ActivityDetailPage<Content: View>: View {
    let title: String
    var onShare: (() -> Void)?
    @ViewBuilder var content: () -> Content

    var body: some View {
        content()
            .activityPageChrome(title: title)
            .toolbar {
                if let onShare {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button(action: onShare) {
                            Image(systemName: "square.and.arrow.up")
                                .toolbarIconTapTarget()
                        }
                        .accessibilityLabel("Share")
                    }
                }
            }
    }
}

extension EnvironmentValues {
    /// True inside a receipt or request that is a page: pushed on Home's or
    /// History's stack, or just made in Receive. A long description's Read more
    /// then pushes onto the same stack; on a sheet it rises as another.
    @Entry var isActivityPage = false
}

extension View {
    /// Chrome for a page pushed from a receipt row: an inline centred title,
    /// the native back chevron and edge swipe, and the same flat canvas as
    /// Home and History.
    func activityPageChrome(title: String) -> some View {
        self
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(Color(uiColor: .systemBackground).ignoresSafeArea())
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            // The buttons keep the fills they had on the sheet.
            .environment(\.bottomSheetSurfaceStyle, .compact)
            .environment(\.isActivityPage, true)
    }

    /// A surface opened from a row: pushed onto the page's stack when the row
    /// is on a page, a full-height sheet when it is on a sheet (Send's reviews).
    @ViewBuilder
    func activityNestedSurface<Destination: View>(
        isPresented: Binding<Bool>,
        pushes: Bool,
        @ViewBuilder destination: @escaping () -> Destination
    ) -> some View {
        if pushes {
            navigationDestination(isPresented: isPresented) {
                destination().environment(\.isActivityPage, true)
            }
        } else {
            sheet(isPresented: isPresented) {
                destination().presentationDetents([.large])
            }
        }
    }
}

extension View {
    /// Pins a receipt page's actions under its scrolling rows, on a canvas
    /// footer: the quiet buttons are see-through, so rows passing under them
    /// would show. Earlier systems fade the rows out above the actions.
    @ViewBuilder
    func activityPageFooter<Footer: View>(isPresent: Bool, @ViewBuilder footer: () -> Footer) -> some View {
        if !isPresent {
            self
        } else if #available(iOS 26, *) {
            self
                .scrollEdgeEffectStyle(.soft, for: .bottom)
                .safeAreaBar(edge: .bottom, spacing: 0) {
                    footer().background(Color(uiColor: .systemBackground))
                }
        } else {
            VStack(spacing: 0) {
                self.modifier(PayFlowBottomScrollFade())
                footer()
            }
        }
    }
}

/// `navigationDestination(item:)` needs a Hashable item, and the wallet's rows
/// are not. Two of these are the same page when their ids match: the page
/// follows the live row, so a status change never reads as a new page.
struct PushedItem<Value: Identifiable>: Hashable where Value.ID: Hashable {
    let value: Value
    static func == (lhs: Self, rhs: Self) -> Bool { lhs.value.id == rhs.value.id }
    func hash(into hasher: inout Hasher) { hasher.combine(value.id) }
}

extension Binding {
    /// Drives a push from a plain optional selection.
    func pushed<Item: Identifiable>() -> Binding<PushedItem<Item>?> where Value == Item?, Item.ID: Hashable {
        Binding<PushedItem<Item>?>(
            get: { wrappedValue.map(PushedItem.init) },
            set: { wrappedValue = $0?.value }
        )
    }
}
