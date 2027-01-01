package app.fieldtranslate

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.media.*
import android.os.IBinder
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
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
        fun clearConversation() {
            if (active) return
            question = ""
            answer = ""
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
            .setContentTitle(if (requestedTalk) "대화 · 듣는 중" else "강의 · 듣는 중").setContentIntent(open)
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
        original = ""
        caption = "기기 내 음성 모델을 여는 중…"
        val korean = intent.getBooleanExtra("korean", false)
        koreanInput = korean
        turn++
        val session = intent.getStringExtra("session") ?: "현장 대화"
        talk = requestedTalk
        if (visit != session || !talk) {
            question = ""
            answer = ""
        }
        visit = session
        capture.execute { listen(korean, session) }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun listen(korean: Boolean, session: String) {
        val client = translator(korean)
        val journal = Journal(this)
        val revision = AtomicLong()
        val translation = Executors.newSingleThreadExecutor()
        val archive = Executors.newSingleThreadExecutor()
        val conversation = talk
        fun permitted() = running.get() && (!conversation || conversationAllowed)
        val previewBusy = AtomicBoolean()
        var failure: String? = null
        var lastPreview = 0L
        var startedQuestion = false
        var lastTranslation = ""
        var lastSource = ""
        fun archiveLecture(now: Long, text: String, result: String) {
            archive.execute {
                runCatching {
                    journal.save(now, session, if (result.isEmpty()) "원문" else "강의", text, result)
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
                        Tasks.await(client.translate(text)).also {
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
            val path = prepareSpeechModel(this, korean)
            if (!permitted()) return
            Model(path.path).use { model ->
                Recognizer(model, 16000f).use { recognizer ->
                    val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                    check(min > 0) { "마이크 입력 형식을 사용할 수 없습니다." }
                    val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 16384))
                    try {
                        if (permitted()) {
                            recorder.startRecording()
                            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "마이크를 시작할 수 없습니다." }
                            caption = "듣는 중…"
                        }
                        val buffer = ShortArray(1600)
                        var previousPartial = ""
                        while (permitted()) {
                            val count = recorder.read(buffer, 0, buffer.size)
                            if (conversation && !conversationAllowed) break
                            check(count > 0) { "마이크 입력이 중단되었습니다 ($count)." }
                            if (recognizer.acceptWaveForm(buffer, count)) {
                                submit(JSONObject(recognizer.result).optString("text"), true)
                                previousPartial = ""
                            } else {
                                val partial = JSONObject(recognizer.partialResult).optString("partial")
                                if (partial != previousPartial) {
                                    submit(partial, false)
                                    previousPartial = partial
                                }
                            }
                        }
                        submit(JSONObject(recognizer.finalResult).optString("text"), true)
                    } finally {
                        recorder.release()
                    }
                }
            }
        } catch (e: Exception) {
            failure = "듣기 중단 · " + e.localizedMessage
        } finally {
            running.set(false)
            translation.execute {
                client.close()
                archive.execute {
                    journal.close()
                    android.os.Handler(mainLooper).post {
                        if (failure != null) caption = failure
                        else if (original.isEmpty()) caption = "듣기를 중지했습니다."
                        active = false
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
                archive.shutdown()
            }
            translation.shutdown()
        }
    }

    override fun onDestroy() {
        running.set(false)
        capture.shutdown()
        super.onDestroy()
    }
}
