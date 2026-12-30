package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.ConnectionSelection
import dev.h82.evenrealities.bindings.ConnectionTarget
import dev.h82.evenrealities.bindings.selectConnectionFromEnvironment

/** Environment is process-local; no credentials are embedded or written to logs. */
internal fun startupSelection(persisted: String?, environment: (String) -> String?): ConnectionSelection = try {
    selectConnectionFromEnvironment(environment("EVEN_EMULATOR_WS_URL"), environment("EVEN_EMULATOR_TOKEN"), persisted)
} catch (_: SecurityException) {
    ConnectionSelection(true, ConnectionTarget.Invalid("Could not read connection overrides."))
}

internal sealed interface ConnectionFactoryResult<out T> {
    data class Ready<T>(val value: T) : ConnectionFactoryResult<T>
    data class Failed(val message: String) : ConnectionFactoryResult<Nothing>
}

/** An invalid or failed target never falls back to a different transport. */
internal fun <T> createSelectedConnection(
    target: ConnectionTarget,
    hardware: () -> T,
    emulator: (ConnectionTarget.Emulator) -> T,
): ConnectionFactoryResult<T> = when (target) {
    is ConnectionTarget.Invalid -> ConnectionFactoryResult.Failed(target.message)
    ConnectionTarget.Hardware -> try { ConnectionFactoryResult.Ready(hardware()) }
        catch (_: Exception) { ConnectionFactoryResult.Failed("Could not start Android Bluetooth.") }
    is ConnectionTarget.Emulator -> try { ConnectionFactoryResult.Ready(emulator(target)) }
        catch (_: Exception) { ConnectionFactoryResult.Failed("Could not start emulator connection.") }
}
