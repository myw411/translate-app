package app.fieldtranslate

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer

/** One translation direction, one active request. Share encoder key/value tensors across decoder steps. */
internal class Opus(private val root: File, private val korean: Boolean) : Closeable {
    private val env = OrtEnvironment.getEnvironment()
    private val start = if (korean) 65000 else 32000
    private val eos = if (korean) 0 else 2
    private val heads = if (korean) 8L else 16L
    private val source: Unigram
    private val target: List<String>
    private val encoder: OrtSession
    private val decoder: OrtSession

    private fun readVocabulary(name: String): List<Pair<String,Double>> {
        val vocab = JSONObject(File(root,name).readText()).getJSONObject("model").getJSONArray("vocab")
        return List(vocab.length()) {
            val row = vocab.getJSONArray(it)
            row.getString(0) to row.getDouble(1)
        }
    }

    init {
        val src = readVocabulary("tokenizer.json")
        source = Unigram(src,if (korean) 1 else 0,eos)
        target = (if (korean) src else readVocabulary("tokenizer_target.json")).map { it.first }
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            options.setInterOpNumThreads(1)
            options.setSessionLogLevel(ai.onnxruntime.OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR)
            options.addConfigEntry("session.intra_op.allow_spinning","0")
            encoder = env.createSession(File(root,"encoder_model_quantized.onnx").path,options)
            decoder = try { env.createSession(File(root,"decoder_model_merged_quantized.onnx").path,options) }
                catch (e: Exception) { encoder.close(); throw e }
        }
    }

    fun translate(text: String, expired: () -> Boolean = { false }): String {
        check(!expired())
        val ids = source.encode(text)
        require(ids.size in 2..512) { "문장을 나누어 주세요." }
        OnnxTensor.createTensor(env,arrayOf(ids)).use { input ->
            OnnxTensor.createTensor(env,arrayOf(LongArray(ids.size) { 1L })).use { mask ->
                encoder.run(mapOf("input_ids" to input,"attention_mask" to mask)).use { encoded ->
                    return decode(encoded[0] as OnnxTensor,mask,minOf(192,ids.size*3+12),expired)
                }
            }
        }
    }

    private fun decode(hidden: OnnxTensor,mask: OnnxTensor,limit: Int,expired: () -> Boolean): String {
        val feeds = mutableMapOf("encoder_hidden_states" to hidden,"encoder_attention_mask" to mask)
        val names = decoder.inputNames.filter { it.startsWith("past_key_values.") }
        val generated = StringBuilder()
        val history = mutableListOf<Int>()
        var first: OrtSession.Result? = null
        var last: OrtSession.Result? = null
        val empty = OnnxTensor.createTensor(env,FloatBuffer.allocate(0),longArrayOf(1,heads,0,64))
        try {
            var token = start
            for (step in 0 until limit) {
                check(!expired()) { "문장 검토 시간 초과" }
                for (name in names) {
                    val owner = if (".encoder." in name) first else last
                    feeds[name] = if (owner == null) empty else
                        owner.get(name.replace("past_key_values.","present.")).get() as OnnxTensor
                }
                val next = OnnxTensor.createTensor(env,arrayOf(longArrayOf(token.toLong()))).use { input ->
                    OnnxTensor.createTensor(env,booleanArrayOf(step>0)).use { branch ->
                        feeds["input_ids"] = input
                        feeds["use_cache_branch"] = branch
                        decoder.run(feeds)
                    }
                }
                if (first == null) first = next
                if (last !== first) last?.close()
                last = next
                val logits = (next.get("logits").get() as OnnxTensor).floatBuffer
                var best = Float.NEGATIVE_INFINITY
                for (i in 0 until logits.remaining()) {
                    val score = logits[i]
                    if (i != start && score > best) { best = score; token = i }
                }
                if (token == eos) {
                    val result = generated.toString().replace('▁',' ').trim()
                    check(result.isNotBlank()) { "빈 번역" }
                    return result
                }
                history.add(token)
                if (history.size >= 12 && history.takeLast(12).chunked(4).distinct().size == 1)
                    error("반복 번역")
                generated.append(target[token])
            }
            error("문장 길이 제한")
        } finally {
            if (last !== first) last?.close()
            first?.close()
            empty.close()
        }
    }
    override fun close() { decoder.close(); encoder.close() }
}
