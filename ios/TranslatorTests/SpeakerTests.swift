import Testing
@testable import Translator

@MainActor
struct SpeakerTests {
    @Test func olderVoiceScanEndingLastDoesNotOverwriteTheNewerOne() async {
        let speaker = Speaker()
        var voiceless: Set<String>?
        let (gate, open) = AsyncStream<Void>.makeStream()

        // Started before the Urdu voice was installed, still running when the next one starts.
        // Detached, like the real scan: cancelling the refresh does not end it early.
        let older = speaker.refreshVoiceless(scan: {
            await Task.detached { for await _ in gate {} }.value
            return ["ur"]
        }) { voiceless = $0 }
        await speaker.refreshVoiceless(scan: { [] }) { voiceless = $0 }.value
        #expect(voiceless == [])

        open.finish()
        await older.value
        #expect(voiceless == [])
    }
}
