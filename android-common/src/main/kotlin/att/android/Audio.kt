package att.android

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import att.core.CodeSchedule
import att.core.Goertzel
import att.core.UltrasoundDecoder
import att.core.UltrasoundEncoder
import att.core.UltrasoundFrame
import att.core.UltrasoundSpec
import kotlin.math.log10

/** Plays ultrasound frames back to back; the code changes with [schedule]. Runs on its own thread. */
class UltrasoundPlayer(private val schedule: CodeSchedule) {
    @Volatile private var running = false
    @Volatile var amplitude: Float = 0.8f
    @Volatile var framesPlayed = 0
        private set
    @Volatile var error: String? = null
        private set
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        framesPlayed = 0
        error = null
        thread = Thread({ loop() }, "ultrasound-out").also { it.start() }
    }

    fun stop() {
        running = false
        thread?.join(3000)
        thread = null
    }

    private fun loop() {
        val sr = SAMPLE_RATE
        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sr)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, sr * 4 / 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            error = "speaker could not start: ${e.message}"
            running = false
            return
        }
        try {
            track.play()
            while (running) {
                val code = schedule.codeAt(System.currentTimeMillis())
                val pcm = UltrasoundEncoder.encode(code, sr, amplitude)
                var off = 0
                while (off < pcm.size && running) {
                    val n = track.write(pcm, off, pcm.size - off, AudioTrack.WRITE_BLOCKING)
                    if (n < 0) {
                        error = "speaker write failed ($n)"
                        running = false
                        break
                    }
                    off += n
                }
                framesPlayed++
            }
        } finally {
            try { track.stop() } catch (_: IllegalStateException) {}
            track.release()
        }
    }

    companion object {
        const val SAMPLE_RATE = 48000
    }
}

/**
 * Listens on the microphone and decodes frames. [onFrame] and [onLevel] are called on the
 * audio thread; post to the main thread before touching views.
 */
class UltrasoundListener(
    private val preferUnprocessed: Boolean,
    private val onFrame: (UltrasoundFrame, Long) -> Unit,
    private val onLevel: (Double) -> Unit,
) {
    @Volatile private var running = false
    @Volatile var source: String = "-"
        private set
    @Volatile var error: String? = null
        private set
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        error = null
        thread = Thread({ loop() }, "ultrasound-in").also { it.start() }
    }

    fun stop() {
        running = false
        thread?.join(3000)
        thread = null
    }

    @SuppressLint("MissingPermission")
    private fun open(sr: Int, float: Boolean): AudioRecord? {
        val encoding = if (float) AudioFormat.ENCODING_PCM_FLOAT else AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, encoding)
        if (minBuf <= 0) return null
        val sources = ArrayList<Pair<Int, String>>()
        if (preferUnprocessed) sources += MediaRecorder.AudioSource.UNPROCESSED to "unprocessed"
        sources += MediaRecorder.AudioSource.VOICE_RECOGNITION to "voice_recognition"
        sources += MediaRecorder.AudioSource.MIC to "mic"
        for ((src, name) in sources) {
            val rec = try {
                AudioRecord(src, sr, AudioFormat.CHANNEL_IN_MONO, encoding, maxOf(minBuf, sr * 2))
            } catch (e: Exception) {
                null
            }
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                source = "$name, ${sr / 1000.0} kHz, " + if (float) "float" else "16-bit"
                return rec
            }
            rec?.release()
        }
        return null
    }

    private fun loop() {
        var sr = 48000
        var float = true
        var rec = open(sr, true)
        if (rec == null) { float = false; rec = open(sr, false) }
        if (rec == null) { sr = 44100; float = true; rec = open(sr, true) }
        if (rec == null) { float = false; rec = open(sr, false) }
        if (rec == null) {
            error = "microphone could not start (permission granted?)"
            running = false
            return
        }
        val decoder = UltrasoundDecoder(sr)
        val chunk = sr / 20
        val fbuf = FloatArray(chunk)
        val sbuf = ShortArray(chunk)
        val block = sr / 100
        var sinceLevel = 0
        try {
            rec.startRecording()
            while (running) {
                val n = if (float) {
                    rec.read(fbuf, 0, chunk, AudioRecord.READ_BLOCKING)
                } else {
                    val m = rec.read(sbuf, 0, chunk)
                    for (i in 0 until maxOf(m, 0)) fbuf[i] = sbuf[i] / 32768f
                    m
                }
                if (n <= 0) continue
                val now = System.currentTimeMillis()
                for (f in decoder.feed(fbuf, n)) onFrame(f, now)
                sinceLevel += n
                if (sinceLevel >= sr / 4 && n >= block) {
                    sinceLevel = 0
                    var p = Goertzel.power(fbuf, n - block, block, UltrasoundSpec.SYNC_HZ, sr)
                    for (hz in UltrasoundSpec.DATA_HZ) p = maxOf(p, Goertzel.power(fbuf, n - block, block, hz, sr))
                    onLevel(10 * log10(p + 1e-15))
                }
            }
        } finally {
            try { rec.stop() } catch (_: IllegalStateException) {}
            rec.release()
        }
    }
}
