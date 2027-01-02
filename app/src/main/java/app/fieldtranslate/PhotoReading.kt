package app.fieldtranslate

private const val SIDE = "\n\n[주변 글자]\n"
private val key = Regex("""F(?:[1-9]|1[0-2])""")
private val link = Regex("""(?i)https?://|www\.|\b[\w-]+\.(?:com|org|net|io|ai|kr)/""")
private val word = Regex("""[A-Za-z]{2,}""")
private val end = Regex("""[.!?]["'”)]*$""")
private val navigation = Regex("""(?:[A-Za-z]\s[∨▼⌄v]|^[xX])$""")
private val keyboardResult = Regex("""^F[0-9]{1,2}(?:에서|은|는|의)?$""")
private val spec = Regex("""(?i)\b(?:booth|hall|room|stand|model|gate|zone)\b|\d\s*(?:%|°|[a-z]{1,5}\b)|^[•▪●*]|^\d+[.)] """)
private val aiSignal = Regex("""\bAI\b|(?i:\bartificial intelligence\b|\bmachine learning\b)""")
private val aiUse = Regex("""\bA[l1]\b(?=\s+(?i:models?|workflows?|organizations?|systems?|tools?|agents?|solutions?|platforms?|applications?|inference|chips?|services?|technology)\b)""")
private val iotUse = Regex("""\b[l1]oT\b(?=\s+(?i:sensors?|devices?|networks?|platforms?)\b)""")
private val iotSignal = Regex("""\bIoT\b|(?i:\binternet of things\b)""")
private val koreanAi = Regex("""(?<![a-zA-Z])A[l1](?=\s*(?:모델|워크플로|조직|시스템|도구|에이전트|솔루션|플랫폼|애플리케이션|추론|칩|서비스|기술))""")

internal fun correctPhotoTerms(text: String, context: String): String {
    var value = text
    if (aiSignal.containsMatchIn(context)) value = value.replace(aiUse,"AI")
    if (iotSignal.containsMatchIn(context)) value = value.replace(iotUse,"IoT")
    return value
}

internal data class PhotoPlan(val main: String, val extra: String = "", val automatic: Boolean = true) {
    val stored get() = if (extra.isBlank()) main else main + SIDE + extra
    val prepared get() = if (automatic) correctPhotoTerms(main,stored) else main
}

private fun screenNoise(parts: List<String>) =
    parts.distinct().count { key.matches(it) } >= 3 ||
        parts.count { navigation.containsMatchIn(it) } >= 3 ||
        parts.any { link.containsMatchIn(it) } && parts.any { navigation.containsMatchIn(it) || key.matches(it) }

private fun titleCandidate(s: String) = s.length in 4..85 && word.findAll(s).count() in 2..11 &&
    !link.containsMatchIn(s) && !navigation.containsMatchIn(s) && !s.endsWith('.') && '|' !in s &&
    (s.endsWith('?') || s.split(' ').count { it.firstOrNull()?.isUpperCase() == true } >= 2)

/** No geometry is available for old records. Use the same conservative screen cues there. */
private fun splitPhoto(parts: List<String>): PhotoPlan {
    val all = PhotoPlan(parts.joinToString("\n"))
    if (!screenNoise(parts)) return all
    val paragraphs = parts.indices.filter { i ->
        val line = parts[i]
        !link.containsMatchIn(line) && word.findAll(line).count() >= 9 && end.containsMatchIn(line)
    }
    val first = paragraphs.firstOrNull() ?: return all
    val title = (0 until first).filter { titleCandidate(parts[it]) }
        .maxByOrNull { (if (parts[it].endsWith('?')) 10000 else 0) + it }
    val main = parts.indices.filter { i ->
        val s = parts[i]
        i == title || i in paragraphs || (!link.containsMatchIn(s) && !key.matches(s) &&
            (spec.containsMatchIn(s) || word.findAll(s).count() >= 4 && end.containsMatchIn(s)))
    }.toSet()
    return PhotoPlan(main.map { parts[it] }.joinToString("\n"),
        parts.filterIndexed { i,_ -> i !in main }.joinToString("\n"))
}

