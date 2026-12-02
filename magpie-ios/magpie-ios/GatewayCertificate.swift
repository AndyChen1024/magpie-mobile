import Foundation
import Security

nonisolated struct GatewayCertificate: Equatable, Sendable {
    enum ImportError: LocalizedError {
        case invalidSize
        case malformedCertificate
        case notCertificateAuthority
        case outsideValidityPeriod
        case notFileURL

        var errorDescription: String? {
            switch self {
            case .invalidSize: String(localized: "Choose a certificate file between 1 byte and 16 KiB.")
            case .malformedCertificate: String(localized: "Choose a file containing one X.509 certificate in PEM or DER format.")
            case .notCertificateAuthority: String(localized: "Choose a CA certificate authorized to sign certificates.")
            case .outsideValidityPeriod: String(localized: "The CA certificate is expired or is not yet valid.")
            case .notFileURL: String(localized: "Choose a certificate from a file.")
            }
        }
    }

    private static let maximumBytes = 16 * 1024
    let der: Data
    private let validity: ClosedRange<Date>

    init(_ data: Data) throws {
        guard (1...Self.maximumBytes).contains(data.count) else { throw ImportError.invalidSize }
        let der = try Self.decode(data)
        guard SecCertificateCreateWithData(nil, der as CFData) != nil else {
            throw ImportError.malformedCertificate
        }
        let validity = try Self.readCAValidity(der)
        guard validity.contains(Date()) else { throw ImportError.outsideValidityPeriod }
        self.der = der
        self.validity = validity
    }

    static func read(from url: URL) throws -> Self {
        guard url.isFileURL else { throw ImportError.notFileURL }
        let securityScoped = url.startAccessingSecurityScopedResource()
        defer { if securityScoped { url.stopAccessingSecurityScopedResource() } }
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        var data = Data()
        while data.count <= maximumBytes {
            guard let chunk = try file.read(upToCount: maximumBytes + 1 - data.count), !chunk.isEmpty else { break }
            data.append(chunk)
        }
        return try Self(data)
    }

    /// Call only for server trust from the configured HTTPS origin, including its port.
    /// Pass the challenge's host unchanged. This configures the supplied trust for this evaluation.
    func evaluates(_ trust: SecTrust, host: String) -> Bool {
        guard !host.isEmpty, validity.contains(Date()),
              let anchor = SecCertificateCreateWithData(nil, der as CFData),
              SecTrustSetPolicies(trust, SecPolicyCreateSSL(true, host as CFString)) == errSecSuccess,
              SecTrustSetAnchorCertificates(trust, [anchor] as CFArray) == errSecSuccess,
              SecTrustSetAnchorCertificatesOnly(trust, true) == errSecSuccess else { return false }
        return SecTrustEvaluateWithError(trust, nil)
    }

    private static func decode(_ data: Data) throws -> Data {
        if data.first == 0x30 { return data }
        let whitespace = CharacterSet(charactersIn: " \t\r\n")
        let begin = "-----BEGIN CERTIFICATE-----"
        let end = "-----END CERTIFICATE-----"
        guard let text = String(data: data, encoding: .ascii)?.trimmingCharacters(in: whitespace),
              text.hasPrefix(begin), text.hasSuffix(end), text.count > begin.count + end.count,
              let der = Data(base64Encoded: text.dropFirst(begin.count).dropLast(end.count)
                .components(separatedBy: whitespace).joined()), !der.isEmpty else {
            throw ImportError.malformedCertificate
        }
        return der
    }

    // Walk only the fields needed for import checks. Security parses the certificate and evaluates the chain.
    private static func readCAValidity(_ der: Data) throws -> ClosedRange<Date> {
        var input = DERReader(Array(der)[...])
        var certificate = DERReader(try input.read(0x30))
        try input.requireEnd()
        var tbs = DERReader(try certificate.read(0x30))
        _ = try certificate.read(0x30) // signature algorithm
        _ = try certificate.read(0x03) // signature value
        try certificate.requireEnd()
        if tbs.nextTag == 0xa0 { _ = try tbs.read(0xa0) } // version
        _ = try tbs.read(0x02) // serialNumber
        _ = try tbs.read(0x30) // signature algorithm
        _ = try tbs.read(0x30) // issuer
        var dates = DERReader(try tbs.read(0x30))
        let notBefore = try dates.readTime()
        let notAfter = try dates.readTime()
        try dates.requireEnd()
        guard notBefore <= notAfter else { throw ImportError.malformedCertificate }
        _ = try tbs.read(0x30) // subject
        _ = try tbs.read(0x30) // subjectPublicKeyInfo
        if tbs.nextTag == 0x81 { _ = try tbs.read(0x81) } // issuerUniqueID
        if tbs.nextTag == 0x82 { _ = try tbs.read(0x82) } // subjectUniqueID
        guard tbs.nextTag == 0xa3 else { throw ImportError.notCertificateAuthority }
        var wrapper = DERReader(try tbs.read(0xa3))
        try tbs.requireEnd()
        var extensions = DERReader(try wrapper.read(0x30))
        try wrapper.requireEnd()
        var isCA: Bool?
        var canSignCertificates: Bool?
        while extensions.nextTag != nil {
            var entry = DERReader(try extensions.read(0x30))
            let oid = try entry.read(0x06)
            if entry.nextTag == 0x01 { _ = try entry.readBoolean() } // critical
            var value = DERReader(try entry.read(0x04))
            try entry.requireEnd()
            switch Array(oid) {
            case [0x55, 0x1d, 0x13]: // basicConstraints
                guard isCA == nil else { throw ImportError.malformedCertificate }
                var constraints = DERReader(try value.read(0x30))
                try value.requireEnd()
                let ca = constraints.nextTag == 0x01 ? try constraints.readBoolean() : false
                if constraints.nextTag == 0x02 {
                    let pathLength = try constraints.read(0x02)
                    guard ca, let first = pathLength.first, first < 0x80,
                          first != 0 || (pathLength.dropFirst().first ?? 0x80) >= 0x80 else {
                        throw ImportError.malformedCertificate
                    }
                }
                try constraints.requireEnd()
                isCA = ca
            case [0x55, 0x1d, 0x0f]: // keyUsage
                guard canSignCertificates == nil else { throw ImportError.malformedCertificate }
                let usage = try value.read(0x03)
                try value.requireEnd()
                guard usage.count >= 2, let unused = usage.first, unused < 8, let last = usage.last,
                      last & UInt8((1 << Int(unused)) - 1) == 0 else {
                    throw ImportError.malformedCertificate
                }
                canSignCertificates = usage[usage.startIndex + 1] & 0x04 != 0
            default:
                break
            }
        }
        guard isCA == true, canSignCertificates != false else { throw ImportError.notCertificateAuthority }
        return notBefore...notAfter
    }
}

