package app.fieldtranslate

import java.text.Normalizer

/** Viterbi segmentation of Marian SentencePiece Unigram vocabularies. */
internal class Unigram(pieces: List<Pair<String,Double>>, private val unk: Int, private val eos: Int) {
    private val lexicon = HashMap<String,Pair<Int,Double>>()
    private var max = 1
    init {
        pieces.forEachIndexed { i,(token,score) ->
            if (score < 0 && score > -99) {
                lexicon[token] = i to score
                max = maxOf(max,token.length)
            }
        }
    }

    fun encode(raw: String): LongArray {
        val ids = mutableListOf<Long>()
        val normalized = Normalizer.normalize(raw,Normalizer.Form.NFKC).trim()
        for (word in normalized.split(Regex("\\s+"))) {
            val s = "▁$word"
            val best = DoubleArray(s.length+1) { Double.NEGATIVE_INFINITY }
            val before = IntArray(best.size)
            val code = IntArray(best.size)
            best[0] = 0.0
            for (i in s.indices) {
                if (!best[i].isFinite()) continue
                val next = i + Character.charCount(s.codePointAt(i))
                for (j in next..minOf(s.length,i+max)) {
                    val entry = lexicon[s.substring(i,j)]
                    if (entry == null && j != next) continue
                    val candidate = best[i]+(entry?.second ?: -30.0)
                    if (best[j] < candidate) {
                        best[j] = candidate
                        code[j] = entry?.first ?: unk
                        before[j] = i
                    }
                }
            }
            val part = mutableListOf<Int>()
            var end = s.length
            while (end > 0) {
                if (code[end] != unk || part.lastOrNull() != unk) part += code[end]
                end = before[end]
            }
            for (id in part.asReversed()) ids += id.toLong()
        }
        ids += eos.toLong()
        return ids.toLongArray()
    }
}
