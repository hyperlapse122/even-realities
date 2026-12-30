import Foundation

struct HomeShortcut: Identifiable, Equatable {
    enum Target: Equatable { case connection, destination(String) }
    let id: String
    let title: String
    let symbol: String
    let target: Target
    let detail: String?
}

struct HomeShortcutGroup: Identifiable, Equatable {
    let id: String
    let shortcuts: [HomeShortcut]
}

enum HomeShortcuts {
    static func connectionStatus(readyCount: Int) -> String {
        if readyCount <= 0 { return "Connect your G2 glasses and R1 ring to begin." }
        return "\(min(readyCount, 3)) of 3 devices ready."
    }

    static let groups: [HomeShortcutGroup] = [
        .init(id: "Devices", shortcuts: [
            .init(id: "home-devices", title: "Devices", symbol: "eyeglasses", target: .connection, detail: nil),
            .init(id: "home-status", title: "Device status", symbol: "battery.75", target: .destination("/more/status"), detail: "Battery, firmware and links"),
            .init(id: "home-display", title: "Adjust brightness", symbol: "sun.max", target: .destination("/more/settings/brightness"), detail: nil),
        ]),
        .init(id: "Voice and notes", shortcuts: [
            .init(id: "home-talk", title: "Ask Even", symbol: "waveform", target: .destination("/ai"), detail: nil),
            .init(id: "home-transcribe", title: "Transcribe speech", symbol: "mic", target: .destination("/apps/transcribe"), detail: nil),
            .init(id: "home-conversate", title: "Summarize a conversation", symbol: "text.bubble", target: .destination("/apps/conversate"), detail: nil),
            .init(id: "home-note", title: "Write a note", symbol: "square.and.pencil", target: .destination("/apps/note"), detail: nil),
            .init(id: "home-translate", title: "Translate", symbol: "globe", target: .destination("/apps/translate"), detail: nil),
        ]),
        .init(id: "Send to your lenses", shortcuts: [
            .init(id: "home-image-hub", title: "Image", symbol: "photo", target: .destination("/apps/image-hub"), detail: nil),
            .init(id: "home-notify", title: "Notification", symbol: "bell", target: .destination("/more/tools/notifications"), detail: nil),
            .init(id: "home-send", title: "Text", symbol: "text.alignleft", target: .destination("/more/tools/send-text"), detail: nil),
        ]),
    ]
}
