package app.fieldtranslate

internal data class PrintedLine(val text: String, val x: Int, val top: Int, val height: Int, val block: Int)

private val timeLabel = Regex("""(?i)(today|yesterday|last (week|month|year)|\d+\s+(minutes?|hours?|days?|weeks?|months?|years?)\s+ago|\d{1,2}:\d\d(\s*[AP]M)?)""")
private val bullet = Regex("""^(?:[•●▪–]|[-*]\s|\d+[.)]\s)""")
private val connective = Regex("""(?i)\b(?:and|or|for|with|from|in|of|the|to|a|an|at|by|on|into|via)$""")

/** Keep separate panels and list entries separate while joining wrapped lines within each entry. */
internal fun paragraphs(lines: List<PrintedLine>): List<String> {
    val out = mutableListOf<String>()
    var previous: PrintedLine? = null
    for (line in lines) {
        val word = line.text.trim()
        if (word.isEmpty() || word.none(Char::isLetterOrDigit)) continue
        val prev = previous
        // OCR can split wrapped prose into two blocks even at the same left margin.
        val wraps = prev != null && connective.containsMatchIn(prev.text.trimEnd()) &&
            kotlin.math.abs(line.x-prev.x) <= maxOf(line.height,prev.height) &&
            line.top > prev.top
        val split = prev == null || (prev.block != line.block && !wraps) ||
            line.top - (prev.top + prev.height) > maxOf(4.0,prev.height * if (wraps) 1.25 else .85) ||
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

/** Preserve likely names without a vendor dictionary. Reject missing, duplicated or invented slots. */
internal data class ProtectedPhrase(val input: String, val names: List<String>) {
    fun restore(output: String): String? {
        if (names.isEmpty()) return output
        val slots = Regex("""(?i)Z\s*K\s*(\d+)""")
        val keys = slots.findAll(output).map { it.groupValues[1].toIntOrNull() }.toList()
        if (keys.size != names.size || keys.toSet() != (1..names.size).toSet()) return null
        return slots.replace(output) { names[it.groupValues[1].toInt()-1] }
    }
}

private val wordPattern = Regex("""\b[A-Za-z][A-Za-z0-9]*\b""")
internal fun protectNames(phrase: String): ProtectedPhrase {
    val plain = ProtectedPhrase(phrase,emptyList())
    if (Regex("""(?i)Z\s*K""").containsMatchIn(phrase) || timeLabel.matches(phrase)) return plain
    val words = wordPattern.findAll(phrase).toList()
    // A heading in title case or all caps has too little context.
    if (words.none { it.value.first().isLowerCase() }) return plain
    val names = mutableListOf<String>()
    val masked = wordPattern.replace(phrase) { part ->
        val word = part.value
        val candidate = word.length >= 2 && (word.drop(1).any { it.isUpperCase() } ||
            (word.first().isUpperCase() && part.range.first != words.first().range.first &&
                phrase.substring(0,part.range.first).trimEnd().lastOrNull() !in listOf('.','?','!',':')))
        if (candidate) {
            names.add(word)
            "ZK" + names.size
        } else word
    }
    return ProtectedPhrase(masked,names)
}
