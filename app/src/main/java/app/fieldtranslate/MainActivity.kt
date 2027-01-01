package app.fieldtranslate

import android.Manifest
import androidx.core.widget.doAfterTextChanged
import androidx.core.content.edit
import androidx.core.graphics.scale
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.ImageDecoder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import androidx.activity.OnBackPressedCallback
import java.time.LocalTime
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    private lateinit var root: LinearLayout
    private lateinit var nav: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var status: TextView
    private lateinit var source: TextView
    private lateinit var caption: TextView
    private lateinit var toggle: Button
    private lateinit var title: EditText
    private val forward by lazy { translator(false) }
    private val reverse by lazy { translator(true) }
    private val reader = lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private lateinit var records: RecordPages
    private val handler = Handler(Looper.getMainLooper())
    private val imageWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var camera: ProcessCameraProvider? = null
    private var page = ""
    private var generation = 0
    private var frozen = false
    private var ready = false
    private var preparing = false
    private val font by lazy { resources.getFont(R.font.pretendard) }
    private var captured: android.graphics.Bitmap? = null
    private var imageSaved = false
    private var talk = ListeningService.talk
    private var korean = ListeningService.koreanInput
    private var lastText = ""
    private var shownText = ""
    private var shownTranslation = ""
    private var session = ""
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it && page == "voice" && !ListeningService.active) startVoice() else toast("듣기에 마이크 권한이 필요합니다.")
    }
    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it && page == "camera") cameraPage() else toast("앨범 사진은 카메라 권한 없이 사용할 수 있습니다.")
    }
    private val photo = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && page == "camera") {
            generation++
            frozen = true
            camera?.unbindAll()
            toggle.text = "카메라 다시 열기"
            val still = body.findViewWithTag<ImageView>("still")
            still.setImageDrawable(null)
            captured = null
            still.visibility = View.VISIBLE
            resetImage()
            val version = generation
            imageWorker.execute {
                val decoded = runCatching {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
                        val scale = minOf(1.0, 2048.0 / maxOf(info.size.width, info.size.height))
                        decoder.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                }
                runOnUiThread {
                    if (version == generation) decoded.onSuccess { bitmap ->
                        captured = bitmap
                        imageSaved = false
                        still.setImageBitmap(bitmap)
                        analyzeStill(bitmap)
                    }.onFailure { caption.text = "사진을 열 수 없습니다." }
                }
            }
        }
    }
    private val tick = object : Runnable {
        override fun run() {
            if (page == "voice") {
                updateScreen()
                val buttonText = if (ListeningService.active) "듣기 중지" else "듣기 시작"
                title.isEnabled = !ListeningService.active
                if (toggle.text.toString() != buttonText) toggle.text = buttonText
                if (source.text.toString() != ListeningService.original) source.text = ListeningService.original
                if (caption.text.toString() != ListeningService.caption) caption.text = ListeningService.caption
                if (ListeningService.storageFailed && ready) status.text = "저장 공간 확인 필요 · 강의 기록 실패"
            }
            if (page == "voice") handler.postDelayed(this, if (ListeningService.active) 300L else 900L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = ListeningService.visit.ifBlank { defaultSession() }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(8))
            setBackgroundColor(Color.rgb(248, 249, 247))
        }
        setContentView(root)
        nav = LinearLayout(this)
        action(nav, "듣기") { voicePage() }
        action(nav, "입력") { inputPage() }
        action(nav, "카메라") { cameraPage() }
        action(nav, "기록") { recordsPage() }
        status = label(root, "", 14)
        status.setOnClickListener { prepare() }
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(nav)
        records = RecordPages(this, body)
        records.restore(savedInstanceState)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (records.goBack()) return
                if (page != "voice") voicePage() else finish()
            }
        })
        if (savedInstanceState?.getBoolean("history") == true) recordsPage() else voicePage()
        prepare()
    }

    private fun prepare() {
        if (preparing || ready) return
        preparing = true
        status.text = "번역 모델 준비 중 · 첫 실행은 인터넷 연결이 필요합니다."
        val conditions = DownloadConditions.Builder().build()
        Tasks.whenAll(forward.downloadModelIfNeeded(conditions), reverse.downloadModelIfNeeded(conditions))
            .addOnCompleteListener {
                if (isDestroyed) return@addOnCompleteListener
                preparing = false
                ready = it.isSuccessful
                if (ready && page == "camera") captured?.let { image -> analyzeStill(image) }
                status.text = if (ready) getString(R.string.ready) else "모델 준비 실패 · 연결 후 여기를 눌러 다시 시도"
            }
    }

    private fun switchPage(name: String) {
        if (::title.isInitialized && title.isAttachedToWindow) session = visitName()
        records.leave()
        page = name
        val current = listOf("voice", "input", "camera", "history").indexOf(page)
        for (i in 0 until nav.childCount) {
            val tab = nav.getChildAt(i) as Button
            tab.isSelected = i == current
            tab.setTextColor(if (tab.isSelected) Color.rgb(22,75,192) else Color.rgb(49,60,76))
        }
        captured = null
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        generation++
        camera?.unbindAll()
        body.removeAllViews()
        updateScreen()
    }

    private fun updateScreen() {
        val keep = page == "camera" || (page == "voice" && ListeningService.active)
        if (root.keepScreenOn != keep) root.keepScreenOn = keep
    }

    private fun sessionField() {
        val visitRow = row(body)
        title = EditText(this).apply {
            hint = "강의·부스·대화 이름"
            typeface = font
            textSize = 16f
            setSingleLine()
            setText(session)
            setSelectAllOnFocus(true)
        }
        visitRow.addView(title,weighted())
        visitRow.addView(Button(this).apply {
            text = "메모"
            typeface = font
            setOnClickListener {
                val name = visitName()
                records.edit(name,"",memoRequired=true) { tags ->
                    records.save(name,"메모","","",tags)
                }
            }
        })
    }

    private fun voicePage() {
        switchPage("voice")
        sessionField()
        val modes = row(body)
        action(modes,if (talk) "강의" else "✓ 강의") {
            if (!ListeningService.active) { talk = false; korean = false; voicePage() }
        }
        action(modes,if (talk) "✓ 대화" else "대화") {
            if (!ListeningService.active) { talk = true; voicePage() }
        }
        val controls = row(body)
        val direction = Button(this)
        fun directionText() { direction.text = if (korean) "한국어 → 영어" else "영어 → 한국어" }
        directionText()
        controls.addView(direction, weighted())
        direction.isEnabled = talk
        direction.setOnClickListener {
            if (ListeningService.active) toast("중지 후 방향을 바꿀 수 있습니다.") else {
                korean = !korean
                directionText()
            }
        }
        toggle = action(controls, "듣기 시작") {
            if (ListeningService.active) {
                startService(Intent(this, ListeningService::class.java).setAction(ListeningService.STOP))
            } else if (!ready) toast("번역 모델을 먼저 준비해 주세요.")
            else micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
        val lines = scrollPage()
        source = label(lines, ListeningService.original, 16)
        caption = label(lines, ListeningService.caption, 20)
        if (talk) action(row(body),"핵심 문답 검토") { conversation() }
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    private fun startVoice() {
        session = visitName()
        if (ready) status.text = getString(R.string.ready)
        try {
            startForegroundService(Intent(this, ListeningService::class.java)
                .putExtra("talk", talk).putExtra("session", session).putExtra("korean", korean))
        } catch (e: RuntimeException) {
            toast("마이크를 시작할 수 없습니다. 권한을 확인하고 앱을 연 상태에서 다시 시도하세요.")
            return
        }
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 150)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getPreferences(MODE_PRIVATE).getBoolean("askedForNotifications", false)) {
            getPreferences(MODE_PRIVATE).edit { putBoolean("askedForNotifications", true) }
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    @androidx.annotation.OptIn(ExperimentalGetImage::class)
    private fun cameraPage() {
        switchPage("camera")
        sessionField()
        val preview = PreviewView(this).apply { tag = "preview" }
        val frame = FrameLayout(this)
        body.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        frame.addView(preview, FrameLayout.LayoutParams(-1, -1))
        val still = ImageView(this).apply { tag = "still"; setBackgroundColor(Color.BLACK); visibility = View.GONE }
        frame.addView(still, FrameLayout.LayoutParams(-1, -1))
        val controls = row(body)
        frozen = false
        toggle = action(controls, "고정") {
            if (frozen) cameraPage() else {
                generation++
                frozen = true
                val shot = preview.bitmap ?: run { frozen = false; cameraPage(); return@action }
                captured = shot
                imageSaved = false
                still.setImageBitmap(shot)
                resetImage()
                analyzeStill(shot)
                still.visibility = View.VISIBLE
                camera?.unbindAll()
                toggle.text = "다시 보기"
            }
        }
        action(controls, "앨범") { photo.launch("image/*") }
        action(controls, "기록") { saveImage() }
        val pane = ScrollView(this)
        body.addView(pane,LinearLayout.LayoutParams(-1,dp(124)))
        val lines = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pane.addView(lines)
        caption = label(lines, "", 20)
        source = label(lines, "", 16)
        resetImage()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            cameraPermission.launch(Manifest.permission.CAMERA)
            return
        }
        preview.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        val version = generation
        val provider = ProcessCameraProvider.getInstance(this)
        provider.addListener({
            if (version != generation) return@addListener
            runCatching {
                val device = provider.get()
                camera = device
                val stream = Preview.Builder().build().also { it.surfaceProvider = preview.surfaceProvider }
                val resolution = ResolutionStrategy(android.util.Size(1280, 720),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
                val frames = ImageAnalysis.Builder()
                    .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(resolution).build())
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                var last = 0L
                frames.setAnalyzer(ContextCompat.getMainExecutor(this)) { frame ->
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (version != generation || frozen || !ready || now - last < 650) frame.close()
                    else {
                        last = now
                        runCatching { InputImage.fromMediaImage(requireNotNull(frame.image), frame.imageInfo.rotationDegrees) }
                            .onSuccess { analyze(it, version) { frame.close() } }
                            .onFailure { frame.close(); caption.text = "카메라 프레임을 읽을 수 없습니다." }
                    }
                }
                device.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, stream, frames)
            }.onFailure { caption.text = "카메라를 열 수 없습니다 · 앨범을 이용해 주세요." }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun resetImage() {
        lastText = ""
        shownText = ""
        shownTranslation = ""
        caption.text = "영문 안내판을 비추거나 사진을 선택하세요."
        source.text = ""
    }

    private fun analyzeStill(bitmap: android.graphics.Bitmap) {
        if (!ready) {
            caption.text = "번역 모델 준비 후 자동으로 번역합니다."
            return
        }
        analyze(InputImage.fromBitmap(bitmap, 0), generation) {}
    }

    private fun analyze(image: InputImage, version: Int, done: () -> Unit) {
        val pending = try {
            reader.value.process(image)
        } catch (e: RuntimeException) {
            done()
            caption.text = "글자를 읽을 수 없습니다."
            return
        }
        pending.addOnCompleteListener { result ->
            if (version != generation) { done(); return@addOnCompleteListener }
            val text = if (result.isSuccessful) result.result.text.trim() else ""
            if (text.isBlank()) {
                resetImage()
                caption.text = "영어 글자를 찾을 수 없습니다."
                done()
            } else if (text == lastText) done()
            else {
                lastText = text
                forward.translate(text).addOnCompleteListener { translated ->
                    if (version == generation) {
                        source.text = text
                        if (translated.isSuccessful) {
                            shownText = text
                            shownTranslation = translated.result
                            caption.text = shownTranslation
                        } else {
                            shownText = ""
                            lastText = ""
                            caption.text = "번역 모델 준비 후 다시 시도해 주세요."
                        }
                    }
                    done()
                }
            }
        }
    }

    private fun scrollPage(): LinearLayout {
        val scroll = ScrollView(this)
        body.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            scroll.addView(this)
        }
    }

    private fun field(parent: LinearLayout, hintText: String, value: String = "") = EditText(this).apply {
        hint = hintText
        setText(value)
        textSize = 16f
        typeface = font
        isSaveEnabled = false
        parent.addView(this)
    }

    private fun inputPage() {
        switchPage("input")
        sessionField()
        val form = scrollPage()
        val input = field(form,"한국어를 입력하세요")
        val output = label(form,"",20)
        var request = 0
        input.doAfterTextChanged {
            request++
            output.text = ""
        }
        action(row(form),"영어로 번역") {
            val text = input.text.toString().trim()
            if (!ready || text.isEmpty()) return@action toast("모델과 입력 내용을 확인해 주세요.")
            val ticket = ++request
            reverse.translate(text).addOnCompleteListener(this) {
                if (ticket == request) output.text = if (it.isSuccessful) it.result else "번역 실패"
            }
        }
        action(row(form),"이 질문에 대한 답변 듣기") {
            if (ListeningService.active || input.text.isBlank() || !ready) return@action toast("입력과 듣기 상태를 확인하세요.")
            ListeningService.turn++
            ListeningService.question = input.text.toString()
            ListeningService.answer = ""
            ListeningService.visit = visitName()
            talk = true
            korean = false
            voicePage()
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun visitName() = title.text.toString().trim().ifBlank { defaultSession() }
    private fun conversation() {
        if (ListeningService.active) return toast("듣기 중지 후 검토하세요.")
        val visit = ListeningService.visit.takeIf { ListeningService.question.isNotBlank() || ListeningService.answer.isNotBlank() } ?: visitName()
        val token = ListeningService.turn
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val question = field(panel,"핵심 질문",ListeningService.question)
        val answer = field(panel,"답변 요지 · 없으면 비워 두세요",ListeningService.answer)
        android.app.AlertDialog.Builder(this).setTitle("문답 확인 · $visit").setView(ScrollView(this).apply { addView(panel) })
            .setNegativeButton("취소",null).setPositiveButton("다음") { _,_ ->
                val q = question.text.toString().trim()
                val a = answer.text.toString().trim()
                if (q.isBlank()) toast("질문을 입력하세요.") else records.edit(visit,"$q\n$a") { tags ->
                    records.save(visit,"문답",q,a,tags) {
                        if (!ListeningService.active && ListeningService.turn == token) {
                            ListeningService.clearConversation()
                        }
                    }
                }
            }.show()
    }

    private fun saveImage() {
        val image = captured ?: return toast("화면을 고정하거나 앨범을 열어 주세요.")
        if (shownText.isBlank() || imageSaved) return toast("새 번역이 준비되면 저장할 수 있습니다.")
        val visit = visitName()
        val original = shownText
        val result = shownTranslation
        val version = generation
        records.edit(visit,"$original\n$result") { tags ->
            imageSaved = true
            val time = System.currentTimeMillis()
            imageWorker.execute {
                val ok = runCatching {
                    val scale = minOf(1f, 1200f / maxOf(image.width,image.height))
                    val small = image.scale(maxOf(1, (image.width * scale).toInt()), maxOf(1, (image.height * scale).toInt()))
                    val bytes = java.io.ByteArrayOutputStream()
                    check(small.compress(android.graphics.Bitmap.CompressFormat.JPEG,78,bytes))
                    Journal(applicationContext).use { it.save(time,visit,"사진",original,result,tags,bytes.toByteArray()) }
                }.isSuccess
                runOnUiThread {
                    if (generation == version) imageSaved = ok
                    toast(if (ok) "축소 사진과 번역을 저장했습니다." else "사진 저장 실패")
                }
            }
        }
    }

    private fun recordsPage() {
        switchPage("history")
        records.open()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("history", page == "history")
        records.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    private fun defaultSession() = "현장 " + LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
    private fun dp(size: Int) = (resources.displayMetrics.density * size).toInt()
    private fun weighted() = LinearLayout.LayoutParams(0, -2, 1f)
    private fun row(parent: LinearLayout) = LinearLayout(this).also { it.gravity = Gravity.CENTER; parent.addView(it) }
    private fun label(parent: LinearLayout, value: String, size: Int) = TextView(this).apply {
        text = value
        typeface = font
        textSize = size.toFloat()
        if (size == 20) {
            fun fit() {
                if (width <= paddingLeft + paddingRight) return
                val probe = android.text.TextPaint(paint)
                val best = (20 downTo 18).firstOrNull { sp ->
                    probe.textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,sp.toFloat(),resources.displayMetrics)
                    android.text.StaticLayout.Builder.obtain(text,0,text.length,probe,width-paddingLeft-paddingRight)
                        .build().lineCount <= 3
                } ?: 18
                textSize = best.toFloat()
            }
            doAfterTextChanged { fit() }
            addOnLayoutChangeListener { _,l,_,r,_,oldL,_,oldR,_ -> if (r-l != oldR-oldL) fit() }
        }
        setTextColor(Color.rgb(27, 44, 43))
        setPadding(dp(4), dp(6), dp(4), dp(6))
        parent.addView(this)
    }
    private fun action(parent: LinearLayout, name: String, click: () -> Unit) = Button(this).apply {
        text = name
        typeface = font
        textSize = 14f
        isAllCaps = false
        parent.addView(this, weighted())
        setOnClickListener { click() }
    }
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    override fun onStart() {
        super.onStart()
        handler.removeCallbacks(tick)
        handler.post(tick)
    }
    override fun onStop() { handler.removeCallbacks(tick); super.onStop() }
    override fun onDestroy() {
        generation++
        imageWorker.shutdown()
        records.close()
        if (reader.isInitialized()) reader.value.close()
        forward.close()
        reverse.close()
        super.onDestroy()
    }
}
