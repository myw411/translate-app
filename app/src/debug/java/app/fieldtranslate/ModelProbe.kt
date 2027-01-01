package app.fieldtranslate

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import com.google.android.gms.tasks.Tasks
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Debug only. Reads fixed PC-supplied fixtures. Does not open the microphone or the journal. */
class ModelProbe : Instrumentation() {
    private var group = ""
    private fun now() = SystemClock.elapsedRealtime()
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        group = arguments?.getString("group").orEmpty()
        start()
    }
    private fun row(vararg fields: Any) {
        val line = fields.joinToString("\t") { it.toString().replace('\n',' ').replace('\t',' ') }
        sendStatus(0,Bundle().apply { putString("sample",line) })
    }
    override fun onStart() {
        val dir = offlineDir(targetContext)
        val samples = File(dir,"samples")
        try {
            if (group == "lecture") {
                compareLecture()
                finish(Activity.RESULT_OK,Bundle().apply { putString("summary","OK") })
                return
            }
            for (ko in listOf(false,true)) {
                val lang = if (ko) "ko" else "en"
                if (group.isNotEmpty() && !group.contains(lang)) continue
                val text = File(samples,"$lang.txt").readLines()
                val terms = loadGlossary(targetContext)
                if ("mix" in group) {
                    val list = File(samples,"$lang-mix.txt").readLines()
                    translator(ko).use { client ->
                        for (profile in listOf(Profile.ORIGINAL, Profile.LIGHT, Profile.FIELD)) {
                            for ((i,s) in list.withIndex()) {
                                val t = now()
                                val answer = Tasks.await(Translations.translate(targetContext,client,ko,s,profile))
                                row("mix",lang,profile.name,i,now()-t,answer)
                            }
                        }
                    }
                    Translations.clear()
                }
                if (group.isEmpty() || "mt" in group) {
                    for (opus in listOf(false,true)) {
                        val label = if (opus) "opus" else "mlkit"
                        if (group.contains("onlyOpus") && !opus) continue
                        val begin = now()
                        val ml = if (opus) null else translator(ko)
                        val model = if (opus) Opus(File(dir,lang),ko) else null
                        try {
                            row("load",lang,label,now()-begin)
                            repeat(2) { round ->
                                for ((index,source) in text.withIndex()) {
                                    val t = now()
                                    val translation = model?.translate(source) ?: Tasks.await(ml!!.translate(source))
                                    val elapsed = now()-t
                                    row("mt",lang,label,round,index,elapsed,Debug.getPss(),translation,
                                        terms.hint(source,translation,ko))
                                }
                            }
                        } finally { model?.close(); ml?.close() }
                    }
                }
                if (group.isEmpty() || "asr" in group) {
                    val cases = listOf(Profile.ORIGINAL,Profile.LOUD,Profile.SPEECH,Profile.FIELD)
                    for (profile in cases) {
                        if ("gain" in group && !profile.boost) continue
                        if ("new" in group && !profile.modern) continue
                        val transcript = mutableListOf<String>()
                        var partial = -1
                        var fed = 0
                        val begin = now()
                        speechEngine(targetContext,ko,profile.modern,if (profile.terms) terms else null) { s, final ->
                            if (partial < 0) partial = fed
                            if (final) transcript += s
                        }.use { engine ->
                            row("load",lang,profile.name,now()-begin)
                            for (volume in listOf(1.0,0.01)) {
                                for (i in 0..text.size) {
                                    val data = if (i == text.size) ShortArray(32000)
                                        else File(samples,"$lang$i.pcm").readBytes().let { raw ->
                                            val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                            ShortArray(buf.remaining()) { (buf.get()*volume).toInt().toShort() }
                                        }
                                    val level = if (profile.boost) SpeechLevel() else null
                                    partial = -1
                                    fed = 0
                                    transcript.clear()
                                    val block = ShortArray(1600)
                                    val t = now()
                                    var worst = 0L
                                    // Trail with 2 s of quiet to exercise real endpointing in one continuous stream.
                                    for (pos in 0 until data.size+32000 step block.size) {
                                        block.fill(0)
                                        if (pos<data.size) data.copyInto(block,0,pos,minOf(pos+block.size,data.size))
                                        val before = now()
                                        fed += 100
                                        level?.process(block,block.size)
                                        engine.accept(block,block.size)
                                        worst = maxOf(worst,now()-before)
                                    }
                                    val elapsed = now()-t
                                    row("asr",lang,profile.name,volume,i,elapsed,fed,partial,worst,Debug.getPss(),
                                        transcript.joinToString(" ").ifBlank { "-" })
                                }
                            }
                            engine.finish()
                        }
                    }
                }
            }
            finish(Activity.RESULT_OK,Bundle().apply { putString("summary","OK") })
        } catch (e: Throwable) {
            finish(Activity.RESULT_CANCELED,Bundle().apply { putString("failure",e.stackTraceToString().take(1600)) })
        }
    }

    // Fixed, invented inputs only. No microphone, recognition, journal or profile preference access.
    private fun compareLecture() {
        val examples = listOf(
            "The screen is easy to read.",
            "The braking distance is fifteen centimeters, not fifty.",
            "The sensor sends a warning in 25 milliseconds.",
            "We use sensor fusion to reduce false positives.",
            "The device detects obstacles but does not avoid them.",
            "Our depth camera provides haptic feedback.",
            "At first, we focused on early stage investing.",
            "The battery lasts for eight hours, even when the device is offline.",
            "Um, we designed the prototype for indoor navigation, but it also works outdoors.",
            "Why does the software need to send data to the cloud if it can process everything on the device?",
            "When a sensor fails, the robot slows down so that the operator has enough time to take control.",
            "Instead of asking users to change their habits, we changed the design to fit their daily routine.",
            "The system does not store voice recordings or send them to a server.",
            "We reduced power consumption by 20 percent without changing the sampling rate.",
            "If you have a question about the prototype, please talk to our engineers after the presentation.",
            "The company expects to begin series production in 2028.",
            "The depth cameras detect nearby objects, while the ultrasonic sensors measure the distance.",
            "An emergency stop does not require a network connection."
        )
        val terms = loadGlossary(targetContext,true)
        translator(false).use { ml ->
            for (profile in listOf(Profile.LIGHT,Profile.FIELD,Profile.LECTURE)) {
                Translations.clear()
                if (profile != Profile.LECTURE) {
                    for ((i,source) in examples.withIndex()) {
                        val start = now()
                        val answer = Tasks.await(Translations.translate(targetContext,ml,false,source,profile))
                        val elapsed = now()-start
                        row("lecture",profile.name,i,elapsed,elapsed,"base",answer)
                    }
                    continue
                }
                Translations.warmLecture(targetContext)
                val closed = java.util.concurrent.CountDownLatch(1)
                val wait = java.util.concurrent.Semaphore(0)
                val starts = LongArray(examples.size)
                val first = LongArray(examples.size) { -1L }
                val preview = Array(examples.size) { "" }
                val pipeline = LecturePipeline(terms,
                    fast = { Tasks.await(ml.translate(it),2200,java.util.concurrent.TimeUnit.MILLISECONDS) },
                    review = { input, deadline, done -> Translations.review(targetContext,input,deadline,done) },
                    display = { lines ->
                        val i = lines.last().id.toInt()-1
                        if (first[i] < 0) {
                            first[i] = now()-starts[i]
                            preview[i] = lines.last().text.saved()
                        }
                    },
                    save = { line ->
                        val i = line.id.toInt()-1
                        row("lecture",profile.name,i,first[i],now()-starts[i],line.text.engine,line.text.saved(),preview[i])
                        wait.release()
                    })
                try {
                    for ((i,source) in examples.withIndex()) {
                        starts[i] = now()
                        pipeline.accept(source,true)
                        check(wait.tryAcquire(20,java.util.concurrent.TimeUnit.SECONDS))
                    }
                } finally {
                    pipeline.finish { closed.countDown() }
                    check(closed.await(20,java.util.concurrent.TimeUnit.SECONDS))
                }
            }
        }
        Translations.clear()
    }
}
