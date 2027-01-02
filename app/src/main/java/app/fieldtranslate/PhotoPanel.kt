package app.fieldtranslate

import android.view.View
import android.widget.LinearLayout

/** Shared by the expanded camera result and saved photos. */
internal fun Ui.photoPanel(panel: LinearLayout, photo: PhotoReading) {
    fun selectable(value: String, size: Int = 17, strong: Boolean = false) =
        label(panel,value,size,strong).apply {
            setLineSpacing(dp(5).toFloat(),1f)
            setTextIsSelectable(true)
        }
    fun more(title: String, value: String) {
        if (value.isBlank()) return
        val action = button(panel,ctx.getString(R.string.expand_section,title)) {}
        val content = selectable(value,16).apply { visibility = View.GONE }
        action.setOnClickListener {
            val open = content.visibility != View.VISIBLE
            content.visibility = if (open) View.VISIBLE else View.GONE
            action.text = ctx.getString(if (open) R.string.collapse_section else R.string.expand_section,title)
        }
    }
    gap(panel,8)
    label(panel,"번역",14,true,Ink.blue)
    if (photo.title.isNotBlank()) {
        selectable(photo.title,21,true)
        gap(panel,6)
    }
    if (photo.body.isNotBlank()) selectable(photo.body)
    else if (photo.title.isEmpty()) label(panel,"저장된 번역이 없습니다.",15,false,Ink.soft)
    if (photo.terms.isNotEmpty()) {
        gap(panel,10)
        label(panel,"관련 용어",14,true,Ink.blue)
        selectable(photo.terms.joinToString("\n"),15)
    }
    gap(panel)
    if (photo.corrected) label(panel,"문맥에 따라 영문 약어를 보정했습니다. 원문에서 확인하세요.",14,false,Ink.soft)
    more("인식 원문",photo.original)
    more("주변 글자",photo.extra)
    more("전체 번역",photo.full)
}
