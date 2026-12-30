struct FormatDraft {
    var values: [String: UInt64] = [:]
    func current(_ key: String, observed: UInt64?) -> UInt64? { values[key] ?? observed }
    func completeValues(fields: [String], observed: [String: UInt64]) -> [String: UInt64]? {
        var result: [String: UInt64] = [:]
        for field in fields {
            guard let value = current(field, observed: observed[field]) else { return nil }
            result[field] = value
        }
        return result
    }
    mutating func acknowledge(observed: [String: UInt64]) {
        values = values.filter { observed[$0.key] != $0.value }
    }
}

