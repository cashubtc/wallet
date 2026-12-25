import SwiftUI

/// Family-style two-line amount display.
///
/// Renders the active amount in either fiat or sats as the primary (large) line,
/// with the alternate unit underneath. Tapping either line flips which side is
/// primary and persists the choice. An amount in a mint's own unit has no
/// conversion, so it stands alone with nothing to flip. A note about the amount
/// being entered takes the alternate unit's line while it shows.
struct CurrencyAmountDisplay: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var typeSize

    private let amount: UInt64
    private let unit: String
    /// The amount while it is still being typed; nil shows a settled one.
    private let entry: AmountEntry?
    @Binding private var primary: AmountDisplayPrimary
    /// The rung of the amount ladder this instance sits on. A role, never a
    /// point size: six sizes serving this one job is how the same number ended
    /// up rendering in two typefaces on adjacent screens.
    private let role: CashuTextRole
    /// Dims the primary amount (e.g. while the typed value exceeds spendable balance).
    private let isDimmed: Bool
    /// A note about the amount, said in the conversion line's place: the line
    /// is there already, so the note costs no room.
    private let note: AmountNote?
    /// Holds the conversion line's height when there is no conversion to show,
    /// so a note appearing never moves the amount. For screens that pass `note`.
    private let holdsNoteLine: Bool
    /// Announce the note to VoiceOver as it changes. A screen that offers
    /// several of these to a `ViewThatFits` announces once itself instead: the
    /// candidates it is not showing still see the note change, so each would
    /// announce it.
    private let announcesNote: Bool
    /// What VoiceOver calls the amount ("Request amount").
    private let accessibilityPrefix: String?

    @ObservedObject private var priceService = PriceService.shared
    @ObservedObject private var settings = SettingsManager.shared

    /// A settled amount, in the base units of `unit`.
    init(
        amount: UInt64,
        unit: String = "sat",
        primary: Binding<AmountDisplayPrimary>,
        role: CashuTextRole = .amountHero,
        accessibilityPrefix: String? = nil
    ) {
        self.amount = amount
        self.unit = unit
        self.entry = nil
        self._primary = primary
        self.role = role
        self.isDimmed = false
        self.note = nil
        self.holdsNoteLine = false
        self.announcesNote = true
        self.accessibilityPrefix = accessibilityPrefix
    }

    /// An amount being typed: the primary line follows the typed text, partial
    /// decimals included.
    ///
    /// - Parameter amount: the amount itself, where the text can only come
    ///   close to it (a Max quoted in sats while fiat is typed).
    init(
        entry: AmountEntry,
        amount: UInt64? = nil,
        primary: Binding<AmountDisplayPrimary>,
        role: CashuTextRole = .amountHero,
        isDimmed: Bool = false,
        note: AmountNote? = nil,
        holdsNoteLine: Bool = false,
        announcesNote: Bool = true,
        accessibilityPrefix: String? = nil
    ) {
        self.amount = amount ?? entry.baseUnits
        self.unit = entry.unit
        self.entry = entry
        self._primary = primary
        self.role = role
        self.isDimmed = isDimmed
        self.note = note
        self.holdsNoteLine = holdsNoteLine
        self.announcesNote = announcesNote
        self.accessibilityPrefix = accessibilityPrefix
    }

    private var display: AmountDisplayContext {
        entry?.display ?? AmountDisplayContext(settings: settings, price: priceService, preferredPrimary: primary)
    }

    private var text: AmountDisplayText {
        if let entry { return AmountFormatter.displayEntry(entry, amount: amount) }
        return AmountFormatter.displayText(amount: amount, unit: unit, display: display)
    }

    /// Matches Home's transition driver: the animated value follows whichever
    /// unit is currently primary rather than staying fixed in sats.
    private var primaryNumericValue: Double {
        text.effectivePrimary == .fiat ? display.fiatValue(sats: amount) ?? 0 : Double(amount)
    }

    var body: some View {
        VStack(spacing: AmountPairMetrics.spacing) {
            Group {
                if let secondary = text.secondary {
                    Button(action: flip) {
                        amountPair
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("\(accessibilityPrefix ?? "Amount"): \(text.primary)")
                    .accessibilityHint("Double tap to make \(secondary) primary")
                    .sensoryFeedback(.selection, trigger: primary)
                } else {
                    amountPair
                }
            }

            // Outside the toggle, so VoiceOver reads it as its own line. The
            // two lines trade places without overlapping, so the amount holds
            // still.
            if let note {
                AmountNoteLine(note: note, announces: announcesNote)
                    .transition(.asymmetric(insertion: .opacity, removal: .identity))
            } else if holdsNoteLine && text.secondary == nil {
                AmountNoteLine.placeholder
            }
        }
    }

    private var amountPair: some View {
        VStack(spacing: AmountPairMetrics.spacing) {
            AmountLockup(
                parts: text.primaryParts,
                role: role,
                value: primaryNumericValue,
                isDimmed: isDimmed,
                accessibilityPrefix: accessibilityPrefix,
                // A mint's own unit is drawn settled ("$21.00") while it is
                // typed, so its digits roll rather than arrive one by one.
                isEntry: entry?.isSat == true
            )
            .animation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.flip, value: isDimmed)

            // The whole pair is the toggle, matching Home. Keeping the support
            // line visually plain avoids implying that only the smaller value
            // can be tapped.
            if let secondary = text.secondary, note == nil {
                Text(secondary)
                    // One line, never split mid-number ("₿123,456,78" / "6"): at the
                    // accessibility sizes a long conversion scales down to fit
                    // instead. Only there, since scaling and the digit roll
                    // don't mix (`CashuTextRole.amountRow`). Set inside the role,
                    // which would otherwise lift the line limit.
                    .lineLimit(1)
                    .minimumScaleFactor(typeSize.isAccessibilitySize ? 0.5 : 1)
                    .cashuText(.bodyEmphasis)
                    .monospacedDigit()
                    // Where it can scale, the conversion cross-fades instead of
                    // rolling: mid-roll the digits report a tiny width and the
                    // scale factor shrinks the line toward its floor and back.
                    .contentTransition(
                        typeSize.isAccessibilitySize ? .opacity : .numericText(value: Double(amount))
                    )
                    .foregroundStyle(.secondary)
                    .transition(.asymmetric(insertion: .opacity, removal: .identity))
            }
        }
        .frame(minHeight: AmountPairMetrics.minimumTapTarget)
    }

    private func flip() {
        withAnimation(reduceMotion ? CashuMotion.reducedFade : CashuMotion.flip) {
            primary.toggle()
        }
    }
}

