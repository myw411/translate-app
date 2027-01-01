package app.fieldtranslate

import android.app.AlertDialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.time.LocalDate
import java.util.concurrent.Executors

/** Journal reads, writes and export run outside the camera and microphone workers. */
internal class RecordPages(private val activity: ComponentActivity, private val body: LinearLayout) {
    private val font = activity.resources.getFont(R.font.pretendard)
    private val worker = Executors.newSingleThreadExecutor()
    private val journal = Journal(activity)
    private var version = 0
    private var pending: ExportRequest? = null
    private var day = LocalDate.now()
    private var rows = emptyList<Entry>()
    private var back: (() -> Unit)? = null

    private val chooser = activity.activityResultRegistry.register(
        "journal-export", activity, ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val request = pending
        pending = null
        val uri = result.data?.data
        if (result.resultCode != android.app.Activity.RESULT_OK || uri == null) return@register
        if (request == null) {
            toast("저장할 기록을 다시 선택해 주세요.")
            return@register
        }
        toast("선택한 자료를 저장하는 중입니다.")
        work({
            val selected = if (request.kind == ExportKind.PREVIOUS) emptyList() else {
                request.selectFrom(journal.read(LocalDate.parse(request.day)))
            }
            requireNotNull(activity.contentResolver.openOutputStream(uri, "w")).use { output ->
                when (request.kind) {
                    ExportKind.TEXT -> output.bufferedWriter(Charsets.UTF_8).also { writeTextReport(it, selected) }.flush()
                    ExportKind.PREVIOUS -> output.bufferedWriter(Charsets.UTF_8).also(journal::writePreviousDrafts).flush()
                    ExportKind.PHOTO -> output.write(journal.photo(selected.single().id))
                    ExportKind.PDF -> {
                        val content = sequence<Pair<String, ByteArray?>> {
                            yield(report(selected) to null)
                            for (entry in selected) {
                                yield(entry.description() to if (entry.hasPhoto) journal.photo(entry.id) else null)
                            }
                        }
                        writeReport(output, "CES · ${request.day}", content, font)
                    }
                }
            }
        }, "파일을 저장하지 못했습니다. 저장 위치와 남은 용량을 확인하세요.") {
            toast("저장 완료 · ${request.filename}")
        }
    }

    fun saveState(state: Bundle) {
        pending?.let {
            state.putString("format", it.kind.name)
            state.putString("day", it.day)
            state.putLongArray("ids", it.ids)
        }
    }

    fun restore(state: Bundle?) {
        val kind = state?.getString("format") ?: return
        val date = state.getString("day") ?: return
        pending = ExportRequest(ExportKind.valueOf(kind), date, state.getLongArray("ids") ?: return)
    }

