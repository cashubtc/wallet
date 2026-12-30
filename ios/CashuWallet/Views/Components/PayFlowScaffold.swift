import SwiftUI

enum PayFlowContentLayout {
    case anchoredScrollable
    case centered
}

/// How much room the anchored layout gives the hero.
enum PayFlowHeroBand {
    /// The upper-middle anchor and the fixed 220pt band shared by every pay
    /// flow, so the details hold one Y from confirm to success.
    case standard
    /// A short inset and a band that hugs the amount, for a review whose rows
    /// (fee speed, fee, total, coins) must all be on screen without scrolling.
    case compact
}

/// Shared vertical scaffold for Pay flow screens. Its default anchored layout keeps the
/// payment-details block at the **same** vertical position across confirm →
/// processing → success (no jump as the state changes). Layout contract:
///
///     [ topAccessory ]   ← overlaid at the top (e.g. mint chip); does NOT shift the anchor
///     [ top inset — the hero starts at one height on the screen ]
///     [ HERO BAND — fixed min-height, content centered ]   ← amount hero | spinner/check + title
///     [ DETAILS BLOCK — its top edge starts at one locked Y everywhere ]
///     [ flexible gap ]
///     [ FOOTER ]         ← Pay / Done, pinned at the bottom
///
/// The hero band is a fixed height, so both the hero **and** the details-block top
/// stay stationary regardless of how many detail rows a given phase shows. Content
/// scrolls if it exceeds the viewport (small devices / large Dynamic Type) rather
/// than clipping. Amount entry can instead center its content in the space above a
/// fixed keypad by selecting `.centered`. The caller still owns the toolbar header.
///
/// The hero's height is measured from the top of the screen, not from the top
/// of the space under the header (`PayFlowAnchor`), so a sheet with a title
/// bar and a full screen with only a close button put the status icon and the
/// amount on the same line.
struct PayFlowScaffold<TopAccessory: View, Hero: View, Details: View, Footer: View>: View {
    /// Hero-band height — sized to the tallest hero (Cashu mint-identity + amount).
    /// A floor, not a clamp: it grows for oversized Dynamic Type instead of clipping.
    private static var heroBandHeight: CGFloat { 220 }
    private static var heroDetailsGap: CGFloat { 8 }
    /// `.compact`: the space above the amount.
    private static var compactTopInset: CGFloat { 16 }
    /// Room after the details' last line. Scrolled to the end, the last line
    /// (a New mint note) stops this far above the buttons rather than on them.
    /// While it's still scrolled under the buttons, nothing changes. Android
    /// uses the same 24 (`spacing.section`).
    private static var endRoom: CGFloat { 24 }

    private let topAccessory: TopAccessory
    private let hero: Hero
    private let details: Details
    private let footer: Footer
    private let contentLayout: PayFlowContentLayout
    private let heroBand: PayFlowHeroBand

    /// False when the caller draws its commit outside the scaffold
    /// (`footer: { EmptyView() }`).
    static var hasFooter: Bool { Footer.self != EmptyView.self }

    init(
        contentLayout: PayFlowContentLayout = .anchoredScrollable,
        heroBand: PayFlowHeroBand = .standard,
        @ViewBuilder hero: () -> Hero,
        @ViewBuilder details: () -> Details,
        @ViewBuilder footer: () -> Footer,
        @ViewBuilder topAccessory: () -> TopAccessory = { EmptyView() }
    ) {
        self.contentLayout = contentLayout
        self.heroBand = heroBand
        self.hero = hero()
        self.details = details()
        self.footer = footer()
        self.topAccessory = topAccessory()
    }

    var body: some View {
        GeometryReader { geo in
            let topInset = PayFlowAnchor.topInset(
                height: geo.size.height,
                bottomInset: geo.safeAreaInsets.bottom,
                windowHeight: PayFlowAnchor.phoneWindowHeight
            )
            VStack(spacing: 0) {
                if contentLayout == .anchoredScrollable {
                    if #available(iOS 26, *) {
                        if Self.hasFooter {
                            // The footer is a bar over the scroll view, so the details
                            // run on behind the buttons under iOS's own soft scroll edge
                            // effect: what's below (a New mint note) can be seen to be
                            // there, not just a line fading out above Receive.
                            anchoredScroll(topInset: topInset)
                                .scrollEdgeEffectStyle(.soft, for: .bottom)
                                .safeAreaBar(edge: .bottom, spacing: 0) { footer }
                        } else {
                            // No bar for an empty footer (a review whose commit
                            // sits below the scaffold). On iOS 26 an empty
                            // `safeAreaBar` swallows every touch in the scroll
                            // view: a switch, picker or row under it sees the
                            // touch go down but never come up, so nothing in the
                            // details can be tapped.
                            anchoredScroll(topInset: topInset)
                                .scrollEdgeEffectStyle(.soft, for: .bottom)
                        }
                    } else {
                        anchoredScroll(topInset: topInset)
                            .modifier(PayFlowBottomScrollFade())
                        footer
                    }
                } else {
                    VStack(spacing: 0) {
                        Spacer(minLength: 0)
                        hero
                            .frame(maxWidth: .infinity)
                            .layoutPriority(1)
                        details
                            .padding(.top, Self.heroDetailsGap)
                        Spacer(minLength: 0)
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .geometryGroup()
                    footer
                }
            }
            // The top accessory floats above the anchored content so its presence
            // (confirm) or absence (status) never shifts the details-block Y.
            .overlay(alignment: .top) { topAccessory }
        }
    }

