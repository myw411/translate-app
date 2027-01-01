package app.fieldtranslate

import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal object LectureParts {
    private val word = Regex("""[\p{L}\d]+(?:['’-][\p{L}\d]+)*""")
    private val coordinate = Regex("""(?i),\s+(?=(?:and|but|while)\s+(?:we|it|they|the|our|this|that|these|those)\s+)""")
    private val contrast = Regex("""(?i),\s*(?:but\s+)?not\b""")

    fun budget(text: String): Long = (330L + word.findAll(text).count()*45L).coerceIn(450L,1800L)

    // Keep numeric contrasts together. Only split inside a sentence at an explicit
    // boundary, never at a decimal point, a thousands separator or a bare "and".
    fun split(input: String): List<String> = sentences(input).flatMap { sentence ->
        if (contrast.containsMatchIn(sentence)) listOf(sentence) else {
            val clauses = sentence.split(Regex(""";\s+""")).map { it.trim() }.filter(String::isNotBlank)
            clauses.flatMap { clause ->
                val parts = coordinate.split(clause)
                if (parts.size == 2 && parts.all { word.findAll(it).count() >= 4 && LectureFacts.values(it).isNotEmpty() })
                    parts else listOf(clause)
            }
        }
    }.ifEmpty { listOf(input) }

    fun combine(parts: List<String>, choices: List<CaptionChoice>, note: String): CaptionChoice {
        if (choices.size == 1) {
            val c = choices.single()
            return c.copy(warning=listOf(note,c.warning).filter(String::isNotBlank).distinct().joinToString(" · "))
        }
        val bodies = choices.mapIndexed { i,c ->
            when {
                c.body.isBlank() -> "[원문 확인] " + parts[i]
                "수치·단위 확인" in c.warning -> "[수치 확인] " + parts[i]
                else -> c.body
            }
        }
        return CaptionChoice(bodies.joinToString("\n"),choices.map { it.engine }.distinct().joinToString(" + "),
            (listOf(note)+choices.map { it.warning }).filter(String::isNotBlank).distinct().joinToString(" · "),
            choices.map { it.hints }.filter(String::isNotBlank).distinct().joinToString("\n"))
    }
}

internal fun decisionLabel(code: String) = code.split(',').distinct().mapNotNull {
    when (it) {
        "TIMEOUT" -> "검토 시간 초과"
        "BUSY" -> "앞 문장 처리 중"
        "CHECK" -> "비교 검사 후 빠른 번역 선택"
        "FAILED" -> "정밀 번역 실패"
        "NO_RESULT" -> "번역 실패"
        else -> null
    }
}.joinToString(" · ")

/**
 * One final publication per utterance. All decisions and timeouts run on the caption lane.
 * Each independent clause has its own pair of candidates, but shares the utterance deadline.
 * The existing OPUS worker serializes inference. Never queue more than two utterances there.
 */
internal class AdaptiveReview(
    private val lane: ScheduledThreadPoolExecutor,
    private val policy: LectureText,
    private val fast: (String) -> String,
    private val review: SentenceReview,
    private val cap: Long
) {
    private val quickWorker = Executors.newSingleThreadExecutor()
    private var reviewing = 0
    var active = 0
        private set

    fun start(text: String, note: String, publish: (CaptionChoice,String) -> Unit) {
        active++
        Request(LectureParts.split(text),minOf(cap,LectureParts.budget(text)),note,publish).start()
    }

    fun close() { quickWorker.shutdownNow() }

    private fun post(action: () -> Unit) {
        try { lane.execute(action) } catch (_: RejectedExecutionException) {
            // A bounded timeout has already closed the last caption.
        }
    }

    private inner class Request(
        val parts: List<String>, val budget: Long, val note: String,
        val publish: (CaptionChoice,String) -> Unit
    ) {
        private val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budget)
        private val quick = arrayOfNulls<String>(parts.size)
        private val checked = arrayOfNulls<String>(parts.size)
        private val state = Array(parts.size) { "WAIT" }
        private var outstanding = 0
        private var quickDone = false
        @Volatile private var settled = false
        private lateinit var timer: ScheduledFuture<*>
        private fun expired() = settled || System.nanoTime() >= deadline

        fun start() {
            val work = parts.indices.filter { i ->
                val direct = policy.direct(parts[i])
                if (direct != null) {
                    state[i] = "DIRECT"
                    quick[i] = direct
                }
                direct == null
            }
            timer = lane.schedule({ finish() },budget,TimeUnit.MILLISECONDS)
            if (work.isEmpty()) { finish(); return }
            if (reviewing >= 2) {
                for (i in work) state[i] = "BUSY"
            } else {
                reviewing++
                outstanding = work.size
                for (i in work) {
                    fun receive(result: String?) {
                        val late = expired()
                        post {
                            if (state[i] != "WAIT") return@post
                            state[i] = when {
                                late -> "TIMEOUT"
                                result.isNullOrBlank() -> "FAILED"
                                else -> "REVIEWED"
                            }
                            if (!late) checked[i] = result
                            if (--outstanding == 0) {
                                reviewing--
                                if (quickDone) finish()
                            }
                        }
                    }
                    try { review(parts[i],::expired,::receive) } catch (_: Exception) { receive(null) }
                }
            }
            quickWorker.execute {
                for (i in work) {
                    if (settled) break
                    val value = try { fast(parts[i]) } catch (_: Exception) { null }
                    post { if (!settled) quick[i] = value }
                }
                post {
                    quickDone = true
                    if (outstanding == 0) finish()
                }
            }
        }

        private fun finish() {
            if (settled) return
            settled = true
            timer.cancel(false)
            val decisions = mutableListOf<String>()
            val choices = parts.mapIndexed { i,part ->
                var choice = policy.choose(part,quick[i],checked[i])
                if (state[i] == "DIRECT") choice = choice.copy(engine="용어집")
                decisions += when {
                    state[i] == "WAIT" -> "TIMEOUT"
                    choice.engine == "원문" -> "NO_RESULT"
                    choice.engine == "ML Kit" && state[i] == "REVIEWED" -> "CHECK"
                    else -> state[i]
                }
                choice
            }
            active--
            publish(LectureParts.combine(parts,choices,note),decisions.joinToString(","))
        }
    }
}
