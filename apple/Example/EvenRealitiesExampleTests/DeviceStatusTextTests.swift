import EvenRealities
import EvenRealitiesCore
import XCTest
@testable import EvenRealitiesExample

/// Words that the status, settings, console and tool screens derive from SDK state.
final class DeviceStatusTextTests: XCTestCase {
    private typealias Role = EvenRealitiesCore.DeviceRole
    private func link(_ role: Role, _ phase: LinkPhase, peer: String = "peer", bond: BondState = .skipped, detail: String? = nil) -> LinkSnapshot {
        LinkSnapshot(role: role, deviceId: peer, generation: 1, phase: phase, authenticated: phase == .ready, timeSynced: phase == .ready,
                     mtu: 247, error: nil, bondState: bond, bondDetail: detail)
    }
    private func snapshot(_ links: LinkSnapshot...) -> SessionSnapshot {
        var value = CompanionSession().snapshot()
        value.links = links
        return value
    }

    func testBackendAndCapabilities() {
        let text = EmulatorTexts(EmulatorCapabilities(backend: "renode", executesFirmware: true, bondControl: false, modeledRingBinding: true,
                                                      macAddress: true, g2LeftMic: false, g2Ota: false, r1Dfu: true))
        XCTAssertEqual(text.backend, "Backend: renode")
        XCTAssertEqual(text.firmware, "Runs device firmware: yes")
        XCTAssertEqual(text.bridge, "Bond control: no · MAC addresses: yes")
        XCTAssertEqual(text.devices, "G2 left microphone: no · G2 firmware update: no · R1 firmware update: yes")
    }

    func testFinishedPairingStillReportsTheCurrentLinks() {
        func text(_ links: LinkSnapshot...) -> String {
            var value = snapshot()
            value.links = links
            value.offlinePairing.phase = .complete
            value.offlinePairing.status = "Complete: G2 + R1"
            return value.pairingText
        }
        XCTAssertEqual(text(link(.g2Right, .ready), link(.r1, .ready)), "Complete: G2 + R1")
        XCTAssertEqual(text(link(.g2Right, .ready), link(.r1, .failed)), "Paired. G2 ready, R1 disconnected.")
        XCTAssertEqual(text(link(.r1, .ready)), "Paired. G2 disconnected, R1 ready.")
    }

    func testHandshakeStepsShowWhereALinkIsStuck() {
        XCTAssertNil(snapshot(link(.g2Right, .idle)).glassesSteps)
        XCTAssertNil(snapshot().ringSteps)
        XCTAssertEqual(snapshot(link(.g2Right, .authenticating)).glassesSteps, "Authentication: not yet · Command channel: not yet · Time: not yet")
        XCTAssertEqual(snapshot(link(.g2Right, .ready)).glassesSteps, "Authentication: done · Command channel: open · Time: synced")
        XCTAssertEqual(snapshot(link(.r1, .ready, bond: .failed, detail: "timeout")).ringSteps, "Pairing: done · Time: synced · System bond: failed (timeout)")
    }

    func testOnlyTheLostDeviceOffersReconnect() {
        let lost = link(.r1, .failed), ready = link(.r1, .ready)
        XCTAssertEqual(DeviceRowState(link: lost, deviceId: "peer"), .reconnect)
        XCTAssertEqual(DeviceRowState(link: lost, deviceId: "other"), .connect)
        XCTAssertEqual(DeviceRowState(link: nil, deviceId: "peer"), .connect)
        XCTAssertEqual(DeviceRowState(link: ready, deviceId: "peer"), .connected)
        XCTAssertEqual(DeviceRowState(link: ready, deviceId: "other"), .usedByAnother)
        XCTAssertEqual(DeviceRowState(link: link(.r1, .bonding), deviceId: "peer"), .busy)
        XCTAssertEqual(signalText(-52), "signal -52 dBm")
        XCTAssertNil(signalText(0))
    }

    func testRingReadingsDisappearWithTheLink() {
        XCTAssertEqual(vitalsText(connected: false, vitals: "HR 72 bpm"), "Ring disconnected. Previous health data is unavailable.")
        XCTAssertEqual(vitalsText(connected: true, vitals: "HR 72 bpm"), "HR 72 bpm")
        XCTAssertEqual(vitalsText(connected: true, vitals: nil), "Waiting for ring data.")
    }

