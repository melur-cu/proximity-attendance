package att.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import att.core.UltrasoundSpec.MIN_SYNC_POWER

/**
 * Phase 0 ultrasound modem. Must match tools/sim/modem.py exactly.
 *
 * Frame: sync tone (150 ms) + 20 data symbols (50 ms, 4-FSK, 2 bits each)
 * carrying a 32-bit payload and CRC-8, then 100 ms of silence.
 */
object UltrasoundSpec {
    const val SYNC_HZ = 19500.0
    val DATA_HZ = doubleArrayOf(18000.0, 18375.0, 18750.0, 19125.0)
    const val SYNC_MS = 150
    const val SYMBOL_MS = 50
    const val GAP_MS = 100
    const val RAMP_MS = 4
    const val GUARD_MS = 10
    const val SYMBOLS = 20
    const val MIN_SYNC_BLOCKS = 8

    /** Sync power floor: a tone of amplitude ~0.00006 full scale. Keeps pure silence from syncing. */
    const val MIN_SYNC_POWER = 1e-9

    fun frameMs(): Int = SYNC_MS + SYMBOLS * SYMBOL_MS + GAP_MS
}

object Crc8 {
    /** CRC-8/ATM: polynomial 0x07, initial value 0x00. Check value for "123456789" is 0xF4. */
    fun of(data: ByteArray, length: Int = data.size): Int {
        var crc = 0
        for (i in 0 until length) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) {
                crc = if (crc and 0x80 != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF
            }
        }
        return crc
    }
}

object Goertzel {
    /** Power of [frequency] in samples[from, from+length), normalised by length squared. */
    fun power(samples: FloatArray, from: Int, length: Int, frequency: Double, sampleRate: Int): Double {
        val k = 2.0 * cos(2.0 * PI * frequency / sampleRate)
        var s1 = 0.0
        var s2 = 0.0
        for (i in from until from + length) {
            val s0 = samples[i] + k * s1 - s2
            s2 = s1
            s1 = s0
        }
        val p = s1 * s1 + s2 * s2 - k * s1 * s2
        return p / (length.toDouble() * length.toDouble())
    }
}

object UltrasoundEncoder {
    /** One complete frame of mono float PCM in [-1, 1]. */
    fun encode(payload: Int, sampleRate: Int = 48000, amplitude: Float = 0.8f): FloatArray {
        val data = byteArrayOf(
            (payload ushr 24).toByte(), (payload ushr 16).toByte(),
            (payload ushr 8).toByte(), payload.toByte()
        )
        val crc = Crc8.of(data)
        // 40 bits: payload then CRC, most significant bit first.
        val bits = ((payload.toLong() and 0xFFFFFFFFL) shl 8) or crc.toLong()

        val syncLen = samplesFor(UltrasoundSpec.SYNC_MS, sampleRate)
        val symLen = samplesFor(UltrasoundSpec.SYMBOL_MS, sampleRate)
        val gapLen = samplesFor(UltrasoundSpec.GAP_MS, sampleRate)
        val out = FloatArray(syncLen + UltrasoundSpec.SYMBOLS * symLen + gapLen)

        writeTone(out, 0, syncLen, UltrasoundSpec.SYNC_HZ, sampleRate, amplitude)
        for (i in 0 until UltrasoundSpec.SYMBOLS) {
            val sym = ((bits ushr (38 - 2 * i)) and 0b11).toInt()
            writeTone(out, syncLen + i * symLen, symLen, UltrasoundSpec.DATA_HZ[sym], sampleRate, amplitude)
        }
        return out
    }

    private fun writeTone(out: FloatArray, start: Int, length: Int, hz: Double, sampleRate: Int, amp: Float) {
        val ramp = samplesFor(UltrasoundSpec.RAMP_MS, sampleRate)
        for (n in 0 until length) {
            var g = 1.0
            if (n < ramp) g = 0.5 - 0.5 * cos(PI * n / ramp)
            val back = length - 1 - n
            if (back < ramp) g = 0.5 - 0.5 * cos(PI * back / ramp)
            out[start + n] = (amp * g * sin(2.0 * PI * hz * n / sampleRate)).toFloat()
        }
    }
}

internal fun samplesFor(ms: Int, sampleRate: Int): Int = sampleRate * ms / 1000

