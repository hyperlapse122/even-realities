package dev.h82.evenrealities.example
import org.junit.Assert.assertEquals
import org.junit.Test
class SkillSelectionTest {
    @Test fun preservesExplicitOrFocusedSelectionAndBoundsMultiSelect() {
        assertEquals(listOf(4), SkillSelection.initial(emptyList(), 4))
        assertEquals(listOf(2, 3), SkillSelection.initial(listOf(2, 3), 4))
        assertEquals(listOf(2), SkillSelection.toggle(listOf(1), 2, false, 1))
        assertEquals(listOf(2, 3), SkillSelection.toggle(listOf(1, 2), 3, true, 2))
        assertEquals(listOf(3), SkillSelection.toggle(listOf(2, 3), 2, true, 2))
        assertEquals(listOf(4), SkillSelection.confirm(emptyList(), 4))
        assertEquals(emptyList<Int>(), SkillSelection.confirm(emptyList(), 0))
        assertEquals(listOf(1, 3), SkillSelection.confirm(listOf(1, 3), 1))
        assertEquals(listOf(1, 2), SkillSelection.toggle(listOf(1), 2, true, 2))
        assertEquals(listOf(3), SkillSelection.toggle(listOf(1, 3), 1, true, 2))
        assertEquals(listOf(2), SkillSelection.toggle(emptyList(), 2, true, 0))
    }
}
