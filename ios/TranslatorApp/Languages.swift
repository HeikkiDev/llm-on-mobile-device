import Foundation

/// `englishName` is what the prompts use. `scriptHint` is appended to prompts when the language has
/// more than one common script. `voiceLocale` is requested from the system voices; nil = no voice.
/// `fallbackVoice` is the code of a language whose voice reads this one's text when it has no voice of its own.
/// `spanishName` / `englishLabel` are shown in the Spanish / English UI; `englishLabel` defaults to `englishName`.
struct Language: Hashable, Identifiable, Sendable {
    let code: String
    let spanishName: String
    let englishName: String
    let nativeName: String
    let voiceLocale: String?
    let scriptHint: String?
    let fallbackVoice: String?
    let englishLabel: String

    init(_ code: String, _ spanishName: String, _ englishName: String, _ nativeName: String,
         _ voiceLocale: String?, _ scriptHint: String? = nil, fallbackVoice: String? = nil, englishUIName: String? = nil) {
        self.code = code
        self.spanishName = spanishName
        self.englishName = englishName
        self.nativeName = nativeName
        self.voiceLocale = voiceLocale
        self.scriptHint = scriptHint
        self.fallbackVoice = fallbackVoice
        self.englishLabel = englishUIName ?? englishName
    }

    var id: String { code }

    func displayName(english: Bool) -> String { english ? englishLabel : spanishName }

    /// The name in the UI language (Spanish, or English when the app runs in English).
    var uiName: String { displayName(english: Languages.englishUI) }

    /// How well a system voice tagged `voiceLanguage` (e.g. "ur-PK") fits: nil = it can't speak this
    /// language, 1 = same region, 0 = same language, other region.
    func voiceFit(_ voiceLanguage: String) -> Int? {
        guard let voiceLocale else { return nil }
        let wanted = splitTag(voiceLocale)
        let voice = splitTag(voiceLanguage)
        guard wanted.language == voice.language else { return nil }
        if wanted.region == voice.region { return 1 }
        // Punjabi India/Pakistan are different languages in practice: only the exact region counts.
        // Everything else (Arabic voices are ar-001, ar-XA…) accepts any region.
        return wanted.language == "pa" ? nil : 0
    }
}

private func splitTag(_ tag: String) -> (language: String, region: String) {
    let parts = tag.split(whereSeparator: { $0 == "-" || $0 == "_" })
    return (parts.first.map { $0.lowercased() } ?? "", parts.count > 1 ? parts[parts.count - 1].uppercased() : "")
}

enum Languages {
    static let spanish = Language("es", "Español", "Spanish", "Español", "es-ES")
    static let english = Language("en", "Inglés", "English", "English", "en-GB")

    /// The user's language follows the UI language (ES/EN button): it is spoken and typed on the user's side.
    static func user(englishUI: Bool) -> Language { englishUI ? english : spanish }

    /// The user's language right now.
    static var user: Language { user(englishUI: englishUI) }

    /// Every language the app knows, the user's two included. The picker hides the user's current one.

    static let all: [Language] = [
        Language("ur", "Urdu", "Urdu", "اردو", "ur-PK"),
        Language("pa-Arab", "Panyabí (Pakistán)", "Punjabi", "پنجابی", "pa-PK",
                 "Write Punjabi in Shahmukhi (Perso-Arabic) script, as used in Pakistan.",
                 // No pa-PK voice exists; the Urdu voice reads Shahmukhi (same script) with an Urdu accent.
                 fallbackVoice: "ur", englishUIName: "Punjabi (Pakistan)"),
        Language("pa", "Panyabí (India)", "Punjabi", "ਪੰਜਾਬੀ", "pa-IN", "Write Punjabi in Gurmukhi script.",
                 englishUIName: "Punjabi (India)"),
        Language("ps", "Pastún", "Pashto", "پښتو", "ps-AF"),
        Language("sd", "Sindi", "Sindhi", "سنڌي", "sd-PK", "Write Sindhi in Arabic script."),
        Language("hi", "Hindi", "Hindi", "हिन्दी", "hi-IN"),
        Language("bn", "Bengalí", "Bengali", "বাংলা", "bn-BD"),
        Language("ne", "Nepalí", "Nepali", "नेपाली", "ne-NP"),
        Language("fa", "Persa / Dari", "Persian", "فارسی", "fa-IR", englishUIName: "Persian / Dari"),
        Language("ar", "Árabe", "Arabic", "العربية", "ar-SA", "Use Modern Standard Arabic."),
        Language("ary", "Árabe marroquí (dariya)", "Moroccan Arabic (Darija)", "الدارجة", "ar-MA"),
        Language("wo", "Wolof", "Wolof", "Wolof", nil),
        Language("bm", "Bambara", "Bambara", "Bamanankan", nil),
        Language("ha", "Hausa", "Hausa", "Hausa", nil),
        Language("sw", "Suajili", "Swahili", "Kiswahili", "sw-KE"),
        Language("am", "Amárico", "Amharic", "አማርኛ", "am-ET"),
        Language("fr", "Francés", "French", "Français", "fr-FR"),
        english,
        Language("ro", "Rumano", "Romanian", "Română", "ro-RO"),
        Language("bg", "Búlgaro", "Bulgarian", "Български", "bg-BG"),
        Language("uk", "Ucraniano", "Ukrainian", "Українська", "uk-UA"),
        Language("ru", "Ruso", "Russian", "Русский", "ru-RU"),
        Language("pl", "Polaco", "Polish", "Polski", "pl-PL"),
        Language("pt", "Portugués", "Portuguese", "Português", "pt-PT"),
        Language("it", "Italiano", "Italian", "Italiano", "it-IT"),
        Language("de", "Alemán", "German", "Deutsch", "de-DE"),
        Language("nl", "Neerlandés", "Dutch", "Nederlands", "nl-NL"),
        Language("ca", "Catalán", "Catalan", "Català", "ca-ES"),
        Language("sq", "Albanés", "Albanian", "Shqip", "sq-AL"),
        Language("ka", "Georgiano", "Georgian", "ქართული", "ka-GE"),
        Language("tr", "Turco", "Turkish", "Türkçe", "tr-TR"),
        Language("zh", "Chino", "Chinese", "简体中文", "zh-CN", "Use Simplified Chinese characters."),
        Language("ja", "Japonés", "Japanese", "日本語", "ja-JP"),
        Language("ko", "Coreano", "Korean", "한국어", "ko-KR"),
        Language("vi", "Vietnamita", "Vietnamese", "Tiếng Việt", "vi-VN"),
        Language("th", "Tailandés", "Thai", "ไทย", "th-TH"),
        Language("id", "Indonesio", "Indonesian", "Bahasa Indonesia", "id-ID"),
        Language("tl", "Filipino (tagalo)", "Filipino", "Filipino", "fil-PH", englishUIName: "Filipino (Tagalog)"),
        spanish,
    ]

