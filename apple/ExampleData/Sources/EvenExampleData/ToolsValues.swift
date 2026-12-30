import Foundation

public struct NotificationPrefs: Equatable, Sendable {
    public static let durations = 3...30
    public var enabled = true
    public var autoDisplay = true
    public var durationSec = 8
    public var avoidDisturb = false
    public init(enabled: Bool = true, autoDisplay: Bool = true, durationSec: Int = 8, avoidDisturb: Bool = false) {
        self.enabled = enabled; self.autoDisplay = autoDisplay; self.durationSec = durationSec; self.avoidDisturb = avoidDisturb
    }
}

public struct AllowedApp: Equatable, Identifiable, Sendable {
    public let id: String
    public let name: String
    public init(id: String, name: String) { self.id = id; self.name = name }

    public static let limit = 60
    public static let defaults = [
        AllowedApp(id: "com.android.even_calendar", name: "Calendar"),
        AllowedApp(id: "com.android.even_phone", name: "Phone"),
        AllowedApp(id: "com.android.even_sms", name: "Messages"),
        AllowedApp(id: "com.google.android.gm", name: "Gmail"),
        AllowedApp(id: "com.kakao.talk", name: "KakaoTalk"),
        AllowedApp(id: "dev.h82.evenrealities.example", name: "EvenRealities"),
    ]
}

/// Which kinds of notification the glasses accept, beside the list of apps.
public struct AllowedKinds: Equatable, Sendable {
    public var apps = true
    public var calendar = true
    public var calls = true
    public var messages = true
    public var mail = true
    public init() {}
}

public struct SampleWeather: Equatable, Sendable {
    public var city: String
    public var temperature: Int
    public var condition: String
    public var icon: Int
    public init(city: String, temperature: Int, condition: String, icon: Int) {
        self.city = city; self.temperature = temperature; self.condition = condition; self.icon = icon
    }
    public static let sample = SampleWeather(city: "Seoul", temperature: 22, condition: "Sunny", icon: 1)
}

public struct SampleEvent: Equatable, Sendable {
    public let title: String
    public let time: String
    public let location: String
    public init(title: String, time: String, location: String) { self.title = title; self.time = time; self.location = location }
    public static let samples = [
        SampleEvent(title: "Design review", time: "10:00-11:00", location: "Meeting room A"),
        SampleEvent(title: "Lunch walk", time: "12:30-13:00", location: "Park"),
        SampleEvent(title: "Development meeting", time: "15:00-16:00", location: "Online"),
    ]
}

public struct SavedTranslation: Equatable, Sendable {
    public let target: String
    public let output: String
    public init(target: String, output: String) { self.target = target; self.output = output }
}

/// The tool choices kept in the versioned tools document beside notes and the quick list.
public struct ToolsValues: Equatable, Sendable {
    public var prefs = NotificationPrefs()
    public var allowedApps = AllowedApp.defaults
    public var allowedKinds = AllowedKinds()
    public var whitelistDisabled = false
    public var weather = SampleWeather.sample
    public var events = SampleEvent.samples
    public var translation: SavedTranslation?
    public init() {}

    var json: [String: Any] {
        [
            "notificationPrefs": ["enabled": prefs.enabled, "autoDisplay": prefs.autoDisplay, "durationSec": prefs.durationSec,
                                  "avoidDisturb": prefs.avoidDisturb] as [String: Any],
            "whitelistApps": allowedApps.map { ["id": $0.id, "name": $0.name] },
            "whitelistKinds": ["apps": allowedKinds.apps, "calendar": allowedKinds.calendar, "calls": allowedKinds.calls,
                               "messages": allowedKinds.messages, "mail": allowedKinds.mail],
            "whitelistDisabled": whitelistDisabled,
            "weather": ["city": weather.city, "temperature": weather.temperature, "condition": weather.condition, "icon": weather.icon] as [String: Any],
            "events": events.map { ["title": $0.title, "time": $0.time, "location": $0.location] },
            "lastTranslation": translation.map { ["target": $0.target, "output": $0.output] } ?? NSNull(),
        ]
    }

    /// One damaged section falls back alone, so a bad weather record cannot hide the allowed apps.
    init(json: [String: Any], fallback: ToolsValues) {
        self = fallback
        if let saved = json["notificationPrefs"] as? [String: Any] {
            let other = NotificationPrefs()
            prefs = NotificationPrefs(enabled: flag(saved["enabled"]) ?? other.enabled, autoDisplay: flag(saved["autoDisplay"]) ?? other.autoDisplay,
                                      durationSec: number(saved["durationSec"]).map(clampDuration) ?? other.durationSec,
                                      avoidDisturb: flag(saved["avoidDisturb"]) ?? other.avoidDisturb)
        }
        if let rows = json["whitelistApps"] as? [Any] {
            allowedApps = Array(rows.compactMap { row -> AllowedApp? in
                guard let row = row as? [String: Any], let id = trimmed(row["id"]) else { return nil }
                return AllowedApp(id: id, name: trimmed(row["name"]) ?? id)
            }.prefix(AllowedApp.limit))
        }
        if let kinds = json["whitelistKinds"] as? [String: Any] {
            allowedKinds.apps = flag(kinds["apps"]) ?? true
            allowedKinds.calendar = flag(kinds["calendar"]) ?? true
            allowedKinds.calls = flag(kinds["calls"]) ?? true
            allowedKinds.messages = flag(kinds["messages"]) ?? true
            allowedKinds.mail = flag(kinds["mail"]) ?? true
        }
        whitelistDisabled = flag(json["whitelistDisabled"]) ?? fallback.whitelistDisabled
        if let saved = json["weather"] as? [String: Any], let city = saved["city"] as? String,
           let condition = saved["condition"] as? String, let temperature = number(saved["temperature"]) {
            weather = SampleWeather(city: city, temperature: temperature, condition: condition, icon: number(saved["icon"]) ?? SampleWeather.sample.icon)
        }
        if let rows = json["events"] as? [Any] {
            events = rows.compactMap { row in
                guard let row = row as? [String: Any], let title = row["title"] as? String, let time = row["time"] as? String,
                      let location = row["location"] as? String else { return nil }
                return SampleEvent(title: title, time: time, location: location)
            }
        }
        if let saved = json["lastTranslation"] {
            translation = (saved as? [String: Any]).flatMap { row in
                guard let target = row["target"] as? String, let output = row["output"] as? String else { return nil }
                return SavedTranslation(target: target, output: output)
            }
        }
    }

