package app.fieldtranslate

import android.content.Context
import android.os.SystemClock
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.nl.translate.Translator
import java.io.File
import java.util.concurrent.Executors

internal fun offlineDir(context: Context) = File(context.filesDir,"offline-v1")

internal fun loadGlossary(context: Context, lecture: Boolean = false): Glossary {
    val common = context.assets.open("technical.tsv").bufferedReader().use { it.readLines() }
    val personal = File(offlineDir(context),"custom/terms.tsv")
    val extra = if (lecture) context.assets.open("lecture.tsv").bufferedReader().use { it.readLines() } else emptyList()
    return Glossary(common + extra + if (personal.isFile) personal.readLines() else emptyList())
}

internal enum class Profile(val title: String,val modern: Boolean,val opus: Boolean,val boost: Boolean,val terms: Boolean) {
    ORIGINAL("기존 · Vosk + ML Kit",false,false,false,false),
    LOUD("기존 + 작은 소리 보정",false,false,true,false),
    SPEECH("새 음성인식 + ML Kit",true,false,false,false),
    TEXT("Vosk + OPUS",false,true,false,false),
    BOTH("새 음성인식 + OPUS",true,true,false,false),
    FIELD("새 음성인식 + OPUS · 소리 보정과 용어집",true,true,true,true),
    LIGHT("새 음성인식 + ML Kit · 소리 보정과 용어집",true,false,true,true),
    LECTURE("강의 · 빠른 자막 + 문장 검토",true,false,true,true),
    STABLE("강의 · 고정 자막",true,false,true,true),
    CONTEXT("강의 · 고정 자막 + 구절 연결",true,false,true,true),
    VOX("강의 · 구절 연결 + VoxNexus INT4",true,false,true,true),
    ADAPTIVE("강의 · 긴 문장 검토 + 구간별 수치 확인",true,false,true,true),
    LIVE("강의 · 실시간 자막 + 멈춰 읽기",true,false,true,true),
    SONIOX("온라인 강의 · Soniox",true,false,true,true),
    OPENAI("온라인 강의 · OpenAI",true,false,true,true),
    SONIOX_TOPIC("온라인 강의 · Soniox 분야별 용어와 짧은 자막",true,false,true,true);

    val online get() = this == SONIOX || this == OPENAI || this == SONIOX_TOPIC
    val provider get() = if (this == OPENAI) "OpenAI" else if (online) "Soniox" else ""
    val lecture get() = this == LECTURE || stable || online
    val stable get() = this == STABLE || contextJoin
    val contextJoin get() = this == CONTEXT || this == VOX || adaptive
    val adaptive get() = this == ADAPTIVE || this == LIVE
    val reviewMs get() = when (this) {
        ADAPTIVE, LIVE -> 1800L
        STABLE, CONTEXT -> 400L
        else -> 3600L
    }

    fun available(context: Context): Boolean {
        val root = offlineDir(context)
        val speech = listOf("zipformer/encoder.onnx","zipformer/decoder.onnx","zipformer/joiner.onnx",
            "zipformer/tokens.txt","moon/frontend.model.ort","moon/frontend.weights.ort","moon/encoder.ort",
            "moon/adapter.ort","moon/cross_kv.ort","moon/decoder_kv.ort","moon/tokenizer.bin","moon/streaming_config.json")
        val translation = listOf("en/","ko/").flatMap { dir ->
            listOf("encoder_model_quantized.onnx","decoder_model_merged_quantized.onnx","tokenizer.json").map { dir+it }
        } + "en/tokenizer_target.json"
        return (!modern || speech.all { File(root,it).length()>0 }) &&
            (!(opus || lecture && this != VOX && !online) || translation.all { File(root,it).length()>0 }) &&
            (this != VOX || voxReady(root))
    }
    companion object {
        fun selected(context: Context): Profile {
            val name = context.getSharedPreferences("offline",0).getString("profile",null)
            return entries.find { it.name == name } ?: ORIGINAL
        }
    }
}

