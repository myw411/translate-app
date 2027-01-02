package app.fieldtranslate

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.*
import android.view.Gravity
import android.view.ScaleGestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.lifecycle.Lifecycle
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.time.LocalDate
import java.util.concurrent.Executors

internal class CameraPage(
    private val activity: ComponentActivity,
    private val body: LinearLayout,
    private val translator: Translator,
    private val records: RecordPages,
    private val ready: () -> Boolean,
    private val visit: () -> String,
    private val sessionField: () -> Unit,
    private val returnTo: (Long,LocalDate) -> Unit
) : Ui(activity) {
    private val reader = lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val worker = Executors.newSingleThreadExecutor()
    private val main = ContextCompat.getMainExecutor(activity)
    private var device: ProcessCameraProvider? = null
    @Volatile private var version = 0
    private var open = false
    private var live = false
    private var permissionPending = false
    private var waitingForResume = false
    private var picking = false
    private var selecting = false
    private var original: Bitmap? = null
    private var snapshot: Bitmap? = null
    private var entry: Entry? = null
    private var replacement = false
    private var text = ""
    private var translation = ""
    private var lastRead = ""
    private lateinit var caption: TextView
    private lateinit var source: TextView
    private lateinit var save: Button
    private lateinit var panel: LinearLayout
    private var translationRunning = false
    private var keepNames = true
    private var verifyWords = emptySet<String>()
    private var passage = false
    private var recognizedLines = emptyList<PrintedLine>()
    private var selection: PhotoPlan? = null
    private lateinit var photoHeading: TextView
    private val photoTitle get() = if (entry == null) "사진 번역" else "사진 다시 읽기"

    private val permission = activity.activityResultRegistry.register(
        "camera-permission",activity,ActivityResultContracts.RequestPermission()
    ) { allowed ->
        if (!open || !permissionPending) return@register
        permissionPending = false
        if (allowed) {
            waitingForResume = true
            resume()
        } else toast("카메라 권한 없이도 앨범 사진을 번역할 수 있습니다.")
    }

    private val picker = activity.activityResultRegistry.register(
        "single-photo",activity,ActivityResultContracts.GetContent()
    ) { uri ->
        if (!picking || !open) return@register
        picking = false
        if (uri == null) { cancelOrOff(); return@register }
        val ticket = ++version
        readBitmap(ticket) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(activity.contentResolver,uri)) { decoder,info,_ ->
                val scale = minOf(1.0,2800.0 / maxOf(info.size.width,info.size.height))
                decoder.setTargetSize(maxOf(1,(info.size.width*scale).toInt()),maxOf(1,(info.size.height*scale).toInt()))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }
    }

    private fun readBitmap(ticket: Int, read: () -> Bitmap) {
        body.removeAllViews()
        label(body,"사진을 불러오는 중…")
        worker.execute {
            val result = runCatching(read)
            activity.runOnUiThread {
                if (version == ticket && open) result.onSuccess {
                    replacement = true
                    original = it
                    still(it)
                }.onFailure { toast("사진을 열 수 없습니다."); cancelOrOff() }
            }
        }
    }

    private fun stopCamera() {
        version++
        live = false
        body.keepScreenOn = false
        device?.unbindAll()
        device = null
    }

    fun leave() {
        stopCamera()
        permissionPending = false
        waitingForResume = false
        picking = false
        selecting = false
        open = false
        original = null
        snapshot = null
        entry = null
        recognizedLines = emptyList()
        selection = null
        verifyWords = emptySet()
        text = ""
        translation = ""
        lastRead = ""
        if (::save.isInitialized) save.setOnClickListener(null)
        if (::panel.isInitialized) panel.removeAllViews()
        if (::source.isInitialized) { source.text = ""; caption.text = "" }
    }

    fun close() {
        leave()
        if (reader.isInitialized()) reader.value.close()
        worker.shutdown()
    }

    fun resume() {
        if (open && waitingForResume && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            waitingForResume = false
            if (activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) start()
            else toast("카메라 권한을 확인해 주세요.")
        }
    }

    fun suspendLive() { if (live) off() }
    fun stop() {
        waitingForResume = false
        permissionPending = false
        suspendLive()
    }

    fun show(saved: Entry? = null, photo: Bitmap? = null) {
        open = true
        entry = saved
        replacement = false
        when {
            photo != null -> {
                original = photo
                snapshot = photo
                crop()
            }
            saved != null -> pick()
            else -> off()
        }
    }

    private fun cancelOrOff() {
        val current = entry
        if (current != null) returnTo(current.id,LocalDate.parse(current.time.take(10))) else off()
    }

    fun back(): Boolean {
        if (selecting && snapshot != null) {
            if (entry != null && !replacement) cancelOrOff() else still(requireNotNull(snapshot))
        } else if (entry != null || live || snapshot != null) cancelOrOff() else return false
        return true
    }

    private fun pick() {
        stopCamera()
        picking = true
        try { picker.launch("image/*") } catch (_: android.content.ActivityNotFoundException) {
            picking = false
            toast("사진 선택 앱을 찾을 수 없습니다.")
            cancelOrOff()
        }
    }

    private fun off() {
        leave()
        open = true
        body.removeAllViews()
        heading(body,"카메라")
        gap(body)
        val empty = column().apply {
            gravity = Gravity.CENTER
            background = box(0xfff5f8fc.toInt())
        }
        body.addView(empty,stretch())
        label(empty,"카메라가 꺼져 있어요",18,true).apply {
            gravity = Gravity.CENTER
            setCompoundDrawablesWithIntrinsicBounds(null,LineIcon(Icon.OFF,Ink.blue,dp(42)),null,null)
            compoundDrawablePadding = dp(16)
        }
        label(empty,"화면을 떠나면 자동으로 꺼집니다.",14,false,Ink.soft).gravity = Gravity.CENTER
        gap(body,14)
        button(body,"카메라 켜기",true,Icon.CAMERA) {
            if (activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                waitingForResume = true
                resume()
            } else {
                permissionPending = true
                permission.launch(Manifest.permission.CAMERA)
            }
        }
        gap(body,8)
        button(body,"앨범에서 사진 선택",icon=Icon.PHOTO) { pick() }
        label(body,"선택한 사진만 불러옵니다.",13,false,Ink.soft).gravity = Gravity.CENTER
    }

    private fun captions(height: Int) {
        selection = null
        passage = false
        keepNames = true
        recognizedLines = emptyList()
        verifyWords = emptySet()
        panel = scroller(body,height)
        caption = label(panel,"영문을 화면에 맞춰 주세요.",18,true)
        if (live) fit(caption,18,16) else {
            caption.typeface = normal
            caption.setLineSpacing(dp(4).toFloat(),1f)
        }
        source = label(panel,"",14,false,Ink.soft)
        text = ""
        translation = ""
        lastRead = ""
        translationRunning = false
    }

    @androidx.annotation.OptIn(ExperimentalGetImage::class)
    private fun start() {
        val ticket = ++version
        live = true
        body.keepScreenOn = true
        body.removeAllViews()
        val header = row(body)
        heading(header,"카메라")
        button(header,"카메라 끄기",compact=true) { off() }
        sessionField()
        gap(body,6)
        val preview = PreviewView(ctx).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
        body.addView(preview,stretch())
        captions(112)
        val controls = row(body)
        button(controls,"사진 선택") { pick() }
        val capture = button(controls,"촬영 후 번역",true) {}
        capture.isEnabled = false
        gap(body,6)
        val provider = ProcessCameraProvider.getInstance(ctx)
        provider.addListener({
            if (!live || version != ticket) return@addListener
            runCatching {
                val cam = provider.get()
                device = cam
                val stream = Preview.Builder().build().also { it.surfaceProvider = preview.surfaceProvider }
                val resolution = ResolutionStrategy(android.util.Size(1280,720),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
                val frames = ImageAnalysis.Builder()
                    .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(resolution).build())
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                val photo = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(
                        ResolutionStrategy(android.util.Size(2560,1920),ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                    ).build()).build()
                var last = 0L
                frames.setAnalyzer(main) { frame ->
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (ticket != version || now-last < 700 || translationRunning) frame.close()
                    else {
                        last = now
                        val image = runCatching { InputImage.fromMediaImage(requireNotNull(frame.image),frame.imageInfo.rotationDegrees) }.getOrNull()
                        if (image == null) frame.close() else recognize(image,ticket) { frame.close() }
                    }
                }
                val binding = cam.bindToLifecycle(activity,CameraSelector.DEFAULT_BACK_CAMERA,stream,frames,photo)
                gestures(preview,binding)
                capture.isEnabled = true
                capture.setOnClickListener {
                    if (version != ticket || !live) return@setOnClickListener
                    capture.isEnabled = false
                    caption.text = "촬영 중…"
                    photo.takePicture(main,object: ImageCapture.OnImageCapturedCallback() {
                        override fun onError(exception: ImageCaptureException) {
                            if (ticket != version) return
                            capture.isEnabled = true
                            caption.text = "촬영하지 못했습니다. 다시 시도하세요."
                        }
                        override fun onCaptureSuccess(image: ImageProxy) {
                            if (ticket != version || !live) { image.close(); return }
                            // Detach the compressed bytes before unbinding the camera.
                            val rotation = image.imageInfo.rotationDegrees
                            val bytes = try {
                                val buffer = image.planes[0].buffer
                                ByteArray(buffer.remaining()).also { buffer.get(it) }
                            } finally { image.close() }
                            stopCamera()
                            readBitmap(version) {
                                val opt = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                BitmapFactory.decodeByteArray(bytes,0,bytes.size,opt)
                                opt.inJustDecodeBounds = false
                                while (maxOf(opt.outWidth,opt.outHeight)/opt.inSampleSize.coerceAtLeast(1) > 3400) {
                                    opt.inSampleSize = opt.inSampleSize.coerceAtLeast(1)*2
                                }
                                val raw = requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,opt))
                                if (rotation == 0) raw else Bitmap.createBitmap(raw,0,0,raw.width,raw.height,
                                    Matrix().apply { postRotate(rotation.toFloat()) },true)
                            }
                        }
                    })
                }
            }.onFailure { off(); toast("카메라를 열지 못했습니다. 사진 선택을 이용하세요.") }
        },main)
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun gestures(view: PreviewView, camera: androidx.camera.core.Camera) {
        var scaling = false
        val pinch = ScaleGestureDetector(ctx,object: ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                scaling = true
                val zoom = camera.cameraInfo.zoomState.value ?: return false
                camera.cameraControl.setZoomRatio((zoom.zoomRatio*detector.scaleFactor)
                    .coerceIn(zoom.minZoomRatio,zoom.maxZoomRatio))
                return true
            }
        })
        view.setOnTouchListener { _,event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) scaling = false
            pinch.onTouchEvent(event)
            if (!scaling && event.actionMasked == MotionEvent.ACTION_UP) {
                val point = view.meteringPointFactory.createPoint(event.x,event.y)
                camera.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
                view.performClick()
            }
            true
        }
    }
    private fun crop() {
        val image = original ?: return
        version++
        selecting = true
        body.removeAllViews()
        val top = row(body)
        heading(top,"번역할 영역 선택")
        button(top,"취소",compact=true) { back() }
        val region = RegionView(ctx,image)
        body.addView(region,stretch())
        label(body,"모서리나 테두리를 끌어 필요한 글자만 선택하세요.",14,false,Ink.soft)
        val actions = row(body)
        button(actions,"전체 읽기") { still(image) }
        button(actions,"선택 영역 읽기",true) {
            val rect = region.selected()
            val selected = Bitmap.createBitmap(image,rect.left,rect.top,rect.width(),rect.height())
            still(selected)
        }
        gap(body,6)
    }

    private fun still(image: Bitmap) {
        val ticket = ++version
        selecting = false
        snapshot = image
        body.removeAllViews()
        val header = row(body)
        photoHeading = heading(header,photoTitle)
        button(header,if (entry == null) "닫기" else "기록으로",compact=true) { cancelOrOff() }
        if (entry == null) sessionField()
        val photo = ImageView(ctx).apply {
            setBackgroundColor(Color.rgb(20,30,44))
            setImageBitmap(image)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        body.addView(photo,stretch())
        val actions = row(body)
        button(actions,"영역 선택",compact=true) { crop() }
        button(actions,"원문 수정",compact=true) { correct() }
        button(actions,"결과 펼치기",compact=true) {
            val panel = column().apply { setPadding(dp(20),dp(8),dp(20),dp(8)) }
            if (translationRunning || translation.isBlank()) {
                label(panel,caption.text.toString(),17)
                label(panel,text,15).setTextIsSelectable(true)
            } else photoPanel(panel,photoReading(text,translation))
            AlertDialog.Builder(activity).setView(ScrollView(ctx).apply { addView(panel) })
                .setPositiveButton("닫기",null).show()
        }
        captions(150)
        val footer = row(body)
        if (entry == null) button(footer,"다시 촬영") {
            off()
            if (activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                waitingForResume = true
                resume()
            } else {
                permissionPending = true
                permission.launch(Manifest.permission.CAMERA)
            }
        } else button(footer,"취소") { cancelOrOff() }
        save = button(footer,if (entry == null) "기록 저장" else "수정 내용 확인",true) {
            if (text.isBlank() || translationRunning) return@button
            val target = entry
            if (target == null) {
                records.create(visit(),"사진",text,translation,image) { save.isEnabled = false; save.text = "저장됨" }
            } else {
                records.editPhoto(target.copy(original=text,result=translation,hasPhoto=true),
                    image.takeIf { replacement }) { day -> returnTo(target.id,day) }
            }
        }
        save.isEnabled = false
        gap(body,6)
        caption.text = "영어 글자를 읽는 중…"
        val largest = maxOf(image.width,image.height)
        if (largest in 1..1100) {
            val factor = minOf(2f,1700f/largest)
            val scaled = image.scale((image.width*factor).toInt(),(image.height*factor).toInt())
            recognize(InputImage.fromBitmap(scaled,0),ticket) {}
        } else recognize(InputImage.fromBitmap(image,0),ticket) {}
    }

    private fun correct() {
        val container = column().apply { setPadding(dp(16),0,dp(16),0) }
        label(container,"지문은 문장별로, 표지·메뉴는 줄별로 번역합니다. 잘못 읽은 철자를 고쳐 주세요.",14,false,Ink.soft)
        if (verifyWords.isNotEmpty()) {
            label(container,"두 번 읽었을 때 달랐던 단어",14,true,Ink.blue)
            label(container,verifyWords.joinToString(" · ",limit=14),15)
        }
        val prose = CheckBox(ctx).apply {
            text = "긴 지문으로 읽기"
            isChecked = passage
            container.addView(this)
        }
        val preserve = CheckBox(ctx).apply {
            text = "영문 이름 유지 (자동 추정)"
            isChecked = keepNames
            container.addView(this)
        }
        var focus = selection
        val input = field(container,"영어 원문",focus?.prepared ?: text)
        var initial = input.text.toString()
        var extra = focus?.extra.orEmpty()
        if (extra.isNotEmpty()) {
            val all = button(container,"주변 글자도 번역하기") {}
            all.setOnClickListener {
                input.append("\n" + extra)
                extra = ""
                all.isEnabled = false
            }
        }
        prose.setOnCheckedChangeListener { _,enabled ->
            preserve.isChecked = !enabled
            if (extra.isEmpty() && recognizedLines.isNotEmpty() && input.text.toString() == initial) {
                focus = PhotoPlan(layoutText(recognizedLines,enabled))
                initial = requireNotNull(focus).prepared
                input.setText(initial)
            }
        }
        val dialog = AlertDialog.Builder(activity).setTitle("원문 수정")
            .setView(ScrollView(ctx).apply { addView(container) })
            .setNegativeButton("취소",null).setPositiveButton("다시 번역",null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (input.text.isBlank()) { input.error = "원문을 입력하세요"; return@setOnClickListener }
            dialog.dismiss()
            if (initial != input.text.toString()) {
                recognizedLines = emptyList()
                verifyWords = emptySet()
            }
            passage = prose.isChecked
            keepNames = preserve.isChecked
            selection = if (input.text.toString() == initial && focus != null) focus
                else PhotoPlan(input.text.toString().trim(),extra,automatic=false)
            photoHeading.text = if (passage) "지문 번역" else photoTitle
            translate(requireNotNull(selection).stored,++version)
        }
    }

    private fun layoutText(lines: List<PrintedLine>, prose: Boolean): String =
        (if (prose) passageParagraphs(lines) else paragraphs(lines)).joinToString("\n")

    private fun recognize(image: InputImage,ticket: Int,done: () -> Unit) {
        val task = runCatching { reader.value.process(image) }.getOrNull()
        if (task == null) {
            caption.text = "글자 인식을 시작하지 못했습니다."
            done()
            return
        }
        task.addOnCompleteListener { result ->
            done()
            if (ticket != version) return@addOnCompleteListener
            val reading = result.takeIf { it.isSuccessful }?.result
            val rows = readings(reading,!live)
            val lines = rows.map { it.line }
            val photo = snapshot
            if (!live && photo != null && rows.size <= 120 && isPassage(lines)) {
                caption.text = "영어 지문을 다시 확인하는 중…"
                verify(photo,rows,ticket)
            } else showReading(lines,ticket,reading == null)
        }
    }

    private fun readings(result: com.google.mlkit.vision.text.Text?,detail: Boolean): List<LineRead> =
        result?.textBlocks.orEmpty().flatMapIndexed { i,block ->
            block.lines.map { line ->
                val bounds = line.boundingBox ?: Rect()
                val printed = PrintedLine(line.text,bounds.left,bounds.top,bounds.height(),i)
                val words = if (detail) line.elements.map { WordRead(it.text,it.confidence) } else emptyList()
                LineRead(printed,words,if (detail) line.angle else 0f)
            }
        }

    /** A temporary, bounded copy for OCR. Never replaces the display, source or saved JPEG. */
    private fun contrastCopy(image: Bitmap,angle: Float): Bitmap {
        val edge = maxOf(image.width,image.height)
        val factor = minOf(1.4f,1660f/edge)
        val w = maxOf(1,(image.width*factor).toInt())
        val h = maxOf(1,(image.height*factor).toInt())
        val margin = (edge*factor*kotlin.math.abs(Math.sin(Math.toRadians(angle.toDouble())))/2).toInt()+2
        val copy = createBitmap(w+margin*2,h+margin*2)
        val canvas = Canvas(copy)
        canvas.drawColor(Color.WHITE)
        canvas.rotate(-angle,copy.width/2f,copy.height/2f)
        val gray = floatArrayOf(.54f,1.06f,.2f,0f,-105f)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(gray+gray+gray+floatArrayOf(0f,0f,0f,1f,0f))
        }
        canvas.drawBitmap(image,null,Rect(margin,margin,w+margin,h+margin),paint)
        return copy
    }

    private fun verify(image: Bitmap,first: List<LineRead>,ticket: Int) {
        worker.execute {
            val copy = runCatching { contrastCopy(image,pageAngle(first)) }.getOrNull()
            main.execute render@{
                if (ticket != version) return@render
                val task = copy?.let { runCatching { reader.value.process(InputImage.fromBitmap(it,0)) }.getOrNull() }
                if (task == null) {
                    showReading(first.map { it.line },ticket)
                    return@render
                }
                task.addOnCompleteListener { result ->
                    if (ticket != version) return@addOnCompleteListener
                    val second = readings(result.takeIf { it.isSuccessful }?.result,true)
                    val reviewed = reviewPassage(first,second)
                    verifyWords = reviewed.verify
                    showReading(reviewed.lines,ticket)
                }
            }
        }
    }

    private fun showReading(lines: List<PrintedLine>,ticket: Int,failed: Boolean = false) {
        if (!live) {
            recognizedLines = lines
            passage = isPassage(lines)
            selection = photoPlan(lines,passage)
            if (selection?.extra?.isNotEmpty() == true) passage = true
            keepNames = !passage
            photoHeading.text = if (passage) "지문 번역" else photoTitle
        }
        val current = selection?.stored ?: layoutText(lines,passage)
        if (current.isEmpty()) {
            caption.text = if (failed) "글자를 읽지 못했습니다. 다시 시도하세요."
                else if (live) "영어 글자에 초점을 맞춰 주세요."
                else "영어 글자를 찾지 못했어요. 영역을 선택하거나 원문을 입력하세요."
            lastRead = ""
            text = ""
            translation = ""
            source.text = ""
            return
        }
        if (!live || lastRead != current) translate(current,ticket)
    }

    fun modelReady() {
        if (open && !selecting && text.isNotBlank() && !translationRunning && translation.isBlank()) translate(text,version)
    }

    private fun translate(value: String,ticket: Int) {
        text = value
        translation = ""
        lastRead = value
        source.text = text
        translationRunning = false
        if (!live) save.isEnabled = false
        if (!ready()) {
            caption.text = "번역 모델 준비 중 · 인식한 원문을 확인하세요."
            if (!live) save.isEnabled = true
            return
        }
        val inputText = if (live) value else selection?.prepared ?: value
        val units = translationUnits(inputText,passage)
        val answers = mutableListOf<String>()
        val cache = mutableMapOf<String,String>()
        val count = if (live) minOf(units.size,5) else units.size
        translationRunning = true
        val deadline = android.os.SystemClock.elapsedRealtime()+15000L
        if (!live) caption.text = "기기에서 번역 중…"
        fun next(i: Int) {
            if (ticket != version) return
            if (i == count) {
                translation = answers.joinToString(if (live) "\n" else "\n\n")
                if (!live) {
                    val reading = photoReading(text,translation)
                    caption.text = reading.preview.ifBlank { translation }
                    source.text = if (reading.extra.isEmpty()) "결과 펼치기에서 원문 확인" else "주변 글자 분리 · 결과 펼치기에서 확인"
                } else caption.text = if (units.size>count) ctx.getString(R.string.ocr_short,translation) else translation
                translationRunning = false
                if (!live) save.isEnabled = true
                return
            }
            val phrase = units[i]
            val cached = cache[phrase]
            if (cached != null) {
                answers.add(cached)
                main.execute { next(i+1) }
                return
            }
            val masked = if (keepNames) protectNames(phrase) else ProtectedPhrase(phrase,emptyList())
            fun accept(answer: String) {
                cache[phrase] = answer
                answers.add(answer)
                if (!live && i%3 == 0) caption.text = ctx.getString(R.string.ocr_working,answers.joinToString("\n"))
                next(i+1)
            }
            if (!live) {
                val draft: ((String) -> Unit)? = if (i != 0) null else { line ->
                    main.execute {
                        if (ticket == version && translationRunning && answers.isEmpty())
                            caption.text = ctx.getString(R.string.photo_draft,line)
                    }
                }
                Translations.photo(ctx,translator,phrase,masked,deadline,draft) { ticket != version }
                    .addOnCompleteListener { result ->
                        if (ticket != version) return@addOnCompleteListener
                        accept(if (result.isSuccessful) result.result.saved() else "[번역 실패 · 원문 확인] $phrase")
                    }
                return
            }
            fun request(input: ProtectedPhrase) {
                Translations.translate(ctx,translator,false,input.input).addOnCompleteListener { result ->
                    if (ticket != version) return@addOnCompleteListener
                    if (result.isSuccessful) {
                        val restored = input.restore(result.result)
                        if (restored == null) {
                            request(ProtectedPhrase(phrase,emptyList()))
                            return@addOnCompleteListener
                        }
                        accept(restored)
                    } else {
                        translationRunning = false
                        lastRead = ""
                        caption.text = "번역에 실패했습니다. 원문을 확인하고 다시 번역하세요."
                        if (!live) save.isEnabled = true
                    }
                }
            }
            request(masked)
        }
        next(0)
    }
}
