import CoreBluetooth
import SwiftUI
import EvenRealities

@MainActor
final class BluetoothSystemMonitor: NSObject, ObservableObject {
    @Published private(set) var status: BluetoothAccessStatus?
    private var central: CBCentralManager?

    func refresh() {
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

extension BluetoothAccessStatus {
    var explanation: String {
        switch self {
        case .checking: "Checking Bluetooth access…"
        case .ready: "Bluetooth is on and access is allowed."
        case .off: "Bluetooth is off. Turn it on in Settings."
        case .denied: "Bluetooth access is denied. Allow it in Settings."
        case .restricted: "Bluetooth access is restricted by this device."
        case .unsupported: "Bluetooth is unavailable on this device."
        case .resetting: "Bluetooth is restarting. Try again."
        }
    }
}
