import Foundation

enum IslandLanguage {
    static let preference = "islandLanguageV1"
    static let options: [(id: String, name: String)] = [
        ("en", "English"), ("zh", "简体中文"), ("fr", "Français"), ("ko", "한국어"), ("es", "Español")
    ]

    static var sharedDefaults: UserDefaults? {
        guard let group = Bundle.main.object(forInfoDictionaryKey: "NosceWidgetAppGroup") as? String,
              !group.isEmpty, !group.contains("$(") else { return nil }
        return UserDefaults(suiteName: group)
    }

    static var code: String {
        let chosen = UserDefaults.standard.string(forKey: preference)
            ?? sharedDefaults?.string(forKey: preference) ?? "system"
        return resolve(chosen, preferred: Locale.preferredLanguages)
    }

    static func resolve(_ chosen: String, preferred: [String]) -> String {
        let available = Set(options.map(\.id))
        if available.contains(chosen) { return chosen }
        return preferred.lazy.compactMap { identifier -> String? in
            let language = identifier.split(whereSeparator: { $0 == "-" || $0 == "_" }).first.map(String.init) ?? ""
            return available.contains(language) ? language : nil
        }.first ?? "en"
    }

    static var locale: Locale { locale(for: code) }

    static func locale(for choice: String) -> Locale {
        let language = resolve(choice, preferred: Locale.preferredLanguages)
        return Locale(identifier: ["en": "en_US", "zh": "zh_CN", "fr": "fr_FR", "ko": "ko_KR", "es": "es_ES"][language] ?? "en_US")
    }

    static let strings: [String: [String: String]] = {
        guard let url = Bundle.main.url(forResource: "island_strings", withExtension: "json"),
              let bytes = try? Data(contentsOf: url),
              let strings = try? JSONDecoder().decode([String: [String: String]].self, from: bytes)
        else { return [:] }
        return strings
    }()
}

struct IslandPhrase: ExpressibleByStringInterpolation {
    var pattern: String
    var arguments: [String] = []

    init(stringLiteral value: String) { pattern = value }
    init(stringInterpolation value: StringInterpolation) {
        pattern = value.pattern
        arguments = value.arguments
    }

    struct StringInterpolation: StringInterpolationProtocol {
        var pattern = ""
        var arguments: [String] = []

        init(literalCapacity: Int, interpolationCount: Int) {
            pattern.reserveCapacity(literalCapacity)
            arguments.reserveCapacity(interpolationCount)
        }

        mutating func appendLiteral(_ value: String) { pattern += value }
        mutating func appendInterpolation<T>(_ value: T) {
            pattern += "{\(arguments.count)}"
            arguments.append(String(describing: value))
        }
    }

    func render(_ template: String) -> String {
        // Replace numbered terms in a single pass so asset and server labels remain literal.
        guard !arguments.isEmpty else { return template }
        return template.components(separatedBy: "{").enumerated().map { index, part in
            guard index > 0 else { return part }
            let fields = part.split(separator: "}", maxSplits: 1, omittingEmptySubsequences: false)
            guard fields.count == 2, let argument = Int(fields[0]), arguments.indices.contains(argument)
            else { return "{" + part }
            return arguments[argument] + fields[1]
        }.joined()
    }
}

func tr(_ chinese: IslandPhrase, _ english: IslandPhrase) -> String {
    let code = IslandLanguage.code
    if code == "zh" { return chinese.render(chinese.pattern) }
    if let translation = IslandLanguage.strings[chinese.pattern]?[code] {
        return chinese.render(translation)
    }
    return english.render(english.pattern)
}
