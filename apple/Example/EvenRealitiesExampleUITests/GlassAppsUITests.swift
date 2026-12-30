import XCTest
import EvenRealitiesTesting

/// The screens for the apps on the glasses, against the original firmware. Each request has to reach the glasses.
final class GlassAppsUITests: FirmwareUITestCase {
    private func press(_ id: String, sends service: String, in app: XCUIApplication, _ control: EmulatorControl) async throws {
        try await press(id, in: app, control) { $0.part(12, 14) == service }
    }

    func testNavigationTranslationAndConversationReachTheGlasses() async throws {
        let (app, control) = try await launchWithReadyDevices(["G2_RIGHT", "G2_LEFT"])
        go("/apps/navigation", in: app)
        type("Station", into: "navigation-destination", in: app)
        let since = try await mark(control)
        tap("action-glassapps-g2-navigation-start", in: app)
        try await untilFrames("the destination", control, since: since) { frames in
            frames.filter { $0.sent && $0.peer == "g2_r" }.map(\.hex).joined().contains(Data("Station".utf8).map { String(format: "%02x", $0) }.joined())
        }
        tap("action-glassapps-g2-navigation-stop", in: app)

        go("/apps/translate", in: app)
        try await press("action-glassapps-g2-translate-control", sends: "05", in: app, control)
        for code in ["3", "4", "2"] { try await press("action-glassapps-g2-translate-control-\(code)", sends: "05", in: app, control) }

        go("/apps/conversate", in: app)
        try await press("conversate-demo-recovery", sends: "0b", in: app, control)
        until("the conversation is on screen") { self.reveal("conversate-turn-count", in: app) != nil }
        until("the summary is on screen") { self.reveal("apps-conversate-summary", in: app) != nil }
    }

    func testDashboardImageHubAndQuicklistShowWhatTheGlassesReport() async throws {
        let (app, control) = try await launchWithReadyDevices(["G2_RIGHT", "G2_LEFT"])
        go("/apps/dashboard", in: app)
        let order = text("dashboard-order", in: app)
        tap("action-glassapps-g2-dashboard-ext-move-widget-backward", in: app)
        until("the widget moves") { self.text("dashboard-order", in: app) != order }
        let idle = text("dashboard-upload", in: app)
        try await press("action-glassapps-g2-upload-dashboard-ext-layout", in: app, control) { $0.part(12, 14) != "80" }
        until("the upload reports progress") { self.text("dashboard-upload", in: app) != idle }
        try await press("action-glassapps-g2-push-dashboard-demo", sends: "01", in: app, control)

        go("/apps/image-hub", in: app)
        try await press("action-glassapps-g2-even-hub-show-sample-image", sends: "e0", in: app, control)
        until("the page is open", 300) { self.text("hub-image-status", in: app).contains("omplete") || app.staticTexts["EvenHub page open (device acknowledged)."].exists }
        tap("action-glassapps-g2-even-hub-set-imu", in: app)
        until("motion is on") { self.text("hub-motion", in: app).contains("On") }

        go("/apps/quicklist", in: app)
        type("Milk", into: "quicklist-draft", in: app)
        tap("action-glassapps-g2-quicklist-add", in: app)
        until("the list request has a result") {
            let shown = self.text("quicklist-result", in: app)
            return shown.contains("confirmed by the device") || shown.contains("sent to the device")
        }
    }

    func testAiHistoryAndTheSyntheticHealthDemoAreReadable() async throws {
        let (app, control) = try await launchWithReadyDevices(["G2_RIGHT", "G2_LEFT"])
        go("/apps/health-device", in: app)
        XCTAssertNotNil(reveal("glasses-case-empty", in: app) ?? reveal("glasses-case-battery", in: app))
        guard let demo = revealButton("Generate synthetic demo", in: app) else { return XCTFail("No demo") }
        demo.tap()
        XCTAssertTrue(text("health-demo-nights", in: app).contains("not measured"))

        go("/ai", in: app)
        tap("action-ai-g2-even-ai-request-history", in: app)
        try await press("action-ai-g2-even-ai-send-demo-skill", sends: "07", in: app, control)
        XCTAssertNotNil(reveal("action-ai-g2-even-ai-confirm-skill", in: app))
        XCTAssertNotNil(reveal("ai-session-counters", in: app))
        XCTAssertTrue(text("ai-skills", in: app).contains("active"))
        XCTAssertNotNil(reveal("ai-trigger", in: app))
    }
}
