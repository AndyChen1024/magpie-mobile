import Foundation
import Security
import XCTest
@testable import magpie_ios

final class GatewayCertificateTests: XCTestCase {
    func testImportsSingleCAFromDERAndPEMFile() throws {
        let der = try fixture(Self.ca)
        let certificate = try GatewayCertificate(der)
        XCTAssertEqual(certificate.der, der)

        let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: file) }
        try pem(Self.ca).write(to: file)
        XCTAssertEqual(try GatewayCertificate.read(from: file), certificate)
        try Data(repeating: 0, count: 16 * 1024 + 1).write(to: file)
        XCTAssertThrowsError(try GatewayCertificate.read(from: file)) {
            XCTAssertEqual($0 as? GatewayCertificate.ImportError, .invalidSize)
        }
    }

    func testRejectsMalformedAndMultipleCertificates() throws {
        let der = try fixture(Self.ca)
        for data in [Data([0x30, 0x82, 0xff]), Data(der.dropLast()), der + der, pem(Self.ca) + pem(Self.ca)] {
            XCTAssertThrowsError(try GatewayCertificate(data)) {
                XCTAssertEqual($0 as? GatewayCertificate.ImportError, .malformedCertificate)
            }
        }
    }

    func testRejectsLeafAndCAWithKeyUsageMissingKeyCertSign() throws {
        for sample in [Self.leaf, Self.wrongUsage] {
            XCTAssertThrowsError(try GatewayCertificate(fixture(sample))) {
                XCTAssertEqual($0 as? GatewayCertificate.ImportError, .notCertificateAuthority)
            }
        }
    }

    func testRejectsCAOutsideValidityPeriod() throws {
        for sample in [Self.expired, Self.future] {
            XCTAssertThrowsError(try GatewayCertificate(fixture(sample))) {
                XCTAssertEqual($0 as? GatewayCertificate.ImportError, .outsideValidityPeriod)
            }
        }
    }

    func testTrustRequiresMatchingSSLHostAndImportedAnchor() async throws {
        let ca = try GatewayCertificate(fixture(Self.ca))
        let leafData = try fixture(Self.leaf)
        try await Task.detached {
            let leaf = try XCTUnwrap(SecCertificateCreateWithData(nil, leafData as CFData))
            let host = "gateway.example.test"
            var trust: SecTrust?
            XCTAssertEqual(SecTrustCreateWithCertificates(leaf, SecPolicyCreateBasicX509(), &trust), errSecSuccess)
            let serverTrust = try XCTUnwrap(trust)
            let verifyDate = try XCTUnwrap(DateComponents(calendar: Calendar(identifier: .gregorian),
                                                         timeZone: .gmt, year: 2026, month: 11, day: 27).date)
            XCTAssertEqual(SecTrustSetVerifyDate(serverTrust, verifyDate as CFDate), errSecSuccess)
            XCTAssertFalse(SecTrustEvaluateWithError(serverTrust, nil))
            XCTAssertTrue(ca.evaluates(serverTrust, host: host))
            XCTAssertFalse(ca.evaluates(serverTrust, host: "other.example.test"))
            XCTAssertFalse(ca.evaluates(serverTrust, host: ""))
        }.value
    }

    private func fixture(_ base64: String) throws -> Data {
        try XCTUnwrap(Data(base64Encoded: base64, options: .ignoreUnknownCharacters))
    }

    private func pem(_ base64: String) -> Data {
        Data("-----BEGIN CERTIFICATE-----\r\n\(base64)\r\n-----END CERTIFICATE-----\r\n".utf8)
    }

    // Synthetic public certificates generated for these tests.
    private static let ca = """
        MIIBpDCCAUmgAwIBAgIBATAKBggqhkjOPQQDAjAnMSUwIwYDVQQDDBxHYXRld2F5
        IENlcnRpZmljYXRlIFRlc3RzIENBMB4XDTIwMDEwMTAwMDAwMFoXDTQ5MTIzMTAw
        MDAwMFowJzElMCMGA1UEAwwcR2F0ZXdheSBDZXJ0aWZpY2F0ZSBUZXN0cyBDQTBZ
        MBMGByqGSM49AgEGCCqGSM49AwEHA0IABNPjg/WCJycNptHe1zwoVwy+Ylkz+biX
        8gGk530CMP8k1y7Nrcz4jTKUQB8rFl9ACTPQ/5uWrU2JFsTe5X+ZHY2jZjBkMB0G
        A1UdDgQWBBRWP2V4EIUtnBu7bCETHiuaXCaiXDAfBgNVHSMEGDAWgBRWP2V4EIUt
        nBu7bCETHiuaXCaiXDASBgNVHRMBAf8ECDAGAQH/AgEAMA4GA1UdDwEB/wQEAwIC
        BDAKBggqhkjOPQQDAgNJADBGAiEAsFPgHYI7Oo1mkZ3HrBgbKx5f6LHbKeAHeTxq
        1dLc7lYCIQD8f0OUfEUb4SotA4TBisfkxGgHomywKrrxLXMT87/9cQ==
        """

    private static let leaf = """
        MIIBzTCCAXOgAwIBAgIBAjAKBggqhkjOPQQDAjAnMSUwIwYDVQQDDBxHYXRld2F5
        IENlcnRpZmljYXRlIFRlc3RzIENBMB4XDTI2MTEwMTAwMDAwMFoXDTI3MDIwMTAw
        MDAwMFowHzEdMBsGA1UEAwwUZ2F0ZXdheS5leGFtcGxlLnRlc3QwWTATBgcqhkjO
        PQIBBggqhkjOPQMBBwNCAAQaz2wdkvnqT2eEwWv5ET1WvkmN99pMamnMcBOX0aOl
        OeAxerZIkZgMKd0kF/LCTHDilx2C2Z+cJ7Z/toXtX1vYo4GXMIGUMAwGA1UdEwEB
        /wQCMAAwDgYDVR0PAQH/BAQDAgeAMBMGA1UdJQQMMAoGCCsGAQUFBwMBMB8GA1Ud
        EQQYMBaCFGdhdGV3YXkuZXhhbXBsZS50ZXN0MB0GA1UdDgQWBBTb2hfdMtHZ+KhG
        0hAxPXdaJtn15DAfBgNVHSMEGDAWgBRWP2V4EIUtnBu7bCETHiuaXCaiXDAKBggq
        hkjOPQQDAgNIADBFAiBjKh7VgAdgq3v2+HY0NWVVk6I+ULuA9IR7bKfu5H0IAgIh
        ANMvpg19miop/NMNMGU9teVodcYSzF1JZX+rIOvxnYCq
        """

    private static let wrongUsage = """
        MIIBpDCCAUqgAwIBAgIBAzAKBggqhkjOPQQDAjAoMSYwJAYDVQQDDB1HYXRld2F5
        IE1pc3NpbmcgU2lnbmluZyBVc2FnZTAgFw0yMDAxMDEwMDAwMDBaGA8yMDU1MTIz
        MTAwMDAwMFowKDEmMCQGA1UEAwwdR2F0ZXdheSBNaXNzaW5nIFNpZ25pbmcgVXNh
        Z2UwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAAQcnlUSYoYWJ9dIf9JxA8+M47wD
        SHeyyd8PzALbGwMEmSWrdm82TWL2VAj2+VD71TaIY50wz2BXEo1XU8E90mjno2Mw
        YTAdBgNVHQ4EFgQU/jvU31V7dqomb2nI5ffKn+oaEb8wHwYDVR0jBBgwFoAU/jvU
        31V7dqomb2nI5ffKn+oaEb8wDwYDVR0TAQH/BAUwAwEB/zAOBgNVHQ8BAf8EBAMC
        AQIwCgYIKoZIzj0EAwIDSAAwRQIhAJYLoW2/VhBsCCTLFVxeW+RSSB4WbYbzhF57
        0JoSmo4GAiBOzeiDYYfflEwDYowCqaug/fiYvqT3uyRCwbJ/jggHew==
        """

    private static let expired = """
        MIIBfDCCASKgAwIBAgIBBDAKBggqhkjOPQQDAjAdMRswGQYDVQQDDBJHYXRld2F5
        IEV4cGlyZWQgQ0EwHhcNMDAwMTAxMDAwMDAwWhcNMDEwMTAxMDAwMDAwWjAdMRsw
        GQYDVQQDDBJHYXRld2F5IEV4cGlyZWQgQ0EwWTATBgcqhkjOPQIBBggqhkjOPQMB
        BwNCAAQcnlUSYoYWJ9dIf9JxA8+M47wDSHeyyd8PzALbGwMEmSWrdm82TWL2VAj2
        +VD71TaIY50wz2BXEo1XU8E90mjno1MwUTAdBgNVHQ4EFgQU/jvU31V7dqomb2nI
        5ffKn+oaEb8wHwYDVR0jBBgwFoAU/jvU31V7dqomb2nI5ffKn+oaEb8wDwYDVR0T
        AQH/BAUwAwEB/zAKBggqhkjOPQQDAgNIADBFAiAw4w4LXWBD39bOy12ejS1mTWhu
        F1Vp+TOQl0/WiLxt8wIhAJzQX3NT1pH78G/gcQwxzqTyxOntOWbcANnfbyWeWr01
        """

    private static let future = """
        MIIBfzCCASSgAwIBAgIBBTAKBggqhkjOPQQDAjAcMRowGAYDVQQDDBFHYXRld2F5
        IEZ1dHVyZSBDQTAiGA8yMDUwMDEwMTAwMDAwMFoYDzIwNjAwMTAxMDAwMDAwWjAc
        MRowGAYDVQQDDBFHYXRld2F5IEZ1dHVyZSBDQTBZMBMGByqGSM49AgEGCCqGSM49
        AwEHA0IABByeVRJihhYn10h/0nEDz4zjvANId7LJ3w/MAtsbAwSZJat2bzZNYvZU
        CPb5UPvVNohjnTDPYFcSjVdTwT3SaOejUzBRMB0GA1UdDgQWBBT+O9TfVXt2qiZv
        acjl98qf6hoRvzAfBgNVHSMEGDAWgBT+O9TfVXt2qiZvacjl98qf6hoRvzAPBgNV
        HRMBAf8EBTADAQH/MAoGCCqGSM49BAMCA0kAMEYCIQD11clB7uLox5oyy25YFd1L
        fchFWdnYDk1+txJlo8s2bgIhAK/d2MP98mKy0X0BYCPyL1deSc9xQIMHAePcvCMo
        hoYO
        """
}
