package dev.h82.evenrealities.example

internal object SkillSelection {
    fun initial(selected: List<Int>, focused: Int): List<Int> = when {
        selected.isNotEmpty() -> selected.distinct()
        focused != 0 -> listOf(focused)
        else -> emptyList()
    }
    fun toggle(current: List<Int>, action: Int, multi: Boolean, maximum: Int): List<Int> {
        if (!multi) return listOf(action)
        val next = if (action in current) current.filterNot { it == action } else current + action
        return if (maximum > 0) next.takeLast(maximum) else next
    }
    fun confirm(current: List<Int>, focused: Int) = current.ifEmpty { if (focused == 0) emptyList() else listOf(focused) }
}
