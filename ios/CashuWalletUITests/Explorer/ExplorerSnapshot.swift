import XCTest

/// SplitMix64. Every random choice in an explorer run comes from here, so a
/// seed, a step count and a starting state name a run that can be repeated.
struct ExplorerPRNG {
    private var state: UInt64

    init(seed: UInt64) { state = seed == 0 ? 0x9E37_79B9_7F4A_7C15 : seed }

    mutating func nextUInt64() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }

    mutating func nextDouble() -> Double { Double(nextUInt64() >> 11) / Double(1 << 53) }
    mutating func chance(_ p: Double) -> Bool { nextDouble() < p }
    mutating func int(below n: Int) -> Int { n <= 0 ? 0 : Int(nextUInt64() % UInt64(n)) }
    mutating func pick<T>(_ items: [T]) -> T? { items.isEmpty ? nil : items[int(below: items.count)] }

    /// Picks an index with probability proportional to its weight.
    mutating func weightedIndex(_ weights: [Double]) -> Int? {
        let total = weights.reduce(0, +)
        guard total > 0 else { return nil }
        var roll = nextDouble() * total
        for (index, weight) in weights.enumerated() {
            roll -= weight
            if roll <= 0 { return index }
        }
        return weights.indices.last
    }
}

/// One flattened accessibility node. Plain values only, so properties can be
/// pure functions and a node can go straight into the JSONL trace.
struct ExplorerNode: Codable {
    let index: Int
    let parent: Int?
    let type: String
    let identifier: String
    let label: String
    let value: String
    let placeholder: String
    let frame: CGRect
    let enabled: Bool
    let selected: Bool
    /// Context flags passed down while walking the tree.
    let inKeyboard: Bool
    let inSystemBar: Bool
    let inAlert: Bool
    let inHorizontalScroller: Bool
    let inCollapsedRow: Bool
    /// The visible part of the enclosing scroll views; content outside it is
    /// scrolled away and not on screen.
    let clip: CGRect

    var text: String { label.isEmpty ? value : label }
    var isInteractive: Bool { ExplorerNode.interactiveTypes.contains(type) }
    var isEditable: Bool { type == "textField" || type == "secureTextField" || type == "searchField" || type == "textView" }
    var isText: Bool { type == "staticText" }

    static let interactiveTypes: Set<String> = [
        "button", "cell", "textField", "secureTextField", "searchField", "textView",
        "switch", "toggle", "slider", "link", "segmentedControl", "menuItem", "stepper", "picker", "pickerWheel",
    ]

    static let containerTypes: Set<String> = [
        "application", "window", "other", "scrollView", "table", "collectionView", "cell",
        "navigationBar", "tabBar", "toolbar", "keyboard", "group", "sheet", "alert", "webView",
    ]
}

struct ExplorerSnapshot {
    let nodes: [ExplorerNode]
    let viewport: CGRect
    let signature: String
    let foreground: Bool
    let error: String?

    var visibleNodes: [ExplorerNode] {
        nodes.filter {
            !$0.inKeyboard && $0.frame.width > 0.5 && $0.frame.height > 0.5 && $0.frame.intersects(viewport)
                && $0.frame.intersection($0.clip).height >= min(4, $0.frame.height)
        }
    }
    var hasKeyboard: Bool { nodes.contains { $0.type == "keyboard" && $0.frame.height > 10 } }
    var hasAlert: Bool { nodes.contains { $0.type == "alert" } }
    var hasEditableField: Bool { visibleNodes.contains { $0.isEditable } }
    var navigationTitle: String {
        nodes.first { $0.type == "navigationBar" && $0.frame.intersects(viewport) }?.identifier ?? ""
    }
    var selectedTab: String {
        nodes.first { $0.inSystemBar && $0.type == "button" && $0.selected && isInTabBar($0) }?.label ?? ""
    }
    /// A presented sheet sits below the status bar; its navigation bar starts
    /// lower than the root navigation bar, and the root one is often still in the tree.
    var hasSheet: Bool {
        let bars = nodes.filter { $0.type == "navigationBar" && $0.frame.intersects(viewport) }
        if bars.count > 1 { return true }
        return bars.contains { $0.frame.minY > 60 } || nodes.contains { $0.identifier == "PopoverDismissRegion" }
    }

    func isInTabBar(_ node: ExplorerNode) -> Bool {
        var cursor = node.parent
        while let index = cursor {
            if nodes[index].type == "tabBar" { return true }
            cursor = nodes[index].parent
        }
        return false
    }

    func isAncestor(_ a: ExplorerNode, of b: ExplorerNode) -> Bool {
        var cursor = b.parent
        while let index = cursor {
            if index == a.index { return true }
            cursor = nodes[index].parent
        }
        return false
    }

    static func notForeground(viewport: CGRect) -> ExplorerSnapshot {
        ExplorerSnapshot(nodes: [], viewport: viewport, signature: "NOT_FOREGROUND", foreground: false, error: nil)
    }
}

enum ExplorerExtractor {
    static func capture(_ app: XCUIApplication) -> ExplorerSnapshot {
        let viewport = app.frame
        guard app.state == .runningForeground else { return .notForeground(viewport: app.frame) }
        let root: XCUIElementSnapshot
        do {
            root = try app.snapshot()
        } catch {
            return ExplorerSnapshot(nodes: [], viewport: viewport, signature: "SNAPSHOT_ERROR",
                                    foreground: true, error: String(describing: error))
        }
        var nodes: [ExplorerNode] = []
        nodes.reserveCapacity(512)
        walk(root, parent: nil, keyboard: false, systemBar: false, alert: false, hScroll: false, collapsed: false,
             clip: .infinite, into: &nodes)
        let window = root.frame.width > 0 ? root.frame : viewport
        var snapshot = ExplorerSnapshot(nodes: nodes, viewport: window, signature: "", foreground: true, error: nil)
        snapshot = ExplorerSnapshot(nodes: nodes, viewport: window, signature: signature(for: snapshot),
                                    foreground: true, error: nil)
        return snapshot
    }

