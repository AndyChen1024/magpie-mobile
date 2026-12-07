import Combine
import XCTest
@testable import magpie_ios

@MainActor
final class UsagePlatformTests: XCTestCase {
    func testOriginCanonicalizesHTTPSDefaultPortAndV1() throws {
        XCTAssertEqual(try UsageOrigin("  HTTPS://MAGPIE.local:443/v1/  ").address, "https://magpie.local")
        XCTAssertEqual(try UsageOrigin("https://192.0.2.1:3425/").address, "https://192.0.2.1:3425")
        XCTAssertEqual(try UsageOrigin("https://[2001:db8::1]:3425/v1").address, "https://[2001:db8::1]:3425")
    }

    func testOriginRejectsInsecureOrAmbiguousInputs() {
        for address in [
            "http://magpie.local", "https://", "https://user@magpie.local", "https://magpie.local:0",
            "https://magpie.local:65536", "https://magpie.local/v1?x=1", "https://magpie.local/#fragment",
            "https://magpie.local/v1/requests", "https://magpie.local/%76%31", "https://magpie.local\\name",
            "https://mag pie.local", "https://magpie.local//v1",
        ] {
            XCTAssertThrowsError(try UsageOrigin(address))
        }
    }

    func testKeychainAtomicallyReplacesOriginAndKeyAndClears() throws {
        let keychain = UsageKeychain(service: "magpie.usage.test.\(UUID())")
        defer { try? keychain.clear() }
        let initial = try UsageCredential(origin: UsageOrigin("https://first.example.test"), key: "sample-a")
        let certificate = Data([1, 2, 3])
        let replacement = try UsageCredential(origin: UsageOrigin("https://second.example.test:3425"),
                                              key: "sample-b", certificateDER: certificate)
        XCTAssertNil(try keychain.read())
        try keychain.save(initial)
        XCTAssertEqual(try keychain.read()?.origin, initial.origin)
        XCTAssertTrue(try keychain.read()?.key == initial.key)
        XCTAssertNil(try keychain.read()?.certificateDER)
        try keychain.save(replacement)
        XCTAssertEqual(try keychain.read()?.origin, replacement.origin)
        XCTAssertTrue(try keychain.read()?.key == replacement.key)
        XCTAssertEqual(try keychain.read()?.certificateDER, certificate)
        try keychain.clear()
        try keychain.clear()
        XCTAssertNil(try keychain.read())
    }

    func testEditingOriginDoesNotReuseOtherHostsCredential() throws {
        let store = TestCredentialStore()
        let workspace = UsageWorkspace(store: store, makeSession: { _ in TestUsageSession() })
        let certificate = Data([1, 2, 3])
        try store.save(UsageCredential(origin: UsageOrigin("https://first.example.test"), key: "sample-a",
                                       certificateDER: certificate))
        workspace.restoreIfNeeded()
        XCTAssertTrue(workspace.hasSavedCertificate)
        try workspace.connect(address: "https://first.example.test/v1", key: "")
        XCTAssertEqual(try store.read()?.certificateDER, certificate)
        XCTAssertThrowsError(try workspace.connect(address: "https://first.example.test:3425", key: ""))
        XCTAssertTrue(try store.read()?.key == "sample-a")
        try workspace.connect(address: "https://first.example.test:3425", key: "sample-b")
        XCTAssertFalse(workspace.hasSavedCertificate)
        XCTAssertNil(try store.read()?.certificateDER)
    }

    func testObservationIgnoresObsoleteRangeAndConnectionResults() async throws {
        let store = TestCredentialStore()
        let old = TestUsageSession()
        let current = TestUsageSession()
        let workspace = UsageWorkspace(store: store, makeSession: { $0.key == "sample-a" ? old : current })
        try workspace.connect(address: "https://magpie.example.test", key: "sample-a")
        let previous = Task { await workspace.observe() }
        old.emit(.init(range: .today, overview: .empty))
        let todayArrived = await awaitState(workspace, .empty, range: .today)
        XCTAssertTrue(todayArrived)

        workspace.select(.week)
        old.emit(.init(range: .week, overview: .failed(.keyRestricted)))
        old.emit(.init(range: .today, overview: .failed(.network)))
        let weekArrived = await awaitState(workspace, .failed(.keyRestricted), range: .week)
        XCTAssertTrue(weekArrived)

        try workspace.connect(address: "https://magpie.example.test", key: "sample-b")
        old.emit(.init(range: .today, overview: .empty))
        await previous.value
        XCTAssertEqual(workspace.snapshot.overview, .loading)
        let observation = Task { await workspace.observe() }
        defer { observation.cancel() }
        current.emit(.init(range: .today, overview: .failed(.forbidden)))
        let currentArrived = await awaitState(workspace, .failed(.forbidden), range: .today)
        XCTAssertTrue(currentArrived)
        try workspace.disconnect()
        current.emit(.init(range: .today, overview: .empty))
        await observation.value
        XCTAssertNil(workspace.origin)
        XCTAssertNil(try store.read())
        XCTAssertEqual(workspace.snapshot.overview, .loading)
    }

