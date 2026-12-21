import AVFAudio
import Testing
@testable import Translator

@MainActor
struct SpeakerTests {
    @Test func olderVoiceScanEndingLastDoesNotOverwriteTheNewerOne() async {
        let speaker = Speaker()
        var voiceless: Set<String>?
        let (gate, open) = AsyncStream<Void>.makeStream()

        // Started before the Urdu voice was installed, still running when the next one starts.
        let older = speaker.refreshVoiceless(scan: {
            await waitFor(gate)
            return ["ur"]
        }) { voiceless = $0 }
        await speaker.refreshVoiceless(scan: { [] }) { voiceless = $0 }.value
        #expect(voiceless == [])

        open.finish()
        await older.value
        #expect(voiceless == [])
    }

    @Test func speakWaitsForASlowVoiceLookupWithoutBlocking() async {
        let speaker = Speaker()
        var done = 0
        let (gate, open) = AsyncStream<Void>.makeStream()

        let lookup = speaker.speak("hola", language: Languages.spanish, rate: 1, findVoice: { _ in await slowNoVoice(gate) }) { done += 1 }
        #expect(done == 0) // speak returned although the lookup has not ended

        open.finish()
        await lookup.value
        #expect(done == 1) // no voice: the caller is told, and shows the screen instead
    }

    @Test func stoppingDuringTheVoiceLookupDropsTheSpeech() async {
        let speaker = Speaker()
        var done = 0
        let (gate, open) = AsyncStream<Void>.makeStream()

        let lookup = speaker.speak("hola", language: Languages.spanish, rate: 1, findVoice: { _ in await slowNoVoice(gate) }) { done += 1 }
        speaker.stop()
        open.finish()
        await lookup.value
        #expect(done == 0)
    }

    @Test func olderVoiceLookupEndingLastDoesNotSpeakOverTheNewerOne() async {
        let speaker = Speaker()
        var done: [String] = []
        let (gate, open) = AsyncStream<Void>.makeStream()

        let older = speaker.speak("uno", language: Languages.spanish, rate: 1, findVoice: { _ in await slowNoVoice(gate) }) { done.append("older") }
        await speaker.speak("dos", language: Languages.spanish, rate: 1, findVoice: { _ in nil }) { done.append("newer") }.value
        open.finish()
        await older.value
        #expect(done == ["newer"])
    }

    @Test func standInTextIsNotAskedForWithoutAVoiceForIt() async {
        let speaker = Speaker()
        var asked = false, done = 0
        let standIn = Speaker.StandIn(language: Languages.byCode("hi")!) { asked = true; return "नमस्ते" }

        await speaker.speak("سلام", language: Languages.byCode("ur")!, rate: 1, standIn: standIn, findVoice: { _ in nil }) { done += 1 }.value
        #expect(!asked && done == 1)
    }

    @Test func unusableStandInTextShowsTheScreenInstead() async {
        let speaker = Speaker()
        var done = 0
        let standIn = Speaker.StandIn(language: Languages.byCode("hi")!) { nil }

        await speaker.speak("سلام", language: Languages.byCode("ur")!, rate: 1, standIn: standIn, findVoice: hindiVoiceOnly) { done += 1 }.value
        #expect(done == 1)
    }

    @Test func stoppingWhileTheStandInTextIsWrittenDropsTheSpeech() async {
        let speaker = Speaker()
        var done = 0
        let (gate, open) = AsyncStream<Void>.makeStream()
        let (started, start) = AsyncStream<Void>.makeStream()
        let standIn = Speaker.StandIn(language: Languages.byCode("hi")!) {
            start.finish()
            await waitFor(gate)
            return nil
        }

        let speech = speaker.speak("سلام", language: Languages.byCode("ur")!, rate: 1, standIn: standIn, findVoice: hindiVoiceOnly) { done += 1 }
        await waitFor(started)
        speaker.stop()
        open.finish()
        await speech.value
        #expect(done == 0)
    }
}

/// A stand-in for an installed Hindi voice; the tests never speak with it.
private let hindiVoiceOnly: @Sendable (Language) async -> AVSpeechSynthesisVoice? = { $0.code == "hi" ? AVSpeechSynthesisVoice() : nil }

/// Ends when `gate` finishes. Detached, like the real voice reads: cancelling the caller does not end it early.
private func waitFor(_ gate: AsyncStream<Void>) async {
    await Task.detached { for await _ in gate {} }.value
}

private func slowNoVoice(_ gate: AsyncStream<Void>) async -> AVSpeechSynthesisVoice? {
    await waitFor(gate)
    return nil
}
