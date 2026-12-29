import Foundation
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

    private static let paused = "tmp/CFNetworkDownload_a1B2c3.tmp"
    private static let others = ["support/other.txt", "caches/other.txt", "tmp/other.txt", "tmp/folder/other.txt"]

    /// Runs the launch cleanup on a new folder with these files and returns the ones left.
    private func left(after files: [String]) throws -> Set<String> {
        let fm = FileManager.default
        let root = fm.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? fm.removeItem(at: root) }
        for file in files {
            let url = root.appending(path: file)
            try fm.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try Data("x".utf8).write(to: url)
        }
        deleteLeftovers(support: root.appending(path: "support"), caches: root.appending(path: "caches"),
                        tmp: root.appending(path: "tmp"))
        return Set(files.filter { fm.fileExists(atPath: root.appending(path: $0).path) })
    }

    @Test func updateDeletesOnlyTheOldModelsFiles() throws {
        let old = ["support/gemma-4-E2B-it.litertlm", "caches/gemma-4-E2B-it.litertlm_1_2.xnnpack_cache",
                   "caches/model.resume", Self.paused]
        #expect(try left(after: old + Self.others) == Set(Self.others))
    }

    @Test func normalLaunchKeepsTheModelAndOtherFiles() throws {
        let files = ["support/" + Model.file, "caches/" + Model.file + "_1_2.xnnpack_cache"] + Self.others
        #expect(try left(after: files) == Set(files))
    }

    @Test func pausedDownloadIsKeptWithItsResumeData() throws {
        let files = ["caches/" + Model.file + ".resume", Self.paused] + Self.others
        #expect(try left(after: files) == Set(files))
    }
}