    /// Earlier builds kept each section in its own preference. Nil when there is nothing to carry over.
    public static func earlier(_ defaults: UserDefaults) -> ToolsValues? {
        let keys = ["notificationEnabled", "notificationAutoDisplay", "notificationDuration", "notificationAvoidDisturb",
                    "mockTranslationTarget", "mockTranslationOutput", "mockWeatherCity", "mockWeatherCondition", "mockWeatherTemperature",
                    "mockBriefingEvents", "whitelistApps", "whitelistCalendar", "whitelistCall", "whitelistMessage", "whitelistMail", "whitelistEnabled"]
        guard keys.contains(where: { defaults.object(forKey: $0) != nil }) else { return nil }
        func parsed(_ key: String) -> Any? {
            defaults.string(forKey: key).flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) }
        }
        var json: [String: Any] = [
            "notificationPrefs": ["enabled": "notificationEnabled", "autoDisplay": "notificationAutoDisplay", "durationSec": "notificationDuration",
                                  "avoidDisturb": "notificationAvoidDisturb"].compactMapValues(defaults.object(forKey:)),
            "whitelistKinds": ["apps": "whitelistEnabled", "calendar": "whitelistCalendar", "calls": "whitelistCall",
                               "messages": "whitelistMessage", "mail": "whitelistMail"].compactMapValues(defaults.object(forKey:)),
            "weather": ["city": defaults.string(forKey: "mockWeatherCity") ?? SampleWeather.sample.city,
                        "condition": defaults.string(forKey: "mockWeatherCondition") ?? SampleWeather.sample.condition,
                        "temperature": defaults.object(forKey: "mockWeatherTemperature") ?? SampleWeather.sample.temperature] as [String: Any],
        ]
        if let apps = parsed("whitelistApps") { json["whitelistApps"] = apps }
        // Events had no place before.
        if let events = parsed("mockBriefingEvents") as? [[String: Any]] { json["events"] = events.map { ["location": ""].merging($0) { $1 } } }
        if let output = defaults.string(forKey: "mockTranslationOutput"), !output.isEmpty {
            json["lastTranslation"] = ["target": defaults.string(forKey: "mockTranslationTarget") ?? "ja", "output": output]
        }
        return ToolsValues(json: json, fallback: ToolsValues())
    }
}

private func clampDuration(_ value: Int) -> Int { min(max(value, NotificationPrefs.durations.lowerBound), NotificationPrefs.durations.upperBound) }

private func trimmed(_ value: Any?) -> String? {
    (value as? String).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.flatMap { $0.isEmpty ? nil : $0 }
}

private func isBoolean(_ value: NSNumber) -> Bool { value === NSNumber(value: true) || value === NSNumber(value: false) }
private func flag(_ value: Any?) -> Bool? { (value as? NSNumber).flatMap { isBoolean($0) ? $0.boolValue : nil } }
private func number(_ value: Any?) -> Int? { (value as? NSNumber).flatMap { isBoolean($0) ? nil : Int(exactly: $0.doubleValue.rounded(.towardZero)) } }

public enum ToolInputError: LocalizedError, Equatable {
    case weatherText, eventTitle, appID, listedApp, tooManyApps
    public var errorDescription: String? {
        switch self {
        case .weatherText: "Enter a city and conditions."
        case .eventTitle: "Enter an event title."
        case .appID: "Enter an app identifier."
        case .listedApp: "This app is already listed."
        case .tooManyApps: "The list is limited to \(AllowedApp.limit) apps. Remove one first."
        }
    }
}

extension ToolsValues {
    public mutating func setWeather(city: String, condition: String, temperature: Int) throws {
        guard let city = trimmed(city), let condition = trimmed(condition) else { throw ToolInputError.weatherText }
        weather = SampleWeather(city: city, temperature: temperature, condition: condition, icon: weather.icon)
    }

    public mutating func addEvent(title: String, time: String, location: String) throws {
        guard let title = trimmed(title) else { throw ToolInputError.eventTitle }
        events.append(SampleEvent(title: title, time: trimmed(time) ?? "", location: trimmed(location) ?? ""))
    }

    public mutating func allow(id: String, name: String) throws {
        guard let id = trimmed(id) else { throw ToolInputError.appID }
        guard !allowedApps.contains(where: { $0.id == id }) else { throw ToolInputError.listedApp }
        guard allowedApps.count < AllowedApp.limit else { throw ToolInputError.tooManyApps }
        allowedApps.append(AllowedApp(id: id, name: trimmed(name) ?? id))
    }
}
