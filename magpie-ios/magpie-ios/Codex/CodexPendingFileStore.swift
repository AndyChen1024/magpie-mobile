#if os(iOS) && canImport(MagpieShared)
import CryptoKit
import Foundation
@preconcurrency import MagpieShared

/// Each authenticated host has its own slot. The record itself uses the KMP format.
final class CodexPendingFileStore: NSObject, CodexPendingStore {
    private let directory: URL
    private let file: URL

    init(hostIdentity: String, directory: URL = URL.applicationSupportDirectory.appendingPathComponent("CodexPending", isDirectory: true)) {
        self.directory = directory
        let digest = SHA256.hash(data: Data(hostIdentity.utf8)).map { String(format: "%02x", $0) }.joined()
        file = directory.appendingPathComponent(digest, isDirectory: false)
    }

    nonisolated func load(completionHandler: @escaping (CodexPendingSend?, (any Error)?) -> Void) {
        // CodexController uses Dispatchers.Main.immediate for all store calls.
        MainActor.assumeIsolated {
            do { completionHandler(try readRecord(), nil) }
            catch { completionHandler(nil, error) }
        }
    }

    nonisolated func save(pending: CodexPendingSend, completionHandler: @escaping ((any Error)?) -> Void) {
        MainActor.assumeIsolated {
            do {
                try writeRecord(pending)
                completionHandler(nil)
            } catch { completionHandler(error) }
        }
    }

    nonisolated func clear(completionHandler: @escaping ((any Error)?) -> Void) {
        MainActor.assumeIsolated {
            do {
                try removeRecord()
                completionHandler(nil)
            } catch { completionHandler(error) }
        }
    }

    func readRecord() throws -> CodexPendingSend? {
        do {
            let encoded = try String(contentsOf: file, encoding: .utf8)
            guard let pending = CodexProtocolKt.decodeCodexPendingSend(stored: encoded) else {
                throw CocoaError(.fileReadCorruptFile)
            }
            return pending
        } catch let error as CocoaError where error.code == .fileReadNoSuchFile {
            return nil
        }
    }

    func writeRecord(_ pending: CodexPendingSend) throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var location = directory
        var attributes = URLResourceValues()
        attributes.isExcludedFromBackup = true
        try location.setResourceValues(attributes)
        try Data(pending.encode().utf8).write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    func removeRecord() throws {
        do { try FileManager.default.removeItem(at: file) }
        catch let error as CocoaError where error.code == .fileNoSuchFile {}
    }
}
#endif
