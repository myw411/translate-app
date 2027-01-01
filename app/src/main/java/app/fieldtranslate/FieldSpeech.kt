package app.fieldtranslate

import android.content.Context
import ai.moonshine.voice.JNI
import ai.moonshine.voice.Transcriber
import ai.moonshine.voice.TranscriberOption
import ai.moonshine.voice.TranscriptEvent
import com.k2fsa.sherpa.onnx.*
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.Closeable
import java.io.File

internal typealias CaptionSink = (String, Boolean) -> Unit

internal interface FieldSpeech : Closeable {
    fun accept(samples: ShortArray, count: Int)
    fun finish()
}

internal fun speechEngine(context: Context, korean: Boolean, modern: Boolean, terms: Glossary?,
                          live: Boolean = false, timing: SpeechClock? = null,
                          sink: CaptionSink): FieldSpeech {
    var previous = ""
    val emit: CaptionSink = { raw, final ->
        val text = raw.trim().let { if (modern && korean) it.trimStart('.',',',' ') else it }
        if (text.isNotEmpty() && (final || previous != text)) sink(text,final)
        previous = if (final) "" else text
    }
    if (!modern) return VoskSpeech(prepareSpeechModel(context,korean),emit)
    val root = offlineDir(context)
    return if (korean) KoreanSpeech(File(root,"zipformer"),emit)
        else EnglishSpeech(File(root,"moon"),terms,live,timing,emit)
}

private class VoskSpeech(path: File,val emit: CaptionSink) : FieldSpeech {
    private val model = Model(path.path)
    private val recognizer = try { Recognizer(model,16000f) }
        catch (e: Exception) { model.close(); throw e }
    override fun accept(samples: ShortArray,count: Int) {
        if (recognizer.acceptWaveForm(samples,count)) emit(JSONObject(recognizer.result).optString("text"),true)
        else emit(JSONObject(recognizer.partialResult).optString("partial"),false)
    }
    override fun finish() = emit(JSONObject(recognizer.finalResult).optString("text"),true)
    override fun close() { recognizer.close(); model.close() }
}

private fun ShortArray.floats(count: Int) = FloatArray(count) { this[it]/32768f }

private class EnglishSpeech(root: File,terms: Glossary?,live: Boolean,timing: SpeechClock?,emit: CaptionSink) : FieldSpeech {
    private val engine = if (live) Transcriber(listOf(TranscriberOption("vad_max_segment_duration","6")))
        else Transcriber()
    init {
        try {
            engine.loadFromFiles(root.path, JNI.MOONSHINE_MODEL_ARCH_SMALL_STREAMING)
            if (terms != null) engine.setKeyterms(terms.english)
            engine.setUpdateInterval(0.4)
            engine.addListener { event ->
                when (event) {
                    is TranscriptEvent.LineTextChanged -> if (!event.line.isComplete) emit(event.line.text,false)
                    is TranscriptEvent.LineCompleted -> {
                        timing?.end(event.line.startTime,event.line.duration)
                        emit(event.line.text,true)
                    }
                    is TranscriptEvent.Error -> throw IllegalStateException("영어 음성 처리 실패",event.cause)
                }
            }
            engine.start()
        } catch (e: Exception) { engine.close(); throw e }
    }
    override fun accept(samples: ShortArray,count: Int) = engine.addAudio(samples.floats(count),16000)
    override fun finish() = engine.stop()
    override fun close() = engine.close()
}

private class KoreanSpeech(root: File,val emit: CaptionSink) : FieldSpeech {
    private val recognizer = OnlineRecognizer(null,OnlineRecognizerConfig().apply {
        modelConfig.transducer = OnlineTransducerModelConfig(
            encoder = File(root,"encoder.onnx").path, decoder = File(root,"decoder.onnx").path,
            joiner = File(root,"joiner.onnx").path)
        modelConfig.tokens = File(root,"tokens.txt").path
        modelConfig.numThreads = 2
        enableEndpoint = true
        endpointConfig.rule2.minTrailingSilence = 0.8f
    })
    private val stream = recognizer.createStream()
    private fun decode() {
        while (recognizer.isReady(stream)) recognizer.decode(stream)
    }
    override fun accept(samples: ShortArray,count: Int) {
        stream.acceptWaveform(samples.floats(count),16000)
        decode()
        val end = recognizer.isEndpoint(stream)
        emit(recognizer.getResult(stream).text,end)
        if (end) recognizer.reset(stream)
    }
    override fun finish() {
        stream.acceptWaveform(FloatArray(8000),16000)
        stream.inputFinished()
        decode()
        emit(recognizer.getResult(stream).text,true)
    }
    override fun close() { stream.release(); recognizer.release() }
}
