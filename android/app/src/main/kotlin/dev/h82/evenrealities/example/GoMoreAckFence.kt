package dev.h82.evenrealities.example

internal data class KeyActionTicket(val generation: ULong, val attemptId: ULong, val serial: UShort, val module: UByte, val command: UByte, val sub: UByte)
internal enum class KeyAckPhase { PENDING, SUCCEEDED, OTHER }
internal enum class KeyAckDecision { WAIT, SAVE, ABORT }

/** Native secret storage is allowed only for the still-current, successful request. */
internal fun keyAckDecision(expected: KeyActionTicket, actual: KeyActionTicket, phase: KeyAckPhase, ringReady: Boolean): KeyAckDecision = when {
    expected != actual || !ringReady -> KeyAckDecision.ABORT
    phase == KeyAckPhase.SUCCEEDED -> KeyAckDecision.SAVE
    phase == KeyAckPhase.PENDING -> KeyAckDecision.WAIT
    else -> KeyAckDecision.ABORT
}
