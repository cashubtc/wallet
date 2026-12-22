import UIKit

enum ExplorerSeverity: String, Codable, Comparable {
    case info, medium, high, critical

    private var rank: Int { [.info: 0, .medium: 1, .high: 2, .critical: 3][self]! }
    static func < (lhs: Self, rhs: Self) -> Bool { lhs.rank < rhs.rank }
}

struct ExplorerViolation: Codable {
    let property: String
    let severity: ExplorerSeverity
    let summary: String
    let details: String
    var screenSignature: String = ""

    /// One overlapping pair would otherwise be reported on every step.
    var dedupeKey: String { property + "|" + summary + "|" + screenSignature }
}

/// Pure checks over snapshots. Used by the random walk, the sweeps and the
/// always-on regression tests, so each finding is checked the same way everywhere.
enum ExplorerProperties {
    // MARK: Always

    static func always(_ snapshot: ExplorerSnapshot) -> [ExplorerViolation] {
        var found: [ExplorerViolation] = []
        found += alive(snapshot)
        guard snapshot.foreground, snapshot.error == nil else { return found }
        found += notBlank(snapshot)
        found += noPlaceholderText(snapshot)
        found += textFits(snapshot)
        found += noHorizontalClipping(snapshot)
        found += noOverlappingControls(snapshot)
        found += controlsAreLabelled(snapshot)
        found += copyRules(snapshot)
        found += scrollAreasHaveRoom(snapshot)
        found += textDoesNotOverlap(snapshot)
        return found.map { var v = $0; v.screenSignature = snapshot.signature; return v }
    }

    /// P1. The app is running in the foreground.
    static func alive(_ snapshot: ExplorerSnapshot) -> [ExplorerViolation] {
        snapshot.foreground ? [] : [ExplorerViolation(property: "P1", severity: .critical,
                                                      summary: "App not in foreground", details: "")]
    }

    /// P2. Something real is on screen.
    static func notBlank(_ snapshot: ExplorerSnapshot) -> [ExplorerViolation] {
        let real = snapshot.visibleNodes.contains { node in
            (node.isText || node.type == "image" || node.isInteractive) && node.frame.width > 2 && node.frame.height > 2
        }
        return real ? [] : [ExplorerViolation(property: "P2", severity: .critical, summary: "Blank screen",
                                              details: "nodes=\(snapshot.nodes.count)")]
    }

    static let placeholderPattern = try! NSRegularExpression(
        pattern: #"NaN|Infinity|Optional\(|\(null\)|\bnull\b|\bnil\b|TODO|FIXME|%@|%l?ld|%d\b|\{\d\}|\\\(|<redacted>"#
    )

