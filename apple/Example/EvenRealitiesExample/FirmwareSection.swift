import SwiftUI
import UniformTypeIdentifiers
import EvenRealities

struct FirmwareSection: View {
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var reset: FirmwareResetCoordinator
    @ObservedObject var acquire: FirmwareAcquireModel
    @State private var role: DeviceRole = .right
    @State private var showImporter = false
    @State private var showConfirmation = false
    @State private var bundle: Data?
    @State private var fileName = ""
    @State private var error: String?
    @State private var loading = false
    @State private var verifying = false
    @State private var resetStatus: String?
    private let expectedSize = 4_627_169

    @MainActor private func verifyInstallation() async {
        guard !verifying else { return }
        verifying = true
        defer { verifying = false }
        do { try await client.reconnectG2AndVerifyInstallation(); error = nil }
        catch is CancellationError { }
        catch { self.error = error.localizedDescription }
    }

    private func installationStatus(_ status: G2InstallationStatus) -> String {
        switch status {
        case .accepted: "Transfer accepted; version not yet verified"
        case .unavailable: "Installed version unavailable"
        case .mismatch: "Installed version does not match"
        case .confirmed: "Installed version confirmed"
        }
    }

    private var active: Bool {
        guard let phase = client.snapshot.g2OtaPhase else { return false }
        return !["Complete", "Cancelled", "Failed"].contains(phase)
    }
    private var targetReady: Bool { client.snapshot.links.contains { $0.role == role.coreRole && $0.phase == .ready } }

