/// Presentation policy for build-locked connection selection.
struct ConnectionScreenPolicy: Equatable {
    let showsLock: Bool
    let showsChoices: Bool
    let showsDevices: Bool

    init(locked: Bool, dismissedLock: Bool) {
        showsLock = locked && !dismissedLock
        showsChoices = !locked
        showsDevices = !locked || dismissedLock
    }
}

/// A picked instance follows live advertisements until the user edits the address.
struct ConnectionDraft: Equatable {
    enum Value: Equatable { case typed(String), picked(id: String, originalURL: String) }
    var value: Value
    init(address: String = "") { value = .typed(address) }
    mutating func pick(id: String, url: String) { value = .picked(id: id, originalURL: url) }
    mutating func edit(_ address: String) { value = .typed(address) }
    func canConnect(_ advertised: [String: String]) -> Bool {
        if case let .picked(id, _) = value { return advertised[id] != nil }
        return true
    }
    func resolve(_ advertised: [String: String]) -> (address: String, label: String?) {
        switch value {
        case let .typed(address): return (address, nil)
        case let .picked(id, originalURL): return (advertised[id] ?? originalURL, id)
        }
    }
}
