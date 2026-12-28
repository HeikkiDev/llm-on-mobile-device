import Testing
@testable import Translator

struct ModelDownloaderTests {
    @Test func localNameCarriesThePinnedRevision() {
        let revision = Model.url.pathComponents.drop { $0 != "resolve" }.dropFirst().first ?? ""
        #expect(Model.file == "gemma-4-E2B-it-\(revision.prefix(7)).litertlm")
    }

    @Test func filesOfAnotherModelVersionAreOld() {
        #expect(isOldModelFile("gemma-4-E2B-it.litertlm"))
        #expect(isOldModelFile("gemma-4-E2B-it.litertlm.part"))
        #expect(isOldModelFile("gemma-4-E2B-it.litertlm_1794435144_2588147712.xnnpack_cache"))
        #expect(isOldModelFile("model.resume"))
    }

    @Test func filesOfThisModelAndOthersAreKept() {
        #expect(!isOldModelFile(Model.file))
        #expect(!isOldModelFile(Model.file + ".part"))
        #expect(!isOldModelFile(Model.file + ".resume"))
        #expect(!isOldModelFile(Model.file + "_1798482370_2481831936_mldrift_weight_cache.bin"))
        #expect(!isOldModelFile("dev.heikki.translator"))
    }
}
