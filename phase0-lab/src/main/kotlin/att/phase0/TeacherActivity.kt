package att.phase0

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.TextView
import att.android.*
import att.core.BeaconFormat
import att.core.CodeSchedule
import att.core.Csv
import java.security.SecureRandom

/**
 * Teacher side of the Phase 0 test: plays the ultrasound code, sends the call signal,
 * and listens for student beacons. Answers: how many phones are heard, how fast, how
 * many carried the right ultrasound code, and at what signal strength.
 */
class TeacherActivity : Activity() {

    private class Phone(val tag: Int, val firstSeen: Long) {
        var lastSeen = firstSeen
        var sightings = 0
        var lastRssi = 0
        var maxRssi = -200
        var firstVerified = 0L
        var lastCode = 0
        var wrongCode = 0
        var heard = false
    }

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val phones = HashMap<Int, Phone>()
    private val schedule = CodeSchedule(CODE_PERIOD_MS)
    private val player = UltrasoundPlayer(schedule)
    private lateinit var call: Advertiser
    private lateinit var scanner: Scanner

    private var running = false
    private var sessionId = 0
    private var lastCodeIndex = -1
    private var ultrasoundOn = true
    private var unknownSightings = 0

    private lateinit var header: TextView
    private lateinit var table: TextView
    private lateinit var startStop: android.widget.Button
    private lateinit var volume: android.widget.Button
    private lateinit var ultra: android.widget.Button

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            if (running) main.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        call = Advertiser(this)
        scanner = Scanner(this, BeaconFormat.BEACON_FILTER) { uuid, rssi, now, _ -> onBeacon(uuid, rssi, now) }

