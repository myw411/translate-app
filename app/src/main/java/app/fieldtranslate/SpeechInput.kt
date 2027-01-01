package app.fieldtranslate

import java.io.Closeable
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

internal fun monotonicMs() = System.nanoTime()/1_000_000

/** The end of speech is the decoder's estimate on the PCM timeline, not a human label. */
internal class SpeechClock {
    private var anchor = -1L
    private var backlog = 0L
    var asrMs = -1L
        private set
    var queueMs = -1L
        private set
    var maxWait = 0L
        private set

    fun block(tick: Long, size: Int) {
        if (anchor < 0) anchor = tick - size/16
        backlog = maxOf(backlog,monotonicMs()-tick)
        maxWait = maxOf(maxWait,backlog)
    }

    fun end(start: Float, duration: Float) {
        val delta = monotonicMs()-anchor-((start+duration)*1000).toLong()
        asrMs = if (anchor >= 0 && start >= 0 && duration > 0 && delta >= -100) maxOf(0L,delta) else -1
        queueMs = backlog
        backlog = 0
    }
}

/** The optional consumer owns all calls into the recognizer, including the final flush.
 * Only 3.2 s of normal-sized PCM blocks can be in flight. Never evict an older block. */
internal class SpeechInput(private val engine: FieldSpeech, live: Boolean, boost: Boolean,
                          private val timing: SpeechClock? = null,
                          private val slow: () -> Unit = {}) : Closeable {
    private class Block(val pcm: ShortArray, val size: Int, val tick: Long)
    private val level = if (boost) SpeechLevel(live) else null
    private val blocks = ArrayBlockingQueue<Block>(32)
    private val end = Block(ShortArray(0),0,0)
    @Volatile private var failure: Throwable? = null
    private var closed = false
    private val worker = if (live) Thread({
        try {
            while (true) {
                val block = blocks.take()
                if (block === end) break
                consume(block.pcm,block.size,block.tick)
            }
            engine.finish()
        } catch (e: Throwable) {
            failure = e
        }
    },"lecture-speech").apply { start() } else null

    private fun consume(samples: ShortArray, count: Int, tick: Long) {
        timing?.block(tick,count)
        level?.process(samples,count)
        engine.accept(samples,count)
    }

    private fun checkWorker() {
        failure?.let { throw IllegalStateException("음성 인식 처리 실패",it) }
    }

    private fun enqueue(block: Block) {
        checkWorker()
        while (!blocks.offer(block,100,TimeUnit.MILLISECONDS)) {
            checkWorker()
            slow()
        }
    }

    fun accept(samples: ShortArray, count: Int) {
        check(!closed)
        val tick = monotonicMs()
        if (worker == null) consume(samples,count,tick)
        else enqueue(Block(samples.copyOf(count),count,tick))
    }

    override fun close() {
        if (closed) return
        closed = true
        if (worker == null) engine.finish() else {
            try { enqueue(end) } finally { worker.join() }
            checkWorker()
        }
    }
}
