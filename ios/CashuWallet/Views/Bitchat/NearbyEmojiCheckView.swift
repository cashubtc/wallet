import SwiftUI

/// The four emojis of the Nearby emoji check (docs/product/nearby-pairing.md),
/// 96pt each at every text size with its label under it.
///
/// They orbit, once every 240 s from the wall clock (so two phones side by side
/// show the same positions), only when the four tiles clear each other at every
/// angle on the available width. Otherwise, and always under Reduce Motion,
/// they sit still in a grid in code order: two by two, or one column when a
/// label's longest word would not fit half the width at the current text size,
/// so a word is never broken and tiles never overlap.
///
/// Entrance: each emoji springs in 80 ms after the previous one, with a light
/// haptic. `gathered` pulls them to the centre, where a check mark takes their
/// place with the success haptic; Reduce Motion fades straight to the check.
/// VoiceOver hears the four labels in order, as one element.
struct NearbyEmojiOrbit: View {
    let indexes: [Int]
    var gathered: Bool = false

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.cashuFonts) private var fonts
    @State private var revealed = 0
    @State private var pulledIn = false
    @State private var showsCheck = false

    /// Room for a two-word label under an emoji on the circle.
    private static let tileWidth: CGFloat = 120
    private static let gridSpacing: CGFloat = 16
    private static let labelRole = CashuTextRole.body
    private static let entranceStepMs: UInt64 = 80
    /// A spring with a little give: the emojis arrive, they don't bounce.
    private static let entrance: Animation = CashuMotion.emojiEntrance
    private static let gather: Animation = CashuMotion.emojiGather

    private var slots: [NearbyEmojiSlot] {
        NearbyPresentation.emojiSlots(for: indexes)
    }

    var body: some View {
        let longestWord = Self.longestWordWidth(in: slots.map(\.label), typeSize: typeSize, fonts: fonts)
        let layoutGather: Double = (pulledIn && !reduceMotion) ? 1 : 0
        ZStack {
            ViewThatFits(in: .horizontal) {
                if !reduceMotion {
                    TimelineView(.animation(minimumInterval: 1.0 / 30.0, paused: pulledIn)) { context in
                        let epochMs = Int64(context.date.timeIntervalSince1970 * 1000)
                        NearbyEmojiRingLayout(
                            turnDegrees: NearbyPresentation.emojiOrbitDegrees(epochMillis: epochMs),
                            gather: layoutGather,
                            tileWidth: max(Self.tileWidth, longestWord)
                        ) {
                            tiles
                        }
                    }
                }
                NearbyEmojiGridLayout(
                    columns: 2,
                    longestWordWidth: longestWord,
                    spacing: Self.gridSpacing,
                    gather: layoutGather
                ) {
                    tiles
                }
                NearbyEmojiGridLayout(
                    columns: 1,
                    longestWordWidth: longestWord,
                    spacing: Self.gridSpacing,
                    gather: layoutGather
                ) {
                    tiles
                }
            }
            // The payment status screen's success check, and its recipe: it
            // comes into focus as it scales in, then bounces. Mounted from the
            // start so the bounce fires on the change; Reduce Motion fades.
            // Ink, not the payment green: nothing has been paid yet.
            Image(systemName: "checkmark.circle.fill")
                .font(.statusGlyph)
                .foregroundStyle(.primary)
                .symbolEffect(.bounce, value: reduceMotion ? false : showsCheck)
                .opacity(showsCheck ? 1 : 0)
                .scaleEffect(showsCheck || reduceMotion ? 1 : 0.92)
                .blur(radius: showsCheck || reduceMotion ? 0 : 4)
                .accessibilityHidden(true)
        }
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(
            showsCheck ? NearbyCopy.matched : NearbyPresentation.emojiAccessibilityLabel(for: indexes)
        )
        .accessibilityIdentifier("nearbyEmojiCode")
        .task(id: indexes) { await enter() }
        .task(id: gathered) {
            guard gathered else { return }
            if reduceMotion {
                withAnimation(CashuMotion.reducedFade) {
                    pulledIn = true
                    showsCheck = true
                }
                HapticFeedback.notification(.success)
                return
            }
            withAnimation(Self.gather) { pulledIn = true }
            try? await Task.sleep(for: .milliseconds(280))
            guard !Task.isCancelled else { return }
            withAnimation(CashuMotion.celebration) { showsCheck = true }
            HapticFeedback.notification(.success)
        }
    }

    // MARK: Tiles

    @ViewBuilder
    private var tiles: some View {
        ForEach(slots, id: \.position) { slot in
            let shown = revealed > slot.position
            slotView(slot)
                .scaleEffect(pulledIn ? (reduceMotion ? 1 : 0.3) : (shown ? 1 : 0.5))
                .opacity(pulledIn ? 0 : (shown ? 1 : 0))
        }
    }

    private func slotView(_ slot: NearbyEmojiSlot) -> some View {
        VStack(spacing: 4) {
            Text(verbatim: slot.glyph)
                .font(.nearbyEmoji)
                .lineLimit(1)
                .fixedSize()
            Text(slot.label)
                .cashuText(Self.labelRole)
                .foregroundStyle(.primary)
                .multilineTextAlignment(.center)
        }
    }

    /// The widest single word among the labels at the current text size, so
    /// the layouts can keep every word whole.
    private static func longestWordWidth(in labels: [String], typeSize: DynamicTypeSize, fonts: CashuFonts) -> CGFloat {
        guard case .style(let style) = labelRole.size else { return 0 }
        let font = UIFont.preferredFont(forTextStyle: style.uiStyle, compatibleWith: CashuTypeScale.traits(typeSize))
        let kern = fonts.tracking[keyPath: labelRole.trackingKey] * font.pointSize
        let words = labels.flatMap { $0.split(whereSeparator: \.isWhitespace) }
        let widest = words.map { word in
            (String(word) as NSString).size(withAttributes: [.font: font, .kern: kern]).width
        }.max() ?? 0
        // A point of slack for rounding, so a word that fits exactly never wraps.
        return ceil(widest) + 1
    }

    // MARK: Entrance

    private func enter() async {
        if gathered {
            // Mounted already matched: no entrance, just the check.
            revealed = slots.count
            pulledIn = true
            showsCheck = true
            return
        }
        if reduceMotion {
            revealed = slots.count
            HapticFeedback.impact(.light)
            return
        }
        guard !slots.isEmpty else { return }
        revealed = 0
        for step in 1...slots.count {
            if step > 1 {
                try? await Task.sleep(nanoseconds: Self.entranceStepMs * 1_000_000)
                if Task.isCancelled { return }
            }
            withAnimation(Self.entrance) { revealed = step }
            HapticFeedback.impact(.light)
        }
    }
}

