import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

enum MagpieAppearance: String, CaseIterable, Identifiable {
    case system, light, dark

    var id: Self { self }

    var title: String {
        switch self {
        case .system: String(localized: "System")
        case .light: String(localized: "Light")
        case .dark: String(localized: "Dark")
        }
    }

    var colorScheme: ColorScheme? {
        switch self {
        case .system: nil
        case .light: .light
        case .dark: .dark
        }
    }
}

struct ContentView: View {
    @AppStorage("magpie.appearance") private var appearance = MagpieAppearance.system
    @Environment(\.scenePhase) private var scenePhase
    @State private var backgrounded = false
    @ObservedObject private var usage: UsageWorkspace
    @StateObject private var navigator = WorkbenchNavigator()
    #if os(iOS)
    @StateObject private var phone = ContentView.makePhone()
    #endif

    init(usage: UsageWorkspace) {
        self.usage = usage
    }

    #if os(iOS)
    /// Debug fixture runs show a scripted Mac and never read the Keychain or open a relay.
    private static func makePhone() -> PhoneWorkspace {
        #if DEBUG && canImport(MagpieShared)
        if CodexFixture.isEnabled { return .scripted(hostName: String(localized: "Fixture Mac")) }
        #endif
        return PhoneWorkspace()
    }
    #endif

    var body: some View {
        MagpieWorkspace(appearance: $appearance, usage: usage, navigator: navigator)
            #if os(iOS)
            .environmentObject(phone)
            .task { if scenePhase == .active { phone.foregrounded() } }
            #endif
            .preferredColorScheme(appearance.colorScheme)
            .task(id: usage.observationID) { await usage.observe() }
            .onValueChange(of: scenePhase) { phase in
                #if os(iOS)
                if phase == .active { phone.foregrounded() }
                if phase == .background { phone.backgrounded() }
                #endif
                if phase == .background { backgrounded = true }
                if phase == .active && backgrounded {
                    backgrounded = false
                    usage.foregrounded()
                }
            }
    }
}

