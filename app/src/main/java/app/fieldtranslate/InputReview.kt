package app.fieldtranslate

import android.app.AlertDialog
import android.widget.ArrayAdapter
import android.widget.ListView
import androidx.activity.ComponentActivity

/** The review dialog works on a snapshot. Late translations remain in the batch. */
internal class InputReview(
    private val activity: ComponentActivity,
    private val batch: InputBatch,
    private val records: RecordPages,
    private val changed: () -> Unit
) : Ui(activity) {
    fun open() {
        records.inputGroups { visits ->
            when (visits.size) {
                0 -> toast("번역을 완료하면 여기에 모입니다.")
                1 -> records.inputTurns(visits.first(),::select)
                else -> {
                    val labels = visits.map { "${it.day}  ·  ${it.visit}  (${it.count})" }
                    AlertDialog.Builder(activity).setTitle("모아 저장할 방문 선택")
                        .setItems(labels.toTypedArray()) { _,i -> records.inputTurns(visits[i],::select) }
                        .setNegativeButton("닫기",null).show()
                }
            }
        }
    }

    private fun select(turns: List<InputTurn>) {
        if (turns.isEmpty()) return toast("이 방문에 남은 문장이 없습니다.")
        val list = ListView(ctx).apply {
            choiceMode = ListView.CHOICE_MODE_MULTIPLE
            adapter = ArrayAdapter(ctx,android.R.layout.simple_list_item_multiple_choice,turns.map {
                it.clock + "   " + it.source.preview(110) + "\n" + requireNotNull(it.translation).preview(110)
            })
        }
        val panel = column().apply { setPadding(dp(16),0,dp(16),0) }
        label(panel,"선택한 문장만 기록 한 건으로 옮깁니다. 나머지는 이 기기에 남습니다.",14,false,Ink.soft)
        val controls = row(panel)
        val toggle = button(controls,"선택 해제",compact=true) {}
        val edit = button(controls,"수정",compact=true) {}
        val drop = button(controls,"지우기",compact=true,danger=true) {}
        val height = minOf(dp(320),ctx.resources.displayMetrics.heightPixels * 2 / 5)
        panel.addView(list,android.widget.LinearLayout.LayoutParams(-1,height))
        val dialog = AlertDialog.Builder(activity).setTitle(turns.first().visit)
            .setView(panel).setNegativeButton("닫기",null)
            .setPositiveButton("모아 저장",null).show()
        val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        fun refresh() {
            val count = list.checkedItemCount
            save.text = ctx.getString(R.string.save_sentences,count)
            save.isEnabled = count != 0
            edit.isEnabled = count == 1
            drop.isEnabled = count != 0
            toggle.text = if (count == turns.size) "선택 해제" else "전체 선택"
        }
        fun selected() = turns.filterIndexed { index,_ -> list.isItemChecked(index) }
        fun remove(items: List<InputTurn>) {
            batch.consumed(items.map { it.id }.toSet())
            changed()
        }
        toggle.setOnClickListener {
            val all = list.checkedItemCount != turns.size
            turns.indices.forEach { i -> list.setItemChecked(i,all) }
            refresh()
        }
        list.setOnItemClickListener { _,_,_,_ -> refresh() }
        edit.setOnClickListener {
            val item = selected().singleOrNull() ?: return@setOnClickListener
            val form = column().apply { setPadding(dp(18),0,dp(18),0) }
            label(form,"한국어",14,true)
            val source = field(form,"한국어",item.source)
            label(form,"영어",14,true)
            val result = field(form,"영어",requireNotNull(item.translation))
            val editor = AlertDialog.Builder(activity).setTitle("문장 수정")
                .setView(android.widget.ScrollView(ctx).apply { addView(form) })
                .setNegativeButton("취소",null).setPositiveButton("수정 저장",null).show()
            val confirm = editor.getButton(AlertDialog.BUTTON_POSITIVE)
            confirm.setOnClickListener {
                if (source.text.isBlank() || result.text.isBlank()) {
                    toast("원문과 번역문을 모두 입력하세요.")
                } else {
                    val revised = item.copy(source=source.text.toString().trim(), translation=result.text.toString().trim())
                    editor.dismiss()
                    dialog.dismiss()
                    records.reviseInput(revised) {
                        batch.revised(revised)
                        changed()
                        open()
                    }
                }
            }
        }
        drop.setOnClickListener {
            val items = selected()
            AlertDialog.Builder(activity).setTitle("문장 모음에서 지울까요?")
                .setMessage("선택한 ${items.size}문장은 복구할 수 없습니다. 이미 저장한 기록은 유지됩니다.")
                .setNegativeButton("취소",null)
                .setPositiveButton("지우기") { _,_ ->
                    records.discardInputs(items.map { it.id }.toSet()) { remove(items) }
                    dialog.dismiss()
                }.show()
        }
        save.setOnClickListener {
            val items = selected()
            if (items.isEmpty()) return@setOnClickListener
            dialog.dismiss()
            records.createInput(items) { remove(items) }
        }
        refresh()
    }
}
