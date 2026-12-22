import XCTest

/// Explorer settings, read from the test runner's environment. xcodebuild
/// forwards `TEST_RUNNER_<NAME>` to the runner as `<NAME>`.
struct ExplorerConfig {
    let environment = ProcessInfo.processInfo.environment

    var enabled: Bool { environment["CASHU_EXPLORER"] == "1" }
    var seeds: [UInt64] {
        (environment["CASHU_EXPLORER_SEEDS"] ?? "101").split(separator: ",").compactMap { UInt64($0.trimmingCharacters(in: .whitespaces)) }
    }
    var steps: Int { Int(environment["CASHU_EXPLORER_STEPS"] ?? "") ?? 40 }
    /// `empty`, `mint` (seeded wallet with the test mint) or `funded`.
    var start: String { environment["CASHU_EXPLORER_START"] ?? "mint" }
    /// A content size category name such as `UICTContentSizeCategoryAccessibilityXXXL`.
    var textSize: String? { environment["CASHU_EXPLORER_TEXT_SIZE"].flatMap { $0.isEmpty ? nil : $0 } }
    var tag: String { environment["CASHU_EXPLORER_TAG"] ?? "run" }
    var pages: [String]? {
        environment["CASHU_EXPLORER_PAGES"].map { $0.split(separator: ",").map(String.init) }
    }
    var outputDirectory: URL {
        if let path = environment["CASHU_EXPLORER_OUT"], !path.isEmpty {
            return URL(fileURLWithPath: path, isDirectory: true)
        }
        return URL(fileURLWithPath: NSTemporaryDirectory(), isDirectory: true).appendingPathComponent("cashu-explorer")
    }
}

/// Appends one JSON line per step and flushes it, so a crash still leaves the
/// trace up to the step that caused it.
final class ExplorerTrace {
    let directory: URL
    private let handle: FileHandle?
    private var savedScreens: Set<String> = []
    private var reported: Set<String> = []
    private(set) var violations: [ExplorerViolation] = []
    private(set) var screens: Set<String> = []

    init(directory: URL, name: String) {
        self.directory = directory
        try? FileManager.default.createDirectory(at: directory.appendingPathComponent("shots"), withIntermediateDirectories: true)
        let file = directory.appendingPathComponent(name + ".jsonl")
        FileManager.default.createFile(atPath: file.path, contents: nil)
        handle = try? FileHandle(forWritingTo: file)
        print("EXPLORER trace: \(file.path)")
    }

    deinit { try? handle?.close() }

    /// Returns the violations not seen before in this trace.
    func record(_ fields: [String: Any], violations found: [ExplorerViolation], signature: String) -> [ExplorerViolation] {
        screens.insert(signature)
        let fresh = found.filter { reported.insert($0.dedupeKey).inserted }
        violations += fresh
        var line = fields
        line["signature"] = signature
        line["violations"] = found.map { ["property": $0.property, "severity": $0.severity.rawValue, "summary": $0.summary, "details": $0.details] }
        if let data = try? JSONSerialization.data(withJSONObject: line, options: [.sortedKeys]) {
            handle?.write(data)
            handle?.write(Data("\n".utf8))
            try? handle?.synchronize()
        }
        return fresh
    }

    func isNewScreen(_ signature: String) -> Bool { savedScreens.insert(signature).inserted }

    /// The flattened tree next to the screenshot, for triage without a rerun.
    func dumpTree(_ snapshot: ExplorerSnapshot, name: String) {
        let file = directory.appendingPathComponent("shots").appendingPathComponent(name + ".nodes.txt")
        let lines = snapshot.nodes.map { node in
            "\(node.index) p=\(node.parent.map(String.init) ?? "-") \(node.type) id=\(node.identifier) label=\(node.label) value=\(node.value) "
                + ExplorerProperties.fmt(node.frame) + (node.enabled ? "" : " disabled") + (node.inKeyboard ? " kb" : "")
        }
        try? (snapshot.signature + "\n" + lines.joined(separator: "\n")).write(to: file, atomically: true, encoding: .utf8)
    }

    @discardableResult
    func screenshot(_ name: String) -> String {
        let file = directory.appendingPathComponent("shots").appendingPathComponent(name + ".png")
        try? XCUIScreen.main.screenshot().pngRepresentation.write(to: file)
        return file.path
    }
}

/// The loop: snapshot, check, pick, record, act, settle.
struct ExplorerRunner {
    let app: XCUIApplication
    let trace: ExplorerTrace
    let runID: String
    let commit: String

