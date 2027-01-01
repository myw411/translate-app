package app.fieldtranslate

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.translate.Translator
import java.io.File
import java.util.concurrent.Executors

internal fun offlineDir(context: Context) = File(context.filesDir,"offline-v1")

internal fun loadGlossary(context: Context): Glossary {
    val common = context.assets.open("technical.tsv").bufferedReader().use { it.readLines() }
    val personal = File(offlineDir(context),"custom/terms.tsv")
    return Glossary(common + if (personal.isFile) personal.readLines() else emptyList())
}

internal enum class Profile(val title: String,val modern: Boolean,val opus: Boolean,val boost: Boolean,val terms: Boolean) {
    ORIGINAL("기존 · Vosk + ML Kit",false,false,false,false),
    LOUD("기존 + 작은 소리 보정",false,false,true,false),
    SPEECH("새 음성인식 + ML Kit",true,false,false,false),
    TEXT("Vosk + OPUS",false,true,false,false),
    BOTH("새 음성인식 + OPUS",true,true,false,false),
    FIELD("새 음성인식 + OPUS · 소리 보정과 용어집",true,true,true,true),
    LIGHT("새 음성인식 + ML Kit · 소리 보정과 용어집",true,false,true,true);

    fun available(context: Context): Boolean {
        val root = offlineDir(context)
        val speech = listOf("zipformer/encoder.onnx","zipformer/decoder.onnx","zipformer/joiner.onnx",
            "zipformer/tokens.txt","moon/frontend.model.ort","moon/frontend.weights.ort","moon/encoder.ort",
            "moon/adapter.ort","moon/cross_kv.ort","moon/decoder_kv.ort","moon/tokenizer.bin","moon/streaming_config.json")
        val translation = listOf("en/","ko/").flatMap { dir ->
            listOf("encoder_model_quantized.onnx","decoder_model_merged_quantized.onnx","tokenizer.json").map { dir+it }
        } + "en/tokenizer_target.json"
        return (!modern || speech.all { File(root,it).length()>0 }) &&
            (!opus || translation.all { File(root,it).length()>0 })
    }
    companion object {
        fun selected(context: Context): Profile {
            val name = context.getSharedPreferences("offline",0).getString("profile",null)
            return entries.find { it.name == name } ?: ORIGINAL
        }
    }
}

/** One queue and one resident direction, shared by live captions, photo and typed input. */
internal object Translations {
    private val worker = Executors.newSingleThreadExecutor()
    private var loaded: Opus? = null
    private var loadedKorean = false
    @Volatile var fallback = false
    private var dictionary: Glossary? = null
    fun clear() {
        worker.execute {
            loaded?.close()
            loaded = null
            fallback = false
        }
    }
    fun translate(context: Context, ml: Translator, korean: Boolean, value: String,
                  profile: Profile = Profile.selected(context)): Task<String> {
        if (!profile.opus && !profile.terms) return ml.translate(value)
        val app = context.applicationContext
        return Tasks.call(worker) {
            val terms = if (profile.terms) dictionary ?: loadGlossary(app).also { dictionary = it } else null
            val exact = terms?.exact(value,korean)
            if (exact != null) return@call exact
            val result = if (!profile.opus) Tasks.await(ml.translate(value)) else try {
                if (loaded != null && korean != loadedKorean) {
                    loaded?.close()
                    loaded = null
                }
                val engine = loaded ?: Opus(File(offlineDir(app),if (korean) "ko" else "en"),korean)
                    .also { loaded = it; loadedKorean = korean }
                translationUnits(value,true).joinToString("\n") {
                    engine.translate(it).also { answer -> check("<unk>" !in answer) }
                }
            } catch (_: Exception) {
                fallback = true
                Tasks.await(ml.translate(value))
            }
            val hint = terms?.hint(value,result,korean).orEmpty()
            if (hint.isBlank()) result else "$result\n용어 · $hint"
        }
    }
}