/// Two root pages, Sessions and Usage, under one host bar. Everything else opens above
/// them from the host button or Manage and closes back to where it was opened. Both roots
/// stay mounted once shown, so list positions and an open thread survive switching.
private struct MagpieWorkspace: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.horizontalSizeClass) private var horizontalSize
    @Environment(\.verticalSizeClass) private var verticalSize
    @Environment(\.dynamicTypeSize) private var typeSize

    @Binding var appearance: MagpieAppearance
    @ObservedObject var usage: UsageWorkspace
    @ObservedObject var navigator: WorkbenchNavigator
    #if os(iOS)
    @EnvironmentObject private var phone: PhoneWorkspace
    #if canImport(MagpieShared)
    @StateObject private var codex = MagpieWorkspace.makeCodex()
    #endif
    #endif
    @State private var agents = DemoAgent.samples
    @State private var profiles: [DemoProfile] = []

    private var theme: MagpieTheme {
        MagpieTheme(isDark: colorScheme == .dark)
    }

    /// A wide and tall window lists the roots and Manage in a sidebar. Narrow or short ones use a bottom bar.
    private var wide: Bool {
        horizontalSize == .regular && verticalSize == .regular
    }

    /// An open Codex thread brings its own header and composer.
    private var immersive: Bool {
        #if os(iOS) && canImport(MagpieShared)
        navigator.root == .sessions && codex.showsThread
        #else
        false
        #endif
    }

    var body: some View {
        HStack(spacing: 0) {
            if wide {
                sidebar
                Rectangle().fill(theme.line).frame(width: 1).ignoresSafeArea().accessibilityHidden(true)
            }
            VStack(spacing: 0) {
                if !immersive { topBar }
                roots
                if !wide && !immersive { tabBar }
            }
        }
        .foregroundStyle(theme.ink)
        .tint(theme.ink)
        .background(theme.background.ignoresSafeArea())
        .accessibilityHidden(showsRootCompletion)
        .sheet(item: $navigator.sheet) { sheet in
            sheetContent(sheet)
                .foregroundStyle(theme.ink)
                .tint(theme.ink)
                #if os(iOS)
                .environmentObject(phone)
                #endif
        }
        #if os(iOS)
        .overlay { rootCompletion }
        .onReceive(phone.$owner) { navigator.hostChanged($0?.hostKey) }
        .onValueChange(of: navigator.root) { _ in
            // A field in the root that is now hidden must not keep the keyboard.
            UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
        }
        #if canImport(MagpieShared)
        .task { attachCodex() }
        #endif
        #endif
        .environment(\.workbench, actions)
        .environment(\.magpieTheme, theme)
    }

    private var actions: WorkbenchActions {
        #if os(iOS)
        WorkbenchActions(
            openPhone: { [navigator] in navigator.openPhone() },
            completePairing: { [navigator, phone] page, done in
                navigator.completePairing(page, hostKey: done.owner.hostKey)
                phone.consumePairingCompletion(done.id)
            },
            phonePageVisible: { [navigator] in navigator.phonePage(visible: $0) }
        )
        #else
        WorkbenchActions()
        #endif
    }

    // MARK: Roots

    /// A tab view without its own bar keeps each root's state while only the shown one is
    /// on screen and in the accessibility tree. Usage is built the first time it shows.
    private var roots: some View {
        TabView(selection: Binding(get: { navigator.root }, set: { _ in })) {
            sessionsRoot
                .tag(RootPage.sessions)
                .rootTab()
            usageRoot
                .tag(RootPage.usage)
                .rootTab()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    @ViewBuilder
    private var sessionsRoot: some View {
        #if os(iOS) && canImport(MagpieShared)
        CodexSessionsPage(workspace: codex, phone: phone, onOpenPhone: navigator.openPhone,
                          onOpenDemo: { navigator.openDemo(.sessions) })
            .frame(maxWidth: 680, maxHeight: .infinity)
            .frame(maxWidth: .infinity)
        #else
        // Builds without the shared controller offer only the labelled samples.
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Text("Sessions").font(.largeTitle.weight(.bold)).accessibilityAddTraits(.isHeader)
                MagpieMessage(title: String(localized: "Connect a Mac"),
                              message: String(localized: "Pair this phone with a Mac to continue its Codex sessions here."),
                              icon: "desktopcomputer")
                Button("View demo sessions") { navigator.openDemo(.sessions) }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("codex_demo")
            }
            .padding(16)
            .frame(maxWidth: 680)
            .frame(maxWidth: .infinity)
        }
        #endif
    }

    @ViewBuilder
    private var usageRoot: some View {
        #if os(iOS)
        PairedUsagePage(workspace: usage, phone: phone, visible: navigator.root == .usage,
                        onOpenPhone: navigator.openPhone,
                        onOpenManual: { navigator.openManage(.manualUsage) },
                        onOpenDemo: { navigator.openDemo(.usage) })
        #else
        ScrollView {
            UsagePage(workspace: usage)
                .padding(16)
                .frame(maxWidth: 680)
                .frame(maxWidth: .infinity)
        }
        #endif
    }

    #if os(iOS) && canImport(MagpieShared)
    private static func makeCodex() -> CodexSessionsWorkspace {
        #if DEBUG
        if CodexFixture.isEnabled { return CodexFixture.workspace() }
        #endif
        return CodexSessionsWorkspace()
    }

    /// Follows the paired Mac. A Debug fixture run is connected to its scripted Mac instead.
    private func attachCodex() {
        #if DEBUG
        if CodexFixture.isEnabled {
            codex.apply(status: .connected, session: CodexFixture.relay, owner: CodexFixture.owner)
            return
        }
        #endif
        codex.bindPhone(phone)
    }
    #endif

    // MARK: Bars

    private var topBar: some View {
        HStack(spacing: 6) {
            Image("MagpieMobileMark")
                .resizable()
                .scaledToFit()
                .frame(width: 19, height: 19)
                .accessibilityHidden(true)
            #if os(iOS)
            // The Mac's name takes the width first; the spacer only gets what is left.
            HostButton(chip: HostChip(phone), action: navigator.openPhone)
                .layoutPriority(1)
            #else
            Text("magpie").font(.headline)
            #endif
            Spacer(minLength: 8)
            if !wide {
                Button {
                    navigator.openManage()
                } label: {
                    // At accessibility sizes the Mac's name needs the width. VoiceOver still reads "Manage".
                    Group {
                        if typeSize.isAccessibilitySize {
                            Label("Manage", systemImage: "line.3.horizontal").labelStyle(.iconOnly)
                        } else {
                            Label("Manage", systemImage: "line.3.horizontal")
                        }
                    }
                    .font(.subheadline.weight(.medium))
                    .padding(.horizontal, 8)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .fixedSize()
                .accessibilityIdentifier("manage")
            }
        }
        .padding(.leading, 12)
        .padding(.trailing, 8)
        .frame(minHeight: 48)
    }

    private var tabBar: some View {
        VStack(spacing: 0) {
            MagpieDivider()
            HStack(spacing: 0) {
                ForEach(RootPage.allCases, id: \.self) { page in
                    tabButton(page)
                }
            }
            .padding(.horizontal, 4)
            .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
        }
        .background(theme.background.ignoresSafeArea(edges: .bottom))
    }

    private func tabButton(_ page: RootPage) -> some View {
        let selected = navigator.root == page
        return Button {
            navigator.choose(page)
        } label: {
            VStack(spacing: 4) {
                Image(systemName: page.icon)
                    .font(.system(size: 19, weight: .medium))
                    .frame(height: 21)
                    .accessibilityHidden(true)
                Text(page.title)
                    .font(.caption.weight(.medium))
                    .lineLimit(1)
                    .minimumScaleFactor(0.75)
            }
            .frame(maxWidth: .infinity, minHeight: 50)
            .contentShape(Rectangle())
            .foregroundStyle(selected ? theme.ink : theme.muted)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier("tab-\(page.rawValue)")
    }

    private var sidebar: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 2) {
                ForEach(RootPage.allCases, id: \.self) { page in
                    let selected = navigator.root == page
                    sidebarRow(page.title, icon: page.icon, selected: selected, id: "tab-\(page.rawValue)") {
                        navigator.choose(page)
                    }
                }
                Text("Manage")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(theme.muted)
                    .padding(.horizontal, 12)
                    .padding(.top, 16)
                    .padding(.bottom, 4)
                    .accessibilityAddTraits(.isHeader)
                ForEach(MagpiePage.workspace + MagpiePage.extensions + MagpiePage.connections + [.settings]) { page in
                    sidebarRow(page.title, icon: page.icon, selected: false, id: "manage-\(page.rawValue)", badge: page.badge) {
                        navigator.openManage(page)
                    }
                }
            }
            .padding(8)
        }
        .frame(width: 248)
    }

    private func sidebarRow(
        _ title: String, icon: String, selected: Bool, id: String, badge: String? = nil, action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            HStack(spacing: 10) {
                Image(systemName: icon).frame(width: 22).accessibilityHidden(true)
                Text(title).frame(maxWidth: .infinity, alignment: .leading)
                if let badge { MagpieBadge(text: badge) }
            }
            .font(.subheadline.weight(selected ? .semibold : .regular))
            .padding(.horizontal, 12)
            .frame(minHeight: 44)
            .contentShape(Rectangle())
            .background {
                if selected { RoundedRectangle(cornerRadius: 8).fill(theme.control) }
            }
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier(id)
    }

    // MARK: Pages above the roots

    @ViewBuilder
    private func sheetContent(_ sheet: WorkbenchNavigator.Sheet) -> some View {
        switch sheet {
        case .phone:
            #if os(iOS)
            PhoneConnectionSheet(phone: phone)
            #else
            EmptyView()
            #endif
        case .manage:
            ManageSheet(path: $navigator.managePath, appearance: $appearance, agents: $agents, profiles: $profiles,
                        usage: usage)
        case .demoSessions:
            DemoSheet(title: String(localized: "Demo sessions")) { SessionsPage() }
        case .demoUsage:
            DemoSheet(title: String(localized: "Demo usage")) { UsageDemoPage() }
        }
    }

    private var showsRootCompletion: Bool {
        #if os(iOS)
        navigator.sheet == nil && navigator.visiblePhonePages == 0 && phone.pairingCompletion != nil
        #else
        false
        #endif
    }

    #if os(iOS)
    /// A pairing that finished after Connect Phone closed is answered over the root.
    @ViewBuilder
    private var rootCompletion: some View {
        if showsRootCompletion, let done = phone.pairingCompletion {
            PairingCompletionDialog(completion: done, onChoose: { actions.completePairing($0, done) },
                                    onLater: { phone.consumePairingCompletion(done.id) })
        }
    }
    #endif
}