    func testPairedSessionReplacementDropsLateDataAndKeepsManualCredentials() async throws {
        let store = TestCredentialStore()
        let saved = try UsageCredential(origin: UsageOrigin("https://manual.example.test"), key: "manual-key")
        try store.save(saved)
        let first = TestUsageSession()
        let second = TestUsageSession()
        let manual = TestUsageSession()
        var manualStarts = 0
        let workspace = UsageWorkspace(store: store, makeSession: { _ in
            manualStarts += 1
            return manual
        })

        workspace.bindPaired(identity: ObjectIdentifier(first), isCurrent: { true }) { first }
        workspace.restoreIfNeeded()
        XCTAssertEqual(manualStarts, 0)
        let oldObservation = Task { await workspace.observe() }
        first.emit(.init(range: .today, overview: .empty))
        let firstLoaded = await awaitState(workspace, .empty, range: .today)
        XCTAssertTrue(firstLoaded)

        workspace.bindPaired(identity: ObjectIdentifier(second), isCurrent: { true }) { second }
        first.emit(.init(range: .today, overview: .failed(.usageUnavailable)))
        await oldObservation.value
        XCTAssertEqual(workspace.snapshot.overview, .loading)
        let pairedObservation = Task { await workspace.observe() }
        second.emit(.init(range: .today, overview: .failed(.usagePermissionDenied)))
        let secondLoaded = await awaitState(workspace, .failed(.usagePermissionDenied), range: .today)
        XCTAssertTrue(secondLoaded)

        workspace.bindPaired(identity: nil, isCurrent: { false }) { nil }
        second.emit(.init(range: .today, overview: .empty))
        await pairedObservation.value
        workspace.restoreIfNeeded()
        XCTAssertNil(workspace.origin)
        XCTAssertEqual(workspace.snapshot.overview, .loading)
        XCTAssertEqual(manualStarts, 0)

        workspace.activateManual()
        XCTAssertEqual(workspace.origin, saved.origin)
        XCTAssertEqual(store.saved?.key, saved.key)
        XCTAssertEqual(manualStarts, 1)
    }

    func testSessionsWithoutReadTimesNeverGetOneFromTheWorkspace() async throws {
        let store = TestCredentialStore()
        let session = TestUsageSession()
        let workspace = UsageWorkspace(store: store, makeSession: { _ in session })
        try workspace.connect(address: "https://magpie.example.test", key: "sample")
        let observation = Task { await workspace.observe() }
        defer { observation.cancel() }
        session.emit(.init(range: .today, overview: .empty, requests: .empty))
        let arrived = await awaitState(workspace, .empty, range: .today)
        XCTAssertTrue(arrived)
        XCTAssertNil(workspace.snapshot.overviewReadAt)
        XCTAssertNil(workspace.snapshot.requestsReadAt)
    }

    func testManualPageTakesTheSourceOnlyWhileOpen() throws {
        let store = TestCredentialStore()
        try store.save(UsageCredential(origin: UsageOrigin("https://manual.example.test"), key: "manual-key"))
        let paired = TestUsageSession()
        let manual = TestUsageSession()
        let workspace = UsageWorkspace(store: store, makeSession: { _ in manual })
        workspace.bindPaired(identity: ObjectIdentifier(paired), isCurrent: { true }) { paired }
        XCTAssertEqual(workspace.source, .paired)
        workspace.openManual()
        XCTAssertTrue(workspace.showsManual)
        XCTAssertEqual(workspace.source, .manual)
        XCTAssertEqual(workspace.origin?.address, "https://manual.example.test")
        workspace.closeManual()
        XCTAssertFalse(workspace.showsManual)
        // The paired root binds again; the saved gateway credential stays untouched.
        workspace.bindPaired(identity: ObjectIdentifier(paired), isCurrent: { true }) { paired }
        XCTAssertEqual(workspace.source, .paired)
        XCTAssertNil(workspace.origin)
        XCTAssertEqual(store.saved?.key, "manual-key")
    }

