import Combine
import CryptoKit
import Foundation
import XCTest
@testable import magpie_ios

final class PhoneConnectionTests: XCTestCase {
    func testPairingRequiresProtectedOfferAndCanonicalTicket() throws {
        let offer = offerForTest()
        let encoded = try JSONEncoder().encode(offer).base64URL
        let ticket = Data(repeating: 2, count: 32).base64URL
        let link = "magpie-mobile://pair#offer=\(encoded)&ticket=\(ticket)"
        let decoded = try PhonePairingLink("\n\(link)\n")
        XCTAssertEqual(decoded.offer, offer)
        XCTAssertTrue(decoded.ticket == ticket)
        let url = try decoded.offer.relayURL()
        XCTAssertEqual(url.scheme, "wss")
        XCTAssertEqual(url.path, "/ws")
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(query, [.init(name: "serverId", value: offer.serverId), .init(name: "role", value: "client"),
                               .init(name: "v", value: "2")])
        for invalid in [link + "=", link + "&ticket=\(ticket)", link.replacingOccurrences(of: "://pair#", with: "://pair/?#")] {
            XCTAssertThrowsError(try PhonePairingLink(invalid)) { XCTAssertEqual($0 as? PhoneConnectionError, .invalidLink) }
        }
        let legacy = PhoneOffer(v: offer.v, serverId: offer.serverId, daemonPublicKeyB64: offer.daemonPublicKeyB64,
                                relay: offer.relay, minimumSecurityMode: "legacy")
        XCTAssertThrowsError(try legacy.relayURL())
        XCTAssertThrowsError(try offerForTest(endpoint: "relay.example:8080", useTLS: false).relayURL()) {
            XCTAssertEqual($0 as? PhoneConnectionError, .tlsRequired)
        }
    }

    func testAuthorizationProofIncludesFinalLineAndRejectsWrongHostChallenge() throws {
        let offer = offerForTest()
        let nonce = Data(repeating: 7, count: 32).base64URL
        let challenge = PhoneChallenge(v: 1, type: "challenge", serverId: offer.serverId, nonce: nonce)
        try challenge.validate(for: offer)
        XCTAssertThrowsError(try challenge.validate(for: PhoneOffer(v: 2, serverId: "other", daemonPublicKeyB64: offer.daemonPublicKeyB64,
                                                                     relay: offer.relay, minimumSecurityMode: "protected")))
        let key = Curve25519.Signing.PrivateKey()
        let publicKey = key.publicKey.rawRepresentation.base64URL
        let auth = try PhoneRequest.authorization(for: challenge, identity: key, ticket: nil, label: "ignored")
        XCTAssertEqual(auth.type, "device.auth")
        XCTAssertEqual(auth.publicKey, publicKey)
        XCTAssertNil(auth.ticket)
        XCTAssertNil(auth.label)
        let authSignature = try XCTUnwrap(auth.signature.flatMap(Data.init(canonicalBase64URL:)))
        let authProof = "magpie-connect-phone/v1\n\(offer.serverId)\n\(nonce)\ndevice.auth\n\(publicKey)\n"
        XCTAssertTrue(key.publicKey.isValidSignature(authSignature, for: Data(authProof.utf8)))
        let ticket = Data(repeating: 6, count: 32).base64URL
        let pair = try PhoneRequest.authorization(for: challenge, identity: key, ticket: ticket, label: "iPhone")
        XCTAssertEqual(pair.type, "device.pair")
        XCTAssertEqual(pair.label, "iPhone")
        let pairSignature = try XCTUnwrap(pair.signature.flatMap(Data.init(canonicalBase64URL:)))
        let pairProof = "magpie-connect-phone/v1\n\(offer.serverId)\n\(nonce)\ndevice.pair\n\(publicKey)\n\(ticket)"
        XCTAssertTrue(key.publicKey.isValidSignature(pairSignature, for: Data(pairProof.utf8)))
    }

