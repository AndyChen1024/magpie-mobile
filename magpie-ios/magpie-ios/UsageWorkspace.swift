import Combine
import Foundation

nonisolated enum UsageRange: CaseIterable, Sendable {
    case today, week, month

    var title: String {
        switch self {
        case .today: String(localized: "Today")
        case .week: String(localized: "Last 7 Days")
        case .month: String(localized: "Last 30 Days")
        }
    }

    var days: Int {
        switch self {
        case .today: 1
        case .week: 7
        case .month: 30
        }
    }
}

nonisolated enum UsageSection: CaseIterable, Sendable {
    case overview, requests

    var title: String {
        switch self {
        case .overview: String(localized: "Overview")
        case .requests: String(localized: "Requests")
        }
    }
}

nonisolated enum UsageSource: String, CaseIterable, Sendable {
    case paired, manual

    var title: String {
        switch self {
        case .paired: String(localized: "Paired Mac")
        case .manual: String(localized: "Manual HTTPS")
        }
    }
}

nonisolated enum UsageIssue: Equatable, Sendable {
    case keyRestricted, unauthorized, forbidden, localNetworkDenied, network, trust, redirect, invalidData, server
    case pairedNetwork, deviceNotAuthorized, usagePermissionDenied, usageUnavailable, invalidRequest, unsupportedRequest

    var title: String {
        switch self {
        case .keyRestricted: String(localized: "This key can only view its own requests")
        case .unauthorized: String(localized: "Invalid gateway key")
        case .forbidden: String(localized: "Access denied by the gateway")
        case .localNetworkDenied: String(localized: "Local network access denied")
        case .network: String(localized: "Connection failed")
        case .trust: String(localized: "The host certificate could not be verified")
        case .redirect: String(localized: "The gateway redirected the request")
        case .invalidData: String(localized: "Invalid usage data")
        case .server: String(localized: "Gateway unavailable")
        case .pairedNetwork: String(localized: "Mac connection failed")
        case .deviceNotAuthorized: String(localized: "Phone authorization expired")
        case .usagePermissionDenied: String(localized: "Usage access required")
        case .usageUnavailable: String(localized: "Gateway unavailable")
        case .invalidRequest: String(localized: "Usage request rejected")
        case .unsupportedRequest: String(localized: "Paired usage unsupported")
        }
    }

    var message: String {
        switch self {
        case .keyRestricted: String(localized: "Open Requests to see records available to this key.")
        case .unauthorized: String(localized: "Check or update the gateway key in Connection Settings.")
        case .forbidden: String(localized: "Check local network sharing and the key permissions on your Mac, then try again.")
        case .localNetworkDenied: String(localized: "Allow Magpie under Local Network in Settings, then return and try again.")
        case .network: String(localized: "Make sure your device and Mac are on the same network and Magpie is running.")
        case .trust: String(localized: "Make sure your device trusts the certificate and it matches the gateway address.")
        case .redirect: String(localized: "Enter the Magpie gateway's HTTPS address in Connection Settings.")
        case .invalidData: String(localized: "Check the Magpie version on the host, then try again.")
        case .server: String(localized: "Check the Magpie gateway on your Mac, then try again.")
        case .pairedNetwork: String(localized: "Could not load usage over the Mac connection. Check that the Mac is online and try again.")
        case .deviceNotAuthorized: String(localized: "This phone is no longer authorized. Open Connect Phone to pair with the Mac again.")
        case .usagePermissionDenied: String(localized: "On your Mac, open Connect Phone in Magpie and approve usage access for this phone, then retry here.")
        case .usageUnavailable: String(localized: "Usage is unavailable on the paired Mac. Check the Magpie gateway on the Mac and retry.")
        case .invalidRequest: String(localized: "The Mac rejected this usage request.")
        case .unsupportedRequest: String(localized: "This Mac does not support usage over the phone connection. Update Magpie on your Mac or choose Manual HTTPS.")
        }
    }
}

