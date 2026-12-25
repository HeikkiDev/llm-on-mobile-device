import Foundation
import Testing
@testable import Translator

struct AudioRecorderTests {
    private func feed(_ gate: inout SpeechGate, rms: Double, ms: Int) {
        for _ in 0..<(ms / frameMs) { gate.accept(rms) }
    }

    private func samples(_ gate: SpeechGate) -> [Int16] { [Int16](repeating: 0, count: gate.frames * frameSamples) }

    @Test func longPauseWhileHoldingKeepsBothParts() {
        var gate = SpeechGate()
        feed(&gate, rms: 50, ms: 600)
        feed(&gate, rms: 3000, ms: 2000)
        feed(&gate, rms: 50, ms: 5000)
        feed(&gate, rms: 3000, ms: 1000)
        let keptMs = gate.keptRange(totalSamples: gate.frames * frameSamples).count * 1000 / audioSampleRate
        #expect((8000...8600).contains(keptMs), "kept \(keptMs) ms")
    }

    @Test func keepsSpeechPlusPaddingOnly() {
        var gate = SpeechGate()
        feed(&gate, rms: 50, ms: 3000)
        feed(&gate, rms: 3000, ms: 1500)
        feed(&gate, rms: 50, ms: 2500)
        let range = gate.keptRange(totalSamples: gate.frames * frameSamples)
        let keptMs = range.count * 1000 / audioSampleRate
        #expect((1500...2200).contains(keptMs), "kept \(keptMs) ms")
        #expect(range.lowerBound >= (3000 - 400) * audioSampleRate / 1000)
    }

    @Test func quickTapIsTooShortButLongerQuietHoldKeepsAudio() {
        var gate = SpeechGate()
        feed(&gate, rms: 50, ms: 100 + releaseTailMs)
        #expect(gate.recording(from: samples(gate)) == .tooShort)
        feed(&gate, rms: 50, ms: 700)
        // A quiet speaker may stay under the VAD threshold: the audio is sent anyway.
        guard case .speech(_, let durationMs, let heardSpeech) = gate.recording(from: samples(gate)) else {
            Issue.record("expected speech")
            return
        }
        #expect(durationMs == gate.frames * frameMs)
        #expect(!heardSpeech)
    }

    @Test func oneShortWordIsNotTooShort() {
        var gate = SpeechGate()
        feed(&gate, rms: 50, ms: 90)
        feed(&gate, rms: 3000, ms: 240)
        feed(&gate, rms: 50, ms: releaseTailMs)
        guard case .speech(_, _, heardSpeech: true) = gate.recording(from: samples(gate)) else {
            Issue.record("expected speech")
            return
        }
    }

    @Test func wavHeaderIsPcm16Mono16k() {
        let bytes = [UInt8](wav((0..<10).map { Int16($0) }[...]))
        func int32(_ at: Int) -> Int { Int(bytes[at]) | Int(bytes[at + 1]) << 8 | Int(bytes[at + 2]) << 16 | Int(bytes[at + 3]) << 24 }
        func int16(_ at: Int) -> Int { Int(bytes[at]) | Int(bytes[at + 1]) << 8 }
        func ascii(_ at: Int, _ count: Int) -> String { String(decoding: bytes[at..<at + count], as: UTF8.self) }
        #expect(bytes.count == 44 + 20)
        #expect(ascii(0, 4) == "RIFF")
        #expect(int32(4) == 36 + 20)
        #expect(ascii(8, 8) == "WAVEfmt ")
        #expect(int32(16) == 16)
        #expect(int16(20) == 1) // PCM
        #expect(int16(22) == 1) // mono
        #expect(int32(24) == audioSampleRate)
        #expect(int32(28) == audioSampleRate * 2)
        #expect(int16(34) == 16)
        #expect(ascii(36, 4) == "data")
        #expect(int32(40) == 20)
        #expect(int16(44 + 18) == 9)
    }

    @Test func wavKeepsOnlyTheSignedSamplesInsideTheTrimmedRange() {
        let samples: [Int16] = [123, .min, -1, 0, .max, 123]
        let bytes = [UInt8](wav(samples[1...4]))
        #expect(bytes.count == 52)
        #expect(Array(bytes.dropFirst(44)) == [0, 128, 255, 255, 0, 0, 255, 127])
        #expect(wav(samples[..<0]).count == 44)
    }

    @Test func rmsOfConstantSignal() {
        #expect(abs(rms([Int16](repeating: 1000, count: frameSamples)[...]) - 1000) < 0.001)
        #expect(rms([Int16]()[...]) == 0)
    }
}
