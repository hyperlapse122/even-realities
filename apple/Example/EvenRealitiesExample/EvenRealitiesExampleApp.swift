import SwiftUI
import EvenRealitiesCore
import EvenRealities
import EvenExampleData

@main
struct EvenRealitiesExampleApp: App {
    @StateObject private var model = ExampleModel()

    var body: some Scene {
        WindowGroup { ContentView(model: model) }
    }
}

struct ActionItem: Decodable, Identifiable, Hashable {
    let id: String
    let testID: String
    let handler: String
    var title: String {
        let prefix = id.split(separator: ".").last ?? ""
        return prefix.split(separator: "-").map { $0.capitalized }.joined(separator: " ")
    }
}

struct Destination: Decodable, Identifiable, Hashable {
    let path: String
    let title: String
    let actions: [ActionItem]
    var id: String { path }
}

@MainActor
final class ExampleModel: ObservableObject {
    @Published var client: EvenRealitiesClient
    @Published var transportName = "Bluetooth"
    @Published var bridgeURL = "ws://127.0.0.1:47811/"
    @Published var bridgeToken = ""
    @Published var connectionError: String?
    @Published private(set) var probing = false
    @Published private(set) var switching = false
    @Published private(set) var selectionLocked = false
    private let connection: ConnectionCoordinator
    private let hardwareOwnership = RingOwnershipStore(filename: "ring-ownership.hardware.json")
    private let emulatorOwnership = RingOwnershipStore(filename: "ring-ownership.emulator.json")
    let appsStore: LocalFeatureStore
    let toolsStore: LocalFeatureStore
    let audio = AudioFeatures()
    let notifications = NotificationFeatures()
    let notificationHistory = NotificationHistory(filename: "sample-notifications.json")
    let goMoreKey = GoMoreKeyCoordinator()
    let assistant = OnDeviceAssistant()
    let assistantHistory = AssistantHistory(filename: "assistant_history.native.json")
    let imageHub = ImageHubModel()
    /// A ring whose update stops stays in its bootloader, so the update goes on after its screen closes.
    let r1FirmwareUpdate = R1FirmwareScreenModel()
    lazy var evenAI = EvenAiController(audio: audio, assistant: assistant, history: assistantHistory)
    let hardwareHealth = HealthFeatures(filename: "health_history.hardware.native.json")
    let emulatorHealth = HealthFeatures(filename: "health_history.emulator.native.json")
    private let sharedStorage: EvenRealitiesCore.AppStorage?
    lazy var hardwareGoMore = GoMoreFeatures(storage: sharedStorage, filename: "gomore.hardware.tsv", source: .hardware)
    lazy var emulatorGoMore = GoMoreFeatures(storage: sharedStorage, filename: "gomore.emulator.tsv", source: .renode)
    let destinations: [Destination]