    func testRestoreAndForegroundKeepSessionAndUserIntent() throws {
        let store = TestCredentialStore()
        try store.save(UsageCredential(origin: UsageOrigin("https://magpie.example.test"), key: "sample"))
        let session = TestUsageSession()
        var sessionCount = 0
        let workspace = UsageWorkspace(store: store, makeSession: { _ in
            sessionCount += 1
            return session
        })
        workspace.restoreIfNeeded()
        workspace.select(.requests)
        workspace.select(.week)
        workspace.restoreIfNeeded()
        workspace.foregrounded()
        workspace.refresh()
        XCTAssertEqual(sessionCount, 1)
        XCTAssertEqual(workspace.section, .requests)
        XCTAssertEqual(workspace.range, .week)
        XCTAssertEqual(session.actions, [.section(.requests), .range(.week), .foregrounded, .refresh(.requests)])
    }

    func testHTTPTransportBindsAuthorizationToHTTPSOrigin() async throws {
        let transport = try makeTestTransport()
        let origin = try UsageOrigin("https://magpie.example.test")
        for address in ["https://other.example.test/usage", "http://magpie.example.test/usage", "https://magpie.example.test:8443/usage"] {
            do {
                _ = try await transport.get(url: address, authorization: "Bearer sample")
                XCTFail("A different origin must be rejected")
            } catch UsageTransportError.redirect {
                // Expected. The transport should reject before opening a session.
            }
        }
        let response = try await transport.get(url: origin.address + "/usage", authorization: "Bearer sample")
        XCTAssertEqual(response.statusCode, 200)
        XCTAssertEqual(response.body, "authorized")
    }

    func testHTTPTransportReportsRedirectsAndTrustFailures() async throws {
        let transport = try makeTestTransport()
        do {
            _ = try await transport.get(url: "https://magpie.example.test/redirect", authorization: "Bearer sample")
            XCTFail("A redirect response must be rejected")
        } catch UsageTransportError.redirect {}

        do {
            _ = try await transport.get(url: "https://magpie.example.test/untrusted", authorization: "Bearer sample")
            XCTFail("A trust failure must be reported")
        } catch UsageTransportError.tls {}
    }

    #if canImport(MagpieShared)
    func testPairedRequestsAppendShortPagesAndStopAtTotal() async throws {
        let workspace = UsageWorkspace(store: TestCredentialStore())
        workspace.select(.month)
        workspace.select(.requests)
        var offsets: [Int] = []
        let observation = observePaired(workspace) { type, fields in
            let query = try XCTUnwrap(JSONSerialization.jsonObject(with: fields) as? [String: Any])
            XCTAssertEqual(type, "usage.requests")
            XCTAssertEqual(query["period"] as? String, "30d")
            XCTAssertEqual(query["limit"] as? Int, 50)
            let offset = try XCTUnwrap(query["offset"] as? Int)
            offsets.append(offset)
            return try Self.page(offset: offset, total: 2, model: "model-\(offset)")
        }
        defer { observation.cancel() }

        await waitFor("First short page") {
            guard case let .loaded(list) = workspace.snapshot.requests else { return false }
            return list.total == 2 && list.rows.map(\.model) == ["model-0"] && list.next == .available
        }
        workspace.loadMore()
        workspace.loadMore()
        await waitFor("Both pages in order") {
            guard case let .loaded(list) = workspace.snapshot.requests else { return false }
            return list.total == 2 && list.rows.map(\.model) == ["model-0", "model-1"] && list.next == .finished
        }
        workspace.loadMore()
        // A refresh is a new first page, even after reaching the end.
        workspace.refresh()
        await waitFor("Refreshed first page") {
            guard case let .loaded(list) = workspace.snapshot.requests else { return false }
            return list.next == .available && list.rows.map(\.model) == ["model-0"]
        }
        XCTAssertEqual(offsets, [0, 1, 0])
    }

