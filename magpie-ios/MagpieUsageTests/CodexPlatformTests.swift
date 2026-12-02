#if os(iOS) && canImport(MagpieShared)
import Combine
import Foundation
import XCTest
@preconcurrency import MagpieShared
@testable import magpie_ios

@MainActor
final class CodexPlatformTests: XCTestCase {
    func testRestartChecksOnlyTheOriginalHostsPendingOperation() async throws {
        let directory = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let pending = CodexPendingSend(operationId: "operation-1234567890", threadId: "thread-a", text: "follow up",
                                      createdAtMs: 1_000, phase: .sending)
        try CodexPendingFileStore(hostIdentity: "relay-a\npublic-key-a", directory: directory).writeRecord(pending)
        XCTAssertEqual(try directory.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup, true)

        let original = CodexTestRelay(hostIdentity: "relay-a\npublic-key-a")
        let different = CodexTestRelay(hostIdentity: "relay-a\npublic-key-b")
        let originalController = start(original, store: CodexPendingFileStore(hostIdentity: original.hostIdentity, directory: directory))
        let differentController = start(different, store: CodexPendingFileStore(hostIdentity: different.hostIdentity, directory: directory))
        defer { originalController.close(); differentController.close() }

        await waitUntil {
            originalController.state.send?.phase == .notDelivered && differentController.state.sessions.phase == .empty
        }
        let checks = original.calls.filter { $0.type == "codex.turn.get" }
        XCTAssertEqual(checks.count, 1)
        XCTAssertTrue(checks.first?.fields.contains(pending.operationId) == true)
        XCTAssertEqual(checks.first?.timeout, 60)
        XCTAssertFalse(original.calls.contains { $0.type == "codex.turn.send" })
        XCTAssertFalse(different.calls.contains { $0.type.hasPrefix("codex.turn.") })
        XCTAssertNil(differentController.state.send)
    }

    func testStorageFailureStopsTheControllerBeforeWritingToTheRelay() async throws {
        let directory = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let blockedPath = directory.appendingPathComponent("store")
        let relay = CodexTestRelay(hostIdentity: "relay-a\npublic-key-a")
        let controller = start(relay, store: CodexPendingFileStore(hostIdentity: relay.hostIdentity, directory: blockedPath))
        defer { controller.close() }
        await waitUntil { controller.state.sessions.phase == .empty }
        controller.openSession(threadId: "thread-a")
        await waitUntil { controller.state.history.phase == .empty }
        controller.updateDraft(text: "follow up")
        await waitUntil { controller.state.canSend }
        XCTAssertFalse(controller.state.storageFailed)
        try Data().write(to: blockedPath)
        controller.send()
        await waitUntil { controller.state.storageFailed && controller.state.send == nil && controller.state.draft == "follow up" }
        XCTAssertFalse(relay.calls.contains { $0.type == "codex.turn.send" })
    }

    func testReplacedRelayFinishesItsExchangeOnceAndIgnoresStaleEventsAndAuthorization() async {
        let old = CodexTestRelay(hostIdentity: "relay-a\npublic-key-a")
        let replacement = CodexTestRelay(hostIdentity: "relay-a\npublic-key-a")
        let foreign = CodexTestRelay(hostIdentity: "relay-a\npublic-key-b")
        let listener = CodexTestListener()
        var authorizationLosses = 0
        let link = CodexRelayLink(hostIdentity: old.hostIdentity) { _ in authorizationLosses += 1 }
        let attachment = link.attach(listener: listener)
        defer { attachment.detach() }
        var lateReply: CheckedContinuation<Data, any Error>?
        old.reply = { _ in try await withCheckedThrowingContinuation { lateReply = $0 } }
        link.setSession(old)
        var completions: [String?] = []
        link.request(type: "codex.turn.send", fields: "{}") { reply, _ in completions.append(reply) }
        await waitUntil { lateReply != nil }
        XCTAssertEqual(old.calls.first?.timeout, 30)
        link.setSession(replacement)
        XCTAssertEqual(completions, [nil])
        XCTAssertEqual(listener.availability, [false, true, false, true])
        old.eventSource.send(Data("old".utf8))
        replacement.eventSource.send(Data("new".utf8))
        lateReply?.resume(returning: Data(#"{"error":"device_not_authorized"}"#.utf8))
        replacement.reply = { _ in throw PhoneConnectionError.requestTooLarge }
        var currentReply: String?
        link.request(type: "codex.status", fields: "{}") { reply, _ in currentReply = reply }
        await waitUntil { currentReply != nil }
        XCTAssertEqual(currentReply, #"{"error":"request_too_large"}"#)
        XCTAssertEqual(replacement.calls.first?.timeout, 10)
        XCTAssertEqual(completions, [nil])
        XCTAssertEqual(listener.events, ["new"])
        XCTAssertEqual(authorizationLosses, 0)
        link.setSession(foreign)
        link.request(type: "codex.status", fields: "{}") { reply, _ in XCTAssertNil(reply) }
        XCTAssertTrue(foreign.calls.isEmpty)
    }

    private func start(_ relay: CodexTestRelay, store: CodexPendingFileStore) -> CodexController {
        let link = CodexRelayLink(hostIdentity: relay.hostIdentity) { _ in XCTFail("Unexpected authorization loss") }
        let defaults = CodexTestDefaults()
        let controller = CodexController(link: link, store: store, clock: defaults, ids: defaults)
        controller.start()
        link.setSession(relay)
        return controller
    }

    private func temporaryDirectory() throws -> URL {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: false)
        return directory
    }

    private func waitUntil(_ predicate: () -> Bool, file: StaticString = #filePath, line: UInt = #line) async {
        let deadline = ContinuousClock.now.advanced(by: .seconds(2))
        while !predicate(), ContinuousClock.now < deadline {
            try? await Task.sleep(for: .milliseconds(10))
        }
        XCTAssertTrue(predicate(), "Timed out waiting for Codex state", file: file, line: line)
    }
}

@MainActor
private final class CodexTestRelay: CodexRelayConnection {
    struct Call {
        let type: String
        let fields: String
        let timeout: TimeInterval
    }

    let hostIdentity: String
    let eventSource = PassthroughSubject<Data, Never>()
    var events: AnyPublisher<Data, Never> { eventSource.eraseToAnyPublisher() }
    var calls: [Call] = []
    var reply: ((String) async throws -> Data)?

    init(hostIdentity: String) { self.hostIdentity = hostIdentity }

    func exchange(type: String, fields: Data, timeout: TimeInterval) async throws -> Data {
        calls.append(Call(type: type, fields: String(decoding: fields, as: UTF8.self), timeout: timeout))
        if let reply { return try await reply(type) }
        let body: String = switch type {
        case "codex.status": #"{"protocol":1,"enabled":true,"readOnly":true,"approvals":"declined","maxPromptBytes":4000}"#
        case "codex.sessions.list": #"{"sessions":[]}"#
        case "codex.session.read": #"{"entries":[]}"#
        case "codex.turn.get": #"{"error":"unknown_operation"}"#
        default: #"{"error":"unsupported_request"}"#
        }
        return Data(body.utf8)
    }
}

private final class CodexTestListener: NSObject, CodexLinkListener {
    private(set) var availability: [Bool] = []
    private(set) var events: [String] = []

    func onAvailable(available: Bool) { availability.append(available) }
    func onEvent(event: String) { events.append(event) }
}

private final class CodexTestDefaults: NSObject, CodexClock, CodexOperationIds {
    func nowMs() -> Int64 { 2_000 }
    func next() -> String { "operation-1234567890" }
}
#endif
