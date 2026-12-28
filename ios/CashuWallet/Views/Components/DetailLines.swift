import SwiftUI

/// A payment's facts, said in short centred lines where a review puts its
/// "From" line: no labels, no box and no hairlines. What can be changed or
/// opened sits on a `DetailChip` under them. With nothing to say it draws
/// nothing. Each line must be its own subview here.
///
///     DetailLines {
///         DetailLine("Paid Dec 25 at 6:04 PM")
///         DetailLine("From Demo mint, ₿2 network fee")
///         DetailQuote("Flat white")
///     }
struct DetailLines<Content: View>: View {
    @ViewBuilder var content: Content

    /// Space above the line at `index`. What a person wrote stands a little
    /// apart from what the wallet says.
    static func gap(aboveLineAt index: Int, isQuote: Bool, followsQuote: Bool) -> CGFloat {
        guard index > 0 else { return 0 }
        return isQuote || followsQuote ? 12 : 6
    }

    var body: some View {
        Group(subviews: content) { lines in
            if !lines.isEmpty {
                VStack(spacing: 0) {
                    ForEach(Array(lines.enumerated()), id: \.element.id) { index, line in
                        line.padding(.top, Self.gap(
                            aboveLineAt: index,
                            isQuote: line.containerValues.isDetailQuote,
                            followsQuote: index > 0 && lines[index - 1].containerValues.isDetailQuote
                        ))
                    }
                }
                .font(.subheadline)
                .foregroundStyle(DetailLineMetrics.ink)
                .multilineTextAlignment(.center)
                .detailLineColumn()
                .transition(.opacity)
            }
        }
    }
}

extension ContainerValues {
    /// The line is a person's or a mint's own words (`DetailQuote`).
    @Entry var isDetailQuote = false
}

enum DetailLineMetrics {
    /// The widest a line, the chips and the notes under them run: iPad and
    /// landscape.
    static let maxWidth: CGFloat = 560
    /// The lines' own side margin, inside the screen's.
    static let horizontalPadding: CGFloat = 24
    /// From the last line to the chips under it, short of the touch room each
    /// chip carries over its face.
    static let chipsGap: CGFloat = 20
    /// The secondary ink as a plain colour. `.secondary` turns vibrant on a
    /// sheet's material, where these small words were too faint to read.
    static let ink = Color(.secondaryLabel)
}

extension View {
    /// The column the centred lines sit in. Notes after them share it.
    func detailLineColumn() -> some View {
        self
            .padding(.horizontal, DetailLineMetrics.horizontalPadding)
            .frame(maxWidth: DetailLineMetrics.maxWidth)
            .frame(maxWidth: .infinity)
    }
}

/// One fact in words. Amounts in it are spoken as words, never as a bare ₿.
struct DetailLine: View {
    let text: String
    /// What VoiceOver says, when it is more than the words shown.
    var spoken: String?
    /// A glyph after the words, for a state worth marking.
    var symbol: String?
    /// The fact is still being worked out: a small spinner leads the words.
    var isPending = false
    /// Something is in the way; the words take caution's ink.
    var isCaution = false

    init(
        _ text: String,
        spoken: String? = nil,
        symbol: String? = nil,
        isPending: Bool = false,
        isCaution: Bool = false
    ) {
        self.text = text
        self.spoken = spoken
        self.symbol = symbol
        self.isPending = isPending
        self.isCaution = isCaution
    }

    /// Inline, so on a line that wraps the glyph ends the sentence.
    private var words: Text {
        symbol.map { Text("\(text) \(Image(systemName: $0))") } ?? Text(text)
    }

    var body: some View {
        HStack(spacing: 6) {
            if isPending {
                ProgressView().controlSize(.mini).accessibilityHidden(true)
            }
            words
                .foregroundStyle(isCaution ? ErrorSeverity.caution.noteForeground : DetailLineMetrics.ink)
                .fixedSize(horizontal: false, vertical: true)
                .contentTransition(.opacity)
                .accessibilityLabel(spoken ?? DetailWords.spoken(text))
        }
    }
}

/// Under a Cashu Request's amount: what has to happen before it can be paid,
/// when its mint can't pay as it stands, and what the request is for.
struct CashuRequestReviewLines: View {
    let mint: DetailWords.RequestMint?
    let memo: String?
    /// The mint selector is above, and brings its own room.
    var followsMint = true

    var body: some View {
        DetailLines {
            if let mint { DetailLine(mint.text, isCaution: mint.isCaution) }
            if let memo { DetailQuote(memo, label: "Memo") }
        }
        .padding(.top, followsMint ? 0 : PayReviewHeroMetrics.linesGap)
    }
}

