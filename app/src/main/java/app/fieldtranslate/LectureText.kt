package app.fieldtranslate

internal data class CaptionChoice(
    val body: String, val engine: String, val warning: String = "", val hints: String = ""
) {
    fun saved() = listOf(warning,body,hints).filter { it.isNotBlank() }.joinToString("\n")
}

internal class LectureText(private val glossary: Glossary, private val engineName: String = "OPUS") {
    private val filler = Regex("""(?i)(?:^|(?<=,\s))(?:uh+|um+|erm+|you know|I mean),\s+""")
    private val hesitation = Regex("""(?i)\b(I|we|the|a|our)\s+\1\b""")
    private val punctuation = Regex("""\s+([.,?!])(?=\s|$)""")
    private val spacing = Regex("""(?<=\d)[ \t]+(?=년|월|일|시간|분|초|밀리초|센티미터|미터|킬로그램|달러|%|cm|mm|ms|kg|Hz)""")
    private val dangling = Regex("""(?<=\S)[ \t]+(입니다|이다|입니까)(?=[.!?\s]|$)""")
    private val repeatKo = Regex("""(?:^|\s)([가-힣]{3,})\s+\1(?=[.!?\s]|$)""")
    private val termQuestion = Regex("""(?i)^what(?: is|['’]s) (?:the )?(.+?)\??$""")
    private val commonSpacing = mapOf("밀리 초" to "밀리초","일상 생활" to "일상생활",
        "할 수있는" to "할 수 있는","해야하는" to "해야 하는","바 꾸" to "바꾸","오프라인 일 때" to "오프라인일 때",
        "을위한 " to "을 위한 ","를위한 " to "를 위한 ")
    private val predicates = Regex("""(제어|처리|작동|지원|사용|설치|설계|측정|전송|저장|제공|인식|감지|번역) (할|하는|하면|합니다|하지|했다|했습니다)(?=\s|$|[.!?])""")
    private val aliases = mapOf(
        "false positive" to Regex("""잘못된 (?:양성 반응|긍정)|거짓 양성|위양성"""),
        "false negative" to Regex("""잘못된 (?:음성 반응|부정)|거짓 음성|위음성"""),
        "prototype" to Regex("""프로토\s*타입"""),
        "series production" to Regex("""시리즈 생산"""),
        "power consumption" to Regex("""전력 소비(?!량)"""),
        "sampling rate" to Regex("""샘플링 속도"""),
        "obstacle detection" to Regex("""장애물 탐지"""),
        "early stage investing" to Regex("""초기 무대 투자"""),
        "early stage investment" to Regex("""초기 무대 투자""")
    )
    private val suffix = Regex("""^(?:으로|[을를은는이가와과])(?=$|[\s.,?!])""")

    // Replace only a known rendering of a term actually present in the English sentence.
    private fun replaceNoun(body: String, noun: Regex, ko: String): String {
        val hit = noun.find(body) ?: return body
        if (noun.find(body,hit.range.last+1) != null) return body
        val end = hit.range.last+1
        val tail = suffix.find(body.substring(end))?.value.orEmpty()
        val replacement = when (tail) {
            "을","를" -> particle(ko,"을","를")
            "은","는" -> particle(ko,"은","는")
            "이","가" -> particle(ko,"이","가")
            "와","과" -> particle(ko,"과","와")
            else -> ko + tail
        }
        return body.substring(0,hit.range.first) + replacement + body.substring(end + tail.length)
    }
    private val relation = Regex("""(?i)^(?:the |a |an )?(.+?) (uses?|supports?|requires?|does not support|does not require|does not use) (?:a |an |the )?(.+?)[.]?$""")

    fun clean(text: String): String = text.replace(filler,"").replace(hesitation,"$1")
        .replace(punctuation,"$1").trim().ifBlank { text }

    private fun particle(noun: String, consonant: String, vowel: String): String =
        noun + if (noun.last() in '가'..'힣' && (noun.last()-'가') % 28 != 0) consonant else vowel