private nonisolated struct DERReader {
    private var bytes: ArraySlice<UInt8>
    var nextTag: UInt8? { bytes.first }

    init(_ bytes: ArraySlice<UInt8>) { self.bytes = bytes }

    mutating func read(_ tag: UInt8) throws -> ArraySlice<UInt8> {
        guard bytes.popFirst() == tag, let firstLength = bytes.popFirst() else {
            throw GatewayCertificate.ImportError.malformedCertificate
        }
        var length = Int(firstLength)
        if firstLength >= 0x80 {
            // Two length octets cover every possible value in a 16 KiB input.
            let lengthBytes = Int(firstLength & 0x7f)
            guard (1...2).contains(lengthBytes), bytes.count >= lengthBytes, bytes.first != 0 else {
                throw GatewayCertificate.ImportError.malformedCertificate
            }
            length = bytes.prefix(lengthBytes).reduce(0) { ($0 << 8) | Int($1) }
            bytes = bytes.dropFirst(lengthBytes)
            guard length >= 128 else { throw GatewayCertificate.ImportError.malformedCertificate }
        }
        guard length <= bytes.count else { throw GatewayCertificate.ImportError.malformedCertificate }
        let value = bytes.prefix(length)
        bytes = bytes.dropFirst(length)
        return value
    }

    func requireEnd() throws {
        guard bytes.isEmpty else { throw GatewayCertificate.ImportError.malformedCertificate }
    }

    mutating func readBoolean() throws -> Bool {
        let value = try read(0x01)
        guard value.count == 1, let byte = value.first, byte == 0 || byte == 0xff else {
            throw GatewayCertificate.ImportError.malformedCertificate
        }
        return byte == 0xff
    }

    mutating func readTime() throws -> Date {
        let time: ArraySlice<UInt8>
        let yearDigits: Int
        switch nextTag {
        case 0x17:
            time = try read(0x17)
            yearDigits = 2
        case 0x18:
            time = try read(0x18)
            yearDigits = 4
        default:
            throw GatewayCertificate.ImportError.malformedCertificate
        }
        guard time.count == yearDigits + 11, time.last == 0x5a,
              time.dropLast().allSatisfy({ (0x30...0x39).contains($0) }) else {
            throw GatewayCertificate.ImportError.malformedCertificate
        }
        let digits = time.dropLast().map { Int($0 - 0x30) }
        var year = digits.prefix(yearDigits).reduce(0) { $0 * 10 + $1 }
        if yearDigits == 2 { year += year < 50 ? 2000 : 1900 }
        func pair(_ offset: Int) -> Int {
            digits[yearDigits + offset] * 10 + digits[yearDigits + offset + 1]
        }
        let components = DateComponents(year: year, month: pair(0), day: pair(2),
                                        hour: pair(4), minute: pair(6), second: pair(8))
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .gmt
        guard year > 0, components.isValidDate(in: calendar), let date = calendar.date(from: components) else {
            throw GatewayCertificate.ImportError.malformedCertificate
        }
        return date
    }
}