    /// P3. No placeholder, template or corrupt text in labels. Field values are the user's own.
    static func noPlaceholderText(_ snapshot: ExplorerSnapshot) -> [ExplorerViolation] {
        // Images are skipped: an SF Symbol's spoken name ("Infinity Symbol") is not app text.
        snapshot.visibleNodes.filter { !$0.isEditable && $0.type != "image" }.compactMap { node in
            // Text in quotes echoes what the user typed ("No activity matches …").
            let text = node.label.replacingOccurrences(of: #""[^"]*"|“[^”]*”"#, with: "", options: .regularExpression)
            guard !text.isEmpty, matches(placeholderPattern, text) else { return nil }
            return ExplorerViolation(property: "P3", severity: .high, summary: "Placeholder text (\(short(text)))",
                                     details: "type=\(node.type) id=\(node.identifier) text=\(text)")
        }
    }

    static let amountPattern = try! NSRegularExpression(
        pattern: #"₿\s?\d|\d[\d,.\u00A0\u202F ]*\s?(sat|sats|SAT|BTC)\b|[$€£¥]\s?\d|\d[\d,.]*\s?(USD|EUR|GBP)\b"#
    )

    static func isAmount(_ text: String) -> Bool { matches(amountPattern, text) }

    /// P4. A money amount is never cut short, scaled into an ellipsis, or split
    /// across lines; other short text is reported as info when it cannot fit.
    ///
    /// XCUITest returns the whole string for a truncated label, so truncation is
    /// estimated: the label's natural width in the system font, at the size its
    /// frame height implies, against the width it was given. Regular weight is
    /// the narrowest plausible face, so this errs towards missing a truncation.
    static func textFits(_ snapshot: ExplorerSnapshot) -> [ExplorerViolation] {
        var found: [ExplorerViolation] = []
        for node in snapshot.visibleNodes where node.isText && !node.inSystemBar {
            let text = node.label
            guard text.count >= 2, text.count <= 200, !text.contains("\n"), node.frame.height >= 8 else { continue }
            guard node.frame.minX >= snapshot.viewport.minX - 1, node.frame.maxX <= snapshot.viewport.maxX + 1 else { continue }
            let amount = isAmount(text)
            if text.contains("…") || text.hasSuffix("...") {
                // A shortened id or address is meant to be short; a shortened amount never is.
                if amount && !looksLikeShortenedIdentifier(text) {
                    found.append(ExplorerViolation(property: "P4", severity: .high, summary: "Amount ends in an ellipsis (\(short(text)))",
                                                   details: "frame=\(fmt(node.frame)) text=\(text)"))
                }
                continue
            }
            // The height-to-size guess is rough for small text with loose
            // leading (a 12 pt caption that fits measured 1.11), so only a
            // clear excess counts.
            // An amount lockup ("₿" + digits, or digits + a smaller unit) is
            // exposed with its pieces as children; pieces on different rows are
            // a wrapped amount. A single node's height cannot tell a wrap from a
            // big numeral beside a small unit, and its spoken label ("24 sats")
            // often differs from what is drawn ("₿24"), so leaf amounts are only
            // checked for a clear overflow.
            // Only a bare lockup: a row that holds a name, an address and an
            // amount lays its pieces on separate rows on purpose.
            if amount && text.count <= 24 {
                let pieces = snapshot.nodes.filter { $0.parent == node.index && $0.isText && !$0.label.isEmpty }
                // Lockup pieces are digits, a currency sign or a unit; a
                // label above its value ("Amount" over "2,500 sat") is a
                // stacked fact row, not a wrapped amount.
                let lockup = pieces.allSatisfy { piece in
                    piece.label.contains(where: \.isNumber) || piece.label.count <= 4
                }
                if lockup, pieces.count >= 2, let first = pieces.first,
                   pieces.contains(where: { $0.frame.minY >= first.frame.maxY - 2 }) {
                    found.append(ExplorerViolation(property: "P4", severity: .high, summary: "Amount wraps onto two rows (\(short(text)))",
                                                   details: "frame=\(fmt(node.frame)) pieces=\(pieces.map { $0.label + fmt($0.frame) })"))
                    continue
                }
            }
            let fit = estimateFit(text: text, frame: node.frame, tolerance: amount ? 1.3 : 1.25)
            // A spoken label often adds words the screen does not draw
            // ("908 sat available" for "908 sat"), so only a bare amount label
            // is trusted to be what is drawn.
            let bare = amount && isBareAmount(text)
            switch fit {
            case .fits, .wraps:
                break
            case .overflows(let natural):
                found.append(ExplorerViolation(
                    property: bare ? "P4" : "P4T", severity: bare ? .high : .info,
                    summary: (amount ? "Amount cannot fit" : "Text cannot fit") + " (\(short(text)))",
                    details: String(format: "frame=%@ naturalWidth=%.1f ratio=%.2f text=%@", fmt(node.frame), natural,
                                    natural / max(node.frame.width, 1), text)
                ))
            }
        }
        return found
    }

    static func isBareAmount(_ text: String) -> Bool {
        var rest = text
        for word in ["sats", "sat", "BTC", "USD", "EUR", "GBP"] { rest = rest.replacingOccurrences(of: word, with: "") }
        return rest.allSatisfy { $0.isNumber || " ,.+-₿$€£¥\u{00A0}\u{202F}".contains($0) }
    }

    enum Fit: Equatable { case fits, wraps(Int), overflows(CGFloat) }

    static func estimateFit(text: String, frame: CGRect, tolerance: CGFloat = 1.14) -> Fit {
        // SF line height is about 1.19 times the point size.
        let oneLineSize = frame.height / 1.19
        let natural1 = naturalWidth(text, size: oneLineSize)
        if natural1 <= frame.width * tolerance + 2 { return .fits }
        // A paragraph at a large text size can run to many lines.
        for lines in 2...40 {
            let size = frame.height / (1.19 * CGFloat(lines))
            guard size >= 8 else { break }
            let natural = naturalWidth(text, size: size)
            if natural <= frame.width * CGFloat(lines) * 0.98 {
                return .wraps(lines)
            }
        }
        return .overflows(natural1)
    }

    static func naturalWidth(_ text: String, size: CGFloat) -> CGFloat {
        let font = UIFont.monospacedDigitSystemFont(ofSize: max(size, 1), weight: .regular)
        return (text as NSString).size(withAttributes: [.font: font]).width
    }

    static func looksLikeShortenedIdentifier(_ text: String) -> Bool {
        // "lnbc10u1p…q8x", "cashuB…", "abcd…1234", "npub1…": no spaces around the ellipsis.
        guard let range = text.range(of: "…") ?? text.range(of: "...") else { return false }
        let before = text[..<range.lowerBound].split(separator: " ").last.map(String.init) ?? ""
        let after = text[range.upperBound...].split(separator: " ").first.map(String.init) ?? ""
        return before.count >= 3 && !after.isEmpty && before.allSatisfy { $0.isLetter || $0.isNumber }
    }

    /// P5. Nothing runs past the left or right edge of the screen.
    static func noHorizontalClipping(_ snapshot: ExplorerSnapshot) -> [ExplorerViolation] {
        guard !snapshot.hasAlert else { return [] }
        let viewport = snapshot.viewport
        return snapshot.visibleNodes.compactMap { node in
            guard !ExplorerNode.containerTypes.contains(node.type),
                  !node.inHorizontalScroller, !node.inSystemBar,
                  node.type == "staticText" || node.isInteractive || node.type == "image" else { return nil }
            let frame = node.frame
            // An unlabelled image larger than the screen is a backdrop.
            if node.type == "image" && node.label.isEmpty && frame.width > viewport.width { return nil }
            // Entirely off to one side is an off-canvas page, not clipping.
            if frame.maxX <= viewport.minX + 1 || frame.minX >= viewport.maxX - 1 { return nil }
            let left = viewport.minX - frame.minX
            let right = frame.maxX - viewport.maxX
            guard left > 2.5 || right > 2.5 else { return nil }
            let severity: ExplorerSeverity = isAmount(node.label) ? .high : .medium
            return ExplorerViolation(
                property: "P5", severity: severity,
                summary: "Runs off the \(right > 2.5 ? "right" : "left") edge (\(node.type):\(short(node.identifier.isEmpty ? node.label : node.identifier)))",
                details: String(format: "frame=%@ viewport=%@ overflow=%.1f", fmt(frame), fmt(viewport), max(left, right))
            )
        }
    }

    /// P6. Two distinct controls never share the same space.
    static func noOverlappingControls(_ snapshot: ExplorerSnapshot) -> [ExplorerViolation] {
        // Controls behind a presented sheet stay in the tree; only check the sheet.
        let sheetTop = snapshot.hasSheet
            ? (snapshot.nodes.filter { $0.type == "navigationBar" && $0.frame.intersects(snapshot.viewport) }.map(\.frame.minY).max() ?? 0)
            : -CGFloat.infinity
        let candidates = snapshot.visibleNodes.filter { node in
            node.isInteractive && node.enabled && !node.inSystemBar && !node.inCollapsedRow && node.type != "cell"
                && node.frame.minY >= sheetTop - 1 && node.frame.width >= 6 && node.frame.height >= 6
        }.prefix(80)
        var found: [ExplorerViolation] = []
        let list = Array(candidates)
        for i in list.indices {
            for j in list.indices where j > i {
                let a = list[i], b = list[j]
                if snapshot.isAncestor(a, of: b) || snapshot.isAncestor(b, of: a) { continue }
                // Only the parts each scroll area actually shows can collide.
                let overlap = a.frame.intersection(a.clip).intersection(b.frame.intersection(b.clip))
                guard !overlap.isNull, overlap.width >= 6, overlap.height >= 6 else { continue }
                let smaller = min(a.frame.width * a.frame.height, b.frame.width * b.frame.height)
                guard overlap.width * overlap.height > smaller * 0.25 else { continue }
                // One control exposed as two nodes.
                if nearlyEqual(a.frame, b.frame) && (a.label == b.label || a.identifier == b.identifier) { continue }
                found.append(ExplorerViolation(
                    property: "P6", severity: .medium,
                    summary: "Controls overlap (\(name(a)) x \(name(b)))",
                    details: "a=\(fmt(a.frame)) b=\(fmt(b.frame)) overlap=\(fmt(overlap))"
                ))
            }
        }
        return found
    }

    static let symbolNamePattern = try! NSRegularExpression(pattern: #"^[a-z]+(\.[a-z0-9]+)+$"#)

    /// P7. A control has a spoken name, and it is not an SF Symbol's file name.
    static func controlsAreLabelled(_ snapshot: ExplorerSnapshot) -> [ExplorerViolation] {
        snapshot.visibleNodes.compactMap { node in
            guard node.type == "button" || node.type == "link" || node.type == "switch",
                  node.frame.width >= 12, node.frame.height >= 12 else { return nil }
            // A Menu exposes an unlabelled inner button inside its labelled
            // outer one; assistive tech reads the outer button.
            if node.inCollapsedRow { return nil }
            if node.label.trimmingCharacters(in: .whitespaces).isEmpty {
                return ExplorerViolation(property: "P7", severity: .medium, summary: "Control has no label (\(name(node)))",
                                         details: "frame=\(fmt(node.frame))")
            }
            if matches(symbolNamePattern, node.label) {
                return ExplorerViolation(property: "P7", severity: .medium,
                                         summary: "Control is read by its symbol name (\(node.label))",
                                         details: "id=\(node.identifier) frame=\(fmt(node.frame))")
            }
            return nil
        }
    }

    /// P13. A scroll area that holds an amount keeps room to show it. When
    /// fixed controls around it take the whole screen, the amount the user is
    /// typing is scrolled out of sight with nowhere to scroll it into.
    static func scrollAreasHaveRoom(_ snapshot: ExplorerSnapshot) -> [ExplorerViolation] {
        let bars = snapshot.nodes.filter { $0.type == "navigationBar" && $0.frame.intersects(snapshot.viewport) }
        let barBottom = bars.map(\.frame.maxY).max() ?? snapshot.viewport.minY
        return snapshot.nodes.compactMap { scroll in
            guard scroll.type == "scrollView", !scroll.inSystemBar, !scroll.inKeyboard, !scroll.inHorizontalScroller else { return nil }
            let holdsAmount = snapshot.nodes.contains { $0.isText && isAmount($0.label) && snapshot.isAncestor(scroll, of: $0) }
            guard holdsAmount else { return nil }
            let visible = scroll.frame.intersection(snapshot.viewport)
            let usable = visible.isNull ? 0 : visible.maxY - max(visible.minY, barBottom)
            guard usable < 44 else { return nil }
            return ExplorerViolation(property: "P13", severity: .high, summary: "Amount area squeezed to \(Int(max(usable, 0))) pt",
                                     details: "scroll=\(fmt(scroll.frame)) navBottom=\(barBottom)")
        }
    }

    /// P14. Two pieces of text are never drawn on top of each other. A
    /// layout taller than the screen squeezes its stack and its lines spill
    /// over their neighbours (and the title) instead of scrolling.
    static func textDoesNotOverlap(_ snapshot: ExplorerSnapshot) -> [ExplorerViolation] {
        guard !snapshot.hasAlert else { return [] }
        let texts = Array(snapshot.visibleNodes.filter { $0.isText && !$0.label.isEmpty && $0.frame.height >= 6 }.prefix(120))
        var found: [ExplorerViolation] = []
        for i in texts.indices {
            for j in texts.indices where j > i {
                let a = texts[i], b = texts[j]
                if snapshot.isAncestor(a, of: b) || snapshot.isAncestor(b, of: a) { continue }
                if nearlyEqual(a.frame, b.frame) { continue }
                // A full-width text aligned to one side reports the whole row
                // as its frame, so a label at the other end looks covered.
                let wide = snapshot.viewport.width * 0.8
                if (a.frame.width >= wide && a.frame.contains(b.frame)) || (b.frame.width >= wide && b.frame.contains(a.frame)) { continue }
                // The copy toast takes the title's place on purpose.
                if a.label.hasPrefix("Copied") || b.label.hasPrefix("Copied") { continue }
                // Scrolled content passes under a bar's title by design.
                if (a.inSystemBar && !b.clip.isInfinite) || (b.inSystemBar && !a.clip.isInfinite) { continue }
                let overlap = a.frame.intersection(a.clip).intersection(b.frame.intersection(b.clip))
                guard !overlap.isNull, overlap.width >= 4, overlap.height >= 4 else { continue }
                let smaller = min(a.frame.width * a.frame.height, b.frame.width * b.frame.height)
                guard overlap.width * overlap.height > smaller * 0.3 else { continue }
                let money = isAmount(a.label) || isAmount(b.label)
                found.append(ExplorerViolation(
                    property: "P14", severity: money ? .high : .medium,
                    summary: "Text drawn over text (\(short(a.label)) x \(short(b.label)))",
                    details: "a=\(fmt(a.frame)) b=\(fmt(b.frame)) overlap=\(fmt(overlap))"
                ))
            }
        }
        return found
    }

    static let bracketLabel = try! NSRegularExpression(pattern: #"\[\s*[A-Za-z][A-Za-z ]*\s*\]"#)

    /// PC1. The project's copy rules: no middle dots as separators, no arrow
    /// characters, no square-bracket labels in visible text.
    static func copyRules(_ snapshot: ExplorerSnapshot) -> [ExplorerViolation] {
        snapshot.visibleNodes.filter { !$0.isEditable }.compactMap { node in
            let text = node.label
            guard !text.isEmpty else { return nil }
            var broken: [String] = []
            if text.contains("·") { broken.append("middle dot") }
            if text.contains(where: { "→←↗↘↖↙⇢⇠".contains($0) }) { broken.append("arrow character") }
            if matches(bracketLabel, text) { broken.append("bracket label") }
            guard !broken.isEmpty else { return nil }
            return ExplorerViolation(property: "PC1", severity: .info,
                                     summary: "Copy rule: \(broken.joined(separator: ", ")) (\(short(text)))",
                                     details: "type=\(node.type) text=\(text)")
        }
    }

    // MARK: Over time and across an action

    struct TemporalState {
        var sameSignatureSteps = 0
        var spinnerSteps = 0
        var lastSignature = ""
    }

    static func temporal(
        _ state: inout TemporalState, before: ExplorerSnapshot, action: ExplorerAction?, after: ExplorerSnapshot
    ) -> [ExplorerViolation] {
        var found: [ExplorerViolation] = []
        if after.signature == state.lastSignature { state.sameSignatureSteps += 1 } else { state.sameSignatureSteps = 0 }
        state.lastSignature = after.signature

        // P8. A blocking spinner ends.
        let spinner = after.visibleNodes.contains { $0.type == "activityIndicator" }
        let content = after.visibleNodes.filter { $0.isInteractive && !$0.inSystemBar }.count
        if spinner && content <= 2 { state.spinnerSteps += 1 } else { state.spinnerSteps = 0 }
        if state.spinnerSteps == 5 {
            found.append(ExplorerViolation(property: "P8", severity: .high, summary: "Spinner still blocking after 5 steps",
                                           details: "controls=\(content)"))
        }
        // P8. The same sheet does not hold the walk after it tried to escape.
        if after.hasSheet && state.sameSignatureSteps == 9 {
            found.append(ExplorerViolation(property: "P8", severity: .high, summary: "Same sheet for 9 steps",
                                           details: "signature=\(after.signature)"))
        }

        if let action {
            switch action.kind {
            case .back:
                // P9. Back leaves a pushed screen; dismissing a field's keyboard is a fine answer too.
                if !before.hasSheet && !before.hasKeyboard && !before.hasEditableField
                    && before.signature == after.signature && before.nodes.contains(where: { $0.type == "navigationBar" && !$0.identifier.isEmpty })
                    && action.target != nil {
                    found.append(ExplorerViolation(property: "P9", severity: .high, summary: "Back did nothing",
                                                   details: "screen=\(before.signature)"))
                }
            case .dismissSheet:
                if !after.foreground || after.visibleNodes.isEmpty {
                    found.append(ExplorerViolation(property: "P9", severity: .high, summary: "Dismissing a sheet left an unknown screen",
                                                   details: "after=\(after.signature)"))
                }
            case .backgroundForeground:
                // P11. The screen and typed text survive a trip to the background.
                let beforeScreen = before.signature.replacingOccurrences(of: "kb:1", with: "kb:0")
                let afterScreen = after.signature.replacingOccurrences(of: "kb:1", with: "kb:0")
                if beforeScreen != afterScreen {
                    found.append(ExplorerViolation(property: "P11", severity: .medium, summary: "Screen changed after background and foreground",
                                                   details: "before=\(before.signature) after=\(after.signature)"))
                }
                let beforeFields = before.visibleNodes.filter(\.isEditable).map { $0.identifier + "=" + $0.value }
                let afterFields = after.visibleNodes.filter(\.isEditable).map { $0.identifier + "=" + $0.value }
                if beforeScreen == afterScreen && beforeFields != afterFields {
                    found.append(ExplorerViolation(property: "P11", severity: .medium, summary: "Typed text lost after background and foreground",
                                                   details: "before=\(beforeFields) after=\(afterFields)"))
                }
            default:
                break
            }
            // P12. A step that holds the main thread long enough to notice.
            if action.durationSeconds > 12 && action.kind != .backgroundForeground {
                found.append(ExplorerViolation(property: "P12", severity: .info,
                                               summary: "Slow step (\(action.kind.rawValue))",
                                               details: String(format: "seconds=%.1f target=%@", action.durationSeconds, action.target ?? "")))
            }
        }
        return found.map { var v = $0; v.screenSignature = after.signature; return v }
    }

    // MARK: Helpers

    static func matches(_ regex: NSRegularExpression, _ text: String) -> Bool {
        regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)) != nil
    }

    static func nearlyEqual(_ a: CGRect, _ b: CGRect) -> Bool {
        abs(a.minX - b.minX) < 3 && abs(a.minY - b.minY) < 3 && abs(a.width - b.width) < 3 && abs(a.height - b.height) < 3
    }

    static func name(_ node: ExplorerNode) -> String {
        node.type + ":" + short(node.identifier.isEmpty ? node.label : node.identifier)
    }

    static func short(_ text: String) -> String {
        text.count > 40 ? String(text.prefix(39)) + "…" : text
    }

    static func fmt(_ rect: CGRect) -> String {
        String(format: "(%.1f,%.1f %.1fx%.1f)", rect.minX, rect.minY, rect.width, rect.height)
    }
}
