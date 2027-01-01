package app.fieldtranslate

/** Only compare corresponding words from two readings of the same photographed page. */
internal data class WordRead(val value: String,val confidence: Float)
internal data class LineRead(val line: PrintedLine,val words: List<WordRead>,val angle: Float)
internal data class ReviewedText(val lines: List<PrintedLine>,val verify: Set<String>)

internal fun pageAngle(readings: List<LineRead>): Float {
    val angles = readings.filter { it.words.size >= 4 && it.angle in -9f..9f }.map { it.angle }.sorted()
    return if (angles.size < 3) 0f else angles[angles.size/2]
}

private val plainWord = Regex("""[a-z]+(?:\.[a-z]+)*[.,?!;:]?""")

private fun preferOther(a: WordRead,b: WordRead): Boolean {
    if (a.confidence <= 0f || b.confidence <= a.confidence) return false
    if (a.value.length != b.value.length || !plainWord.matches(a.value) || !plainWord.matches(b.value)) return false
    val diff = a.value.indices.filter { a.value[it] != b.value[it] }
    return diff.size == 1 && diff.all { a.value[it].isLetter() && b.value[it].isLetter() }
}

internal fun reviewPassage(first: List<LineRead>,other: List<LineRead>): ReviewedText {
    val verify = linkedSetOf<String>()
    val byLength = other.groupBy { it.words.size }
    val lines = first.map { row ->
        val a = row.words
        if (a.size < 4 || a.joinToString(" ") { it.value } != row.line.text) return@map row.line
        // Skip ambiguous matches, including repeated lines and columns that changed order.
        val b = byLength[a.size]?.singleOrNull { candidate ->
            a.indices.count { a[it].value == candidate.words[it].value } * 5 >= a.size * 3
        }?.words ?: return@map row.line
        val text = a.indices.joinToString(" ") { i ->
            if (a[i].value == b[i].value) a[i].value
            else {
                val chosen = if (preferOther(a[i],b[i])) b[i] else a[i]
                chosen.value.also { verify.add(it) }
            }
        }
        row.line.copy(text=text)
    }
    return ReviewedText(lines,verify)
}