    func testLastSampleKeepsTheTimeAndHidesTheBytes() {
        XCTAssertEqual(lastSampleText(nil), "Last health sample: none")
        let history = HealthHistory(vitals: "", rawStats: "", heartRate: "", hrv: "", skinTemperature: "", oxygen: "",
                                    recentFrames: ["2026-12-18 03:04:05 HEART_RATE [m2/c1/s0 st=0x0] 72 bpm aabbcc", "older"], source: "", pairing: "", timeSync: "")
        XCTAssertEqual(lastSampleText(history), "Last health sample: 2026-12-18 03:04:05")
    }

    func testSwitchesShowTheReportedValueAndUnreportedWearDetectionAsOn() {
        var settings = CompanionSession().deviceSettings()
        XCTAssertEqual(SwitchSetting.allCases.filter { $0.shown(settings) }, [.wearDetection])
        XCTAssertTrue(SwitchSetting.allCases.allSatisfy { $0.reported(settings) == nil })
        settings.wearDetection = false
        settings.silentMode = true
        XCTAssertEqual(SwitchSetting.allCases.filter { $0.shown(settings) }, [.silentMode])
        XCTAssertEqual(settings.summary, "Brightness: unknown · Silent mode: on · Wear detection: off")
        settings.brightness = 42
        settings.pending = true
        XCTAssertEqual(settings.summary, "Brightness: 42 · Silent mode: on · Wear detection: off · waiting for the glasses")
    }

    func testAcknowledgementNamesTheSettingAndItsFailure() {
        var settings = CompanionSession().deviceSettings()
        XCTAssertEqual(settings.acknowledgementText, "Settings: nothing confirmed yet")
        settings.lastAck = SettingAcknowledgement(label: "G2_WEAR_TX", ok: true, receiveFlag: 0, error: nil)
        XCTAssertEqual(settings.acknowledgementText, "Settings: G2_WEAR_TX saved")
        settings.lastAck = SettingAcknowledgement(label: "G2_WEAR_TX", ok: false, receiveFlag: 3, error: nil)
        XCTAssertEqual(settings.acknowledgementText, "Settings: G2_WEAR_TX failed (code 3)")
        settings.lastAck = SettingAcknowledgement(label: "G2_WEAR_TX", ok: false, receiveFlag: 9, error: "result code 9")
        XCTAssertEqual(settings.acknowledgementText, "Settings: G2_WEAR_TX failed (result code 9)")
        settings.pending = true
        XCTAssertEqual(settings.acknowledgementText, "Settings: waiting for the glasses")
        XCTAssertEqual(settings.chargingText, "Charging: unknown")
        settings.chargingStatus = 0
        XCTAssertEqual(settings.chargingText, "Charging: no")
        settings.chargingStatus = 2
        XCTAssertEqual(settings.chargingText, "Charging: yes")
    }

    func testShortcutNamesFollowTheFirmwareCodes() {
        XCTAssertEqual(shortcutApps.count, 13)
        XCTAssertEqual([shortcutApps[1], shortcutApps[7], shortcutApps[12]], ["Even AI", "Translate", "EvenHub"])
    }

    @MainActor
    func testBluetoothRecoversFromDeniedAccessAndAnAdapterThatIsOff() {
        var system = BluetoothAccessStatus.denied
        let monitor = BluetoothSystemMonitor(read: { system })
        XCTAssertEqual(bluetoothText(monitor.status), "Bluetooth not checked yet")
        monitor.refresh()
        XCTAssertEqual(bluetoothText(monitor.status), "Bluetooth blocked: access is denied. Allow it in Settings.")
        XCTAssertTrue(monitor.needsPermission)
        system = .off
        monitor.refresh()
        XCTAssertEqual(bluetoothText(monitor.status), "Bluetooth blocked: Bluetooth is off. Turn it on in Settings.")
        XCTAssertFalse(monitor.needsPermission, "The permission button leaves when permission is not the problem")
        system = .ready
        monitor.refresh()
        XCTAssertEqual(bluetoothText(monitor.status), "Bluetooth ready")
    }
}
