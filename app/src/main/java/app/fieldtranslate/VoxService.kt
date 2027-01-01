package app.fieldtranslate

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.*
import com.k2fsa.sherpa.onnx.*
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

internal fun voxReady(root: File) = mapOf("encoder.onnx" to 843263L, "decoder.onnx" to 431829L,
    "tokenizer.json" to 15722628L, "shared_weights.data" to 468433584L).all { (name,size) ->
    File(root,"vox/$name").length() == size
}

// Separate, non-exported process: the native MT and speech runtimes need different ORT ABIs.
// Only the current English sentence crosses this boundary. No recording or journal access.
class VoxService : Service() {
    private val thread = HandlerThread("translation")
    private lateinit var handler: Handler
    private var model: OfflineMachineTranslation? = null

    override fun onCreate() {
        super.onCreate()
        thread.start()
        handler = Handler(thread.looper) { msg ->
            val text = msg.data.getString("sentence").orEmpty()
            val reply = Message.obtain().apply { arg1 = msg.arg1 }
            val answer = runCatching {
                check(text.length <= 2048)
                val mt = model ?: openModel().also { model = it }
                if (text.isEmpty()) "ready" else {
                    val stream = mt.createStream()
                    try {
                        stream.setSourceText(text)
                        val translated = mt.translateStream(stream)
                        check(translated.complete && translated.error.isEmpty() && !translated.cancelled)
                        translated.text.trim()
                    } finally { stream.release() }
                }
            }
            reply.data = Bundle().apply {
                putString("answer",answer.getOrNull())
                putString("status",answer.exceptionOrNull()?.javaClass?.simpleName)
            }
            runCatching { msg.replyTo.send(reply) }
            true
        }
    }

    private fun openModel(): OfflineMachineTranslation {
        val root = offlineDir(this)
        check(voxReady(root))
        fun path(name: String) = File(root,"vox/$name").absolutePath
        return OfflineMachineTranslation(config=OfflineMachineTranslationConfig(
            model=OfflineMachineTranslationModelConfig(
                voxnexus=OfflineMachineTranslationVoxNexusModelConfig(
                    path("encoder.onnx"),path("decoder.onnx"),path("tokenizer.json")),
                numThreads=2),
            sourceLanguage="eng_Latn",targetLanguage="kor_Hang",maxNewTokens=96))
    }

    override fun onBind(intent: Intent) = Messenger(handler).binder
    override fun onDestroy() {
        handler.post { model?.release(); model = null }
        thread.quitSafely()
        super.onDestroy()
    }
}

// Used only on the serial translation worker. Do not queue new requests behind an expired
// native decoder. Results from a previous session are matched to the original request.
internal class VoxClient(context: Context) : ServiceConnection, AutoCloseable {
    private val app = context.applicationContext as android.app.Application
    private val connected = ArrayBlockingQueue<Messenger>(1)
    private val replies = ArrayBlockingQueue<Pair<Int,Bundle>>(2)
    @Volatile private var number = 0
    private val inbox = Messenger(Handler(Looper.getMainLooper()) {
        replies.offer(it.arg1 to it.data)
        true
    })
    init {
        check(app.bindService(Intent(app,VoxService::class.java),this,Context.BIND_AUTO_CREATE))
    }
    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        connected.clear()
        connected.offer(Messenger(service))
    }
    override fun onServiceDisconnected(name: ComponentName) {
        connected.clear()
        replies.offer(number to Bundle.EMPTY)
    }
    override fun close() = app.unbindService(this)

    fun request(sentence: String, expired: () -> Boolean = { false }): String? {
        val start = SystemClock.elapsedRealtime()
        while (connected.peek() == null) {
            if (expired() || SystemClock.elapsedRealtime()-start > 6000) return null
            Thread.sleep(20)
        }
        if (expired()) return null
        val id = ++number
        replies.clear()
        val service = connected.peek() ?: return null
        service.send(Message.obtain().apply {
            arg1 = id
            replyTo = inbox
            data = Bundle().apply { putString("sentence",sentence) }
        })
        // The caption timer is independent. Hold the worker until this request drains.
        while (SystemClock.elapsedRealtime()-start < 15000) {
            val (which,data) = replies.poll(150,TimeUnit.MILLISECONDS) ?: continue
            if (which == id) return data.getString("answer")?.takeIf { it.isNotBlank() }
        }
        return null
    }
}