/** One resident OPUS direction. The lecture preview uses its own ML Kit client. */
internal object Translations {
    private val worker = Executors.newSingleThreadExecutor()
    private var loaded: Opus? = null
    private var vox: VoxClient? = null
    private var loadedKorean = false
    @Volatile var fallback = false
    private var dictionary: Glossary? = null
    private fun engine(context: Context, korean: Boolean): Opus {
        vox?.close()
        vox = null
        if (loaded != null && korean != loadedKorean) {
            loaded?.close()
            loaded = null
        }
        return loaded ?: Opus(File(offlineDir(context),if (korean) "ko" else "en"),korean)
            .also { loaded = it; loadedKorean = korean }
    }

    private fun nexus(app: Context): VoxClient {
        loaded?.close()
        loaded = null
        return vox ?: VoxClient(app).also { vox = it }
    }

    fun warmLecture(context: Context, profile: Profile = Profile.LECTURE) {
        val app = context.applicationContext
        worker.execute { runCatching {
            if (profile == Profile.VOX) nexus(app).request("") else engine(app,false)
        } }
    }

    // Never queue the fast caption behind a decoder request.
    fun review(context: Context, text: String, expired: () -> Boolean, done: (String?) -> Unit,
               profile: Profile = Profile.LECTURE) {
        val app = context.applicationContext
        worker.execute {
            val result = try {
                check(!expired())
                if (profile == Profile.VOX) nexus(app).request(text,expired) else {
                    val opus = engine(app,false)
                    translationUnits(text,true).joinToString("\n") {
                        opus.translate(it,expired).also { answer -> check("<unk>" !in answer) }
                    }.takeIf { it.isNotBlank() }
                }
            } catch (_: Exception) { null }
            done(result)
        }
    }
    fun clear() {
        worker.execute {
            vox?.close()
            vox = null
            loaded?.close()
            loaded = null
            fallback = false
        }
    }
    /** Still images only. Share the on-device decoder, yielding to an active lecture. */
    fun photo(context: Context, ml: Translator, source: String, phrase: ProtectedPhrase,
              deadline: Long, preview: ((String) -> Unit)? = null,
              stale: () -> Boolean): Task<CaptionChoice> {
        val app = context.applicationContext
        return Tasks.call(worker) {
            check(!stale())
            val terms = dictionary ?: loadGlossary(app).also { dictionary = it }
            val policy = LectureText(terms)
            policy.direct(source)?.let { return@call CaptionChoice(it,"용어집") }
            fun candidate(input: ProtectedPhrase): CaptionChoice? {
                fun stop() = stale() || ListeningService.active || SystemClock.elapsedRealtime() >= deadline
                val quick = try { input.restore(Tasks.await(ml.translate(input.input))) } catch (_: Exception) { null }
                check(!stale())
                val reviewed = if (stop() || !File(offlineDir(app),"en/tokenizer_target.json").isFile) null
                    else try {
                        if (preview != null && quick != null) {
                            val draft = policy.choose(source,quick,null)
                            if (draft.body.isNotBlank() && draft.warning.isBlank()) preview(draft.body)
                        }
                        val model = engine(app,false)
                        // Cold model loading is charged to the photo budget, not to a sentence.
                        val until = SystemClock.elapsedRealtime()+2600L
                        input.restore(model.translate(input.input) { stop() || SystemClock.elapsedRealtime() >= until })
                    } catch (_: Exception) { null }
                check(!stale())
                return policy.choose(source,quick,reviewed).takeIf { it.body.isNotBlank() }
            }
            candidate(phrase) ?: (if (phrase.names.isNotEmpty()) candidate(ProtectedPhrase(source,emptyList())) else null)
                ?: error("사진 문장 번역 실패")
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
                val engine = engine(app,korean)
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
