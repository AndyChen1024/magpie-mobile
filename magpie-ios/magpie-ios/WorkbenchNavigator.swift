import Combine
import SwiftUI

/// Pages under Manage. Each opens above the current root page and goes back to it.
enum MagpiePage: String, Identifiable, Hashable {
    case agents, library, providers, routing, gateway, masking, plugins
    case phoneConnection, manualUsage, settings

    var id: String { rawValue }

    static let workspace: [Self] = [.agents, .library, .providers]
    static let extensions: [Self] = [.routing, .gateway, .masking, .plugins]
    #if os(iOS)
    static let connections: [Self] = [.phoneConnection, .manualUsage]
    #else
    static let connections: [Self] = [.manualUsage]
    #endif

    var title: String {
        switch self {
        case .agents: "Agent"
        case .library: String(localized: "Library")
        case .providers: String(localized: "Providers")
        case .routing: String(localized: "Routing")
        case .gateway: String(localized: "Gateway")
        case .masking: String(localized: "Redaction")
        case .plugins: String(localized: "Plugins")
        case .phoneConnection: String(localized: "Connect Phone")
        case .manualUsage: String(localized: "Manual HTTPS usage")
        case .settings: String(localized: "Settings")
        }
    }

    var icon: String {
        switch self {
        case .agents: "terminal"
        case .library: "book.closed"
        case .providers: "key.horizontal"
        case .routing: "arrow.triangle.branch"
        case .gateway: "server.rack"
        case .masking: "shield"
        case .plugins: "puzzlepiece.extension"
        case .phoneConnection: "iphone"
        case .manualUsage: "network"
        case .settings: "gearshape"
        }
    }

    /// Marks pages backed by sample data, or with nothing from the host yet.
    var badge: String? {
        switch self {
        case .agents, .library, .providers: String(localized: "Demo data")
        case .routing, .gateway, .masking, .plugins: String(localized: "Not connected")
        case .phoneConnection, .manualUsage, .settings: nil
        }
    }
}

/// Which root page shows and what is open above it.
///
/// The root page is remembered per Mac, and only when the person picks it: a root tab, or
/// the answer to a finished pairing. A pick made before the Mac is known is kept here and
/// saved once it is, winning over the page saved earlier. Automatic changes never save.
@MainActor
final class WorkbenchNavigator: ObservableObject {
    enum Sheet: String, Identifiable {
        case phone, manage, demoSessions, demoUsage
        var id: String { rawValue }
    }

    @Published private(set) var root = RootPage.sessions
    @Published var sheet: Sheet?
    @Published var managePath: [MagpiePage] = []
    /// Connect Phone pages on screen. They answer a finished pairing themselves.
    @Published private(set) var visiblePhonePages = 0

    private let preferences: WorkbenchPreferences
    private var hostKey: String?
    private var earlyChoice: RootPage?
    private var appliedHost: String?

    init(preferences: WorkbenchPreferences? = nil) {
        self.preferences = preferences ?? WorkbenchPreferences()
    }

    // Avoid the back-deployed isolated deinitializer on older iOS runtimes.
    nonisolated deinit {}

    /// The person tapped a root tab.
    func choose(_ page: RootPage) {
        root = page
        if let hostKey {
            preferences.setRootPage(page, hostKey: hostKey)
        } else {
            earlyChoice = page
        }
    }

    /// The saved pairing's Mac became known or changed. Its page is applied once per Mac.
    func hostChanged(_ key: String?) {
        hostKey = key
        guard let key, appliedHost != key else { return }
        appliedHost = key
        if let early = earlyChoice {
            earlyChoice = nil
            preferences.setRootPage(early, hostKey: key)
        } else if let saved = preferences.rootPage(hostKey: key) {
            root = saved
        }
    }

    /// The person answered a finished pairing. That Mac opens on this page from now on.
    func completePairing(_ page: RootPage, hostKey key: String) {
        preferences.setRootPage(page, hostKey: key)
        appliedHost = key
        earlyChoice = nil
        sheet = nil
        managePath = []
        root = page
    }

    func openPhone() {
        sheet = .phone
    }

    /// Opens Manage, optionally at one of its pages.
    func openManage(_ page: MagpiePage? = nil) {
        managePath = page.map { [$0] } ?? []
        sheet = .manage
    }

    func openDemo(_ page: RootPage) {
        sheet = page == .sessions ? .demoSessions : .demoUsage
    }

    func phonePage(visible: Bool) {
        visiblePhonePages = max(0, visiblePhonePages + (visible ? 1 : -1))
    }
}

/// Navigation that deeper pages trigger without owning the navigator.
struct WorkbenchActions {
    var openPhone: () -> Void = {}
    var completePairing: (RootPage, PairingCompletion) -> Void = { _, _ in }
    var phonePageVisible: (Bool) -> Void = { _ in }
}

extension EnvironmentValues {
    @Entry var workbench = WorkbenchActions()
}
