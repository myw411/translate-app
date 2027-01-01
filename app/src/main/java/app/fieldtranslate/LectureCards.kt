package app.fieldtranslate

/** Legacy entries, even ones with the same title and minute, retain their own identity. */
internal fun List<Entry>.cards() = groupBy { it.lecture?.id ?: "#${it.id}" }.values.toList()

internal fun List<Entry>.excerptRecord(): Entry {
    val head = first()
    require(head.lecture != null && all { it.lecture?.id == head.lecture.id })
    val transcript = joinToString("\n\n") {
        listOf(it.time.takeLast(5) + "  " + it.original,it.result).filter(String::isNotBlank).joinToString("\n")
    }
    return Entry(0,head.time,head.name,"강의 발췌",transcript,"",subtitle="강의 발췌 · ${size}문장")
}
