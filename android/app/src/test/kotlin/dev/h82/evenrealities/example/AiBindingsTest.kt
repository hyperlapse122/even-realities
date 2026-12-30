package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.encodeEvenAiAsk
import dev.h82.evenrealities.bindings.encodeEvenAiEvent
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AiBindingsTest {
    @Test fun sharedRustDecoderFeedsActualViewModel() {
        val state = AiSessionState(); state.bind(1u)
        val ask = decodeAiPayload(encodeEvenAiAsk(7u, 42u, "hello"))
        assertEquals(3, JSONObject(ask).getInt("commandId"))
        assertEquals("hello", state.apply(1u, ask).question)
        val event = JSONObject(decodeAiPayload(encodeEvenAiEvent(8u, 42u, 2u)))
        assertEquals(8, event.getInt("commandId")); assertEquals(2, event.getJSONObject("event").getInt("event"))
    }
}