    private static func walk(
        _ element: XCUIElementSnapshot, parent: Int?, keyboard: Bool, systemBar: Bool, alert: Bool,
        hScroll: Bool, collapsed: Bool, clip: CGRect, into nodes: inout [ExplorerNode]
    ) {
        let type = typeName(element.elementType)
        // The keyboard's prediction bar and input views are system UI.
        let inKeyboard = keyboard || type == "keyboard"
            || ["SystemInputAssistantView", "inputView", "UIKeyboardLayoutStar", "dictation", "Emoji", "Next keyboard"]
                .contains(element.identifier.isEmpty ? element.label : element.identifier)
        let inBar = systemBar || type == "tabBar" || type == "navigationBar" || type == "toolbar" || type == "segmentedControl"
            || type == "menu" || type == "menuItem" || ["Previous Page", "Next Page"].contains(element.label)
        let inAlert = alert || type == "alert"
        let frame = element.frame
        // A scroller whose only children run wider than itself scrolls sideways.
        var horizontal = hScroll
        if type == "scrollView" || type == "collectionView" {
            let union = element.children.reduce(CGRect.null) { $0.union($1.frame) }
            if !union.isNull && union.width > frame.width + 4 && union.height <= frame.height + 4 { horizontal = true }
        }
        let node = ExplorerNode(
            index: nodes.count, parent: parent, type: type,
            identifier: element.identifier, label: element.label,
            value: (element.value as? String) ?? (element.value.map { String(describing: $0) } ?? ""),
            placeholder: element.placeholderValue ?? "",
            frame: frame, enabled: element.isEnabled, selected: element.isSelected,
            inKeyboard: inKeyboard, inSystemBar: inBar, inAlert: inAlert,
            inHorizontalScroller: horizontal, inCollapsedRow: collapsed, clip: clip
        )
        nodes.append(node)
        let collapsedChildren = collapsed || ["button", "cell", "switch", "toggle"].contains(type)
        let childClip = (type == "scrollView" || type == "table" || type == "collectionView") && frame.width > 0
            ? clip.intersection(frame) : clip
        for child in element.children {
            walk(child, parent: node.index, keyboard: inKeyboard, systemBar: inBar, alert: inAlert,
                 hScroll: horizontal, collapsed: collapsedChildren, clip: childClip.isNull ? .zero : childClip, into: &nodes)
        }
    }

    /// Screen identity from the stable parts of the tree only. Balances,
    /// times and other text that changes on its own are left out.
    static func signature(for snapshot: ExplorerSnapshot) -> String {
        let screenIDs = snapshot.nodes
            .filter { $0.identifier.hasSuffix("-screen") && $0.frame.intersects(snapshot.viewport) }
            .map(\.identifier)
        let controls = snapshot.visibleNodes
            .filter { $0.isInteractive && !$0.inSystemBar && !$0.identifier.isEmpty }
            .prefix(8)
            .map { stableToken($0.identifier) }
        let title = snapshot.navigationTitle
        return [
            screenIDs.last ?? "",
            "nav:" + stableToken(title),
            "tab:" + snapshot.selectedTab,
            "sheet:" + (snapshot.hasSheet ? "1" : "0"),
            "kb:" + (snapshot.hasKeyboard ? "1" : "0"),
            "ctl:" + controls.joined(separator: ","),
        ].joined(separator: "|")
    }

    /// Digits in identifiers usually carry ids or amounts; fold them so a row
    /// for a different payment is the same kind of screen.
    static func stableToken(_ text: String) -> String {
        String(text.prefix(40).map { $0.isNumber ? "#" : $0 })
    }

    static func typeName(_ type: XCUIElement.ElementType) -> String {
        switch type {
        case .application: return "application"
        case .window: return "window"
        case .other: return "other"
        case .group: return "group"
        case .button: return "button"
        case .staticText: return "staticText"
        case .textField: return "textField"
        case .secureTextField: return "secureTextField"
        case .searchField: return "searchField"
        case .textView: return "textView"
        case .image: return "image"
        case .icon: return "icon"
        case .cell: return "cell"
        case .table: return "table"
        case .collectionView: return "collectionView"
        case .scrollView: return "scrollView"
        case .navigationBar: return "navigationBar"
        case .tabBar: return "tabBar"
        case .toolbar: return "toolbar"
        case .keyboard: return "keyboard"
        case .key: return "key"
        case .switch: return "switch"
        case .toggle: return "toggle"
        case .slider: return "slider"
        case .link: return "link"
        case .segmentedControl: return "segmentedControl"
        case .alert: return "alert"
        case .sheet: return "sheet"
        case .activityIndicator: return "activityIndicator"
        case .progressIndicator: return "progressIndicator"
        case .menu: return "menu"
        case .menuItem: return "menuItem"
        case .picker: return "picker"
        case .pickerWheel: return "pickerWheel"
        case .stepper: return "stepper"
        case .webView: return "webView"
        case .map: return "map"
        case .statusBar: return "statusBar"
        default: return "type\(type.rawValue)"
        }
    }
}
