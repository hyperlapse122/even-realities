/// Presentation derives from the shared SDK's correlated transcribe state.
struct TranscriptionControlsPolicy: Equatable {
    let visible: Bool
    let enabled: Bool
    let showCloseFailure: Bool

    init(active: Bool, pending: Bool, closeFailed: Bool, connected: Bool) {
        visible = true
        enabled = active && connected && !pending
        showCloseFailure = active && closeFailed
    }
}
