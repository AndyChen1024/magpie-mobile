import Foundation

/// The two places the phone opens on: the paired Mac's sessions or its usage.
nonisolated enum RootPage: String, CaseIterable, Sendable {
    case sessions, usage

    var title: String {
        switch self {
        case .sessions: String(localized: "Sessions")
        case .usage: String(localized: "Usage")
        }
    }

    var icon: String {
        switch self {
        case .sessions: "bubble.left"
        case .usage: "chart.bar"
        }
    }
}

/// The Codex thread the person last opened on a Mac.
protocol CodexThreadMemory: AnyObject {
    func lastThread(hostKey: String) -> String?
    func rememberThread(_ threadID: String, hostKey: String)
    func forgetThread(hostKey: String)
}

/// Per-Mac choices that outlive the process. Keys use the digest of the trusted Mac
/// (`PhoneOwner.hostKey`), never its name or address. Only explicit choices are written.
final class WorkbenchPreferences: CodexThreadMemory {
    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    // Avoid the isolated deinit crash on older Swift runtimes (Swift #88036).
    nonisolated deinit {}

    func rootPage(hostKey: String) -> RootPage? {
        defaults.string(forKey: "root.\(hostKey)").flatMap(RootPage.init(rawValue:))
    }

    func setRootPage(_ page: RootPage, hostKey: String) {
        if rootPage(hostKey: hostKey) != page { defaults.set(page.rawValue, forKey: "root.\(hostKey)") }
    }

    func lastThread(hostKey: String) -> String? {
        defaults.string(forKey: "codex.thread.\(hostKey)")
    }

    func rememberThread(_ threadID: String, hostKey: String) {
        if lastThread(hostKey: hostKey) != threadID { defaults.set(threadID, forKey: "codex.thread.\(hostKey)") }
    }

    func forgetThread(hostKey: String) {
        defaults.removeObject(forKey: "codex.thread.\(hostKey)")
    }
}
