import SwiftUI
import UIKit
import EvenRealities

/// The device's answer to the last request, or nil when nothing was requested.
func actionStatusText(_ action: ActionProgress) -> String? {
    let name = (action.actionId.split(separator: ".").last.map(String.init) ?? action.actionId)
        .replacingOccurrences(of: "^(g2|ring)-", with: "", options: .regularExpression)
        .split(separator: "-").map(\.capitalized).joined(separator: " ")
    switch action.phase {
    case .idle: return nil
    case .pending: return "\(name): waiting for the device"
    case .sent: return "\(name): sent to the device"
    case .confirmed: return "\(name): confirmed by the device"
    case .local: return "\(name): changed on this phone"
    case .failed: return "\(name): failed. \(action.error ?? "")".trimmingCharacters(in: .whitespaces)
    }
}

/// Stays above the tab bar, because the control that sent a request can be far from its result.
private struct ActionStatusBar: ViewModifier {
    @ObservedObject var client: EvenRealitiesClient
    private var text: String? { actionStatusText(client.snapshot.action) }

    func body(content: Content) -> some View {
        content
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if let text {
                    Text(text)
                        .font(.footnote)
                        .foregroundStyle(client.snapshot.action.phase == .failed ? Color.red : Color.primary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 20).padding(.vertical, 8)
                        .background(.bar)
                        .accessibilityIdentifier("action-status")
                }
            }
            .onChange(of: text) { value in
                if let value { UIAccessibility.post(notification: .announcement, argument: value) }
            }
    }
}

extension View {
    func actionStatus(_ client: EvenRealitiesClient) -> some View { modifier(ActionStatusBar(client: client)) }
}
