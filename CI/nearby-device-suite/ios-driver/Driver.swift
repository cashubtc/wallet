import ObjectiveC
import XCTest

/// A small command server that drives the installed wallet over USB.
/// One JSON object per line in, one JSON object per line out.
final class Driver: XCTestCase {
    private var app = XCUIApplication(bundleIdentifier: "com.cashu.me")
    private let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")

    override func setUp() {
        continueAfterFailure = true
        Self.skipQuiescence()
    }

    override func record(_ issue: XCTIssue) {
        // A missed element is reported to the caller; it must not end the server.
        lastIssue = issue.compactDescription
    }
    private var lastIssue: String?

    /// The radar and the emoji ring never stop moving, so waiting for the app to go idle would hang.
    private static func skipQuiescence() {
        guard let cls = NSClassFromString("XCUIApplicationProcess") else { return }
        let two: @convention(block) (AnyObject, Bool, Bool) -> Void = { _, _, _ in }
        let one: @convention(block) (AnyObject, Bool) -> Void = { _, _ in }
        if let m = class_getInstanceMethod(cls, NSSelectorFromString("waitForQuiescenceIncludingAnimationsIdle:isPreEvent:")) {
            method_setImplementation(m, imp_implementationWithBlock(two))
        }
        if let m = class_getInstanceMethod(cls, NSSelectorFromString("waitForQuiescenceIncludingAnimationsIdle:")) {
            method_setImplementation(m, imp_implementationWithBlock(one))
        }
    }

    func testServe() throws {
        let port: UInt16 = 8765
        let server = socket(AF_INET, SOCK_STREAM, 0)
        var yes: Int32 = 1
        setsockopt(server, SOL_SOCKET, SO_REUSEADDR, &yes, socklen_t(MemoryLayout<Int32>.size))
        var addr = sockaddr_in()
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = port.bigEndian
        addr.sin_addr.s_addr = UInt32(INADDR_LOOPBACK).bigEndian
        let bound = withUnsafePointer(to: &addr) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { bind(server, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) }
        }
        XCTAssertEqual(bound, 0)
        listen(server, 4)
        print("NEARBY-DRIVER READY")
        var running = true
        while running {
            var p = pollfd(fd: server, events: Int16(POLLIN), revents: 0)
            if poll(&p, 1, 50) <= 0 {
                RunLoop.current.run(until: Date().addingTimeInterval(0.02))
                continue
            }
            let c = accept(server, nil, nil)
            guard c >= 0 else { continue }
            var data = Data()
            var buf = [UInt8](repeating: 0, count: 65536)
            while !data.contains(10) {
                let n = read(c, &buf, buf.count)
                if n <= 0 { break }
                data.append(buf, count: n)
            }
            lastIssue = nil
            var reply: [String: Any]
            if let cmd = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] {
                if cmd["op"] as? String == "quit" { running = false; reply = ["ok": true] } else { reply = handle(cmd) }
            } else {
                reply = ["ok": false, "error": "bad json"]
            }
            if let lastIssue { reply["issue"] = lastIssue; reply["ok"] = false }
            var out = (try? JSONSerialization.data(withJSONObject: reply)) ?? Data("{\"ok\":false}".utf8)
            out.append(10)
            out.withUnsafeBytes { raw in
                var off = 0
                while off < raw.count {
                    let n = write(c, raw.baseAddress! + off, raw.count - off)
                    if n <= 0 { break }
                    off += n
                }
            }
            close(c)
        }
        close(server)
    }

    private func target(_ cmd: [String: Any]) -> XCUIApplication {
        switch cmd["app"] as? String {
        case nil: return app
        case "springboard": return springboard
        case let id?: return XCUIApplication(bundleIdentifier: id)
        }
    }

    private func flatten(_ s: XCUIElementSnapshot, into out: inout [[String: Any]]) {
        let value = (s.value as? String) ?? ""
        if !s.label.isEmpty || !s.identifier.isEmpty || !value.isEmpty {
            out.append([
                "t": s.elementType.rawValue, "l": s.label, "i": s.identifier, "v": value, "e": s.isEnabled,
                "f": [Int(s.frame.minX), Int(s.frame.minY), Int(s.frame.width), Int(s.frame.height)],
            ])
        }
        s.children.forEach { flatten($0, into: &out) }
    }

    private func handle(_ cmd: [String: Any]) -> [String: Any] {
        let a = target(cmd)
        func num(_ k: String) -> Double { (cmd[k] as? NSNumber)?.doubleValue ?? 0 }
        func point(_ x: Double, _ y: Double) -> XCUICoordinate {
            a.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: x, dy: y))
        }
        switch cmd["op"] as? String {
        case "ping": return ["ok": true, "state": a.state.rawValue]
        case "launch":
            a.launchArguments = cmd["args"] as? [String] ?? []
            a.launchEnvironment = cmd["env"] as? [String: String] ?? [:]
            a.launch()
        case "activate": a.activate()
        case "terminate": a.terminate()
        case "home": XCUIDevice.shared.press(.home)
        case "tree":
            guard a.state.rawValue >= 2, let snap = try? a.snapshot() else { return ["ok": false, "error": "no snapshot", "state": a.state.rawValue] }
            var out: [[String: Any]] = []
            flatten(snap, into: &out)
            return ["ok": true, "state": a.state.rawValue, "nodes": out]
        case "tapxy": point(num("x"), num("y")).tap()
        case "press": point(num("x"), num("y")).press(forDuration: num("d"))
        case "drag":
            point(num("x"), num("y")).press(forDuration: 0.05, thenDragTo: point(num("x2"), num("y2")))
        case "type": a.typeText(cmd["text"] as? String ?? "")
        case "shot":
            return ["ok": true, "png": XCUIScreen.main.screenshot().pngRepresentation.base64EncodedString()]
        default: return ["ok": false, "error": "unknown op"]
        }
        return ["ok": true]
    }
}
