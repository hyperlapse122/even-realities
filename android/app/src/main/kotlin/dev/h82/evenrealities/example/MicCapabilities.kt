package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.DeviceRole
import dev.h82.evenrealities.bindings.Lc3Decoder
import dev.h82.evenrealities.bindings.LinkPhase
import dev.h82.evenrealities.bindings.SessionSnapshot

/** Why the glasses microphone cannot be used, or null when it can. */
internal fun glassesAudioUnavailable(snapshot: SessionSnapshot?, transportSupportsMicrophone: Boolean, decoderSupported: Boolean): String? {
    fun ready(role: DeviceRole) = snapshot?.links?.any { it.role == role && it.phase == LinkPhase.READY } == true
    return when {
        !ready(DeviceRole.G2_RIGHT) -> "Connect the right lens to use the glasses microphone."
        !ready(DeviceRole.G2_LEFT) -> "Connect the left lens to use the glasses microphone."
        !transportSupportsMicrophone -> "This emulator connection does not support the left lens microphone."
        !decoderSupported -> "The LC3 audio decoder is unavailable in this build."
        else -> null
    }
}

internal val lc3DecoderSupported: Boolean by lazy {
    try { Lc3Decoder().close(); true } catch (_: Exception) { false } catch (_: LinkageError) { false }
}

internal const val NO_PHONE_MICROPHONE = "This phone has no microphone. Type the question instead; no recorded sample is used."