extension CurrencyAmountDisplay {
    /// For screens that still hold the typed text on its own.
    init(
        sats: UInt64,
        primary: Binding<AmountDisplayPrimary>,
        role: CashuTextRole = .amountHero,
        entryRaw: String,
        isDimmed: Bool = false,
        note: AmountNote? = nil,
        holdsNoteLine: Bool = false,
        announcesNote: Bool = true
    ) {
        let display = AmountDisplayContext(settings: .shared, price: .shared, preferredPrimary: primary.wrappedValue)
        self.init(
            entry: AmountEntry(raw: entryRaw, display: display),
            amount: sats,
            primary: primary,
            role: role,
            isDimmed: isDimmed,
            note: note,
            holdsNoteLine: holdsNoteLine,
            announcesNote: announcesNote
        )
    }

    /// For screens that still tell sats from other units themselves.
    init(sats: UInt64, primary: Binding<AmountDisplayPrimary>, role: CashuTextRole = .amountHero) {
        self.init(amount: sats, primary: primary, role: role)
    }
}

/// A note about an amount being entered: why it can't go as typed, or what was
/// done to it.
struct AmountNote: Equatable {
    let text: String
    var severity: ErrorSeverity = .error
    /// What VoiceOver reads in place of `text`, when the line is a shortened
    /// form of a longer message (a wallet error's {what broke} sentence).
    var spoken: String? = nil
}

/// A note in the conversion line's place under an amount (Family's pattern):
/// plain words with no glyph, red for an error, the caution ink for a caution
/// (`ErrorSeverity.noteForeground`) and secondary otherwise. It
/// wraps rather than truncating; the line is the conversion's, so the amount
/// above it does not move.
struct AmountNoteLine: View {
    let note: AmountNote
    var announces = true

    var body: some View {
        Text(note.text)
            .cashuText(.body)
            .foregroundStyle(note.severity.noteForeground)
            .multilineTextAlignment(.center)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity)
            .padding(.horizontal)
            .accessibilityLabel(note.spoken ?? note.text)
            .onChange(of: note, initial: true) { _, note in
                guard announces else { return }
                Self.announce(note)
            }
    }

    static func announce(_ note: AmountNote) {
        // The colour is lost to VoiceOver, so the announcement names the
        // tier.
        guard note.severity != .info else { return }
        AccessibilityNotification.Announcement(
            note.severity.announcementPrefix + (note.spoken ?? note.text)
        ).post()
    }

    /// The line's height with nothing in it.
    static var placeholder: some View {
        Text(" ")
            .cashuText(.body)
            .hidden()
            .accessibilityHidden(true)
    }
}