/// Four tiles on a circle, clockwise from the top at `turnDegrees`, pulled to
/// the centre by `gather`. Its ideal side is the smallest on which the tiles
/// clear each other at every angle, and it asks for an impossible width when
/// even the largest orbit is too small, so `ViewThatFits` moves on to a grid.
private struct NearbyEmojiRingLayout: Layout {
    var turnDegrees: Double
    var gather: Double
    var tileWidth: CGFloat

    var animatableData: Double {
        get { gather }
        set { gather = newValue }
    }

    private func extent(_ subviews: Subviews) -> CGFloat {
        let proposal = ProposedViewSize(width: tileWidth, height: nil)
        return subviews.map { subview in
            let size = subview.sizeThatFits(proposal)
            return max(size.width, size.height)
        }.max() ?? 0
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let extent = extent(subviews)
        let needed = CGFloat(NearbyPresentation.emojiOrbitMinimumSide(tileExtent: Double(extent)))
        guard needed <= CGFloat(NearbyPresentation.emojiOrbitMaxSide) else {
            return CGSize(width: 100_000, height: needed)
        }
        guard let width = proposal.width else {
            return CGSize(width: ceil(needed), height: ceil(needed))
        }
        let side = max(min(width, CGFloat(NearbyPresentation.emojiOrbitMaxSide)), needed)
        return CGSize(width: side, height: side)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let extent = extent(subviews)
        let side = min(bounds.width, bounds.height)
        let reach = max((side - extent) / 2, 0) * (1 - gather)
        let centre = CGPoint(x: bounds.midX, y: bounds.midY)
        let proposal = ProposedViewSize(width: tileWidth, height: nil)
        for (position, subview) in subviews.enumerated() {
            let angle = NearbyPresentation.emojiAngleDegrees(position: position, orbitDegrees: turnDegrees)
            let radians = angle * .pi / 180
            // Clockwise from the top: x = sin, y = -cos.
            let point = CGPoint(x: centre.x + sin(radians) * reach, y: centre.y - cos(radians) * reach)
            subview.place(at: point, anchor: .center, proposal: proposal)
        }
    }
}

