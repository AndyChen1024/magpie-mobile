import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

#if os(iOS)
/// The Usage root. It always reads the paired Mac; manual HTTPS and samples open elsewhere.
struct PairedUsagePage: View {
    @Environment(\.magpieTheme) private var theme
    @ObservedObject var workspace: UsageWorkspace
    @ObservedObject var phone: PhoneWorkspace
    /// Usage is the root on screen. Only then does it start reading the Mac.
    let visible: Bool
    let onOpenPhone: () -> Void
    let onOpenManual: () -> Void
    let onOpenDemo: () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                header
                if let session = boundSession {
                    let name = phone.host.flatMap { $0.hostID == session.hostID ? $0.displayName : nil }
                    UsagePage(workspace: workspace, pairedHostName: name ?? phone.lastHostName ?? "Mac", phone: phone)
                        .id(ObjectIdentifier(session))
                } else {
                    pairedConnection
                    Button("View Demo Usage", action: onOpenDemo)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("usage-demo")
                    Button("Other connection: Manual HTTPS", action: onOpenManual)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("usage-open-manual")
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
            .padding(.bottom, 24)
            .frame(maxWidth: 680)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .accessibilityIdentifier("usage-root")
        #if canImport(MagpieShared)
        .onAppear { sync(phone.session) }
        .onValueChange(of: visible) { _ in sync(phone.session) }
        .onValueChange(of: workspace.showsManual) { _ in sync(phone.session) }
        .onReceive(phone.$session) { sync($0) }
        #endif
    }

    private var boundSession: PhoneRelay? {
        guard let session = phone.session, workspace.source == .paired,
              workspace.pairedIdentity == ObjectIdentifier(session) else { return nil }
        return session
    }

    private var header: some View {
        ViewThatFits(in: .horizontal) {
            HStack(alignment: .center) { title; Spacer(minLength: 8); controls }
            VStack(alignment: .leading, spacing: 4) { title; controls }
        }
    }

    private var title: some View {
        Text("Usage")
            .font(.largeTitle.weight(.bold))
            .accessibilityAddTraits(.isHeader)
    }

    @ViewBuilder
    private var controls: some View {
        if boundSession != nil {
            HStack(spacing: 4) {
                UsageRangePicker(range: Binding(get: { workspace.range }, set: { workspace.select($0) }))
                Button(action: workspace.refresh) {
                    Label("Refresh", systemImage: "arrow.clockwise").labelStyle(.iconOnly)
                }
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
                .buttonStyle(.plain)
                .foregroundStyle(theme.muted)
                .accessibilityIdentifier("usage-refresh")
            }
        }
    }

    @ViewBuilder
    private var pairedConnection: some View {
        if phone.isScripted {
            MagpieMessage(title: String(localized: "Sample mode does not connect to a Mac"),
                          message: String(localized: "This run shows scripted Codex sessions only. Pairing, usage and Manual HTTPS are off, and nothing is read from or sent to your Mac."),
                          icon: "testtube.2")
                .accessibilityIdentifier("usage-fixture")
        } else {
            pairedStatus
        }
    }

    @ViewBuilder
    private var pairedStatus: some View {
        switch phone.status {
        case .restoring:
            ProgressView("Restoring connection…")
                .frame(maxWidth: .infinity)
                .padding(.vertical, 24)
                .accessibilityIdentifier("usage-restoring")
        case .unpaired:
            MagpieMessage(title: String(localized: "Connect a Mac"),
                          message: String(localized: "Pair this phone with your Mac to view usage."), icon: "link")
            Button(action: onOpenPhone) {
                Text("Open Connect Phone").foregroundStyle(theme.background)
            }
            .buttonStyle(.borderedProminent)
            .controlSize(.large)
            .accessibilityIdentifier("usage-open-pairing")
        case .authorizationExpired:
            MagpieMessage(title: String(localized: "Pair again"),
                          message: String(localized: "This Mac no longer authorizes this device. Scan a new pairing code to continue."),
                          icon: "lock")
            Button(action: onOpenPhone) {
                Text("Scan Again").foregroundStyle(theme.background)
            }
            .buttonStyle(.borderedProminent)
            .controlSize(.large)
            .accessibilityIdentifier("usage-open-pairing")
        case .connecting, .connected:
            ProgressView("Connecting to Mac…")
                .frame(maxWidth: .infinity)
                .padding(.vertical, 24)
        case .disconnected:
            MagpieMessage(title: String(localized: "Paired Mac"),
                          message: String(localized: "The paired Mac is offline."), icon: "wifi.slash")
            Button("Reconnect", action: phone.reconnect)
                .buttonStyle(.bordered)
                .frame(minHeight: 44)
                .accessibilityIdentifier("usage-reconnect")
        }
    }

