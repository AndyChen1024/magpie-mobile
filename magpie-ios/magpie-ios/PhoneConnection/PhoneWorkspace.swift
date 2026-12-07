#if os(iOS)
import Combine
import CryptoKit
import Foundation
import UIKit

@MainActor
final class PhoneWorkspace: ObservableObject {
    enum Status: Equatable {
        /// The saved pairing has not been read yet. Nothing about the Mac is known.
        case restoring
        case unpaired, connecting, connected, disconnected, authorizationExpired
    }

    /// Starts as `.restoring` so a cold start never shows "not paired" before the Keychain answers.
    @Published private(set) var status: Status = .restoring
    @Published private(set) var host: PhoneHostReceipt? {
        didSet { if let host { lastHostName = host.displayName } }
    }
    @Published private(set) var failure: PhoneConnectionError?
    @Published private(set) var isReading = false
    @Published private(set) var session: PhoneRelay?
    @Published private(set) var isScanning = false
    /// The saved pairing's Mac and device identity, also while offline or after the Mac revoked it.
    @Published private(set) var owner: PhoneOwner?
    /// The name the current Mac last verified. Only a label while it is offline.
    @Published private(set) var lastHostName: String?
    /// A pairing the person started that finished with a verified Mac and is not answered yet.
    @Published private(set) var pairingCompletion: PairingCompletion?

    var pairedHostIdentity: String? { identity?.requiresPairing == false ? identity?.offer?.hostIdentity : nil }
    /// The owner while the Mac still authorizes this device.
    var pairedOwner: PhoneOwner? { identity?.requiresPairing == false ? owner : nil }
    var canScan: Bool { !isScanning && (status == .unpaired || status == .authorizationExpired || status == .disconnected) }

    private let store: PhoneIdentityStore
    private var identity: PhoneIdentityStore.Identity? {
        didSet { updateOwner() }
    }
    private var completions = PairingCompletionGate() {
        didSet { if pairingCompletion != completions.completion { pairingCompletion = completions.completion } }
    }
    private var relay: PhoneRelay?
    private var operation: Task<Void, Never>?
    private var retry: Task<Void, Never>?
    private var monitor: Task<Void, Never>?
    private var attempt = UUID()
    private var retrySeconds: UInt64 = 1
    private var active = false
    private var closeConnectingSocket: (() -> Void)?
    /// The saved pairing was read at least once.
    private var restored = false
    /// Debug fixtures only: shows a scripted Mac and never reads the Keychain or opens a relay.
    private(set) var isScripted = false

    init(store: PhoneIdentityStore = .init()) {
        self.store = store
    }

    // Avoid the back-deployed isolated deinitializer on older iOS runtimes.
    nonisolated deinit {
        operation?.cancel()
        retry?.cancel()
        monitor?.cancel()
    }

    func foregrounded() {
        guard !active, !isScripted else { return }
        active = true
        do {
            if identity == nil { identity = try store.read() }
            restored = true
            if identity?.offer == nil {
                status = .unpaired
            } else if identity?.requiresPairing == true {
                status = .authorizationExpired
            } else if let offer = identity?.offer {
                if isScanning {
                    status = .disconnected
                } else {
                    connect(to: offer)
                }
            }
        } catch {
            // Read again on the next foreground. Until then the phone can't use its pairing.
            status = .unpaired
            failure = .secureStorage
        }
    }

    func backgrounded() {
        guard !isScripted else { return }
        active = false
        stopConnection()
        guard restored else { return }
        if identity?.requiresPairing == true {
            status = .authorizationExpired
        } else {
            status = identity?.offer == nil ? .unpaired : .disconnected
        }
    }

    func beginScan() -> Bool {
        guard canScan, !isScripted else { return false }
        isScanning = true
        stopConnection()
        return true
    }

    func finishScan(_ link: String?) {
        guard isScanning else { return }
        isScanning = false
        if let link, active {
            pair(using: link)
        } else {
            restoreSavedConnection()
        }
    }

    func pair(using link: String) {
        guard canScan, !isScripted else { return }
        completions.clear()
        do {
            let pairing = try PhonePairingLink(link)
            if identity == nil { identity = try store.read() }
            if identity == nil {
                // Reuse the first key if the Mac grants authorization but the reply is lost.
                let newIdentity = PhoneIdentityStore.Identity()
                try store.save(newIdentity)
                identity = newIdentity
            }
            connect(to: pairing.offer, ticket: pairing.ticket)
        } catch {
            failure = error as? PhoneConnectionError ?? .secureStorage
            restoreSavedConnection()
        }
    }

    func reconnect() {
        guard !isScanning, status == .disconnected, let offer = identity?.offer, pairedHostIdentity != nil else { return }
        connect(to: offer)
    }

    /// Answers a finished pairing. Re-rendering never shows a consumed one again.
    func consumePairingCompletion(_ id: UUID) {
        completions.consume(id)
    }

    func authorizationLost(on session: PhoneRelay) {
        guard self.session === session else { return }
        markAuthorizationExpired()
    }

    func readHost() {
        guard status == .connected, operation == nil, let session else { return }
        isReading = true
        let current = attempt
        operation = Task { [weak self] in
            guard let self else { return }
            do {
                let receipt = try await session.readHost()
                guard current == attempt else { return }
                try validateHost(receipt)
                host = receipt
                failure = nil
            } catch {
                guard current == attempt else { return }
                switch error as? PhoneConnectionError {
                case .notAuthorized:
                    authorizationLost(on: session)
                    return
                case .requestTimedOut:
                    failure = .requestTimedOut
                default:
                    handleDisconnect(error)
                    return
                }
            }
            operation = nil
            isReading = false
        }
    }

