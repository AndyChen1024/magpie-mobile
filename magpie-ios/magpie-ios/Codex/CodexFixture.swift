#if DEBUG && os(iOS) && canImport(MagpieShared)
import Combine
import Foundation
@preconcurrency import MagpieShared

/// Debug builds only. Launch with `MAGPIE_CODEX_FIXTURE=1` to open Sessions on a scripted Mac.
///
/// The scripted Mac sits under the real relay link, shared controller and SwiftUI pages. It keeps
/// its follow-up record and remembered thread in memory. The phone shows it as a sample Mac and
/// never reads the Keychain or opens a relay, so a fixture run cannot reach the person's own Mac.
/// Markers in a follow-up choose the outcome: `[lost]` runs it but loses the reply and the first check.
@MainActor
enum CodexFixture {
    static var isEnabled: Bool { ProcessInfo.processInfo.environment["MAGPIE_CODEX_FIXTURE"] == "1" }

    static let relay = CodexFixtureRelay()
    static var owner: PhoneOwner {
        PhoneOwner(hostIdentity: relay.hostIdentity, deviceKey: relay.deviceKey ?? "")
    }

    static func workspace() -> CodexSessionsWorkspace {
        CodexSessionsWorkspace(memory: CodexFixtureMemory(), makeStore: { _ in CodexFixtureStore() })
    }
}

/// A Mac that answers phone protocol 1 from memory. Two sessions share a title in different projects.
@MainActor
final class CodexFixtureRelay: ObservableObject, CodexRelayConnection {
    private struct Entry {
        let id: String
        let kind: String
        let text: String
        var operationId: String?
    }

    private struct Thread {
        let id: String
        let title: String
        let cwd: String
        let updatedAt: Int
        var turns: [[Entry]]
    }

    private struct Operation {
        let threadId: String
        var lostChecks: Int
    }

    nonisolated static let trail = "fixture-thread-trail"
    nonisolated static let tide = "fixture-thread-tide"
    nonisolated static let export = "fixture-thread-export"

    let hostIdentity = "fixture-relay\nfixture-mac-key"
    let deviceKey: String? = "fixture-device"
    /// Every `codex.turn.send` the phone wrote, so a test can see nothing was sent twice.
    @Published private(set) var sends = 0
    private let eventSource = PassthroughSubject<Data, Never>()
    var events: AnyPublisher<Data, Never> { eventSource.eraseToAnyPublisher() }
    private var threads: [Thread]
    private var operations: [String: Operation] = [:]

    init(now: Date = Date()) {
        let seconds = Int(now.timeIntervalSince1970)
        threads = [
            Thread(id: Self.trail, title: "Plan offline sync", cwd: "/Users/fixture/trail-notes", updatedAt: seconds - 600, turns: [[
                Entry(id: "u1", kind: "user", text: "Fixture: how does the month cache update?"),
                Entry(id: "a1", kind: "assistant", text: "Fixture: each month is cached on its own and read locally first."),
            ]]),
            Thread(id: Self.tide, title: "Plan offline sync", cwd: "/Users/fixture/tide-calendar", updatedAt: seconds - 3_600, turns: [[
                Entry(id: "u1", kind: "user", text: "Fixture: can a tide record recover offline?"),
                Entry(id: "a1", kind: "assistant", text: "Fixture: yes, it is replayed from the local queue."),
            ]]),
            Thread(id: Self.export, title: "Check export edges", cwd: "/Users/fixture/trail-notes", updatedAt: seconds - 90_000, turns: [[
                Entry(id: "u1", kind: "user", text: "Fixture: list the export edge cases."),
                Entry(id: "a1", kind: "assistant", text: "Fixture: empty tracks and tracks over one day."),
            ]]),
        ]
    }

