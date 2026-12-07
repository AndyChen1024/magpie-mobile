import XCTest

final class UsageFlowTests: XCTestCase {
    override func setUpWithError() throws { continueAfterFailure = false }

    @MainActor
    func testFirstLaunchOpensSessionsAndUsageIsOneTapAway() {
        let app = launch("unavailable", language: "zh-Hans", locale: "zh_CN")
        let sessions = app.buttons["tab-sessions"]
        XCTAssertTrue(sessions.waitForExistence(timeout: 5))
        XCTAssertTrue(sessions.isSelected)
        XCTAssertTrue(app.buttons["host-button"].exists)
        XCTAssertTrue(app.buttons["manage"].exists)
        XCTAssertFalse(app.buttons["tab-more"].exists)
        XCTAssertFalse(app.buttons["tab-library"].exists)
        attach("首次启动：会话")

        app.buttons["tab-usage"].tap()
        XCTAssertTrue(app.buttons["tab-usage"].isSelected)
        XCTAssertTrue(app.buttons["usage-open-manual"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["usage-demo"].exists)
        // An unpaired phone is asked to connect a Mac. Nothing on screen or in VoiceOver calls one paired.
        let pairingCard = app.staticTexts.matching(NSPredicate(
            format: "label BEGINSWITH %@ AND label CONTAINS %@", "连接 Mac", "配对后即可查看用量")).firstMatch
        XCTAssertTrue(pairingCard.exists)
        let pairedLabels = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", "已配对 Mac"))
        XCTAssertEqual(pairedLabels.count, 0, "Unpaired usage must not say the Mac is paired")
        attach("用量根页：未配对")

        app.buttons["tab-sessions"].tap()
        XCTAssertTrue(sessions.isSelected)
        XCTAssertFalse(app.buttons["usage-open-manual"].exists, "The hidden root is not exposed")
    }

    @MainActor
    func testLargestTextKeepsTheMacNameReadableAndManageAsAnIcon() {
        let app = XCUIApplication()
        app.launchEnvironment["MAGPIE_USAGE_FIXTURE"] = "unavailable"
        app.launchArguments += ["-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN",
                                "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL",
                                "-magpie.appearance", "dark"]
        app.launch()
        let host = app.buttons["host-button"]
        let manage = app.buttons["manage"]
        XCTAssertTrue(host.waitForExistence(timeout: 5))
        // VoiceOver still hears "Manage", but the bar gives its width to the Mac's name.
        XCTAssertEqual(manage.label, "管理")
        XCTAssertTrue(manage.staticTexts.matching(NSPredicate(format: "label == %@", "管理")).count == 0)
        XCTAssertLessThan(manage.frame.width, 100, "Manage shows only its icon")
        XCTAssertGreaterThan(host.frame.width, 160, "The Mac's name is not squeezed: \(host.frame)")
        XCTAssertLessThan(host.frame.height, manage.frame.height * 1.6, "\"连接 Mac\" stays on one line: \(host.frame)")
        attach("最大辅助字号 · 暗色：顶栏")
    }

    @MainActor
    func testManualHTTPSOpensFromManageAndFromUsage() {
        let app = launch("unavailable", language: "zh-Hans", locale: "zh_CN")
        openManual(app)
        XCTAssertTrue(app.buttons["usage-connect"].waitForExistence(timeout: 5))
        app.buttons["manage-done"].tap()
        XCTAssertTrue(app.buttons["tab-sessions"].isSelected, "Closing Manage returns to the root it opened over")

        app.buttons["tab-usage"].tap()
        app.buttons["usage-open-manual"].tap()
        XCTAssertTrue(app.buttons["usage-connect"].waitForExistence(timeout: 5))
        app.buttons["manage-done"].tap()
        XCTAssertTrue(app.buttons["usage-open-manual"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["tab-usage"].isSelected)
    }

    @MainActor
    func testRestrictedOverviewStillShowsRequestsAndCanDisconnect() {
        let app = openUsage("restricted")
        connect(app)

        XCTAssertTrue(app.buttons["usage-open-requests"].waitForExistence(timeout: 5))
        attach("受限用量概览")
        app.buttons["usage-open-requests"].tap()
        let request = app.buttons["usage-request-sample-1"]
        XCTAssertTrue(request.waitForExistence(timeout: 5))
        request.tap()
        XCTAssertTrue(app.navigationBars["请求详情"].waitForExistence(timeout: 5))
        XCTAssertTrue(text(app, containing: "未提供").exists)
        attach("请求详情：缺失字段")
        app.navigationBars["请求详情"].buttons["完成"].tap()
        // Closing the detail returns to the same loaded rows.
        XCTAssertTrue(request.waitForExistence(timeout: 5))

        app.buttons["usage-connect"].tap()
        app.buttons["usage-disconnect"].tap()
        app.buttons["断开并清除"].tap()
        XCTAssertTrue(app.buttons["usage-demo"].waitForExistence(timeout: 5))
    }

    @MainActor
    func testOverviewAndPaginationRetry() {
        let app = openUsage("paged")
        connect(app)

        XCTAssertTrue(app.otherElements["usage-summary"].waitForExistence(timeout: 5)
            || text(app, containing: "调用次数").waitForExistence(timeout: 5))
        XCTAssertTrue(text(app, containing: "调用次数").exists)
        XCTAssertTrue(text(app, containing: "$0.125").exists)
        XCTAssertTrue(text(app, containing: "1 次请求未定价").exists)
        XCTAssertTrue(text(app, containing: "错误请求").exists)
        XCTAssertTrue(text(app, containing: "最近成功读取").exists)
        attach("概览：调用次数在前")

        app.buttons["usage-period"].tap()
        app.buttons["最近 7 天"].tap()
        XCTAssertEqual(app.buttons["usage-period"].value as? String, "最近 7 天")
        app.buttons["请求"].tap()
        let second = app.buttons["usage-request-sample-2"]
        XCTAssertTrue(second.waitForExistence(timeout: 5))
        second.tap()
        XCTAssertTrue(app.navigationBars["请求详情"].waitForExistence(timeout: 5))
        XCTAssertTrue(text(app, containing: "毫秒").exists)
        app.navigationBars["请求详情"].buttons["完成"].tap()
        // The same range, tab and rows remain after the detail closes.
        XCTAssertTrue(second.waitForExistence(timeout: 5))
        XCTAssertEqual(app.buttons["usage-period"].value as? String, "最近 7 天")
        XCTAssertTrue(app.buttons["usage-load-more"].exists)

        app.buttons["usage-load-more"].tap()
        XCTAssertTrue(app.buttons["usage-retry"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["usage-request-sample-1"].exists)
        app.buttons["usage-retry"].tap()
        XCTAssertTrue(app.buttons["usage-request-sample-3"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["usage-load-more"].exists)
    }

    @MainActor
    func testConnectionErrorCanRetryAndEmptyRequestsStayEmpty() {
        let app = openUsage("offline")
        connect(app)

        XCTAssertTrue(text(app, containing: "连接失败").waitForExistence(timeout: 5))
        XCTAssertFalse(text(app, containing: "最近成功读取").exists, "A first read that failed has no read time")
        app.buttons["usage-retry"].tap()
        XCTAssertTrue(text(app, containing: "调用次数").waitForExistence(timeout: 5))
        app.buttons["请求"].tap()
        app.buttons["usage-retry"].tap()
        XCTAssertTrue(text(app, containing: "暂无请求").waitForExistence(timeout: 5))
    }

    @MainActor
    func testOfflineBuildHasExplicitDemoEntry() {
        let app = openUsage("unavailable")
        app.buttons["usage-connect"].tap()
        XCTAssertFalse(app.buttons["usage-connect-confirm"].isEnabled)
        attach("首次连接设置")
        app.buttons["取消"].tap()
        app.buttons["usage-demo"].tap()
        XCTAssertTrue(text(app, containing: "仅统计示例网关调用").waitForExistence(timeout: 5))
        app.buttons["返回局域网用量"].tap()
        XCTAssertTrue(app.buttons["usage-connect"].exists)
    }

    @MainActor
    func testEnglishNavigationAndDemoContent() {
        let app = launch("unavailable", language: "en", locale: "en_US")
        XCTAssertTrue(app.buttons["manage"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.buttons["tab-sessions"].label, "Sessions")
        XCTAssertEqual(app.buttons["tab-usage"].label, "Usage")
        XCTAssertEqual(app.buttons["host-button"].label, "Connect Mac. Opens Connect Phone.")

        // Sample sessions open only from their labelled entry and close back to the real root.
        app.buttons["codex_demo"].tap()
        XCTAssertTrue(app.textFields["Search sessions"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons.containing(NSPredicate(format: "label CONTAINS %@", "Port the Magpie mobile layout")).firstMatch.exists)
        app.buttons["Done"].tap()
        XCTAssertTrue(app.buttons["tab-sessions"].isSelected)
        attach("English Sessions")

        app.buttons["manage"].tap()
        XCTAssertTrue(manageEntry(app, "masking").waitForExistence(timeout: 5))
        XCTAssertTrue(manageEntry(app, "masking").label.contains("Redaction"))
        attach("English Manage")
        manageEntry(app, "agents").tap()
        XCTAssertTrue(app.buttons["agent-detail-codex"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.buttons["agent-detail-codex"].label, "Codex details")
        XCTAssertTrue(text(app, containing: "Switch with /model").exists)
        back(app)
        manageEntry(app, "library").tap()
        XCTAssertTrue(text(app, containing: "No instructions").waitForExistence(timeout: 5))
        app.buttons["Skills"].tap()
        XCTAssertTrue(text(app, containing: "No skills").exists)
        back(app)
        manageEntry(app, "providers").tap()
        XCTAssertTrue(app.textFields["Find a provider"].waitForExistence(timeout: 5))
        back(app)

        manageEntry(app, "manualUsage").tap()
        app.buttons["usage-connect"].tap()
        XCTAssertTrue(app.navigationBars["Connect to Magpie"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.secureTextFields["usage-key"].label, "Gateway key")
        app.buttons["Cancel"].tap()
        app.buttons["usage-demo"].tap()
        XCTAssertTrue(text(app, containing: "Shows sample gateway requests.").waitForExistence(timeout: 5))
    }

    @MainActor
    func testEnglishUsageNumbersAndRequestDetails() {
        let app = openUsage("paged", language: "en", locale: "en_US")
        connect(app)

        XCTAssertTrue(text(app, containing: "Number of calls").waitForExistence(timeout: 5))
        XCTAssertTrue(text(app, containing: "Input Tokens").exists)
        XCTAssertTrue(text(app, containing: "Output Tokens").exists)
        XCTAssertTrue(text(app, containing: "Errors").exists)
        XCTAssertTrue(text(app, containing: "$0.125").exists)
        XCTAssertTrue(text(app, containing: "1 unpriced request").exists)
        XCTAssertFalse(text(app, containing: "1 unpriced requests").exists)
        XCTAssertTrue(text(app, containing: "Last successful read").exists)
        attach("English Usage Overview")

        app.buttons["usage-period"].tap()
        app.buttons["Last 7 Days"].tap()
        XCTAssertEqual(app.buttons["usage-period"].value as? String, "Last 7 Days")
        app.buttons["Requests"].tap()
        XCTAssertTrue(text(app, containing: "Requests: 2 of 3").waitForExistence(timeout: 5))
        app.buttons["usage-request-sample-1"].tap()
        XCTAssertTrue(app.navigationBars["Request Details"].waitForExistence(timeout: 5))
        XCTAssertTrue(text(app, containing: "Not provided").exists)
        app.navigationBars["Request Details"].buttons["Done"].tap()
        XCTAssertTrue(text(app, containing: "Requests: 2 of 3").waitForExistence(timeout: 5))
    }

    @MainActor
    private func openUsage(_ fixture: String, language: String = "zh-Hans", locale: String = "zh_CN") -> XCUIApplication {
        let app = launch(fixture, language: language, locale: locale)
        openManual(app)
        return app
    }

    /// Manual HTTPS usage lives under Manage. The fixtures replace its gateway sessions.
    @MainActor
    private func openManual(_ app: XCUIApplication) {
        let manage = app.buttons["manage"]
        XCTAssertTrue(manage.waitForExistence(timeout: 5))
        manage.tap()
        let entry = manageEntry(app, "manualUsage")
        XCTAssertTrue(entry.waitForExistence(timeout: 5))
        entry.tap()
    }

    /// A Manage entry, scrolled into view under large text or short screens.
    @MainActor
    private func manageEntry(_ app: XCUIApplication, _ page: String) -> XCUIElement {
        let entry = app.buttons["manage-\(page)"]
        let list = app.collectionViews.firstMatch
        var swipes = 0
        while !entry.exists && list.exists && swipes < 4 {
            list.swipeUp()
            swipes += 1
        }
        return entry
    }

    @MainActor
    private func back(_ app: XCUIApplication) {
        app.navigationBars.buttons.element(boundBy: 0).tap()
    }

    @MainActor
    private func launch(_ fixture: String, language: String, locale: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchEnvironment["MAGPIE_USAGE_FIXTURE"] = fixture
        app.launchArguments += ["-AppleLanguages", "(\(language))", "-AppleLocale", locale]
        app.launch()
        return app
    }

    @MainActor
    private func connect(_ app: XCUIApplication) {
        app.buttons["usage-connect"].tap()
        let address = app.textFields["usage-address"]
        XCTAssertTrue(address.waitForExistence(timeout: 5))
        address.tap()
        address.typeText("https://magpie.example.test/v1")
        let key = app.secureTextFields["usage-key"]
        key.tap()
        key.typeText("placeholder-usage-key")
        app.buttons["usage-connect-confirm"].tap()
    }

    @MainActor
    private func text(_ app: XCUIApplication, containing value: String) -> XCUIElement {
        app.staticTexts.containing(NSPredicate(format: "label CONTAINS %@", value)).firstMatch
    }

    @MainActor
    private func attach(_ name: String) {
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
