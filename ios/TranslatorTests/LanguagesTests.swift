import Foundation
import Testing
@testable import Translator

struct LanguagesTests {
    @Test func entriesAreCompleteAndUnique() {
        #expect(Set(Languages.all.map(\.code)).count == Languages.all.count)
        #expect(Languages.all.contains(Languages.spanish) && Languages.all.contains(Languages.english))
        for language in Languages.all {
            #expect(!language.spanishName.isEmpty && !language.englishName.isEmpty, "\(language.code)")
            #expect(!language.nativeName.isEmpty, "\(language.code)")
        }
        #expect(Languages.all.first?.code == "ur")
    }

    @Test func searchMatchesSpanishEnglishNativeAndCode() {
        #expect(Languages.search(" pastun ").map(\.code) == ["ps"])
        #expect(Languages.search("PASHTO").map(\.code) == ["ps"])
        #expect(Languages.search("اردو").map(\.code) == ["ur"])
        #expect(Languages.search("pa-arab").map(\.code) == ["pa-Arab"])
        // The user's own language (the UI language) is never offered as the coworker's.
        #expect(Languages.search("") == Languages.alphabetical.filter { $0 != Languages.spanish })
        #expect(Languages.search("ingles").contains(Languages.english))
        #expect(Languages.search("xyz").isEmpty)
    }

    @Test func englishUINamesAreUniqueAndSorted() {
        #expect(Set(Languages.all.map(\.englishLabel)).count == Languages.all.count)
        #expect(Set(Languages.all.map(\.spanishName)).count == Languages.all.count)
        #expect(Languages.byCode("pa-Arab")!.displayName(english: true) == "Punjabi (Pakistan)")
        #expect(Languages.byCode("pa-Arab")!.displayName(english: false) == "Panyabí (Pakistán)")
        // The prompt name stays the plain English name the model knows (SPEC §6).
        #expect(Languages.byCode("pa-Arab")!.englishName == "Punjabi")
        #expect(Languages.search("", english: true) == Languages.alphabeticalEnglish.filter { $0 != Languages.english })
        #expect(Languages.search("spanish", english: true).map(\.code) == ["es"])
        #expect(Languages.search("", english: true).first?.englishLabel == "Albanian")
        #expect(Languages.search("punjabi", english: true).map(\.code) == ["pa", "pa-Arab"])
    }

    @Test func recentsAreDedupedCappedAndMostRecentFirst() {
        var recents: [String] = []
        for code in ["ur", "hi", "ar", "ro", "en", "fr", "hi"] { recents = Languages.pushRecent(recents, code) }
        #expect(recents == ["hi", "fr", "en", "ro", "ar"])
        #expect(Languages.decodeRecents(Languages.encodeRecents(recents)) == recents)
        #expect(Languages.decodeRecents("ur,bogus,ur,") == ["ur"])
        #expect(Languages.decodeRecents(nil).isEmpty)
    }

    @Test func relatedPutsLanguageFirst() {
        #expect(Languages.related(Languages.byCode("hi")!).map(\.code) == ["hi", "ur", "pa-Arab", "pa", "sd"])
        #expect(Languages.related(Languages.byCode("en")!).map(\.code) == ["en"])
    }

    @Test func onlyPunjabiPakistanFallsBackToUrduVoice() {
        #expect(Languages.byCode("pa-Arab")!.fallbackVoice == "ur")
        let others = Languages.all.filter { $0.code != "pa-Arab" }
        #expect(others.allSatisfy { $0.fallbackVoice == nil })
    }

    @Test func onlyUrduHasAStandInForTheVoice() {
        let hindi = Languages.standIn(for: Languages.byCode("ur")!)
        #expect(hindi?.voiceLocale == "hi-IN" && hindi?.englishName == "Hindi")
        #expect(hindi?.scriptHint?.contains("Urdu speakers") == true)
        #expect(Languages.all.filter { Languages.standIn(for: $0) != nil }.map(\.code) == ["ur"])
        // Only for the voice: Hindi itself keeps its plain prompt.
        #expect(Languages.byCode("hi")!.scriptHint == nil)
    }

    @Test func voiceFitPrefersSameRegion() {
        let urdu = Languages.byCode("ur")!
        #expect(urdu.voiceFit("ur-PK") == 1)
        #expect(urdu.voiceFit("ur-IN") == 0)
        #expect(urdu.voiceFit("hi-IN") == nil)
        #expect(Languages.spanish.voiceFit("es-ES") == 1)
        #expect(Languages.spanish.voiceFit("es-MX") == 0)
        // Both Punjabi entries share "pa": only the matching region (script) counts.
        #expect(Languages.byCode("pa")!.voiceFit("pa-IN") == 1)
        #expect(Languages.byCode("pa")!.voiceFit("pa-PK") == nil)
        #expect(Languages.byCode("pa-Arab")!.voiceFit("pa-PK") == 1)
        #expect(Languages.byCode("pa-Arab")!.voiceFit("pa-IN") == nil)
        // Arabic voices are ar-001 (iOS): any Arabic voice fits, the exact region fits best.
        for code in ["ar", "ary"] {
            let arabic = Languages.byCode(code)!
            #expect(arabic.voiceFit("ar-001") == 0)
            #expect(arabic.voiceFit("ar-XA") == 0)
            #expect(arabic.voiceFit("ar") == 0)
            #expect(arabic.voiceFit("es-ES") == nil)
        }
        #expect(Languages.byCode("ar")!.voiceFit("ar-SA") == 1)
        #expect(Languages.byCode("ary")!.voiceFit("ar-MA") == 1)
    }

    @Test func userLanguageFollowsUILanguage() {
        #expect(Languages.user(englishUI: false) == Languages.spanish)
        #expect(Languages.user(englishUI: true) == Languages.english)
    }
}
