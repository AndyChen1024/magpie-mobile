#if os(iOS) && canImport(MagpieShared)
import Foundation
@preconcurrency import MagpieShared

/// Each Mac and device identity has its own slot. The record itself uses the KMP format.
///
/// Before slots were per device, a record was named by the Mac alone. Such a record can't be
/// matched to the device the Mac looks it up by, so it stays on disk and makes `load` fail.
/// The shared controller then blocks sending until the person checks the Mac and removes it.
/// It is never moved to whichever device or Mac connects next.
final class CodexPendingFileStore: NSObject, CodexPendingStore {
    enum StoreError: Error {
        /// A record from before per-device slots exists for this Mac.
        case unattributed
    }

    private let directory: URL
    private let file: URL
    private let legacyFile: URL

    convenience init(owner: PhoneOwner, directory: URL = CodexPendingFileStore.defaultDirectory) {
        self.init(hostIdentity: owner.hostIdentity, deviceKey: owner.deviceKey, directory: directory)
    }

    init(hostIdentity: String, deviceKey: String, directory: URL = CodexPendingFileStore.defaultDirectory) {
        let owner = PhoneOwner(hostIdentity: hostIdentity, deviceKey: deviceKey)
        self.directory = directory
        file = directory.appendingPathComponent(owner.storageKey, isDirectory: false)
        legacyFile = directory.appendingPathComponent(owner.hostKey, isDirectory: false)
    }

    static var defaultDirectory: URL {
        URL.applicationSupportDirectory.appendingPathComponent("CodexPending", isDirectory: true)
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
        if FileManager.default.fileExists(atPath: legacyFile.path) { throw StoreError.unattributed }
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

    /// Removes this owner's record and any unattributed one for the same Mac. While an
    /// unattributed record exists nothing can be sent or settled, so only the person's
    /// explicit removal reaches this with one present.
    func removeRecord() throws {
        for url in [file, legacyFile] {
            do { try FileManager.default.removeItem(at: url) }
            catch let error as CocoaError where error.code == .fileNoSuchFile {}
        }
    }
}
#endif
