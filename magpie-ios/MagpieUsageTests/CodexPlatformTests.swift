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
        try store(CodexTestRelay(hostIdentity: "relay-a\npublic-key-a"), directory: directory).writeRecord(pending)
        XCTAssertEqual(try directory.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup, true)

        let original = CodexTestRelay(hostIdentity: "relay-a\npublic-key-a")
        let different = CodexTestRelay(hostIdentity: "relay-a\npublic-key-b")
        let originalController = start(original, store: store(original, directory: directory))
        let differentController = start(different, store: store(different, directory: directory))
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
        let controller = start(relay, store: store(relay, directory: blockedPath))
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
        let otherDevice = CodexTestRelay(hostIdentity: "relay-a\npublic-key-a", deviceKey: "device-b")
        let listener = CodexTestListener()
        var authorizationLosses = 0
        let link = CodexRelayLink(owner: old.owner) { _ in authorizationLosses += 1 }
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
        // The same Mac authorized another device identity: the Mac files its follow-ups elsewhere.
        link.setSession(otherDevice)
        link.request(type: "codex.status", fields: "{}") { reply, _ in XCTAssertNil(reply) }
        XCTAssertTrue(otherDevice.calls.isEmpty)
    }

    func testRecordFromBeforeDeviceSlotsBlocksSendingUntilThePersonRemovesIt() async throws {
        let directory = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let relay = CodexTestRelay(hostIdentity: "relay-a\npublic-key-a")
        // Named by the Mac alone, as before this release. Which device sent it can't be told.
        let legacy = directory.appendingPathComponent(PhoneOwner.hostKey(relay.hostIdentity))
        let pending = CodexPendingSend(operationId: "operation-legacy", threadId: "thread-a", text: "earlier",
                                      createdAtMs: 1_000, phase: .sending)
        try Data(pending.encode().utf8).write(to: legacy)
        let controller = start(relay, store: store(relay, directory: directory))
        defer { controller.close() }

        await waitUntil { controller.state.recordUnreadable && controller.state.sessions.phase == .empty }
        controller.openSession(threadId: "thread-a")
        await waitUntil { controller.state.history.phase == .empty }
        controller.updateDraft(text: "follow up")
        await waitUntil { controller.state.draft == "follow up" }
        XCTAssertFalse(controller.state.canSend)
        controller.send()
        XCTAssertNil(controller.state.send)
        XCTAssertFalse(relay.calls.contains { $0.type.hasPrefix("codex.turn.") }, "The legacy record must not be checked or resent")
        XCTAssertTrue(FileManager.default.fileExists(atPath: legacy.path), "The legacy record stays until the person removes it")

        controller.discardUnreadableRecord()
        await waitUntil { !controller.state.recordUnreadable && !controller.state.recordDiscarding }
        XCTAssertFalse(FileManager.default.fileExists(atPath: legacy.path))
        await waitUntil { controller.state.canSend }
        XCTAssertFalse(relay.calls.contains { $0.type.hasPrefix("codex.turn.") })
    }

    func testSameMacWithAnotherDeviceIdentityDoesNotSeeTheOtherRecord() async throws {
        let directory = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let first = CodexTestRelay(hostIdentity: "relay-a\npublic-key-a", deviceKey: "device-a")
        let second = CodexTestRelay(hostIdentity: "relay-a\npublic-key-a", deviceKey: "device-b")
        let pending = CodexPendingSend(operationId: "operation-1234567890", threadId: "thread-a", text: "follow up",
                                      createdAtMs: 1_000, phase: .sending)
        try store(first, directory: directory).writeRecord(pending)

        let controller = start(second, store: store(second, directory: directory))
        defer { controller.close() }
        await waitUntil { controller.state.sessions.phase == .empty }
        XCTAssertNil(controller.state.send)
        XCTAssertFalse(controller.state.recordUnreadable)
        XCTAssertFalse(second.calls.contains { $0.type.hasPrefix("codex.turn.") }, "Another device's follow-up must not be checked")
        XCTAssertNotNil(try store(first, directory: directory).readRecord(), "The first device's record stays where it was")
    }

    func testOpenedThreadIsRememberedOnlyAfterTheMacReadIt() {
        func history(_ id: String?, _ phase: CodexPhase, _ failure: String? = nil) -> CodexHistoryState {
            CodexHistoryState(threadId: id, phase: phase, entries: [], nextCursor: nil, loadingEarlier: false,
                              failure: failure, earlierFailure: nil)
        }
        var opened = CodexOpenedThread()
        XCTAssertNil(opened.update(history("thread-a", .ready)), "Only a thread the person opened counts")
        opened.open("thread-a")
        XCTAssertNil(opened.update(history("thread-a", .loading)))
        XCTAssertNil(opened.update(history("thread-a", .error, "no_reply")))
        XCTAssertEqual(opened.update(history("thread-a", .empty)), .remember("thread-a"))
        XCTAssertNil(opened.update(history("thread-a", .ready)), "Remembered once per open")
        opened.open("thread-b")
        XCTAssertNil(opened.update(history("thread-a", .ready)), "A read of another thread is ignored")
        XCTAssertNil(opened.update(history("thread-b", .error, "codex_disabled")))
        XCTAssertEqual(opened.update(history("thread-b", .error, "thread_not_found")), .forget("thread-b"))
    }

    func testLastThreadSurvivesTimeoutsAndOfflineAndClearsOnNotFoundOrRevocation() async throws {
        let directory = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let memory = TestThreadMemory()
        let relay = CodexTestRelay(hostIdentity: "relay-a\npublic-key-a")
        let owner = relay.owner
        memory.rememberThread("thread-earlier", hostKey: owner.hostKey)
        var readReply: (() throws -> Data)?
        relay.reply = { type in
            if type == "codex.session.read", let readReply { return try readReply() }
            return CodexTestRelay.defaultReply(type)
        }
        let workspace = CodexSessionsWorkspace(memory: memory, makeStore: { CodexPendingFileStore(owner: $0, directory: directory) })
        workspace.apply(status: .connected, session: relay, owner: owner)
        XCTAssertEqual(workspace.lastThreadID, "thread-earlier", "Not being on the first page keeps it")
        await waitUntil { workspace.state?.sessions.phase == .empty }

        func open(_ thread: String, until phase: CodexPhase) async {
            workspace.open(threadID: thread)
            await waitUntil { workspace.state?.history.threadId == thread && workspace.state?.history.phase == phase }
        }
        await open("thread-b", until: .empty)
        XCTAssertEqual(memory.lastThread(hostKey: owner.hostKey), "thread-b")
        XCTAssertEqual(workspace.lastThreadID, "thread-b")

        readReply = { throw PhoneConnectionError.requestTimedOut }
        await open("thread-c", until: .error)
        readReply = { Data(#"{"error":"thread_not_found"}"#.utf8) }
        await open("thread-d", until: .error)
        XCTAssertEqual(memory.lastThread(hostKey: owner.hostKey), "thread-b", "Timeouts and other threads leave it")

        await open("thread-b", until: .error)
        XCTAssertNil(memory.lastThread(hostKey: owner.hostKey), "The Mac said it no longer exists")
        XCTAssertNil(workspace.lastThreadID)

        readReply = nil
        await open("thread-e", until: .empty)
        workspace.apply(status: .disconnected, session: nil, owner: owner)
        XCTAssertEqual(memory.lastThread(hostKey: owner.hostKey), "thread-e", "Going offline keeps it")
        XCTAssertEqual(workspace.lastThreadID, "thread-e")
        workspace.apply(status: .authorizationExpired, session: nil, owner: owner)
        XCTAssertNil(memory.lastThread(hostKey: owner.hostKey), "Revocation forgets it")
        XCTAssertNil(workspace.lastThreadID)
        XCTAssertNil(workspace.state)
    }

    func testAnotherDeviceIdentityOnTheSameMacStartsAFreshController() async throws {
        let directory = try temporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let first = CodexTestRelay(hostIdentity: "relay-a\npublic-key-a", deviceKey: "device-a")
        let reconnect = CodexTestRelay(hostIdentity: "relay-a\npublic-key-a", deviceKey: "device-a")
        let rebuilt = CodexTestRelay(hostIdentity: "relay-a\npublic-key-a", deviceKey: "device-b")
        let workspace = CodexSessionsWorkspace(memory: TestThreadMemory(),
                                               makeStore: { CodexPendingFileStore(owner: $0, directory: directory) })
        workspace.apply(status: .connected, session: first, owner: first.owner)
        let controller = try XCTUnwrap(workspace.controller)
        let generation = workspace.generation
        workspace.apply(status: .disconnected, session: nil, owner: first.owner)
        workspace.apply(status: .connected, session: reconnect, owner: reconnect.owner)
        XCTAssertTrue(workspace.controller === controller, "A reconnect keeps the controller")
        XCTAssertEqual(workspace.generation, generation)
        workspace.apply(status: .connected, session: rebuilt, owner: rebuilt.owner)
        XCTAssertFalse(workspace.controller === controller, "Another device identity gets its own controller")
        XCTAssertNotEqual(workspace.generation, generation)
        // A connection that does not match the saved owner is never used.
        workspace.apply(status: .connected, session: first, owner: rebuilt.owner)
        await waitUntil { workspace.state?.linked == false }
    }

    private func store(_ relay: CodexTestRelay, directory: URL) -> CodexPendingFileStore {
        CodexPendingFileStore(owner: relay.owner, directory: directory)
    }

    private func start(_ relay: CodexTestRelay, store: CodexPendingFileStore) -> CodexController {
        let link = CodexRelayLink(owner: relay.owner) { _ in XCTFail("Unexpected authorization loss") }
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
    let deviceKey: String?
    let eventSource = PassthroughSubject<Data, Never>()
    var events: AnyPublisher<Data, Never> { eventSource.eraseToAnyPublisher() }
    var calls: [Call] = []
    var reply: ((String) async throws -> Data)?
    var owner: PhoneOwner { PhoneOwner(hostIdentity: hostIdentity, deviceKey: deviceKey ?? "") }

    init(hostIdentity: String, deviceKey: String = "device-a") {
        self.hostIdentity = hostIdentity
        self.deviceKey = deviceKey
    }

    func exchange(type: String, fields: Data, timeout: TimeInterval) async throws -> Data {
        calls.append(Call(type: type, fields: String(decoding: fields, as: UTF8.self), timeout: timeout))
        if let reply { return try await reply(type) }
        return Self.defaultReply(type)
    }

    static func defaultReply(_ type: String) -> Data {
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

private final class TestThreadMemory: CodexThreadMemory {
    private var threads: [String: String] = [:]

    func lastThread(hostKey: String) -> String? { threads[hostKey] }
    func rememberThread(_ threadID: String, hostKey: String) { threads[hostKey] = threadID }
    func forgetThread(hostKey: String) { threads[hostKey] = nil }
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
