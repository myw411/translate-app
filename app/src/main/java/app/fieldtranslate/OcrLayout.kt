package app.fieldtranslate

internal data class PrintedLine(val text: String, val x: Int, val top: Int, val height: Int, val block: Int)

private val timeLabel = Regex("""(?i)(today|yesterday|last (week|month|year)|\d+\s+(minutes?|hours?|days?|weeks?|months?|years?)\s+ago|\d{1,2}:\d\d(\s*[AP]M)?)""")
private val bullet = Regex("""^(?:[•●▪–]|[-*]\s|\d+[.)]\s)""")

/** Keep separate panels and list entries separate while joining wrapped lines within each entry. */
internal fun paragraphs(lines: List<PrintedLine>): List<String> {
    val out = mutableListOf<String>()
    var previous: PrintedLine? = null
    for (line in lines) {
        val word = line.text.trim()
        if (word.isEmpty() || word.none(Char::isLetterOrDigit)) continue
        val prev = previous
        val split = prev == null || prev.block != line.block ||
            line.top - (prev.top + prev.height) > maxOf(4.0,prev.height * .85) ||
            line.top < prev.top || kotlin.math.abs(line.x-prev.x) > 2 * maxOf(line.height,prev.height) ||
            timeLabel.matches(word) || timeLabel.matches(prev.text.trim()) ||
            bullet.containsMatchIn(word) || prev.text.trimEnd().lastOrNull() in listOf('.','!','?',':') ||
            out.last().length + word.length > 290
        if (split) out.add(word) else out[out.lastIndex] += " $word"
        previous = line
    }
    return out
}

internal fun translationUnits(text: String): List<String> = buildList {
    for (line in text.lineSequence()) {
        var remaining = line.trim()
        while (remaining.length > 300) {
            val cut = remaining.lastIndexOf(' ',300).takeIf { it > 0 }
                ?: if (remaining[299].isHighSurrogate()) 299 else 300
            add(remaining.take(cut))
            remaining = remaining.drop(cut).trimStart()
        }
        if (remaining.isNotBlank()) add(remaining)
    }
}
