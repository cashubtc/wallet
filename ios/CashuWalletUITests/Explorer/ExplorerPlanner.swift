import Foundation
import CoreGraphics

struct ExplorerAction: Codable {
    enum Kind: String, Codable {
        case tap, doubleTap, longPress, type, swipeUp, swipeDown, back, dismissSheet, backgroundForeground, switchTab, wait
    }

    var kind: Kind
    var target: String?
    var point: CGPoint?
    var text: String?
    var clearCount: Int = 0
    var reason: String
    var durationSeconds: Double = 0
    /// The control key the planner counts visits by.
    var controlKey: String?
}

/// Lists what can be done on the current screen and picks one by weight.
/// Untried controls weigh far more than tried ones, which is what lets a few
/// hundred steps cover the whole app.
struct ExplorerPlanner {
    private(set) var visits: [String: Int] = [:]
    private var swipedUp: Set<String> = []

    /// Never pressed by the walk: anything that deletes or resets the wallet,
    /// leaves the app (browser, share sheet, mail), asks for a system
    /// permission the simulator cannot grant, or reads the pasteboard (the
    /// system paste prompt belongs to SpringBoard).
    static let denied: [String] = [
        "delete", "remove", "reset", "erase", "sign out", "log out", "wipe",
        "share", "safari", "website", "github", "twitter", "telegram", "discord", "support", "contact",
        "feedback", "app store", "rate us", "rate this", "privacy policy", "terms", "open in", "report a", "learn more",
        "scan", "camera", "nfc", "tap to pay", "contactless", "icloud", "notification", "face id", "passcode",
        "app lock", "paste", "export", "restore from", "documentation", "docs", "source code", "donate",
        "cashu.space", "cashu.me", "x.com",
        // System passcode sheets sit outside the app's tree and hold the walk.
        "reveal", "show seed", "seed phrase",
    ]

    static func isDenied(_ node: ExplorerNode) -> Bool {
        if node.type == "link" { return true }
        let haystack = (node.label + " " + node.identifier).lowercased()
        return denied.contains { haystack.contains($0) }
    }

    /// Inputs chosen to hurt: empty, whitespace, far too long, the wrong
    /// format, a valid value for the wrong context, another script. Nothing
    /// here resolves over the public internet.
    static let inputPool: [String] = [
        "",
        "   ",
        String(repeating: "9", count: 120),
        String(repeating: "lnbc", count: 80),
        "lnbc1invalidinvoice",
        "cashuAeyJ0b2tlbiI6W119",
        "http://127.0.0.1:4339",
        "http://127.0.0.1:4339\n",
        "not a url",
        "user@localhost",
        "bc1qinvalidaddress",
        "Grüße 日本語 مرحبا 😀",
        "0",
        "-1",
        "21",
        "%@ {0} \\n",
    ]

    static func controlKey(_ node: ExplorerNode) -> String {
        let name = node.identifier.isEmpty ? node.label : node.identifier
        return node.type + ":" + ExplorerExtractor.stableToken(name)
    }