/// What a payment costs, in the one line right above the button that spends
/// it (`DetailWords.cost`). Place it over the button in a footer with no
/// spacing: it brings the gap, and with nothing to say takes no room. It fades
/// in place as the fee is worked out, and closes when the payment turns out to
/// cost nothing. The button never moves.
struct DetailCostLine: View {
    let text: String?
    /// Something to read before it, such as that the fee has changed.
    var note: String?
    var isPending = false
    /// Keeps the line's room while there is nothing to say, so a keypad above
    /// it holds still.
    var holdsPlace = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    init(_ text: String?, note: String? = nil, isPending: Bool = false, holdsPlace: Bool = false) {
        self.text = text
        self.note = note
        self.isPending = isPending
        self.holdsPlace = holdsPlace
    }

    var body: some View {
        VStack(spacing: 0) {
            if let note {
                DetailLines { DetailLine(note) }
                    .padding(.bottom, 6)
                    .transition(.opacity)
            }
            ZStack {
                if holdsPlace {
                    DetailLines { DetailLine(" ") }
                        .padding(.bottom, 16)
                        .hidden()
                        .accessibilityHidden(true)
                }
                if let text {
                    DetailLines { DetailLine(text, isPending: isPending) }
                        .padding(.bottom, 16)
                        .id(text)
                        .transition(.opacity)
                }
            }
        }
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow, value: text)
        .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.reflow, value: note)
    }
}

/// A person's or a mint's own words (a memo, a description), in quotes and
/// the primary ink. Up to three lines; anything longer opens whole.
struct DetailQuote: View {
    let text: String
    /// What the words are, for VoiceOver and the reader's title.
    var label = "Description"
    /// The rest of what was written, shown only by the reader.
    var more: String?
    /// Never cut: something to read before going on.
    var showsAll = false
    var identifier = "payment-description-preview"
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    @Environment(\.compactPaymentDetails) private var compactPaymentDetails
    @Environment(\.isActivityPage) private var isActivityPage
    @State private var fullHeight: CGFloat = 0
    @State private var previewHeight: CGFloat = 0
    @State private var showsFullText = false

    init(
        _ text: String,
        label: String = "Description",
        more: String? = nil,
        showsAll: Bool = false,
        identifier: String = "payment-description-preview"
    ) {
        self.text = text
        self.label = label
        self.more = more
        self.showsAll = showsAll
        self.identifier = identifier
    }

    private var previewLines: Int? {
        if showsAll { return nil }
        return compactPaymentDetails || verticalSizeClass == .compact || dynamicTypeSize.isAccessibilitySize ? 1 : 3
    }

    private var hasMore: Bool { more != nil || fullHeight > previewHeight + 1 }

    var body: some View {
        VStack(spacing: 0) {
            Text(DetailWords.quoted(text))
                .foregroundStyle(Color.primary)
                .lineLimit(previewLines)
                .fixedSize(horizontal: false, vertical: true)
                .textSelection(.enabled)
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { previewHeight = $0 }
                .background {
                    Text(DetailWords.quoted(text))
                        .fixedSize(horizontal: false, vertical: true)
                        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { fullHeight = $0 }
                        .hidden()
                        .accessibilityHidden(true)
                }
                .accessibilityLabel("\(label): \(text)")
                .accessibilityIdentifier(identifier)
            if hasMore {
                Button("Read more") { showsFullText = true }
                    .fontWeight(.medium)
                    .foregroundStyle(Color.primary)
                    .frame(minHeight: 44)
                    .accessibilityHint("Opens the full \(label.lowercased())")
            }
        }
        .activityNestedSurface(isPresented: $showsFullText, pushes: isActivityPage) {
            PaymentDescriptionView(title: label, text: [text, more].compactMap(\.self).joined(separator: "\n\n"))
        }
        .containerValue(\.isDetailQuote, true)
    }
}

/// The whole of a long description: a page after a receipt, a sheet elsewhere.
private struct PaymentDescriptionView: View {
    let title: String
    let text: String
    @Environment(\.dismiss) private var dismiss
    @Environment(\.isActivityPage) private var isActivityPage

    var body: some View {
        if isActivityPage {
            // Pushed from a receipt page: Back is the way out.
            reader.activityPageChrome(title: title)
        } else {
            NavigationStack {
                reader
                    .navigationTitle(title)
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) {
                            Button("Done") { dismiss() }
                        }
                    }
            }
        }
    }

    private var reader: some View {
        ScrollView {
            Text(text)
                .frame(maxWidth: .infinity, alignment: .leading)
                .textSelection(.enabled)
                .padding()
        }
        .scrollBounceBehavior(.basedOnSize)
    }
}

// MARK: - Chips

