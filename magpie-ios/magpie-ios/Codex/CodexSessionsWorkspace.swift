#if os(iOS) && canImport(MagpieShared)
import Combine
import Foundation
@preconcurrency import MagpieShared

/// Keeps one Codex controller per paired Mac and device identity.
///
/// A reconnect to the same owner keeps the controller and swaps its connection. Another Mac,
/// another device identity, unpairing or revocation close it and drop its state.
final class CodexSessionsWorkspace: ObservableObject {
    @Published private(set) var state: CodexState?
    @Published private(set) var phoneStatus: PhoneWorkspace.Status = .restoring
    /// The thread the person last opened on the current Mac.
    @Published private(set) var lastThreadID: String?

    /// A thread is open. Its own header and composer replace the global bars.
    var showsThread: Bool { state?.history.threadId != nil }

    private weak var phone: PhoneWorkspace?
    private var phoneUpdates: AnyCancellable?
    private let memory: CodexThreadMemory
    private let makeStore: (PhoneOwner) -> any CodexPendingStore
    private(set) var owner: PhoneOwner?
    private(set) var generation = UUID()
    private var link: CodexRelayLink?
    private(set) var controller: CodexController?
    private var observation: CodexObservation?
    private var opened = CodexOpenedThread()

    init(memory: CodexThreadMemory = WorkbenchPreferences(),
         makeStore: @escaping (PhoneOwner) -> any CodexPendingStore = { CodexPendingFileStore(owner: $0) }) {
        self.memory = memory
        self.makeStore = makeStore
    }

    nonisolated deinit {
        // Kotlin's close detaches its link on the main dispatcher.
        Task { @MainActor [controller, observation] in
            observation?.cancel()
            controller?.close()
        }
    }

    func bindPhone(_ phone: PhoneWorkspace) {
        guard self.phone !== phone else { return }
        phoneUpdates = nil
        resetHost()
        self.phone = phone
        phoneUpdates = phone.$session.combineLatest(phone.$status, phone.$owner).sink { [weak self] session, status, owner in
            self?.apply(status: status, session: session, owner: owner)
        }
    }

    /// Opens a thread because the person asked to. Only such an open is remembered.
    func open(threadID: String) {
        opened.open(threadID)
        controller?.openSession(threadId: threadID)
    }

    /// Applies one phone update. `owner` is the saved pairing, also when revoked.
    func apply(status: PhoneWorkspace.Status, session: (any CodexRelayConnection)?, owner: PhoneOwner?) {
        if phoneStatus != status { phoneStatus = status }
        switch status {
        case .restoring:
            // Nothing is known yet, so nothing is started or forgotten.
            break
        case .unpaired:
            resetHost()
        case .authorizationExpired:
            // The Mac revoked this device, so the thread it pointed to is no longer this phone's.
            if let owner { memory.forgetThread(hostKey: owner.hostKey) }
            resetHost()
        case .connected:
            guard let owner, let session, session.hostIdentity == owner.hostIdentity, session.deviceKey == owner.deviceKey else {
                disconnect(owner: owner)
                return
            }
            if self.owner != owner { startHost(owner) }
            link?.setSession(session)
        case .connecting, .disconnected:
            disconnect(owner: owner)
        }
    }

    private func disconnect(owner: PhoneOwner?) {
        if self.owner != owner {
            resetHost()
        } else {
            link?.setSession(nil)
        }
    }

    private func startHost(_ owner: PhoneOwner) {
        resetHost()
        self.owner = owner
        lastThreadID = memory.lastThread(hostKey: owner.hostKey)
        let link = CodexRelayLink(owner: owner) { [weak self] connection in
            guard let session = connection as? PhoneRelay else { return }
            self?.phone?.authorizationLost(on: session)
        }
        let defaults = CodexRuntimeDefaults()
        let controller = CodexController(link: link, store: makeStore(owner), clock: defaults, ids: defaults)
        self.link = link
        self.controller = controller
        let current = generation
        observation = controller.observe(observer: CodexWorkspaceObserver { [weak self] state in
            guard let self, generation == current else { return }
            self.state = state
            track(state.history)
        })
        controller.start()
    }

    private func track(_ history: CodexHistoryState) {
        guard let owner, let change = opened.update(history) else { return }
        switch change {
        case let .remember(threadID):
            memory.rememberThread(threadID, hostKey: owner.hostKey)
            lastThreadID = threadID
        case let .forget(threadID):
            guard memory.lastThread(hostKey: owner.hostKey) == threadID else { return }
            memory.forgetThread(hostKey: owner.hostKey)
            lastThreadID = nil
        }
    }

    private func resetHost() {
        generation = UUID()
        observation?.cancel()
        observation = nil
        controller?.close()
        controller = nil
        link = nil
        owner = nil
        opened = CodexOpenedThread()
        if lastThreadID != nil { lastThreadID = nil }
        if state != nil { state = nil }
    }
}

/// Decides when a thread the person opened becomes the one to continue, or stops being it.
///
/// Only a read of that thread that the Mac answered with its history, or a valid empty one,
/// remembers it. Only the Mac saying the thread no longer exists forgets it. Timeouts, going
/// offline or a thread missing from the first list page change nothing.
struct CodexOpenedThread {
    enum Change: Equatable {
        case remember(String)
        case forget(String)
    }

    private var threadID: String?
    private var settled = false

    mutating func open(_ threadID: String) {
        self.threadID = threadID
        settled = false
    }

    mutating func update(_ history: CodexHistoryState) -> Change? {
        guard !settled, let threadID, history.threadId == threadID else { return nil }
        switch history.phase {
        case .ready, .empty:
            settled = true
            return .remember(threadID)
        case .error where history.failure == "thread_not_found":
            settled = true
            return .forget(threadID)
        default:
            return nil
        }
    }
}

private final class CodexWorkspaceObserver: NSObject, CodexObserver {
    private let publish: (CodexState) -> Void

    init(publish: @escaping (CodexState) -> Void) { self.publish = publish }

    nonisolated func onState(state: CodexState) {
        // The shared flow collects on Dispatchers.Main.immediate.
        MainActor.assumeIsolated { publish(state) }
    }
}

nonisolated private final class CodexRuntimeDefaults: NSObject, CodexClock, CodexOperationIds {
    func nowMs() -> Int64 { Int64(Date().timeIntervalSince1970 * 1_000) }
    func next() -> String { UUID().uuidString }
}
#endif