        val col = Ui.column(this)
        col.addView(Ui.text(this, 13f).apply {
            text = "Put the phone at the front of the room, media volume at maximum. " +
                "Start here first, then start Student mode on the other phones."
        })
        val row1 = Ui.row(this)
        startStop = Ui.button(this, "Start session") { if (running) stopSession() else startSession() }
        row1.addView(startStop, Ui.weighted())
        row1.addView(Ui.button(this, "Share results") { Ui.share(this, "Phase 0 teacher results", csv()) }, Ui.weighted())
        col.addView(row1)
        val row2 = Ui.row(this)
        volume = Ui.button(this, "") { cycleVolume() }
        ultra = Ui.button(this, "") { toggleUltrasound() }
        row2.addView(volume, Ui.weighted())
        row2.addView(ultra, Ui.weighted())
        col.addView(row2)
        header = Ui.text(this, 15f, bold = true)
        table = Ui.text(this, 12f, mono = true)
        col.addView(header)
        col.addView(table)
        Ui.screen(this, col)
        labels()
        refresh()
    }

    override fun onDestroy() {
        stopSession()
        super.onDestroy()
    }

    private fun startSession() {
        val problems = Perms.problems(this, mic = false)
        if (problems.isNotEmpty()) {
            header.text = problems.joinToString("\n")
            Perms.request(this, mic = false)
            return
        }
        synchronized(lock) {
            phones.clear()
            unknownSightings = 0
        }
        var id: Int
        do { id = SecureRandom().nextInt() } while (id == 0)
        sessionId = id
        val now = System.currentTimeMillis()
        schedule.start(now)
        lastCodeIndex = 0
        if (ultrasoundOn) player.start()
        call.start(callUuid(0))
        scanner.start()
        running = true
        startStop.text = "Stop session"
        main.post(tick)
    }

    private fun stopSession() {
        if (!running) return
        running = false
        player.stop()
        call.stop()
        scanner.stop()
        startStop.text = "Start session"
        refresh()
    }

    private fun callUuid(codeIndex: Int) = BeaconFormat.encodeCall(
        BeaconFormat.Call(sessionId, (schedule.startMs / 1000).toInt(), codeIndex)
    )

    private fun onBeacon(uuid: java.util.UUID, rssi: Int, now: Long) {
        val b = BeaconFormat.decodeBeacon(uuid)
        synchronized(lock) {
            if (b == null) {
                unknownSightings++
                return
            }
            val p = phones.getOrPut(b.deviceTag) { Phone(b.deviceTag, now) }
            p.lastSeen = now
            p.sightings++
            p.lastRssi = rssi
            p.maxRssi = maxOf(p.maxRssi, rssi)
            if (b.heardUltrasound) p.heard = true
            if (b.lastCode != 0 && b.lastCode != p.lastCode) {
                p.lastCode = b.lastCode
                if (schedule.isRecent(b.lastCode, now)) {
                    if (p.firstVerified == 0L) p.firstVerified = now
                } else {
                    p.wrongCode++
                }
            }
        }
    }

    private fun refresh() {
        val now = System.currentTimeMillis()
        if (running) {
            val idx = schedule.indexAt(now)
            if (idx != lastCodeIndex) {
                lastCodeIndex = idx
                call.update(callUuid(idx))
            }
        }
        val start = schedule.startMs
        val list = synchronized(lock) { phones.values.sortedBy { it.firstSeen }.toList() }
        val seen = list.size
        val verified = list.count { it.firstVerified > 0 }
        val heard = list.count { it.heard }
        val current = if (running) list.count { now - it.lastSeen < 10_000 } else 0
        val sb = StringBuilder()
        if (sessionId != 0) {
            sb.append("Session ").append(BeaconFormat.hex(sessionId))
            if (running) sb.append("  ·  ").append((now - start) / 1000).append(" s")
            sb.append('\n')
            if (running && ultrasoundOn) sb.append("Ultrasound code ").append(BeaconFormat.hex(schedule.codeAt(now)))
                .append(", frames played ").append(player.framesPlayed).append('\n')
            player.error?.let { sb.append("Speaker problem: ").append(it).append('\n') }
            sb.append("Call signal: ").append(call.status).append('\n')
            sb.append("Scanner: ").append(scanner.status).append('\n')
            sb.append("Phones seen ").append(seen).append("  ·  in range now ").append(current)
                .append("\nCarrying a valid ultrasound code ").append(verified)
                .append("  ·  heard ultrasound ").append(heard).append('\n')
            if (seen > 0) {
                val t = list.map { (it.firstSeen - start) / 1000.0 }.sorted()
                sb.append("Time to see 50% / 90% / all: ")
                    .append(fmt(pct(t, 0.5))).append(" / ").append(fmt(pct(t, 0.9))).append(" / ").append(fmt(t.last()))
                    .append(" s\n")
            }
        } else {
            sb.append("Not started.")
        }
        header.text = sb.toString()

        val rows = StringBuilder("tag       first  valid  rssi  max  seen\n")
        for (p in list.take(400)) {
            rows.append(BeaconFormat.hex(p.tag)).append("  ")
                .append(pad(fmt((p.firstSeen - start) / 1000.0), 5)).append("  ")
                .append(pad(if (p.firstVerified > 0) fmt((p.firstVerified - start) / 1000.0) else "-", 5)).append("  ")
                .append(pad(p.lastRssi.toString(), 4)).append("  ")
                .append(pad(p.maxRssi.toString(), 4)).append("  ")
                .append(p.sightings).append('\n')
        }
        table.text = rows.toString()
    }

    private fun csv(): String {
        val start = schedule.startMs
        val list = synchronized(lock) { phones.values.sortedBy { it.firstSeen }.toList() }
        val sb = StringBuilder()
        sb.append("# Phase 0 teacher results\n")
        phase0Report(this).lineSequence().filter { it.isNotBlank() }.forEach { sb.append("# ").append(it).append('\n') }
        sb.append("# session=").append(BeaconFormat.hex(sessionId)).append(" start_ms=").append(start)
            .append(" ultrasound=").append(ultrasoundOn).append(" amplitude=").append(player.amplitude)
            .append(" unknown_sightings=").append(unknownSightings).append('\n')
        sb.append(Csv.row("device_tag", "first_seen_s", "first_valid_code_s", "last_seen_s", "sightings",
            "last_rssi", "max_rssi", "heard_ultrasound", "wrong_codes")).append('\n')
        for (p in list) {
            sb.append(Csv.row(
                BeaconFormat.hex(p.tag), sec(p.firstSeen - start),
                if (p.firstVerified > 0) sec(p.firstVerified - start) else "",
                sec(p.lastSeen - start), p.sightings, p.lastRssi, p.maxRssi, p.heard, p.wrongCode
            )).append('\n')
        }
        return sb.toString()
    }

    private fun cycleVolume() {
        player.amplitude = when (player.amplitude) {
            0.8f -> 0.3f
            0.3f -> 0.1f
            else -> 0.8f
        }
        labels()
    }

    private fun toggleUltrasound() {
        ultrasoundOn = !ultrasoundOn
        if (running) {
            if (ultrasoundOn) player.start() else player.stop()
        }
        labels()
    }

    private fun labels() {
        volume.text = "Loudness: " + when (player.amplitude) {
            0.8f -> "high"
            0.3f -> "medium"
            else -> "low"
        }
        ultra.text = if (ultrasoundOn) "Ultrasound: on" else "Ultrasound: off (BLE only)"
    }

    private fun pct(sorted: List<Double>, q: Double): Double = sorted[((sorted.size - 1) * q).toInt()]
    private fun fmt(v: Double): String = String.format("%.1f", v)
    private fun sec(ms: Long): String = String.format("%.2f", ms / 1000.0)
    private fun pad(s: String, n: Int): String = s.padStart(n)

    companion object {
        const val CODE_PERIOD_MS = 5000L
    }
}