    init() {
        let directory = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let storage = Result {
        #if os(iOS)
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try FileManager.default.setAttributes([.protectionKey: FileProtectionType.complete], ofItemAtPath: directory.path)
        #endif
            return try EvenRealitiesCore.AppStorage(directory: directory.path)
        }
        sharedStorage = try? storage.get()
        appsStore = Self.featureStore(storage, directory: directory, document: .g2AppsData, filename: "g2_apps_data")
        toolsStore = Self.featureStore(storage, directory: directory, document: .toolsSettings, filename: "tools_settings",
                                       legacyTools: { ToolsValues.earlier(.standard) })
        let vault = ConnectionTargetVault()
        let environment = ProcessInfo.processInfo.environment
        let buildURL = environment["EVEN_EMULATOR_WS_URL"]
        let buildToken = environment["EVEN_EMULATOR_TOKEN"]
        let persisted: String?
        var storageError: String?
        do { persisted = try vault.load() } catch { persisted = nil; storageError = error.localizedDescription }
        let selection = selectConnectionFromEnvironment(url: buildURL, token: buildToken, persisted: persisted)
        let coordinator = ConnectionCoordinator(selection: selection, restoreError: storageError,
                                                hardware: { BluetoothTransport() }, save: vault.save, clear: vault.clear,
                                                configureClient: { $0.setGomoreAutoSetupEnabled(true) })
        connection = coordinator
        client = coordinator.client
        if let url = Bundle.main.url(forResource: "routes", withExtension: "json"),
           let data = try? Data(contentsOf: url),
           let values = try? JSONDecoder().decode([Destination].self, from: data) { destinations = values }
        else { destinations = [] }
        appsStore.onNotesChanged = { [weak self] notes in self?.cacheNotes(notes) }
        appsStore.onItemsChanged = { [weak self] items in self?.cacheQuicklist(items) }
        attachFeatures(to: client, health: hardwareHealth, renode: false)
        connectionError = coordinator.error
        selectionLocked = coordinator.locked
        coordinator.onSelection = { [weak self] client, target in
            guard let self else { return }
            self.goMoreKey.cancel()
            if self.r1FirmwareUpdate.active { self.r1FirmwareUpdate.cancel() }
            self.client = client
            if case let .emulator(address, token, _, _) = target {
                self.transportName = "Firmware emulator"
                self.attachFeatures(to: client, health: self.emulatorHealth, renode: true)
                self.bridgeURL = address
                self.bridgeToken = token
            } else if case .invalid = target {
                self.transportName = "Unavailable"
                self.attachFeatures(to: client, health: self.hardwareHealth, renode: false)
            } else {
                self.transportName = "Bluetooth"
                self.attachFeatures(to: client, health: self.hardwareHealth, renode: false)
            }
        }
        coordinator.onStatus = { [weak self] probing, error in
            self?.probing = probing
            self?.connectionError = error
        }
        coordinator.onSwitching = { [weak self] in self?.switching = $0 }
        switch coordinator.target {
        case .hardware: break
        case .invalid: transportName = "Unavailable"
        case let .emulator(address, token, _, _):
            transportName = "Connecting to emulator"; bridgeURL = address; bridgeToken = token
            coordinator.connectInitialEmulator()
        }
    }

    private static func featureStore(
        _ storage: Result<EvenRealitiesCore.AppStorage, Error>, directory: URL,
        document: AppDocument, filename: String, legacyTools: (() -> ToolsValues?)? = nil
    ) -> LocalFeatureStore {
        LocalFeatureStore(document: "\(filename).json",
                          legacyURL: directory.appendingPathComponent("\(filename).native.json"), legacyTools: legacyTools,
                          read: { try storage.get().readDocument(document: document) },
                          write: { try storage.get().writeDocument(document: document, text: $0) },
                          isCorrupt: { error in
                              if let native = error as? EvenRealitiesCore.StorageError, case .InvalidJson = native { return true }
                              return false
                          })
    }

    func useBluetooth() {
        connection.chooseHardware()
    }

    func useEmulator(url: String? = nil, persist: Bool = true, discovered: Bool = false, advertisedName: String? = nil) {
        connection.chooseEmulator(address: url ?? bridgeURL, code: bridgeToken, persist: persist, discovered: discovered, advertisedName: advertisedName)
    }

    var selectedConnectionTarget: ConnectionTarget { connection.target }

    func cancelProbe() {
        connection.cancelProbe()
    }

    func saveOwnership(_ snapshot: SessionSnapshot) {
        (transportName == "Bluetooth" ? hardwareOwnership : emulatorOwnership).saveIfChanged(snapshot.ringOwnership)
        let nextError = (transportName == "Bluetooth" ? hardwareOwnership : emulatorOwnership).error
        if ownershipError != nextError { ownershipError = nextError }
    }

    @Published private(set) var ownershipError: String?

    func cacheNotes(_ notes: [LocalNote], using target: EvenRealitiesClient? = nil) {
        let values = notes.map { ["id": $0.id.uuidString, "title": $0.title, "body": $0.body] }
        guard appsStore.error == nil, let data = try? JSONSerialization.data(withJSONObject: ["notes": values]),
              let payload = String(data: data, encoding: .utf8) else { return }
        (target ?? client).performAction("action.library.update-notes", payload: payload)
    }

    func cacheQuicklist(_ items: [LocalItem], using target: EvenRealitiesClient? = nil) {
        guard appsStore.error == nil else { return }
        let values = items.map { ["uid": $0.wireID, "title": $0.title, "completed": $0.done, "timestamp": $0.timestamp] as [String: Any] }
        guard let data = try? JSONSerialization.data(withJSONObject: ["items": values]),
              let payload = String(data: data, encoding: .utf8) else { return }
        (target ?? client).performAction("action.library.update-quicklist", payload: payload)
    }

    func route(_ path: String) -> Destination? { destinations.first { $0.path == path } }