nonisolated struct UsageSummary: Equatable, Sendable {
    let calls: Int
    let errors: Int
    let input: Int
    let output: Int
    let knownCost: Decimal?
    let unpriced: Int
}

nonisolated struct UsageRequestRow: Identifiable, Equatable, Sendable {
    /// Position in the current result only. Never sent back to a host.
    let id: String
    let timestamp: Date?
    let agent: String?
    let model: String?
    let httpStatus: Int?
    let knownCost: Decimal?
    var durationMillis: Int? = nil
    var input: Int? = nil
    var output: Int? = nil
    var canceled = false
    var failed = false
}

nonisolated struct UsageRequestList: Equatable, Sendable {
    let rows: [UsageRequestRow]
    let total: Int
    let next: NextPage

    nonisolated enum NextPage: Equatable, Sendable {
        case available, loading, failed(UsageIssue), finished
    }
}

nonisolated enum UsageLoad<Value: Equatable & Sendable>: Equatable, Sendable {
    case loading, loaded(Value), empty, failed(UsageIssue)
}

nonisolated struct UsageSnapshot: Equatable, Sendable {
    let range: UsageRange
    var overview: UsageLoad<UsageSummary> = .loading
    var requests: UsageLoad<UsageRequestList> = .loading
    /// When the session last accepted an overview for this source and range. Set by the
    /// session that read it, never by the page. Kept while a later read loads or fails.
    var overviewReadAt: Date? = nil
    /// When the session last accepted a page of requests. See `overviewReadAt`.
    var requestsReadAt: Date? = nil
}

nonisolated enum UsageAction: Equatable, Sendable {
    case section(UsageSection)
    case range(UsageRange)
    case refresh(UsageSection)
    case nextPage
    case foregrounded
}

/// Presentation boundary. The shared session owns request identity, decoding and pagination.
protocol UsageSession: AnyObject {
    /// Start observing by replaying the latest state. Cancel iteration to unsubscribe.
    func snapshots() -> AsyncStream<UsageSnapshot>
    func send(_ action: UsageAction)
    func close()
}

final class UsageWorkspace: ObservableObject {
    typealias SessionFactory = @MainActor (UsageCredential) -> any UsageSession
    typealias OriginParser = @MainActor (String) throws -> UsageOrigin

    @Published private(set) var origin: UsageOrigin?
    @Published private(set) var hasSavedCertificate = false
    @Published private(set) var range = UsageRange.today
    @Published private(set) var section = UsageSection.overview
    @Published private(set) var snapshot = UsageSnapshot(range: .today)
    @Published private(set) var observationID = UUID()
    @Published private(set) var storageIssue: UsageConnectionError?
    /// True while the manual HTTPS page is open. The paired root leaves the source alone meanwhile.
    @Published private(set) var showsManual = false

    let isFixture: Bool
    var canConnect: Bool { makeSession != nil }

    private let store: any UsageCredentialStore
    private let makeSession: SessionFactory?
    private let parseOrigin: OriginParser
    private var session: (any UsageSession)?
    private(set) var source = UsageSource.manual
    private(set) var pairedIdentity: ObjectIdentifier?
    private var isPairedSessionCurrent: (() -> Bool)?
    private var hasRestored = false

    init(
        store: any UsageCredentialStore = UsageKeychain(),
        makeSession: SessionFactory? = nil,
        parseOrigin: @escaping OriginParser = UsageOrigin.init,
        isFixture: Bool = false
    ) {
        self.store = store
        self.makeSession = makeSession
        self.parseOrigin = parseOrigin
        self.isFixture = isFixture
    }

    // Avoid the isolated deinit crash on older Swift runtimes (Swift #88036).
    nonisolated deinit {}

    /// The manual HTTPS page opened. It reads only the saved gateway, never the paired Mac.
    func openManual() {
        showsManual = true
        activateManual()
    }