/// The Manage directory. Its pages push here and pop back to it.
private struct ManageSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.magpieTheme) private var theme
    #if os(iOS)
    @EnvironmentObject private var phone: PhoneWorkspace
    #endif
    @Binding var path: [MagpiePage]
    @Binding var appearance: MagpieAppearance
    @Binding var agents: [DemoAgent]
    @Binding var profiles: [DemoProfile]
    let usage: UsageWorkspace

    var body: some View {
        NavigationStack(path: $path) {
            List {
                section("Workspace", MagpiePage.workspace)
                section("Routing and extensions", MagpiePage.extensions)
                section("Connections", MagpiePage.connections)
                section("Settings", [.settings])
            }
            .scrollContentBackground(.hidden)
            .background(theme.background.ignoresSafeArea())
            .navigationTitle("Manage")
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar { closeButton }
            .navigationDestination(for: MagpiePage.self) { page in
                destination(page)
                    .toolbar { closeButton }
            }
        }
    }

    /// Closes Manage from any of its pages, back to the root it opened over.
    private var closeButton: some ToolbarContent {
        ToolbarItem(placement: .confirmationAction) {
            Button("Done") { dismiss() }
                .accessibilityIdentifier("manage-done")
        }
    }

    private func section(_ title: LocalizedStringKey, _ pages: [MagpiePage]) -> some View {
        Section {
            ForEach(pages) { page in
                NavigationLink(value: page) {
                    HStack(spacing: 8) {
                        Label(page.title, systemImage: page.icon)
                        Spacer(minLength: 8)
                        if let badge = page.badge { MagpieBadge(text: badge) }
                    }
                }
                .listRowBackground(theme.card)
                .accessibilityIdentifier("manage-\(page.rawValue)")
            }
        } header: {
            Text(title)
        }
    }

    @ViewBuilder
    private func destination(_ page: MagpiePage) -> some View {
        switch page {
        case .phoneConnection:
            #if os(iOS)
            PhoneConnectionScreen(phone: phone, onLeave: { if !path.isEmpty { path.removeLast() } })
            #else
            EmptyView()
            #endif
        case .manualUsage:
            ManualUsagePage(workspace: usage)
        default:
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    content(page)
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .padding(.bottom, 24)
                .frame(maxWidth: 680)
                .frame(maxWidth: .infinity)
            }
            .scrollDismissesKeyboard(.interactively)
            .background(theme.background.ignoresSafeArea())
            .navigationTitle(page.title)
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                if let badge = page.badge {
                    ToolbarItem(placement: .primaryAction) { MagpieBadge(text: badge) }
                }
            }
        }
    }

    @ViewBuilder
    private func content(_ page: MagpiePage) -> some View {
        switch page {
        case .agents: AgentPage(agents: $agents, profiles: $profiles)
        case .library: LibraryPage()
        case .providers: ProvidersPage()
        case .routing, .gateway, .masking, .plugins: OverviewPage(page: page)
        case .settings: SettingsPage(appearance: $appearance)
        case .phoneConnection, .manualUsage: EmptyView()
        }
    }
}

/// Sample pages reached only from their labelled entries. Closing returns to the real root.
private struct DemoSheet<Content: View>: View {
    @Environment(\.magpieTheme) private var theme
    let title: String
    @ViewBuilder var content: Content

    var body: some View {
        MagpieDetail(title: title) {
            Text("Sample data for a walkthrough. Nothing here comes from your Mac.")
                .font(.footnote)
                .foregroundStyle(theme.muted)
                .accessibilityIdentifier("demo-hint")
            content
        }
    }
}

private extension View {
    /// The workbench draws its own bottom bar and sidebar.
    func rootTab() -> some View {
        #if os(iOS)
        toolbar(.hidden, for: .tabBar)
        #else
        self
        #endif
    }
}

private struct MagpieContentPreview: PreviewProvider {
    static var previews: some View {
        ContentView(usage: UsageWorkspace())
    }
}
