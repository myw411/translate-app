package app.fieldtranslate

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** A one-use authorization. It is never saved or included in an Intent. */
internal data class OnlineConsent(val profile: Profile,val code: String,val created: Long = monotonicMs()) {
    fun valid(selected: Profile, talk: Boolean, korean: Boolean, now: Long = monotonicMs()) =
        !talk && !korean && selected.online && selected == profile && code.matches(Regex("[0-9]{10}")) &&
            now-created in 0L..90_000L
}

internal object OnlineGate {
    private val pending = AtomicReference<OnlineConsent?>()
    fun allow(consent: OnlineConsent?) = pending.set(consent)
    fun take(selected: Profile,talk: Boolean,korean: Boolean): OnlineConsent? =
        pending.getAndSet(null)?.takeIf { it.valid(selected,talk,korean) }
}

/** The source and target are two asynchronous streams, not aligned sentence pairs. */
internal class OnlineLines(private val profile: Profile,private val publish: (LectureLine) -> Unit) {
    private val source = StringBuilder()
    private val target = StringBuilder()
    private var since = 0L
    private var id = 0L
    private var time = 0L

    fun delta(original: Boolean,value: String,now: Long) {
        if (value.isEmpty()) return
        if (time==0L) time=System.currentTimeMillis()
        if (original) source.append(value) else {
            if (target.isEmpty()) since=now
            target.append(value)
        }
        flush(now,false)
    }

    fun flush(now: Long,done: Boolean) {
        val body=target.toString().trim()
        if (body.isEmpty() && (!done || source.isBlank())) return
        // Do not split a decimal on an isolated period. Prefer a complete Korean clause.
        val complete=body.lastOrNull() in listOf('?','!','。','？','！') ||
            (body.endsWith('.') && body.getOrNull(body.length-2)?.isDigit()!=true)
        if (!done && !complete && now-since < 1800 &&
            !(body.length>=28 && target.last().isWhitespace())) return
        val original=source.toString().trim()
        source.clear()
        target.clear()
        publish(LectureLine(++id,time,original,CaptionChoice(body,profile.provider,
            if (body.isEmpty()) "끝부분 원문 · 번역 미수신" else "",""),profile.provider,true,
            delayMs=-1,joinDelayMs=-1,decision="STREAM",readyAt=monotonicMs()))
        time=0L
    }
}

internal class OnlineLecture private constructor(private val socket: Socket,
    private val input: DataInputStream, private val output: DataOutputStream,
    profile: Profile, publish: (LectureLine) -> Unit) : FieldSpeech {
    private val lines=OnlineLines(profile,publish)
    private val drained=CountDownLatch(1)
    @Volatile private var error: String?=null
    @Volatile private var stopped=false
    @Volatile var firstKorean=0L
        private set

    private val receiver=Thread({
        try {
            while (true) {
                val event=try { input.readUnsignedByte() } catch (_: SocketTimeoutException) {
                    lines.flush(monotonicMs(),false)
                    continue
                }
                socket.soTimeout=4000
                val data=input.readUTF()
                socket.soTimeout=250
                when (event) {
                    BridgeWire.END -> break
                    BridgeWire.EN,BridgeWire.KO -> {
                        val now=monotonicMs()
                        if (event==BridgeWire.KO && firstKorean==0L && data.isNotBlank()) firstKorean=now
                        lines.delta(event==BridgeWire.EN,data,now)
                    }
                    else -> throw IOException()
                }
            }
        } catch (_: Exception) {
            error="온라인 통역 연결이 끊겼습니다. PC와 사용량을 확인하세요."
        } finally {
            try { lines.flush(monotonicMs(),true) } finally { drained.countDown() }
        }
    },"online-captions").apply { start() }

    override fun accept(samples: ShortArray,count: Int) {
        error?.let { throw IOException(it) }
        check(!stopped && count in 1..1600)
        val bytes=ByteBuffer.allocate((count+count%2)*2).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asShortBuffer().put(samples,0,count)
        output.writeInt(bytes.capacity())
        output.write(bytes.array())
        output.flush()
    }

    override fun finish() {
        if (stopped) return
        stopped=true
        output.writeInt(0)
        output.flush()
        check(drained.await(19,TimeUnit.SECONDS)) { "마지막 자막 수신 시간 초과" }
        error?.let { throw IOException(it) }
    }

    override fun close() {
        socket.close()
        receiver.join()
    }

    companion object {
        fun open(profile: Profile,kind: String,ticket: String,publish: (LectureLine) -> Unit): OnlineLecture {
            require(profile.online)
            val s=Socket()
            try {
                s.connect(InetSocketAddress("127.0.0.1",BridgeWire.PORT),3000)
                s.tcpNoDelay=true
                s.soTimeout=5000
                val input=DataInputStream(s.getInputStream())
                val output=DataOutputStream(s.getOutputStream())
                BridgeWire.connect(input,output,"${profile.ordinal+1}/$kind",ticket)
                s.soTimeout=25000
                val event=input.readUnsignedByte()
                input.readUTF()
                check(event==BridgeWire.READY)
                s.soTimeout=250
                return OnlineLecture(s,input,output,profile,publish)
            } catch (_: Exception) {
                s.close()
                throw IOException("PC 연결, 이번 시험 코드와 API 사용 권한을 확인하세요.")
            }
        }
    }
}
