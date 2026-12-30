import Foundation
import Security

/// Stores an explicitly supplied R1 key only after the SDK reports its matching ACK.
protocol GoMoreKeyStoring {
    func load(account: String) throws -> String?
    func save(_ key: String, account: String) throws
}

struct GoMoreKeyVault: GoMoreKeyStoring {
    private let service = "dev.h82.evenrealities.gomore"

    func load(account: String) throws -> String? {
        var query = base(account)
        query[kSecReturnData as String] = true
        query[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = result as? Data,
              let value = String(data: data, encoding: .utf8), Self.valid(value) else {
            throw VaultError(status: status)
        }
        return value
    }

    func save(_ key: String, account: String) throws {
        guard Self.valid(key) else { throw VaultError(status: errSecParam) }
        let data = Data(key.utf8)
        let query = base(account)
        let status = SecItemUpdate(query as CFDictionary, [kSecValueData as String: data] as CFDictionary)
        if status == errSecItemNotFound {
            var item = query
            item[kSecValueData as String] = data
            item[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            let added = SecItemAdd(item as CFDictionary, nil)
            guard added == errSecSuccess else { throw VaultError(status: added) }
        } else if status != errSecSuccess { throw VaultError(status: status) }
    }

    func remove(account: String) throws {
        let status = SecItemDelete(base(account) as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw VaultError(status: status) }
    }

    private func base(_ account: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account]
    }
    private static func valid(_ key: String) -> Bool {
        key.utf8.count == 64 && key.utf8.allSatisfy { $0 < 128 }
    }
    struct VaultError: LocalizedError {
        let status: OSStatus
        var errorDescription: String? { "Could not access the secure key store (\(status))." }
    }
}