    func testPairedUsageRevocationDiscardsLatePageAndRegrantStartsFresh() async throws {
        let workspace = UsageWorkspace(store: TestCredentialStore())
        let inbox = PhoneRelayInbox()
        var allowUsage = true
        var model = "before-revocation"
        var lateReplyReturned = false
        var offsets: [Int] = []
        let observation = observePaired(workspace) { type, fields in
            guard allowUsage else { return Data(#"{"error":"usage_permission_denied"}"#.utf8) }
            if type == "usage.summary" {
                return Data(#"{"usage":{"calls":2,"errors":0,"input":3,"output":1,"cost":0,"unpriced":2}}"#.utf8)
            }
            XCTAssertEqual(type, "usage.requests")
            let query = try XCTUnwrap(JSONSerialization.jsonObject(with: fields) as? [String: Any])
            let offset = try XCTUnwrap(query["offset"] as? Int)
            offsets.append(offset)
            if offset == 0 { return try Self.page(offset: 0, total: 2, model: model) }
            let reply: Data = try await withCheckedThrowingContinuation {
                inbox.expect("late-page", timeout: 8, continuation: $0)
            }
            lateReplyReturned = true
            return reply
        }
        defer {
            inbox.close(CancellationError())
            observation.cancel()
        }

        await waitFor("Granted overview") {
            guard case let .loaded(summary) = workspace.snapshot.overview else { return false }
            return summary.calls == 2 && summary.input == 3 && summary.output == 1
        }
        workspace.select(.requests)
        await waitFor("Granted first page") {
            guard case let .loaded(list) = workspace.snapshot.requests else { return false }
            return list.rows.first?.model == model
        }
        workspace.loadMore()
        await waitFor("Second page in flight") { inbox.isPending("late-page") }
        allowUsage = false
        workspace.select(.overview)
        workspace.refresh()
        await waitFor("Denial clears overview and requests") {
            workspace.snapshot.overview == .failed(.usagePermissionDenied) &&
                workspace.snapshot.requests == .failed(.usagePermissionDenied)
        }

        let snapshots = workspace.$snapshot.sink { state in
            guard case let .loaded(list) = state.requests else { return }
            XCTAssertEqual(list.rows.map(\.model), ["after-regrant"], "Pre-revocation rows became visible again")
        }
        defer { snapshots.cancel() }
        try inbox.route(Self.page(offset: 1, total: 2, model: "late", id: "late-page"))
        await waitFor("Older success returned to the same source") { lateReplyReturned }
        allowUsage = true
        model = "after-regrant"
        workspace.refresh()
        await waitFor("Fresh overview unlocks requests") {
            guard case .loaded = workspace.snapshot.overview else { return false }
            return workspace.snapshot.requests == .loading
        }
        workspace.select(.requests)
        await waitFor("Only newly authorized rows are visible") {
            guard case let .loaded(list) = workspace.snapshot.requests else { return false }
            return list.rows.map(\.model) == ["after-regrant"]
        }
        XCTAssertEqual(offsets, [0, 1, 0])
    }

    func testReadTimeComesFromTheSharedControllerAndClearsOnRangeChange() async throws {
        let workspace = UsageWorkspace(store: TestCredentialStore())
        var available = true
        var calls = 0
        let observation = observePaired(workspace) { type, _ in
            XCTAssertEqual(type, "usage.summary")
            calls += 1
            return Data((available
                ? #"{"usage":{"calls":2,"errors":0,"input":3,"output":1,"cost":0,"unpriced":2}}"#
                : #"{"error":"usage_unavailable"}"#).utf8)
        }
        defer { observation.cancel() }
        let start = Date()
        // A first read shows only its loading state.
        XCTAssertNil(workspace.snapshot.overviewReadAt)
        await waitFor("Accepted overview carries its read time") {
            guard case .loaded = workspace.snapshot.overview else { return false }
            return workspace.snapshot.overviewReadAt != nil
        }
        let read = try XCTUnwrap(workspace.snapshot.overviewReadAt)
        XCTAssertGreaterThanOrEqual(read.timeIntervalSince(start), -1)
        XCTAssertLessThanOrEqual(read.timeIntervalSinceNow, 1)
        XCTAssertNil(workspace.snapshot.requestsReadAt, "Requests were not read")

        available = false
        workspace.refresh()
        await waitFor("A failed read keeps the last success") {
            workspace.snapshot.overview == .failed(.usageUnavailable)
        }
        XCTAssertEqual(workspace.snapshot.overviewReadAt, read)

        workspace.select(.week)
        XCTAssertNil(workspace.snapshot.overviewReadAt, "Another range has no read yet")
        await waitFor("The new range failed without a success") {
            workspace.snapshot.range == .week && workspace.snapshot.overview == .failed(.usageUnavailable)
        }
        XCTAssertNil(workspace.snapshot.overviewReadAt)
        XCTAssertEqual(calls, 3)
    }

    func testRequestRowsBridgeDurationTokensAndOutcome() async throws {
        let workspace = UsageWorkspace(store: TestCredentialStore())
        workspace.select(.requests)
        let observation = observePaired(workspace) { _, _ in
            let rows: [[String: Any]] = [
                ["t": "2026-11-25T10:01:05Z", "model": "served", "status": 500, "ms": 1250, "in": 40, "out": 10],
                ["t": "2026-11-25T10:00:05Z", "model": "stopped", "canceled": true],
            ]
            let usage: [String: Any] = ["offset": 0, "total": 2, "rows": rows]
            return try JSONSerialization.data(withJSONObject: ["v": 1, "type": "result", "id": "page", "usage": usage])
        }
        defer { observation.cancel() }
        await waitFor("Rows bridged") {
            guard case let .loaded(list) = workspace.snapshot.requests else { return false }
            return list.rows.count == 2
        }
        guard case let .loaded(list) = workspace.snapshot.requests else { return XCTFail("Rows missing") }
        XCTAssertEqual(list.rows[0].durationMillis, 1250)
        XCTAssertEqual(list.rows[0].input, 40)
        XCTAssertEqual(list.rows[0].output, 10)
        XCTAssertTrue(list.rows[0].failed)
        XCTAssertFalse(list.rows[0].canceled)
        XCTAssertNil(list.rows[1].durationMillis)
        XCTAssertNil(list.rows[1].input)
        XCTAssertTrue(list.rows[1].canceled)
        XCTAssertFalse(list.rows[1].failed)
        XCTAssertNotNil(workspace.snapshot.requestsReadAt)
    }

    private func observePaired(
        _ workspace: UsageWorkspace, exchange: @escaping (String, Data) async throws -> Data
    ) -> Task<Void, Never> {
        let source = SharedPairedUsageSource(exchange: exchange, isCurrent: { true }, onAuthorizationLost: {
            XCTFail("Changing the usage grant must preserve device authorization")
        })
        workspace.bindPaired(identity: ObjectIdentifier(source), isCurrent: { true }) {
            SharedUsageSession(source: source, range: workspace.range, section: workspace.section)
        }
        return Task { await workspace.observe() }
    }

    private static func page(offset: Int, total: Int, model: String, id: String = "page") throws -> Data {
        let row = ["t": "2026-11-25T10:01:05Z", "model": model]
        let usage: [String: Any] = ["offset": offset, "total": total, "rows": [row]]
        let reply: [String: Any] = ["v": 1, "type": "result", "id": id, "usage": usage]
        return try JSONSerialization.data(withJSONObject: reply)
    }

    private func waitFor(_ description: String, file: StaticString = #filePath, line: UInt = #line,
                         _ condition: () -> Bool) async {
        let deadline = ContinuousClock.now.advanced(by: .seconds(3))
        while !condition() {
            guard ContinuousClock.now < deadline else {
                XCTFail(description, file: file, line: line)
                return
            }
            try? await Task.sleep(for: .milliseconds(10))
        }
    }

    func testPairedUsagePermissionCanBeRetriedOnTheSameSession() async throws {
        let workspace = UsageWorkspace(store: TestCredentialStore())
        let connection = TestUsageSession()
        var attempts = 0
        var authorizationLost = false
        let source = SharedPairedUsageSource(exchange: { type, fields in
            let request = try XCTUnwrap(JSONSerialization.jsonObject(with: fields) as? [String: String])
            XCTAssertEqual(type, "usage.summary")
            XCTAssertEqual(request, ["period": "7d"])
            attempts += 1
            let result = attempts == 1
                ? #"{"error":"usage_permission_denied"}"#
                : #"{"usage":{"calls":0,"errors":0,"input":0,"output":0,"cost":0,"unpriced":0}}"#
            return Data(result.utf8)
        }, isCurrent: { true }, onAuthorizationLost: { authorizationLost = true })
        workspace.select(.week)
        workspace.bindPaired(identity: ObjectIdentifier(connection), isCurrent: { true }) {
            SharedUsageSession(source: source, range: workspace.range, section: workspace.section)
        }
        let observation = Task { await workspace.observe() }
        defer {
            observation.cancel()
            workspace.bindPaired(identity: nil, isCurrent: { false }) { nil }
        }
        let denied = await awaitState(workspace, .failed(.usagePermissionDenied), range: .week)
        XCTAssertTrue(denied)
        workspace.refresh()
        let retried = await awaitState(workspace, .empty, range: .week)
        XCTAssertTrue(retried)
        XCTAssertEqual(attempts, 2)
        XCTAssertFalse(authorizationLost)
    }

    func testSharedControllerReadsRestrictedOverviewAndOwnRequestsViaSwiftTransport() async throws {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [UsageTestURLProtocol.self]
        let workspace = UsageWorkspace(store: TestCredentialStore(), makeSession: {
            SharedUsageSession($0, configuration: configuration)
        }, parseOrigin: { try SharedUsageSession.parseOrigin($0) })
        try workspace.connect(address: "https://magpie.example.test/v1", key: "sample")
        let observation = Task { await workspace.observe() }
        defer {
            observation.cancel()
            try? workspace.disconnect()
        }

        let restricted = await awaitState(workspace, .failed(.keyRestricted), range: .today)
        XCTAssertTrue(restricted)
        workspace.select(.requests)
        workspace.select(.week)

        let deadline = ContinuousClock.now.advanced(by: .seconds(3))
        while ContinuousClock.now < deadline {
            if workspace.snapshot.range == .week, case let .loaded(list) = workspace.snapshot.requests {
                XCTAssertEqual(list.total, 1)
                XCTAssertEqual(list.next, .finished)
                XCTAssertEqual(list.rows.first?.agent, "Codex")
                XCTAssertEqual(list.rows.first?.httpStatus, 200)
                XCTAssertEqual(list.rows.first?.knownCost, 0)
                return
            }
            try? await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("Shared controller did not produce the restricted key's requests")
    }
    #endif

    private func makeTestTransport() throws -> UsageHTTPTransport {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [UsageTestURLProtocol.self]
        return UsageHTTPTransport(origin: try UsageOrigin("https://magpie.example.test"), configuration: configuration)
    }

    private func awaitState(
        _ workspace: UsageWorkspace, _ expected: UsageLoad<UsageSummary>, range: UsageRange
    ) async -> Bool {
        let deadline = ContinuousClock.now.advanced(by: .seconds(2))
        while ContinuousClock.now < deadline {
            if workspace.snapshot.overview == expected && workspace.snapshot.range == range { return true }
            try? await Task.sleep(for: .milliseconds(10))
        }
        return false
    }
}

private final class UsageTestURLProtocol: URLProtocol {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        guard let url = request.url else { return }
        if url.path == "/untrusted" {
            client?.urlProtocol(self, didFailWithError: URLError(.serverCertificateUntrusted))
            return
        }
        let authorized = request.value(forHTTPHeaderField: "Authorization") == "Bearer sample"
        let headers: [String: String]?
        let status: Int
        let body: String
        switch url.path {
        case "/redirect":
            headers = ["Location": "https://other.example.test/usage"]
            status = 302
            body = ""
        case "/v1/magpie/usage":
            headers = nil
            status = authorized ? 403 : 401
            body = #"{"error":{"code":"gateway_key_held"}}"#
        case "/v1/magpie/usage/requests":
            headers = nil
            let parameters = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
            let valid = Set(parameters) == Set([URLQueryItem(name: "period", value: "7d"),
                                               URLQueryItem(name: "offset", value: "0"),
                                               URLQueryItem(name: "limit", value: "50")])
            status = authorized && valid ? 200 : 400
            body = #"{"offset":0,"total":1,"rows":[{"t":"2026-11-20T15:40:00Z","agentName":"Codex","model":"sample","status":200,"priced":true,"cost":0}]}"#
        default:
            headers = nil
            status = 200
            body = authorized ? "authorized" : "missing"
        }
        guard let response = HTTPURLResponse(url: url, statusCode: status, httpVersion: "HTTP/1.1", headerFields: headers) else {
            client?.urlProtocol(self, didFailWithError: URLError(.badServerResponse))
            return
        }
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}

@MainActor
private final class TestCredentialStore: UsageCredentialStore {
    var saved: UsageCredential?
    func read() throws -> UsageCredential? { saved }
    func save(_ credential: UsageCredential) throws { saved = credential }
    func clear() throws { saved = nil }
}

@MainActor
private final class TestUsageSession: UsageSession {
    let stream = AsyncStream.makeStream(of: UsageSnapshot.self)
    var actions: [UsageAction] = []
    func snapshots() -> AsyncStream<UsageSnapshot> { stream.stream }
    func send(_ action: UsageAction) { actions.append(action) }
    func emit(_ state: UsageSnapshot) { stream.continuation.yield(state) }

    // Leave the stream open so the test can deliver a late event after disconnection.
    func close() {}
}
