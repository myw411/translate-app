package app.fieldtranslate

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.media.*
import android.os.IBinder
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class ListeningService : Service() {
    companion object {
        @Volatile var conversationAllowed = false
        @Volatile var question = ""
        @Volatile var answer = ""
        @Volatile var storageFailed = false
        @Volatile var talk = false
        @Volatile var visit = ""
        @Volatile var koreanInput = false
        @Volatile var turn = 0L
        @Volatile internal var lectureLines: List<LectureLine> = emptyList()
            private set
        @Volatile internal var onCaption: (() -> Unit)? = null
        @Volatile internal var liveFeed: LiveFeed? = null
            private set
        fun clearConversation() {
            if (active) return
            question = ""
            answer = ""
            lectureLines = emptyList()
            liveFeed = null
            caption = "듣기 시작을 누르면 번역이 표시됩니다."
            original = ""
        }
        const val STOP = "app.fieldtranslate.STOP"
        @Volatile var active = false
            private set
        @Volatile var caption = "듣기 시작을 누르면 번역이 표시됩니다."
            private set
        @Volatile var original = ""
            private set
    }

    private val running = AtomicBoolean()
    private val capture = Executors.newSingleThreadExecutor()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == STOP) {
            running.set(false)
            if (!active) stopSelf()
            return START_NOT_STICKY
        }
        if (active) return START_NOT_STICKY
        val requestedTalk = intent.getBooleanExtra("talk",false)
        val selected = Profile.selected(this)
        val korean = intent.getBooleanExtra("korean",false)
        val approval = OnlineGate.take(selected,requestedTalk,korean)
        if (selected.online && !requestedTalk && approval == null) {
            caption = "듣기 중단 · 이번 전송을 직접 확인해 주세요."
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (requestedTalk && !conversationAllowed) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val channel = "listening"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "마이크 사용", NotificationManager.IMPORTANCE_LOW)
        )
        val options = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), options)
        val stop = PendingIntent.getService(this, 1, Intent(this, javaClass).setAction(STOP), options)
        val notification = Notification.Builder(this, channel)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(if (requestedTalk) "대화 · 듣는 중" else if (approval!=null)
                selected.provider+" · PC 경유 음성 전송" else "강의 · 듣는 중").setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "중지", stop).build())
            .build()
        try {
            startForeground(1, notification)
        } catch (_: SecurityException) {
            caption = "마이크 권한을 확인하세요."
            stopSelf(startId)
            return START_NOT_STICKY
        }
        storageFailed = false
        active = true
        running.set(true)
        liveFeed = null
        lectureLines = emptyList()
        original = ""
        caption = if (approval!=null) "PC와 온라인 통역 연결 중…" else "기기 내 음성 모델을 여는 중…"
        koreanInput = korean
        turn++
        val session = intent.getStringExtra("session") ?: "현장 대화"
        talk = requestedTalk
        if (visit != session || !talk) {
            question = ""
            answer = ""
        }
        visit = session
        capture.execute { listen(korean, session,selected,approval) }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun listen(korean: Boolean, session: String,profile: Profile,approval: OnlineConsent?) {
        val client = translator(korean)
        val live = (profile == Profile.LIVE || approval!=null) && !talk && !korean
        val timing = if (live && approval==null) SpeechClock() else null
        val journal = Journal(this)
        val revision = AtomicLong()
        val translation = Executors.newSingleThreadExecutor()
        val archive = Executors.newSingleThreadExecutor()
        val conversation = talk
        val lectureId = if (conversation) "" else java.util.UUID.randomUUID().toString()
        val lectureDay = java.time.LocalDate.now().toString()
        val feed = if (live) LiveFeed { event ->
            archive.execute { runCatching { journal.recordDisplay(lectureId,event) } }
        } else null
        liveFeed = feed
        var pipeline: LecturePipeline? = null
        fun permitted() = running.get() && (!conversation || conversationAllowed)
        val previewBusy = AtomicBoolean()
        var failure: String? = null
        var lastPreview = 0L
        var startedQuestion = false
        var lastTranslation = ""
        var lastSource = ""
        fun archiveLecture(now: Long, text: String, result: String, line: LectureLine? = null) {
            archive.execute {
                runCatching {
                    journal.save(now, session, if (result.isEmpty()) "원문" else "강의", text, result,
                        lecture=LectureStamp(lectureId,lectureDay,profile.ordinal+1,line?.text?.engine.orEmpty(),
                            line?.delayMs ?: -1,line?.joinDelayMs ?: -1,line?.decision.orEmpty()),
                        live=if (live) line else null)
                }.onFailure { storageFailed = true }
            }
        }
        fun submit(text: String, final: Boolean) {
            if (text.isBlank()) return
            original = text
            val now = System.currentTimeMillis()
            val elapsed = android.os.SystemClock.elapsedRealtime()
            if (!final && (elapsed - lastPreview < 950 || !previewBusy.compareAndSet(false, true))) return
            val version = revision.incrementAndGet()
            lastPreview = elapsed
            translation.execute {
                try {
                    if (!final && version != revision.get()) return@execute
                    val result = if (text == lastSource) lastTranslation else {
                        Tasks.await(Translations.translate(this,client,korean,text,profile)).also {
                            lastSource = text
                            lastTranslation = it
                        }
                    }
                    if (final && conversation) {
                        if (korean) {
                            question = if (startedQuestion) "$question $text".takeLast(600) else text
                            startedQuestion = true
                            answer = ""
                        } else answer = (answer + " " + result).trim().takeLast(600)
                    }
                    if (final && !conversation) archiveLecture(now, text, result)
                    if (version == revision.get()) caption = result
                } catch (e: Exception) {
                    caption = "번역 실패 · " + (e.localizedMessage ?: "모델 준비 상태를 확인하세요.")
                    if (final && !conversation) archiveLecture(now, text, "")
                } finally {
                    if (!final) previewBusy.set(false)
                }
            }
        }
        try {
            check(checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            check(profile.available(this)) { "모델을 준비하거나 기존 방식을 선택하세요." }
            if (!permitted()) return
            val hybrid = !conversation && !korean && profile.lecture && !profile.online
            val terms = if (profile.terms && approval==null) loadGlossary(this,live) else null
            if (hybrid) {
                pipeline = LecturePipeline(loadGlossary(this,true),
                    fast = { Tasks.await(client.translate(it),2200,java.util.concurrent.TimeUnit.MILLISECONDS) },
                    review = { input, expired, done -> Translations.review(this,input,expired,done,profile) },
                    display = { lines ->
                        val latest = lines.last()
                        original = latest.source
                        caption = latest.text.body
                        lectureLines = lines
                        feed?.append(latest)
                        onCaption?.invoke()
                    },
                    save = { line -> archiveLecture(line.time,line.source,line.text.saved(),line) },
                    budgetMs=profile.reviewMs,profile=profile,
                    listening={ raw -> if (lectureLines.isEmpty()) {
                        original = raw
                        caption = "문장이 끝나면 번역을 표시합니다."
                    } })
                Translations.warmLecture(this,profile)
            }
            val sink: CaptionSink = pipeline?.let { p -> { raw, final -> p.acceptTimed(raw,final,timing) } } ?: ::submit
            val engine = if (approval==null) speechEngine(this,korean,profile.modern,terms,timing,sink)
                else OnlineLecture.open(profile,"live",approval.code,approval.topic,
                    preview={ feed?.draft=it }) { line ->
                    archiveLecture(line.time,line.source,line.text.saved(),line)
                    original=line.source
                    caption=line.text.body
                    lectureLines=listOf(line)
                    feed?.append(line)
                    onCaption?.invoke()
                }
            engine.use { recognizer ->
                if (!permitted()) return
                val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                check(min > 0) { "마이크 입력 형식을 사용할 수 없습니다." }
                // Keep reading 100 ms at a time, but absorb occasional slow native decoding steps.
                val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 64000))
                val input = SpeechInput(recognizer,live,profile.boost,timing) { feed?.overloaded = true }
                try {
                    if (permitted()) {
                        recorder.startRecording()
                        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "마이크를 시작할 수 없습니다." }
                        caption = if (approval!=null) profile.provider+" · 듣는 중…" else "듣는 중…"
                    }
                    val buffer = ShortArray(1600)
                    val startTick=monotonicMs()
                    var blocks=0
                    while (permitted()) {
                        if (approval!=null && (++blocks>BridgeWire.LIVE_LIMIT*10 ||
                            monotonicMs()-startTick>=BridgeWire.LIVE_LIMIT*1000L)) break
                        val count = recorder.read(buffer, 0, buffer.size)
                        if (approval!=null && !permitted()) break
                        if (conversation && !conversationAllowed) break
                        check(count > 0) { "마이크 입력이 중단되었습니다 ($count)." }
                        input.accept(buffer,count)
                    }
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
                } finally {
                    try { recorder.release() } finally { input.close() }
                }
            }
        } catch (e: Exception) {
            failure = if (approval==null) "듣기 중단 · " + e.localizedMessage
                else "듣기 중단 · PC 시험 코드와 API 연결을 확인하세요."
            feed?.problem=failure
        } finally {
            running.set(false)
            fun closeSession() {
                feed?.finish()
                if (profile == Profile.VOX) Translations.clear()
                client.close()
                archive.execute {
                    journal.close()
                    android.os.Handler(mainLooper).post {
                        if (failure != null) {
                            lectureLines = emptyList()
                            caption = failure
                        }
                        else if (original.isEmpty()) caption = "듣기를 중지했습니다."
                        active = false
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
                archive.shutdown()
            }
            if (pipeline != null) pipeline.finish(::closeSession) else translation.execute(::closeSession)
            translation.shutdown()
        }
    }

    override fun onDestroy() {
        running.set(false)
        capture.shutdown()
        super.onDestroy()
    }
}