    var body: some View {
        Section("G2 firmware 2.5.1.12") {
            Text("Choose the pinned vendor bundle. It is checked before transfer and is not included in this app.")
                .font(.footnote).foregroundStyle(.secondary)
            ActionConstraint(id: "action.glassapps.g2-firmware-update-latest")
            Picker("Lens", selection: $role) { Text("Right").tag(DeviceRole.right); Text("Left").tag(DeviceRole.left) }
                .accessibilityIdentifier("g2-firmware-lens")
            Button("Get pinned vendor firmware") {
                acquire.start(role: role.coreRole, version: "2.5.1.12") { files in
                    bundle = files.bundle; fileName = "Verified 2.5.1.12"; error = nil
                }
            }.disabled(active || loading || acquire.busy).accessibilityIdentifier("g2-firmware-get")
            Button("Use cached firmware offline") {
                acquire.start(role: role.coreRole, version: "2.5.1.12", offline: true) { files in
                    bundle = files.bundle; fileName = "Verified 2.5.1.12"; error = nil
                }
            }.disabled(active || loading || acquire.busy).accessibilityIdentifier("g2-firmware-offline")
            if acquire.busy { Button("Cancel firmware request") { acquire.cancel() } }
            if !acquire.status.isEmpty { Text(acquire.status).font(.footnote).accessibilityIdentifier("g2-firmware-status") }
            Button("Choose firmware bundle") { showImporter = true }.disabled(active || loading || acquire.busy)
            if !fileName.isEmpty { LabeledContent("Selected file", value: fileName) }
            if loading { ProgressView("Reading firmware…") }
            Button("Start G2 update") { showConfirmation = true }
                .disabled(bundle == nil || !targetReady || active || loading || acquire.busy)
                .accessibilityIdentifier("action-glassapps-g2-firmware-update-latest")
            if bundle != nil, !targetReady, !active {
                Text("The \(role.title) is not connected. Connect it in Devices, then start the update.")
                    .font(.footnote).foregroundStyle(.secondary).accessibilityIdentifier("g2-firmware-needs-link")
            }
            if active {
                Button("Cancel G2 update", role: .destructive) { client.performAction("action.firmware.cancel") }
            }
            if let phase = client.snapshot.g2OtaPhase {
                LabeledContent("Transfer", value: phase).accessibilityElement(children: .combine).accessibilityIdentifier("g2-firmware-phase")
                if client.snapshot.g2OtaComponentCount > 0 {
                    LabeledContent("Component", value: "\(min(client.snapshot.g2OtaComponent + 1, client.snapshot.g2OtaComponentCount)) / \(client.snapshot.g2OtaComponentCount)")
                    LabeledContent("Offset", value: "\(client.snapshot.g2OtaOffset) bytes").accessibilityIdentifier("g2-firmware-progress")
                }
                if let detail = client.snapshot.g2OtaError { Text(detail).foregroundStyle(.red).accessibilityIdentifier("g2-firmware-error") }
            }
            Button("Reset firmware state", role: .destructive) {
                reset.reset { client.clearFirmwareState() }
                bundle = nil; fileName = ""; error = nil
                resetStatus = "Firmware state cleared."
            }.accessibilityIdentifier("action-glassapps-clear-ota-state")
            if let resetStatus { Text(resetStatus).accessibilityIdentifier("firmware-reset-status") }
            if verifying { ProgressView("Reconnecting to verify the installed version…") }
            if client.snapshot.g2OtaPhase == "Complete", client.snapshot.g2Installation?.status != .confirmed, !verifying {
                Button("Reconnect and verify") { Task { await verifyInstallation() } }
            }
            if let installation = client.snapshot.g2Installation {
                LabeledContent("Installation", value: installationStatus(installation.status))
                LabeledContent("Expected version", value: installation.expectedVersion)
                LabeledContent("Observed version", value: installation.observedVersion ?? "Not available")
            }
            if let error = error ?? client.error { Text(error).foregroundStyle(.red) }
            Text("Transfer acceptance alone does not verify the installed version. Physical G2 updates have not been validated by this project.")
                .font(.footnote).foregroundStyle(.secondary)
        }
        .task(id: client.snapshot.g2OtaPhase) {
            if client.snapshot.g2OtaPhase == "Complete", client.snapshot.g2Installation?.status == .accepted {
                await verifyInstallation()
            }
        }
        .fileImporter(isPresented: $showImporter, allowedContentTypes: [.data]) { result in
            switch result {
            case .failure(let failure): error = failure.localizedDescription
            case .success(let url):
                loading = true; error = nil; bundle = nil; fileName = ""
                Task {
                    let accessed = url.startAccessingSecurityScopedResource()
                    defer { if accessed { url.stopAccessingSecurityScopedResource() }; loading = false }
                    do {
                        let expected = expectedSize
                        let bytes = try await Task.detached(priority: .userInitiated) {
                            let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize
                            guard size == expected else { throw FirmwareInputError.invalidSize }
                            return try Data(contentsOf: url, options: .mappedIfSafe)
                        }.value
                        guard bytes.count == expectedSize else { throw FirmwareInputError.invalidSize }
                        bundle = bytes; fileName = url.lastPathComponent
                    } catch { self.error = error.localizedDescription }
                }
            }
        }
        .confirmationDialog("Start firmware update on the \(role.title)?", isPresented: $showConfirmation, titleVisibility: .visible) {
            Button("Start update", role: .destructive) {
                resetStatus = nil
                guard let bundle, let target = client.snapshot.links.first(where: { $0.role == role.coreRole && $0.phase == .ready }) else {
                    error = "The selected lens is no longer ready."
                    return
                }
                client.startG2FirmwareInstall(role: role, deviceId: target.deviceId, version: "2.5.1.12", bundle: bundle)
            }
        } message: { Text("The SDK verifies the pinned bundle and reconnects the selected lens in firmware mode before sending it.") }
    }
}

private enum FirmwareInputError: LocalizedError {
    case invalidSize
    case invalidR1Size
    var errorDescription: String? {
        switch self {
        case .invalidSize: "The file size does not match the pinned G2 2.5.1.12 bundle."
        case .invalidR1Size: "The file size does not match a pinned R1 firmware input."
        }
    }
}

