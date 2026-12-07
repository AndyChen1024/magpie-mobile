import Combine
import CryptoKit
import Foundation

@MainActor
final class PhoneRelay {
    private let socket: PhoneRelaySocket
    private let offer: PhoneOffer
    private let challenge: PhoneChallenge
    private var records: PaseoProtectedRecords

    private let inbox = PhoneRelayInbox()
    private var outbound: [(id: String, payload: Data)] = []
    private var reader: Task<Void, Never>?
    private var writer: Task<Void, Never>?
    private(set) var isClosed = false
    var onDisconnect: ((PhoneConnectionError) -> Void)?
    /// Digest of the device key the Mac authorized on this connection. Nil until then.
    private(set) var deviceKey: String?

    var hostID: String { offer.serverId }
    var hostIdentity: String { offer.hostIdentity }
    // The reader delivers original event bytes on MainActor in wire order.
    var events: AnyPublisher<Data, Never> { inbox.events.eraseToAnyPublisher() }

    private init(socket: PhoneRelaySocket, offer: PhoneOffer, challenge: PhoneChallenge, records: PaseoProtectedRecords) {
        self.socket = socket
        self.offer = offer
        self.challenge = challenge
        self.records = records
        socket.onDisconnect = { [weak self] error in self?.close(error: error) }
        reader = Task { [weak self, socket] in
            do {
                while !Task.isCancelled {
                    let wire = try await Self.receiveWire(using: socket)
                    guard let self, !isClosed else { return }
                    let payload = try Self.protectedOperation { try self.records.decode(wire) }
                    try inbox.route(payload)
                }
            } catch {
                self?.close(error: error as? PhoneConnectionError ?? .unreachable)
            }
        }
    }

    nonisolated deinit {
        reader?.cancel()
        writer?.cancel()
    }

    static func connect(to offer: PhoneOffer, onConnecting: (_ close: @escaping () -> Void) -> Void) async throws -> PhoneRelay {
        let socket = PhoneRelaySocket(url: try offer.relayURL())
        onConnecting { socket.close() }
        do {
            return try await socket.withDeadline(seconds: 12) {
                var noise = try protectedOperation { try PaseoNoiseInitiator(macKey: offer.macKey()) }
                // The compatibility envelope still carries an independent X25519 public key.
                let compatibilityKey = Curve25519.KeyAgreement.PrivateKey().publicKey.rawRepresentation
                let hello = Handshake(type: "e2ee_hello", key: compatibilityKey.base64EncodedString(),
                                      protected: .init(v: 1, message: noise.hello.base64EncodedString()),
                                      capabilities: .init(binaryCiphertext: true))
                let helloText = String(decoding: try JSONEncoder().encode(hello), as: UTF8.self)
                let ready = try await receiveReady(using: socket, hello: helloText)
                guard let envelope = ready.protected, envelope.v == 1,
                      let message = Data(base64Encoded: envelope.message) else { throw PhoneConnectionError.invalidChannel }
                var records = try protectedOperation { try noise.finish(message) }
                let wire = try await receiveWire(using: socket)
                let payload = try protectedOperation { try records.decode(wire) }
                let challenge = try decode(PhoneChallenge.self, from: payload)
                try challenge.validate(for: offer)
                return PhoneRelay(socket: socket, offer: offer, challenge: challenge, records: records)
            }
        } catch {
            socket.close()
            throw error
        }
    }

    func authorize(identity: Curve25519.Signing.PrivateKey, ticket: String? = nil, label: String = "iPhone") async throws {
        let request = try PhoneRequest.authorization(for: challenge, identity: identity, ticket: ticket, label: label)
        let result = try await send(request)
        try result.validateDevice(identity)
        deviceKey = PhoneOwner.deviceKey(identity.publicKey)
    }

    func readHost() async throws -> PhoneHostReceipt {
        try await send(PhoneRequest(type: "host.get")).host(for: offer)
    }

    func monitor() async throws {
        while true {
            try await Task.sleep(nanoseconds: 10_000_000_000)
            try await socket.withDeadline(seconds: 5) { try await socket.ping() }
        }
    }

    func close(error: PhoneConnectionError = .unreachable) {
        guard !isClosed else { return }
        isClosed = true
        socket.close(error: error)
        reader?.cancel()
        writer?.cancel()
        outbound.removeAll()
        let notify = onDisconnect
        onDisconnect = nil
        notify?(error)
        inbox.close(error)
    }

