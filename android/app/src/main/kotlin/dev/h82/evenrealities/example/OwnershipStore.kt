package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.RingOwnership
import org.json.JSONObject

/** The application stores non-secret ownership metadata; Rust owns transitions. */
internal object OwnershipStore {
    fun encode(value: RingOwnership): String = JSONObject().put("revision", value.revision.toString())
        .put("pairedRingAddress", value.pairedRingAddress).put("pairedRingName", value.pairedRingName)
        .put("linkedToGlasses", value.linkedToGlasses).put("lastG2Address", value.lastG2Address)
        .put("lastG2Name", value.lastG2Name).toString()
    fun decode(value: String?): RingOwnership? = try {
        if (value.isNullOrBlank()) null else JSONObject(value).let { obj ->
            fun optional(key: String) = if (obj.isNull(key)) null else obj.getString(key)
            RingOwnership(obj.getString("revision").toULong(), optional("pairedRingAddress"), optional("pairedRingName"),
                obj.getBoolean("linkedToGlasses"), optional("lastG2Address"), optional("lastG2Name"))
        }
    } catch (_: Exception) { null }
}
