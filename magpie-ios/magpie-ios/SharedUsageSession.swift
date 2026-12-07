#if os(iOS) && !DEBUG && !canImport(MagpieShared)
#error("Release requires MagpieShared. Build :shared:assembleMagpieSharedReleaseXCFramework from this checkout or set MAGPIE_SHARED_XCFRAMEWORK to a compatible XCFramework.")
#endif

#if os(iOS) && canImport(MagpieShared)
import Foundation
@preconcurrency import MagpieShared

final class SharedUsageSession: UsageSession {
    private let controller: UsageController
    private let closeSource: () -> Void
    private let isPaired: Bool

    init(_ credential: UsageCredential, configuration: URLSessionConfiguration = .ephemeral) {
        let transport = SharedUsageTransport(credential: credential, configuration: configuration)
        closeSource = transport.close
        isPaired = false
        let credentials = SharedUsageCredentials(credential)
        controller = UsageController(transport: transport, credentials: credentials)
        if let origin = MagpieShared.UsageOrigin.companion.parse(raw: credential.origin.address) {
            controller.connect(origin: origin)
        }
    }

    init(source: SharedPairedUsageSource, range: UsageRange, section: UsageSection) {
        closeSource = source.close
        isPaired = true
        controller = UsageController()
        controller.restoreSource(source: source, period: Self.period(for: range), tab: Self.tab(for: section))
    }

    private static func period(for range: UsageRange) -> UsagePeriod {
        switch range {
        case .today: .today
        case .week: .week
        case .month: .month
        }
    }

    private static func tab(for section: UsageSection) -> UsageTab {
        section == .overview ? .overview : .requests
    }

    // Avoid the isolated deinit crash on older Swift runtimes (Swift #88036).
    nonisolated deinit {}

    nonisolated static func parseOrigin(_ address: String) throws -> UsageOrigin {
        guard let origin = MagpieShared.UsageOrigin.companion.parse(raw: address) else {
            throw UsageConnectionError.invalidAddress
        }
        return try UsageOrigin(origin.value)
    }

    func snapshots() -> AsyncStream<UsageSnapshot> {
        let (stream, continuation) = AsyncStream.makeStream(of: UsageSnapshot.self, bufferingPolicy: .bufferingNewest(1))
        let observer = SharedUsageObserver(continuation: continuation, isPaired: isPaired)
        let observation = controller.observe(observer: observer)
        continuation.onTermination = { _ in
            Task { @MainActor in observation.cancel() }
        }
        return stream
    }

    func send(_ action: UsageAction) {
        switch action {
        case let .section(section):
            controller.openTab(tab: Self.tab(for: section))
        case let .range(range):
            controller.selectPeriod(period: Self.period(for: range))
        case .refresh:
            controller.refresh()
        case .nextPage:
            controller.loadMore()
        case .foregrounded:
            let state = controller.state
            if state.tab == .overview && state.summary.failure == .localPermission ||
                state.tab == .requests && (state.requests.failure == .localPermission || state.requests.moreFailure == .localPermission) {
                controller.retry()
            }
        }
    }

    func close() {
        closeSource()
        controller.close()
    }
}

