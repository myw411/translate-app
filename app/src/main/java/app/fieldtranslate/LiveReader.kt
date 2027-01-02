package app.fieldtranslate

import android.graphics.Canvas
import android.text.StaticLayout
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

internal class LiveReader(private val ui: Ui, parent: LinearLayout) {
    private var feed: LiveFeed? = null
    private var pacer = LivePacer()
    private var received = 0L
    private var expanded = false
    private val column = ui.column(parent).apply { layoutParams = ui.stretch() }
    private val entries = mutableListOf<String>()
    private val adapter = object : BaseAdapter() {
        override fun getCount() = entries.size
        override fun getItem(position: Int) = entries[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView as? TextView ?: TextView(ui.ctx).apply {
                typeface = ui.normal
                textSize = 16f
                setTextColor(Ink.dark)
                setLineSpacing(ui.dp(2).toFloat(),1f)
                setPadding(ui.dp(7),ui.dp(6),ui.dp(7),ui.dp(6))
            }
            v.text = getItem(position)
            return v
        }
    }
    private val history = ListView(ui.ctx).apply {
        isStackFromBottom = true
        adapter = this@LiveReader.adapter
        column.addView(this,ui.stretch())
        setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, state: Int) {
                if (state == AbsListView.OnScrollListener.SCROLL_STATE_TOUCH_SCROLL) pause()
            }
            override fun onScroll(view: AbsListView?, first: Int, count: Int, total: Int) = Unit
        })
    }
    private val status = ui.label(column,"",13,true,Ink.blue).apply {
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val latest = object : androidx.appcompat.widget.AppCompatTextView(ui.ctx) {
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (hasWindowFocus() && isShown) pacer.current?.let { feed?.drawn(it,monotonicMs()) }
        }
    }.apply {
        typeface = ui.bold
        textSize = 19f
        minLines = 2
        gravity = Gravity.CENTER_VERTICAL
        background = ui.box(Ink.pale)
        setTextColor(Ink.dark)
        setPadding(ui.dp(10),ui.dp(6),ui.dp(10),ui.dp(6))
        setOnClickListener { if (pacer.paused) resume() else pause() }
        column.addView(this,LinearLayout.LayoutParams(-1,-2))
    }
    private val draft = ui.label(column,"",13,false,Ink.soft).apply {
        visibility=View.GONE
        maxLines=1
        ellipsize=android.text.TextUtils.TruncateAt.END
    }
    private val actions = ui.row(column)
    private val freeze = ui.button(actions,"자막 멈춤") {
        if (pacer.paused) resume() else pause()
    }
    private val detail = ui.button(actions,"원문 보기") {
        expanded = !expanded
        updateHistory()
        controls()
    }

    private fun pause() {
        if (pacer.current == null || pacer.paused) return
        pacer.pause()
        controls()
    }

    private fun resume() {
        pacer.resume()
        render()
        scrollToEnd()
    }

    fun hide() { feed?.hide() }

    private fun controls() {
        val p = pacer.current
        val provisional=feed?.draft.orEmpty()
        val showDraft=provisional.isNotBlank() && !pacer.paused && ListeningService.active &&
            (feed?.last ?: 0L)==(p?.line?.id ?: 0L) && (p==null || p.index==p.total)
        val label=if (showDraft) "번역 중 · $provisional" else ""
        if (draft.text != label) draft.text=label
        draft.visibility=if (showDraft) View.VISIBLE else View.GONE
        val unread = (feed?.last ?: 0)-(p?.line?.id ?: 0)
        val pauseLabel = when {
            !pacer.paused -> "자막 멈춤"
            unread > 0 -> "실시간 복귀 +$unread"
            else -> "실시간 복귀"
        }
        if (freeze.text != pauseLabel) freeze.text = pauseLabel
        val details = if (expanded) "원문 접기" else "원문 보기"
        if (detail.text != details) detail.text = details
        freeze.isEnabled = p != null
        detail.isEnabled = p != null
        val warning = p?.line?.text?.warning.orEmpty()
        val hint = feed?.problem ?: when {
            pacer.paused && ListeningService.active -> "자막 멈춤 · 듣기와 기록은 계속됩니다"
            pacer.paused -> "자막 멈춤 · 이전 자막은 위에서 확인하세요"
            feed?.overloaded == true -> "음성 처리 지연 · 일부 소리가 빠질 수 있어요"
            warning.isNotBlank() -> warning
            pacer.skipped > 0 -> "최신 자막 복귀 · 앞 자막 ${pacer.skipped}개는 위에 있습니다"
            p == null -> "자막을 누르면 멈춰 읽을 수 있어요"
            else -> (if (ListeningService.active) "실시간" else "마지막 자막") +
                (if (p.total > 1) "  ${p.index}/${p.total}" else "") + "  ·  위로 쓸어 이전 자막 보기"
        }
        if (status.text != hint) {
            status.text = hint
            status.setTextColor(if (warning.isBlank() && feed?.problem == null) Ink.blue else Ink.red)
        }
    }

    private fun scrollToEnd() {
        if (entries.isNotEmpty()) history.setSelection(entries.lastIndex)
    }

    private fun updateHistory() {
        entries.clear()
        fun Page.original() = listOf(line.text.warning,line.source,line.text.hints)
            .filter { it.isNotBlank() }.joinToString("\n")
        for (p in pacer.history) {
            if (p.index == 1 && expanded) entries.add(p.original())
            entries.add(if (!expanded && p.line.text.warning.isNotBlank() && p.index == 1)
                p.line.text.warning + "\n" + p.body else p.body)
        }
        pacer.current?.let {
            if (expanded || it.line.text.warning.isNotBlank()) entries.add(it.original())
        }
        adapter.notifyDataSetChanged()
        scrollToEnd()
    }

    // Measure with the same font, padding and break strategy as the final TextView.
    private fun pages(text: String, width: Int): List<String> {
        val layout = StaticLayout.Builder.obtain(text,0,text.length,latest.paint,width)
            .setBreakStrategy(latest.breakStrategy).setHyphenationFrequency(latest.hyphenationFrequency).build()
        return (0 until layout.lineCount step 2).map { i ->
            text.substring(layout.getLineStart(i),layout.getLineEnd(minOf(i+1,layout.lineCount-1))).trim()
        }.filter { it.isNotBlank() }.ifEmpty { listOf(text) }
    }

    fun render() {
        val source = ListeningService.liveFeed
        if (source !== feed) {
            hide()
            feed = source
            received = 0L
            pacer = LivePacer()
            updateHistory()
        }
        if (pacer.current == null) {
            val prompt = if (source == null && !ListeningService.active && !ListeningService.caption.startsWith("듣기 중단"))
                "듣기 시작을 누르면 번역이 표시됩니다." else ListeningService.caption
            if (latest.text != prompt) latest.text = prompt
        }
        val width = latest.width-latest.paddingLeft-latest.paddingRight
        if (source != null && !pacer.paused && width > 0) {
            if (source.last > received) {
                for (line in source.after(received)) {
                    val message=line.text.body.ifBlank { line.source }
                    val chunks=if (line.decision.startsWith("TOPIC_")) captionClauses(message) else listOf(message)
                    pacer.add(line,chunks.flatMap { pages(it,width) })
                    received = line.id
                }
            }
            if (pacer.advance(monotonicMs(),source::skipped)) {
                latest.text = pacer.current!!.body
                updateHistory()
            }
        }
        controls()
    }
}
