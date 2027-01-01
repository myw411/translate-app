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
}
