package dev.h82.evenrealities.example

internal data class TranscribeControls(val canStop: Boolean, val canPauseResume: Boolean, val status: String)

/** Renders the common session's acknowledged state; it never infers confirmation from a write. */
internal fun transcribeControls(ready: Boolean, active: Boolean, closePhase: String): TranscribeControls {
    val status = when (closePhase) {
        "PENDING" -> "Closing transcription; awaiting the glasses."
        "FAILED" -> "The glasses did not confirm closing. Retry Stop."
        "CONFIRMED" -> "Transcription closed by the glasses."
        else -> if (active) "Transcription active." else "Transcription inactive."
    }
    return TranscribeControls(ready && active, ready && active && closePhase != "PENDING", status)
}