    func exchange(type: String, fields: Data, timeout: TimeInterval = 8) async throws -> Data {
        guard var object = (try? JSONSerialization.jsonObject(with: fields)) as? [String: Any], !type.isEmpty else {
            throw PhoneConnectionError.invalidResponse
        }
        let id = UUID().uuidString.lowercased()
        object["v"] = 1
        object["type"] = type
        object["id"] = id
        return try await exchange(id: id, payload: JSONSerialization.data(withJSONObject: object), timeout: timeout)
    }

    private func send(_ request: PhoneRequest) async throws -> PhoneResponse {
        let payload = try await exchange(id: request.id, payload: JSONEncoder().encode(request), timeout: 8)
        let result = try Self.decode(PhoneResponse.self, from: payload)
        try result.validate(for: request)
        return result
    }

    private func exchange(id: String, payload: Data, timeout: TimeInterval) async throws -> Data {
        try Task.checkCancellation()
        guard !isClosed else { throw PhoneConnectionError.unreachable }
        let wireSize = payload.count + PaseoProtectedRecords.recordOverhead
        let frameSize = records.binary ? wireSize : ((wireSize + 2) / 3) * 4
        guard frameSize <= PaseoProtectedRecords.maxWireBytes else { throw PhoneConnectionError.requestTooLarge }
        guard timeout.isFinite, timeout > 0 else { throw PhoneConnectionError.requestTimedOut }
        defer { outbound.removeAll { $0.id == id } }
        let reply: Data = try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { continuation in
                inbox.expect(id, timeout: timeout, continuation: continuation)
                outbound.append((id, payload))
                if writer == nil { writer = Task { [weak self] in await self?.writeOutbound() } }
            }
        } onCancel: {
            Task { @MainActor [weak self] in self?.inbox.fail(id, with: CancellationError()) }
        }
        try Task.checkCancellation()
        return reply
    }

    private func writeOutbound() async {
        defer { writer = nil }
        do {
            while !isClosed, !outbound.isEmpty {
                let (id, payload) = outbound.removeFirst()
                guard inbox.isPending(id) else { continue }
                // Finish sending every encoded record to keep the Noise nonce in sync.
                let record = try Self.protectedOperation { try records.encode(payload) }
                let frame: URLSessionWebSocketTask.Message = records.binary ? .data(record) : .string(record.base64EncodedString())
                try await socket.send(frame)
            }
        } catch {
            close(error: error as? PhoneConnectionError ?? .unreachable)
        }
    }

    private static func receiveReady(using socket: PhoneRelaySocket, hello: String) async throws -> Handshake {
        try await socket.send(.string(hello))
        // Relay v2 may open the Mac peer socket after the first client hello.
        // Re-send the exact transcript until the responder acknowledges it.
        let resend = Task {
            do {
                while !Task.isCancelled {
                    try await Task.sleep(nanoseconds: 1_000_000_000)
                    try await socket.send(.string(hello))
                }
            } catch {
                if !Task.isCancelled { socket.close() }
            }
        }
        defer { resend.cancel() }
        while true {
            guard case .string(let text) = try await socket.receive(),
                  let ready = try? JSONDecoder().decode(Handshake.self, from: Data(text.utf8)),
                  ready.type == "e2ee_ready" else { continue }
            resend.cancel()
            await resend.value
            return ready
        }
    }

    private static func receiveWire(using socket: PhoneRelaySocket) async throws -> Data {
        while true {
            let wire: Data
            switch try await socket.receive() {
            case .data(let data): wire = data
            case .string(let text):
                if let handshake = try? JSONDecoder().decode(Handshake.self, from: Data(text.utf8)),
                   handshake.type == "e2ee_ready" { continue }
                guard let decoded = Data(base64Encoded: text) else { throw PhoneConnectionError.invalidChannel }
                wire = decoded
            @unknown default: throw PhoneConnectionError.invalidChannel
            }
            return wire
        }
    }

    private static func decode<T: Decodable>(_ type: T.Type, from data: Data) throws -> T {
        do { return try JSONDecoder().decode(type, from: data) }
        catch { throw PhoneConnectionError.invalidResponse }
    }

    private static func protectedOperation<T>(_ operation: () throws -> T) throws -> T {
        do { return try operation() }
        catch { throw PhoneConnectionError.invalidChannel }
    }

    private struct Handshake: Codable {
        struct Envelope: Codable { let v: Int; let message: String }
        struct Capabilities: Codable { let binaryCiphertext: Bool }
        let type: String
        let key: String?
        let protected: Envelope?
        let capabilities: Capabilities?
    }
}

@MainActor
final class PhoneRelayInbox {
    private struct Pending {
        let reply: CheckedContinuation<Data, Error>
        let timer: Task<Void, Never>
    }

    private struct Envelope: Decodable {
        let v: Int
        let type: String
    }

    private struct ResultID: Decodable {
        let id: String
    }

