import Foundation
@testable import CashuWallet

/// Reads the app's sources and names every store they write: defaults keys,
/// secrets, iCloud keys and files. A name is followed through constants, locals,
/// helper functions and parameters to where it is spelled out.
///
/// `problems` lists what could not be named, and any storage API this type does
/// not know. Neither may be ignored: teach the scanner about them instead.
final class PersistentStoreScanner {
    private(set) var stores: Set<PersistentStore> = []
    private(set) var problems: [String] = []

    private struct Source {
        let path: String
        let text: String
        let units: [UInt16]
        var name: String { (path as NSString).lastPathComponent }
    }

    private struct Name: Hashable {
        let text: String
        var isPrefix = false
    }

    private struct Match {
        let range: Range<Int>
        let groups: [String?]
    }

    private typealias Call = (offset: Int, arguments: [String])

    private let files: [Source]
    private var following: Set<String> = []
    private var knownCalls: [String: [String: [Call]]] = [:]
    /// The innermost expression that `resolve` could not follow.
    private var unnamed: String?

    init(sources: [String: String]) {
        files = sources.sorted { $0.key < $1.key }.map { path, text in
            let code = Self.withoutComments(text)
            return Source(path: path, text: code, units: Array(code.utf16))
        }
        for file in files {
            scanDefaults(file)
            scanSecrets(file)
            scanFiles(file)
            for match in Self.matches(Self.unknownAPI, in: file) {
                problem(file, match.range.lowerBound, "unknown storage API \(Self.slice(file, match.range))")
            }
        }
    }

    // MARK: - Write sites

    private func scanDefaults(_ file: Source) {
        for (offset, arguments) in calls("set", in: file) {
            guard let key = argument("forKey", in: arguments) else { continue }
            let isCloud = value(of: receiver(before: offset, in: file), in: file, before: offset)
                .contains("NSUbiquitousKeyValueStore")
            insert(names(key, in: file, at: offset), kind: isCloud ? .cloudKey : .defaultsKey)
        }
        for (offset, arguments) in calls("@AppStorage", in: file) {
            insert(names(arguments[0], in: file, at: offset), kind: .defaultsKey)
        }
    }

