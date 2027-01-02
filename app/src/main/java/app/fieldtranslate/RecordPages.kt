package app.fieldtranslate

import android.app.AlertDialog
import android.content.Intent
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.os.Handler
import android.os.Looper
import androidx.core.graphics.scale
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import android.os.Bundle
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.time.LocalDate
import java.util.concurrent.Executors

/** Journal reads, writes and export run outside the camera and microphone workers. */
internal class RecordPages(private val activity: ComponentActivity, private val body: LinearLayout,
    private val undoBar: LinearLayout,
    private val onPhoto: (Entry, Bitmap?) -> Unit
) : Ui(activity) {
    private val worker = Executors.newSingleThreadExecutor()
    private val journal = Journal(activity)
    private var version = 0
    private var pending: ExportRequest? = null
    private var day = LocalDate.now()
    private var rows = emptyList<Entry>()
    private var recaps = emptyMap<String,LectureRecap>()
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
        val format = ExportKind.entries.find { it.name == kind } ?: return
        pending = ExportRequest(format, date, state.getLongArray("ids") ?: return)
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

    private val main = Handler(Looper.getMainLooper())
    private var undoTicket: String? = null
    private var filter = "전체"
    private var summaryOpen = false
    private var visitFilter: String? = null
    private val expire = Runnable { finalizeDeletion() }

    init {
        worker.execute { runCatching { journal.purgeInterruptedDeletes() } }
    }

    fun leave() {
        version++
        rows = emptyList()
        recaps = emptyMap()
        isHistory = false
        back = null
    }

    fun goBack(): Boolean {
        val action = back ?: return false
        action()
        return true
    }

    fun close() {
        leave()
        finalizeDeletion()
        worker.execute { journal.close() }
        worker.shutdown()
    }

    private fun clear(returnTo: (() -> Unit)? = null) {
        version++
        back = returnTo
        body.removeAllViews()
    }

    fun create(name: String, kind: String, original: String = "", translated: String = "",
               bitmap: Bitmap? = null, after: () -> Unit = {}) {
        val now = java.time.LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        editor(Entry(0L,now,name,kind,original,translated,hasPhoto=bitmap!=null),bitmap) { after() }
    }

    fun inputStats(done: (Pair<Long,Int>) -> Unit) {
        worker.execute {
            val stats = runCatching { journal.inputStats() }.getOrNull()
            activity.runOnUiThread {
                if (!activity.isDestroyed) {
                    if (stats == null) toast("문장 모음을 읽지 못했습니다. 번역은 계속할 수 있습니다.")
                    done(stats ?: (System.currentTimeMillis() to 0))
                }
            }
        }
    }

    fun storeInput(turn: InputTurn, done: (Boolean) -> Unit) {
        worker.execute {
            val ok = runCatching { journal.addInput(turn) }.isSuccess
            activity.runOnUiThread { if (!activity.isDestroyed) done(ok) }
        }
    }

    fun inputGroups(done: (List<InputGroup>) -> Unit) {
        val stamp = version
        work(journal::inputGroups,"문장 모음을 열 수 없습니다.") {
            if (stamp == version) done(it)
        }
    }

    fun inputTurns(group: InputGroup, done: (List<InputTurn>) -> Unit) {
        val stamp = version
        work({ journal.inputTurns(group) },"번역을 읽지 못했습니다.") {
            if (stamp == version) done(it)
        }
    }

    fun discardInputs(ids: Set<Long>, done: () -> Unit) =
        work({ journal.discardInputs(ids) },"문장을 지우지 못했습니다.") { done() }

    fun reviseInput(turn: InputTurn, done: () -> Unit) =
        work({ journal.reviseInput(turn) },"문장을 수정하지 못했습니다.") { done() }

    fun createInput(turns: List<InputTurn>, after: () -> Unit) {
        val first = turns.first()
        val single = turns.size == 1
        val item = Entry(0L,first.time.toLocalDate().toString() + " " + first.clock, first.visit,
            if (single) "한→영" else "입력 묶음",
            if (single) first.source else turns.transcript(),
            if (single) requireNotNull(first.translation) else "",
            subtitle = if (single) "" else "입력 번역 · ${turns.size}문장")
        editor(item,null,turns.map { it.id }.toSet()) { after() }
    }

    fun editPhoto(entry: Entry, photo: Bitmap?, after: (LocalDate) -> Unit) = editor(entry,photo,after=after)

    private fun editor(item: Entry, bitmap: Bitmap?, inputIds: Set<Long> = emptySet(), after: (LocalDate) -> Unit) {
        val create = item.id == 0L
        val panel = column().apply { setPadding(dp(19),dp(4),dp(19),dp(10)) }
        var whenDay = LocalDate.parse(item.time.take(10))
        var clock = LocalTime.parse(item.time.takeLast(5))
        fun input(title: String, value: String, one: Boolean = false): EditText {
            gap(panel,8)
            label(panel,title,14,true,Ink.soft)
            return field(panel,title,value,one)
        }
        val stamp = row(panel)
        val dateBtn = button(stamp,whenDay.toString()) {}
        val timeBtn = button(stamp,clock.toString()) {}
        dateBtn.setOnClickListener {
            DatePickerDialog(activity,{ _,y,m,d ->
                whenDay = LocalDate.of(y,m+1,d)
                dateBtn.text = whenDay.toString()
            },whenDay.year,whenDay.monthValue-1,whenDay.dayOfMonth).show()
        }
        timeBtn.setOnClickListener {
            TimePickerDialog(activity,{ _,h,m ->
                clock = LocalTime.of(h,m)
                timeBtn.text = clock.toString()
            },clock.hour,clock.minute,true).show()
        }
        val visit = input("방문명",item.name,true)
        val subtitle = input("소제목 (선택)",item.subtitle,true)
        val qa = item.kind == "문답"
        val memo = item.kind == "메모"
        val batch = item.kind == "입력 묶음" || item.kind == "강의 발췌"
        val original = if (memo) null else input(when {
            item.kind == "강의 발췌" -> "선택한 원문과 번역"
            batch -> "대화 순서 · 한국어와 영어"
            qa -> "질문"
            else -> "원문"
        },item.original)
        val translated = if (memo || batch) null else input(if (qa) "답변 요지 (선택)" else "번역문",item.result)
        val note = input(if (memo) "메모 (선택 · 나중에 작성 가능)" else "개인 메모 (선택)",item.tags.note)
        val company = input("기업명 (선택)",item.tags.company,true)
        fun mark(name: String, checked: Boolean) = CheckBox(activity).apply {
            text = name
            typeface = normal
            isChecked = checked
            minHeight = dp(48)
            panel.addView(this)
        }
        val ir = mark("IR 후보",item.tags.ir)
        val vica = mark("VICA 아이디어",item.tags.vica)
        val removePhoto = if (!create && item.hasPhoto && bitmap == null) mark("이 기록의 첨부 사진 삭제",false) else null
        val dialog = AlertDialog.Builder(activity)
            .setTitle(if (create) item.category + " 저장" else "기록 수정")
            .setView(ScrollView(activity).apply { addView(panel) })
            .setNegativeButton("취소",null)
            .setPositiveButton(if (create) "기록 저장" else "변경사항 저장",null).show()
        val saveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        fun save() {
            val changed = item.copy(name=visit.text.toString().trim(),subtitle=subtitle.text.toString().trim(),
                time="$whenDay $clock",original=original?.text?.toString()?.trim().orEmpty(),
                result=translated?.text?.toString()?.trim().orEmpty(),
                tags=Tags(company.text.toString().trim(),note.text.toString().trim(),ir.isChecked,vica.isChecked),
                hasPhoto=removePhoto?.isChecked != true && (bitmap != null || item.hasPhoto))
            if (changed.name.isEmpty()) { visit.error = "방문명을 입력하세요"; return }
            if (!memo && changed.original.isEmpty() && (qa || changed.result.isEmpty())) {
                original?.error = if (qa) "질문을 입력하세요" else "내용을 입력하세요"
                return
            }
            saveButton.isEnabled = false
            dialog.setCancelable(false)
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = false
            val generation = version
            worker.execute {
                val result = runCatching {
                    val bytes = bitmap?.let { image ->
                        val scale = minOf(1f,1600f / maxOf(image.width,image.height))
                        val small = image.scale(maxOf(1,(image.width*scale).toInt()),maxOf(1,(image.height*scale).toInt()))
                        val output = java.io.ByteArrayOutputStream()
                        check(small.compress(Bitmap.CompressFormat.JPEG,88,output))
                        if (output.size() > 1500000) {
                            output.reset()
                            check(small.compress(Bitmap.CompressFormat.JPEG,68,output))
                        }
                        check(output.size() < 1900000)
                        output.toByteArray()
                    }
                    if (create) {
                        val time = whenDay.atTime(clock).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                        journal.save(time,changed.name,changed.kind,changed.original,changed.result,changed.tags,bytes,changed.subtitle,inputIds)
                    } else journal.update(changed,bytes)
                }
                activity.runOnUiThread {
                    if (activity.isDestroyed) return@runOnUiThread
                    if (result.isFailure) {
                        saveButton.isEnabled = true
                        dialog.setCancelable(true)
                        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = true
                        toast("저장하지 못했습니다. 내용을 확인하고 다시 시도해 주세요.")
                    } else {
                        dialog.dismiss()
                        toast(if (create) "기록에 저장했습니다" else "수정한 기록을 저장했습니다")
                        if (generation == version) {
                            after(whenDay)
                            if (generation == version && !create)
                                open(item.lecture?.let { LocalDate.parse(it.day) } ?: whenDay,focus=item.id)
                        }
                    }
                }
            }
        }
        saveButton.setOnClickListener {
            if (removePhoto?.isChecked == true) {
                AlertDialog.Builder(activity).setMessage("저장된 사진을 삭제하고 텍스트만 남길까요?")
                    .setNegativeButton("취소",null).setPositiveButton("사진 삭제") { _,_ -> save() }.show()
            } else save()
        }
    }

    private fun finalizeDeletion() {
        main.removeCallbacks(expire)
        val ticket = undoTicket ?: return
        undoBar.visibility = View.GONE
        undoTicket = null
        worker.execute { runCatching { journal.purge(ticket) } }
    }

    private fun delete(selection: List<Entry>) {
        if (selection.isEmpty()) return
        val count = selection.cards().size
        val photos = selection.count { it.hasPhoto }
        val date = day
        val stamp = version
        AlertDialog.Builder(activity).setTitle("기록 $count" + "건을 삭제할까요?")
            .setMessage("선택한 항목 " + selection.size + "개와 첨부 사진 " + photos + "장이 삭제됩니다. 이미 내보낸 파일은 그대로 남습니다.")
            .setNegativeButton("취소",null).setPositiveButton("삭제") { _,_ ->
                finalizeDeletion()
                val ticket = java.util.UUID.randomUUID().toString()
                work({ journal.remove(selection.map { it.id },ticket) },"삭제하지 못했습니다.") {
                    undoTicket = ticket
                    undoBar.removeAllViews()
                    undoBar.visibility = View.VISIBLE
                    label(undoBar,count.toString()+"건 삭제됨",15,true)
                    button(undoBar,"실행 취소",compact=true) {
                        if (undoTicket != ticket) return@button
                        main.removeCallbacks(expire)
                        undoTicket = null
                        undoBar.visibility = View.GONE
                        work({ journal.undo(ticket) },"복구하지 못했습니다.") {
                            if (isHistory) open(date)
                            toast("기록을 복구했습니다.")
                        }
                    }
                    main.postDelayed(expire,8000)
                    if (version == stamp) open(date)
                }
            }.show()
    }

    private var isHistory = false
    fun open(date: LocalDate = LocalDate.now(), start: Int = 0, focus: Long? = null) {
        clear()
        isHistory = true
        if (date != day || focus != null) { filter = "전체"; visitFilter = null }
        day = date
        val stamp = version
        val header = row(body)
        heading(header,"기록")
        button(header,"메모 쓰기",icon=Icon.EDIT,compact=true) {
            create("현장 " + LocalTime.now().toString().take(5),"메모") { open(day) }
        }
        val send = button(header,"내보내기",icon=Icon.SEND,compact=true) { select(false) }
        send.isEnabled = false
        val dateRow = row(body)
        button(dateRow,"전날",icon=Icon.LEFT,compact=true) { open(date.minusDays(1)) }
        button(dateRow,date.format(DateTimeFormatter.ofPattern("M월 d일 (E)",java.util.Locale.KOREAN))) {
            DatePickerDialog(activity,{ _,y,m,d -> open(LocalDate.of(y,m+1,d)) },
                date.year,date.monthValue-1,date.dayOfMonth).show()
        }
        button(dateRow,"다음날",icon=Icon.RIGHT,compact=true) { open(date.plusDays(1)) }
        val loading = label(body,"기록을 불러오는 중…")
        work({
            val data = journal.read(date)
            val highlights = data.lectureRecaps()
            Triple(data,report(data,highlights),journal.hasPreviousDrafts() to highlights)
        }, "기록을 불러오지 못했습니다.") { (data, summary, index) ->
            if (version != stamp) return@work
            val (backup, highlights) = index
            recaps = highlights
            rows = data
            body.removeView(loading)
            send.isEnabled = data.isNotEmpty()
            if (backup) button(body,"이전 버전 초안 백업") { export(ExportKind.PREVIOUS,emptyList()) }
            if (data.isEmpty()) {
                gap(body,42)
                label(body,"저장된 기록이 없습니다",18,true).gravity = Gravity.CENTER
                label(body,"사진이나 문답을 저장하면 시간순으로 표시됩니다.",14,false,Ink.soft).gravity = Gravity.CENTER
                return@work
            }
            val cards = data.cards()
            if (focus != null) cards.find { group -> group.any { it.id == focus } }?.let {
                openCard(it,cards.indexOf(it))
                return@work
            }
            val controls = row(body)
            label(controls,"기록 " + cards.size + "건",18,true)
            button(controls,if (summaryOpen) "요약 접기" else "하루 요약",compact=true) {
                summaryOpen = !summaryOpen
                open(date)
            }
            button(controls,if (filter == "전체" && visitFilter == null) "필터" else "필터 해제",compact=true) {
                if (filter != "전체" || visitFilter != null) {
                    filter = "전체"; visitFilter = null; open(day)
                } else {
                    val choices = listOf("전체","강의","사진","문답","메모","입력","방문별 선택")
                    AlertDialog.Builder(activity).setTitle("표시할 기록").setItems(choices.toTypedArray()) { _,i ->
                        if (i == choices.lastIndex) chooseVisit { visitFilter = it; open(day) }
                        else { filter = choices[i]; open(day) }
                    }.show()
                }
            }
            button(controls,"선택 삭제",compact=true,danger=true) { select(true) }
            val visible = cards.filter { card -> (filter == "전체" || card.first().category == filter) &&
                (visitFilter == null || card.any { it.name == visitFilter }) }
            if (visible.size != cards.size) label(body,(visitFilter ?: filter) + " · " + visible.size + "건",14,true,Ink.blue)
            val list = ListView(ctx).apply { divider = null; dividerHeight = 0 }
            if (summaryOpen) {
                val box = column().apply {
                    background = this@RecordPages.box(Ink.pale)
                    setPadding(dp(14),dp(10),dp(14),dp(10))
                }
                label(box,"하루 요약",16,true,Ink.blue)
                label(box,summary,14)
                list.addHeaderView(box,null,false)
            }
            list.adapter = object : BaseAdapter() {
                override fun getCount() = visible.size
                override fun getItem(position: Int) = visible[position]
                override fun getItemId(position: Int) = visible[position].first().id
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val tile = (convertView?.tag as? Tile) ?: Tile()
                    tile.bind(visible[position].first(),visible[position].size)
                    return tile.container
                }
            }
            list.setOnItemClickListener { _,_,position,_ ->
                visible.getOrNull(position-list.headerViewsCount)?.let { openCard(it,list.firstVisiblePosition) }
            }
            body.addView(list,stretch())
            list.setSelection(start)
        }
    }

    private inner class Tile {
        val container = column().apply { tag = this@Tile }
        val line = row(container).apply { gravity = Gravity.TOP }
        val time = label(line,"",14,true,Ink.soft).apply {
            layoutParams = LinearLayout.LayoutParams(dp(53),-2)
            setPadding(0,dp(15),0,0)
        }
        private val rail = FrameLayout(ctx).apply {
            line.addView(this,LinearLayout.LayoutParams(dp(16),-1))
            addView(View(ctx).apply { setBackgroundColor(0xffc3d8ff.toInt()) },
                FrameLayout.LayoutParams(dp(2),-1,Gravity.CENTER_HORIZONTAL))
            addView(View(ctx).apply { background = box(Ink.blue,0,5) },
                FrameLayout.LayoutParams(dp(10),dp(10),Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(19) })
        }
        val content = column().apply {
            setPadding(dp(12),dp(11),dp(4),dp(12))
            line.addView(this,weight())
        }
        val category = label(content,"",14,false,Ink.soft)
        val name = label(content,"",18,true)
        val excerpt = label(content,"",15)
        init {
            line.addView(ImageView(ctx).apply { setImageDrawable(LineIcon(Icon.RIGHT,Ink.soft,dp(17))) },
                LinearLayout.LayoutParams(dp(17),-2).apply { gravity = Gravity.CENTER_VERTICAL })
            rule(container)
        }
        fun bind(item: Entry, count: Int) {
            time.text = item.time.takeLast(5)
            category.text = listOf(item.category,item.lecture?.let { "${it.profile}번 · ${count}개 자막" }.orEmpty(),
                item.name.takeIf { item.subtitle.isNotBlank() }.orEmpty(),item.tags.labels)
                .filter { it.isNotBlank() }.joinToString("  ·  ")
            val icon = when (item.category) {
                "문답" -> Icon.CHAT
                "사진" -> Icon.PHOTO
                "메모" -> Icon.EDIT
                "입력" -> Icon.KEY
                else -> Icon.MIC
            }
            category.setCompoundDrawablesRelativeWithIntrinsicBounds(LineIcon(icon,Ink.dark,dp(17)),null,null,null)
            category.compoundDrawablePadding = dp(6)
            name.text = item.headline
            excerpt.text = item.lecture?.let { recaps[it.id]?.lead } ?:
                if (item.kind == "문답") "질문  " + item.original.preview(60) + "\n답변  " +
                item.result.ifBlank { "미확인" }.preview(60) else item.excerpt.preview(105)
        }
    }

    private fun chooseVisit(done: (String) -> Unit) {
        val names = rows.map { it.name }.distinct()
        AlertDialog.Builder(activity).setTitle("방문 선택")
            .setItems(names.toTypedArray()) { _,i -> done(names[i]) }.show()
    }

    private fun select(deleting: Boolean) {
        clear { open(day) }
        button(row(body),"‹  기록으로",compact=true) { open(day) }
        heading(body,if (deleting) "기록 삭제" else "정리본 (TXT)")
        label(body,if (deleting) "삭제할 기록을 선택하세요. 첨부 사진도 삭제됩니다."
            else "선택한 기록의 글만 저장합니다. 사진은 상세 화면에서 저장하세요.",14,false,Ink.soft)
        val list = ListView(ctx)
        list.choiceMode = ListView.CHOICE_MODE_MULTIPLE
        val cards = rows.cards()
        list.adapter = ArrayAdapter(activity,android.R.layout.simple_list_item_multiple_choice,cards.map { card ->
            val it = card.first()
            val amount = it.lecture?.let { " · ${card.size}문장 전체" }.orEmpty()
            it.time.takeLast(5) + "  " + it.category + amount + "  ·  " + it.headline + "  " + it.tags.labels + "\n" + it.excerpt.preview(55)
        })
        val controls = row(body)
        body.addView(list,stretch())
        val action = button(body,"선택",primary=!deleting,danger=deleting) {
            val selected = cards.filterIndexed { i,_ -> list.isItemChecked(i) }.flatten()
            if (deleting) delete(selected) else export(ExportKind.TEXT,selected)
        }
        fun update() {
            action.text = ctx.getString(if (deleting) R.string.delete_selection else R.string.save_selection, list.checkedItemCount)
            action.isEnabled = list.checkedItemCount > 0
        }
        fun checkWhere(test: (Entry) -> Boolean) {
            list.clearChoices()
            cards.forEachIndexed { i,card -> if (card.all(test)) list.setItemChecked(i,true) }
            list.invalidateViews()
            update()
        }
        button(controls,"전체") { checkWhere { true } }
        button(controls,"방문") { chooseVisit { name -> checkWhere { it.name == name } } }
        button(controls,"IR") { checkWhere { it.tags.ir } }
        button(controls,"VICA") { checkWhere { it.tags.vica } }
        button(controls,"해제") { checkWhere { false } }
        list.setOnItemClickListener { _,_,_,_ -> update() }
        update()
    }

    private fun openCard(card: List<Entry>, start: Int, details: Boolean = false) {
        val head = card.first()
        val lecture = head.lecture ?: return show(head,start)
        fun goUp() { if (details) openCard(card,start) else open(day,start) }
        clear { goUp() }
        val nav = row(body)
        button(nav,if (details) "‹ 강의 요약" else "‹ 기록",compact=true) { goUp() }
        nav.addView(Space(ctx),weight())
        button(nav,"강의 삭제",danger=true,compact=true) { delete(card) }
        if (!details) {
            val panel = scroller(body)
            val highlights = recaps.getValue(lecture.id)
            label(panel,"${head.time.takeLast(5)} ~ ${card.last().time.takeLast(5)}  ·  ${lecture.profile}번  ·  자막 ${card.size}개",14,true,Ink.soft)
            heading(panel,head.name)
            gap(panel)
            label(panel,"강의 요약",19,true,Ink.blue)
            label(panel,"저장한 번역에서 자동으로 뽑은 문장입니다.",14,false,Ink.soft)
            fun block(title: String, text: String) {
                gap(panel,8)
                val section = column(panel).apply {
                    background = box(Ink.pale)
                    setPadding(dp(14),dp(9),dp(14),dp(11))
                }
                label(section,title,14,true,Ink.blue)
                label(section,text,17).apply { setLineSpacing(dp(4).toFloat(),1f); setTextIsSelectable(true) }
            }
            highlights.points.forEachIndexed { i,text -> block("핵심 " + (i+1),text) }
            if (highlights.exchange.isNotEmpty()) {
                block("질문",highlights.exchange.first())
                block("답변 발췌",highlights.exchange.last())
            } else if (highlights.points.isEmpty()) label(panel,highlights.lead)
            if (highlights.flagged) label(panel,"번역이 없거나 확인이 필요한 구간은 발췌에서 제외했습니다.",14,false,Ink.soft)
            val notes = card.map { it.tags.note }.filter(String::isNotBlank).distinct()
            if (notes.isNotEmpty()) block("내 메모",notes.joinToString("\n"))
            gap(panel,14)
            fun expand(title: String, read: (Entry) -> String) {
                val toggle = button(panel,ctx.getString(R.string.expand_section,title)) {}
                val full = label(panel,"",17).apply {
                    visibility = View.GONE
                    setLineSpacing(dp(5).toFloat(),1f)
                    setTextIsSelectable(true)
                }
                toggle.setOnClickListener {
                    val show = full.visibility != View.VISIBLE
                    if (show && full.text.isEmpty()) full.text = card.chunked(5).joinToString("\n\n") { group ->
                        group.map(read).filter(String::isNotBlank).joinToString(" ")
                    }.trim().ifEmpty { "저장된 내용이 없습니다." }
                    full.visibility = if (show) View.VISIBLE else View.GONE
                    toggle.text = ctx.getString(if (show) R.string.collapse_section else R.string.expand_section,title)
                }
            }
            expand("전체 번역") { it.result }
            expand("전체 원문") { it.original }
            button(panel,"자막 선택 · 수정 · 발췌") { openCard(card,start,true) }
            return
        }
        heading(body,head.name)
        label(body,"눌러서 선택 · 길게 눌러 문장 수정이나 삭제",14,false,Ink.soft)
        val list = ListView(ctx).apply {
            choiceMode = ListView.CHOICE_MODE_MULTIPLE
            adapter = object : ArrayAdapter<String>(activity,android.R.layout.simple_list_item_multiple_choice,
                card.mapIndexed { i,e ->
                    val stamp = requireNotNull(e.lecture)
                    val timing = if (stamp.delayMs < 0) "" else " · ${stamp.engine} · ${stamp.delayMs} ms"
                    listOf("${i+1}  ·  ${e.time.takeLast(5)}$timing",decisionLabel(stamp.decision),e.subtitle,e.result,e.original,
                        e.tags.labels,e.tags.note).filter(String::isNotBlank).joinToString("\n")
                }) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                    (super.getView(position,convertView,parent) as CheckedTextView).apply {
                        layoutParams?.height = ViewGroup.LayoutParams.WRAP_CONTENT
                        setSingleLine(false)
                        ellipsize = null
                        typeface = normal
                        textSize = 16f
                        setPadding(dp(12),dp(12),dp(12),dp(12))
                    }
            }
        }
        body.addView(list,stretch())
        fun selected() = card.filterIndexed { i,_ -> list.isItemChecked(i) }
        val buttons = row(body)
        val all = button(buttons,"전체 선택",compact=true) {}
        val save = button(buttons,"발췌 저장",primary=true) {
            val record = selected().excerptRecord()
            editor(record,null) { open(it) }
        }
        fun refresh() {
            save.isEnabled = list.checkedItemCount > 0
            save.text = ctx.getString(R.string.save_excerpt,list.checkedItemCount)
            all.text = if (list.checkedItemCount == card.size) "선택 해제" else "전체 선택"
        }
        all.setOnClickListener {
            val selectAll = list.checkedItemCount != card.size
            for (i in card.indices) list.setItemChecked(i,selectAll)
            refresh()
        }
        list.setOnItemClickListener { _,_,_,_ -> refresh() }
        list.setOnItemLongClickListener { _,_,i,_ ->
            AlertDialog.Builder(activity).setTitle("${i+1}번째 문장").setItems(arrayOf("문장 수정","이 문장 삭제")) { _,action ->
                if (action == 0) editor(card[i],null) {} else delete(listOf(card[i]))
            }.show()
            true
        }
        refresh()
        label(body,"선택한 문장만 새 기록에 복사합니다. 강의 원본은 유지됩니다.",13,false,Ink.soft)
    }

    private fun show(entry: Entry, start: Int) {
        clear { open(day,start) }
        val stamp = version
        val controls = row(body)
        button(controls,"‹  기록",compact=true) { open(day,start) }
        val spacer = Space(ctx)
        controls.addView(spacer,weight())
        button(controls,"수정",icon=Icon.EDIT,compact=true) { editor(entry,null) {} }
        button(controls,"삭제",icon=Icon.TRASH,compact=true,danger=true) { delete(listOf(entry)) }
        val panel = scroller(body).apply { isFocusableInTouchMode = true; requestFocus() }
        label(panel,"#" + entry.id + "  ·  " + entry.time + "  ·  " + entry.category,14,false,Ink.soft)
        heading(panel,entry.headline)
        if (entry.subtitle.isNotBlank()) label(panel,entry.name,16,false,Ink.soft)
        if (entry.tags.company.isNotBlank()) label(panel,entry.tags.company)
        if (entry.tags.labels.isNotBlank()) label(panel,entry.tags.labels,14,true,Ink.blue)
        if (entry.kind == "사진") photoPanel(panel,photoReading(entry.original,entry.result))
        if (entry.hasPhoto) {
            gap(panel)
            label(panel,"원본 사진",14,true,Ink.blue)
            val image = ImageView(activity).apply { adjustViewBounds = true }
            panel.addView(image,LinearLayout.LayoutParams(-1,-2))
            work({
                val bytes = journal.photo(entry.id)
                requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
            },"사진을 열 수 없습니다.") { bitmap ->
                if (version == stamp) {
                    image.setImageBitmap(bitmap)
                    val buttons = row(panel)
                    panel.removeView(buttons)
                    panel.addView(buttons,panel.indexOfChild(image)+1)
                    button(buttons,"영역 선택·재번역",true) { onPhoto(entry,bitmap) }
                    button(buttons,"JPG 저장") { export(ExportKind.PHOTO,listOf(entry)) }
                }
            }
        }
        fun section(title: String, s: String) {
            gap(panel,10)
            label(panel,title,14,true,Ink.blue)
            label(panel,s,17).setTextIsSelectable(true)
        }
        if (entry.kind == "문답") {
            section("질문",entry.original)
            section("답변",entry.result.ifBlank { "미확인" })
        } else if (entry.kind == "강의 발췌") {
            section("강의 발췌 · 원문과 번역",entry.original)
        } else if (entry.kind == "입력 묶음") {
            section("입력 번역 · 한국어와 영어",entry.original)
        } else if (entry.kind != "메모" && entry.kind != "사진") {
            section("번역",entry.result.ifBlank { "미확인" })
            section(if (entry.hasPhoto) "사진 인식 원문" else "원문",entry.original)
        }
        if (entry.tags.note.isNotBlank()) section("메모",entry.tags.note)
        else if (entry.kind == "메모") button(panel,"메모 추가") { editor(entry,null) {} }
        if (entry.kind == "사진") button(panel,"앨범에서 사진 교체") { onPhoto(entry,null) }
        if (entry.modified.isNotBlank()) {
            gap(panel)
            label(panel,"처음 저장  " + entry.created + "\n마지막 수정  " + entry.modified,13,false,Ink.soft)
        }
    }
}