/// The things under a payment's lines that can be changed or opened, centred
/// and wrapping onto more lines. With no chips it draws nothing.
struct DetailChips<Content: View>: View {
    @ViewBuilder var content: Content

    var body: some View {
        Group(subviews: content) { chips in
            if !chips.isEmpty {
                DetailChipFlow {
                    ForEach(chips) { chip in chip }
                }
                .frame(maxWidth: DetailLineMetrics.maxWidth)
                .frame(maxWidth: .infinity)
                .transition(.opacity)
            }
        }
    }
}

/// One thing that can be changed (pencil), copied, or opened (chevron, or an
/// arrow for a page in the browser), on a small tonal capsule. A chip that
/// edits a fact shows the fact itself: its `label` names it for VoiceOver.
struct DetailChip: View {
    let title: String
    var symbol: String?
    /// The fact the chip shows, when `title` is that fact's value.
    var label: String?
    /// What VoiceOver says for a title that is short for more.
    var spokenTitle: String?
    var hint: String?
    /// The money behind the title, so its digits roll when it changes.
    var amount: UInt64?
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            DetailChipLabel(title: title, symbol: symbol, amount: amount)
        }
        .buttonStyle(.detailChip)
        .accessibilityLabel(label ?? spokenTitle ?? title)
        .accessibilityValue(label == nil ? "" : DetailWords.spoken(title))
        .accessibilityHint(hint ?? "")
        // The words on the chip work for Voice Control even when VoiceOver
        // hears something else.
        .accessibilityInputLabels([title] + [label ?? spokenTitle].compactMap(\.self))
    }
}

/// A chip that opens a page in the browser or another app.
struct DetailLinkChip: View {
    let title: String
    var symbol = "arrow.up.right"
    var label: String?
    var hint: String?
    let url: URL

    var body: some View {
        Link(destination: url) { DetailChipLabel(title: title, symbol: symbol) }
            .buttonStyle(.detailChip)
            .simultaneousGesture(TapGesture().onEnded { HapticFeedback.selection() })
            .accessibilityLabel(label ?? title)
            .accessibilityHint(hint ?? "")
            .accessibilityInputLabels(label == nil ? [title] : [title, label ?? title])
    }
}

extension DetailLinkChip {
    /// The block explorer's page for an on-chain payment.
    static func explorer(_ url: URL, label: String = "View in block explorer") -> DetailLinkChip {
        DetailLinkChip(
            title: "Explorer",
            label: label,
            hint: "Opens the block explorer in your browser",
            url: url
        )
    }
}

extension DetailChip {
    /// Opens the page of identifiers behind a payment or request.
    static func details(hint: String = "Shows quote, request and proof identifiers",
                        action: @escaping () -> Void) -> some View {
        DetailChip(title: "Details", symbol: "chevron.right", hint: hint, action: action)
            .accessibilityIdentifier("cashu.history.details")
    }
}

private struct DetailChipLabel: View {
    let title: String
    let symbol: String?
    var amount: UInt64?
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        HStack(spacing: 6) {
            Text(title)
                .lineLimit(dynamicTypeSize.isAccessibilitySize ? 3 : 1)
                .truncationMode(.middle)
                .rollsDigits(of: amount.map(Double.init))
            if let symbol {
                Image(systemName: symbol)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(DetailLineMetrics.ink)
                    .accessibilityHidden(true)
            }
        }
        .font(.subheadline.weight(.medium))
        .foregroundStyle(.primary)
    }
}

/// The capsule the chips sit on. It gives the way the other tonal buttons do,
/// and keeps a full touch height around a lower face.
struct DetailChipButtonStyle: ButtonStyle {
    static let height: CGFloat = 40
    static let touchHeight: CGFloat = 44
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            .frame(minHeight: Self.height)
            .background(Color(.tertiarySystemFill), in: Capsule())
            .scaleEffect(!reduceMotion && configuration.isPressed ? 0.97 : 1)
            .opacity(configuration.isPressed ? 0.7 : (isEnabled ? 1 : 0.4))
            // Still there once large type makes the face taller than the
            // touch height, so rows of chips stay apart.
            .padding(.vertical, (Self.touchHeight - Self.height) / 2)
            .contentShape(Rectangle())
            .animation(
                reduceMotion ? nil : CashuMotion.press(isPressed: configuration.isPressed),
                value: configuration.isPressed
            )
    }
}

extension ButtonStyle where Self == DetailChipButtonStyle {
    static var detailChip: DetailChipButtonStyle { .init() }
}

/// Lays chips out in centred rows. A chip wider than the row takes the row's
/// width and shortens its words.
struct DetailChipFlow: Layout {
    var spacing: CGFloat = 8
    /// Rows sit closer, since each chip carries touch height above and below
    /// its face.
    var rowSpacing: CGFloat = 4