    private func connect(to offer: PhoneOffer, ticket: String? = nil, automatic: Bool = false) {
        stopConnection()
        if !automatic {
            status = .connecting
            failure = nil
            retrySeconds = 1
        }
        let current = attempt
        operation = Task { [weak self] in
            guard let self else { return }
            do {
                try Task.checkCancellation()
                guard var candidate = identity else { throw PhoneConnectionError.secureStorage }
                if ticket != nil, let saved = candidate.offer,
                   saved.serverId != offer.serverId || (try? saved.macKey()) != (try? offer.macKey()) {
                    candidate = PhoneIdentityStore.Identity()
                }
                let next = try await PhoneRelay.connect(to: offer) { close in
                    self.closeConnectingSocket = close
                }
                guard current == attempt else { next.close(); return }
                closeConnectingSocket = nil
                relay = next
                try await next.authorize(identity: candidate.signingKey(), ticket: ticket,
                                         label: UIDevice.current.userInterfaceIdiom == .pad ? "iPad" : "iPhone")
                guard current == attempt else { return }
                let receipt = try await next.readHost()
                guard current == attempt else { return }
                guard !next.isClosed else { throw PhoneConnectionError.unreachable }
                try validateHost(receipt)
                if ticket != nil {
                    candidate.offer = offer
                    candidate.requiresPairing = false
                    try store.save(candidate)
                    identity = candidate
                }
                host = receipt
                status = .connected
                failure = nil
                retrySeconds = 1
                operation = nil
                watch(next, attempt: current)
                session = next
                // Only a code the person scanned or pasted asks where this Mac should open.
                completions.connected(fromPairingCode: ticket != nil, owner: owner, hostName: receipt.displayName)
            } catch {
                guard current == attempt else { return }
                if (error as? PhoneConnectionError) == .notAuthorized {
                    if ticket == nil {
                        markAuthorizationExpired()
                    } else {
                        handleDisconnect(PhoneConnectionError.invalidResponse, retrySaved: true)
                    }
                } else {
                    handleDisconnect(error, retrySaved: ticket != nil)
                }
            }
        }
    }

    private func updateOwner() {
        let next: PhoneOwner? = identity.flatMap { saved in
            guard let offer = saved.offer, let key = try? saved.signingKey() else { return nil }
            return PhoneOwner(hostIdentity: offer.hostIdentity, deviceKey: PhoneOwner.deviceKey(key.publicKey))
        }
        guard owner != next else { return }
        if owner?.hostIdentity != next?.hostIdentity { lastHostName = nil }
        owner = next
    }

    private func validateHost(_ receipt: PhoneHostReceipt) throws {
        if let host, host.hostID == receipt.hostID,
           host.requestID == receipt.requestID || host.receipt == receipt.receipt {
            throw PhoneConnectionError.invalidResponse
        }
    }

    private func watch(_ relay: PhoneRelay, attempt current: UUID) {
        relay.onDisconnect = { [weak self] error in
            guard let self, current == attempt else { return }
            handleDisconnect(error)
        }
        monitor = Task { [weak self] in
            do { try await relay.monitor() }
            catch {
                guard let self, current == attempt else { return }
                handleDisconnect(error)
            }
        }
    }

    private func markAuthorizationExpired() {
        if identity?.offer != nil { identity?.requiresPairing = true }
        stopConnection()
        host = nil
        status = .authorizationExpired
        failure = nil
        if let identity, identity.requiresPairing {
            do { try store.save(identity) }
            catch { failure = .secureStorage }
        }
    }

    private func handleDisconnect(_ error: Error, retrySaved: Bool = false) {
        stopConnection()
        let problem = error as? PhoneConnectionError ?? .invalidResponse
        failure = problem
        if identity?.requiresPairing == true {
            status = .authorizationExpired
        } else if identity?.offer != nil {
            status = .disconnected
            if retrySaved || problem == .unreachable || problem == .requestTimedOut {
                restoreSavedConnection()
            }
        } else {
            status = .unpaired
        }
    }

    private func restoreSavedConnection() {
        guard active, !isScanning, status == .disconnected, pairedHostIdentity != nil, let offer = identity?.offer else { return }
        retry?.cancel()
        let current = attempt
        let delay = retrySeconds
        retrySeconds = min(delay * 2, 15)
        retry = Task { [weak self] in
            do { try await Task.sleep(nanoseconds: delay * 1_000_000_000) }
            catch { return }
            guard let self, current == attempt, !isScanning else { return }
            connect(to: offer, automatic: true)
        }
    }

    private func stopConnection() {
        // Invalidate callbacks before closing the socket or cancelling tasks.
        attempt = UUID()
        completions.clear()
        operation?.cancel()
        retry?.cancel()
        monitor?.cancel()
        if session != nil { session = nil }
        relay?.close()
        closeConnectingSocket?()
        closeConnectingSocket = nil
        operation = nil
        retry = nil
        monitor = nil
        relay = nil
        isReading = false
    }
}
#if DEBUG
extension PhoneWorkspace {
    /// A phone that shows one connected, scripted Mac. It has no identity, store reads or relay,
    /// so a fixture run can never reach the person's own Mac. Debug builds only.
    static func scripted(hostName: String) -> PhoneWorkspace {
        let phone = PhoneWorkspace(store: PhoneIdentityStore(service: "fixture.never-read"))
        phone.isScripted = true
        phone.restored = true
        phone.lastHostName = hostName
        phone.status = .connected
        return phone
    }
}
#endif
#endif
