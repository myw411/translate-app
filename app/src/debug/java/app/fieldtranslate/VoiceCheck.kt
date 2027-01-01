package app.fieldtranslate

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.SystemClock
import android.widget.Button
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Only the test build has this screen. No mic start from intents, callbacks or lifecycle events. */
class VoiceCheck : ComponentActivity() {
    private val pool = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean()
    @Volatile private var cancelled = false
    private lateinit var info: TextView
    private lateinit var start: Button
    private lateinit var phrase: TextView
    private var korean = true
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        info.text = if (ok) "준비되시면 시작을 눌러 주세요." else "마이크 권한이 없어 비교하지 않았습니다."
    }
    private val sentence: String get() = if (korean) "스마트 지팡이는 장애물을 감지하지만 피하지는 않습니다."
        else "The smart cane detects obstacles but does not avoid them."
    private fun scores(ko: Boolean) = File(cacheDir,if (ko) "check-ko.tsv" else "check-en.tsv")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        with(Ui(this)) {
            val page = column().apply { setPadding(dp(18),dp(20),dp(18),dp(12)); setBackgroundColor(Ink.white) }
            setContentView(page)
            heading(page,"작은 목소리 비교")
            label(page,"8초 동안 아래 문장만 한 번 작게 읽어 주세요. 원음과 인식문은 저장하거나 전송하지 않습니다.",15,false,Ink.soft)
            gap(page)
            val langs = row(page)
            button(langs,"한국어") { select(true) }
            button(langs,"영어") { select(false) }
            gap(page)
            phrase = label(page,sentence,21,true)
            gap(page)
            info = label(scroller(page),"",15)
            start = button(page,"시작 · 최대 8초",true) {
                if (busy.get()) {
                    cancelled = true
                    info.text = "비교를 취소했습니다."
                    return@button
                }
                if (ListeningService.active) return@button toast("듣기를 먼저 중지해 주세요.")
                if (!Profile.FIELD.available(ctx)) return@button toast("모델 준비가 필요합니다.")
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                    permission.launch(Manifest.permission.RECORD_AUDIO)
                else record()
            }
            button(page,"비교 수치 지우기",compact=true) {
                if (!busy.get()) {
                    scores(false).delete()
                    scores(true).delete()
                    select(korean)
                }
            }
            button(page,"통역으로 돌아가기",compact=true) { finish() }
            select(true)
        }
    }
    private fun select(ko: Boolean) {
        if (busy.get()) return
        korean = ko
        phrase.text = sentence
        info.text = scores(ko).takeIf { it.exists() }?.readText() ?: "조용한 곳에서 시작하세요. 비교에는 수십 초가 걸립니다. 오류율이 낮을수록 정확합니다. 최근 수치만 기기에 남습니다."
    }
    private fun update(text: String) = runOnUiThread {
        if (!cancelled && !isDestroyed) info.text = text
    }
    @SuppressLint("MissingPermission")
    private fun record() {
        if (!busy.compareAndSet(false,true)) return
        cancelled = false
        val ko = korean
        start.text = "취소"
        info.text = "마이크 준비 중…"
        window.decorView.keepScreenOn = true
        pool.execute {
            val pcm = ShortArray(8*16000)
            try {
                val min = AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
                check(min > 0)
                val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,
                    AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,maxOf(16384,min))
                var n = 0
                try {
                    if (cancelled) return@execute
                    mic.startRecording()
                    check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    val until = SystemClock.elapsedRealtime()+8000
                    while (!cancelled && n < pcm.size) {
                        val left = until-SystemClock.elapsedRealtime()
                        if (left <= 0) break
                        update("지금 읽어 주세요 · "+((left+999)/1000)+"초")
                        val got = mic.read(pcm,n,minOf(1600,pcm.size-n),AudioRecord.READ_NON_BLOCKING)
                        check(got >= 0)
                        n += got
                        Thread.sleep(15)
                    }
                } finally { mic.release() }
                if (cancelled) return@execute
                check(n>0)
                val summary = mutableListOf(if (ko) "한국어 · 글자 오류율" else "영어 · 단어 오류율")
                for ((mode,name) in listOf(Profile.ORIGINAL to "기존",Profile.LOUD to "기존 + 보정",
                    Profile.SPEECH to "새 모델",Profile.FIELD to "새 모델 + 보정·용어")) {
                    if (cancelled) return@execute
                    update("마이크 꺼짐 · $name 비교 중\n\n"+summary.joinToString("\n"))
                    val words = mutableListOf<String>()
                    val level = if (mode.boost) SpeechLevel() else null
                    val terms = if (mode.terms) loadGlossary(this) else null
                    speechEngine(this,ko,mode.modern,terms) { text,final -> if (final) words.add(text) }.use { engine ->
                        for (i in 0 until n step 1600) {
                            if (cancelled) return@execute
                            val part = pcm.copyOfRange(i,minOf(n,i+1600))
                            level?.process(part,part.size)
                            engine.accept(part,part.size)
                            part.fill(0)
                        }
                        engine.finish()
                    }
                    val rate = speechError(sentence,words.joinToString(" "),ko)
                    summary += "$name   $rate%" + if (words.isEmpty()) " · 미인식" else ""
                }
                val result = summary.joinToString("\n")
                if (!cancelled) {
                    scores(ko).writeText(result)
                    update(result)
                }
            } catch (_: Exception) {
                update("비교를 마치지 못했습니다. 마이크와 모델 준비 상태를 확인하세요.")
            } finally {
                pcm.fill(0)
                runOnUiThread {
                    busy.set(false)
                    start.text = "시작 · 최대 8초"
                    window.decorView.keepScreenOn = false
                }
            }
        }
    }
    override fun onPause() {
        cancelled = true
        if (busy.get()) info.text = "화면을 떠나 비교를 취소했습니다."
        super.onPause()
    }
    override fun onDestroy() { cancelled = true; pool.shutdown(); super.onDestroy() }
}