    #if canImport(MagpieShared)
    /// Binds the current connection while Usage shows. A hidden root only drops data from
    /// an older connection, so switching roots or reconnecting never reads usage unasked.
    private func sync(_ session: PhoneRelay?) {
        guard !workspace.showsManual else { return }
        guard visible else {
            if workspace.source != .paired || workspace.pairedIdentity != session.map(ObjectIdentifier.init) {
                workspace.bindPaired(identity: nil, isCurrent: { false }, makeSession: { nil })
            }
            return
        }
        workspace.bindPaired(identity: session.map(ObjectIdentifier.init), isCurrent: { [weak phone] in
            session != nil && phone?.session === session
        }, makeSession: {
            guard let session else { return nil }
            let query = SharedPairedUsageSource(exchange: { type, fields in
                try await session.exchange(type: type, fields: fields, timeout: 8)
            }, isCurrent: { [weak phone] in
                phone?.session === session
            }, onAuthorizationLost: { [weak phone] in
                phone?.authorizationLost(on: session)
            })
            return SharedUsageSession(source: query, range: workspace.range, section: workspace.section)
        })
    }
    #endif
}
#endif

/// Manual HTTPS usage, opened from Manage or the Usage root. Only the saved gateway is read.
struct ManualUsagePage: View {
    @Environment(\.magpieTheme) private var theme
    @ObservedObject var workspace: UsageWorkspace

    var body: some View {
        ScrollView {
            UsagePage(workspace: workspace)
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .padding(.bottom, 24)
                .frame(maxWidth: 680)
                .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(theme.background.ignoresSafeArea())
        .navigationTitle(MagpiePage.manualUsage.title)
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .onAppear { workspace.openManual() }
        .onDisappear { workspace.closeManual() }
    }
}

struct UsagePage: View {
    @Environment(\.magpieTheme) private var theme
    @Environment(\.locale) private var locale