nonisolated private final class SharedUsageObserver: NSObject, UsageObserver {
    private let continuation: AsyncStream<UsageSnapshot>.Continuation
    private let isPaired: Bool

    init(continuation: AsyncStream<UsageSnapshot>.Continuation, isPaired: Bool) {
        self.continuation = continuation
        self.isPaired = isPaired
    }

    func onState(state_ state: UsageState) {
        let range: UsageRange
        switch state.period {
        case .week: range = .week
        case .month: range = .month
        default: range = .today
        }
        continuation.yield(UsageSnapshot(range: range, overview: summary(state.summary), requests: requests(state.requests),
                                         overviewReadAt: Self.date(state.summary.readAtMs),
                                         requestsReadAt: Self.date(state.requests.readAtMs)))
    }

    /// The controller stamps a read when it accepts the result. Swift only converts it.
    static func date(_ milliseconds: KotlinLong?) -> Date? {
        milliseconds.map { Date(timeIntervalSince1970: Double($0.int64Value) / 1_000) }
    }

    private func summary(_ state: SummaryState) -> UsageLoad<UsageSummary> {
        switch state.phase {
        case .empty: return .empty
        case .error: return .failed(issue(state.failure))
        case .ready:
            guard let data = state.value else { return .failed(.invalidData) }
            let hasNoKnownPrice = data.costUsd == 0 && data.unpriced > 0 && data.unpriced >= data.calls
            return .loaded(UsageSummary(calls: Int(data.calls), errors: Int(data.errors), input: Int(data.input),
                                        output: Int(data.output), knownCost: hasNoKnownPrice ? nil : money(data.costUsd),
                                        unpriced: Int(data.unpriced)))
        default: return .loading
        }
    }

    private func requests(_ state: RequestsState) -> UsageLoad<UsageRequestList> {
        switch state.phase {
        case .empty: return .empty
        case .error: return .failed(issue(state.failure))
        case .ready:
            let next: UsageRequestList.NextPage
            if state.loadingMore { next = .loading }
            else if let failure = state.moreFailure { next = .failed(issue(failure)) }
            else { next = state.nextOffset == nil ? .finished : .available }

            let rows = state.rows.enumerated().map { index, row in
                let date = (try? Date.ISO8601FormatStyle(includingFractionalSeconds: true).parse(row.timestamp))
                    ?? (try? Date.ISO8601FormatStyle().parse(row.timestamp))
                return UsageRequestRow(id: String(index), timestamp: date, agent: row.agent, model: row.model,
                                       httpStatus: row.httpStatus?.intValue, knownCost: row.costUsd.flatMap { money($0.doubleValue) },
                                       durationMillis: row.durationMillis.flatMap { Int(exactly: $0.int64Value) },
                                       input: row.input.flatMap { Int(exactly: $0.int64Value) },
                                       output: row.output.flatMap { Int(exactly: $0.int64Value) },
                                       canceled: row.canceled, failed: row.failed)
            }
            return .loaded(.init(rows: rows, total: state.total?.intValue ?? rows.count, next: next))
        default: return .loading
        }
    }

    private func money(_ value: Double) -> Decimal? {
        Decimal(string: String(value), locale: Locale(identifier: "en_US_POSIX"))
    }

    private func issue(_ failure: UsageFailure?) -> UsageIssue {
        switch failure {
        case .restricted: .keyRestricted
        case .unauthorized, .credential: .unauthorized
        case .forbidden: .forbidden
        case .localPermission: .localNetworkDenied
        case .network: isPaired ? .pairedNetwork : .network
        case .tls: .trust
        case .redirect: .redirect
        case .invalidData: .invalidData
        case .deviceNotAuthorized: .deviceNotAuthorized
        case .usagePermissionDenied: .usagePermissionDenied
        case .usageUnavailable: .usageUnavailable
        case .invalidRequest: .invalidRequest
        case .unsupportedRequest: .unsupportedRequest
        default: .server
        }
    }
}

final class SharedPairedUsageSource: NSObject, UsageQuerySource {
    private let exchange: (String, Data) async throws -> Data
    private let isCurrent: () -> Bool
    private let onAuthorizationLost: () -> Void
    private var tasks: [UUID: Task<Void, Never>] = [:]
    private var closed = false

    init(
        exchange: @escaping (String, Data) async throws -> Data,
        isCurrent: @escaping () -> Bool,
        onAuthorizationLost: @escaping () -> Void
    ) {
        self.exchange = exchange
        self.isCurrent = isCurrent
        self.onAuthorizationLost = onAuthorizationLost
    }

    nonisolated deinit {}

    nonisolated func summary(
        period: UsagePeriod, completionHandler: @escaping (UsageQueryResult?, (any Error)?) -> Void
    ) {
        let parameter = period.parameter
        Task { @MainActor in
            send("usage.summary", fields: ["period": parameter], completionHandler: completionHandler)
        }
    }

    nonisolated func requests(
        period: UsagePeriod, offset: Int64, limit: Int32,
        completionHandler: @escaping (UsageQueryResult?, (any Error)?) -> Void
    ) {
        let parameter = period.parameter
        Task { @MainActor in
            send("usage.requests", fields: ["period": parameter, "offset": offset, "limit": limit],
                 completionHandler: completionHandler)
        }
    }

