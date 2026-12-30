import Foundation
import Combine
import EvenRealities

@MainActor
protocol GoMoreSecureSession: AnyObject {
    var secureSetup: GoMoreSetupSnapshot { get }
    /// The ring that is ready now.
    var secureRingDeviceID: String? { get }
    func enableSecureLocalKey(_ storedKey: String?) throws
    func submitSecureSetupKey(_ key: String) throws -> UInt64
    /// Nil when no ring is ready. The session then sends the key to the next ring that needs one.
    func activateSecureLocalKey() throws -> UInt64?
    func acknowledgedSecureKey() -> String?
}

extension EvenRealitiesClient: GoMoreSecureSession {
    var secureSetup: GoMoreSetupSnapshot { gomoreSetup }
    var secureRingDeviceID: String? { snapshot.links.first(where: { $0.role == .r1 && $0.phase == .ready })?.deviceId }
    func enableSecureLocalKey(_ storedKey: String?) throws { try enableGomoreLocalKey(storedKey: storedKey) }
    func submitSecureSetupKey(_ key: String) throws -> UInt64 { try submitGomoreSetupKey(key) }
    func activateSecureLocalKey() throws -> UInt64? { try activateGomoreLocalKey() }
    func acknowledgedSecureKey() -> String? { acknowledgedGomoreKey() }
}

/// Rust owns the setup policy and the local key; iOS keeps the acknowledged key in the Keychain.
@MainActor
final class GoMoreKeyCoordinator: ObservableObject {
    static let manualAction = "action.glassapps.ring-set-go-more-pkey"
    static let actions: Set<String> = [manualAction, "action.glassapps.ring-activate-go-more-local", "action.glassapps.ring-send-offline-algo-key"]
    /// Holds the last acknowledged key for a ring that this phone has not seen.
    private static let shared = "shared"

    @Published private(set) var status = ""
    private struct Attempt: Equatable {
        let generation: UInt64
        let id: UInt64
    }
    private let vault: any GoMoreKeyStoring
    private var pending: Attempt?
    private var saved: Attempt?
    private var suppliedRing: String?
    init(vault: any GoMoreKeyStoring = GoMoreKeyVault()) { self.vault = vault }

    /// Call for each new session, before a ring connects.
    func prepare(client: any GoMoreSecureSession, emulator: Bool) {
        cancel()
        var stored: String?
        do { stored = try vault.load(account: account(Self.shared, emulator: emulator)) }
        catch { status = "Could not restore the saved ring key." }
        do { try client.enableSecureLocalKey(stored) }
        catch { status = "Could not enable ring health setup." }
    }

    func submit(client: any GoMoreSecureSession, action: String, key: String, emulator: Bool) {
        guard Self.actions.contains(action) else { status = "Unsupported ring key request."; return }
        guard pending == nil else { status = "A key request is already pending."; return }
        let clean = key.trimmingCharacters(in: .whitespacesAndNewlines)
        let manual = action == Self.manualAction
        if manual, clean.utf8.count != 64 || !clean.utf8.allSatisfy({ $0 < 128 }) || client.secureRingDeviceID == nil {
            status = "Connect the ring and enter a 64-byte ASCII key."
            return
        }
        do {
            let generation = client.secureSetup.generation
            guard let id = manual ? try client.submitSecureSetupKey(clean) : try client.activateSecureLocalKey() else {
                status = "Local key ready. Connect a ring to activate it."
                return
            }
            pending = Attempt(generation: generation, id: id)
            status = "Waiting for the ring to acknowledge the key."
        } catch { status = "The key request could not be started." }
    }

    func observe(client: any GoMoreSecureSession, emulator: Bool) {
        let ring = client.secureRingDeviceID
        if let ring, ring != suppliedRing {
            suppliedRing = ring
            do { if let key = try vault.load(account: account(ring, emulator: emulator)) { try client.enableSecureLocalKey(key) } }
            catch { status = "Could not restore the saved ring key." }
        }
        let setup = client.secureSetup
        if let candidate = pending {
            if setup.generation != candidate.generation {
                pending = nil; status = "The ring connection changed; nothing was saved."
            } else if setup.confirmedKeyAttemptId == candidate.id {
                pending = nil
            } else if setup.phase == .failed || setup.phase == .idle {
                pending = nil; status = "The ring did not accept the key; nothing was saved."
            }
        }
        // Every acknowledged key is saved here, whether the app or the user supplied it.
        guard let ring, let id = setup.confirmedKeyAttemptId, let key = client.acknowledgedSecureKey() else { return }
        let attempt = Attempt(generation: setup.generation, id: id)
        guard attempt != saved else { return }
        saved = attempt
        do {
            for name in [account(ring, emulator: emulator), account(Self.shared, emulator: emulator)] where try vault.load(account: name) != key {
                try vault.save(key, account: name)
            }
            status = "Ring acknowledged; key saved in iOS Keychain."
        } catch { status = "The ring accepted the key, but this phone could not save it." }
    }

    func cancel() { pending = nil; saved = nil; suppliedRing = nil; status = "" }
    private func account(_ ring: String, emulator: Bool) -> String { (emulator ? "emulator:" : "hardware:") + ring }
}