/** A decoded frame. [quality] is average sync power divided by the strongest data-tone power during sync. */
data class UltrasoundFrame(val payload: Int, val syncPower: Double, val quality: Double, val endSample: Long)

/**
 * Streaming decoder. Feed it microphone samples in any chunk size; it returns every frame
 * whose CRC checks. Not thread-safe: call from one audio thread.
 */
class UltrasoundDecoder(private val sampleRate: Int = 48000) {
    private val block = sampleRate / 100
    private val symLen = samplesFor(UltrasoundSpec.SYMBOL_MS, sampleRate)
    private val guard = samplesFor(UltrasoundSpec.GUARD_MS, sampleRate)
    private val keep = 2L * sampleRate

    private var buf = FloatArray(sampleRate * 4)
    private var len = 0
    private var base = 0L
    private var pos = 0L

    private var run = 0
    private var syncSum = 0.0
    private var otherSum = 0.0
    private var syncEnd = -1L
    private var pendingPower = 0.0
    private var pendingQuality = 0.0

    /** Total samples received so far. */
    val samplesSeen: Long get() = base + len

    fun feed(samples: FloatArray, count: Int = samples.size): List<UltrasoundFrame> {
        append(samples, count)
        val out = ArrayList<UltrasoundFrame>(1)
        while (true) {
            if (syncEnd >= 0) {
                val need = syncEnd + UltrasoundSpec.SYMBOLS.toLong() * symLen
                if (base + len < need) break
                decodeFrame(syncEnd)?.let { out.add(UltrasoundFrame(it, pendingPower, pendingQuality, need)) }
                pos = need
                syncEnd = -1
                resetSync()
                continue
            }
            if (pos + block > base + len) break
            val at = (pos - base).toInt()
            val ps = Goertzel.power(buf, at, block, UltrasoundSpec.SYNC_HZ, sampleRate)
            var pd = 0.0
            for (f in UltrasoundSpec.DATA_HZ) pd = maxOf(pd, Goertzel.power(buf, at, block, f, sampleRate))

            if (run >= UltrasoundSpec.MIN_SYNC_BLOCKS) {
                val avg = syncSum / run
                if (ps < 0.5 * avg) {
                    val frac = minOf(1.0, sqrt(ps / avg))
                    syncEnd = pos + (frac * block).toLong()
                    pendingPower = avg
                    pendingQuality = if (otherSum > 0) avg / (otherSum / run) else Double.POSITIVE_INFINITY
                    pos += block
                    continue
                }
            }
            if (ps > 4 * pd && ps > MIN_SYNC_POWER) {
                run++
                syncSum += ps
                otherSum += pd
            } else {
                resetSync()
            }
            pos += block
        }
        trim()
        return out
    }

    private fun resetSync() {
        run = 0
        syncSum = 0.0
        otherSum = 0.0
    }

    private fun decodeFrame(start: Long): Int? {
        var bits = 0L
        val window = symLen - 2 * guard
        for (i in 0 until UltrasoundSpec.SYMBOLS) {
            val a = (start + i.toLong() * symLen + guard - base).toInt()
            var best = 0
            var bestPower = -1.0
            for ((idx, f) in UltrasoundSpec.DATA_HZ.withIndex()) {
                val p = Goertzel.power(buf, a, window, f, sampleRate)
                if (p > bestPower) {
                    bestPower = p
                    best = idx
                }
            }
            bits = (bits shl 2) or best.toLong()
        }
        val payload = (bits ushr 8).toInt()
        val crc = (bits and 0xFF).toInt()
        val data = byteArrayOf(
            (payload ushr 24).toByte(), (payload ushr 16).toByte(),
            (payload ushr 8).toByte(), payload.toByte()
        )
        return if (Crc8.of(data) == crc) payload else null
    }

    private fun append(samples: FloatArray, count: Int) {
        if (len + count > buf.size) {
            trim()
            if (len + count > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, len + count))
        }
        System.arraycopy(samples, 0, buf, len, count)
        len += count
    }

    private fun trim() {
        val drop = (pos - base - keep).toInt()
        if (drop > 0) {
            System.arraycopy(buf, drop, buf, 0, len - drop)
            len -= drop
            base += drop
        }
    }
}
