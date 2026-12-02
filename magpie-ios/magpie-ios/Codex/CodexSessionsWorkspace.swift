#if os(iOS) && canImport(MagpieShared)
import Combine
import Foundation
@preconcurrency import MagpieShared

final class CodexSessionsWorkspace: ObservableObject {
    @Published private(set) var state: CodexState?
    @Published private(set) var phoneStatus: PhoneWorkspace.Status = .unpaired

    private weak var phone: PhoneWorkspace?
    private var phoneUpdates: AnyCancellable?
    private var hostIdentity: String?
    private(set) var generation = UUID()
    private var link: CodexRelayLink?
    private(set) var controller: CodexController?
    private var observation: CodexObservation?

    init() {}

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
        phoneUpdates = phone.$session.combineLatest(phone.$status).sink { [weak self, weak phone] session, status in
            guard let self, let phone else { return }
            updatePhone(status: status, session: session, pairedHostIdentity: phone.pairedHostIdentity)
        }
    }

    private func updatePhone(status: PhoneWorkspace.Status, session: PhoneRelay?, pairedHostIdentity: String?) {
        if phoneStatus != status { phoneStatus = status }
        switch status {
        case .unpaired, .authorizationExpired:
            resetHost()
        case .connected:
            guard let session, session.hostIdentity == pairedHostIdentity else {
                disconnect(pairedHostIdentity: pairedHostIdentity)
                return
            }
            if hostIdentity != session.hostIdentity { startHost(session.hostIdentity) }
            link?.setSession(session)
        case .connecting, .disconnected:
            disconnect(pairedHostIdentity: pairedHostIdentity)
        }
    }

    private func disconnect(pairedHostIdentity: String?) {
        if hostIdentity != pairedHostIdentity {
            resetHost()
        } else {
            link?.setSession(nil)
        }
    }

    private func startHost(_ id: String) {
        resetHost()
        hostIdentity = id
        let link = CodexRelayLink(hostIdentity: id) { [weak self] connection in
            guard let session = connection as? PhoneRelay else { return }
            self?.phone?.authorizationLost(on: session)
        }
        let defaults = CodexRuntimeDefaults()
        let controller = CodexController(link: link, store: CodexPendingFileStore(hostIdentity: id), clock: defaults, ids: defaults)
        self.link = link
        self.controller = controller
        let current = generation
        observation = controller.observe(observer: CodexWorkspaceObserver { [weak self] state in
            guard let self, generation == current else { return }
            self.state = state
        })
        controller.start()
    }

    private func resetHost() {
        generation = UUID()
        observation?.cancel()
        observation = nil
        controller?.close()
        controller = nil
        link = nil
        hostIdentity = nil
        if state != nil { state = nil }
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