    func walk(seed: UInt64, steps: Int) -> Int {
        var rng = ExplorerPRNG(seed: seed)
        var planner = ExplorerPlanner()
        var temporal = ExplorerProperties.TemporalState()
        var previous: ExplorerSnapshot?
        var lastAction: ExplorerAction?
        var taken = 0

        for step in 0..<steps {
            var snapshot = ExplorerExtractor.capture(app)
            if snapshot.signature == "SNAPSHOT_ERROR" {
                settle(1.0)
                snapshot = ExplorerExtractor.capture(app)
            }
            var found = ExplorerProperties.always(snapshot)
            if let previous {
                found += ExplorerProperties.temporal(&temporal, before: previous, action: lastAction, after: snapshot)
            }

            // Another app came to the front: bring the app back once and note it.
            if !snapshot.foreground && app.state != .notRunning {
                app.activate()
                settle(1.0)
                snapshot = ExplorerExtractor.capture(app)
                found = found.filter { $0.property != "P1" }
                found.append(ExplorerViolation(property: "P1L", severity: .info, summary: "Walk left the app",
                                               details: "last=\(lastAction?.target ?? lastAction?.kind.rawValue ?? "")",
                                               screenSignature: snapshot.signature))
            }

            let screenName = String(format: "%@-s%llu-%03d", trace.directory.lastPathComponent == "" ? "x" : runID, seed, step)
            var shot = ""
            if trace.isNewScreen(snapshot.signature) || !found.isEmpty {
                shot = trace.screenshot(screenName)
                trace.dumpTree(snapshot, name: screenName)
            }
            let fresh = trace.record([
                "run": runID, "seed": seed, "step": step, "commit": commit,
                "action": lastAction.map { ["kind": $0.kind.rawValue, "target": $0.target ?? "", "reason": $0.reason,
                                            "text": $0.text ?? "", "seconds": $0.durationSeconds] } ?? [:],
                "screenshot": shot, "nodes": snapshot.nodes.count,
            ], violations: found, signature: snapshot.signature)
            for violation in fresh {
                print("EXPLORER violation seed=\(seed) step=\(step) \(violation.property) \(violation.severity.rawValue): \(violation.summary) \(violation.details) shot=\(shot)")
            }

            if app.state == .notRunning || found.contains(where: { $0.property == "P1" }) {
                print("EXPLORER stop: app not running at seed=\(seed) step=\(step)")
                break
            }

            var action = planner.plan(snapshot, stuckSteps: temporal.sameSignatureSteps, rng: &rng)
            let started = Date()
            perform(&action, snapshot: snapshot)
            action.durationSeconds = Date().timeIntervalSince(started)
            previous = snapshot
            lastAction = action
            taken += 1
        }
        return taken
    }

    func perform(_ action: inout ExplorerAction, snapshot: ExplorerSnapshot) {
        let origin = app.coordinate(withNormalizedOffset: .zero)
        func at(_ point: CGPoint) -> XCUICoordinate { origin.withOffset(CGVector(dx: point.x, dy: point.y)) }
        let viewport = snapshot.viewport

        switch action.kind {
        case .tap, .switchTab:
            if let point = action.point { at(point).tap() }
        case .doubleTap:
            if let point = action.point { at(point).tap(); at(point).tap() }
        case .longPress:
            if let point = action.point { at(point).press(forDuration: 0.8) }
        case .type:
            guard let point = action.point else { break }
            at(point).tap()
            settle(0.5)
            guard app.keyboards.firstMatch.exists else { action.reason += " (no keyboard)"; break }
            if action.clearCount > 0 {
                app.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: min(action.clearCount, 400)))
            }
            if let text = action.text, !text.isEmpty { app.typeText(text) }
        case .swipeUp:
            at(CGPoint(x: viewport.midX, y: viewport.maxY * 0.7))
                .press(forDuration: 0.05, thenDragTo: at(CGPoint(x: viewport.midX, y: viewport.maxY * 0.3)))
        case .swipeDown:
            at(CGPoint(x: viewport.midX, y: viewport.maxY * 0.35))
                .press(forDuration: 0.05, thenDragTo: at(CGPoint(x: viewport.midX, y: viewport.maxY * 0.75)))
        case .back:
            if let point = action.point {
                at(point).tap()
            } else {
                at(CGPoint(x: 2, y: viewport.midY)).press(forDuration: 0.05, thenDragTo: at(CGPoint(x: viewport.maxX * 0.8, y: viewport.midY)))
            }
        case .dismissSheet:
            let top = snapshot.nodes.filter { $0.type == "navigationBar" && $0.frame.intersects(viewport) }.map(\.frame.minY).max() ?? viewport.midY
            at(CGPoint(x: viewport.midX, y: top + 10))
                .press(forDuration: 0.05, thenDragTo: at(CGPoint(x: viewport.midX, y: viewport.maxY - 10)))
        case .backgroundForeground:
            XCUIDevice.shared.press(.home)
            settle(1.2)
            app.activate()
        case .wait:
            break
        }
        settle(0.4)
    }

    func settle(_ seconds: TimeInterval) {
        RunLoop.current.run(until: Date(timeIntervalSinceNow: seconds))
    }
}
