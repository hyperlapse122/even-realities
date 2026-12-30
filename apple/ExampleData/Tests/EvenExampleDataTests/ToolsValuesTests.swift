import XCTest
@testable import EvenExampleData

@MainActor
final class ToolsValuesTests: XCTestCase {
    private struct Damaged: Error {}
    /// The app keeps this file through the SDK, which refuses text that is not JSON.
    private final class File {
        var text: String?
        var readError: Error?
        var writeError: Error?
        init(_ text: String? = nil) { self.text = text }
    }

    private func open(_ file: File, legacy: ToolsValues? = nil) -> LocalFeatureStore {
        LocalFeatureStore(document: "tools_settings.json", legacyURL: URL(fileURLWithPath: "/nonexistent/\(UUID())"), legacyTools: { legacy },
                          read: {
                              if let error = file.readError { throw error }
                              if let text = file.text { guard (try? JSONSerialization.jsonObject(with: Data(text.utf8))) != nil else { throw Damaged() } }
                              return file.text
                          },
                          write: { if let error = file.writeError { throw error }; file.text = $0 },
                          isCorrupt: { $0 is Damaged })
    }

    private var choices: ToolsValues {
        var value = ToolsValues()
        value.prefs = NotificationPrefs(enabled: false, autoDisplay: false, durationSec: 12, avoidDisturb: true)
        value.allowedApps = [AllowedApp(id: "app.id", name: "App")]
        value.allowedKinds.mail = false
        value.whitelistDisabled = true
        value.weather = SampleWeather(city: "Busan", temperature: -3, condition: "Snow", icon: 7)
        value.events = [SampleEvent(title: "Review", time: "09:00", location: "Room")]
        value.translation = SavedTranslation(target: "ko", output: "안녕")
        return value
    }