@MainActor
final class R1FirmwareScreenModel: ObservableObject {
    @Published var version = "2.5.1.0007"
    @Published var initData: Data?
    @Published var appData: Data?
    @Published var message = "Choose the signed init packet and matching application."
    @Published var progress = 0.0
    @Published var active = false
    @Published var diagnostics: [String] = []
    /// A new ring link would replace the update's own and leave the ring in its bootloader.
    var ringBlocked: String? { active ? "Ring update in progress. Wait for it to finish, or stop it in Firmware." : nil }
    private var updater: R1FirmwareUpdater?
    private var task: Task<Void, Never>?
    private var epoch = FirmwareJobEpoch()

    func start(client: EvenRealitiesClient, url: String, token: String) {
        guard !active, let initData, let appData, let endpoint = URL(string: url) else { return }
        do {
            let peer = try client.r1FirmwareTarget()
            let transport = try EmulatorTransport(url: endpoint, token: token)
            let updater = R1FirmwareUpdater(transport: transport, releaseSession: { try await client.releaseForFirmware(.ring) })
            self.updater = updater; active = true; progress = 0; diagnostics = []
            let current = epoch.next()
            updater.onResult = { client.reportR1FirmwareResult($0) }
            updater.onStatus = { [weak self] status in
                guard let self, self.epoch.isCurrent(current) else { return }
                let entries = status.entryEvents.map { "\($0.label): \($0.summary)" }
                let events = status.transferEvents.map { "\($0.label): \($0.summary)" }
                let notices = status.notices.map { "\($0.label): \($0.summary)" }
                self.diagnostics = Array((self.diagnostics + entries + events + notices).suffix(50))
                if let transfer = status.transfer {
                    self.progress = transfer.total > 0 ? Double(transfer.offset) / Double(transfer.total) : 0
                }
                // A failed update also cancels its transfer, so the reason comes before the phase.
                if let detail = status.message {
                    self.message = detail
                } else if let transfer = status.transfer {
                    let error = transfer.error.map { " · \($0)" } ?? ""
                    self.message = "\(transfer.application ? "Application" : "Init") · \(transfer.phase) · \(transfer.offset) / \(transfer.total) bytes\(error)"
                } else if let entry = status.entry {
                    self.message = "Bootloader entry · \(entry.phase)"
                }
            }
            let selectedVersion = version
            task = Task {
                do {
                    try await updater.update(peer: peer, version: selectedVersion, initPacket: initData, application: appData, emulated: true)
                    guard epoch.isCurrent(current) else { return }
                    message = "Transfer completed. Reconnect the ring and verify its version."
                } catch is CancellationError {
                    guard epoch.isCurrent(current) else { return }
                    message = "Transfer cancelled. Reconnect the ring before continuing."
                } catch {
                    guard epoch.isCurrent(current) else { return }
                    message = "Update failed: \(error.localizedDescription)"
                }
                guard epoch.isCurrent(current) else { return }
                active = false; self.updater = nil; task = nil
            }
        } catch { message = error.localizedDescription }
    }
    func cancel() { task?.cancel(); if let updater { Task { await updater.cancel() } } }

    func reset() {
        _ = epoch.next()
        let oldTask = task, oldUpdater = updater
        task = nil; updater = nil; active = false; progress = 0; diagnostics = []
        message = "Firmware state reset."
        oldTask?.cancel()
        if let oldUpdater { Task { await oldUpdater.cancel() } }
    }
}

