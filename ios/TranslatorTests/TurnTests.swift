import Testing
@testable import Translator

struct TurnTests {
    private let es = Languages.spanish
    private let ur = Languages.byCode("ur")!

    @Test func retryRequiresTheFailedTurnsOwnInput() {
        var turn = Turn(id: 7, side: .me, source: es, target: ur, done: true, error: "Failed")
        #expect(turn.canRetry(retryID: 7, user: es, coworker: ur))
        #expect(!turn.canRetry(retryID: nil, user: es, coworker: ur))
        #expect(!turn.canRetry(retryID: 8, user: es, coworker: ur))
        turn.error = nil
        #expect(!turn.canRetry(retryID: 7, user: es, coworker: ur))
    }

    @Test func retryNeverChangesDirectionOrLanguages() {
        let turn = Turn(id: 7, side: .me, source: es, target: ur, done: true, error: "Failed")
        #expect(!turn.canRetry(retryID: 7, user: Languages.english, coworker: ur))
        #expect(!turn.canRetry(retryID: 7, user: es, coworker: Languages.english))
        #expect(!turn.canRetry(retryID: 7, user: es, coworker: nil))
        let answer = Turn(id: 8, side: .coworker, source: ur, target: es, done: true, error: "Failed")
        #expect(answer.canRetry(retryID: 8, user: es, coworker: ur))
        #expect(!answer.canRetry(retryID: 8, user: ur, coworker: es))
    }
}
