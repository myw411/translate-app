package app.fieldtranslate

import android.content.Context
import android.os.SystemClock
import com.google.android.gms.tasks.Tasks
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Debug-only. Six fixed, synthetic mono utterances. No microphone, preferences or journal. */
internal class LiveProbe(private val ctx: Context, private val samples: File,
                         private val report: (Array<out Any>) -> Unit) {
    private fun row(vararg fields: Any) = report(fields)

    fun run(liveOnly: Boolean) {
        val clips = (0..5).map { i ->
            val file = File(samples,"en$i.pcm")
            check(file.length() in 3200L..640000L)
            val bytes = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            ShortArray(bytes.remaining()).also { bytes.get(it) }
        }
        val normal = clips.fold(ShortArray(6400)) { track, clip -> track + clip + ShortArray(17600) }
        val quiet = ShortArray(normal.size) { (normal[it]/100).toShort() }
        val continuous = clips.fold(ShortArray(6400)) { track, clip ->
            val first = clip.indexOfFirst { abs(it.toInt()) > 100 }
            val last = clip.indexOfLast { abs(it.toInt()) > 100 }
            check(first >= 0 && last >= first)
            track + clip.copyOfRange(maxOf(0,first-640),minOf(clip.size,last+641))
        } + ShortArray(24000)
        val terms = loadGlossary(ctx,true)
        translator(false).use { ml ->
            for (profile in listOf(Profile.CONTEXT,Profile.ADAPTIVE,Profile.LIVE)) {
                if (liveOnly && profile != Profile.LIVE) continue
                check(profile.available(ctx))
                Translations.clear()
                Translations.warmLecture(ctx,profile)
                val warm = CountDownLatch(1)
                val phrase = "We are ready."
                Translations.review(ctx,phrase,{ false },{ if (!it.isNullOrBlank()) warm.countDown() },profile)
                Tasks.await(ml.translate(phrase),10,TimeUnit.SECONDS)
                check(warm.await(30,TimeUnit.SECONDS))
                val live = profile == Profile.LIVE
                val id = profile.ordinal+1
                val glossary = loadGlossary(ctx,live)
                for ((name,pcm) in listOf("normal" to normal,"quiet" to quiet,"continuous" to continuous)) {
                    val raw = ByteBuffer.allocate(pcm.size*2).order(ByteOrder.LITTLE_ENDIAN)
                    raw.asShortBuffer().put(pcm)
                    val hash = java.security.MessageDigest.getInstance("SHA-256").digest(raw.array())
                        .joinToString("") { "%02x".format(it) }
                    row("pcm",id,name,hash,pcm.size)
                    val clock = SpeechClock()
                    val closed = CountDownLatch(1)
                    val pipe = LecturePipeline(terms,
                        fast = { Tasks.await(ml.translate(it),2200,TimeUnit.MILLISECONDS) },
                        review = { input, deadline, done -> Translations.review(ctx,input,deadline,done,profile) },
                        display = {},
                        save = { line -> row("live",id,name,line.id,line.asrMs,line.queueMs,line.delayMs,
                            line.joinDelayMs,line.text.engine,line.decision,line.source,line.text.body,line.text.warning) },
                        budgetMs=profile.reviewMs,profile=profile)
                    try {
                        speechEngine(ctx,false,true,glossary,clock,
                            { s,final -> pipe.acceptTimed(s,final,clock) }).use { engine ->
                            var maxLate = 0L
                            val start = monotonicMs()
                            SpeechInput(engine,live,profile.boost,clock).use { input ->
                                for (i in pcm.indices step 1600) {
                                    val end = minOf(i+1600,pcm.size)
                                    val block = pcm.copyOfRange(i,end)
                                    val target = start + end/16
                                    SystemClock.sleep(maxOf(0L,target-monotonicMs()))
                                    maxLate = maxOf(maxLate,monotonicMs()-target)
                                    input.accept(block,block.size)
                                }
                            }
                            row("audio",id,name,clock.maxWait,maxLate,monotonicMs()-start-pcm.size/16)
                        }
                    } finally {
                        pipe.finish { closed.countDown() }
                        check(closed.await(30,TimeUnit.SECONDS))
                    }
                }
            }
            Translations.clear()
        }
    }
}