    /// The manual HTTPS page closed. The paired root binds its Mac again.
    func closeManual() {
        showsManual = false
    }

    func activateManual() {
        if source != .manual {
            source = .manual
            pairedIdentity = nil
            isPairedSessionCurrent = nil
            replaceSession(resetSelection: false) { nil }
        }
        restoreIfNeeded()
    }

    func bindPaired(
        identity: ObjectIdentifier?,
        isCurrent: @escaping () -> Bool,
        makeSession: () -> (any UsageSession)?
    ) {
        guard source != .paired || pairedIdentity != identity else { return }
        source = .paired
        pairedIdentity = identity
        isPairedSessionCurrent = isCurrent
        hasRestored = false
        storageIssue = nil
        replaceSession(resetSelection: false) { identity == nil ? nil : makeSession() }
    }

    func restoreIfNeeded() {
        guard source == .manual, !hasRestored, let makeSession else { return }
        hasRestored = true
        storageIssue = nil
        do {
            if let credential = try store.read() {
                replaceSession(origin: credential.origin, hasCertificate: credential.certificateDER != nil,
                               resetSelection: false) {
                    let restored = makeSession(credential)
                    if range != .today { restored.send(.range(range)) }
                    if section != .overview { restored.send(.section(section)) }
                    return restored
                }
            }
        } catch {
            storageIssue = .secureStorage
        }
    }

    func retryRestore() {
        hasRestored = false
        restoreIfNeeded()
    }

    func connect(address: String, key: String, certificate: GatewayCertificate? = nil,
                 keepSavedCertificate: Bool = true) throws {
        let candidate = try parseOrigin(address)
        guard let makeSession else { throw UsageConnectionError.unavailable }
        let saved: UsageCredential?
        if key.isEmpty {
            saved = try store.read()
        } else {
            saved = keepSavedCertificate ? try? store.read() : nil
        }
        let sameOrigin = saved?.origin == candidate ? saved : nil
        let selectedKey = key.isEmpty ? sameOrigin?.key ?? "" : key
        let certificateDER = certificate?.der ?? (keepSavedCertificate ? sameOrigin?.certificateDER : nil)
        let credential = try UsageCredential(origin: candidate, key: selectedKey, certificateDER: certificateDER)
        try store.save(credential)
        hasRestored = true
        storageIssue = nil
        begin(credential, makeSession: makeSession)
    }

    func disconnect() throws {
        try store.clear()
        hasRestored = true
        storageIssue = nil
        replaceSession { nil }
    }

    func observe() async {
        guard let session else { return }
        let id = observationID
        for await state in session.snapshots() {
            guard !Task.isCancelled, id == observationID, isPairedSessionCurrent?() != false else { return }
            if state.range == range { snapshot = state }
        }
    }

    func select(_ section: UsageSection) {
        guard self.section != section else { return }
        self.section = section
        session?.send(.section(section))
    }

    func select(_ range: UsageRange) {
        guard self.range != range else { return }
        self.range = range
        snapshot = UsageSnapshot(range: range)
        session?.send(.range(range))
    }

    func refresh() {
        session?.send(.refresh(section))
    }

    func loadMore() {
        session?.send(.nextPage)
    }

    func foregrounded() {
        session?.send(.foregrounded)
    }

    private func begin(_ credential: UsageCredential, makeSession: SessionFactory) {
        replaceSession(origin: credential.origin, hasCertificate: credential.certificateDER != nil) {
            makeSession(credential)
        }
    }

    private func replaceSession(
        origin: UsageOrigin? = nil, hasCertificate: Bool = false, resetSelection: Bool = true,
        makeSession: () -> (any UsageSession)?
    ) {
        session?.close()
        self.origin = origin
        hasSavedCertificate = hasCertificate
        if resetSelection {
            range = .today
            section = .overview
        }
        snapshot = UsageSnapshot(range: range)
        session = makeSession()
        observationID = UUID()
    }
}
