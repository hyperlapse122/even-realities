package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GoMoreNativeTest {
    @Test fun rawStoreAndObservedExportUseSharedRustImplementation() {
        val frame = GoMoreFrame(1_700_000_000_000L, 2, 1, 2, 0, "heartRate", "12:34", "bpm=77", listOf(GoMoreValue("bpm", 77)), "AABB")
        val raw = GoMoreRawStore("")
        try {
            raw.append(frame); assertEquals(1u, raw.count())
            val saved = raw.rawTsv(); assertTrue(raw.exportText()!!.contains("bpm=77"))
            GoMoreRawStore(saved).use { restored ->
                val loaded = restored.load(200u); assertEquals(1, loaded.size); assertEquals(77L, loaded.single().values.single().value)
                val health = goMoreObservedHealth(1_700_000_000, loaded, 0, "test")
                assertEquals(77L, health.latestHr); assertEquals(1u, health.rawApplied)
                val output = JSONObject(goMoreObservedReadyJson(health, 1_700_000_000_000L))
                assertEquals(77, output.getJSONObject("latest").getInt("heartRateBpm"))
                restored.clear(); assertEquals(0u, restored.count()); assertNull(restored.exportText())
            }
        } finally { raw.close() }
    }
    @Test fun rawTsvPreservesInt64EpochAndSignedInt32Values() {
        val frame = GoMoreFrame(9_007_199_254_740_993L, 2, 1, 2, 0, "heartRate", "03:04:05", "boundary", listOf(GoMoreValue("bpm", 2_147_483_647), GoMoreValue("temperature", -2_147_483_648)), "0102")
        GoMoreRawStore("").use { raw ->
            raw.append(frame)
            assertTrue(raw.rawTsv().contains("9007199254740993"))
            GoMoreRawStore(raw.rawTsv()).use { restored ->
                val loaded = restored.load(1u).single()
                assertEquals(frame.epochMs, loaded.epochMs)
                assertEquals(frame.values.associate { it.key to it.value }, loaded.values.associate { it.key to it.value })
            }
        }
    }
    @Test fun rawStoreBoundsAndReloadsNewestFrames() {
        val initial = buildString {
            repeat(2000) { index -> append("${1_700_000_000_000L + index}\t2\t1\t2\t0\theartRate\t12:34\tsample\tbpm=$index\tAA\n") }
        }
        GoMoreRawStore(initial).use { raw ->
            raw.append(GoMoreFrame(1_700_000_002_000L, 2, 1, 2, 0, "heartRate", "12:34", "sample", listOf(GoMoreValue("bpm", 2000)), "AA"))
            assertEquals(2000u, raw.count())
            GoMoreRawStore(raw.rawTsv()).use { restored ->
                assertEquals(2000u, restored.count())
                val all = restored.load(2000u)
                assertEquals(2000u, restored.count())
                assertEquals(1L, all.first().values.single().value)
                assertEquals(2000L, all.last().values.single().value)
            }
        }
    }
    @Test fun syntheticDemoIsExplicitAndRepeatable() {
        val first = JSONObject(goMoreSyntheticDemoJson(1_700_000_000L, "fixture", emptyList(), 0, 1_700_000_000_000L))
        val second = JSONObject(goMoreSyntheticDemoJson(1_700_000_000L, "fixture", emptyList(), 0, 1_700_000_000_000L))
        assertTrue(first.getBoolean("synthetic"))
        assertEquals(first.toString(), second.toString())
    }
    @Test fun healthHistoryShowsObservedValuesAndUnknownMissingVitals() {
        val frame = GoMoreFrame(1_700_000_000_000L, 2, 1, 2, 0, "heartRate", "12:34", "bpm=77", listOf(GoMoreValue("bpm", 77)), "AABB")
        val health = goMoreObservedHealth(1_700_000_000L, listOf(frame), 0, "R1 frames from Renode emulator")
        val history = presentR1Health(health, 1u, listOf(frame), null)
        assertTrue(history.vitals.contains("77")); assertTrue(history.vitals.contains("unknown"))
        assertTrue(history.source.contains("Renode")); assertTrue(history.pairing.contains("unconfirmed"))
        assertTrue(history.timeSync.contains("unconfirmed")); assertEquals(1, history.recentFrames.size)
    }
}