internal fun photoPlan(lines: List<PrintedLine>, prose: Boolean): PhotoPlan {
    val raw = lines.map { it.text.trim() }.filter(String::isNotBlank)
    val screen = screenNoise(raw)
    val hasBody = raw.sumOf { word.findAll(it).count() } >= 12 && raw.any { end.containsMatchIn(it) }
    fun intact() = PhotoPlan((if (prose) passageParagraphs(lines) else paragraphs(lines)).joinToString("\n"))
    if (!hasBody && !screen) return intact()
    // Keyboard keys, menus and links may occur between the wrapped lines of a paragraph.
    val (noise,content) = lines.partition {
        val s = it.text.trim()
        val debris = s.count { ch -> ch in "|[]{}<>\\" } >= 2 &&
            s.none(Char::isDigit) && word.findAll(s).count() <= 1 && !spec.containsMatchIn(s)
        hasBody && debris || screen && (key.matches(s) || link.containsMatchIn(s) || navigation.containsMatchIn(s))
    }
    val heading = content.indices.filter { index ->
        val line = content[index]
        val next = content.getOrNull(index+1)
        next != null && titleCandidate(line.text.trim()) && (line.text.endsWith('?') ||
            line.height > next.height*1.2 && next.top > line.top)
    }.toSet()
    val body = buildList {
        var start = 0
        for (i in heading) {
            addAll(passageParagraphs(content.subList(start,i)))
            add(content[i].text.trim())
            start = i+1
        }
        addAll(passageParagraphs(content.subList(start,content.size)))
    }
    if (screen) {
        val plan = splitPhoto(body + noise.map { it.text.trim() })
        if (plan.extra.isNotEmpty()) return plan
    } else if (hasBody && body.isNotEmpty() && (noise.isNotEmpty() || heading.isNotEmpty())) {
        return PhotoPlan(body.joinToString("\n"),noise.joinToString("\n") { it.text.trim() })
    }
    return intact()
}

internal data class PhotoReading(
    val title: String, val body: String, val terms: List<String>, val original: String,
    val extra: String, val full: String, val corrected: Boolean
) {
    val preview get() = listOf(title,body).filter(String::isNotBlank).joinToString("\n\n")
}

/** The original saved strings remain available for comparison, editing and export. */
internal fun photoReading(original: String, translation: String): PhotoReading {
    val saved = SIDE in original
    val plan = if (saved) PhotoPlan(original.substringBefore(SIDE),original.substringAfter(SIDE))
        else splitPhoto(original.lines().map(String::trim).filter(String::isNotBlank))
    val lines = translation.lines().map(String::trim).filter(String::isNotBlank)
    val (hints,text) = lines.partition { " → " in it || it.startsWith("용어 ·") }
    val legacy = !saved && "\n\n" !in translation && plan.extra.isNotEmpty() && text.size > 5 && text.any {
        link.containsMatchIn(it) || keyboardResult.matches(it) || navigation.containsMatchIn(it)
    }
    val subject = plan.main.lineSequence().firstOrNull().orEmpty()
    val heading = if (titleCandidate(subject) && text.size >= 2) {
        if (legacy) text.singleOrNull { it.endsWith('?') && it.length <= 90 && subject.endsWith('?') }
        else text.first().takeIf { it.length <= 90 && !it.contains("확인") && !it.startsWith('[') }
    } else null
    val core = if (legacy) text.filter { s ->
        s.length >= 25 && s.count { it in '가'..'힣' } >= 10 && !link.containsMatchIn(s) ||
            s.length >= 5 && s.any(Char::isDigit) && spec.containsMatchIn(s) && !link.containsMatchIn(s)
    } else emptyList()
    val filtering = core.isNotEmpty() && text.none { it.contains("수치·단위 확인") || it.contains("부정 표현 확인") }
    val selected = if (filtering) core else text
    val title = heading.takeIf { !legacy || filtering }.orEmpty()
    val body = selected.filterNot { title.isNotBlank() && it == title }.joinToString("\n\n")
    val clean = if (legacy && aiSignal.containsMatchIn(original) && aiUse.containsMatchIn(original))
        body.replace(koreanAi,"AI") else body
    val corrected = clean != body || (plan.prepared != plan.main && ("AI" in body || "IoT" in body))
    return PhotoReading(title,clean,hints.distinct(),plan.main,plan.extra,
        if (filtering || corrected) translation else "",corrected)
}
