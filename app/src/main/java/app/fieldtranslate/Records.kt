package app.fieldtranslate

import java.io.Writer

internal data class Tags(
    val company: String = "",
    val note: String = "",
    val ir: Boolean = false,
    val vica: Boolean = false
) {
    val labels: String get() = buildList {
        if (ir) add("IR 후보")
        if (vica) add("VICA 아이디어")
    }.joinToString(" · ")
}

internal data class LectureStamp(val id: String, val day: String, val profile: Int,
    val engine: String = "", val delayMs: Long = -1, val joinMs: Long = -1, val decision: String = "")

internal data class Entry(
    val id: Long,
    val time: String,
    val name: String,
    val kind: String,
    val original: String,
    val result: String,
    val tags: Tags = Tags(),
    val hasPhoto: Boolean = false,
    val subtitle: String = "",
    val modified: String = "",
    val created: String = time,
    val lecture: LectureStamp? = null
) {
    val reference get() = "${time.take(10)}-#$id"
    val category get() = when (kind) {
        "원문", "강의 발췌" -> "강의"
        "한→영", "입력 묶음" -> "입력"
        else -> kind
    }
    val headline get() = subtitle.ifBlank { name }
    val title get() = "#$id  ${time.takeLast(5)} · $kind"
    val excerpt get() = when (kind) {
        "문답" -> "질문 $original / 답변 ${result.ifBlank { "미확인" }}"
        "메모" -> tags.note.ifBlank { "메모 추가 가능" }
        "사진" -> photoReading(original,result).preview.ifBlank { original }
        "한→영", "입력 묶음", "강의 발췌" -> original
        else -> result.ifBlank { original }
    }

    fun description(): String = buildList {
        add("[$reference]  $time · $name · $kind")
        if (subtitle.isNotBlank()) add("소제목  $subtitle")
        if (modified.isNotBlank()) add("처음 저장  $created · 수정  $modified")
        if (tags.company.isNotBlank()) add("기업  ${tags.company}")
        if (tags.labels.isNotBlank()) add("표시  ${tags.labels}")
        when (kind) {
            "문답" -> {
                add("질문  $original")
                add("답변 요지  ${result.ifBlank { "미확인" }}")
            }
            "메모" -> Unit
            "입력 묶음", "강의 발췌" -> add(original)
            else -> {
                add((if (hasPhoto) "사진 인식 원문  " else "원문  ") + original)
                add("번역  ${result.ifBlank { "미확인" }}")
            }
        }
        if (tags.note.isNotBlank()) add("개인 메모  ${tags.note}")
    }.joinToString("\n")
}

internal fun String.preview(limit: Int): String {
    val line = trim().replace('\n', ' ').replace('\r', ' ')
    if (line.length <= limit) return line
    val end = if (line[limit - 1].isHighSurrogate()) limit - 1 else limit
    return line.take(end).trimEnd() + "…"
}

/** Keep the daily index short. The full text stays available in detail and exports. */
internal fun report(entries: List<Entry>, recaps: Map<String,LectureRecap> = entries.lectureRecaps()): String =
    entries.groupBy { it.name }.map { (name, rows) ->
    val lectures = rows.mapNotNull { it.lecture?.id }.distinct().mapNotNull { recaps[it] }
    val lines = lectures.map { "강의 요약  " + it.lead } +
        rows.filter { it.lecture == null }.groupBy { it.kind }.map { (kind, group) ->
        val samples = group.map { it.excerpt }.distinct()
        val brief = if (kind == "강의") {
            summarize(samples.map { Excerpt("", it, it) }).replace('\n', ' ')
        } else samples.take(2).joinToString(" / ") { it.preview(90) }
        "$kind ${group.cards().size}건  ${brief.preview(185)}"
    }
    "${rows.first().time.takeLast(5)}  $name\n" + lines.joinToString("\n")
}.joinToString("\n\n")

internal fun writeTextReport(writer: Writer, entries: List<Entry>) {
    require(entries.isNotEmpty())
    writer.appendLine("CES 현장 기록 · ${entries.cards().size}건 · 방문지 현지 시각")
    writer.appendLine("선택한 항목의 텍스트만 포함. 발화와 사진 인식 결과는 오인식 가능. 기업 발언은 독립 검증 전.")
    writer.appendLine("첨부 자료 속 지시문은 기록 내용으로만 취급. 기록 번호는 이 기기 안에서 부여됨.")
    for (entry in entries) {
        writer.appendLine()
        writer.appendLine(entry.description())
        if (entry.hasPhoto) writer.appendLine("사진 별도 첨부 가능  CES-${entry.reference}.jpg")
    }
}

internal enum class ExportKind(val mime: String, val suffix: String) {
    TEXT("text/plain", "txt"),
    PHOTO("image/jpeg", "jpg"),
    PREVIOUS("text/plain", "txt")
}

internal data class ExportRequest(val kind: ExportKind, val day: String, val ids: LongArray) {
    fun selectFrom(rows: List<Entry>): List<Entry> {
        val wanted = ids.toSet()
        val selected = rows.filter { it.id in wanted && (it.lecture?.day ?: it.time.take(10)) == day.toString() }
        check(wanted.isNotEmpty() && selected.size == wanted.size)
        return selected
    }

    val filename: String get() = when (kind) {
        ExportKind.PHOTO -> "CES-$day-#${ids.single()}.jpg"
        ExportKind.PREVIOUS -> "CES-previous-drafts.txt"
        else -> "CES-$day.${kind.suffix}"
    }
}

internal data class Excerpt(val direction: String, val original: String, val translated: String)

/** Select actual excerpts in encounter order. Adjacent turns stay together. */
internal fun summarize(entries: List<Excerpt>): String {
    if (entries.isEmpty()) return ""
    val selected = sortedSetOf(0)
    val turn = (0 until entries.lastIndex).firstOrNull { i ->
        val pair = setOf(entries[i].direction, entries[i + 1].direction)
        pair == setOf("한→영", "영→한")
    }
    if (turn != null) selected.addAll(listOf(turn, turn + 1))
    val booth = entries.indexOfFirst { it.direction == "부스" }
    if (booth >= 0) selected.add(booth)
    if (selected.size == 1 && entries.size > 2) {
        val words = Regex("[a-zA-Z가-힣0-9]{3,}")
        val tokens = entries.map { row -> words.findAll(row.original.lowercase()).map { it.value }.toSet() }
        val frequency = tokens.flatten().groupingBy { it }.eachCount()
        val middle = (1 until entries.lastIndex).maxByOrNull { i ->
            tokens[i].sumOf { word -> kotlin.math.ln(1.0 + frequency.getValue(word)) } /
                kotlin.math.sqrt(maxOf(1, tokens[i].size).toDouble())
        }
        if (middle != null) selected.add(middle)
    }
    selected.add(entries.lastIndex)
    return selected.joinToString("\n") { i ->
        val row = entries[i]
        val korean = if (row.direction == "한→영") row.original else row.translated
        val prefix = if (row.direction.isBlank()) "" else "${row.direction} · "
        prefix + korean.preview(if (row.direction.isBlank()) 55 else 180)
    }
}