    // Only complete, unambiguous patterns with both noun phrases in the dictionary.
    fun direct(text: String): String? {
        glossary.exactEnglish(text)?.let { return it }
        termQuestion.matchEntire(text)?.let {
            val noun = glossary.exactEnglish(it.groupValues[1]) ?: return null
            return particle(noun,"은","는") + " 무엇인가요?"
        }
        val m = relation.matchEntire(text) ?: return null
        val a = glossary.exactEnglish(m.groupValues[1]) ?: return null
        val b = glossary.exactEnglish(m.groupValues[3]) ?: return null
        val verb = m.groupValues[2].lowercase()
        val action = when {
            "support" in verb -> "지원"
            "require" in verb -> "필요로 "
            else -> "사용"
        }
        val ending = if ("not" in verb) "하지 않습니다." else "합니다."
        return particle(a,"은","는") + " " + particle(b,"을","를") + " " + action + ending
    }

    private data class Candidate(val choice: CaptionChoice, val penalty: Int)

    fun choose(source: String, fast: String?, reviewed: String?, note: String = ""): CaptionChoice {
        val terms = glossary.matches(source,false,true)
        val sourceNumbers = LectureFacts.values(source)
        fun candidate(raw: String?, engine: String): Candidate? {
            if (raw.isNullOrBlank() || "<unk>" in raw) return null
            var body = commonSpacing.entries.fold(raw.trim()) { s,(a,b) -> s.replace(a,b) }
                .replace(predicates,"$1$2").replace(spacing,"").replace(punctuation,"$1").replace(dangling,"$1")
                .replace(repeatKo," $1").trim()
            for ((en,ko) in terms) {
                val key = en.split(' ').joinToString("[ -]+") { Regex.escape(it) }
                body = replaceNoun(body,Regex("(?i)(?<![a-z0-9])$key(?![a-z0-9])"),ko)
                aliases[en]?.let { body = replaceNoun(body,it,ko) }
            }
            val compact = body.replace(" ","")
            val missing = terms.filterNot { it.second.replace(" ","") in compact }.distinctBy { it.second }
            val warnings = mutableListOf<String>()
            var penalty = missing.size * 6
            val actual = LectureFacts.values(body)
            if (sourceNumbers.sorted() != actual.sorted()) {
                // A contrast such as "15 cm, not 50" can repeat the unit in Korean.
                val shared = sourceNumbers.map { it.dropWhile { c -> c.isDigit() || c in ".+-" } }
                    .filter(String::isNotEmpty).distinct().singleOrNull()
                val expanded = if (shared == null || !source.contains(", not ",true)) sourceNumbers else sourceNumbers.map {
                    if (it.lastOrNull()?.isDigit() == true) it + shared else it
                }
                if (expanded.sorted() != actual.sorted()) {
                    warnings += "수치·단위 확인"
                    penalty += 100
                }
            }
            if (LectureFacts.negativeChanged(source,body)) {
                warnings += "부정 표현 확인"
                penalty += 80
            }
            val stray = LectureFacts.oddWords(source,body)
            if (stray.isNotEmpty()) {
                warnings += "낯선 단어 확인"
                penalty += 12
            }
            if (LectureFacts.repeated(body) || body.none { it in '가'..'힣' } ||
                (source.length >= 60 && body.length < source.length / 7)) {
                warnings += "번역 확인"
                penalty += 20
            }
            if (source.endsWith('?') != body.endsWith('?')) penalty += 3
            if ("그들을" in body && "them" in source && "people" !in source) penalty += 1
            body = sentences(body).joinToString("\n")
            if ("수치·단위 확인" in warnings && actual.isNotEmpty()) {
                // Do not flash a made-up digit while waiting for a second opinion.
                body = if (sourceNumbers.isEmpty()) "번역에 원문에 없는 숫자가 있습니다."
                    else "수치가 달라 위 영어 문장을 확인해 주세요."
            }
            val hints = missing.joinToString(" · ") { it.first + " → " + it.second }
            return Candidate(CaptionChoice(body,engine,
                (listOf(note) + warnings).filter { it.isNotBlank() }.joinToString(" · "),hints),penalty)
        }
        // Prefer the sentence model on equal checks. Never splice a number into a generated claim.
        return listOfNotNull(candidate(reviewed,engineName),candidate(fast,"ML Kit"))
            .minByOrNull { it.penalty }?.choice ?: CaptionChoice("","원문", "번역 실패 · 원문 확인",
                terms.joinToString(" · ") { it.first + " → " + it.second })
    }
}
