package app.fieldtranslate

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.edit
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    private val u by lazy { Ui(this) }
    private lateinit var root: LinearLayout
    private lateinit var nav: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private lateinit var banner: Button
    private lateinit var source: TextView
    private lateinit var caption: TextView
    private lateinit var previousCaption: TextView
    private var liveReader: LiveReader? = null
    private lateinit var captionStage: TextView
    private lateinit var captionWarning: TextView
    private lateinit var captionTerms: TextView
    private var visibleLines: List<LectureLine>? = null
    private lateinit var toggle: Button
    private lateinit var titleField: EditText
    private lateinit var records: RecordPages
    private lateinit var camera: CameraPage
    private val forward by lazy { translator(false) }
    private val reverse by lazy { translator(true) }
    private val handler = Handler(Looper.getMainLooper())
    private var page = ""
    private var ready = false
    private var preparing = false
    private var talk = ListeningService.talk
    private var korean = ListeningService.koreanInput
    private var session = ""
    private var requestMic = false
    private var startOnResume = false
    private var lastActive = false
    private val inputs = InputBatch()
    private var inputDraft = ""
    private var refreshInput: (() -> Unit)? = null
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (requestMic) startWhenVisible()
    }
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed && requestMic) checkNotifications()
        else {
            requestMic = false
            if (!allowed) u.toast("듣기에는 마이크 권한이 필요합니다.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = ListeningService.visit
        window.statusBarColor = Ink.white
        window.navigationBarColor = Ink.white
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        with(u) {
            root = column().apply {
                setPadding(dp(16),dp(6),dp(16),dp(4))
                setBackgroundColor(Ink.white)
            }
            setContentView(root)
            status = label(root,"",13,false,Ink.soft)
            status.setOnClickListener { prepare() }
            banner = button(root,"강의 듣는 중  ·  듣기 중지",icon=Icon.MIC) { stopListening() }
            banner.visibility = View.GONE
            body = column()
            root.addView(body,stretch())
            val undo = row(root).apply { visibility = View.GONE }
            rule(root)
            nav = row(root)
            listOf("통역","입력 번역","카메라","기록").forEachIndexed { index, name ->
                button(nav,name) {
                    when (index) {
                        0 -> voicePage()
                        1 -> inputPage()
                        2 -> cameraPage()
                        else -> recordsPage()
                    }
                }.apply {
                    background = box(Ink.white)
                    setPadding(0,dp(7),0,dp(5))
                    textSize = 13f
                    compoundDrawablePadding = dp(3)
                }
            }
            records = RecordPages(this@MainActivity,body,undo) { entry, image ->
                switchPage("camera")
                camera.show(entry,image)
            }
            records.restore(savedInstanceState)
            records.inputStats { inputs.initialize(it); refreshInput?.invoke() }
            camera = CameraPage(this@MainActivity,body,forward,records,{ ready },{ visitName() },
                { sessionField(body) },{ id,date -> recordsPage(date,id) })
        }
        onBackPressedDispatcher.addCallback(this,object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (page == "history" && records.goBack()) return
                if (page == "camera" && camera.back()) return
                if (page != "voice") voicePage()
                else if (inputs.pending > 0) u.toast("번역이 끝나면 다시 종료해 주세요.")
                else finish()
            }
        })
        if (savedInstanceState?.getBoolean("history") == true) recordsPage() else voicePage()
        prepare()
    }

    private fun prepare() {
        if (preparing || ready) return
        val profile = Profile.selected(this)
        if (profile.opus && profile.available(this)) {
            ready = true
            status.text = getString(R.string.ready)
            return
        }
        preparing = true
        status.text = "번역 모델 준비 중 · 처음에는 인터넷이 필요합니다"
        val conditions = DownloadConditions.Builder().build()
        Tasks.whenAll(forward.downloadModelIfNeeded(conditions),reverse.downloadModelIfNeeded(conditions))
            .addOnCompleteListener {
                if (isDestroyed) return@addOnCompleteListener
                preparing = false
                ready = it.isSuccessful
                status.text = if (ready) getString(R.string.ready) else "모델 준비 실패 · 연결 후 눌러서 재시도"
                if (ready && page == "camera") camera.modelReady()
            }
    }

    private fun switchPage(name: String) {
        liveReader?.hide()
        liveReader = null
        refreshInput = null
        if (::titleField.isInitialized && titleField.isAttachedToWindow) session = titleField.text.toString().trim()
        if (page == "voice" && name != "voice") endConversation()
        if (page == "camera") camera.leave()
        currentFocus?.let { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken,0) }
        records.leave()
        page = name
        val current = listOf("voice","input","camera","history").indexOf(page)
        listOf(Icon.MIC,Icon.KEY,Icon.CAMERA,Icon.BOOK).forEachIndexed { index, icon ->
            val button = nav.getChildAt(index) as Button
            button.isSelected = current == index
            val color = if (button.isSelected) Ink.blue else Ink.soft
            button.setTextColor(color)
            button.setCompoundDrawablesWithIntrinsicBounds(null,LineIcon(icon,color,u.dp(22)),null,null)
        }
        body.removeAllViews()
        root.keepScreenOn = name == "voice" && ListeningService.active
        updateBanner()
    }

    private fun updateBanner() {
        banner.visibility = if (ListeningService.active && !ListeningService.talk && page != "voice")
            View.VISIBLE else View.GONE
    }

    private fun sessionField(parent: LinearLayout) = with(u) {
        val r = row(parent)
        titleField = field(r,"방문명 또는 강의명",session,true).apply {
            setSelectAllOnFocus(true)
            doAfterTextChanged { session = it.toString().trim() }
        }
        button(r,"메모",icon=Icon.EDIT,compact=true) { records.create(visitName(),"메모") }
    }

    private fun visitName() = titleField.text.toString().trim().ifBlank {
        "현장 " + LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
    }

    private val tick = object : Runnable {
        override fun run() {
            val active = ListeningService.active
            updateBanner()
            if (page == "voice") {
                root.keepScreenOn = active
                titleField.isEnabled = !active
                val buttonText = when {
                    active -> "듣기 중지"
                    requestMic -> "마이크 준비 중…"
                    else -> "듣기 시작"
                }
                if (toggle.text.toString() != buttonText) toggle.text = buttonText
                renderCaptions()
            }
            if (Translations.fallback) status.setText(R.string.opus_fallback)
            if (ListeningService.storageFailed && ready) status.text = "저장 공간 확인 필요 · 강의 기록 실패"
            if (lastActive && !active && ready && !ListeningService.storageFailed) status.text = getString(R.string.ready)
            lastActive = active
            if (!isDestroyed) handler.postDelayed(this,if (active || requestMic) 240 else 650)
        }
    }

    private fun renderCaptions() {
        liveReader?.let { it.render(); return }
        val lines = ListeningService.lectureLines
        if (visibleLines === lines && lines.isNotEmpty()) return
        visibleLines = lines
        val current = lines.lastOrNull()
        val prior = lines.dropLast(1).lastOrNull()
        fun set(view: TextView, value: String) {
            if (view.text.toString() != value) view.text = value
            view.visibility = if (value.isBlank()) View.GONE else View.VISIBLE
        }
        set(previousCaption,if (prior == null) "" else
            listOf("앞 문장 · " + prior.stage,prior.text.warning,
                if (prior.text.warning.isBlank()) "" else prior.source,prior.text.body,prior.text.hints)
                .filter { it.isNotBlank() }.joinToString("\n"))
        set(source,current?.source ?: ListeningService.original)
        set(captionStage,current?.stage.orEmpty())
        set(captionWarning,current?.text?.warning.orEmpty())
        set(caption,current?.text?.body ?: ListeningService.caption)
        set(captionTerms,current?.text?.hints.orEmpty())
        if (current != null) {
            val scroll = caption.parent.parent as ScrollView
            scroll.post { if (!scroll.isPressed) scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun voicePage() {
        switchPage("voice")
        if (ListeningService.active) {
            talk = ListeningService.talk
            korean = ListeningService.koreanInput
            session = ListeningService.visit
        }
        with(u) {
            val header = row(body)
            heading(header,"통역").layoutParams = weight()
            button(header,"모델 선택",compact=true) { chooseProfile() }
            val selected = Profile.selected(ctx)
            label(body,if (selected.lecture && (talk || korean)) "빠른 번역과 용어집 · 영어 강의에서만 고급 자막 사용"
                else (selected.ordinal+1).toString() + "번 · " + selected.title,13,false,Ink.soft)
            val modes = row(body)
            fun select(t: Boolean) {
                if (ListeningService.active || requestMic) { toast("듣기를 중지한 뒤 전환하세요."); return }
                talk = t
                if (!talk) korean = false
                voicePage()
            }
            button(modes,"강의",!talk) { select(false) }
            button(modes,"대화",talk) { select(true) }
            val lang = button(row(body),if (korean) "한국어   ⇄   영어" else if (talk) "영어   ⇄   한국어" else "영어   →   한국어",compact=true) {}
            lang.layoutParams = weight()
            lang.isEnabled = talk
            lang.setOnClickListener {
                if (ListeningService.active || requestMic) toast("듣기를 중지한 뒤 방향을 바꾸세요.")
                else { korean = !korean; voicePage() }
            }
            sessionField(body)
            if ((selected == Profile.LIVE || selected.online) && !talk && !korean) {
                liveReader = LiveReader(u,body)
                renderCaptions()
            } else {
                val lines = scroller(body)
                lines.gravity = Gravity.BOTTOM
                previousCaption = label(lines,"",15,false,Ink.soft).apply {
                    background = box(Ink.pale)
                    setPadding(dp(10),dp(8),dp(10),dp(8))
                }
                source = label(lines,ListeningService.original,16,false,Ink.soft)
                gap(lines,6)
                rule(lines)
                gap(lines,10)
                captionStage = label(lines,"",13,true,Ink.blue)
                captionWarning = label(lines,"",14,true,Ink.red)
                caption = label(lines,ListeningService.caption,20,true)
                fit(caption)
                captionTerms = label(lines,"",14,false,Ink.blue)
                visibleLines = null
                renderCaptions()
                gap(lines,12)
            }
            label(body,if (talk) "화면을 떠나면 중지 · 확인한 문답만 저장"
                else if (selected.online) selected.provider+" · PC 경유 유료 전송 · 최대 4분 30초"
                else "강의는 다른 화면에서도 계속 듣고 자동 저장합니다",13,false,Ink.soft)
            toggle = button(body,if (ListeningService.active) "듣기 중지" else "듣기 시작",true,Icon.MIC) {
                if (ListeningService.active) stopListening() else requestListening()
            }
            if (talk) button(body,"질문·답변 확인",compact=true) {
                if (ListeningService.active) return@button toast("듣기 중지 후 확인하세요.")
                val turn = ListeningService.turn
                val name = ListeningService.visit.takeIf { ListeningService.question.isNotBlank() || ListeningService.answer.isNotBlank() }
                    ?: visitName()
                records.create(name,"문답",ListeningService.question,ListeningService.answer) {
                    if (!ListeningService.active && ListeningService.turn == turn) ListeningService.clearConversation()
                }
            }
            gap(body,6)
        }
    }

    private fun chooseProfile() {
        if (ListeningService.active || requestMic || inputs.pending > 0)
            return u.toast("듣기나 번역이 끝난 뒤 선택하세요.")
        val current = Profile.selected(this)
        val labels = Profile.entries.map { (it.ordinal + 1).toString() + ". " + it.title +
            if (it.available(this)) "" else " · 준비 필요" }
        android.app.AlertDialog.Builder(this)
            .setTitle("영어 Moonshine · 한국어 Zipformer")
            .setSingleChoiceItems(labels.toTypedArray(),current.ordinal) { dialog, index ->
                val profile = Profile.entries[index]
                if (!profile.available(this)) {
                    u.toast("PC에서 모델 준비를 완료해 주세요.")
                    return@setSingleChoiceItems
                }
                getSharedPreferences("offline",0).edit { putString("profile",profile.name) }
                Translations.clear()
                ready = false
                voicePage()
                prepare()
                dialog.dismiss()
            }.setNegativeButton("닫기",null).apply {
                val check = Intent().setClassName(this@MainActivity,packageName+".VoiceCheck")
                if (runCatching { packageManager.getActivityInfo(check.component!!,0) }.isSuccess)
                    setNeutralButton("작은 목소리 비교") { _,_ -> startActivity(check) }
            }.show()
    }

    private fun requestListening() {
        if (requestMic || ListeningService.active) return
        if (!ready && !(Profile.selected(this).online && !talk && !korean)) return u.toast("번역 모델이 준비된 뒤 시작하세요.")
        requestMic = true
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) checkNotifications()
        else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun checkNotifications() {
        if (!talk && android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getPreferences(MODE_PRIVATE).getBoolean("askedForNotifications",false)) {
            getPreferences(MODE_PRIVATE).edit { putBoolean("askedForNotifications",true) }
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else startWhenVisible()
    }

    private fun startWhenVisible() {
        if (!requestMic || page != "voice" || ListeningService.active) return
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            startOnResume = true
            return
        }
        requestMic = false
        startOnResume = false
        val selected = Profile.selected(this)
        if (selected.online && !talk && !korean) {
            val field = EditText(this).apply {
                hint = "PC의 시험 코드 10자리"
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
                filters = arrayOf(android.text.InputFilter.LengthFilter(10))
                isSaveEnabled = false
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            }
            val topics = LectureTopic.values()
            val chooser = if (selected==Profile.SONIOX_TOPIC) Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,
                    topics.map { it.label })
                contentDescription = "강의 분야"
            } else null
            val form = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(u.dp(21),0,u.dp(21),0)
                if (chooser!=null) {
                    u.label(this,"전송할 강의 분야",14,true)
                    addView(chooser)
                    val hint = u.label(this,"",13,false,Ink.soft)
                    chooser.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                        override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                        override fun onItemSelected(parent: AdapterView<*>?,view: View?,pos: Int,id: Long) {
                            val topic=topics[pos]
                            hint.text=(0 until topic.count()).joinToString(" · ") { topic.source(it) }
                        }
                    }
                }
                addView(field)
            }
            val dialog = android.app.AlertDialog.Builder(this)
                .setTitle("${selected.ordinal+1}번 · ${selected.provider} 유료 강의")
                .setMessage("이번 듣기 동안 주변 소리를 포함한 마이크 음성이 연결된 PC를 거쳐 "+
                    selected.provider+"로 전송됩니다. 화면을 떠나도 계속되며 듣기 중지 또는 최대 4분 30초 후 종료합니다. "+
                    "영어와 한국어는 통역 앱에 저장합니다. API 키는 여기에 입력하지 마세요."+
                    if (chooser==null) "" else "\n선택한 분야 설명과 공개 영한 용어 쌍도 보냅니다. 개인 용어집과 강의명은 보내지 않습니다.")
                .setView(ScrollView(this).apply { addView(form) })
                .setNegativeButton("취소",null)
                .setPositiveButton("전송 동의 후 듣기",null).create()
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            dialog.show()
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val consent = OnlineConsent(selected,field.text.toString(),topic=chooser?.selectedItemPosition?.let { topics.getOrNull(it) })
                if (!consent.valid(Profile.selected(this),talk,korean)) {
                    field.error = "PC에 표시된 이번 시험 코드를 확인하세요."
                } else if (page=="voice" && !ListeningService.active &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    field.text.clear()
                    dialog.dismiss()
                    beginListening(consent)
                }
            }
            return
        }
        beginListening(null)
    }

    private fun beginListening(consent: OnlineConsent?) {
        OnlineGate.allow(consent)
        session = visitName()
        titleField.setText(session)
        status.text = getString(R.string.ready)
        ListeningService.conversationAllowed = talk
        try {
            startForegroundService(Intent(this, ListeningService::class.java)
                .putExtra("talk",talk).putExtra("korean",korean).putExtra("session",session))
        } catch (_: RuntimeException) {
            OnlineGate.allow(null)
            ListeningService.conversationAllowed = false
            u.toast("마이크를 시작하지 못했습니다. 권한을 확인하세요.")
        }
        handler.removeCallbacks(tick)
        handler.postDelayed(tick,120)
    }

    private fun stopListening() {
        OnlineGate.allow(null)
        ListeningService.conversationAllowed = false
        startService(Intent(this,ListeningService::class.java).setAction(ListeningService.STOP))
    }

    private fun endConversation() {
        requestMic = false
        startOnResume = false
        ListeningService.conversationAllowed = false
    }

    private fun inputPage() {
        switchPage("input")
        with(u) {
            val header = row(body)
            heading(header,"입력 번역")
            val batch = button(header,"문장 모음",compact=true) {
                getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(body.windowToken,0)
                InputReview(this@MainActivity,inputs,records) {
                    refreshInput?.invoke()
                }.open()
            }
            val notice = label(body,"",13,false,Ink.soft)
            val form = scroller(body)
            label(form,"한국어    →    영어",16,true,Ink.blue)
            gap(form)
            sessionField(form)
            gap(form,12)
            val input = field(form,"한국어를 입력하세요",inputDraft).apply {
                minLines = 2
                gravity = Gravity.TOP
                setSelection(length())
            }
            val controls = row(form)
            gap(form)
            val output = label(form,"",20,true)
            fit(output)
            val actions = row(form)
            val translate = button(controls,"영어로 번역",true) {
                val phrase = input.text.toString().trim()
                if (!ready || phrase.isEmpty()) return@button toast("번역할 내용과 모델 상태를 확인하세요.")
                val now = LocalDateTime.now()
                val visit = session.ifBlank { "입력 대화" }
                val turn = inputs.request(visit,phrase,now) ?: return@button
                getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken,0)
                refreshInput?.invoke()
                Translations.translate(ctx,reverse,true,turn.source).addOnCompleteListener { task ->
                    if (!isDestroyed) {
                        val result = if (task.isSuccessful) task.result else null
                        val completed = inputs.finish(turn.id,result)
                        if (completed != null) records.storeInput(completed) { ok ->
                            if (ok) inputs.stored(turn.id)
                            else {
                                inputs.unsaved(turn.id)
                                toast("기기에 저장하지 못했습니다. 번역을 복사하거나 다시 시도하세요.")
                            }
                            refreshInput?.invoke()
                        }
                        refreshInput?.invoke()
                        if (result.isNullOrBlank()) toast("번역에 실패해 문장 모음에 담지 못했습니다.")
                    }
                }
            }
            button(controls,"다음 문장") {
                input.text.clear()
                input.requestFocus()
                getSystemService(InputMethodManager::class.java).showSoftInput(input,InputMethodManager.SHOW_IMPLICIT)
            }
            button(actions,"복사",icon=Icon.COPY) {
                val result = inputs.displayed?.translation ?: return@button
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("번역",result))
            }
            val saveOne = button(actions,"이 문장 저장") {
                val turn = inputs.displayed?.takeIf { inputs.canSave } ?: return@button
                records.createInput(listOf(turn)) {
                    inputs.consumed(setOf(turn.id))
                    refreshInput?.invoke()
                }
            }
            refreshInput = {
                val current = inputs.displayed
                val count = inputs.count
                val pending = inputs.pending
                batch.text = getString(R.string.input_batch,count)
                batch.isEnabled = count > 0
                notice.text = if (pending > 0) getString(R.string.input_pending,pending)
                    else "번역한 문장은 기기에 남습니다 · 모음에서 골라 기록하세요"
                output.text = if (current == null) "" else current.translation ?: "번역 중…"
                actions.visibility = if (current?.translation == null) View.GONE else View.VISIBLE
                translate.isEnabled = inputs.loaded && (current == null || inputs.failed)
                saveOne.isEnabled = inputs.canSave
            }
            input.doAfterTextChanged {
                inputDraft = it.toString()
                inputs.edited()
                refreshInput?.invoke()
            }
            refreshInput?.invoke()
            button(body,"영어 답변 듣기",true,Icon.MIC) {
                if (ListeningService.active || input.text.isBlank() || !ready) return@button toast("입력과 듣기 상태를 확인하세요.")
                val name = visitName()
                titleField.setText(name)
                ListeningService.turn++
                ListeningService.question = input.text.toString()
                ListeningService.answer = ""
                ListeningService.visit = name
                talk = true
                korean = false
                voicePage()
                requestListening()
            }
            gap(body,8)
        }
    }

    private fun cameraPage() {
        switchPage("camera")
        camera.show()
    }

    private fun recordsPage(day: LocalDate = LocalDate.now(), id: Long? = null) {
        switchPage("history")
        records.open(day,focus=id)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("history",page == "history")
        records.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        ListeningService.onCaption = { handler.post { if (page == "voice" && !isDestroyed) renderCaptions() } }
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    override fun onResume() {
        super.onResume()
        handler.post {
            if (isDestroyed || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@post
            if (startOnResume) startWhenVisible()
            if (page == "camera") camera.resume()
        }
    }

    override fun onPause() {
        liveReader?.hide()
        ListeningService.conversationAllowed = false
        if (page == "camera") camera.suspendLive()
        super.onPause()
    }

    override fun onStop() {
        ListeningService.onCaption = null
        endConversation()
        handler.removeCallbacks(tick)
        if (page == "camera") camera.stop()
        super.onStop()
    }

    override fun onDestroy() {
        refreshInput = null
        inputs.clear()
        camera.close()
        records.close()
        forward.close()
        reverse.close()
        super.onDestroy()
    }
}
