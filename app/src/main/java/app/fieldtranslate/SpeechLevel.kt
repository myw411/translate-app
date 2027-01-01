package app.fieldtranslate

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 16 kHz mono. Never gate a frame. Limit amplification by peak and background level. */
internal class SpeechLevel(private val trackNoise: Boolean = false) {
    private var background = 0.0
    private var stationary = 0
    private var gain = 1.0
    private var hold = 0
    private var floor = 5.0
    private var active = 0
    fun process(pcm: ShortArray, size: Int) {
        require(size in 0..pcm.size)
        if (size == 0) return
        var squares = 0.0
        var peak = 1
        for (i in 0 until size) {
            val x = pcm[i].toInt()
            squares += x.toDouble()*x
            peak = maxOf(peak,abs(x))
        }
        val rms = sqrt(squares/size)
        // Constant low-level room noise alone must not keep the gain at its maximum.
        // Preserve the old response on a quiet transient, even after a long silence.
        if (trackNoise) {
            if (background < 1 || abs(rms-background) > maxOf(2.0,background*0.22)) {
                stationary = 0
                background = rms
            } else {
                background += (rms-background)*0.1
                stationary += size
            }
        }
        floor += (rms-floor) * if (rms < floor) 0.45 else 0.025
        floor = floor.coerceIn(3.0,120.0)
        // A normal syllable keeps the following consonants at unity for one second.
        if (peak >= 2600 || rms >= 450) {
            hold = 16000
            active = 0
        }
        if (hold > 0) {
            hold -= size
            gain = 1.0
            return
        }
        if (rms > maxOf(6.0, floor*1.35)) active = 8000
        val limit = (28000.0/peak).coerceIn(1.0,24.0)
        val target = when {
            active <= 0 -> 1.0
            trackNoise && stationary >= 6400 -> minOf(limit, (150.0/background.coerceAtLeast(1.0)).coerceAtLeast(1.0))
            else -> limit
        }
        active = maxOf(0,active-size)
        val from = minOf(gain,limit)
        gain = target
        for (i in 0 until size) {
            val factor = from + (gain-from)*minOf(1.0,(i+1)/160.0)
            pcm[i] = (pcm[i]*factor).roundToInt().coerceIn(-32768,32767).toShort()
        }
    }
}
