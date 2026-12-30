import SwiftUI
import EvenRealitiesTesting

#if !DEBUG
#error("The emulator control harness is a Debug-only test target.")
#endif

@main
struct TestHarnessApp: App {
    var body: some Scene {
        WindowGroup { ControlScreen() }
    }
}

struct ControlScreen: View {
    @State private var address = "http://127.0.0.1:12345"
    @State private var token = ""
    @State private var status = "Not checked"
    @State private var counts = ""
    @State private var error: String?
    @FocusState private var editing: Bool

    var body: some View {
        NavigationStack {
            Form {
                Section("Test control") {
                    TextField("Control URL", text: $address).textInputAutocapitalization(.never).autocorrectionDisabled().focused($editing)
                    SecureField("Control token", text: $token).textInputAutocapitalization(.never).autocorrectionDisabled().focused($editing)
                    Button("Check firmware and traffic") { editing = false; Task { await check() } }
                        .disabled(token.isEmpty)
                    Button("Advance 100 ms") { editing = false; Task { await advance() } }
                        .disabled(token.isEmpty)
                }
                Section("Result") {
                    Text(status).accessibilityIdentifier("test-status")
                    if !counts.isEmpty { Text(counts).accessibilityIdentifier("test-counts") }
                    if let error { Text(error).foregroundStyle(.red) }
                }
            }
            .navigationTitle("Emulator test")
            .scrollDismissesKeyboard(.interactively)
        }
    }

    private func control() throws -> EmulatorControl {
        guard let url = URL(string: address), ["http", "https"].contains(url.scheme ?? "") else { throw URLError(.badURL) }
        return EmulatorControl(url: url, token: token)
    }

    private func check() async {
        do {
            let control = try control()
            let response = try await control.command("status")
            guard case .object(let state) = response,
                  state["backend"] == .string("renode"), state["executes_firmware"] == .bool(true) else {
                status = "Firmware backend is not running"
                return
            }
            let value = try await control.command("events", params: ["since": .number(0), "limit": .number(100_000)])
            guard case .array(let events) = value else { throw URLError(.cannotParseResponse) }
            var summary: [String: Int] = [:]
            for event in events {
                guard case .object(let fields) = event, case .string(let device) = fields["device"],
                      case .string(let kind) = fields["kind"], ["wire_in", "wire_out"].contains(kind) else { continue }
                summary["\(device) \(kind)", default: 0] += 1
            }
            counts = ["g2 wire_in", "g2 wire_out", "r1 wire_in", "r1 wire_out"].map { "\($0): \(summary[$0, default: 0])" }.joined(separator: "\n")
            status = "Firmware running"
            error = nil
        } catch { self.error = error.localizedDescription }
    }

    private func advance() async {
        do {
            _ = try await control().command("advance", params: ["ms": .number(100)])
            status = "Advanced 100 ms"
            error = nil
        } catch { self.error = error.localizedDescription }
    }
}
