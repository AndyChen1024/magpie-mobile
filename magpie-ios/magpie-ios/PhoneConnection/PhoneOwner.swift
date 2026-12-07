import CryptoKit
import Foundation

/// Who this phone is paired as: the trusted Mac (H) and this phone's signing identity.
/// Files and preferences are named by one-way digests, so neither key is exposed.
nonisolated struct PhoneOwner: Equatable, Sendable {
    /// `PhoneOffer.hostIdentity`: the verified relay server ID and Mac public key. Never shown or logged.
    let hostIdentity: String
    /// SHA-256 hex of this phone's public signing key.
    let deviceKey: String

    /// Names per-Mac preferences. A new Mac key under the same server ID is a different Mac.
    var hostKey: String { Self.hostKey(hostIdentity) }

    /// One namespace per Mac and device identity, for records the Mac looks up by device.
    var storageKey: String { Self.hex(Data("\(hostKey)\n\(deviceKey)".utf8)) }

    static func hostKey(_ hostIdentity: String) -> String { hex(Data(hostIdentity.utf8)) }

    static func deviceKey(_ publicKey: Curve25519.Signing.PublicKey) -> String { hex(publicKey.rawRepresentation) }

    private static func hex(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }
}

/// A pairing the person started that finished with a verified Mac. Answered once.
nonisolated struct PairingCompletion: Identifiable, Equatable, Sendable {
    let id: UUID
    let owner: PhoneOwner
    /// The display name the Mac verified with `host.get`.
    let hostName: String
}

/// Holds a finished pairing until the person answers it. Reconnects never set it.
nonisolated struct PairingCompletionGate: Equatable, Sendable {
    private(set) var completion: PairingCompletion?

    /// Records a verified connection. Only one authorized with a pairing code completes a pairing.
    mutating func connected(fromPairingCode: Bool, owner: PhoneOwner?, hostName: String) {
        guard fromPairingCode, let owner else { return }
        completion = PairingCompletion(id: UUID(), owner: owner, hostName: hostName)
    }

    /// A cancel, failure, new scan or lost connection drops an unanswered pairing.
    mutating func clear() {
        completion = nil
    }

    /// Answers the pairing with this ID. A consumed or replaced one is never shown again.
    mutating func consume(_ id: UUID) {
        if completion?.id == id { completion = nil }
    }
}