struct R1FirmwareSection: View {
    @ObservedObject var model: ExampleModel
    @ObservedObject var client: EvenRealitiesClient
    @ObservedObject var reset: FirmwareResetCoordinator
    @ObservedObject var update: R1FirmwareScreenModel
    @ObservedObject var acquire: FirmwareAcquireModel
    /// Pairing opens ring links of its own.
    private var pairing: Bool { client.snapshot.offlinePairing.phase.active }
    @State private var pickInit = false
    @State private var pickApplication = false
    @State private var confirm = false
    var body: some View {
        Section("R1 firmware (emulator only)") {
            if !update.diagnostics.isEmpty {
                DisclosureGroup("Transfer diagnostics") { ForEach(Array(update.diagnostics.enumerated()), id: \.offset) { _, line in Text(line).font(.caption) } }
            }
            Picker("Firmware version", selection: $update.version) {
                Text("2.5.1.0007").tag("2.5.1.0007"); Text("2.5.0.0005").tag("2.5.0.0005")
            }.accessibilityIdentifier("r1-firmware-version").disabled(update.active || acquire.busy)
            Button("Get pinned vendor firmware") {
                acquire.start(role: .r1, version: update.version) { files in
                    update.initData = files.initPacket; update.appData = files.application
                    update.message = "Verified \(files.version) firmware is ready."
                }
            }.disabled(update.active || acquire.busy).accessibilityIdentifier("r1-firmware-get")
            Button("Use cached firmware offline") {
                acquire.start(role: .r1, version: update.version, offline: true) { files in
                    update.initData = files.initPacket; update.appData = files.application
                    update.message = "Verified \(files.version) firmware is ready."
                }
            }.disabled(update.active || acquire.busy).accessibilityIdentifier("r1-firmware-offline")
            if acquire.busy { Button("Cancel firmware request") { acquire.cancel() } }
            if !acquire.status.isEmpty { Text(acquire.status).font(.footnote).accessibilityIdentifier("r1-firmware-status") }
            Button(update.initData == nil ? "Choose signed init packet" : "Replace signed init packet") { pickInit = true }.disabled(update.active || acquire.busy)
            Button(update.appData == nil ? "Choose application image" : "Replace application image") { pickApplication = true }.disabled(update.active || acquire.busy)
            Button("Start R1 emulator update") { confirm = true }
                .disabled(update.active || acquire.busy || model.transportName != "Firmware emulator" || update.initData == nil || update.appData == nil || pairing || !client.snapshot.links.contains { $0.role == .r1 && $0.phase == .ready })
                .accessibilityIdentifier("action-glassapps-r1-firmware-update-latest")
            if pairing {
                Text("Offline pairing is running. Wait for it to finish, or cancel it in Devices.")
                    .font(.footnote).foregroundStyle(.secondary).accessibilityIdentifier("r1-firmware-needs-pairing-end")
            }
            ActionConstraint(id: "action.glassapps.r1-firmware-update-latest")
            if update.active {
                ProgressView(value: update.progress)
                Button("Cancel R1 update", role: .destructive) { update.cancel() }.accessibilityIdentifier("r1-firmware-cancel")
            }
            Text(update.message).font(.footnote).accessibilityIdentifier("r1-firmware-progress")
            Text("Only the firmware emulator is enabled here. The supplied init and image must match a pinned vendor release; physical R1 updating is unverified.")
                .font(.footnote).foregroundStyle(.secondary)
        }
        .fileImporter(isPresented: $pickInit, allowedContentTypes: [.data]) { load($0, initPacket: true) }
        .fileImporter(isPresented: $pickApplication, allowedContentTypes: [.data]) { load($0, initPacket: false) }
        .confirmationDialog("Start emulator firmware update?", isPresented: $confirm, titleVisibility: .visible) {
            Button("Start update", role: .destructive) { update.start(client: client, url: model.bridgeURL, token: model.bridgeToken) }
        } message: { Text("The active R1 session will disconnect while the update runs.") }
        .onChange(of: update.version) { _ in
            update.initData = nil; update.appData = nil
            update.message = "Choose or request firmware for the selected version."
        }
    }
    private func load(_ result: Result<URL, Error>, initPacket: Bool) {
        do {
            let url = try result.get(); let accessed = url.startAccessingSecurityScopedResource()
            defer { if accessed { url.stopAccessingSecurityScopedResource() } }
            let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
            guard initPacket ? size == 141 : (size == 619_252 || size == 624_852) else { throw FirmwareInputError.invalidR1Size }
            let bytes = try Data(contentsOf: url, options: .mappedIfSafe)
            if initPacket { update.initData = bytes } else { update.appData = bytes }
            update.message = "Selected \(url.lastPathComponent). Both files are verified before the R1 session is released."
        } catch { update.message = error.localizedDescription }
    }
}
