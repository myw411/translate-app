package app.fieldtranslate

/** Extract only from the stored translation. Never merge two sessions or fill in a missing answer. */
internal data class LectureRecap(val points: List<String>, val exchange: List<String>, val flagged: Boolean) {
    val lead get() = (points + exchange).firstOrNull { it.length <= 115 }
        ?: if (points.isEmpty() && exchange.isEmpty()) "완결된 번역이 부족합니다. 전체 내용을 확인해 주세요."
        else "강의 요약 열기"
}

private val alert = Regex("""^(?:수치·단위 확인|숫자·단위 확인|수치 재확인|이름 확인 ·|인식 반복 확인|부정 표현 확인|낯선 단어 확인|번역 확인|번역 실패 ·|끝부분 원문 ·|\[(?:수치|원문) 확인])""")
private val pause = Regex("""[.!?。？！]["”’)]*$""")
private val spaceBeforeStop = Regex("""\s+([,.?!])""")
private val politeEnding = Regex("""(?:니다|했어요|있어요|없어요|이에요|예요|됩니다|인데요|입니다)$""")
private val skipPhrase = Regex("""^(?:네|아니요|맞습니다|그렇습니다|그렇죠|감사합니다|안녕하세요|고맙습니다|좋습니다|알겠습니다)[.!?]*$""")
private val term = Regex("""[가-힣A-Za-z0-9]{2,}""")
private val particle = Regex("""(?:에서|으로|은|는|이|가|을|를|의|에|와|과)$""")
private val common = setOf("그리고","하지만","합니다","있습니다","우리는","저희는","제가","이것은","것입니다","그러니까","그래서")

internal fun List<Entry>.lectureRecaps(): Map<String,LectureRecap> =
    filter { it.lecture != null }.groupBy { requireNotNull(it.lecture).id }.mapValues { recap(it.value) }

internal fun recap(card: List<Entry>): LectureRecap {
    val lines = mutableListOf<String>()
    val pending = StringBuilder()
    var flagged = false
    fun flush() {
        if (pending.isEmpty()) return
        for (part in sentences(pending.toString().replace(spaceBeforeStop,"$1"))) {
            val complete = pause.containsMatchIn(part) || politeEnding.containsMatchIn(part)
            // A short reply may carry the entire answer. Do not silently pair with a later sentence.
            lines += if (complete && part.length <= 240) part else ""
        }
        pending.clear()
    }
    for (row in card) {
        val raw = row.result.trim()
        if (raw.isEmpty() || alert.containsMatchIn(raw)) {
            flagged = true
            flush()
            lines += "" // gap: a question cannot take its context from across this boundary
            continue
        }
        val body = raw.lineSequence().filterNot { it.startsWith("용어 ·") || " → " in it }.joinToString(" ").trim()
        if (body.isEmpty()) continue
        if (pending.isNotEmpty() && !(pending.last() == '.' && pending.getOrNull(pending.length-2)?.isDigit() == true &&
                body.first().isDigit())) pending.append(' ')
        pending.append(body)
        if (politeEnding.containsMatchIn(body) || pending.length > 1500) flush()
    }
    flush()
    fun String.isQuestion() = endsWith('?') || endsWith('？')
    val pair = lines.zipWithNext().firstOrNull { (q,a) ->
        q.isQuestion() && q.length >= 5 && a.isNotBlank() && !a.isQuestion() && q.length + a.length <= 230
    }?.toList().orEmpty()
    val choices = lines.filter { it.length >= 6 && !skipPhrase.matches(it) && !it.isQuestion() && it !in pair }.distinct()
    val words = choices.map { line ->
        term.findAll(line.lowercase()).map { it.value }.filterNot { it in common }
            .map { if (it.length >= 3) it.replace(particle,"") else it }.toSet()
    }
    val counts = words.flatten().groupingBy { it }.eachCount()
    val selected = mutableListOf<Int>()
    val limit = minOf(if (pair.isEmpty()) 4 else 3, (choices.size+2)/3 + 1, choices.size)
    // Weight recurring terms, but penalize words already covered by another highlight.
    val seen = mutableSetOf<String>()
    repeat(limit) {
        val best = choices.indices.filter { i -> i !in selected &&
            (words[i].isEmpty() || words[i].any { it !in seen }) }.maxByOrNull { i ->
            val text = choices[i]
            val score = words[i].sumOf { if (it in seen) -0.6 else kotlin.math.ln(1.0 + counts.getValue(it)) }
            score / kotlin.math.sqrt(words[i].size.coerceAtLeast(1).toDouble()) +
                (if (text.length in 15..105) 1.5 else 0.0) + (if (text.any(Char::isDigit)) 0.4 else 0.0)
        } ?: return@repeat
        selected += best
        seen += words[best]
    }
    return LectureRecap(selected.sorted().map { choices[it] },pair,flagged)
}