    /// Which chips share a row, given how wide each would like to be.
    static func rows(widths: [CGFloat], available: CGFloat, spacing: CGFloat) -> [[Int]] {
        var rows: [[Int]] = []
        var used: CGFloat = 0
        for (index, width) in widths.enumerated() {
            let needed = min(width, available)
            if let last = rows.indices.last, used + spacing + needed <= available {
                rows[last].append(index)
                used += spacing + needed
            } else {
                rows.append([index])
                used = needed
            }
        }
        return rows
    }

    private func sizes(_ subviews: Subviews, width: CGFloat) -> [CGSize] {
        subviews.map { chip in
            let ideal = chip.sizeThatFits(.unspecified)
            return ideal.width <= width ? ideal : chip.sizeThatFits(.init(width: width, height: nil))
        }
    }

    private func width(for proposal: ProposedViewSize, _ subviews: Subviews) -> CGFloat {
        if let width = proposal.width, width.isFinite { return width }
        let ideal = subviews.map { $0.sizeThatFits(.unspecified).width }
        return ideal.reduce(0, +) + CGFloat(max(0, ideal.count - 1)) * spacing
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = width(for: proposal, subviews)
        let sizes = sizes(subviews, width: width)
        let rows = Self.rows(widths: sizes.map(\.width), available: width, spacing: spacing)
        let height = rows.reduce(0) { total, row in total + (row.map { sizes[$0].height }.max() ?? 0) }
        return CGSize(width: width, height: height + CGFloat(max(0, rows.count - 1)) * rowSpacing)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let sizes = sizes(subviews, width: bounds.width)
        var y = bounds.minY
        for row in Self.rows(widths: sizes.map(\.width), available: bounds.width, spacing: spacing) {
            let height = row.map { sizes[$0].height }.max() ?? 0
            let width = row.reduce(0) { $0 + sizes[$1].width } + CGFloat(row.count - 1) * spacing
            var x = bounds.midX - width / 2
            for index in row {
                subviews[index].place(
                    at: CGPoint(x: x, y: y + height / 2), anchor: .leading, proposal: .init(sizes[index])
                )
                x += sizes[index].width + spacing
            }
            y += height + rowSpacing
        }
    }
}

// MARK: - Notes

/// The notes that follow a screen's lines: New mint, a failed payment, a fee
/// that changed. Each is an `InlineNotice` in the lines' column and centred
/// like them, with no glyph. A note under a field or an amount keeps the
/// notice's own look.
///
/// Place it right after the lines, with the same outer inset as them. With no
/// notes it draws nothing.
///
///     DetailNotes {
///         if isNewMint { InlineNotice(message: …, title: "New mint", severity: .caution) }
///         if let error { InlineNotice(message: error, severity: .error) }
///     }
struct DetailNotes<Content: View>: View {
    @ViewBuilder var content: Content

    /// Space above the note at `index`: after the lines, then between notes.
    static func gap(beforeNoteAt index: Int) -> CGFloat {
        index == 0 ? 16 : 12
    }

    var body: some View {
        Group(subviews: content) { notes in
            if !notes.isEmpty {
                VStack(spacing: 0) {
                    ForEach(Array(notes.enumerated()), id: \.element.id) { index, note in
                        note.padding(.top, Self.gap(beforeNoteAt: index))
                    }
                }
                .detailLineColumn()
                .transition(.opacity)
            }
        }
        .environment(\.noticeFollowsDetailLines, true)
    }
}

// MARK: - People and mints

/// Who or which mint a payment is about, at the top of its review: the avatar
/// with the name under it, and anything to mark the name with beside it.
struct DetailPartyView<Badge: View>: View {
    let name: String
    var iconUrl: String?
    /// Spoken in place of the name, when there is more to say.
    var spoken: String?
    @ViewBuilder var badge: Badge

    init(
        name: String,
        iconUrl: String? = nil,
        spoken: String? = nil,
        @ViewBuilder badge: () -> Badge = { EmptyView() }
    ) {
        self.name = name
        self.iconUrl = iconUrl
        self.spoken = spoken
        self.badge = badge()
    }

    var body: some View {
        VStack(spacing: 8) {
            MintAvatarView(iconUrl: iconUrl, name: name, size: DetailPartyMetrics.avatarSize)
            HStack(spacing: 6) {
                Text(name)
                    .font(.body.weight(.medium))
                    .multilineTextAlignment(.center)
                    .lineLimit(2)
                    .minimumScaleFactor(0.85)
                badge
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(spoken ?? name)
    }
}

enum DetailPartyMetrics {
    static let avatarSize: CGFloat = 64
}
