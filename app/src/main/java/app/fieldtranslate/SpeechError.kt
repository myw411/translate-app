package app.fieldtranslate

/** Levenshtein error rate in percent. Insertions can make the result exceed 100. */
internal fun speechError(reference: String, hypothesis: String, korean: Boolean): Int {
    fun units(text: String) = if (korean) Regex("[가-힣0-9a-z]").findAll(text.lowercase()).map { it.value }.toList()
        else Regex("[a-z0-9]+").findAll(text.lowercase()).map { it.value }.toList()
    val ref = units(reference)
    val got = units(hypothesis)
    require(ref.isNotEmpty())
    var cost = IntArray(got.size+1) { it }
    for (i in ref.indices) {
        val next = IntArray(got.size+1)
        next[0] = i+1
        for (j in got.indices) next[j+1] = minOf(next[j]+1,cost[j+1]+1,cost[j]+if (ref[i]==got[j]) 0 else 1)
        cost = next
    }
    return (cost.last()*100 + ref.size/2)/ref.size
}