    func exchange(type: String, fields: Data, timeout: TimeInterval) async throws -> Data {
        try await Task.sleep(for: .milliseconds(60))
        let request = (try? JSONSerialization.jsonObject(with: fields)) as? [String: Any] ?? [:]
        let reply: [String: Any]
        switch type {
        case "codex.status":
            reply = ["protocol": 1, "enabled": true, "readOnly": true, "approvals": "declined", "maxPromptBytes": 4000]
        case "codex.sessions.list":
            reply = ["sessions": threads.map { ["id": $0.id, "title": $0.title, "cwd": $0.cwd, "updatedAt": $0.updatedAt, "busy": false] }]
        case "codex.session.read":
            reply = history(request["threadId"] as? String)
        case "codex.turn.send":
            reply = try send(request)
        case "codex.turn.get":
            reply = try get(request)
        default:
            reply = ["error": "unsupported_request"]
        }
        return try JSONSerialization.data(withJSONObject: reply)
    }

    /// Newest piece first, all on one page.
    private func history(_ threadId: String?) -> [String: Any] {
        guard let thread = threads.first(where: { $0.id == threadId }) else { return ["error": "thread_not_found"] }
        var pieces: [[String: Any]] = []
        for (turn, entries) in thread.turns.enumerated() {
            for entry in entries {
                var piece: [String: Any] = ["id": entry.id, "turn": "turn-\(turn + 1)", "kind": entry.kind,
                                            "text": entry.text, "part": 0, "parts": 1]
                if let operationId = entry.operationId { piece["op"] = operationId }
                pieces.append(piece)
            }
        }
        return ["threadId": thread.id, "entries": Array(pieces.reversed())]
    }

    private func send(_ request: [String: Any]) throws -> [String: Any] {
        guard let id = request["operationId"] as? String, let text = request["text"] as? String,
              let threadId = request["threadId"] as? String else { return ["error": "invalid_request"] }
        guard let index = threads.firstIndex(where: { $0.id == threadId }) else { return ["error": "thread_not_found"] }
        sends += 1
        if operations[id] != nil { return describe(id, threadId: threadId, duplicate: true) }
        let lost = text.contains("[lost]")
        operations[id] = Operation(threadId: threadId, lostChecks: lost ? 1 : 0)
        let turn = threads[index].turns.count + 1
        threads[index].turns.append([
            Entry(id: "u\(turn)", kind: "user", text: text, operationId: id),
            Entry(id: "a\(turn)", kind: "assistant", text: "Fixture reply to: \(text)"),
        ])
        // The Mac ran it, but its reply never reaches the phone.
        if lost { throw PhoneConnectionError.requestTimedOut }
        return describe(id, threadId: threadId, duplicate: false)
    }

    private func get(_ request: [String: Any]) throws -> [String: Any] {
        guard let id = request["operationId"] as? String, var operation = operations[id] else {
            return ["error": "unknown_operation"]
        }
        if operation.lostChecks > 0 {
            operation.lostChecks -= 1
            operations[id] = operation
            throw PhoneConnectionError.requestTimedOut
        }
        return describe(id, threadId: operation.threadId, duplicate: false)
    }

    private func describe(_ id: String, threadId: String, duplicate: Bool) -> [String: Any] {
        ["operationId": id, "threadId": threadId, "state": "completed", "lastSeq": 0, "epoch": "fixture",
         "replay": "complete", "duplicate": duplicate]
    }
}

/// The fixture's follow-up record lives only as long as the process.
final class CodexFixtureStore: NSObject, CodexPendingStore {
    private var pending: CodexPendingSend?

    nonisolated func load(completionHandler: @escaping (CodexPendingSend?, (any Error)?) -> Void) {
        MainActor.assumeIsolated { completionHandler(pending, nil) }
    }

    nonisolated func save(pending: CodexPendingSend, completionHandler: @escaping ((any Error)?) -> Void) {
        MainActor.assumeIsolated {
            self.pending = pending
            completionHandler(nil)
        }
    }

    nonisolated func clear(completionHandler: @escaping ((any Error)?) -> Void) {
        MainActor.assumeIsolated {
            pending = nil
            completionHandler(nil)
        }
    }
}

/// The fixture remembers its last thread in memory, never in the person's preferences.
final class CodexFixtureMemory: CodexThreadMemory {
    private var threads: [String: String] = [:]
    func lastThread(hostKey: String) -> String? { threads[hostKey] }
    func rememberThread(_ threadID: String, hostKey: String) { threads[hostKey] = threadID }
    func forgetThread(hostKey: String) { threads[hostKey] = nil }
}
#endif