/// The still arrangement: tiles in code order in `columns` columns, each row as
/// tall as its tallest tile. Its ideal width keeps every tile at least as wide
/// as its emoji and its label's longest word, so `ViewThatFits` drops to one
/// column before a word would break. `gather` pulls the tiles to the centre.
private struct NearbyEmojiGridLayout: Layout {
    var columns: Int
    var longestWordWidth: CGFloat
    var spacing: CGFloat
    var gather: Double

    var animatableData: Double {
        get { gather }
        set { gather = newValue }
    }

    private func tileMinimumWidth(_ subviews: Subviews) -> CGFloat {
        let narrowest = subviews.map { $0.sizeThatFits(ProposedViewSize(width: 0, height: nil)).width }.max() ?? 0
        return max(narrowest, longestWordWidth)
    }

    private func columnCount(width: CGFloat, subviews: Subviews) -> Int {
        guard columns > 1 else { return 1 }
        return NearbyPresentation.emojiGridColumns(
            width: Double(width),
            tileMinimumWidth: Double(tileMinimumWidth(subviews)),
            spacing: Double(spacing)
        )
    }

    private func rows(cellWidth: CGFloat, columns: Int, subviews: Subviews) -> [CGFloat] {
        let proposal = ProposedViewSize(width: cellWidth, height: nil)
        let heights = subviews.map { $0.sizeThatFits(proposal).height }
        return stride(from: 0, to: heights.count, by: columns).map { start in
            heights[start..<min(start + columns, heights.count)].max() ?? 0
        }
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let minimum = tileMinimumWidth(subviews)
        let idealWidth = CGFloat(columns) * minimum + CGFloat(columns - 1) * spacing
        let width = proposal.width ?? idealWidth
        let count = proposal.width == nil ? columns : columnCount(width: width, subviews: subviews)
        let cellWidth = (width - CGFloat(count - 1) * spacing) / CGFloat(count)
        let rowHeights = rows(cellWidth: cellWidth, columns: count, subviews: subviews)
        let height = rowHeights.reduce(0, +) + spacing * CGFloat(max(rowHeights.count - 1, 0))
        return CGSize(width: proposal.width == nil ? idealWidth : width, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let count = columnCount(width: bounds.width, subviews: subviews)
        let cellWidth = (bounds.width - CGFloat(count - 1) * spacing) / CGFloat(count)
        let rowHeights = rows(cellWidth: cellWidth, columns: count, subviews: subviews)
        let gridHeight = rowHeights.reduce(0, +) + spacing * CGFloat(max(rowHeights.count - 1, 0))
        let centre = CGPoint(x: bounds.midX, y: bounds.midY)
        let tileProposal = ProposedViewSize(width: cellWidth, height: nil)
        var top = bounds.midY - gridHeight / 2
        for (row, height) in rowHeights.enumerated() {
            for column in 0..<count {
                let index = row * count + column
                guard index < subviews.count else { break }
                let home = CGPoint(
                    x: bounds.minX + CGFloat(column) * (cellWidth + spacing) + cellWidth / 2,
                    y: top + height / 2
                )
                let point = CGPoint(
                    x: home.x + (centre.x - home.x) * gather,
                    y: home.y + (centre.y - home.y) * gather
                )
                subviews[index].place(at: point, anchor: .center, proposal: tileProposal)
            }
            top += height + spacing
        }
    }
}

/// The payer's "Check the emojis" step inside the Nearby sheet, for a receiver
/// this wallet has not remembered. "They match" remembers it and moves on to
/// paying; "They don't match" stops everything.
struct NearbyPayerEmojiCheckView: View {
    let offer: NearbyPaymentRequest
    let indexes: [Int]
    let onMatch: () -> Void
    let onStop: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var gathered = false

