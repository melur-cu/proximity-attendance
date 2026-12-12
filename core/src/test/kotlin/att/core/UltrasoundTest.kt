package att.core

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UltrasoundTest {

    @Test
    fun crcCheckValue() {
        assertEquals(0xF4, Crc8.of("123456789".toByteArray()))
    }

    @Test
    fun cleanRoundTrip48k() = roundTrip(48000, noise = 0.0, delay = 0, chunk = 960)

    @Test
    fun cleanRoundTrip44k() = roundTrip(44100, noise = 0.0, delay = 1234, chunk = 1024)

    @Test
    fun noisyRoundTripWithSpeechBandInterference() = roundTrip(48000, noise = 0.05, delay = 7777, chunk = 333, hum = 0.3)

    @Test
    fun quietSignalStillDecodes() = roundTrip(48000, noise = 0.002, delay = 500, chunk = 4096, gain = 0.02f)

    @Test
    fun noFalseFramesFromNoise() {
        val rnd = Random(7)
        val dec = UltrasoundDecoder(48000)
        var frames = 0
        val buf = FloatArray(4800)
        repeat(100) {                       // 10 s of noise and speech-band tones
            for (i in buf.indices) {
                buf[i] = (rnd.nextDouble(-0.3, 0.3) + 0.2 * sin(2 * PI * 440 * i / 48000.0)).toFloat()
            }
            frames += dec.feed(buf).size
        }
        assertEquals(0, frames)
    }

    @Test
    fun beaconRoundTrip() {
        val b = BeaconFormat.Beacon(deviceTag = 0x1234abcd, lastCode = -5, sequence = 42, flags = BeaconFormat.FLAG_HEARD_ULTRASOUND)
        val u = BeaconFormat.encodeBeacon(b)
        assertEquals(b, BeaconFormat.decodeBeacon(u))
        assertEquals(null, BeaconFormat.decodeCall(u))
        assertTrue(u.toString().startsWith("a7720"))
        val c = BeaconFormat.Call(sessionId = 99, startEpochSec = 1_765_000_000, codeIndex = 3)
        assertEquals(c, BeaconFormat.decodeCall(BeaconFormat.encodeCall(c)))
    }

    @Test
    fun codeScheduleRecognisesRecentCodes() {
        val s = CodeSchedule(5000, java.util.Random(1))
        s.start(0)
        val c0 = s.codeAt(1000)
        val c1 = s.codeAt(6000)
        assertTrue(s.isRecent(c0, 7000))
        assertTrue(s.isRecent(c1, 7000))
        s.codeAt(26000)
        assertTrue(!s.isRecent(c0, 26000))
        assertTrue(!s.isRecent(0, 1000))
    }

    private fun roundTrip(sr: Int, noise: Double, delay: Int, chunk: Int, hum: Double = 0.0, gain: Float = 0.1f) {
        val rnd = Random(sr + delay)
        val payloads = listOf(0x00000001, 0x7fffffff, -1, 0x5a5a1234)
        val frames = payloads.map { UltrasoundEncoder.encode(it, sr) }
        val total = delay + frames.sumOf { it.size } + sr / 2
        val sig = FloatArray(total)
        var at = delay
        for (f in frames) {
            for (i in f.indices) sig[at + i] = f[i] * gain
            at += f.size
        }
        for (i in sig.indices) {
            sig[i] += (rnd.nextDouble(-1.0, 1.0) * noise + hum * sin(2 * PI * 300.0 * i / sr)).toFloat()
        }
        val dec = UltrasoundDecoder(sr)
        val got = ArrayList<Int>()
        var i = 0
        while (i < sig.size) {
            val n = minOf(chunk, sig.size - i)
            got += dec.feed(sig.copyOfRange(i, i + n), n).map { it.payload }
            i += n
        }
        assertEquals(payloads, got)
    }
}
