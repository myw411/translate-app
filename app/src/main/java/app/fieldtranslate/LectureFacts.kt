package app.fieldtranslate

/** Compares text, never assigns a confidence score to the audio. */
internal object LectureFacts {
    private val small = ("zero one two three four five six seven eight nine ten eleven twelve thirteen " +
        "fourteen fifteen sixteen seventeen eighteen nineteen").split(" ").withIndex().associate { it.value to it.index }
    private val tens = "twenty thirty forty fifty sixty seventy eighty ninety".split(" ")
        .withIndex().associate { it.value to (it.index + 2) * 10 }
    private val units = mapOf(
        "cm" to "centimeters?|centimetres?|cm|센티미터",
        "mm" to "millimeters?|millimetres?|mm|밀리미터",
        "km" to "kilometers?|kilometres?|km|킬로미터",
        "m" to "meters?|metres?|m|미터",
        "ms" to "milliseconds?|ms|밀리초",
        "s" to "seconds?|secs?|s|초",
        "min" to "minutes?|mins?|분",
        "h" to "hours?|hrs?|h|시간",
        "yr" to "years?|yrs?|년",
        "%" to "percent|%|퍼센트",
        "kg" to "kilograms?|kg|킬로그램",
        "W" to "watts?|w|와트",
        "V" to "volts?|v|볼트",
        "Hz" to "hertz|hz|헤르츠",
        "USD" to "dollars?|usd|달러"
    ).mapValues { Regex("(?i)^(?:" + it.value + ")(?![a-z])") }
    private val number = Regex("""(?<![a-zA-Z0-9])([$]?)([+−-]?\d+(?:\.\d+)?)""")
    private val spelled = Regex("""(?i)\b(?:(?:${tens.keys.joinToString("|")})(?:[ -](?:${small.keys.drop(1).take(9).joinToString("|")}))?|${small.keys.joinToString("|")})\b""")
    private val commas = Regex("""(?<=\d),(?=\d{3}(?:\D|$))""")
    private val noEnglish = Regex("""(?i)(?:\b(?:no|not|never|without|cannot|neither|nor|unable)\b|n['’]t\b)""")
    private val noKorean = Regex("""않|없|(?<!잘)못(?:\s|하|합|한|했|해)|아니|아닙|아닌|아닐|(?:^|\s)안\s+(?:되|돼|합|하|했|한)|불가|미지원|제외|금지""")
    private val contrastEn = Regex("""(?i),\s*(?:but\s+)?not\s+""")
    private val contrastKo = Regex("""아니라|아닌|아니고|아닙니다""")
    private val named = Regex("""\b[A-Z][a-z]{2,}\b""")
    private val foreign = Regex("""[a-zA-Z]{3,}""")
    private val repetition = Regex("""(?i)(?:^|\s)(\S+(?:\s+\S+){2,6})[,;.]?\s+\1(?:\s|$|[,.])""")
    private val decade = Regex("""(?i)\b(?:19|20)\d0s\b""")
    private val year = Regex("""\b(?:19|20)\d{2}\b""")
    private val adjacent = Regex("""(?i)\b\d+(?:,\s+|\s+)\d+\s+(?:years?|months?|days?|hours?)\b""")

    fun values(text: String): List<String> {
        val source = spelled.replace(text.replace(commas,"")) { match ->
            val words = match.value.lowercase().split(' ','-')
            val v = small[words.first()] ?: (tens[words.first()] ?: 0) + (small[words.getOrNull(1).orEmpty()] ?: 0)
            v.toString()
        }
        return number.findAll(source).map { m ->
            val value = m.groupValues[2].replace('−','-')
            val tail = source.substring(m.range.last+1).trimStart()
            val suffix = if (m.groupValues[1].isNotEmpty()) "USD"
                else units.entries.firstOrNull { it.value.containsMatchIn(tail) }?.key.orEmpty()
            // "in 2028" and "2028년" denote the same calendar year.
            if (suffix == "yr" && (value.toIntOrNull() ?: 0) in 1000..2999) value else value + suffix
        }.toList()
    }

    fun negativeChanged(source: String, result: String): Boolean {
        if (noEnglish.containsMatchIn(source) != noKorean.containsMatchIn(result)) return true
        // In "X, not Y" the rejected number may move to the front in Korean.
        val split = contrastEn.find(source) ?: return false
        val korean = contrastKo.find(result) ?: return false
        val denied = values(source.substring(split.range.last+1)).singleOrNull() ?: return false
        val translated = values(result.take(korean.range.first)).lastOrNull() ?: return false
        return denied.takeWhile { it in ".-+" || it.isDigit() } != translated.takeWhile { it in ".-+" || it.isDigit() }
    }

    fun oddWords(source: String, result: String) = foreign.findAll(result).map { it.value }
        .filterNot { source.contains(it,true) }.distinct().toList()
    fun repeated(text: String) = repetition.containsMatchIn(text)

    fun recognitionNote(source: String, previous: String): String {
        val numbers = values(source)
        val earlier = values(previous)
        val signs = mutableListOf<String>()
        if (decade.containsMatchIn(source) || adjacent.containsMatchIn(source) ||
            year.findAll(source).any { it.value !in previous } ||
            (earlier.isNotEmpty() && !numbers.containsAll(earlier)) ||
            (numbers.isNotEmpty() && numbers != earlier && previous.isNotBlank() && previous.length >= source.length * 0.7))
            signs += "수치 재확인"
        if (previous.length >= 16) {
            val name = named.findAll(source.take(previous.length)).firstOrNull {
                it.range.first > 0 && it.range.last + 2 < previous.length &&
                    !previous.contains(it.value,true) && source.take(it.range.first).trimEnd().lastOrNull() !in ".?!".toList()
            }
            if (name != null) signs += "이름 확인 · " + name.value
        }
        if (repeated(source)) signs += "인식 반복 확인"
        return signs.joinToString(" · ")
    }
}