    var body: some View {
        // Once matched it reads "Matched" and lets go of its buttons, as the
        // receiver's check does, for the beat before the pay step takes over.
        NearbyEmojiCheckLayout(
            title: gathered ? NearbyCopy.matched : NearbyCopy.checkTitle,
            caution: NearbyPresentation.impersonatedName(for: offer.trustState).map(NearbyCopy.notTheSaved),
            indexes: indexes,
            gathered: gathered,
            message: NearbyCopy.checkPayerBody(offer.displayName)
        ) {
            Button {
                guard !gathered else { return }
                gathered = true
            } label: {
                Text(NearbyCopy.theyMatch)
            }
            .glassButton()
            .disabled(gathered)
            .opacity(gathered ? 0 : 1)
            .accessibilityHidden(gathered)
            .accessibilityIdentifier("nearbyEmojiMatch")

            Button {
                guard !gathered else { return }
                HapticFeedback.selection()
                onStop()
            } label: {
                Text(NearbyCopy.theyDontMatch)
            }
            .flatSheetSecondaryButton()
            .disabled(gathered)
            .opacity(gathered ? 0 : 1)
            .accessibilityHidden(gathered)
            .accessibilityIdentifier("nearbyEmojiStop")
        }
        .task(id: gathered) {
            guard gathered else { return }
            let holdMs = reduceMotion
                ? NearbyPresentation.payerReducedGatherHoldMs
                : NearbyPresentation.payerGatherHoldMs
            try? await Task.sleep(for: .milliseconds(holdMs))
            guard !Task.isCancelled else { return }
            onMatch()
        }
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: gathered)
        .accessibilityIdentifier("nearbyPayerEmojiCheck")
    }
}

/// The receiver's view of the check, raised over its Cashu Request while the
/// payer compares. The receiver can stop the check but never confirms it; when
/// the payer confirms, the emojis gather into "Matched".
struct NearbyReceiveEmojiCheckView: View {
    let state: BitchatReceiveState
    let matched: Bool
    let onStop: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        NearbyEmojiCheckLayout(
            title: matched ? NearbyCopy.matched : NearbyCopy.checkTitle,
            caution: nil,
            indexes: state.emojiIndexes,
            gathered: matched,
            message: NearbyCopy.checkReceiverBody(state.senderNickname)
        ) {
            Button {
                HapticFeedback.selection()
                onStop()
            } label: {
                Text(NearbyCopy.theyDontMatch)
            }
            .flatSheetSecondaryButton()
            .disabled(matched)
            .opacity(matched ? 0 : 1)
            .accessibilityHidden(matched)
            .accessibilityIdentifier("nearbyReceiveEmojiStop")
        }
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: matched)
        .background(Color(.systemBackground).ignoresSafeArea())
        .accessibilityIdentifier("nearbyReceiveEmojiCheck")
    }
}

/// Title, an optional caution line, the orbit, the line under it, and the
/// actions pinned at the bottom. Shared by both phones so they read alike.
private struct NearbyEmojiCheckLayout<Actions: View>: View {
    let title: String
    let caution: String?
    let indexes: [Int]
    let gathered: Bool
    let message: String
    @ViewBuilder let actions: () -> Actions

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(spacing: 12) {
                    Text(title)
                        .cashuText(.title)
                        .foregroundStyle(.primary)
                        .multilineTextAlignment(.center)
                        .contentTransition(.opacity)
                        .accessibilityAddTraits(.isHeader)

                    if let caution {
                        NearbyCautionLine(text: caution)
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, 24)
                            .opacity(gathered ? 0 : 1)
                            .accessibilityHidden(gathered)
                    }

                    NearbyEmojiOrbit(indexes: indexes, gathered: gathered)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 8)

                    // Held in place while matched so the circle never shifts vertically.
                    Text(message)
                        .cashuText(.body)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.horizontal, 32)
                        .opacity(gathered ? 0 : 1)
                        .accessibilityHidden(gathered)
                }
                .padding(.top, 8)
                .frame(maxWidth: .infinity)
            }
            .scrollBounceBehavior(.basedOnSize)

            VStack(spacing: 12) {
                actions()
            }
            .padding(.horizontal)
            .padding(.top, 12)
            .padding(.bottom, 16)
        }
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: title)
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.crossFade, value: gathered)
    }
}