    @ObservedObject var workspace: UsageWorkspace
    /// Set when the rows come from the paired Mac. Its root shows the range menu itself.
    var pairedHostName: String? = nil
    #if os(iOS)
    var phone: PhoneWorkspace? = nil
    #endif
    @State private var showsConnection = false
    @State private var showsDemo = false
    @State private var selected: UsageRequestRow?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if showsDemo {
                Button {
                    showsDemo = false
                } label: {
                    Label("Back to LAN Usage", systemImage: "chevron.left")
                }
                .frame(minHeight: 44)
                Text("Sample data for a walkthrough. Nothing here comes from your Mac.")
                    .font(.footnote)
                    .foregroundStyle(theme.muted)
                UsageDemoPage()
            } else if pairedHostName != nil {
                sections
                readAt
                results
            } else if let origin = workspace.origin {
                connectionHeader(origin)
                sections
                filters
                readAt
                results
            } else {
                disconnected
            }
        }
        .onAppear { if pairedHostName == nil { workspace.restoreIfNeeded() } }
        .onValueChange(of: workspace.observationID) { _ in selected = nil }
        .onValueChange(of: workspace.range) { _ in selected = nil }
        .onValueChange(of: workspace.section) { _ in selected = nil }
        .onValueChange(of: workspace.snapshot.requests) { requests in
            guard let selected else { return }
            if case let .loaded(list) = requests, list.rows.contains(selected) { return }
            self.selected = nil
        }
        .sheet(isPresented: $showsConnection) {
            UsageConnectionForm(workspace: workspace)
        }
        .sheet(item: $selected) { item in requestDetail(item) }
    }

    @ViewBuilder
    private var results: some View {
        switch workspace.section {
        case .overview: overview
        case .requests: requests
        }
    }

    private var disconnected: some View {
        VStack(alignment: .leading, spacing: 12) {
            if let issue = workspace.storageIssue {
                MagpieMessage(title: String(localized: "Could not load the connection"), message: issue.localizedDescription, icon: "lock")
                Button("Retry", action: workspace.retryRestore)
                    .frame(minHeight: 44)
            } else {
                MagpieMessage(
                    title: String(localized: "Connect to a Magpie Host"),
                    message: String(localized: "Use the address and key of a Magpie gateway on your local network to see usage and request details."),
                    icon: "server.rack"
                )
            }

            Button {
                showsConnection = true
            } label: {
                Label("Connection Settings", systemImage: "gearshape")
                    .foregroundStyle(theme.background)
            }
            .buttonStyle(.borderedProminent)
            .controlSize(.large)
            .accessibilityIdentifier("usage-connect")

            Button("View Demo Usage", action: { showsDemo = true })
                .frame(minHeight: 44)
                .accessibilityIdentifier("usage-demo")
        }
    }

    private func connectionHeader(_ origin: UsageOrigin) -> some View {
        MagpieCard {
            Button {
                showsConnection = true
            } label: {
                MagpieRow(title: workspace.isFixture ? String(localized: "Test Data") : String(localized: "Gateway address"),
                          detail: origin.address, icon: "server.rack", showsChevron: true)
                    .padding(.trailing, 4)
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("usage-connect")
        }
    }

    private var sections: some View {
        MagpieSegments(title: String(localized: "Usage Sections"), options: UsageSection.allCases, selection: Binding(
            get: { workspace.section }, set: { workspace.select($0) }
        ), label: \.title)
    }

    private var filters: some View {
        HStack {
            UsageRangePicker(range: Binding(get: { workspace.range }, set: { workspace.select($0) }))
            Spacer()
            Button(action: workspace.refresh) {
                Label("Refresh", systemImage: "arrow.clockwise")
                    .labelStyle(.iconOnly)
            }
            .frame(width: 44, height: 44)
            .contentShape(Rectangle())
            .buttonStyle(.plain)
            .foregroundStyle(theme.muted)
            .accessibilityIdentifier("usage-refresh")
        }
    }

    /// When the visible tab last read successfully. A first read shows only its loading state.
    @ViewBuilder
    private var readAt: some View {
        let snapshot = workspace.snapshot
        let (date, failed): (Date?, Bool) = switch workspace.section {
        case .overview: (snapshot.overviewReadAt, snapshot.overview.failed)
        case .requests: (snapshot.requestsReadAt, snapshot.requests.failed)
        }
        if let date {
            let time = Self.readTime(date, locale: locale)
            Label(failed ? String(localized: "Last successful read before this error: \(time)")
                         : String(localized: "Last successful read: \(time)"), systemImage: "clock")
                .font(.footnote)
                .foregroundStyle(theme.muted)
                .accessibilityIdentifier("usage-read-at")
        }
    }

    static func readTime(_ date: Date, now: Date = .now, locale: Locale = .current, calendar: Calendar = .current) -> String {
        if calendar.isDate(date, inSameDayAs: now) {
            return String(localized: "today \(date.formatted(.dateTime.hour().minute().locale(locale)))")
        }
        return date.formatted(.dateTime.month(.abbreviated).day().hour().minute().locale(locale))
    }

    @ViewBuilder
    private var overview: some View {
        switch workspace.snapshot.overview {
        case .loading:
            loading(String(localized: "Loading overview"))
        case let .loaded(summary):
            overviewCard(summary)
        case .empty:
            MagpieMessage(title: String(localized: "No usage"), message: String(localized: "No calls in this time range."), icon: "chart.bar")
        case let .failed(issue):
            issueCard(issue, retry: workspace.refresh)
        }
    }

    @ViewBuilder
    private var requests: some View {
        switch workspace.snapshot.requests {
        case .loading:
            loading(String(localized: "Loading requests"))
        case let .loaded(list):
            Text("Requests: \(list.rows.count) of \(list.total)")
                .font(.footnote)
                .foregroundStyle(theme.muted)
                .accessibilityIdentifier("usage-request-count")
            LazyVStack(spacing: 8) {
                ForEach(list.rows) { row in
                    MagpieCard {
                        Button {
                            selected = row
                        } label: {
                            let agent = row.agent ?? String(localized: "Agent unavailable")
                            MagpieRow(title: row.model ?? String(localized: "Model unavailable"),
                                      detail: "\(formattedDate(row)) · \(agent) · \(outcome(row) ?? String(localized: "Status unavailable"))",
                                      icon: "doc.text", showsChevron: true)
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("usage-request-\(row.id)")
                    }
                }
            }
            switch list.next {
            case .available:
                Button("Load More", action: workspace.loadMore)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("usage-load-more")
            case .loading:
                loading(String(localized: "Loading more requests"))
            case let .failed(issue):
                issueCard(issue, retry: workspace.loadMore)
            case .finished:
                EmptyView()
            }
        case .empty:
            MagpieMessage(title: String(localized: "No requests"), message: String(localized: "No requests in this time range."), icon: "doc.text")
        case let .failed(issue):
            issueCard(issue, retry: workspace.refresh)
        }
    }

    private func overviewCard(_ summary: UsageSummary) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Label("Number of calls", systemImage: "chart.bar")
                    .font(.subheadline.weight(.semibold))
                Text(summary.calls.formatted(.number.locale(locale)))
                    .font(.largeTitle.weight(.bold).monospacedDigit())
            }
            .foregroundStyle(theme.ink)
            .padding(16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(theme.accent.opacity(0.14), in: RoundedRectangle(cornerRadius: 12))
            .accessibilityElement(children: .combine)

            MagpieCard {
                metric(String(localized: "Input Tokens"), summary.input.formatted(.number.locale(locale)))
                MagpieDivider()
                metric(String(localized: "Output Tokens"), summary.output.formatted(.number.locale(locale)))
                MagpieDivider()
                metric(String(localized: "Errors"), summary.errors.formatted(.number.locale(locale)))
                MagpieDivider()
                metric(String(localized: "Cost"), money(summary.knownCost),
                       detail: summary.unpriced > 0 ? String(localized: "\(summary.unpriced) unpriced requests") : nil)
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("usage-summary")
    }

    private func metric(_ title: String, _ value: String, detail: String? = nil) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            ViewThatFits(in: .horizontal) {
                HStack {
                    Text(title).font(.subheadline)
                    Spacer(minLength: 8)
                    Text(value).font(.headline.monospacedDigit())
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.subheadline)
                    Text(value).font(.headline.monospacedDigit())
                }
            }
            if let detail {
                Text(detail).font(.footnote).foregroundStyle(theme.muted)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .frame(minHeight: 44)
        .accessibilityElement(children: .combine)
    }

    private func requestDetail(_ row: UsageRequestRow) -> some View {
        MagpieDetail(title: String(localized: "Request Details")) {
            // Which source and range this row came from. Closing returns to the same rows.
            MagpieCard {
                #if os(iOS)
                if let phone, let pairedHostName {
                    UsageDetailHost(phone: phone, fallbackName: pairedHostName, range: workspace.range)
                } else {
                    sourceRow
                }
                #else
                sourceRow
                #endif
            }
            MagpieCard {
                field(String(localized: "Time"), row.timestamp.map { _ in formattedDate(row) }, icon: "clock")
                MagpieDivider()
                field("Agent", row.agent, icon: "terminal")
                MagpieDivider()
                field(String(localized: "Model"), row.model, icon: "cpu")
                MagpieDivider()
                field(String(localized: "Result"), outcome(row), icon: "info.circle")
                MagpieDivider()
                field(String(localized: "Duration"), row.durationMillis.map { String(localized: "\($0) ms") }, icon: "timer")
                MagpieDivider()
                field(String(localized: "Input Tokens"), row.input.map { $0.formatted(.number.locale(locale)) }, icon: "arrow.down")
                MagpieDivider()
                field(String(localized: "Output Tokens"), row.output.map { $0.formatted(.number.locale(locale)) }, icon: "arrow.up")
                MagpieDivider()
                field(String(localized: "Cost"), row.knownCost.map(currency), icon: "dollarsign.circle")
            }
        }
    }

    private var sourceRow: some View {
        MagpieRow(title: workspace.origin?.address ?? String(localized: "Manual HTTPS"),
                  detail: workspace.range.title, icon: "server.rack")
    }

    private func field(_ title: String, _ value: String?, icon: String) -> some View {
        MagpieRow(title: title, detail: value ?? String(localized: "Not provided"), icon: icon)
    }

    private func loading(_ title: String) -> some View {
        ProgressView(title)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 24)
    }

    private func issueCard(_ issue: UsageIssue, retry: @escaping () -> Void) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            MagpieMessage(title: issue.title, message: issue.message, icon: "exclamationmark.circle")
                .accessibilityIdentifier("usage-issue")

            if issue == .keyRestricted && workspace.section == .overview {
                Button("View Requests") { workspace.select(.requests) }
                    .buttonStyle(.bordered)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("usage-open-requests")
            } else {
                Button("Retry", action: retry)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("usage-retry")
            }

            #if canImport(UIKit)
            if issue == .localNetworkDenied, let settings = URL(string: UIApplication.openSettingsURLString) {
                Link("Open Settings", destination: settings)
                    .frame(minHeight: 44)
            }
            #endif
        }
    }

    private func formattedDate(_ row: UsageRequestRow) -> String {
        row.timestamp?.formatted(.dateTime.year().month(.abbreviated).day().hour().minute().locale(locale))
            ?? String(localized: "Time unavailable")
    }

    /// What became of the request: canceled, failed with its status, or its status. Nil when unknown.
    private func outcome(_ row: UsageRequestRow) -> String? {
        if row.canceled { return String(localized: "Canceled") }
        let status = row.httpStatus.flatMap { (100...599).contains($0) ? "HTTP \($0)" : nil }
        if row.failed { return status.map { String(localized: "Failed · \($0)") } ?? String(localized: "Failed") }
        return status
    }

    private func money(_ amount: Decimal?) -> String {
        guard let amount else { return String(localized: "Unknown") }
        return currency(amount)
    }

    private func currency(_ amount: Decimal) -> String {
        let format = Decimal.FormatStyle.Currency(code: "USD", locale: locale)
            .precision(.fractionLength(2...8))
        let minimum = Decimal(sign: .plus, exponent: -8, significand: 1)
        if amount > .zero, amount < minimum { return "<\(minimum.formatted(format))" }
        return amount.formatted(format)
    }
}

