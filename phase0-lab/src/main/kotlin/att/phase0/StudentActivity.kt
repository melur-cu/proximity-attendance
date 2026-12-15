package att.phase0

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import att.android.*
import att.core.BeaconFormat
import att.core.Csv
import att.core.UltrasoundFrame
import java.security.SecureRandom

/**
 * Student side of the Phase 0 test: listens for the teacher's call signal and ultrasound
 * code, and broadcasts a beacon carrying the last code heard.
 */
class StudentActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private val events = ArrayList<String>()
    private val random = SecureRandom()

    private lateinit var advertiser: Advertiser
    private lateinit var scanner: Scanner
    private lateinit var listener: UltrasoundListener

    private var myTag = 0
    private var running = false
    private var startMs = 0L
    private var sequence = 0
    private var advertising = false

    @Volatile private var lastCode = 0
    @Volatile private var decodes = 0
    @Volatile private var firstDecodeMs = 0L
    @Volatile private var lastQuality = 0.0
    @Volatile private var level = -150.0
    private var callSession = 0
    private var callSeenMs = 0L
    private var callLatencyMs = 0L

    private lateinit var status: TextView
    private lateinit var wake: TextView
    private lateinit var startStop: Button

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            if (advertising) {
                sequence++
                advertiser.update(beacon())
            }
            refresh()
            main.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        myTag = Prefs.deviceTag(this)
        advertiser = Advertiser(this)
        scanner = Scanner(this, BeaconFormat.CALL_FILTER) { uuid, rssi, now, _ -> onCall(uuid, rssi, now) }
        listener = UltrasoundListener(
            DeviceInfo.supportsUnprocessedMic(this),
            onFrame = { f, now -> main.post { onUltrasound(f, now) } },
            onLevel = { db -> level = db },
        )

        val col = Ui.column(this)
        col.addView(Ui.text(this, 22f, mono = true, bold = true).apply {
            text = "Tag " + BeaconFormat.hex(myTag)
        })
        col.addView(Ui.text(this, 13f).apply {
            text = "Write this tag next to the phone model on the test sheet. Keep the app open on screen during the test."
        })
        val row = Ui.row(this)
        startStop = Ui.button(this, "Start") { if (running) stopTest() else startTest() }
        row.addView(startStop, Ui.weighted())
        row.addView(Ui.button(this, "Share log") { Ui.share(this, "Phase 0 student log " + BeaconFormat.hex(myTag), csv()) }, Ui.weighted())
        col.addView(row)
        status = Ui.text(this, 14f, mono = true)
        col.addView(status)

        col.addView(Ui.text(this, 16f, bold = true).apply { text = "Background wake test" })
        col.addView(Ui.text(this, 13f).apply {
            text = "Arm, then lock the phone or switch to another app. When the teacher starts a session, " +
                "a notification should appear. The delay is logged below."
        })
        val row2 = Ui.row(this)
        row2.addView(Ui.button(this, "Arm") {
            val err = WakeScan.arm(this)
            wake.text = err ?: "Armed. Lock the phone now.\n" + Prefs.wakeLog(this)
        }, Ui.weighted())
        row2.addView(Ui.button(this, "Disarm") {
            WakeScan.disarm(this)
            wake.text = "Disarmed.\n" + Prefs.wakeLog(this)
        }, Ui.weighted())
        row2.addView(Ui.button(this, "Clear") {
            Prefs.clearWakeLog(this)
            wake.text = ""
        }, Ui.weighted())
        col.addView(row2)
        wake = Ui.text(this, 12f, mono = true)
        col.addView(wake)
        Ui.screen(this, col)
        refresh()
    }

    override fun onResume() {
        super.onResume()
        wake.text = Prefs.wakeLog(this)
    }

    override fun onDestroy() {
        stopTest()
        super.onDestroy()
    }

    private fun startTest() {
        val problems = Perms.problems(this, mic = true)
        if (problems.isNotEmpty()) {
            status.text = problems.joinToString("\n")
            Perms.request(this, mic = true)
            return
        }
        events.clear()
        startMs = System.currentTimeMillis()
        sequence = 0
        lastCode = 0
        decodes = 0
        firstDecodeMs = 0
        callSession = 0
        running = true
        startStop.text = "Stop"
        log("start", DeviceInfo.model())
        listener.start()
        scanner.start()
        // Random 0-3 s delay before advertising spreads out a class that starts at once (MIT-3).
        val delay = random.nextInt(3000).toLong()
        log("advertise_delay_ms", delay)
        main.postDelayed({
            if (running) {
                advertising = advertiser.start(beacon())
                log("advertise_start", advertiser.status)
            }
        }, delay)
        main.post(tick)
    }

    private fun stopTest() {
        if (!running) return
        running = false
        advertising = false
        main.removeCallbacksAndMessages(null)
        listener.stop()
        scanner.stop()
        advertiser.stop()
        log("stop", "")
        startStop.text = "Start"
        refresh()
    }

    private fun beacon() = BeaconFormat.encodeBeacon(
        BeaconFormat.Beacon(
            deviceTag = myTag,
            lastCode = lastCode,
            sequence = sequence,
            flags = if (lastCode != 0) BeaconFormat.FLAG_HEARD_ULTRASOUND else 0,
        )
    )

    private fun onUltrasound(f: UltrasoundFrame, now: Long) {
        if (!running) return
        decodes++
        lastQuality = f.quality
        if (firstDecodeMs == 0L) firstDecodeMs = now
        if (f.payload != lastCode) {
            lastCode = f.payload
            log("ultrasound_code", BeaconFormat.hex(f.payload) + " quality " + String.format("%.1f", f.quality))
            if (advertising) advertiser.update(beacon())
        }
    }

    private fun onCall(uuid: java.util.UUID, rssi: Int, now: Long) {
        val c = BeaconFormat.decodeCall(uuid) ?: return
        if (c.sessionId != callSession) {
            callSession = c.sessionId
            callSeenMs = now
            callLatencyMs = now - c.startEpochSec * 1000L
            log("call_seen", "session " + BeaconFormat.hex(c.sessionId) + " rssi " + rssi +
                " since_teacher_start_ms " + callLatencyMs)
        }
    }

    private fun refresh() {
        val now = System.currentTimeMillis()
        val sb = StringBuilder()
        if (running) sb.append("Running ").append((now - startMs) / 1000).append(" s\n") else sb.append("Stopped\n")
        sb.append("Beacon: ").append(advertiser.status).append(", seq ").append(sequence).append('\n')
        sb.append("Call signal: ")
        if (callSession == 0) sb.append("not seen yet\n")
        else sb.append("session ").append(BeaconFormat.hex(callSession))
            .append(", seen ").append((callSeenMs - startMs) / 1000.0).append(" s after start\n")
        sb.append("Microphone: ").append(listener.source).append('\n')
        listener.error?.let { sb.append("Mic problem: ").append(it).append('\n') }
        sb.append("Ultrasound level: ").append(String.format("%.0f", level)).append(" dB\n")
        sb.append("Codes decoded: ").append(decodes)
        if (firstDecodeMs > 0) sb.append(", first after ").append(String.format("%.1f", (firstDecodeMs - startMs) / 1000.0)).append(" s")
        sb.append('\n')
        if (lastCode != 0) sb.append("Last code ").append(BeaconFormat.hex(lastCode))
            .append(", quality ").append(String.format("%.1f", lastQuality)).append('\n')
        sb.append("Scanner: ").append(scanner.status)
        status.text = sb.toString()
    }

    private fun log(event: String, detail: Any?) {
        val t = (System.currentTimeMillis() - startMs) / 1000.0
        events += Csv.row(String.format("%.2f", t), event, detail)
    }

    private fun csv(): String {
        val sb = StringBuilder("# Phase 0 student log\n")
        phase0Report(this).lineSequence().filter { it.isNotBlank() }.forEach { sb.append("# ").append(it).append('\n') }
        sb.append("# decodes=").append(decodes).append(" first_decode_s=")
            .append(if (firstDecodeMs > 0) String.format("%.2f", (firstDecodeMs - startMs) / 1000.0) else "")
            .append('\n')
        sb.append(Csv.row("time_s", "event", "detail")).append('\n')
        events.forEach { sb.append(it).append('\n') }
        val wakeLog = Prefs.wakeLog(this)
        if (wakeLog.isNotBlank()) {
            sb.append("# background wake log\n")
            wakeLog.lineSequence().filter { it.isNotBlank() }.forEach { sb.append("# ").append(it).append('\n') }
        }
        return sb.toString()
    }
}
