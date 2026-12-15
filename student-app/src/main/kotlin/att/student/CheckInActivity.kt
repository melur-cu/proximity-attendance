package att.student

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.TextView
import att.android.Advertiser
import att.android.DeviceInfo
import att.android.Perms
import att.android.Scanner
import att.android.Ui
import att.android.UltrasoundListener
import att.core.AckBoard
import att.core.Derive
import att.core.Wire
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Check-in (CHK-5 to CHK-11): after the student confirms with fingerprint or face, the app
 * listens for the teacher's call signal and ultrasound code, answers with a beacon only the
 * teacher can recognise, and stops when the teacher's signal confirms the student.
 */
class CheckInActivity : Activity() {

    private class CallSeen(val call: Wire.Call, val rssi: Int, val at: Long)

    private val main = Handler(Looper.getMainLooper())
    private lateinit var scanner: Scanner
    private lateinit var listener: UltrasoundListener
    private lateinit var advertiser: Advertiser

    private var secrets: Map<Int, ByteArray> = emptyMap()
    private val calls = HashMap<Int, CallSeen>()      // teacher tag -> latest call
    @Volatile private var lastCode = 0
    @Volatile private var lastCodeAt = 0L
    private var advertising = false
    private var startedAt = 0L
    private var confirmed = false
    private var running = false

    private lateinit var big: TextView
    private lateinit var detail: TextView

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            step()
            main.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        advertiser = Advertiser(this)
        scanner = Scanner(this, Wire.CALL_PREFIX) { uuid, rssi, now, _ ->
            Wire.parseCall(uuid)?.let { c -> if (c.teacherTag in secrets) onCall(c, rssi, now) }
        }
        listener = UltrasoundListener(DeviceInfo.supportsUnprocessedMic(this),
            onFrame = { f, now -> lastCode = f.payload; lastCodeAt = now }, onLevel = { })

        val col = Ui.column(this)
        big = Ui.text(this, 24f, bold = true).apply { text = "Check in" }
        col.addView(big)
        detail = Ui.text(this, 15f)
        col.addView(detail)
        col.addView(Ui.button(this, "Close") { finish() })
        Ui.screen(this, col)
        unlock()
    }

    override fun onDestroy() {
        stop()
        super.onDestroy()
    }

    private fun unlock() {
        val problems = Perms.problems(this, mic = true)
        if (problems.isNotEmpty()) {
            detail.text = problems.joinToString("\n")
            Perms.request(this, mic = true)
            return
        }
        if (Teachers.all(this).isEmpty()) {
            detail.text = "Register with your teacher first."
            return
        }
        if (!DeviceInfo.canAdvertise(this)) {
            detail.text = "This phone cannot send the Bluetooth signal needed to check in. Ask your teacher to mark you."
            return
        }
        Auth.confirm(this, "Check in", onOk = {
            try {
                secrets = Vault.read(this)
                start()
            } catch (e: Vault.Lost) {
                Teachers.clear(this)
                detail.text = e.message
            } catch (e: Exception) {
                detail.text = "Could not open your registrations: ${e.message}"
            }
        }, onFail = { detail.text = "Not confirmed: $it" })
    }

    private fun start() {
        running = true
        startedAt = System.currentTimeMillis()
        scanner.start()
        listener.start()
        main.post(tick)
    }

    private fun stop() {
        running = false
        main.removeCallbacksAndMessages(null)
        if (advertising) advertiser.stop()
        advertising = false
        scanner.stop()
        listener.stop()
        // Wipe secrets from memory once done (CRY-13).
        secrets.values.forEach { it.fill(0) }
        secrets = emptyMap()
    }

    private fun onCall(c: Wire.Call, rssi: Int, now: Long) {
        calls[c.teacherTag] = CallSeen(c, rssi, now)
        if (confirmed || !running) return
        val teacher = Teachers.byTag(this, c.teacherTag) ?: return
        val secret = secrets[c.teacherTag] ?: return
        if (AckBoard.readMine(c, teacher.rosterIndex, secret) == true) {
            confirmed = true
            val time = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()).format(Date(now))
            History.add(this, "$time  ${teacher.name}")
            big.text = "✓ Marked present"
            detail.text = "${teacher.name} has your attendance. You can close this screen."
            main.postDelayed({ stop() }, 3000)
        }
    }

    /** Picks the nearest teacher whose call is current and answers with the right beacon. */
    private fun step() {
        if (confirmed) return
        val now = System.currentTimeMillis()
        val current = calls.values.filter { now - it.at < 5000 }.maxByOrNull { it.rssi }
        val heard = lastCode != 0 && now - lastCodeAt < 15_000
        if (current != null && heard) {
            val secret = secrets[current.call.teacherTag]
            if (secret != null) {
                val uuid = Wire.beacon(Derive.beaconTag(secret, current.call.sessionId, lastCode))
                if (!advertising) advertising = advertiser.start(uuid) else advertiser.update(uuid)
            }
        }
        val teacher = current?.let { Teachers.byTag(this, it.call.teacherTag) }
        big.text = when {
            current == null -> "Looking for your teacher…"
            !heard -> "Listening for the classroom sound…"
            else -> "Checking in…"
        }
        detail.text = buildString {
            if (teacher != null) append("Teacher: ${teacher.name}\n")
            append("Classroom sound: ").append(if (heard) "heard" else "not yet").append('\n')
            append("Bluetooth: ").append(advertiser.status).append('\n')
            append("Keep this screen open near the front of the room if it takes long.")
        }
        if (now - startedAt > TIMEOUT_MS) {
            big.text = "Not confirmed"
            detail.text = "Your teacher's phone did not confirm you. Ask your teacher to mark you by hand."
            stop()
        }
    }

    companion object {
        const val TIMEOUT_MS = 3 * 60_000L
    }
}
