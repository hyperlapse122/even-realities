import CoreBluetooth
import SwiftUI
import EvenRealities

@MainActor
final class BluetoothSystemMonitor: NSObject, ObservableObject {
    @Published private(set) var status: BluetoothAccessStatus?
    private var central: CBCentralManager?
    private let read: (() -> BluetoothAccessStatus)?

    /// `read` replaces the system's own answer in tests.
    init(read: (() -> BluetoothAccessStatus)? = nil) { self.read = read }

    /// Before the first check, asking also shows the system's permission request.
    var needsPermission: Bool { status == nil || status == .denied }

    func refresh() {
        if let read { status = read(); return }
        guard let central else {
            status = .checking
            central = CBCentralManager(delegate: self, queue: .main)
            return
        }
        status = BluetoothTransport.accessStatus(state: central.state, authorization: CBCentralManager.authorization)
    }
}

extension BluetoothSystemMonitor: @preconcurrency CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        status = BluetoothTransport.accessStatus(state: central.state, authorization: CBCentralManager.authorization)
    }
}