    mutating func plan(_ snapshot: ExplorerSnapshot, stuckSteps: Int, rng: inout ExplorerPRNG) -> ExplorerAction {
        let screen = snapshot.signature
        var options: [(ExplorerAction, Double)] = []

        let sheetTop = snapshot.hasSheet
            ? (snapshot.nodes.filter { $0.type == "navigationBar" && $0.frame.intersects(snapshot.viewport) }.map(\.frame.minY).max() ?? 0)
            : -CGFloat.infinity
        let viewport = snapshot.viewport.insetBy(dx: 1, dy: 1)
        let tabBarHidden = !snapshot.nodes.contains { $0.type == "tabBar" && $0.frame.intersects(snapshot.viewport) }

        for node in snapshot.visibleNodes where node.isInteractive && node.enabled && !node.inCollapsedRow {
            let center = CGPoint(x: node.frame.midX, y: node.frame.midY)
            guard viewport.contains(center), center.y >= sheetTop - 1, !Self.isDenied(node) else { continue }
            if node.inAlert == false && snapshot.hasAlert { continue }
            let key = screen + "#" + Self.controlKey(node)
            let seen = visits[key, default: 0]
            let novelty = seen == 0 ? 10.0 : 1.0 / Double(1 + seen)
            let target = Self.controlKey(node)

            if snapshot.isInTabBar(node) {
                options.append((ExplorerAction(kind: .switchTab, target: node.label, point: center,
                                               reason: "tab", controlKey: key), novelty * 0.5 + (stuckSteps >= 4 ? 4 : 0)))
                continue
            }
            if node.inSystemBar && node.type == "button" && isBackLike(node, snapshot: snapshot) {
                // Receipt pages hide the tab bar, so there Back is the only
                // way out, and a stuck walk takes it sooner.
                let onlyWayOut = tabBarHidden && stuckSteps >= 2 ? 4.0 : 0
                options.append((ExplorerAction(kind: .back, target: target, point: center, reason: "navigation bar back",
                                               controlKey: key), novelty * 0.6 + (stuckSteps >= 4 ? 6 : 0) + onlyWayOut))
                continue
            }
            if node.isEditable {
                let text = rng.pick(Self.inputPool) ?? ""
                let existing = node.value == node.placeholder ? 0 : node.value.count
                options.append((ExplorerAction(kind: .type, target: target, point: center, text: text, clearCount: existing,
                                               reason: seen == 0 ? "untried field" : "field again", controlKey: key), novelty * 1.2))
                continue
            }
            let isEscape = ["close", "cancel", "done", "back", "not now", "skip"].contains { node.label.lowercased() == $0 }
            options.append((ExplorerAction(kind: .tap, target: target, point: center,
                                           reason: seen == 0 ? "untried control" : "tried control", controlKey: key),
                            novelty + (isEscape && stuckSteps >= 4 ? 8 : 0)))
            if rng.chance(0.06) {
                options.append((ExplorerAction(kind: .doubleTap, target: target, point: center, reason: "rapid double tap",
                                               controlKey: key), 1.5))
            }
            if node.type == "cell" || node.type == "button", rng.chance(0.03) {
                options.append((ExplorerAction(kind: .longPress, target: target, point: center, reason: "long press",
                                               controlKey: key), 1.0))
            }
        }

        options.append((ExplorerAction(kind: .swipeUp, reason: "scroll"), swipedUp.contains(screen) ? 0.8 : 2.0))
        if swipedUp.contains(screen) {
            options.append((ExplorerAction(kind: .swipeDown, reason: "scroll back"), 1.2))
        }
        if snapshot.hasSheet {
            options.append((ExplorerAction(kind: .dismissSheet, reason: "drag sheet down"), stuckSteps >= 4 ? 8 : 0.8))
        }
        options.append((ExplorerAction(kind: .backgroundForeground, reason: "lifecycle"), 0.5))
        if snapshot.nodes.contains(where: { $0.type == "navigationBar" }) && !snapshot.hasSheet {
            options.append((ExplorerAction(kind: .back, reason: "edge swipe back"), stuckSteps >= 4 ? 3 : 0.3))
        }

        guard let index = rng.weightedIndex(options.map(\.1)) else {
            return ExplorerAction(kind: .wait, reason: "nothing to do")
        }
        let action = options[index].0
        if let key = action.controlKey { visits[key, default: 0] += 1 }
        if action.kind == .swipeUp { swipedUp.insert(screen) }
        return action
    }

    private func isBackLike(_ node: ExplorerNode, snapshot: ExplorerSnapshot) -> Bool {
        let label = node.label.lowercased()
        return label == "back" || (node.frame.minX < 80 && !["close", "done", "cancel"].contains(label) && node.frame.width < 140)
    }
}