    func testOnlyMatchingResultsAndValidMacReceiptsAreAccepted() throws {
        let offer = offerForTest()
        let request = PhoneRequest(type: "host.get")
        XCTAssertNotEqual(request.id, PhoneRequest(type: "host.get").id)
        let receipt = UUID()
        func response(id: String = request.id, host: String = offer.serverId, result: String? = nil,
                      receipt: String? = receipt.uuidString) -> PhoneResponse {
            PhoneResponse(v: 1, type: "result", id: id, error: result, deviceId: nil, hostId: host,
                          displayName: "Example Mac", receipt: receipt)
        }
        let result = response()
        try result.validate(for: request)
        XCTAssertEqual(try result.host(for: offer).receipt, receipt)
        XCTAssertThrowsError(try response(id: "other").validate(for: request)) {
            XCTAssertEqual($0 as? PhoneConnectionError, .invalidResponse)
        }
        XCTAssertThrowsError(try response(host: "other").host(for: offer))
        XCTAssertThrowsError(try response(receipt: nil).host(for: offer))
        XCTAssertThrowsError(try response(receipt: "broken").host(for: offer))
        XCTAssertThrowsError(try response(result: "device_not_authorized").validate(for: request)) {
            XCTAssertEqual($0 as? PhoneConnectionError, .notAuthorized)
        }
        XCTAssertThrowsError(try response(result: "invalid_pairing").validate(for: request)) {
            XCTAssertEqual($0 as? PhoneConnectionError, .invalidPairing)
        }
    }

    @MainActor
    func testHandshakeAndRecordBytesMatchPaseo0162() throws {
        // Generated with the 0.16.2 Noise responder and protected-record encoder using synthetic test inputs.
        let mac = try fixture("zo060cy2M+x7cMF4FKXHbs0CloUFDTRHRboFhw5YfVk=")
        let ephemeral = try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: Data(repeating: 1, count: 32))
        var initiator = try PaseoNoiseInitiator(macKey: mac, ephemeral: ephemeral)
        XCTAssertEqual(initiator.hello.base64EncodedString(), "pOCSkrZRwni5dyxWn1+puxPZBrRqtoyd+dwrRAn4ognZBh7Xo01aAMR26NCdd3Mk/5E=")
        let ready = try fixture("Xf7dO2vUf2+ijuFdlp1bsOpTd01Ii9r53xxuASSz7yKVbcvaqavhYV4wTiHG+M+HuKM=")
        var records = try initiator.finish(ready)
        XCTAssertTrue(records.binary)
        XCTAssertEqual(try records.encode(Data("request".utf8)).base64EncodedString(), "AB0t+hn00qMUOWiPkobkPDHKU4HZZPzNpobV0g33ug==")
        XCTAssertEqual(try records.encode(Data("another request".utf8)).base64EncodedString(), "ACUkSqeHFZhlVR7mzjxS5HtENpjd1nn8eXFxVS2qyTW+RJZCMPCD")
        let first = try fixture("AB5wUusRPUuwONb+Wb13Iq07oqOhmmuHWrLbi/Z0QKY=")
        let second = try fixture("ACZnKXKDgpOyT3N1n03pXGrfamFnEkGsDGiXRDkCzTCSVO5W7oHJ0g==")
        XCTAssertEqual(try records.decode(first), Data("response".utf8))
        XCTAssertThrowsError(try records.decode(first))
        var tampered = second
        tampered[tampered.count - 1] ^= 1
        XCTAssertThrowsError(try records.decode(tampered))
        XCTAssertEqual(try records.decode(second), Data("another response".utf8))

