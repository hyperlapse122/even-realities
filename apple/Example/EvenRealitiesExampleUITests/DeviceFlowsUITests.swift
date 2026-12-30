import XCTest
import EvenRealitiesTesting

/// Screens that follow the glasses and the ring.
final class DeviceFlowsUITests: FirmwareUITestCase {
    private let wear = "action-settings-g2-set-wear-detection"

    func testFirmwareDevicesAndObservedTraffic() async throws {
        let (app, control) = try await launchWithReadyDevices()
        capture(app, name: "firmware-devices-ready")
        let seen = Set(try await frames(control).map { "\($0.peer) \($0.sent ? "in" : "out")" })
        for direction in ["g2_r in", "g2_r out", "g2_l in", "g2_l out", "r1 in", "r1 out"] { XCTAssertTrue(seen.contains(direction), "Missing \(direction)") }
        #if PLANT_FAILURE
        XCTFail("PLANT_FAILURE control")
        #endif
    }

    /// A lost lens and a lost ring reconnect from their own rows while the other links stay ready.
    func testLostDevicesReconnectFromTheirOwnRows() async throws {
        let (app, control) = try await launchWithReadyDevices()
        for (peer, role, title) in [("g2_r", "G2_RIGHT", "G2 Right"), ("r1", "R1", "R1 Ring")] {
            let since = try await mark(control)
            _ = try await control.command("drop_peer", params: ["peer": .string(peer)])
            until("\(role) is lost") { self.phase(role, in: app) == "failed" }
            XCTAssertFalse(text("link-error-\(role)", in: app).isEmpty)
            XCTAssertEqual(text(Self.rows[role]!, in: app), "Reconnect \(title)")
            let others = Self.rows.keys.filter { $0 != role }
            for other in others { XCTAssertEqual(phase(other, in: app), "ready") }
            tap(Self.rows[role]!, in: app)
            waitForReady(role, in: app)
            XCTAssertNil(reveal("link-error-\(role)", in: app))
            XCTAssertNotNil(reveal("disconnect-\(role)", in: app))
            for other in others { XCTAssertEqual(phase(other, in: app), "ready") }
            // A replaced lens would authenticate again, which is service 0x80 on the control channel.
            if peer == "r1" {
                let sent = try await writes(control, "g2_r", since: since)
                XCTAssertFalse(sent.contains { $0.part(12, 14) == "80" && $0.contains("0804") })
            }
        }
    }

    /// One session serves every tab, and the console log can be cleared without ending it.
    func testSessionSurvivesTabsAndTheConsoleLogCanBeCleared() async throws {
        let (app, control) = try await launchWithReadyDevices()
        let since = try await mark(control)
        for tab in ["Home", "Talk", "Library", "Gear"] { app.tabBars.buttons[tab].tap() }
        for role in Self.rows.keys { XCTAssertEqual(phase(role, in: app), "ready") }
        let sent = try await writes(control, "g2_r", since: since)
        XCTAssertFalse(sent.contains { $0.part(12, 14) == "80" && $0.contains("0804") })
        go("/more/console", in: app)
        func count() throws -> Int { try XCTUnwrap(Int(try XCTUnwrap(reveal("console-event-count", in: app)).value as? String ?? "")) }
        let before = try count()
        XCTAssertGreaterThan(before, 0)
        tap("action-console-clear-logs", in: app)
        // The devices keep sending, so new events may already be back.
        XCTAssertLessThan(try count(), before)
    }

