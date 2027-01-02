package app.fieldtranslate

internal data class Page(val line: LectureLine, val index: Int, val total: Int, val body: String)
internal data class DisplayEvent(val line: Long, val page: Int, val total: Int,
                                val wait: Long, val dwell: Long) {
    fun encoded() = "$page/$total,$wait,$dwell;"
}

/** One bounded reader per lecture. The journal, not this buffer, is the full transcript. */
internal class LiveFeed(private var record: ((DisplayEvent) -> Unit)?) {
    private val recent = ArrayDeque<LectureLine>()
    @Volatile var last = 0L
        private set
    @Volatile var overloaded = false
    @Volatile var problem: String? = null
    private var visible: Page? = null
    private var first = 0L
    private var lastPage = 0L to 0

    @Synchronized fun append(line: LectureLine) {
        if (line.id <= last) return
        recent.addLast(line)
        if (recent.size > 120) recent.removeFirst()
        last = line.id
    }

    @Synchronized fun after(id: Long) = recent.filter { it.id > id }

    // Only the first uninterrupted foreground display is timed. Re-reading is not a new delivery.
    @Synchronized fun drawn(page: Page, now: Long) {
        if (page.line.id < lastPage.first ||
            (page.line.id == lastPage.first && page.index <= lastPage.second)) return
        hide(now)
        lastPage = page.line.id to page.index
        first = now
        visible = page
    }

    @Synchronized fun hide(now: Long = monotonicMs()) {
        val p = visible ?: return
        visible = null
        record?.invoke(DisplayEvent(p.line.id,p.index,p.total,first-p.line.readyAt,now-first))
    }

    @Synchronized fun skipped(p: Page) {
        if (p.line.id > lastPage.first || p.line.id == lastPage.first && p.index > lastPage.second)
            record?.invoke(DisplayEvent(p.line.id,p.index,p.total,-1,-1))
    }

    @Synchronized fun finish() {
        hide()
        record = null
    }
}

/** Pacing only changes the reading window. It never stalls acquisition, translation or storage. */
internal class LivePacer {
    private val pending = ArrayDeque<Page>()
    val history = ArrayDeque<Page>()
    var current: Page? = null
        private set
    private var since = 0L
    var skipped = 0
        private set
    private var jump = false
    var paused = false
        private set

    fun pause() { paused = true }
    fun resume() { paused = false; jump = true }

    fun add(line: LectureLine, chunks: List<String>) {
        chunks.forEachIndexed { i,body -> pending.addLast(Page(line,i+1,chunks.size,body)) }
    }

    private fun remember(p: Page) {
        history.addLast(p)
        if (history.size > 160) history.removeFirst()
    }

    fun advance(now: Long, skip: (Page) -> Unit): Boolean {
        if (paused) return false
        val forced = jump
        jump = false
        val first = pending.firstOrNull() ?: return false
        val lag = now-first.line.readyAt
        val hold = when {
            lag >= 2000 -> 650L
            pending.size >= 3 -> 1000L
            else -> ((current?.body?.length ?: 0)*68L+600).coerceIn(1200L,2300L)
        }
        val catchUp = forced || lag >= 4000
        if (current != null && !catchUp && now-since < hold) return false
        current?.let { remember(it) }
        skipped = 0
        if (catchUp) while (pending.size > 1) {
            val page = pending.removeFirst()
            skip(page)
            remember(page)
            skipped++
        }
        current = pending.removeFirst()
        since = now
        return true
    }
}
