import Foundation
import Combine
import EvenRealities

@MainActor
protocol GoMoreSecureSession: AnyObject {
    var secureSetup: GoMoreSetupSnapshot { get }
    var secureRingDeviceID: String? { get }
    func submitSecureSetupKey(_ key: String) throws -> UInt64
}

extension EvenRealitiesClient: GoMoreSecureSession {
    var secureSetup: GoMoreSetupSnapshot { gomoreSetup }
    var secureRingDeviceID: String? { snapshot.devices.first(where: { $0.role == .r1 })?.deviceId }
    func submitSecureSetupKey(_ key: String) throws -> UInt64 { try submitGomoreSetupKey(key) }
}

/// Only platform key storage lives here; request sequencing belongs to Rust.
@MainActor
final class GoMoreKeyCoordinator: ObservableObject {
    @Published private(set) var status = ""
    private struct Pending {
        let generation: UInt64
        let attemptId: UInt64
        let account: String
        let key: String
    }
    private let vault: any GoMoreKeyStoring
    private var pending: Pending?
    private var restoredGeneration: UInt64?
    init(vault: any GoMoreKeyStoring = GoMoreKeyVault()) { self.vault = vault }

    func submit(client: any GoMoreSecureSession, action: String, key: String, emulator: Bool) {
        guard pending == nil else { status = "A key request is already pending."; return }
        let clean = key.trimmingCharacters(in: .whitespacesAndNewlines)
        guard clean.utf8.count == 64, clean.utf8.allSatisfy({ $0 < 128 }), let account = account(client: client, emulator: emulator) else {
            status = "Connect the ring and enter a 64-byte ASCII key."
            return
        }
        do {
            let generation = client.secureSetup.generation
            let attempt = try client.submitSecureSetupKey(clean)
            pending = Pending(generation: generation, attemptId: attempt, account: account, key: clean)
            status = "Waiting for the ring to acknowledge the key."
        } catch { status = "The key request could not be started." }
    }

    func observe(client: any GoMoreSecureSession, emulator: Bool) {
        let setup = client.secureSetup
        if let candidate = pending {
            if setup.generation != candidate.generation {
                pending = nil; status = "The ring connection changed; nothing was saved."
            } else if setup.confirmedKeyAttemptId == candidate.attemptId {
                pending = nil
                do { try vault.save(candidate.key, account: candidate.account); status = "Ring acknowledged; key saved in iOS Keychain." }
                catch { status = error.localizedDescription }
            } else if setup.phase == .failed || setup.phase == .idle {
                pending = nil; status = "The ring did not accept the key; nothing was saved."
            }
        }
        guard setup.phase == .waitingForKey, pending == nil,
              restoredGeneration != setup.generation else { return }
        restoredGeneration = setup.generation
        guard let key = savedKey(client: client, emulator: emulator) else { return }
        do {
            _ = try client.submitSecureSetupKey(key)
            status = "Reapplying the saved key; waiting for the ring."
        } catch { status = "The saved key could not be reapplied." }
    }

    func savedKey(client: any GoMoreSecureSession, emulator: Bool) -> String? {
        guard let account = account(client: client, emulator: emulator) else { status = "Connect the ring first."; return nil }
        do { let value = try vault.load(account: account); status = value == nil ? "No saved key for this ring." : "Saved key loaded securely."; return value }
        catch { status = error.localizedDescription; return nil }
    }

    func cancel() { pending = nil; restoredGeneration = nil; status = "" }
    private func account(client: any GoMoreSecureSession, emulator: Bool) -> String? {
        guard let ring = client.secureRingDeviceID else { return nil }
        return (emulator ? "emulator:" : "hardware:") + ring
    }
}
