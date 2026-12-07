import Foundation
import XCTest
@testable import magpie_ios

@MainActor
final class WorkbenchTests: XCTestCase {
    private var suites: [String] = []

    override func tearDown() {
        for suite in suites { UserDefaults().removePersistentDomain(forName: suite) }
        suites.removeAll()
        super.tearDown()
    }

    func testFirstRunOpensSessionsAndOnlyExplicitChoicesAreSaved() {
        let preferences = makePreferences()
        let navigator = WorkbenchNavigator(preferences: preferences)
        XCTAssertEqual(navigator.root, .sessions)
        navigator.hostChanged("host-1")
        XCTAssertEqual(navigator.root, .sessions)
        XCTAssertNil(preferences.rootPage(hostKey: "host-1"))

        // Opening pages, samples or Connect Phone is not a choice of root page.
        navigator.openDemo(.usage)
        navigator.openPhone()
        navigator.openManage(.manualUsage)
        navigator.hostChanged("host-1")
        XCTAssertNil(preferences.rootPage(hostKey: "host-1"))

        navigator.choose(.usage)
        XCTAssertEqual(navigator.root, .usage)
        XCTAssertEqual(preferences.rootPage(hostKey: "host-1"), .usage)
    }

    func testChoiceBeforeTheMacIsKnownWinsOverItsSavedPage() {
        let preferences = makePreferences()
        preferences.setRootPage(.sessions, hostKey: "host-1")
        let navigator = WorkbenchNavigator(preferences: preferences)
        navigator.choose(.usage)
        XCTAssertEqual(preferences.rootPage(hostKey: "host-1"), .sessions, "Nothing is written before the Mac is known")
        navigator.hostChanged("host-1")
        XCTAssertEqual(navigator.root, .usage)
        XCTAssertEqual(preferences.rootPage(hostKey: "host-1"), .usage)
    }

    func testSavedPageIsAppliedOncePerMacAndNotOverAPickMadeSince() {
        let preferences = makePreferences()
        preferences.setRootPage(.usage, hostKey: "host-1")
        preferences.setRootPage(.sessions, hostKey: "host-2")
        let navigator = WorkbenchNavigator(preferences: preferences)
        navigator.hostChanged("host-1")
        XCTAssertEqual(navigator.root, .usage)
        navigator.choose(.sessions)
        XCTAssertEqual(preferences.rootPage(hostKey: "host-1"), .sessions)

        // A reconnect or a foreground read of the same Mac changes nothing.
        navigator.hostChanged(nil)
        navigator.hostChanged("host-1")
        XCTAssertEqual(navigator.root, .sessions)

        navigator.hostChanged("host-2")
        XCTAssertEqual(navigator.root, .sessions)
        XCTAssertEqual(preferences.rootPage(hostKey: "host-1"), .sessions)
    }

    func testPairingAnswerSavesThatMacsPageAndClosesTheConnectFlow() {
        let preferences = makePreferences()
        let navigator = WorkbenchNavigator(preferences: preferences)
        navigator.hostChanged("host-1")
        navigator.openManage(.phoneConnection)
        XCTAssertEqual(navigator.sheet, .manage)
        XCTAssertEqual(navigator.managePath, [.phoneConnection])

        navigator.completePairing(.usage, hostKey: "host-2")
        XCTAssertEqual(navigator.root, .usage)
        XCTAssertNil(navigator.sheet)
        XCTAssertTrue(navigator.managePath.isEmpty)
        XCTAssertEqual(preferences.rootPage(hostKey: "host-2"), .usage)
        XCTAssertNil(preferences.rootPage(hostKey: "host-1"))

        // The new Mac becoming known afterwards keeps the answer.
        navigator.hostChanged("host-2")
        XCTAssertEqual(navigator.root, .usage)
    }

    func testPreferencesKeepOnePageAndThreadPerMac() {
        let preferences = makePreferences()
        preferences.setRootPage(.usage, hostKey: "host-1")
        preferences.rememberThread("thread-a", hostKey: "host-1")
        preferences.rememberThread("thread-b", hostKey: "host-2")
        XCTAssertNil(preferences.rootPage(hostKey: "host-2"))
        XCTAssertEqual(preferences.lastThread(hostKey: "host-1"), "thread-a")
        preferences.forgetThread(hostKey: "host-1")
        XCTAssertNil(preferences.lastThread(hostKey: "host-1"))
        XCTAssertEqual(preferences.lastThread(hostKey: "host-2"), "thread-b")
    }

    func testOwnerDigestsNameMacAndDeviceWithoutTheirKeys() {
        let mac = PhoneOwner(hostIdentity: "relay-a\npublic-key-a", deviceKey: "device-a")
        let otherKey = PhoneOwner(hostIdentity: "relay-a\npublic-key-b", deviceKey: "device-a")
        let otherDevice = PhoneOwner(hostIdentity: "relay-a\npublic-key-a", deviceKey: "device-b")
        XCTAssertEqual(mac.hostKey.count, 64)
        XCTAssertFalse(mac.hostKey.contains("relay"))
        XCTAssertNotEqual(mac.hostKey, otherKey.hostKey, "A new Mac key under the same server ID is another Mac")
        XCTAssertEqual(mac.hostKey, otherDevice.hostKey)
        XCTAssertNotEqual(mac.storageKey, otherDevice.storageKey)
        XCTAssertNotEqual(mac.storageKey, mac.hostKey, "A per-device record never takes the pre-upgrade name")
    }

    private func makePreferences() -> WorkbenchPreferences {
        let suite = "tests.workbench.\(UUID().uuidString)"
        suites.append(suite)
        return WorkbenchPreferences(defaults: UserDefaults(suiteName: suite)!)
    }
}