    /// The hero and details in a scroll view, the hero anchored in the upper
    /// part of the page.
    private func anchoredScroll(topInset: CGFloat) -> some View {
        ScrollView(.vertical, showsIndicators: false) {
            VStack(spacing: 0) {
                Color.clear
                    .frame(height: heroBand == .compact ? Self.compactTopInset : topInset)
                hero
                    .frame(maxWidth: .infinity)
                    .frame(minHeight: heroBand == .compact ? nil : Self.heroBandHeight)
                details
                    .padding(.top, Self.heroDetailsGap)
                    .padding(.bottom, Self.endRoom)
            }
            .frame(maxWidth: .infinity)
            // Resolve the anchored column's geometry as one rigid unit before it
            // combines with the parent. Without this, when the GeometryReader's
            // size goes 0 → real on first layout, the hero/details interpolate
            // from the (0,0) origin under any live ancestor .animation scope
            // (this screen's value: phase, or PaymentStatusView's value: phaseKey)
            // — sliding the amount hero in from the top-left. Isolating geometry
            // leaves opacity/scale transitions (the spinner→check morph) untouched.
            .geometryGroup()
        }
    }
}

/// Where a pay flow's hero starts. Worked out in layout units (the window's
/// height less the space from the view's top to the window's bottom), never
/// from global frames, which follow a sheet while it is dragged or drawn
/// scaled. Android: `payFlowTopInset` / `PayFlowTopSpacer`.
enum PayFlowAnchor {
    /// Where the hero starts, as a share of the window's height from its top.
    /// It is where a full-height sheet with a title bar put the hero when the
    /// inset was 16% of the space under the header, so sheets stay where they
    /// were and full screens move down to meet them.
    static let screenFraction: CGFloat = 0.268
    /// The older inset, a share of the view's own height. Used where the view
    /// does not run to the bottom of the window (an iPad form sheet, a
    /// part-height sheet), so the screen's height says nothing about it.
    static let fallbackFraction: CGFloat = 0.16
    static let minimumInset: CGFloat = 16

    /// The space above the hero for a view `height` tall with `bottomInset`
    /// of safe area under it, in a window `windowHeight` tall (nil off iPhone).
    /// A view that runs to the window's bottom starts `windowHeight` less its
    /// height and that inset from the window's top; the hero then starts at
    /// the screen anchor. A view that starts low in the window keeps the
    /// older share of its own height.
    static func topInset(height: CGFloat, bottomInset: CGFloat, windowHeight: CGFloat?) -> CGFloat {
        let fallback = height * fallbackFraction
        guard let windowHeight, windowHeight > 0 else { return fallback }
        let viewTop = windowHeight - height - bottomInset
        guard viewTop >= 0, viewTop <= windowHeight * 0.25 else { return fallback }
        return max(minimumInset, windowHeight * screenFraction - viewTop)
    }

    /// The window's height on iPhone, in layout points. iPad presents these
    /// flows in form sheets that float mid-screen, so it keeps the older inset.
    @MainActor
    static var phoneWindowHeight: CGFloat? {
        guard UIDevice.current.userInterfaceIdiom == .phone else { return nil }
        return ContentFitSheetMetrics.activeWindow?.bounds.height
    }
}

/// Before iOS 26: fades the bottom of the scroll view while content still runs
/// on under the footer, shrinking to nothing as the last line arrives. Isolated
/// in its own modifier so scroll-frame updates don't re-evaluate `PayFlowScaffold`.
struct PayFlowBottomScrollFade: ViewModifier {
    @State private var fadeBelow: CGFloat = 0

    func body(content: Content) -> some View {
        content
            .onScrollGeometryChange(for: CGFloat.self) { geometry in
                Self.fadeBand(
                    contentOffsetY: geometry.contentOffset.y,
                    containerHeight: geometry.containerSize.height,
                    contentHeight: geometry.contentSize.height,
                    bottomInset: geometry.contentInsets.bottom
                )
            } action: { _, below in
                fadeBelow = below
            }
            .scrollEdgeFade(bottom: 0, band: fadeBelow)
    }

    static func fadeBand(
        contentOffsetY: CGFloat,
        containerHeight: CGFloat,
        contentHeight: CGFloat,
        bottomInset: CGFloat
    ) -> CGFloat {
        let visibleBottom = contentOffsetY + containerHeight
        let contentBottom = contentHeight + bottomInset
        return min(ScrollFadeMetrics.band, max(0, contentBottom - visibleBottom))
    }
}