    func testStatusShowsFirmwareReadingsAndTheRingMeasurement() async throws {
        let (app, control) = try await launchWithReadyDevices()
        XCTAssertEqual(text("backend-value", in: app), "Backend: renode")
        XCTAssertEqual(text("executes-firmware-value", in: app), "Runs device firmware: yes")
        XCTAssertEqual(text("capabilities-value", in: app), "Bond control: no · MAC addresses: yes")
        XCTAssertTrue(text("device-capabilities-value", in: app).hasPrefix("G2 left microphone: yes"))
        // The phone's own adapter plays no part while the emulator is selected.
        XCTAssertEqual(text("bluetooth-state", in: app), "Bluetooth ready. The emulator provides it.")

        go("/more/status", in: app)
        until("battery") { self.text("status-battery", in: app).range(of: #"^Battery: \d+%$"#, options: .regularExpression) != nil }
        XCTAssertTrue(text("state-g2-settings", in: app).hasPrefix("Brightness: "))
        _ = try await control.command("r1.wear", params: ["worn": .bool(true)])
        go("/apps/health-device", in: app)
        let since = try await mark(control)
        try await request("action-glassapps-r1-health-heart-rate-test", in: app, control) { $0 == "01" }
        _ = try await control.command("r1.setHeartRate", params: ["value": .number(72)])
        // This firmware reports the reading as a daily frame, which the original app also stores without showing a rate.
        try await untilFrames("the reading leaves the ring", control, since: since) { seen in
            seen.contains { !$0.sent && $0.peer == "r1" && $0.hex.count == 70 && $0.hex.part(22, 26) == "0101" && $0.hex.part(56, 58) == "48" }
        }
        go("/more/status", in: app)
        until("ring sample") { self.text("state-r1-last-health", in: app).range(of: #"^Last health sample: \d{4}-"#, options: .regularExpression) != nil }
        XCTAssertTrue(text("state-r1-vitals", in: app).hasPrefix("HR unknown bpm"))
        tap("action-dashboard-disconnect-ring", in: app)
        until("ring reading cleared") { self.text("state-r1-vitals", in: app) == "Ring disconnected. Previous health data is unavailable." }
        XCTAssertNil(reveal("state-r1-last-health", in: app))
    }

    func testSettingChangesFollowTheGlassesOnBothScreens() async throws {
        let (app, _) = try await launchWithReadyDevices(["G2_RIGHT", "G2_LEFT"])
        for _ in 0..<2 {
            go("/more/settings/wear", in: app)
            let before = isOn(wear, in: app)
            // This firmware leaves wear detection out of its first report. The switch then shows on, which is how the glasses ship.
            let report = text("reported-\(wear)", in: app)
            if report.hasSuffix("unknown") { XCTAssertTrue(before) } else { XCTAssertEqual(report, "On the glasses: \(before ? "on" : "off")") }
            flip(wear, in: app)
            let expected = before ? "off" : "on"
            until("the glasses report \(expected)") { self.text("reported-\(self.wear)", in: app) == "On the glasses: \(expected)" }
            XCTAssertEqual(isOn(wear, in: app), !before)
            XCTAssertTrue(text("settings-last-ack", in: app).hasSuffix("saved"))
            go("/more/status", in: app)
            until("status reports \(expected)") {
                let shown = self.text("state-g2-settings", in: app)
                return shown.contains("Wear detection: \(expected)") && !shown.contains("waiting")
            }
        }
    }

    func testOneSettingChangeAddsOneReplyToTheConsoleLog() async throws {
        let (app, _) = try await launchWithReadyDevices(["G2_RIGHT", "G2_LEFT"])
        go("/more/settings/wear", in: app)
        go("/more/console", in: app)
        tap("action-console-clear-logs", in: app)
        go("/more/settings/wear", in: app)
        let before = text("reported-\(wear)", in: app)
        flip(wear, in: app)
        until("the glasses confirm") { self.text("reported-\(self.wear)", in: app) != before }
        go("/more/console", in: app)
        let query = try XCTUnwrap(reveal("console-log-query", in: app))
        query.tap(); query.typeText("g2_setting_info_rx\n")
        let lines = app.staticTexts.matching(identifier: "console-log-line")
        until("one reply") { lines.count == 1 }
        XCTAssertTrue(lines.firstMatch.label.hasPrefix("RX · "))
        tap("console-log-direction-TX", in: app)
        until("no sent line has this name") { self.element("console-log-no-match", in: app).exists }
        tap("console-log-direction-RX", in: app)
        until("the reply is received") { lines.count == 1 }
    }

    func testABrightnessChangeKeepsTheAutoBrightnessTheGlassesConfirmed() async throws {
        let auto = "action-settings-g2-set-auto-brightness", level = "action-settings-g2-set-brightness", screen = "/more/settings/brightness"
        let (app, control) = try await launchWithReadyDevices(["G2_RIGHT", "G2_LEFT"])
        go(screen, in: app)
        until("auto brightness is reported") { !self.text("reported-\(auto)", in: app).hasSuffix("unknown") }
        if !isOn(auto, in: app) { flip(auto, in: app) }
        until("auto brightness is on") { self.text("reported-\(auto)", in: app) == "On the glasses: on" }
        go("/more/status", in: app)
        tap("g2-brightness", in: app)
        until("status shows the new level") { self.text("state-g2-settings", in: app).hasPrefix("Brightness: 80") }

        go(screen, in: app)
        let slider = try XCTUnwrap(reveal("slider-\(level)", in: app))
        slider.adjust(toNormalizedSliderPosition: 0.5)
        let chosen = try XCTUnwrap(Int((slider.value as? String ?? "").filter(\.isNumber)))
        XCTAssertNotEqual(chosen, 80)
        let since = try await mark(control)
        tap(level, in: app)
        // The setting body is a brightness message with automatic adjustment on and the chosen level.
        let body = "0a04080110" + String(format: "%02x", chosen)
        try await untilFrames("brightness \(chosen) with auto on", control, since: since) { $0.contains { $0.sent && $0.peer == "g2_r" && $0.hex.contains(body) } }
        XCTAssertEqual(text("reported-\(auto)", in: app), "On the glasses: on")
        go("/more/status", in: app)
        until("status follows") { self.text("state-g2-settings", in: app).hasPrefix("Brightness: \(chosen)") }
    }

    /// The next process of the app connects again, which works only after the first one let go of its links.
    func testARelaunchedAppConnectsAgain() async throws {
        let (app, _) = try await launchWithReadyDevices(["G2_RIGHT", "G2_LEFT", "R1"])
        app.terminate(); app.launch()
        go("/more/devices", in: app)
        XCTAssertNotEqual(phase("G2_RIGHT", in: app), "ready")
        connect(["G2_RIGHT", "G2_LEFT", "R1"], in: app)
        XCTAssertTrue(text("connection-kind", in: app).contains("Firmware emulator"))
    }

    func testEachTabSendsItsOwnActionToTheGlasses() async throws {
        let (app, control) = try await launchWithReadyDevices(["G2_RIGHT", "G2_LEFT"])
        for (path, action, service) in [("/ai", "action-ai-g2-even-ai-send-event", "07"), ("/more/tools/send-text", "action-tools-send-text-to-glasses", "e0"),
                                        ("/more/settings/wear", "action-settings-g2-set-silent-mode", "09"), ("/more/console", "action-console-g2-even-hub-show", "e0")] {
            go(path, in: app)
            if path.hasSuffix("send-text") { type("Hello", into: "tools-text-body", in: app) }
            let since = try await mark(control)
            if action.hasSuffix("silent-mode") { flip(action, in: app) } else { tap(action, in: app) }
            try await untilFrames(action, control, since: since) { $0.contains { $0.sent && $0.peer == "g2_r" && $0.hex.part(12, 14) == service } }
            if action.hasSuffix("silent-mode") { flip(action, in: app) }
        }
    }

    func testAPhotoFromTheLibraryOpensAPageOnTheGlasses() async throws {
        let (app, control) = try await launchWithReadyDevices(["G2_RIGHT", "G2_LEFT"])
        go("/apps/image-hub", in: app)
        app.buttons["Choose photo"].firstMatch.tap()
        let photo = app.images.matching(NSPredicate(format: "identifier == %@", "PXGGridLayout-Info")).firstMatch
        XCTAssertTrue(photo.waitForExistence(timeout: 30))
        photo.tap()
        let preview = app.staticTexts.matching(NSPredicate(format: "label MATCHES %@", #"\d+ × \d+"#)).firstMatch
        XCTAssertTrue(preview.waitForExistence(timeout: 30))
        let since = try await mark(control)
        tap("action-glassapps-g2-even-hub-show-bitmap", in: app)
        try await untilFrames("EvenHub page", control, since: since) { $0.contains { $0.sent && $0.peer == "g2_r" && $0.hex.part(12, 14) == "e0" } }
        XCTAssertTrue(app.staticTexts["EvenHub page open (device acknowledged)."].waitForExistence(timeout: 120))
    }

    func testHealthRequestsReachTheRingAndLocalDataStaysOnThePhone() async throws {
        let (app, control) = try await launchWithReadyDevices(["R1"])
        go("/apps/health-device", in: app)
        for (action, command) in [("heart-rate-test", "01"), ("heart-rate-stop", "01"), ("spo2-test", "02"), ("hrv-test", "04")] {
            try await request("action-glassapps-r1-health-\(action)", in: app, control) { $0 == command }
        }
        try await request("action-glassapps-r1-health-vivo-test", in: app, control) { _ in true }
        tap("action-glassapps-r1-health-analyze-raw", in: app)
        let source = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@ OR value CONTAINS %@", "R1 frames from Renode emulator", "R1 frames from Renode emulator")).firstMatch
        until("analysis") { self.reveal("health-sleep-nights", in: app) != nil || source.exists }
        tap("action-glassapps-go-more-ready-export", in: app)
        XCTAssertTrue(app.buttons["DOCPicker.actionButton"].waitForExistence(timeout: 30), "No export sheet")
        app.buttons["Cancel"].firstMatch.tap()
        tap("action-glassapps-go-more-raw-clear", in: app)
        app.buttons["Clear history"].firstMatch.tap()
        until("history cleared") { self.text("health-summary", in: app) == "RAW cleared." }
    }

    func testDelegatedAppActionsReachTheirDevice() async throws {
        let (app, control) = try await launchWithReadyDevices(["G2_RIGHT", "G2_LEFT", "R1"])
        go("/apps/health-device", in: app)
        for action in ["r1-health-sport-start", "r1-health-sport-stop"] {
            tap("action-glassapps-\(action)", in: app)
            // This firmware has no sport command. The app has to say so instead of claiming success.
            until("\(action) is refused with a reason") { self.text("r1-operation-status", in: app).contains("unsupported") }
        }
        type("2.5.1.0007", into: "ring-firmware-version", in: app)
        try await request("action-glassapps-r1-health-request-daily", in: app, control) { _ in true }
        until("the daily request has a result") { self.text("r1-operation-status", in: app).contains("acknowledged") }
        type(String(repeating: "k", count: 64), into: "gomore-key", in: app)
        try await press("action-glassapps-ring-set-go-more-pkey", in: app, control, reaches: "r1") { $0.contains(String(repeating: "6b", count: 64)) }
        for action in ["glassapps-ring-activate-go-more-local", "glassapps-ring-send-offline-algo-key", "glassapps-ring-request-go-more-status",
                       "glassapps-r1-health-force-awake-sleep", "console-ring-time-sync", "console-ring-read-config", "console-ring-start-hrv"] {
            try await press("action-\(action)", in: app, control, reaches: "r1") { _ in true }
        }
        let ringName = Data("EVEN R1_".utf8).map { String(format: "%02x", $0) }.joined()
        try await press("action-glassapps-g2-retry-ring-bind", in: app, control) { $0.contains(ringName) }

        go("/more/tools/whitelist", in: app)
        for action in ["g2-push-notification-settings", "g2-set-whitelist-disabled"] {
            try await press("action-glassapps-\(action)", in: app, control) { $0.part(12, 14) == "04" }
        }
    }

    // MARK: Helpers

    private func request(_ id: String, in app: XCUIApplication, _ control: EmulatorControl, command: (String) -> Bool) async throws {
        try await press(id, in: app, control, reaches: "r1") { $0.count >= 26 && $0.part(12, 14) == "02" && command($0.part(22, 24)) }
    }

    private func isOn(_ id: String, in app: XCUIApplication) -> Bool {
        reveal(id, in: app)
        return app.switches[id].firstMatch.value as? String == "1"
    }

    /// A press beside the label's text does not move a switch in a list, so this presses the control itself.
    private func flip(_ id: String, in app: XCUIApplication) {
        reveal(id, in: app)
        let row = app.switches[id].firstMatch
        row.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
    }
}

/// The firmware screen against the original updaters.
final class FirmwareUpdateUITests: FirmwareUITestCase {
    /// The app reads the original files from the cache named by EVEN_FIRMWARE_CACHE. They are never part of the app.
    private func cache() throws -> [String: String] {
        let environment = ProcessInfo.processInfo.environment
        guard let path = environment["EVEN_FIRMWARE_CACHE"], FileManager.default.fileExists(atPath: path + "/g2/2.5.1.12/bundle.bin") else {
            throw XCTSkip("Set EVEN_FIRMWARE_CACHE to use the original firmware files.")
        }
        let copy = FileManager.default.temporaryDirectory.appendingPathComponent("firmware-\(UUID().uuidString)")
        for file in ["g2/2.5.1.12/bundle.bin", "r1/2.5.1.0007/application.bin", "r1/2.5.1.0007/application.dat"] {
            let target = copy.appendingPathComponent(file)
            try FileManager.default.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
            try FileManager.default.copyItem(atPath: path + "/" + file, toPath: target.path)
        }
        addTeardownBlock { try? FileManager.default.removeItem(at: copy) }
        return ["EVEN_UI_TEST": "1", "EVEN_UI_FIRMWARE_CACHE": copy.path]
    }

    func testEachLensReportsItsOwnUpdateAndResetReturnsTheFormToTheStart() async throws {
        let (app, _) = try await launchWithReadyDevices(["G2_RIGHT", "G2_LEFT"], environment: cache())
        go("/apps/firmware", in: app)
        let start = "action-glassapps-g2-firmware-update-latest"
        XCTAssertFalse(try XCTUnwrap(reveal(start, in: app)).isEnabled)
        for lens in ["Right", "Left"] {
            choose(lens, for: "g2-firmware-lens", in: app)
            tap("g2-firmware-offline", in: app)
            until("the files are checked") { self.text("g2-firmware-status", in: app).hasPrefix("Verified") }
            if lens == "Left" {
                // The first update released the lenses, and the form says why it cannot start.
                XCTAssertTrue(text("g2-firmware-needs-link", in: app).contains("is not connected"))
                go("/more/devices", in: app)
                connectFound(["G2_RIGHT", "G2_LEFT"], in: app)
                app.tabBars.buttons["Library"].tap()
            }
            tap(start, in: app)
            XCTAssertTrue(app.staticTexts["Start firmware update on the G2 \(lens)?"].waitForExistence(timeout: 10))
            app.buttons["Start update"].firstMatch.tap()
            // The emulator has no G2 update service. A real lens is covered by the SDK's firmware transfer tests.
            until("the \(lens) lens answers", 120) { self.text("g2-firmware-error", in: app) == "G2 OTA service unavailable" }
            tap("action-glassapps-clear-ota-state", in: app)
            until("state cleared") { self.reveal("g2-firmware-error", in: app) == nil && self.reveal("g2-firmware-phase", in: app) == nil }
            XCTAssertFalse(try XCTUnwrap(reveal(start, in: app)).isEnabled)
        }
    }

    func testARingUpdateReleasesTheRingLinkAndCanBeCancelled() async throws {
        let (app, _) = try await launchWithReadyDevices(["R1"], environment: cache())
        go("/apps/firmware", in: app)
        tap("r1-firmware-offline", in: app)
        tap("action-glassapps-r1-firmware-update-latest", in: app)
        app.buttons["Start update"].firstMatch.tap()
        until("transfer starts", 120) { self.text("r1-firmware-progress", in: app).range(of: #"^(Init|Application) · "#, options: .regularExpression) != nil }
        // Another tab leaves the update running.
        go("/more/devices", in: app)
        XCTAssertNotEqual(phase("R1", in: app), "ready")
        // A second ring link would leave the ring in its bootloader, so the screen offers none and says why.
        let reason = "Ring update in progress. Wait for it to finish, or stop it in Firmware."
        XCTAssertEqual(text("ring-update-blocks-pairing", in: app), reason)
        XCTAssertFalse(try XCTUnwrap(reveal("action-devices-start-offline-pairing", in: app)).isEnabled)
        XCTAssertEqual(text("ring-update-blocks-R1", in: app), reason)
        XCTAssertFalse(try XCTUnwrap(reveal(Self.rows["R1"]!, in: app)).isEnabled)
        app.tabBars.buttons["Library"].tap()
        let progress = text("r1-firmware-progress", in: app)
        XCTAssertTrue(progress.hasPrefix("Init · ") || progress.hasPrefix("Application · "), progress)
        tap("r1-firmware-cancel", in: app)
        until("update stopped", 120) { self.text("r1-firmware-progress", in: app).hasPrefix("Transfer cancelled") }
    }

    private func choose(_ option: String, for id: String, in app: XCUIApplication) {
        guard let picker = reveal(id, in: app) else { return XCTFail("Missing \(id)") }
        picker.tap()
        let choice = app.buttons[option].firstMatch
        XCTAssertTrue(choice.waitForExistence(timeout: 10)); choice.tap()
    }
}

extension String {
    /// Characters from `start` up to `end`, or fewer when the text is shorter.
    func part(_ start: Int, _ end: Int) -> String { String(dropFirst(start).prefix(end - start)) }
}