        var wrongMac = try PaseoNoiseInitiator(macKey: Curve25519.KeyAgreement.PrivateKey().publicKey.rawRepresentation,
                                               ephemeral: ephemeral)
        XCTAssertThrowsError(try wrongMac.finish(ready))
    }

    @MainActor
    func testStoredIdentityRestoresItsKeyOfferAndRevocation() throws {
        let store = PhoneIdentityStore(service: "tests.phone.\(UUID())")
        defer { try? store.clear() }
        let key = Curve25519.Signing.PrivateKey()
        var identity = PhoneIdentityStore.Identity(key: key)
        identity.offer = offerForTest()
        try store.save(identity)
        let restored = try XCTUnwrap(store.read())
        XCTAssertEqual(restored.offer, identity.offer)
        XCTAssertFalse(restored.requiresPairing)
        XCTAssertTrue(try restored.signingKey().publicKey.rawRepresentation == key.publicKey.rawRepresentation)
        identity.requiresPairing = true
        try store.save(identity)
        XCTAssertTrue(try store.read()?.requiresPairing == true)
        let workspace = PhoneWorkspace(store: store)
        workspace.foregrounded()
        XCTAssertEqual(workspace.status, .authorizationExpired)
        workspace.reconnect()
        XCTAssertEqual(workspace.status, .authorizationExpired)
    }

    @MainActor
    func testResultsRouteByIDWhileEventsStayOrderedAndDoNotReplay() async throws {
        let inbox = PhoneRelayInbox()
        defer { inbox.close(PhoneConnectionError.unreachable) }
        let usage = await register("usage", with: inbox)
        let codex = await register("codex", with: inbox)
        let first = Data(#"{"v":1,"type":"event","event":"codex.turn","seq":1}"#.utf8)
        let second = Data(#"{"v":1,"type":"event","event":"codex.turn","seq":2}"#.utf8)
        let allowed = Data(#"{"v":1,"type":"result","id":"codex","status":"ready"}"#.utf8)
        let denied = Data(#"{"v":1,"type":"result","id":"usage","error":"usage_not_allowed"}"#.utf8)

        var events: [Data] = []
        let subscription = inbox.events.sink { events.append($0) }
        defer { subscription.cancel() }
        try inbox.route(first)
        try inbox.route(allowed)
        XCTAssertTrue(inbox.isPending("usage"))
        XCTAssertFalse(inbox.isPending("codex"))
        var laterEvents: [Data] = []
        let laterSubscription = inbox.events.sink { laterEvents.append($0) }
        defer { laterSubscription.cancel() }
        try inbox.route(denied)
        try inbox.route(second)
        let usageReply = try await usage.value
        let codexReply = try await codex.value
        XCTAssertEqual(usageReply, denied)
        XCTAssertEqual(codexReply, allowed)
        XCTAssertEqual(events, [first, second])
        XCTAssertEqual(laterEvents, [second])
    }

    @MainActor
    func testTimedOutReplyIsIgnoredAndDisconnectFinishesOtherRequests() async throws {
        let inbox = PhoneRelayInbox()
        defer { inbox.close(PhoneConnectionError.unreachable) }
        let timedOut = await register("expired", with: inbox, timeout: 0.01)
        let other = await register("other", with: inbox)
        do {
            _ = try await timedOut.value
            XCTFail("The request should time out")
        } catch {
            XCTAssertEqual(error as? PhoneConnectionError, .requestTimedOut)
        }
        XCTAssertFalse(inbox.isPending("expired"))
        try inbox.route(Data(#"{"v":1,"type":"result","id":"expired"}"#.utf8))
        XCTAssertTrue(inbox.isPending("other"))
        inbox.close(PhoneConnectionError.unreachable)
        do {
            _ = try await other.value
            XCTFail("The pending request should fail on disconnect")
        } catch {
            XCTAssertEqual(error as? PhoneConnectionError, .unreachable)
        }
        XCTAssertFalse(inbox.isPending("other"))
    }

    @MainActor
    func testCancelledScanAndInvalidReplacementKeepTheOfflinePairing() throws {
        let store = PhoneIdentityStore(service: "tests.phone.\(UUID())")
        defer { try? store.clear() }
        var identity = PhoneIdentityStore.Identity()
        identity.offer = offerForTest()
        try store.save(identity)
        let workspace = PhoneWorkspace(store: store)
        defer { workspace.backgrounded() }
        workspace.foregrounded()
        workspace.backgrounded()
        XCTAssertEqual(workspace.status, .disconnected)
        XCTAssertTrue(workspace.beginScan())
        workspace.foregrounded()
        workspace.reconnect()
        XCTAssertEqual(workspace.status, .disconnected)
        workspace.finishScan(nil)
        workspace.finishScan("late scanner callback")
        XCTAssertNil(workspace.failure)
        workspace.pair(using: "invalid replacement")
        XCTAssertEqual(workspace.failure, .invalidLink)
        XCTAssertEqual(workspace.status, .disconnected)
        XCTAssertEqual(workspace.pairedHostIdentity, identity.offer?.hostIdentity)
        XCTAssertNil(workspace.session)
        let retained = try XCTUnwrap(store.read())
        XCTAssertEqual(retained.offer, identity.offer)
        XCTAssertTrue(retained.privateKey == identity.privateKey)
        XCTAssertFalse(retained.requiresPairing)
        XCTAssertNil(workspace.pairingCompletion, "A failed replacement never asks where the Mac opens")
    }

    func testPairingCompletionIsShownOnceAfterPairingAndNeverAfterReconnect() throws {
        let owner = PhoneOwner(hostIdentity: "test-mac\nkey", deviceKey: "device")
        var gate = PairingCompletionGate()
        gate.connected(fromPairingCode: false, owner: owner, hostName: "Studio Mac")
        XCTAssertNil(gate.completion, "An automatic reconnect is not a pairing")

        gate.connected(fromPairingCode: true, owner: owner, hostName: "Studio Mac")
        let done = try XCTUnwrap(gate.completion)
        XCTAssertEqual(done.hostName, "Studio Mac")
        XCTAssertEqual(done.owner, owner)
        gate.connected(fromPairingCode: false, owner: owner, hostName: "Renamed Mac")
        XCTAssertEqual(gate.completion, done, "A later reconnect neither replaces nor clears it")

        gate.consume(done.id)
        XCTAssertNil(gate.completion)
        gate.consume(done.id)
        gate.connected(fromPairingCode: false, owner: owner, hostName: "Studio Mac")
        XCTAssertNil(gate.completion, "Answered once; a re-render or reconnect does not show it again")

        gate.connected(fromPairingCode: true, owner: owner, hostName: "Studio Mac")
        let next = try XCTUnwrap(gate.completion)
        gate.consume(done.id)
        XCTAssertEqual(gate.completion, next, "An older answer does not hide a newer pairing")
        gate.clear()
        XCTAssertNil(gate.completion, "A cancel, failure or new scan drops it")
        gate.connected(fromPairingCode: true, owner: nil, hostName: "Studio Mac")
        XCTAssertNil(gate.completion, "Nothing completes without a saved owner")
    }

    @MainActor
    func testSavedPairingNamesItsOwnerByDigests() throws {
        let store = PhoneIdentityStore(service: "tests.phone.\(UUID())")
        defer { try? store.clear() }
        let key = Curve25519.Signing.PrivateKey()
        var identity = PhoneIdentityStore.Identity(key: key)
        identity.offer = offerForTest()
        try store.save(identity)
        let workspace = PhoneWorkspace(store: store)
        defer { workspace.backgrounded() }
        XCTAssertNil(workspace.owner)
        workspace.foregrounded()
        workspace.backgrounded()
        let owner = try XCTUnwrap(workspace.owner)
        XCTAssertEqual(owner.hostIdentity, identity.offer?.hostIdentity)
        XCTAssertEqual(owner.deviceKey, PhoneOwner.deviceKey(key.publicKey))
        XCTAssertEqual(owner.deviceKey.count, 64)
        XCTAssertEqual(workspace.pairedOwner, owner)
        XCTAssertNil(workspace.pairingCompletion, "Restoring a saved pairing is not a new pairing")
        XCTAssertTrue(workspace.beginScan())
        workspace.finishScan(nil)
        XCTAssertNil(workspace.pairingCompletion)
    }

    @MainActor
    func testColdStartShowsRestoringUntilThePairingIsReadAndReconnectingNeverAsksWhereToOpen() throws {
        let empty = PhoneIdentityStore(service: "tests.phone.\(UUID())")
        defer { try? empty.clear() }
        let fresh = PhoneWorkspace(store: empty)
        // Before the Keychain answers, nothing says "not paired" and no scan can start.
        XCTAssertEqual(fresh.status, .restoring)
        XCTAssertFalse(fresh.canScan)
        XCTAssertFalse(fresh.beginScan())
        XCTAssertEqual(HostChip(fresh).status, .restoring)
        fresh.backgrounded()
        XCTAssertEqual(fresh.status, .restoring, "Leaving before the read decides nothing")
        fresh.foregrounded()
        XCTAssertEqual(fresh.status, .unpaired)
        XCTAssertTrue(fresh.canScan)
        fresh.backgrounded()
        XCTAssertEqual(fresh.status, .unpaired)

        let saved = PhoneIdentityStore(service: "tests.phone.\(UUID())")
        defer { try? saved.clear() }
        var identity = PhoneIdentityStore.Identity()
        // A local port that refuses the connection, so nothing leaves this machine.
        identity.offer = offerForTest(endpoint: "127.0.0.1:9", useTLS: false)
        try saved.save(identity)
        let paired = PhoneWorkspace(store: saved)
        defer { paired.backgrounded() }
        XCTAssertEqual(paired.status, .restoring)
        paired.foregrounded()
        XCTAssertEqual(paired.status, .connecting)
        XCTAssertNotNil(paired.owner)
        // Returning to the app reconnects the saved pairing. It is not a new pairing.
        paired.backgrounded()
        XCTAssertEqual(paired.status, .disconnected)
        paired.foregrounded()
        XCTAssertEqual(paired.status, .connecting)
        XCTAssertNil(paired.pairingCompletion)
    }

    @MainActor
    func testScriptedPhoneShowsItsSampleMacAndIgnoresPairingActions() {
        let phone = PhoneWorkspace.scripted(hostName: "Fixture Mac")
        XCTAssertTrue(phone.isScripted)
        XCTAssertEqual(phone.status, .connected)
        XCTAssertEqual(HostChip(phone), HostChip(name: "Fixture Mac", status: .online))
        phone.foregrounded()
        phone.pair(using: "magpie-mobile://pair#offer=x&ticket=y")
        XCTAssertFalse(phone.beginScan())
        phone.backgrounded()
        // No saved identity was read or written, and no relay was opened.
        XCTAssertNil(phone.owner)
        XCTAssertNil(phone.session)
        XCTAssertNil(phone.failure)
        XCTAssertEqual(phone.status, .connected)
    }

    @MainActor
    private func register(_ id: String, with inbox: PhoneRelayInbox, timeout: TimeInterval = 8) async -> Task<Data, Error> {
        let registration = AsyncStream<Void>.makeStream()
        let task = Task {
            try await withCheckedThrowingContinuation { reply in
                inbox.expect(id, timeout: timeout, continuation: reply)
                registration.continuation.finish()
            }
        }
        var ready = registration.stream.makeAsyncIterator()
        _ = await ready.next()
        return task
    }

    private func offerForTest(endpoint: String = "relay.example:443", useTLS: Bool = true) -> PhoneOffer {
        PhoneOffer(v: 2, serverId: "test-mac", daemonPublicKeyB64: Data(repeating: 5, count: 32).base64EncodedString(),
                   relay: .init(endpoint: endpoint, useTls: useTLS), minimumSecurityMode: "protected")
    }

    private func fixture(_ base64: String) throws -> Data {
        try XCTUnwrap(Data(base64Encoded: base64))
    }
}
