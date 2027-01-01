package app.fieldtranslate

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

internal data class InputTurn(
    val id: Long,
    val visit: String,
    val time: LocalDateTime,
    val source: String,
    val translation: String? = null
)

internal val InputTurn.group get() = time.toLocalDate() to visit
internal data class InputGroup(val day: String, val visit: String, val count: Int)
internal val InputTurn.clock get() = time.format(DateTimeFormatter.ofPattern("HH:mm"))

/** Use one editable transcript, keeping each translation directly below its source. */
internal fun List<InputTurn>.transcript(): String {
    require(isNotEmpty() && all { it.translation != null && it.group == first().group })
    return mapIndexed { index, turn ->
        "${index+1}. ${turn.clock}  ${turn.source}\n${turn.translation}"
    }.joinToString("\n\n")
}

/** Main-thread state. Request IDs keep late completions out of the current input field. */
internal class InputBatch {
    private val turns = linkedMapOf<Long,InputTurn>()
    private var nextId = 0L
    private var currentId: Long? = null
    val current: InputTurn? get() = currentId?.let { turns[it] }
    val pending get() = turns.values.count { it.translation == null }
    val completed get() = turns.values.filter { it.translation != null }
    var loaded = false
        private set
    var count = 0
        private set
    private var lastStored: InputTurn? = null
    private var failedTurn: InputTurn? = null
    val failed get() = failedTurn != null
    val canSave get() = current == null && lastStored != null
    val displayed get() = current ?: lastStored ?: failedTurn

    fun unsaved(id: Long) {
        val turn = turns.remove(id) ?: return
        if (currentId == id) failedTurn = turn
    }

    fun initialize(stats: Pair<Long,Int>) {
        nextId = maxOf(stats.first,nextId)
        count = stats.second
        loaded = true
    }

    fun stored(id: Long) {
        val stored = turns.remove(id) ?: return
        if (currentId == id) lastStored = stored
        count++
    }

    fun consumed(ids: Set<Long>) {
        count = (count - ids.size).coerceAtLeast(0)
        if (lastStored?.id in ids) lastStored = null
    }

    fun revised(turn: InputTurn) {
        if (lastStored?.id == turn.id) edited()
    }

    fun edited() { currentId = null; lastStored = null; failedTurn = null }

    fun request(visit: String, phrase: String, at: LocalDateTime): InputTurn? {
        val input = phrase.trim()
        if (input.isBlank()) return null
        if (!failed && displayed?.let { it.source == input && it.visit == visit } == true) return null
        val turn = InputTurn(++nextId,visit,at,input)
        edited()
        currentId = turn.id
        turns[turn.id] = turn
        return turn
    }

    fun finish(id: Long, result: String?): InputTurn? {
        val turn = turns[id] ?: return null
        if (turn.translation != null) return null
        if (result.isNullOrBlank()) {
            discard(setOf(id))
            return null
        }
        return turn.copy(translation=result.trim()).also { turns[id] = it }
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
