package app.fieldtranslate

import java.time.LocalDateTime

internal data class InputTurn(
    val id: Long,
    val visit: String,
    val time: LocalDateTime,
    val source: String,
    val translation: String? = null
)

/** Main-thread state. Request IDs keep late completions out of the current input field. */
internal class InputBatch {
    private val turns = linkedMapOf<Long,InputTurn>()
    private var nextId = 0L
    private var currentId: Long? = null
    val current: InputTurn? get() = currentId?.let { turns[it] }
    val pending get() = turns.values.count { it.translation == null }
    val completed get() = turns.values.filter { it.translation != null }

    fun edited() { currentId = null }

    fun request(visit: String, phrase: String, at: LocalDateTime): InputTurn? {
        val input = phrase.trim()
        if (input.isBlank()) return null
        if (current?.let { it.source == input && it.visit == visit } == true) return null
        val turn = InputTurn(++nextId,visit,at,input)
        currentId = turn.id
        turns[turn.id] = turn
        return turn
    }

    fun finish(id: Long, result: String?) {
        val turn = turns[id] ?: return
        if (turn.translation != null) return
        if (result.isNullOrBlank()) {
            discard(setOf(id))
        } else turns[id] = turn.copy(translation=result.trim())
    }

    fun discard(ids: Set<Long>) {
        for (id in ids) turns.remove(id)
        if (currentId in ids) edited()
    }

    fun clear() {
        turns.clear()
        edited()
    }
}