private extension UsageLoad {
    var failed: Bool {
        if case .failed = self { return true }
        return false
    }
}

#if os(iOS)
/// The paired Mac and range of a request detail, with the host button to Connect Phone.
private struct UsageDetailHost: View {
    @ObservedObject var phone: PhoneWorkspace
    let fallbackName: String
    let range: UsageRange
    @State private var showsPhone = false

    var body: some View {
        HStack(spacing: 8) {
            MagpieRow(title: phone.host?.displayName ?? fallbackName, detail: range.title, icon: "desktopcomputer")
            HostButton(chip: HostChip(phone), compact: true) { showsPhone = true }
                .padding(.trailing, 8)
        }
        .sheet(isPresented: $showsPhone) {
            PhoneConnectionSheet(phone: phone)
        }
    }
}
#endif

struct UsageRangePicker: View {
    @Environment(\.magpieTheme) private var theme

    @Binding var range: UsageRange

    var body: some View {
        Menu {
            Picker("Time Range", selection: $range) {
                ForEach(UsageRange.allCases, id: \.self) { item in
                    Text(item.title).tag(item)
                }
            }
        } label: {
            HStack(spacing: 5) {
                Text(range.title).font(.headline)
                Image(systemName: "chevron.down")
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(theme.muted)
            }
            .frame(minHeight: 44)
        }
        .accessibilityLabel("Time Range")
        .accessibilityValue(range.title)
        .accessibilityIdentifier("usage-period")
    }
}
