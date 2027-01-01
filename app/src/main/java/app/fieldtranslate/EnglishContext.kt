package app.fieldtranslate

/** Only repair boundaries created by endpoint detection. Never rewrite the archived English. */
internal object EnglishContext {
    private val openEnd = Regex("""(?i)\b(a|an|the|our|your|their|to|of|for|with|from|into|by|because|although|if|when|which|who|that|and|but|or|is|are|was|were|can|could|will|would|should|not|doesn't|don't|can't|cannot|has been|have been|who have had|more than|less than)$""")
    private val subject = Regex("""(?i)^(?:as |for |the |our |a |an |these |those )[\w-]+(?: [\w-]+){0,2}$""")
    private val nextPredicate = Regex("""(?i)^(?:which|that|who|is|are|was|were|has|have|can|could|will|would|does|do|uses?|supports?|requires?|detects?|provides?)\b""")
    private val amount = Regex("""(?i)\b(?:\d+(?:[.]\d+)?|one|two|three|four|five|six|seven|eight|nine|ten|fifteen|twenty|fifty|hundred|thousand|million)$""")
    private val unit = Regex("""(?i)^(?:%|(?:percent|degrees?|years?|hours?|milliseconds?|seconds?|centimeters?|meters?|kilograms?|dollars?|cm|ms|kg|mm|hz)\b)""")
    private val boundary = Regex("""(?i)^(?:yes|no|okay|thanks|thank you|well|why|what|how|where|when|[A-Z]+:)\b""")
    private fun stem(s: String) = s.trimEnd().removeSuffix(".").trimEnd()
    private val filler = Regex("""(?i)\b(?:uh+|um+|ah+|erm+|you know|okay|yeah|sure|well|right|totally)\b""")
    fun holdBriefly(s: String): Boolean {
        val text = s.trimEnd()
        if (text.length >= 210 || text.endsWith('?') || text.endsWith('!')) return false
        if (text.isEmpty() || text.replace(filler,"").all { it.isWhitespace() || it in ",." }) return false
        return !text.endsWith('.') || text.endsWith("...") || hold(text)
    }
    fun hold(s: String): Boolean {
        if (s.length >= 210 || !s.endsWith('.') || s.endsWith("...")) return false
        val left = stem(s)
        return openEnd.containsMatchIn(left) || amount.containsMatchIn(left) || subject.matches(left)
    }
    fun joins(s: String, next: String): Boolean {
        if (s.length + next.length + 1 > 210 || s.endsWith('?') || s.endsWith('!')) return false
        if (!s.endsWith('.') || s.endsWith("...")) return !boundary.containsMatchIn(next)
        if (!hold(s) || boundary.containsMatchIn(next) || next.endsWith('?')) return false
        val left = stem(s)
        return when {
            amount.containsMatchIn(left) -> unit.containsMatchIn(next)
            openEnd.containsMatchIn(left) -> true
            else -> nextPredicate.containsMatchIn(next)
        }
    }
    fun combine(left: String, next: String): String {
        val lower = next.substringBefore(' ').trimEnd('.',',','?','!')
        val rest = if (lower.length > 1 && lower.drop(1).all { it.isLowerCase() } &&
            (nextPredicate.containsMatchIn(next) || unit.containsMatchIn(next) ||
             lower.lowercase() in setOf("the","a","an","great","our","their","this","that","these","those")))
            next.replaceFirstChar { it.lowercase() } else next
        return stem(left) + " " + rest
    }
}