    private func scanSecrets(_ file: Source) {
        for (offset, arguments) in calls("saveSecret", in: file) {
            guard let key = argument("forKey", in: arguments) else { continue }
            insert(names(key, in: file, at: offset), kind: .secret)
        }
        for match in Self.matches(#"\bSecItem(?:Add|Update)\b"#, in: file) {
            let function = Self.matches(#"\bfunc\s+(\w+)"#, in: file).last { $0.range.lowerBound < match.range.lowerBound }
            if file.name == Self.keychainFile, function?.groups[0] == "saveSecret" { continue }
            problem(file, match.range.lowerBound, "writes the Keychain past `saveSecret`")
        }
    }

    private func scanFiles(_ file: Source) {
        for (offset, arguments) in calls("appendingPathComponent", in: file) {
            let directory = receiver(before: offset, in: file)
            if directory.hasSuffix(".deletingLastPathComponent()") {
                if let suffix = Self.wholeMatch(Self.nameAndSuffix, arguments[0]) {
                    insert(names("\"\(suffix[0]!)\"", in: file, at: offset), kind: .derivedFile)
                } else {
                    insert(names(arguments[0], in: file, at: offset), kind: .file)
                }
                continue
            }
            // A mint's API, such as `v1/info`.
            if arguments[0].hasPrefix("\"v1/") { continue }
            switch place(of: directory, in: file, before: offset) {
            case .standardDirectory:
                insert(names(arguments[0], in: file, at: offset), kind: .file)
            case .insideAnother:
                continue
            case nil:
                problem(file, offset, "cannot place the file in `\(directory)`")
            }
        }
        for (offset, arguments) in calls("URL", in: file) {
            guard let path = argument("fileURLWithPath", in: arguments) else { continue }
            if let suffix = Self.wholeMatch(#"[\w.$]+\.path\s*\+\s*([\s\S]+)"#, path) {
                insert(names(suffix[0]!, in: file, at: offset), kind: .derivedFile)
            } else {
                problem(file, offset, "cannot place the file `\(path)`")
            }
        }
    }

    private enum Place { case standardDirectory, insideAnother }

    private func place(of directory: String, in file: Source, before offset: Int, depth: Int = 0) -> Place? {
        guard depth < Self.maxDepth else { return nil }
        if directory.contains("appendingPathComponent(") { return .insideAnother }
        if directory.range(of: Self.standardDirectory, options: .regularExpression) != nil { return .standardDirectory }
        if let call = Self.wholeMatch(#"(\w+)\([\s\S]*\)"#, directory), let body = functionBody(call[0]!, in: file) {
            return place(of: body, in: file, before: offset, depth: depth + 1)
        }
        if let call = Self.wholeMatch(#"(\w+)\.(\w+)\([\s\S]*\)"#, directory),
           let (source, body) = functionBody(call[1]!, of: call[0]!, in: file) {
            return place(of: body, in: source, before: source.units.count, depth: depth + 1)
        }
        let value = value(of: directory, in: file, before: offset)
        return value.isEmpty || value == directory ? nil : place(of: value, in: file, before: offset, depth: depth + 1)
    }

    private func insert(_ names: Set<Name>, kind: PersistentStore.Kind) {
        stores.formUnion(names.map { PersistentStore(kind: kind, name: $0.text, isPrefix: $0.isPrefix) })
    }

    // MARK: - Names

    private func names(_ expression: String, in file: Source, at offset: Int) -> Set<Name> {
        unnamed = nil
        if let names = resolve(expression, in: file, at: offset, depth: 0) { return names }
        problem(file, offset, "cannot name the store `\(expression)` because of `\(unnamed ?? "")`")
        return []
    }

    /// Nil when the expression does not lead to a name.
    private func resolve(_ expression: String, in file: Source, at offset: Int, depth: Int) -> Set<Name>? {
        let names = depth > Self.maxDepth ? nil : follow(expression, in: file, at: offset, depth: depth)
        if names == nil, unnamed == nil { unnamed = expression }
        return names
    }

    private func follow(_ expression: String, in file: Source, at offset: Int, depth: Int) -> Set<Name>? {
        if let literal = Self.wholeMatch(#""((?:[^"\\]|\\\([^"]*\)|\\[^(])*)""#, expression) {
            return self.literal(literal[0]!, in: file, at: offset, depth: depth)
        }
        if let constant = Self.wholeMatch(#"(?:\w+\.)*?(\w+)\.(\w+)"#, expression) {
            return member(constant[1]!, of: constant[0]!, in: file) { source, declaration in
                Self.firstMatch(#"\blet\s+\#(declaration)\b(?::\s*\w+)?\s*=\s*"#, in: source).map {
                    ($0, Self.expression(in: source, from: $0.range.upperBound))
                }
            }.flatMap { resolve($0.1, in: $0.0, at: $0.0.units.count, depth: depth + 1) }
        }
        if let call = Self.wholeMatch(#"(?:(?:\w+\.)*?(\w+)\.)?(\w+)\([\s\S]*\)"#, expression) {
            guard let owner = call[0] else {
                return functionBody(call[1]!, in: file).flatMap { resolve($0, in: file, at: offset, depth: depth + 1) }
            }
            return functionBody(call[1]!, of: owner, in: file)
                .flatMap { resolve($0.1, in: $0.0, at: $0.0.units.count, depth: depth + 1) }
        }
        if let list = Self.wholeMatch(#"\[([^\[\]]*)\]"#, expression) {
            var found: Set<Name> = []
            for element in Self.arguments(in: Array(list[0]!.utf16), from: 0) {
                guard let names = resolve(element, in: file, at: offset, depth: depth + 1) else { return nil }
                found.formUnion(names)
            }
            return found
        }
        if expression == "$0" {
            return Self.matches(#"(\[[^\[\]]*\])\.\w+\s*\{"#, in: file).last {
                $0.range.upperBound <= offset && Self.closing(file.units, from: $0.range.upperBound) >= offset
            }.flatMap { resolve($0.groups[0]!, in: file, at: offset, depth: depth + 1) }
        }
        guard Self.wholeMatch(#"\w+"#, expression) != nil else { return nil }

        let parameter = parameter(expression, in: file, before: offset)
        let local = declaration(expression, in: file, before: offset)
        if let local, parameter.map({ $0.offset < local.offset && local.offset < offset }) ?? true {
            if local.isLoop, let list = Self.firstGroups(#"^(\[[^\[\]]*\])"#, local.value)?[0] {
                return resolve(list, in: file, at: local.offset, depth: depth + 1)
            }
            // The journal puts back names that were found where they are written.
            if local.isLoop { return file.name == Self.replayFile ? [] : nil }
            return resolve(local.value, in: file, at: local.offset, depth: depth + 1)
        }
        if let parameter { return resolve(parameter, depth: depth) }
        // A member that another file of the same type declares.
        return files.lazy.compactMap { other in
            self.declaration(expression, in: other, before: 0).map { (other, $0) }
        }.first.flatMap { resolve($1.value, in: $0, at: $1.offset, depth: depth + 1) }
    }

    private func literal(_ text: String, in file: Source, at offset: Int, depth: Int) -> Set<Name>? {
        var known = ""
        var rest = Substring(text)
        while let start = rest.range(of: "\\(") {
            known += rest[..<start.lowerBound]
            let units = Array(rest[start.upperBound...].utf16)
            let end = Self.closing(units, from: 0)
            let interpolated = String(decoding: units[..<end], as: UTF16.self)
            // Without a name for this part, what is before it is still a prefix.
            let unnamedBefore = unnamed
            defer { if !known.isEmpty { unnamed = unnamedBefore } }
            let names = resolve(interpolated, in: file, at: offset, depth: depth + 1)
            let name = names?.count == 1 ? names?.first : nil
            known += name?.text ?? ""
            if name?.isPrefix != false { return known.isEmpty ? nil : [Name(text: known, isPrefix: true)] }
            rest = Substring(String(decoding: units[(end + 1)...], as: UTF16.self))
        }
        return [Name(text: known + rest)]
    }

    private struct Parameter {
        let offset: Int
        let label: String?
        let index: Int
        let defaultValue: String?
        let function: String
        let file: Source
        let isPrivate: Bool
    }

    /// A parameter gets its value from its default and from every caller.
    private func resolve(_ parameter: Parameter, depth: Int) -> Set<Name>? {
        // Calls to these are write sites, and are scanned as such.
        if ["set", "saveSecret"].contains(parameter.function) { return [] }
        // An overload that passes its own parameter on leads back here.
        let id = "\(parameter.file.path):\(parameter.offset):\(parameter.index)"
        guard following.insert(id).inserted else { return [] }
        defer { following.remove(id) }
        var found: Set<Name> = []
        if let value = parameter.defaultValue {
            guard let names = resolve(value, in: parameter.file, at: parameter.offset, depth: depth + 1) else { return nil }
            found.formUnion(names)
        }
        for caller in parameter.isPrivate ? [parameter.file] : files {
            for (offset, arguments) in calls(parameter.function, in: caller) {
                // Without this argument the call takes the default, or another overload.
                let value = parameter.label.map { argument($0, in: arguments) }
                    ?? arguments.dropFirst(parameter.index).first.flatMap { Self.label(of: $0) == nil ? $0 : nil }
                guard let value else { continue }
                guard let names = resolve(value, in: caller, at: offset, depth: depth + 1) else { return nil }
                found.formUnion(names)
            }
        }
        return found
    }

    /// The nearest function or initializer above that takes `name`. A property
    /// wrapper is initialized without its `wrappedValue`, by its attribute.
    private func parameter(_ name: String, in file: Source, before offset: Int) -> Parameter? {
        Self.matches(#"\b(?:func\s+(\w+)|init)\s*(?:<[^>]*>)?\("#, in: file)
            .filter { $0.range.lowerBound < offset }
            .compactMap { match -> Parameter? in
                guard let function = match.groups[0] ?? initializedType(at: match.range.lowerBound, in: file) else { return nil }
                let parameters = Self.arguments(in: file.units, from: match.range.upperBound)
                    .filter { match.groups[0] != nil || Self.label(of: $0) != "wrappedValue" }
                for (index, parameter) in parameters.enumerated() {
                    guard let names = Self.firstGroups(#"^(?:(\w+)\s+)?(\w+)\s*:"#, parameter), names[1] == name else { continue }
                    let label = names[0] ?? name
                    let line = file.text.utf16.prefix(match.range.lowerBound).reversed().prefix { $0 != Self.newline }
                    return Parameter(
                        offset: match.range.lowerBound,
                        label: label == "_" ? nil : label,
                        index: index,
                        defaultValue: Self.firstGroups(#"\s=\s*([\s\S]+)$"#, parameter)?[0],
                        function: function,
                        file: file,
                        isPrivate: String(decoding: line.reversed(), as: UTF16.self).contains("private")
                    )
                }
                return nil
            }
            .last
    }

    /// The type whose initializer is declared at `offset`.
    private func initializedType(at offset: Int, in file: Source) -> String? {
        Self.matches(#"\b(?:struct|class|actor|enum)\s+(\w+)[^{};]*\{"#, in: file)
            .last { $0.range.upperBound <= offset && Self.closing(file.units, from: $0.range.upperBound) >= offset }?
            .groups[0]
    }

    // MARK: - Declarations

    private struct Declaration {
        let offset: Int
        let value: String
        let isLoop: Bool
    }

    /// The nearest value given to `name` above, or else the first one in the file.
    private func declaration(_ name: String, in file: Source, before offset: Int) -> Declaration? {
        let pattern = #"(?:(\bfor\s+[^{}\n]*?)\b\#(name)\b[^{}\n]*?\bin\b\s*)|(?<![\w.])\#(name)\b(?::\s*[\w.\[\]?]+)?\s*=(?!=)\s*"#
        let all = Self.matches(pattern, in: file)
        guard let match = all.last(where: { $0.range.lowerBound < offset }) ?? all.first else { return nil }
        let isLoop = match.groups[0] != nil
        return Declaration(
            offset: match.range.lowerBound,
            value: Self.expression(in: file, from: match.range.upperBound),
            isLoop: isLoop
        )
    }

    private func value(of name: String, in file: Source, before offset: Int) -> String {
        guard Self.wholeMatch(#"\w+"#, name) != nil else { return name }
        return declaration(name, in: file, before: offset).flatMap { $0.isLoop ? nil : $0.value } ?? ""
    }

    /// Finds `name` declared directly in type `owner`, not in a type nested in it.
    private func member(
        _ name: String,
        of owner: String,
        in file: Source,
        find: (Source, String) -> (Match, String)?
    ) -> (Source, String)? {
        if owner == "Self" || owner == "self" { return find(file, name).map { (file, $0.1) } }
        for source in files {
            for type in Self.matches(#"\b(?:enum|struct|class|extension|actor)\s+\#(owner)\b[^{\n]*\{"#, in: source) {
                let start = type.range.upperBound
                let body = Self.directMembers(of: source.units, from: start)
                let direct = String(decoding: body, as: UTF16.self)
                if let found = find(Source(path: source.path, text: direct, units: body), name) { return (source, found.1) }
            }
        }
        return nil
    }

    private func functionBody(_ name: String, in file: Source) -> String? {
        Self.firstMatch(#"\bfunc\s+\#(name)\("#, in: file).map { body(of: $0, in: file) }
    }

    private func functionBody(_ name: String, of owner: String, in file: Source) -> (Source, String)? {
        member(name, of: owner, in: file) { source, function in
            Self.firstMatch(#"\bfunc\s+\#(function)\("#, in: source).map { ($0, self.body(of: $0, in: source)) }
        }
    }

    /// What the function returns, when it is a single expression.
    private func body(of function: Match, in file: Source) -> String {
        let afterParameters = Self.closing(file.units, from: function.range.upperBound) + 1
        guard let open = file.units[afterParameters...].firstIndex(of: Self.unit("{")) else { return "" }
        let body = String(decoding: file.units[(open + 1)..<Self.closing(file.units, from: open + 1)], as: UTF16.self)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        return body.hasPrefix("return ") ? String(body.dropFirst(7)) : body
    }

    private func calls(_ function: String, in file: Source) -> [Call] {
        if let known = knownCalls[file.path]?[function] { return known }
        let calls = Self.matches(#"(?<!\w)\#(function)\("#, in: file).compactMap { match -> Call? in
            let before = String(decoding: file.units[max(0, match.range.lowerBound - 8)..<match.range.lowerBound], as: UTF16.self)
            guard before.range(of: #"\bfunc\s+$"#, options: .regularExpression) == nil else { return nil }
            let arguments = Self.arguments(in: file.units, from: match.range.upperBound)
            return arguments.isEmpty ? nil : (match.range.lowerBound, arguments)
        }
        knownCalls[file.path, default: [:]][function] = calls
        return calls
    }

    private func argument(_ label: String, in arguments: [String]) -> String? {
        arguments.first { Self.label(of: $0) == label }
            .map { String($0.drop { $0 != ":" }.dropFirst()).trimmingCharacters(in: .whitespacesAndNewlines) }
    }

    private static func label(of argument: String) -> String? { firstGroups(#"^(\w+)\s*:"#, argument)?[0] }

    /// What the member at `offset` is called on, such as `defaults` or `directory(create: false)`.
    private func receiver(before offset: Int, in file: Source) -> String {
        let units = file.units
        let isSpace = { (unit: UInt16) in unit == 0x20 || unit == 0x0A || unit == 0x09 }
        var start = offset
        while true {
            var at = start - 1
            while at >= 0, isSpace(units[at]) { at -= 1 }
            guard at >= 0, units[at] == Self.unit(".") else { break }
            at -= 1
            while at >= 0, isSpace(units[at]) || units[at] == Self.unit("?") || units[at] == Self.unit("!") { at -= 1 }
            while at >= 0, units[at] == Self.unit(")") || units[at] == Self.unit("]") {
                var depth = 0
                repeat {
                    if Self.closers.contains(units[at]) { depth += 1 }
                    if Self.openers.contains(units[at]) { depth -= 1 }
                    at -= 1
                } while depth > 0 && at >= 0
            }
            while at >= 0, Self.isWord(units[at]) { at -= 1 }
            guard at + 1 < start else { break }
            start = at + 1
        }
        return String(decoding: units[start..<offset], as: UTF16.self)
            .trimmingCharacters(in: CharacterSet(charactersIn: ". \n\t?!"))
    }

    private func problem(_ file: Source, _ offset: Int, _ what: String) {
        problems.append("\(file.path):\(file.units[..<offset].filter { $0 == Self.newline }.count + 1): \(what)")
    }

    // MARK: - Text

    private static let maxDepth = 10
    private static let keychainFile = "KeychainService.swift"
    /// Copies the journal's values back; the names come from their own write sites.
    private static let replayFile = "WalletManager+Lifecycle.swift"
    /// `"\(url.lastPathComponent).suffix"`.
    private static let nameAndSuffix = #""\\\([^()"]*\)((?:[^"\\]|\\\([^"]*\))+)""#
    private static let standardDirectory = #"\.(?:cachesDirectory|applicationSupportDirectory|documentDirectory|libraryDirectory|sharedPublicDirectory)\b"#
    private static let unknownAPI = [
        #"\bUserDefaults\(suiteName"#, #"\bcontainerURL\("#, #"@SceneStorage\b"#, #"\bModelContainer\b"#,
        #"\bNSPersistentContainer\b"#, #"\.temporaryDirectory\b"#, #"\bNSTemporaryDirectory\b"#,
        #"\bNSHomeDirectory\b"#, #"\bNSSearchPathForDirectoriesInDomains\b"#,
        #"\bURL\.(?:documents|caches|applicationSupport|library|home|temporary)Directory\b"#,
        #"\.appending\((?:path|component)"#, #"\bURLCache\("#, #"\bNSKeyedArchiver\b"#,
        #"\bset(?:Persistent|Volatile)Domain\("#, #"\bsetValuesForKeys\("#, #"\bURL\(filePath:"#,
        #"\.set(?:Value|String|Array|Dictionary|Data|Double|Bool|LongLong)\([^\n]*\bforKey:"#,
        #"\.write\(toFile:"#, #"\.createFile\("#, #"\bFileHandle\(forWriting"#, #"\bkSecAttrAccessGroup\b"#,
    ].joined(separator: "|")

    private static let newline = unit("\n")
    private static let openers = Set("([{".utf16)
    private static let closers = Set(")]}".utf16)

    private static func unit(_ character: Character) -> UInt16 { character.utf16.first! }
    private static func isWord(_ unit: UInt16) -> Bool {
        (0x30...0x39).contains(unit) || (0x41...0x5A).contains(unit) || (0x61...0x7A).contains(unit) || unit == 0x5F
    }

    private static func slice(_ file: Source, _ range: Range<Int>) -> String {
        String(decoding: file.units[range], as: UTF16.self)
    }

    private static var expressions: [String: NSRegularExpression] = [:]
    private static func regex(_ pattern: String) -> NSRegularExpression {
        if let known = expressions[pattern] { return known }
        let regex = try! NSRegularExpression(pattern: pattern)
        expressions[pattern] = regex
        return regex
    }

    private static func matches(_ pattern: String, in text: String) -> [Match] {
        regex(pattern).matches(in: text, range: NSRange(location: 0, length: text.utf16.count)).map { result in
            Match(
                range: result.range.location..<(result.range.location + result.range.length),
                groups: (1..<max(1, result.numberOfRanges)).map { Range(result.range(at: $0), in: text).map { String(text[$0]) } }
            )
        }
    }
    private static func matches(_ pattern: String, in file: Source) -> [Match] { matches(pattern, in: file.text) }
    private static func firstMatch(_ pattern: String, in file: Source) -> Match? { matches(pattern, in: file.text).first }
    private static func firstGroups(_ pattern: String, _ text: String) -> [String?]? { matches(pattern, in: text).first?.groups }
    private static func wholeMatch(_ pattern: String, _ text: String) -> [String?]? { firstGroups("^(?:\(pattern))$", text) }

    /// Visits units with their bracket depth until `visit` returns false.
    /// Brackets in a string do not count.
    private static func walk(_ units: [UInt16], from start: Int, visit: (Int, UInt16, Int) -> Bool) {
        var depth = 0
        var inString = false
        var index = start
        while index < units.count {
            let current = units[index]
            if current == unit("\\"), inString, index + 1 < units.count, units[index + 1] != unit("(") {
                guard visit(index, current, max(depth, 1)), visit(index + 1, units[index + 1], max(depth, 1)) else { return }
                index += 2
                continue
            }
            if current == unit("\"") { inString.toggle() }
            if !inString, closers.contains(current) { depth -= 1 }
            guard visit(index, current, inString ? max(depth, 1) : depth) else { return }
            if !inString, openers.contains(current) { depth += 1 }
            index += 1
        }
    }

    /// Index of the bracket that closes the one before `start`.
    private static func closing(_ units: [UInt16], from start: Int) -> Int {
        var end = units.count - 1
        walk(units, from: start) { index, _, depth in
            end = index
            return depth >= 0
        }
        return max(end, start)
    }

    private static func arguments(in units: [UInt16], from start: Int) -> [String] {
        var parts: [[UInt16]] = [[]]
        walk(units, from: start) { _, unit, depth in
            if depth < 0 { return false }
            if unit == Self.unit(","), depth == 0 { parts.append([]) } else { parts[parts.count - 1].append(unit) }
            return true
        }
        return parts
            .map { String(decoding: $0, as: UTF16.self).trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
    }

    /// From `start` to the end of its statement, or of the brackets it is in.
    private static func expression(in file: Source, from start: Int) -> String {
        var expression: [UInt16] = []
        walk(file.units, from: start) { index, unit, depth in
            if depth < 0 || depth == 0 && unit == Self.unit(",") { return false }
            if depth == 0, unit == newline {
                let next = file.units[index...].first { $0 != newline && $0 != 0x20 && $0 != 0x09 }
                if next != Self.unit("."), next != Self.unit("?") { return false }
            }
            expression.append(unit)
            return true
        }
        let text = String(decoding: expression, as: UTF16.self).trimmingCharacters(in: .whitespacesAndNewlines)
        return text.replacingOccurrences(of: #"^try[?!]?\s+"#, with: "", options: .regularExpression)
    }

    /// The type's body without what types nested in it declare.
    private static func directMembers(of units: [UInt16], from start: Int) -> [UInt16] {
        let end = closing(units, from: start)
        let nested = matches(#"\b(?:enum|struct|class|extension|actor)\s+\w+\b[^{\n]*\{"#, in: String(decoding: units[start..<end], as: UTF16.self))
        var body = Array(units[start..<end])
        for type in nested {
            let close = closing(body, from: type.range.upperBound)
            for index in type.range.upperBound..<close where body[index] != newline { body[index] = 0x20 }
        }
        return body
    }

    private static func withoutComments(_ text: String) -> String {
        let source = text as NSString
        var code = ""
        var end = 0
        for match in matches(#""{3}[\s\S]*?"{3}|"(?:[^"\\\n]|\\.)*"|//[^\n]*|/\*[\s\S]*?\*/"#, in: text) {
            let found = source.substring(with: NSRange(location: match.range.lowerBound, length: match.range.count))
            code += source.substring(with: NSRange(location: end, length: match.range.lowerBound - end))
            // Keep line numbers.
            code += found.hasPrefix("/") ? String(repeating: "\n", count: found.filter { $0 == "\n" }.count) : found
            end = match.range.upperBound
        }
        return code + source.substring(from: end)
    }
}
