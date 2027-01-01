package app.fieldtranslate

import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal data class LectureLine(val id: Long, val time: Long, val source: String,
    val text: CaptionChoice, val stage: String, val complete: Boolean,
    val delayMs: Long = 0, val joinDelayMs: Long = 0, val decision: String = "",
    val asrMs: Long = -1, val queueMs: Long = -1, val readyAt: Long = 0)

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
    private val joinMs: Long = 1400,
    private val profile: Profile = Profile.LECTURE,
    private val listening: (String) -> Unit = {}
) {
    private val lane = ScheduledThreadPoolExecutor(1).apply {
        removeOnCancelPolicy = true
        setExecuteExistingDelayedTasksAfterShutdownPolicy(false)
    }
    private val previewBusy = AtomicBoolean()
    private val reviewing = AtomicBoolean()
    private val policy = LectureText(terms, if (profile == Profile.VOX) "VoxNexus" else "OPUS")
    private val adaptive = if (profile.adaptive)
        AdaptiveReview(lane,policy,fast,review,budgetMs) else null
    private val window = CaptionWindow()
    private var next = 1L
    private var nextSave = 1L
    private val settled = mutableMapOf<Long,Pair<LectureLine,Long>>()
    private var previous = ""
    private var start = 0L
    private var fragment = ""
    private var sentence = ""
    private var finalTick = 0L
    private var asrDelay = -1L
    private var queueDelay = -1L
    private var fragmentSince = 0L
    private var note = ""
    private var flushTimer: ScheduledFuture<*>? = null
    private var latestPreview = ""
    private var latestFast: String? = null
    private var pendingId = 0L
    private var stopped: (() -> Unit)? = null
    private var lastPreview = 0L

    fun accept(raw: String, final: Boolean) {
        acceptTimed(raw,final,null)
    }

    fun acceptTimed(raw: String, final: Boolean, timing: SpeechClock?) {
        if (raw.isBlank()) return
        val now = System.currentTimeMillis()
        val tick = System.nanoTime()/1_000_000
        val recognition = timing?.asrMs ?: -1L
        val backlog = timing?.queueMs ?: -1L
        // A completed recognition may contain several independent sentences.
        // Never publish a prefix of a changing hypothesis.
        val units = if (final && profile == Profile.LIVE) sentences(raw) else listOf(raw)
        if (!final) {
            if (tick-lastPreview < 480 || !previewBusy.compareAndSet(false,true)) return
            lastPreview = tick
        }
        lane.execute {
            try {
                for (unit in units) {
                    process(unit,final,now,tick,recognition,backlog)
                }
            } finally {
                if (!final) previewBusy.set(false)
            }
        }
    }

    private fun process(raw: String, final: Boolean, now: Long, tick: Long, recognition: Long, backlog: Long) {
        val joinLimit = if (profile.adaptive) minOf(950L,joinMs) else 5000L
        if (final && profile.contextJoin && fragment.isNotEmpty() &&
            (!EnglishContext.joins(sentence,raw) || tick - fragmentSince >= joinLimit)) flush()
        if (start == 0L) start = now
        val joined = if (fragment.isBlank()) raw else "$fragment $raw"
        if (!final) {
            previous = raw
            if (!profile.adaptive && fragment.isNotEmpty() && tick - fragmentSince < 5000 &&
                (!profile.contextJoin || EnglishContext.joins(sentence,raw))) deferFlush()
            preview(joined)
        } else {
            val warning = LectureFacts.recognitionNote(raw,previous)
            previous = ""
            note = listOf(note,warning).filter(String::isNotEmpty).distinct().joinToString(" · ")
            if (fragment.isEmpty()) fragmentSince = tick
            finalTick = tick
            asrDelay = recognition
            queueDelay = maxOf(queueDelay,backlog)
            sentence = if (profile.contextJoin && fragment.isNotEmpty())
                EnglishContext.combine(sentence,raw) else joined
            fragment = joined
            val hold = if (profile.adaptive)
                EnglishContext.holdBriefly(sentence) && tick-fragmentSince < joinLimit
            else (canJoin(joined) || profile.contextJoin && EnglishContext.hold(sentence)) &&
                tick-fragmentSince < (if (profile.contextJoin) 5000 else 6500)
            if (hold) {
                deferFlush()
                preview(joined)
            } else flush()
        }
    }

    private fun canJoin(line: String): Boolean = line.length < 210 &&
        (line.trimEnd().lastOrNull() !in listOf('.','?','!') || line.endsWith("..."))

    private fun deferFlush() {
        flushTimer?.cancel(false)
        val wait = if (profile.adaptive) {
            (fragmentSince + minOf(950L,joinMs) - System.nanoTime()/1_000_000).coerceAtLeast(0)
        } else if (!profile.contextJoin) joinMs else {
            val remaining = fragmentSince + 5000 - System.nanoTime()/1_000_000
            minOf(remaining.coerceAtLeast(0),if (EnglishContext.hold(sentence)) minOf(900L,joinMs) else joinMs)
        }
        flushTimer = lane.schedule({ flush() },wait,TimeUnit.MILLISECONDS)
    }

    private fun show(line: LectureLine, ended: Long = 0) {
        if (!profile.stable) {
            window.put(line)
            display(window.lines)
        }
        if (!line.complete) return
        // Journal order within a minute is insertion order. A pending review holds up
        // persistence only, never the next live caption, and has a bounded deadline.
        settled[line.id] = line to ended
        while (true) {
            val (saved,finalized) = settled.remove(nextSave) ?: break
            val ready = if (profile.stable) {
                val tick = monotonicMs()
                val delayed = saved.copy(delayMs=tick - finalized, readyAt=tick)
                if (profile == Profile.LIVE) save(delayed)
                window.put(delayed)
                display(window.lines)
                delayed
            } else saved
            nextSave++
            if (profile != Profile.LIVE) save(ready)
        }
    }

    private fun quick(input: String): String? {
        if (input == latestPreview && latestFast != null) return latestFast
        latestPreview = input
        latestFast = try { fast(input) } catch (_: Exception) { null }
        return latestFast
    }

    private fun preview(raw: String) {
        if (profile.stable) {
            listening(raw)
            return
        }
        val input = policy.clean(raw)
        val result = policy.direct(input) ?: quick(input) ?: return
        val chosen = policy.choose(raw,result,null,note)
        show(LectureLine(next,start,raw,chosen,"듣는 중",false))
    }

    private fun flush() {
        flushTimer?.cancel(false)
        if (fragment.isEmpty()) return
        val raw = fragment
        val prepared = sentence
        val ended = finalTick
        val recognition = asrDelay
        val backlog = queueDelay
        queueDelay = -1
        val wait = System.nanoTime()/1_000_000 - ended
        val time = start
        val id = next++
        val warning = note
        fragment = ""
        sentence = ""
        start = 0L
        note = ""
        val input = policy.clean(prepared)
        val direct = policy.direct(input)
        fun resetPreview() {
            latestPreview = ""
            latestFast = null
        }
        fun publish(choice: CaptionChoice, stage: String, complete: Boolean, decision: String = "") =
            show(LectureLine(id,time,raw,choice,if (profile.stable) "확정 · " + choice.engine else stage,
                complete,System.nanoTime()/1_000_000-ended,wait,decision,recognition,backlog),ended)
        if (adaptive != null) {
            adaptive.start(input,warning) { chosen,decision ->
                publish(chosen,"확정",true,decision)
                finishIfReady()
            }
            return
        }
        if (direct != null) {
            resetPreview()
            publish(policy.choose(prepared,direct,null,warning).copy(engine="용어집"),"용어 번역",true,"DIRECT")
            return
        }
        if (!reviewing.compareAndSet(false,true)) {
            publish(policy.choose(prepared,quick(input),null,warning),"빠른 번역",true,"BUSY")
            resetPreview()
            return
        }
        pendingId = id
        // Start the native worker before waiting for ML Kit. Both callbacks are serialized
        // on lane after this function returns, so the preview always precedes its review.
        var draft: String? = null
        lateinit var first: CaptionChoice
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs)
        fun complete(result: String?, late: Boolean) {
            if (pendingId != id) return
            pendingId = 0L
            val chosen = if (result == null) first else policy.choose(prepared,draft,result,warning)
            val decision = when {
                late -> "TIMEOUT"
                result == null -> "FAILED"
                chosen.engine == "ML Kit" -> "CHECK"
                chosen.engine == "원문" -> "NO_RESULT"
                else -> "REVIEWED"
            }
            publish(chosen,if (result == null) "빠른 번역" else "문장 검토 완료",true,decision)
            finishIfReady()
        }
        val timeout = lane.schedule({ complete(null,true) },budgetMs,TimeUnit.MILLISECONDS)
        fun receive(result: String?) {
            val inTime = System.nanoTime() < deadline
            try {
                lane.execute {
                    timeout.cancel(false)
                    complete(result.takeIf { inTime },!inTime)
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
        first = policy.choose(prepared,draft,null,warning)
        resetPreview()
        if (!profile.stable && draft != null) publish(first,"빠른 번역 · 검토 중",false)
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
        if (pendingId != 0L || settled.isNotEmpty() || (adaptive?.active ?: 0) > 0) return
        stopped = null
        adaptive?.close()
        lane.shutdown()
        done()
    }
}
