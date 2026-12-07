#if os(iOS) && canImport(MagpieShared)
import Combine
import Foundation
@preconcurrency import MagpieShared

@MainActor
protocol CodexRelayConnection: AnyObject {
    var hostIdentity: String { get }
    /// The device key the Mac authorized on this connection.
    var deviceKey: String? { get }
    var events: AnyPublisher<Data, Never> { get }
    func exchange(type: String, fields: Data, timeout: TimeInterval) async throws -> Data
}

extension PhoneRelay: CodexRelayConnection {}

/// Adapts an authorized relay for one Mac and device identity to the shared controller.
final class CodexRelayLink: NSObject, CodexLink {
    private struct Exchange {
        let task: Task<Void, Never>
        let complete: (String?, (any Error)?) -> Void
    }

    private let owner: PhoneOwner
    private let authorizationLost: (any CodexRelayConnection) -> Void
    private var session: (any CodexRelayConnection)?
    private var events: AnyCancellable?
    private var listener: (any CodexLinkListener)?
    private var generation = UUID()
    private var exchanges: [UUID: Exchange] = [:]

    init(owner: PhoneOwner, authorizationLost: @escaping (any CodexRelayConnection) -> Void) {
        self.owner = owner
        self.authorizationLost = authorizationLost
    }

    func setSession(_ next: (any CodexRelayConnection)?) {
        // The Mac looks up follow-ups by device, so a connection for another device key is refused.
        let accepted = next.flatMap { $0.hostIdentity == owner.hostIdentity && $0.deviceKey == owner.deviceKey ? $0 : nil }
        guard session !== accepted else { return }
        let hadSession = session != nil
        invalidateSession()
        if hadSession { listener?.onAvailable(available: false) }
        finishInterruptedExchanges()
        session = accepted
        subscribeToEvents()
        if accepted != nil { listener?.onAvailable(available: true) }
    }

    nonisolated func attach(listener: any CodexLinkListener) -> any CodexLinkAttachment {
        // The shared controller and relay both operate on the main dispatcher.
        MainActor.assumeIsolated {
            self.listener = listener
            subscribeToEvents()
            listener.onAvailable(available: session != nil)
            return CodexRelayAttachment { [weak self] in self?.detach() }
        }
    }

    nonisolated func request(type: String, fields: String, completionHandler: @escaping (String?, (any Error)?) -> Void) {
        MainActor.assumeIsolated {
            guard let session, listener != nil else {
                completionHandler(nil, nil)
                return
            }
            let id = UUID()
            let task = Task { [weak self] in
                guard !Task.isCancelled else { return }
                let reply: String?
                var revoked = false
                do {
                    let data = try await session.exchange(type: type, fields: Data(fields.utf8), timeout: Self.timeout(for: type))
                    reply = String(data: data, encoding: .utf8)
                    revoked = (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["error"] as? String == "device_not_authorized"
                } catch PhoneConnectionError.requestTooLarge {
                    // The relay rejected the frame before writing it.
                    reply = #"{"error":"request_too_large"}"#
                } catch {
                    reply = nil
                }
                guard let self, let exchange = exchanges.removeValue(forKey: id) else { return }
                exchange.complete(reply, nil)
                if revoked, self.session === session { authorizationLost(session) }
            }
            exchanges[id] = Exchange(task: task, complete: completionHandler)
        }
    }

    private func subscribeToEvents() {
        guard let session, listener != nil else { return }
        let current = generation
        // PhoneRelay publishes synchronously on MainActor, which preserves replay order.
        events = session.events.sink { [weak self] data in
            guard let self, generation == current, let event = String(data: data, encoding: .utf8) else { return }
            listener?.onEvent(event: event)
        }
    }

    private func invalidateSession() {
        generation = UUID()
        events = nil
        session = nil
    }

    private func finishInterruptedExchanges() {
        let interrupted = exchanges
        exchanges.removeAll()
        for exchange in interrupted.values {
            exchange.task.cancel()
            exchange.complete(nil, nil)
        }
    }

    private func detach() {
        listener = nil
        invalidateSession()
        finishInterruptedExchanges()
    }

    private static func timeout(for type: String) -> TimeInterval {
        switch type {
        case "codex.status": 10
        case "codex.turn.send": 30
        default: 60
        }
    }
}

private final class CodexRelayAttachment: NSObject, CodexLinkAttachment {
    private let onDetach: () -> Void

    init(onDetach: @escaping () -> Void) { self.onDetach = onDetach }

    nonisolated func detach() {
        MainActor.assumeIsolated { onDetach() }
    }
}
#endif