    private func attachFeatures(to client: EvenRealitiesClient, health: HealthFeatures, renode: Bool) {
        let ownership = renode ? emulatorOwnership : hardwareOwnership
        ownership.restore(to: client)
        ownershipError = ownership.error
        cacheNotes(appsStore.notes, using: client)
        cacheQuicklist(appsStore.items, using: client)
        restoreNotificationHistory(to: client, renode: renode)
        evenAI.bind(client: client, renode: renode)
        goMoreKey.prepare(client: client, emulator: renode)
        client.onProtocolEvent = { [weak self, weak client, weak health] event in
            guard let self, let client else { return }
            self.audio.accept(event); health?.accept(event)
            (renode ? self.emulatorGoMore : self.hardwareGoMore).accept(event)
            self.evenAI.accept(event, client: client)
        }
    }

    private func restoreNotificationHistory(to client: EvenRealitiesClient, renode: Bool) {
        guard notificationHistory.error == nil else { return }
        let records = notificationHistory.entries.map { ["id": $0.id, "timeMs": $0.timeMs, "appName": $0.appName, "title": $0.title, "message": $0.message] as [String: Any] }
        let preferences = preferenceFields(toolsStore.tools.prefs, emulator: renode)
        let fields: [String: Any] = ["recentNotifications": records, "lastNotificationId": notificationHistory.lastNotificationID, "acknowledgedSequence": 0, "ownPackageId": "dev.h82.evenrealities.example", "preferences": preferences]
        do {
            let payload = String(decoding: try JSONSerialization.data(withJSONObject: fields), as: UTF8.self)
            let response = try client.notificationHostEvent(operation: "begin", payload: payload)
            guard let object = try JSONSerialization.jsonObject(with: Data(response.utf8)) as? [String: Any], let owner = object["owner"] as? NSNumber else { throw CocoaError(.coderReadCorrupt) }
            let drained = String(decoding: try JSONSerialization.data(withJSONObject: ["owner": owner, "events": []]), as: UTF8.self)
            _ = try client.notificationHostEvent(operation: "drained", payload: drained)
            restoreAllowedApps(toolsStore.tools, to: client)
        } catch { connectionError = "Could not restore notification state: \(error.localizedDescription)" }
    }
}

/// A new session starts with the default list, so replay the saved one before the first upload can replace it.
@MainActor
func restoreAllowedApps(_ saved: ToolsValues, to client: EvenRealitiesClient) {
    func change(_ action: String, _ fields: [String: Any]) {
        guard let data = try? JSONSerialization.data(withJSONObject: fields) else { return }
        client.performAction(action, payload: String(decoding: data, as: UTF8.self))
    }
    for app in AllowedApp.defaults where !saved.allowedApps.contains(app) { change("action.tools.g2-remove-whitelist-app", ["appId": app.id]) }
    for app in saved.allowedApps where !AllowedApp.defaults.contains(app) { change("action.tools.g2-add-whitelist-app", ["appId": app.id, "appName": app.name]) }
}

struct ContentView: View {
    @ObservedObject var model: ExampleModel
    var body: some View {
        TabView {
            NavigationStack { HomeScreen(model: model, client: model.client) }
                .tabItem { Label("Home", systemImage: "house") }
            NavigationStack { DestinationScreen(model: model, destination: model.route("/ai")) }
                .tabItem { Label("Talk", systemImage: "waveform") }
            NavigationStack { DestinationList(model: model, path: "/apps", title: "Library", destinations: model.destinations.filter { $0.path.hasPrefix("/apps/") }) }
                .tabItem { Label("Library", systemImage: "square.grid.2x2") }
            NavigationStack { GearScreen(model: model) }
                .tabItem { Label("Gear", systemImage: "gearshape") }
        }
        // An open keyboard covers the tabs, so scrolling any screen puts it away.
        .scrollDismissesKeyboard(.immediately)
        // The screens stay mounted, so a new session keeps the reader's place.
        .disabled(model.switching)
        .overlay {
            if model.switching {
                ProgressView("Starting session…")
                    .padding().background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
                    .accessibilityIdentifier("session-starting")
            }
        }
        .onReceive(model.client.$snapshot) {
            model.evenAI.connectionChanged($0); model.saveOwnership($0)
            model.goMoreKey.observe(client: model.client, emulator: model.transportName == "Firmware emulator")
        }
    }
}

