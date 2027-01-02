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
        if (split) out.add(word) else out[out.lastIndex] = joinWrap(out.last(),word)
        previous = line
    }
    return out
}

private val sentenceEnd = Regex("""[.!?]["'”’)]*(?=\s|$)""")
private val abbreviation = Regex("""(?i)(?:\b(?:e\.g|i\.e|mr|mrs|ms|dr|prof|no|fig|vs|st|etc)|\b[A-Z](?:\.[A-Z])*)\.$""")
private val proseWord = Regex("""[A-Za-z]+(?:['’-][A-Za-z]+)*""")

/** A dense body of text is a better cue than a single long label or a bulleted list. */
internal fun isPassage(lines: List<PrintedLine>): Boolean {
    var words = 0
    var dense = 0
    var endings = 0
    for (line in lines) {
        val value = line.text.trim()
        if (bullet.containsMatchIn(value) || timeLabel.matches(value)) continue
        val count = proseWord.findAll(value).count()
        words += count
        if (count >= 6) dense++
        endings += sentenceEnd.findAll(value).count()
    }
    if (words >= 38 && endings >= 1 && (dense >= 2 || endings >= 3 || lines.size == 1)) return true
    // A brief product description can span two OCR blocks. Keep adjacent signs independent.
    if (words < 9 || endings == 0) return false
    if (lines.size == 1) return endings >= 2
    return lines.zipWithNext().any { (a,b) ->
        val left = a.text.trim()
        val right = b.text.trim()
        val height = maxOf(a.height,b.height,1)
        b.top-a.top in 1..(2*height) && kotlin.math.abs(a.x-b.x) <= height &&
            !bullet.containsMatchIn(left) && !bullet.containsMatchIn(right) &&
            !timeLabel.matches(left) && !timeLabel.matches(right) &&
            proseWord.findAll(left).count() >= 4 && left.lastOrNull() !in ".!?:".toList() &&
            (right.firstOrNull()?.let { it.isLowerCase() || it.isDigit() } == true || connective.containsMatchIn(left))
    }
}

private fun joinWrap(left: String,right: String): String = when {
    left.endsWith('\u00ad') -> left.dropLast(1) + right
    left.endsWith('-') && right.first().isLowerCase() -> left + right
    else -> "$left $right"
}

/** Preserve columns, vertical gaps and list boundaries. A new OCR block alone is not a break. */
internal fun passageParagraphs(lines: List<PrintedLine>): List<String> {
    val result = mutableListOf<String>()
    var previous: PrintedLine? = null
    for (line in lines) {
        val value = line.text.trim()
        if (value.none(Char::isLetterOrDigit)) continue
        val prev = previous
        val h = maxOf(prev?.height ?: 0,line.height,1)
        val split = prev == null || line.top <= prev.top || line.top - prev.top > 2.5 * h ||
            kotlin.math.abs(line.x-prev.x) > 3 * h || bullet.containsMatchIn(value) ||
            timeLabel.matches(value) || timeLabel.matches(prev.text.trim()) ||
            prev.text.trimEnd().endsWith(':') ||
            (prev.block != line.block && prev.text.trim().split(' ').size <= 3 &&
                value.first().isUpperCase() && !connective.containsMatchIn(prev.text))
        if (split) result.add(value) else result[result.lastIndex] = joinWrap(result.last(),value)
        previous = line
    }
    return result
}

internal fun sentences(text: String): List<String> = buildList {
    for (paragraph in text.lineSequence()) {
        var start = 0
        for (end in sentenceEnd.findAll(paragraph)) {
            val stop = end.range.last+1
            val part = paragraph.substring(start,stop).trim()
            if (abbreviation.containsMatchIn(part) && stop < paragraph.length) continue
            if (part.isNotBlank()) add(part)
            start = stop
        }
        paragraph.substring(start).trim().takeIf { it.isNotEmpty() }?.let { add(it) }
    }
}

private val clause = Regex("""[,;:]\s|[—–]\s""")
internal fun translationUnits(text: String,passage: Boolean = false): List<String> = buildList {
    val lines = if (passage) sentences(text).asSequence() else text.lineSequence()
    for (line in lines) {
        var remaining = line.trim()
        while (remaining.length > 300) {
            val boundary = if (passage) clause.findAll(remaining.take(301)).lastOrNull()?.range?.last else null
            val cut = boundary?.takeIf { it >= 100 } ?: remaining.lastIndexOf(' ',300).takeIf { it > 0 }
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