    func testEveryToolChoiceSurvivesAReopenBesideTheNotes() throws {
        let file = File()
        let first = open(file)
        XCTAssertEqual(first.storageText, "Saved tools: nothing saved yet, showing defaults")
        XCTAssertEqual(first.tools, ToolsValues())
        first.addNote(title: "Kept", body: "body")
        XCTAssertTrue(first.updateTools { $0 = self.choices })
        let again = open(file)
        XCTAssertEqual(again.tools, choices)
        XCTAssertEqual(again.notes.map(\.title), ["Kept"])
        XCTAssertEqual(again.storageText, "Saved tools: loaded")
        let object = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(XCTUnwrap(file.text).utf8)) as? [String: Any])
        XCTAssertEqual(object["version"] as? Int, 1)
    }

    func testDamagedStorageShowsDefaultsReportsItAndStaysOnDisk() {
        for raw in ["{broken", #"{"version":2,"notes":[],"items":[]}"#] {
            let file = File(raw)
            let store = open(file)
            XCTAssertEqual(store.storageStatus, .corrupt)
            XCTAssertEqual(store.tools, ToolsValues())
            XCTAssertTrue(store.storageText.contains("damaged"))
            XCTAssertFalse(store.updateTools { $0 = self.choices })
            XCTAssertEqual(store.tools, choices, "The choice applies until the app closes")
            XCTAssertEqual(file.text, raw)
        }
    }

    func testAFailedReadOrWriteIsReportedWithItsCause() {
        let unreadable = File("{}")
        unreadable.readError = CocoaError(.fileReadNoPermission)
        let blocked = open(unreadable)
        XCTAssertEqual(blocked.storageStatus, .error)
        XCTAssertTrue(blocked.storageText.hasPrefix("Saved tools: Reading tools_settings.json failed: "), blocked.storageText)

        let file = File()
        let store = open(file)
        file.writeError = CocoaError(.fileWriteOutOfSpace)
        XCTAssertFalse(store.updateTools { $0 = self.choices })
        XCTAssertEqual(store.storageStatus, .error)
        XCTAssertTrue(store.storageText.hasPrefix("Saved tools: Writing tools_settings.json failed: "), store.storageText)
        XCTAssertEqual(store.tools, choices, "The choice applies until the app closes")
        file.writeError = nil
        store.addNote(title: "Later", body: "A later write works again")
        XCTAssertEqual(store.storageStatus, .loaded)
        XCTAssertEqual(open(file).tools, choices)
    }

    func testABadSectionFallsBackAlone() {
        let store = open(File("""
        {"version":1,"notes":[],"items":[],"notificationPrefs":{"enabled":false,"durationSec":99,"autoDisplay":"yes","avoidDisturb":1},
         "weather":{"city":3},"whitelistApps":[{"id":" a ","name":" "},{"name":"no id"},7],"whitelistDisabled":"no",
         "events":[{"title":"T","time":"1","location":"L"},{"title":"T"}],"lastTranslation":{"target":"ko"}}
        """))
        XCTAssertEqual(store.storageStatus, .loaded)
        XCTAssertEqual(store.tools.prefs, NotificationPrefs(enabled: false, durationSec: 30))
        XCTAssertEqual(store.tools.weather, .sample)
        XCTAssertEqual(store.tools.allowedApps, [AllowedApp(id: "a", name: "a")])
        XCTAssertFalse(store.tools.whitelistDisabled)
        XCTAssertEqual(store.tools.events, [SampleEvent(title: "T", time: "1", location: "L")])
        XCTAssertNil(store.tools.translation)
    }

    func testEarlierPreferencesMoveIntoTheDocumentOnce() throws {
        let suite = "ToolsValuesTests.\(UUID())"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        XCTAssertNil(ToolsValues.earlier(defaults))
        defaults.set(false, forKey: "notificationEnabled")
        defaults.set(20, forKey: "notificationDuration")
        defaults.set(#"[{"id":"app.id","name":"App"}]"#, forKey: "whitelistApps")
        defaults.set(false, forKey: "whitelistMail")
        defaults.set("Busan", forKey: "mockWeatherCity")
        defaults.set(#"[{"title":"Review","time":"09:00"}]"#, forKey: "mockBriefingEvents")
        defaults.set("こんにちは", forKey: "mockTranslationOutput")
        let earlier = try XCTUnwrap(ToolsValues.earlier(defaults))
        // An earlier build already saved notes in this document, without any tool choice.
        let file = File(#"{"version":1,"notes":[],"items":[]}"#)
        let store = open(file, legacy: earlier)
        XCTAssertEqual(store.tools.prefs, NotificationPrefs(enabled: false, durationSec: 20))
        XCTAssertEqual(store.tools.allowedApps, [AllowedApp(id: "app.id", name: "App")])
        XCTAssertFalse(store.tools.allowedKinds.mail)
        XCTAssertTrue(store.tools.allowedKinds.calls)
        XCTAssertEqual(store.tools.weather, SampleWeather(city: "Busan", temperature: 22, condition: "Sunny", icon: 1))
        XCTAssertEqual(store.tools.events, [SampleEvent(title: "Review", time: "09:00", location: "")])
        XCTAssertEqual(store.tools.translation, SavedTranslation(target: "ja", output: "こんにちは"))
        XCTAssertTrue(store.updateTools { $0.allowedApps = []; $0.translation = nil })
        XCTAssertEqual(open(file, legacy: earlier).tools.allowedApps, [])
        XCTAssertNil(open(file, legacy: earlier).tools.translation)
    }

    func testInvalidInputChangesNothing() throws {
        let file = File()
        let store = open(file)
        for (expected, change) in [
            (ToolInputError.weatherText, { try $0.setWeather(city: " ", condition: "Rain", temperature: 1) }),
            (.eventTitle, { try $0.addEvent(title: "\n", time: "1", location: "") }),
            (.appID, { try $0.allow(id: " ", name: "Name") }),
            (.listedApp, { try $0.allow(id: " com.kakao.talk ", name: "") }),
        ] as [(ToolInputError, (inout ToolsValues) throws -> Void)] {
            XCTAssertThrowsError(try store.updateTools(change)) { XCTAssertEqual($0 as? ToolInputError, expected) }
        }
        XCTAssertNil(file.text)
        for index in store.tools.allowedApps.count..<AllowedApp.limit { try store.updateTools { try $0.allow(id: "app.\(index)", name: "") } }
        XCTAssertThrowsError(try store.updateTools { try $0.allow(id: "one.more", name: "") }) { XCTAssertEqual($0 as? ToolInputError, .tooManyApps) }
        XCTAssertEqual(open(file).tools.allowedApps.count, 60)
    }
}