struct HomeScreen: View {
    @ObservedObject var model: ExampleModel
    @ObservedObject var client: EvenRealitiesClient
    var body: some View {
        List {
            Section {
                NavigationLink { ConnectionScreen(model: model) } label: {
                    Label("Connect devices", systemImage: "eyeglasses")
                }.accessibilityIdentifier("home-connection")
                Text(HomeShortcuts.connectionStatus(readyCount: client.snapshot.links.filter { $0.phase == .ready }.count))
                    .font(.subheadline).foregroundStyle(.secondary)
                    .accessibilityIdentifier("home-connection-status")
            }
            ForEach(HomeShortcuts.groups) { group in
                Section(group.id) {
                    ForEach(group.shortcuts) { shortcut in
                        switch shortcut.target {
                        case .connection:
                            NavigationLink { ConnectionScreen(model: model) } label: { shortcutLabel(shortcut) }
                                .accessibilityIdentifier(shortcut.id)
                        case .destination(let path):
                            if let destination = model.route(path) {
                                NavigationLink { DestinationScreen(model: model, destination: destination) } label: { shortcutLabel(shortcut) }
                                    .accessibilityIdentifier(shortcut.id)
                            }
                        }
                    }
                }
            }
            Section {
                Text("An independent project. Not affiliated with Even Realities.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        }
        .accessibilityIdentifier("screen-/")
        .actionStatus(client)
        .navigationTitle("My glasses")
    }

    private func shortcutLabel(_ shortcut: HomeShortcut) -> some View {
        Label {
            VStack(alignment: .leading) {
                Text(shortcut.title)
                if let detail = shortcut.detail { Text(detail).font(.caption).foregroundStyle(.secondary) }
            }
        } icon: { Image(systemName: shortcut.symbol) }
    }
}

struct GearScreen: View {
    @ObservedObject var model: ExampleModel
    var body: some View {
        List {
            Section("Connection") {
                NavigationLink { ConnectionScreen(model: model) } label: { Label("Devices", systemImage: "eyeglasses") }
                    .accessibilityIdentifier("tab-devices").accessibilityLabel("Devices tab")
                if let status = model.route("/more/status") {
                    NavigationLink { DestinationScreen(model: model, destination: status) } label: { Label("Status", systemImage: "waveform.path.ecg") }
                        .accessibilityIdentifier("tab-status").accessibilityLabel("Status tab")
                }
            }
            Section("Manage") {
                NavigationLink { DestinationList(model: model, path: "/more/settings", title: "Settings", destinations: model.destinations.filter { $0.path.hasPrefix("/more/settings/") }) } label: { Label("Settings", systemImage: "slider.horizontal.3") }
                    .accessibilityIdentifier("tab-settings").accessibilityLabel("Settings tab")
                NavigationLink { DestinationList(model: model, path: "/more/tools", title: "Tools", destinations: model.destinations.filter { $0.path.hasPrefix("/more/tools/") }) } label: { Label("Tools", systemImage: "wrench.and.screwdriver") }
                    .accessibilityIdentifier("tab-tools").accessibilityLabel("Tools tab")
                ForEach(["/more/console", "/more/diagnostics", "/more/info"], id: \.self) { path in
                    if let route = model.route(path) {
                        NavigationLink(route.title) { DestinationScreen(model: model, destination: route) }
                            .accessibilityIdentifier("tab-\(path.split(separator: "/").last ?? "")")
                            .accessibilityLabel("\(route.title) tab")
                    }
                }
            }
        }
        .accessibilityIdentifier("screen-/more")
        .actionStatus(model.client)
        .navigationTitle("Gear")
    }
}

struct DestinationList: View {
    @ObservedObject var model: ExampleModel
    let path: String
    let title: String
    let destinations: [Destination]
    var body: some View {
        List(destinations) { destination in
            NavigationLink(destination.title) { DestinationScreen(model: model, destination: destination) }
                .accessibilityIdentifier(identifier(destination.path))
        }
        .accessibilityIdentifier("screen-\(path)")
        .actionStatus(model.client)
        .navigationTitle(title)
    }

    private func identifier(_ destination: String) -> String {
        let name = destination.split(separator: "/").last ?? ""
        switch path {
        case "/more/settings": return "settings-\(name)-toggle"
        case "/more/tools": return "tools-\(name)-card-toggle"
        default: return "apps-section-tab-\(name)"
        }
    }
}