    func close() {
        closed = true
        for task in tasks.values { task.cancel() }
    }

    private func send(
        _ type: String, fields: [String: Any], completionHandler: @escaping (UsageQueryResult?, (any Error)?) -> Void
    ) {
        guard !closed, isCurrent() else {
            completionHandler(UsageQueryResult(body: "", failure: .network), nil)
            return
        }
        let id = UUID()
        tasks[id] = Task {
            defer { tasks[id] = nil }
            completionHandler(await query(type, fields: fields), nil)
        }
    }

    private func query(_ type: String, fields: [String: Any]) async -> UsageQueryResult {
        guard !closed, !Task.isCancelled, isCurrent() else { return failure(.network) }
        guard let data = try? JSONSerialization.data(withJSONObject: fields) else { return failure(.invalidRequest) }
        guard let reply = try? await exchange(type, data) else { return failure(.network) }
        guard !closed, !Task.isCancelled, isCurrent() else { return failure(.network) }
        guard let result = (try? JSONSerialization.jsonObject(with: reply)) as? [String: Any] else {
            return failure(.invalidData)
        }
        if let error = result["error"] {
            switch error as? String {
            case "device_not_authorized":
                onAuthorizationLost()
                return failure(.deviceNotAuthorized)
            case "usage_permission_denied": return failure(.usagePermissionDenied)
            case "usage_unavailable": return failure(.usageUnavailable)
            case "invalid_request": return failure(.invalidRequest)
            case "unsupported_request": return failure(.unsupportedRequest)
            default: return failure(.invalidData)
            }
        }
        guard let usage = result["usage"] as? [String: Any],
              let body = try? JSONSerialization.data(withJSONObject: usage) else { return failure(.invalidData) }
        return UsageQueryResult(body: String(decoding: body, as: UTF8.self), failure: nil)
    }

    private func failure(_ failure: UsageFailure) -> UsageQueryResult {
        UsageQueryResult(body: "", failure: failure)
    }
}

nonisolated private final class SharedUsageCredentials: NSObject, UsageCredentials {
    private let address: String
    private let key: String

    init(_ credential: UsageCredential) {
        address = credential.origin.address
        key = credential.key
    }

    func read(origin: MagpieShared.UsageOrigin, completionHandler: @escaping (String?, (any Error)?) -> Void) {
        completionHandler(origin.value == address ? key : nil, nil)
    }
}

private final class SharedUsageTransport: NSObject, UsageTransport {
    private let transport: UsageHTTPTransport
    private var tasks: [UUID: Task<Void, Never>] = [:]
    private var closed = false

    init(credential: UsageCredential, configuration: URLSessionConfiguration) {
        transport = UsageHTTPTransport(origin: credential.origin, configuration: configuration,
                                       certificateDER: credential.certificateDER)
    }

    nonisolated deinit {}

    nonisolated func get(
        request: UsageHttpRequest, completionHandler: @escaping (UsageHttpResponse?, (any Error)?) -> Void
    ) {
        let address = request.url
        let authorization = request.authorization
        Task { @MainActor in
            send(address: address, authorization: authorization, completionHandler: completionHandler)
        }
    }

    private func send(
        address: String, authorization: String, completionHandler: @escaping (UsageHttpResponse?, (any Error)?) -> Void
    ) {
        guard !closed else {
            completionHandler(UsageHttpResponse(statusCode: 0, body: "", failure: .network), nil)
            return
        }
        let id = UUID()
        tasks[id] = Task {
            defer { tasks[id] = nil }
            let reply: UsageHttpResponse
            do {
                let response = try await transport.get(url: address, authorization: authorization)
                reply = UsageHttpResponse(statusCode: Int32(response.statusCode), body: response.body, failure: nil)
            } catch {
                let failure: UsageFailure
                switch error as? UsageTransportError {
                case .tls: failure = .tls
                case .redirect: failure = .redirect
                case .invalidResponse: failure = .invalidData
                case .localPermission: failure = .localPermission
                default: failure = .network
                }
                reply = UsageHttpResponse(statusCode: 0, body: "", failure: failure)
            }
            completionHandler(reply, nil)
        }
    }

    func close() {
        closed = true
        for task in tasks.values { task.cancel() }
    }
}
#endif
