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
        snapshot.visibleNodes.filter { !$0.isEditable }.compactMap { node in
            let text = node.label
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
            guard text.count >= 2, text.count <= 80, !text.contains("\n"), node.frame.height >= 8 else { continue }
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
            let fit = estimateFit(text: text, frame: node.frame, tolerance: amount ? 1.14 : 1.2)
            switch fit {
            case .fits:
                break
            case .wraps(let lines):
                if amount && lines > 1 && amountWrapMatters(text) {
                    found.append(ExplorerViolation(property: "P4", severity: .high, summary: "Amount wraps onto \(lines) lines (\(short(text)))",
                                                   details: "frame=\(fmt(node.frame)) text=\(text)"))
                }
            case .overflows(let natural):
                found.append(ExplorerViolation(
                    property: amount ? "P4" : "P4T", severity: amount ? .high : .info,
                    summary: (amount ? "Amount cannot fit" : "Text cannot fit") + " (\(short(text)))",
                    details: String(format: "frame=%@ naturalWidth=%.1f ratio=%.2f text=%@", fmt(node.frame), natural,
                                    natural / max(node.frame.width, 1), text)
                ))
            }
        }
        return found
    }

    /// An amount next to words ("Received 2,100 sat today") may wrap at a word
    /// gap; only a bare amount line must stay on one line.
    private static func amountWrapMatters(_ text: String) -> Bool {
        let letters = text.unicodeScalars.filter { CharacterSet.letters.contains($0) }.count
        return letters <= 4
    }

    enum Fit: Equatable { case fits, wraps(Int), overflows(CGFloat) }

    static func estimateFit(text: String, frame: CGRect, tolerance: CGFloat = 1.14) -> Fit {
        // SF line height is about 1.19 times the point size.
        let oneLineSize = frame.height / 1.19
        let natural1 = naturalWidth(text, size: oneLineSize)
        if natural1 <= frame.width * tolerance + 2 { return .fits }
        for lines in 2...4 {
            let size = frame.height / (1.19 * CGFloat(lines))
            guard size >= 9 else { break }
            let natural = naturalWidth(text, size: size)
            if natural <= frame.width * CGFloat(lines) * 0.98 && natural > frame.width * CGFloat(lines - 1) * 0.6 {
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
                let overlap = a.frame.intersection(b.frame)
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
            guard node.type == "button" || node.type == "link" || node.type == "switch" else { return nil }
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