    /// Hindi for Urdu ears: iOS has no Urdu voice, but spoken Hindi and Urdu are close and the Hindi voice
    /// reads only Devanagari. Used for the voice only, never shown (SPEC §7.2).
    private static let hindiForUrdu = Language(
        "hi", "Hindi", "Hindi", "हिन्दी", "hi-IN",
        "Use everyday spoken words that Urdu speakers from Pakistan understand "
            + "(मेहरबानी, not कृपया; वक़्त, not समय; एहतियात, not सावधानी).")

    /// The language to translate into, just for the voice, when `language` has no voice of its own.
    static func standIn(for language: Language) -> Language? {
        language.code == "ur" ? hindiForUrdu : nil
    }

    static let maxRecents = 5

    static func byCode(_ code: String?) -> Language? {
        all.first { $0.code == code }
    }

    /// The app runs in English or Spanish (see UILanguage).
    static var englishUI: Bool { UILanguage.english }

    /// Alphabetical by Spanish name, accent-insensitive.
    static let alphabetical: [Language] = all.sorted { fold($0.spanishName) < fold($1.spanishName) }

    /// Alphabetical by English UI name, for the English UI.
    static let alphabeticalEnglish: [Language] = all.sorted { fold($0.englishLabel) < fold($1.englishLabel) }

    /// Partner languages: case- and accent-insensitive match on Spanish, English or native name, or exact code;
    /// sorted by the name the UI shows (`english` = English UI). The user's own language is left out.
    static func search(_ query: String, english: Bool = false) -> [Language] {
        let q = fold(query.trimmingCharacters(in: .whitespacesAndNewlines))
        let own = user(englishUI: english)
        let sorted = (english ? alphabeticalEnglish : alphabetical).filter { $0 != own }
        if q.isEmpty { return sorted }
        return sorted.filter {
            fold($0.spanishName).contains(q) || fold($0.englishLabel).contains(q) ||
                fold($0.nativeName).contains(q) || $0.code.lowercased() == q
        }
    }

    private static let relatedGroups = [
        ["ur", "hi", "pa-Arab", "pa", "sd"],
        ["ps", "fa", "ur"],
        ["ar", "ary"],
        ["ro", "it", "pt", "ca", "fr"],
        ["uk", "ru", "bg", "pl"],
    ]

    /// Languages easily confused with `language` by ear (shown first after a detection, §8.3), itself first.
    static func related(_ language: Language) -> [Language] {
        var codes = [language.code]
        for code in relatedGroups.filter({ $0.contains(language.code) }).joined() where !codes.contains(code) {
            codes.append(code)
        }
        return codes.compactMap { byCode($0) }
    }

    /// Most recent first, no duplicates, at most `maxRecents`.
    static func pushRecent(_ recents: [String], _ code: String) -> [String] {
        Array(([code] + recents.filter { $0 != code }).prefix(maxRecents))
    }

    static func decodeRecents(_ stored: String?) -> [String] {
        var codes: [String] = []
        for code in (stored ?? "").split(separator: ",").map(String.init)
        where byCode(code) != nil && !codes.contains(code) {
            codes.append(code)
        }
        return Array(codes.prefix(maxRecents))
    }

    static func encodeRecents(_ codes: [String]) -> String {
        codes.joined(separator: ",")
    }

    static func fold(_ text: String) -> String {
        text.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
    }
}

/// UI language: from the system language at first (English → English, anything else → Spanish, like the
/// string catalog), then switchable in the app. The choice is stored, and text is looked up in its .lproj.
enum UILanguage {
    static let key = "uiLanguage"
    static let systemEnglish = Bundle.main.preferredLocalizations.first == "en"

    /// "en", "es", or "" (follow the system).
    static var override: String { UserDefaults.standard.string(forKey: key) ?? "" }
    static var english: Bool { override.isEmpty ? systemEnglish : override == "en" }
    static var code: String { english ? "en" : "es" }

    // es.lproj exists only because the catalog's "EN" key has an explicit Spanish value; every other key is
    // missing there, so lookups return the key, which is the Spanish source text.
    private static let bundles: [String: Bundle] = Dictionary(uniqueKeysWithValues: ["en", "es"].map { code in
        (code, Bundle.main.path(forResource: code, ofType: "lproj").flatMap(Bundle.init(path:)) ?? .main)
    })
    static var bundle: Bundle { override.isEmpty ? .main : bundles[code] ?? .main }
}

extension Bundle {
    /// Where UI strings are looked up: `String(localized: "…", bundle: .ui)`.
    static var ui: Bundle { UILanguage.bundle }
}