    private fun export(kind: ExportKind, selected: List<Entry>) {
        if (pending != null) return
        if (selected.isEmpty() && kind != ExportKind.PREVIOUS) {
            toast("저장할 항목을 선택해 주세요.")
            return
        }
        val request = ExportRequest(kind, day.toString(), selected.map { it.id }.toLongArray())
        pending = request
        try {
            chooser.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = kind.mime
                putExtra(Intent.EXTRA_TITLE, request.filename)
            })
        } catch (e: android.content.ActivityNotFoundException) {
            pending = null
            toast("파일 저장 앱을 찾을 수 없습니다.")
        }
    }

    private fun <T> work(task: () -> T, error: String, done: (T) -> Unit) {
        worker.execute {
            val result = runCatching(task)
            activity.runOnUiThread {
                if (!activity.isDestroyed) result.fold(done) { toast(error) }
            }
        }
    }

    private fun toast(message: String) = Toast.makeText(activity,message,Toast.LENGTH_LONG).show()
    private fun dp(n: Int) = (n * activity.resources.displayMetrics.density).toInt()

    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(activity).also { body.addView(it) }
    private fun text(parent: LinearLayout, value: String, size: Int = 16) = TextView(activity).apply {
        typeface = font
        textSize = size.toFloat()
        text = value
        setPadding(dp(5),dp(6),dp(5),dp(6))
        parent.addView(this)
    }
    private fun button(parent: LinearLayout, value: String, click: () -> Unit) = Button(activity).apply {
        typeface = font
        text = value
        textSize = 14f
        isAllCaps = false
        setOnClickListener { click() }
        parent.addView(this, LinearLayout.LayoutParams(0,-2,1f))
    }

    private fun field(parent: LinearLayout, name: String, initial: String) = EditText(activity).apply {
        hint = name
        typeface = font
        textSize = 16f
        setText(initial)
        isSaveEnabled = false
        parent.addView(this)
    }

    fun edit(title: String, preview: String, initial: Tags = Tags(), memoRequired: Boolean = false,
             save: (Tags) -> Unit) {
        val panel = column().apply { setPadding(dp(16),0,dp(16),0) }
        if (preview.isNotBlank()) text(panel,preview.preview(280))
        val company = field(panel,"기업명 (선택)",initial.company)
        val note = field(panel,"개인 메모 · 관찰한 점, 확인할 내용",initial.note)
        fun mark(name: String, checked: Boolean) = CheckBox(activity).apply {
            text = name
            isChecked = checked
            panel.addView(this)
        }
        val ir = mark("IR 후보",initial.ir)
        val vica = mark("VICA 아이디어",initial.vica)
        val dialog = AlertDialog.Builder(activity).setTitle(title)
            .setView(ScrollView(activity).apply { addView(panel) })
            .setNegativeButton("취소",null).setPositiveButton("저장",null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (memoRequired && note.text.isBlank()) {
                note.error = "메모를 입력하세요."
                return@setOnClickListener
            }
            dialog.dismiss()
            save(Tags(company.text.toString().trim(),note.text.toString().trim(),ir.isChecked,vica.isChecked))
        }
    }

    fun save(visit: String, kind: String, original: String, translation: String, tags: Tags,
             after: () -> Unit = {}) {
        val now = System.currentTimeMillis()
        work({ journal.save(now, visit, kind, original, translation, tags) }, "저장 실패 · 저장 공간을 확인하세요.") {
            after()
            toast("기록에 저장했습니다.")
        }
    }

    fun leave() {
        version++
        rows = emptyList()
        back = null
    }

    fun goBack(): Boolean {
        val action = back ?: return false
        action()
        return true
    }

    fun close() {
        leave()
        worker.execute { journal.close() }
        worker.shutdown()
    }

    private fun clear(returnTo: (() -> Unit)? = null) {
        version++
        back = returnTo
        body.removeAllViews()
    }

    fun open(date: LocalDate = LocalDate.now()) {
        clear()
        day = date
        val stamp = version
        val controls = row()
        button(controls,"‹ 전날") { open(day.minusDays(1)) }
        text(controls,day.toString())
        button(controls,"다음날 ›") { open(day.plusDays(1)) }
        val loading = text(body,"기록을 불러오는 중…")
        work({
            val data = journal.read(date)
            Triple(data, report(data), journal.hasPreviousDrafts())
        }, "기록을 불러오지 못했습니다.") { (data, summary, backup) ->
            if (version != stamp) return@work
            rows = data
            body.removeView(loading)
            val buttons = row()
            if (rows.isNotEmpty()) {
                button(buttons,"GPT용 TXT") { select(ExportKind.TEXT) }
                button(buttons,"사진 포함 PDF") { select(ExportKind.PDF) }
            }
            val scroll = ScrollView(activity)
            body.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
            val list = column()
            scroll.addView(list)
            text(list,if (rows.isEmpty()) "저장된 기록이 없습니다." else "하루 요약",20)
            if (summary.isNotBlank()) text(list,summary,15)
            rows.groupBy { it.name }.forEach { (name,group) ->
                val controlsForVisit = LinearLayout(activity).also { list.addView(it) }
                val tags = buildList {
                    if (group.any { it.tags.ir }) add("IR")
                    if (group.any { it.tags.vica }) add("VICA")
                }.joinToString(" · ")
                button(controlsForVisit,"$name · ${group.size}건  $tags  ›") { detail(name) }
            }
            if (backup) {
                val backupRow = LinearLayout(activity).also { list.addView(it) }
                button(backupRow,"이전 버전 초안 별도 백업") { export(ExportKind.PREVIOUS,emptyList()) }
            }
        }
    }

    private fun select(kind: ExportKind) {
        clear { open(day) }
        button(row(),"‹ 기록으로") { open(day) }
        text(body,if (kind == ExportKind.TEXT) "GPT용 TXT · 원문과 번역, 문답, 메모 포함" else "PDF · 선택한 기록과 축소 사진 포함")
        val list = ListView(activity)
        list.choiceMode = ListView.CHOICE_MODE_MULTIPLE
        list.adapter = ArrayAdapter(activity,android.R.layout.simple_list_item_multiple_choice,rows.map {
            "${it.title}  ${it.name}  ${it.tags.labels}\n${it.excerpt.preview(55)}"
        })
        val controls = row()
        body.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        val download = button(row(),"저장") {
            export(kind, rows.filterIndexed { i,_ -> list.isItemChecked(i) })
        }
        fun update() {
            download.text = activity.getString(R.string.save_selection, list.checkedItemCount)
            download.isEnabled = list.checkedItemCount > 0
        }
        fun checkWhere(test: (Entry) -> Boolean) {
            list.clearChoices()
            rows.forEachIndexed { i,item -> if (test(item)) list.setItemChecked(i,true) }
            list.invalidateViews()
            update()
        }
        val names = rows.map { it.name }.distinct()
        if (names.size > 1) {
            button(controls,"방문") {
                AlertDialog.Builder(activity).setTitle("방문 하나만 선택")
                    .setItems(names.toTypedArray()) { _, i -> checkWhere { it.name == names[i] } }
                    .show()
            }
        }
        button(controls,"전체") { checkWhere { true } }
        button(controls,"IR") { checkWhere { it.tags.ir } }
        button(controls,"VICA") { checkWhere { it.tags.vica } }
        button(controls,"해제") { checkWhere { false } }
        list.setOnItemClickListener { _,_,_,_ -> update() }
        update()
    }

    private fun detail(name: String, start: Int = 0) {
        clear { open(day) }
        button(row(),"‹ 하루 기록") { open(day) }
        text(body,name,20)
        val group = rows.filter { it.name == name }
        val list = ListView(activity)
        list.adapter = ArrayAdapter(activity,android.R.layout.simple_list_item_1,group.map {
            "${it.title}  ${it.tags.labels}\n${it.excerpt.preview(140)}"
        })
        list.setOnItemClickListener { _,_,i,_ -> show(group[i],list.firstVisiblePosition) }
        body.addView(list,LinearLayout.LayoutParams(-1,0,1f))
        list.setSelection(start)
    }

    private fun show(entry: Entry, start: Int) {
        clear { detail(entry.name,start) }
        val stamp = version
        val controls = row()
        button(controls,"‹ 목록") { detail(entry.name,start) }
        button(controls,"메모·표시") {
            edit(entry.name,entry.excerpt,entry.tags,entry.kind == "메모") { tags ->
                work({ journal.tag(entry.id,tags) }, "메모를 저장하지 못했습니다.") {
                    if (version != stamp) return@work
                    val changed = entry.copy(tags=tags)
                    rows = rows.map { if (it.id == entry.id) changed else it }
                    show(changed,start)
                }
            }
        }
        val scroll = ScrollView(activity)
        val panel = column()
        scroll.addView(panel)
        body.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        if (entry.hasPhoto) {
            button(controls,"JPG 저장") { export(ExportKind.PHOTO,listOf(entry)) }
            val image = ImageView(activity).apply { adjustViewBounds = true }
            panel.addView(image,LinearLayout.LayoutParams(-1,-2))
            work({
                val bytes = journal.photo(entry.id)
                requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
            }, "사진을 열 수 없습니다.") {
                if (version == stamp) image.setImageBitmap(it)
            }
        }
        text(panel,entry.description())
    }
}
