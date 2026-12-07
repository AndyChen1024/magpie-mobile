import XCTest

/// Sessions on the Debug-only scripted Mac (`MAGPIE_CODEX_FIXTURE=1`). It runs under the real relay
/// link, shared controller and SwiftUI pages. No pairing, relay or Keychain item is used.
final class CodexFlowTests: XCTestCase {
    private let trail = "codex_session_fixture-thread-trail"
    private let tide = "codex_session_fixture-thread-tide"

    override func setUpWithError() throws { continueAfterFailure = false }

    @MainActor
    func testSameTitledThreadsContinueTheOneOpenedAndAnUnsettledFollowUpKeepsItsWayBack() {
        let app = XCUIApplication()
        app.launchEnvironment["MAGPIE_CODEX_FIXTURE"] = "1"
        app.launchArguments += ["-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()

        // Two sessions share a title. Their projects tell them apart.
        XCTAssertTrue(app.buttons[trail].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons[trail].label.contains("Plan offline sync"))
        XCTAssertTrue(app.buttons[trail].label.contains("trail-notes"))
        XCTAssertTrue(app.buttons[tide].label.contains("Plan offline sync"))
        XCTAssertTrue(app.buttons[tide].label.contains("tide-calendar"))
        XCTAssertTrue(app.buttons["host-button"].label.contains("样例 Mac"))
        XCTAssertFalse(app.buttons["codex_continue"].exists, "Nothing opened yet, so the newest row is not offered as the last one")
        waitForSent(app, 0)

        // Open the second one, go back: Continue now points at it, not at the newest row.
        app.buttons[tide].tap()
        XCTAssertTrue(text(app, "Fixture: yes, it is replayed from the local queue.").waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["codex_read_only"].exists)
        app.buttons["codex_back"].tap()
        let resume = app.buttons["codex_continue"]
        XCTAssertTrue(resume.waitForExistence(timeout: 5))
        XCTAssertTrue(resume.label.contains("tide-calendar"))
        resume.tap()
        XCTAssertTrue(text(app, "Fixture: yes, it is replayed from the local queue.").waitForExistence(timeout: 10))

        // The Mac runs this follow-up but its reply and first check are lost.
        type("check delivery [lost]", into: app)
        app.buttons["codex_send"].tap()
        let check = app.buttons["codex_check"]
        XCTAssertTrue(check.waitForExistence(timeout: 10))
        waitForSent(app, 1)

        // Another thread keeps its own draft but can't send, and the way back stays reachable.
        app.buttons["codex_back"].tap()
        XCTAssertTrue(app.buttons[trail].waitForExistence(timeout: 5))
        app.buttons[trail].tap()
        XCTAssertTrue(text(app, "Fixture: each month is cached on its own and read locally first.").waitForExistence(timeout: 10))
        type("a draft for trail notes", into: app)
        XCTAssertFalse(app.buttons["codex_send"].isEnabled)
        let back = app.buttons["codex_return_original"]
        XCTAssertTrue(back.exists)
        attach("已打开线程：另一线程追问未决，草稿保留、发送停用、可回到原线程")

        back.tap()
        XCTAssertTrue(check.waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["codex_return_original"].exists)
        app.buttons["codex_back"].tap()
        XCTAssertTrue(app.buttons[trail].waitForExistence(timeout: 5))
        app.buttons[trail].tap()
        XCTAssertTrue(text(app, "Fixture: each month is cached on its own and read locally first.").waitForExistence(timeout: 10))
        XCTAssertEqual(input(app).value as? String, "a draft for trail notes", "The draft stays with its own thread")

        // Back on the original thread, checking settles it without sending again.
        app.buttons["codex_return_original"].tap()
        XCTAssertTrue(check.waitForExistence(timeout: 10))
        check.tap()
        XCTAssertTrue(text(app, "Fixture reply to: check delivery [lost]").waitForExistence(timeout: 10))
        waitForSent(app, 1)
        attach("原线程：核对后显示回复，发送次数仍为 1")
    }

    @MainActor
    private func input(_ app: XCUIApplication) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: "codex_input").firstMatch
    }

    @MainActor
    private func type(_ text: String, into app: XCUIApplication) {
        let field = input(app)
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText(text)
    }

    /// The fixture banner reports how many follow-ups reached the scripted Mac.
    @MainActor
    private func waitForSent(_ app: XCUIApplication, _ count: Int, file: StaticString = #filePath, line: UInt = #line) {
        let banner = app.buttons["codex_fixture"]
        let sent = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label CONTAINS %@", "已发送 \(count) 次"), object: banner)
        XCTAssertEqual(XCTWaiter.wait(for: [sent], timeout: 5), .completed, "Expected \(count) sent: \(banner.label)",
                       file: file, line: line)
    }

    /// A message bubble, whatever element type selectable text becomes.
    @MainActor
    private func text(_ app: XCUIApplication, _ label: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label)).firstMatch
    }

    @MainActor
    private func attach(_ name: String) {
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