    private var pending: [String: Pending] = [:]
    let events = PassthroughSubject<Data, Never>()

    func expect(_ id: String, timeout: TimeInterval, continuation: CheckedContinuation<Data, Error>) {
        let timer = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(min(timeout, Double(Int64.max / 2)))) }
            catch { return }
            self?.fail(id, with: PhoneConnectionError.requestTimedOut)
        }
        pending[id] = Pending(reply: continuation, timer: timer)
    }

    func isPending(_ id: String) -> Bool { pending[id] != nil }

    func route(_ payload: Data) throws {
        let decoder = JSONDecoder()
        guard let envelope = try? decoder.decode(Envelope.self, from: payload), envelope.v == 1 else {
            throw PhoneConnectionError.invalidResponse
        }
        switch envelope.type {
        case "result":
            guard let result = try? decoder.decode(ResultID.self, from: payload), !result.id.isEmpty else {
                throw PhoneConnectionError.invalidResponse
            }
            finish(result.id, with: .success(payload))
        case "event":
            events.send(payload)
        default:
            break
        }
    }

    func fail(_ id: String, with error: Error) { finish(id, with: .failure(error)) }

    func close(_ error: Error) {
        for id in Array(pending.keys) { fail(id, with: error) }
        events.send(completion: .finished)
    }

    private func finish(_ id: String, with result: Result<Data, Error>) {
        guard let request = pending.removeValue(forKey: id) else { return }
        request.timer.cancel()
        request.reply.resume(with: result)
    }
}

@MainActor
private final class PhoneRelaySocket {
    typealias Frame = URLSessionWebSocketTask.Message
    private let task: URLSessionWebSocketTask
    private let session: URLSession
    private let continuation: AsyncThrowingStream<Frame, Error>.Continuation
    private var frames: AsyncThrowingStream<Frame, Error>.Iterator
    private var pump: Task<Void, Never>?
    private var isClosed = false
    var onDisconnect: ((PhoneConnectionError) -> Void)?

    init(url: URL) {
        // Match Android’s bound for bursts of replayed Codex events.
        let stream = AsyncThrowingStream<Frame, Error>.makeStream(bufferingPolicy: .bufferingOldest(1024))
        continuation = stream.continuation
        frames = stream.stream.makeAsyncIterator()
        let configuration = URLSessionConfiguration.ephemeral
        configuration.waitsForConnectivity = true
        session = URLSession(configuration: configuration)
        let task = session.webSocketTask(with: url)
        self.task = task
        task.maximumMessageSize = PaseoProtectedRecords.maxWireBytes
        task.resume()
        pump = Task { [weak self, task, continuation] in
            do {
                while !Task.isCancelled {
                    let frame = try await task.receive()
                    if case .dropped = continuation.yield(frame) { throw PhoneConnectionError.invalidChannel }
                }
            } catch {
                guard let self, !self.isClosed else { return }
                self.close(error: Self.networkError(error))
            }
        }
    }

    nonisolated deinit {
        continuation.finish()
        pump?.cancel()
        session.invalidateAndCancel()
    }

    func withDeadline<T>(seconds: UInt64, operation: () async throws -> T) async throws -> T {
        let timer = Task { [weak self] in
            do { try await Task.sleep(nanoseconds: seconds * 1_000_000_000) }
            catch { return }
            self?.close()
        }
        defer { timer.cancel() }
        let value = try await operation()
        try Task.checkCancellation()
        guard !isClosed else { throw PhoneConnectionError.unreachable }
        return value
    }

    func send(_ frame: Frame) async throws {
        do { try await task.send(frame) }
        catch { throw Self.networkError(error) }
    }

    func receive() async throws -> Frame {
        var iterator = frames
        let frame = try await iterator.next()
        frames = iterator
        guard let frame else { throw PhoneConnectionError.unreachable }
        return frame
    }

    func ping() async throws {
        try await withCheckedThrowingContinuation { (reply: CheckedContinuation<Void, Error>) in
            task.sendPing { error in
                if error != nil { reply.resume(throwing: PhoneConnectionError.unreachable) }
                else { reply.resume() }
            }
        }
    }

    func close(error: PhoneConnectionError = .unreachable) {
        guard !isClosed else { return }
        isClosed = true
        continuation.finish(throwing: error)
        task.cancel(with: .goingAway, reason: nil)
        session.invalidateAndCancel()
        pump?.cancel()
        pump = nil
        onDisconnect?(error)
    }

    private static func networkError(_ error: Error) -> PhoneConnectionError {
        if let failure = error as? PhoneConnectionError { return failure }
        if (error as? URLError)?.code == .appTransportSecurityRequiresSecureConnection { return .tlsRequired }
        return .unreachable
    }
}
