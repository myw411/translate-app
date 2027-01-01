package app.fieldtranslate

import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal data class LectureLine(val id: Long, val time: Long, val source: String,
    val text: CaptionChoice, val stage: String, val complete: Boolean)

internal class CaptionWindow {
    var lines = emptyList<LectureLine>()
        private set
    fun put(line: LectureLine) {
        val old = lines.find { it.id == line.id }
        if (old?.complete == true) return
        lines = (lines.filterNot { it.id == line.id } + line).sortedBy { it.id }.takeLast(2)
    }
}

internal typealias SentenceReview = (String, () -> Boolean, (String?) -> Unit) -> Unit

/**
 * The capture thread only submits text. Interim requests are expendable, final requests are not.
 * Every field except the admission flags belongs to the fast lane. A native decoder may outlive
 * its deadline, but cannot use the journal, change a settled line or enqueue more decoder work.
 */
internal class LecturePipeline(
    terms: Glossary,
    private val fast: (String) -> String,
    private val review: SentenceReview,
    private val display: (List<LectureLine>) -> Unit,
    private val save: (LectureLine) -> Unit,
    private val budgetMs: Long = 3600,
    private val joinMs: Long = 1400
) {
    private val lane = ScheduledThreadPoolExecutor(1).apply {
        removeOnCancelPolicy = true
        setExecuteExistingDelayedTasksAfterShutdownPolicy(false)
    }
    private val previewBusy = AtomicBoolean()
    private val reviewing = AtomicBoolean()
    private val policy = LectureText(terms)
    private val window = CaptionWindow()
    private var next = 1L
    private var nextSave = 1L
    private val settled = mutableMapOf<Long,LectureLine>()
    private var previous = ""
    private var start = 0L
    private var fragment = ""
    private var fragmentSince = 0L
    private var note = ""
    private var flushTimer: ScheduledFuture<*>? = null
    private var latestPreview = ""
    private var latestFast: String? = null
    private var pendingId = 0L
    private var stopped: (() -> Unit)? = null
    private var lastPreview = 0L

    fun accept(raw: String, final: Boolean) {
        if (raw.isBlank()) return
        val now = System.currentTimeMillis()
        val tick = System.nanoTime()/1_000_000
        if (!final) {
            if (tick-lastPreview < 480 || !previewBusy.compareAndSet(false,true)) return
            lastPreview = tick
        }
        lane.execute {
            try {
                if (start == 0L) start = now
                val joined = if (fragment.isBlank()) raw else "$fragment $raw"
                if (!final) {
                    previous = raw
                    if (fragment.isNotEmpty() && tick - fragmentSince < 5000) deferFlush()
                    preview(joined)
                } else {
                    val warning = LectureFacts.recognitionNote(raw,previous)
                    previous = ""
                    note = listOf(note,warning).filter(String::isNotEmpty).distinct().joinToString(" · ")
                    if (fragment.isEmpty()) fragmentSince = tick
                    fragment = joined
                    if (canJoin(joined) && tick-fragmentSince < 6500) {
                        deferFlush()
                        preview(joined)
                    } else flush()
                }
            } finally {
                if (!final) previewBusy.set(false)
            }
        }
    }

    private fun canJoin(line: String): Boolean = line.length < 210 &&
        (line.trimEnd().lastOrNull() !in listOf('.','?','!') || line.endsWith("..."))

    private fun deferFlush() {
        flushTimer?.cancel(false)
        flushTimer = lane.schedule({ flush() },joinMs,TimeUnit.MILLISECONDS)
    }

    private fun show(line: LectureLine) {
        window.put(line)
        display(window.lines)
        if (!line.complete) return
        // Journal order within a minute is insertion order. A pending review holds up
        // persistence only, never the next live caption, and has a bounded deadline.
        settled[line.id] = line
        while (true) {
            val ready = settled.remove(nextSave) ?: break
            nextSave++
            save(ready)
        }
    }

    private fun quick(input: String): String? {
        if (input == latestPreview && latestFast != null) return latestFast
        latestPreview = input
        latestFast = try { fast(input) } catch (_: Exception) { null }
        return latestFast
    }

    private fun preview(raw: String) {
        val input = policy.clean(raw)
        val result = policy.direct(input) ?: quick(input) ?: return
        val chosen = policy.choose(raw,result,null,note)
        show(LectureLine(next,start,raw,chosen,"듣는 중",false))
    }

    private fun flush() {
        flushTimer?.cancel(false)
        if (fragment.isEmpty()) return
        val raw = fragment
        val time = start
        val id = next++
        val warning = note
        fragment = ""
        start = 0L
        note = ""
        val input = policy.clean(raw)
        val direct = policy.direct(input)
        fun resetPreview() {
            latestPreview = ""
            latestFast = null
        }
        fun publish(choice: CaptionChoice, stage: String, complete: Boolean) =
            show(LectureLine(id,time,raw,choice,stage,complete))
        if (direct != null) {
            resetPreview()
            publish(policy.choose(raw,direct,null,warning).copy(engine="용어집"),"용어 번역",true)
            return
        }
        if (!reviewing.compareAndSet(false,true)) {
            publish(policy.choose(raw,quick(input),null,warning),"빠른 번역",true)
            resetPreview()
            return
        }
        pendingId = id
        // Start the native worker before waiting for ML Kit. Both callbacks are serialized
        // on lane after this function returns, so the preview always precedes its review.
        var draft: String? = null
        lateinit var first: CaptionChoice
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs)
        fun complete(result: String?) {
            if (pendingId != id) return
            pendingId = 0L
            val chosen = if (result == null) first else policy.choose(raw,draft,result,warning)
            publish(chosen,if (result == null) "빠른 번역" else "문장 검토 완료",true)
            finishIfReady()
        }
        val timeout = lane.schedule({ complete(null) },budgetMs,TimeUnit.MILLISECONDS)
        fun receive(result: String?) {
            val inTime = System.nanoTime() < deadline
            try {
                lane.execute {
                    timeout.cancel(false)
                    complete(result.takeIf { inTime })
                    reviewing.set(false)
                }
            } catch (_: RejectedExecutionException) {
                // Stop drained the timeout before the native session returned.
            }
        }
        try {
            review(input,{ System.nanoTime() >= deadline },::receive)
        } catch (_: Exception) { receive(null) }
        draft = quick(input)
        first = policy.choose(raw,draft,null,warning)
        resetPreview()
        if (draft != null) publish(first,"빠른 번역 · 검토 중",false)
    }

    fun finish(done: () -> Unit) {
        lane.execute {
            flush()
            stopped = done
            finishIfReady()
        }
    }

    private fun finishIfReady() {
        val done = stopped ?: return
        if (pendingId != 0L || settled.isNotEmpty()) return
        stopped = null
        lane.shutdown()
        done()
    }
}
