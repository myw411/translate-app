package app.fieldtranslate

internal class Glossary(lines: List<String>) {
    private val pairs = lines.mapNotNull {
        val fields = it.trim().split('\t')
        if (fields.size == 2 && fields.all { s -> s.isNotBlank() && ',' !in s }) fields[0] to fields[1] else null
    }.distinct().sortedByDescending { it.first.length }
    val english = pairs.map { it.first }.distinct()
    private val englishIndex by lazy {
        pairs.asReversed().associate { it.first.lowercase().replace('-',' ') to it.second }
    }
    fun exactEnglish(phrase: String) =
        englishIndex[phrase.trim().trimEnd('.','!','?').lowercase().replace('-',' ')]
    private fun englishPattern(en: String, plural: Boolean): Regex {
        val a = en.split(" ").joinToString("[\\s-]+") { Regex.escape(it) }
        val suffix = if (plural && !en.endsWith("s") && !en.last().isDigit()) "s?" else ""
        return Regex("(?<![a-z0-9])$a$suffix(?![a-z0-9])",RegexOption.IGNORE_CASE)
    }
    private val patterns = pairs.map { (en,ko) ->
        val b = ko.split(" ").joinToString("\\s*") { Regex.escape(it) }
        englishPattern(en,false) to
            Regex("(?<![가-힣])$b(?=$|[^가-힣]|은|는|이|가|을|를|와|과|의|에|도|로|으로|입|인|하|해|합|했|되|됩)")
    }
    fun matches(text: String, korean: Boolean, plurals: Boolean = false): List<Pair<String,String>> {
        val occupied = mutableListOf<IntRange>()
        return buildList {
            patterns.forEachIndexed { i, (a,b) ->
                val pattern = if (korean) b else if (plurals) pluralPatterns[i] else a
                val hit = pattern.findAll(text).firstOrNull { match ->
                    occupied.none { match.range.first <= it.last && match.range.last >= it.first }
                } ?: return@forEachIndexed
                occupied += hit.range
                val (en,ko) = pairs[i]
                add(if (korean) ko to en else en to ko)
            }
        }
    }
    private val pluralPatterns by lazy {
        pairs.map { englishPattern(it.first,true) }
    }
    fun exact(text: String,korean: Boolean): String? {
        val clean = text.trim().trimEnd('.','?','!')
        return matches(clean,korean).firstOrNull {
            it.first.replace(" ","").equals(clean.replace(" ",""),ignoreCase=true)
        }?.second
    }
    // Show unresolved pairs separately. Never rewrite numbers, negation or the recognized transcript.
    fun hint(text: String, result: String,korean: Boolean) = matches(text,korean)
        .filterNot { result.replace(" ","").contains(it.second.replace(" ",""),true) }
        .take(3).joinToString(" · ") { it.first+" → "+it.second }
}
