package att.student

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import att.android.ui.RingState
import att.android.ui.Tone
import att.android.ui.setAppContent
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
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
class CheckInActivity : ComponentActivity() {

    private class CallSeen(val call: Wire.Call, val rssi: Int, val at: Long)

    private lateinit var inboxScanner: Scanner
    private val inboxes = HashMap<Int, android.bluetooth.BluetoothDevice>()
    private val exchanged = HashSet<Int>()
    @Volatile private var exchanging = false
    private var confirmedSession = 0
    private var confirmedTeacher = 0
    private val ui = mutableStateOf(CheckInUi(RingState.WAITING, "Check in", emptyList(), emptyList(), null, false))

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


    /** Shows a message under the ring; [ring] stays as it is unless given. */
    private fun show(headline: String? = null, lines: List<String>? = null, ring: RingState? = null, notice: Pair<String, Tone>? = null) {
        val u = ui.value
        ui.value = u.copy(
            headline = headline ?: u.headline,
            lines = lines ?: u.lines,
            ring = ring ?: u.ring,
            notices = if (notice != null) listOf(notice) else u.notices,
        )
    }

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
        inboxScanner = Scanner(this, Wire.INBOX_PREFIX) { uuid, _, _, result ->
            Wire.parseOpen(Wire.INBOX, uuid)?.let { (tag, _) ->
                if (tag in secrets && tag !in inboxes) {
                    inboxes[tag] = result.device
                    exchangeLeave(tag, force = Leaves.undelivered(this, tag).isNotEmpty())
                }
            }
        }
        listener = UltrasoundListener(DeviceInfo.supportsUnprocessedMic(this),
            onFrame = { f, now -> lastCode = f.payload; lastCodeAt = now }, onLevel = { })

        setAppContent { CheckInScreen(ui.value, onClose = { finish() }, onLeaveEarly = { leaveEarly() }) }
        unlock()
    }

    override fun onDestroy() {
        stop()
        main.removeCallbacksAndMessages(null)
        scanner.stop()
        inboxScanner.stop()
        // Wipe secrets from memory once done (CRY-13).
        secrets.values.forEach { it.fill(0) }
        secrets = emptyMap()
        super.onDestroy()
    }

    private fun unlock() {
        val problems = Perms.problems(this, mic = true)
        if (problems.isNotEmpty()) {
            show(lines = emptyList(), ring = RingState.FAILED, notice = problems.joinToString("\n") to Tone.ERROR)
            Perms.request(this, mic = true)
            return
        }
        if (Teachers.all(this).isEmpty()) {
            show("Not registered", emptyList(), RingState.FAILED, "Register with your teacher first, in class." to Tone.WARNING)
            return
        }
        if (!DeviceInfo.canAdvertise(this)) {
            show("Can't check in", emptyList(), RingState.FAILED,
                "This phone cannot send the Bluetooth signal needed to check in. Ask your teacher to mark you." to Tone.ERROR)
            return
        }
        Auth.confirm(this, "Check in", onOk = {
            try {
                secrets = Vault.read(this)
                start()
            } catch (e: Vault.Lost) {
                Teachers.clear(this)
                show("Register again", emptyList(), RingState.FAILED, (e.message ?: "") to Tone.ERROR)
            } catch (e: Exception) {
                show("Can't check in", emptyList(), RingState.FAILED, "Could not open your registrations: ${e.message}" to Tone.ERROR)
            }
        }, onFail = { show("Not confirmed", listOf("Confirm with your fingerprint or face to check in."), RingState.FAILED) })
    }

    private fun start() {
        running = true
        startedAt = System.currentTimeMillis()
        scanner.start()
        inboxScanner.start()
        listener.start()
        main.post(tick)
    }

    private fun stop() {
        running = false
        main.removeCallbacks(tick)
        if (advertising) advertiser.stop()
        advertising = false
        listener.stop()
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
            show("Marked present", listOf("${teacher.name} has your attendance.", time), RingState.DONE)
            confirmedSession = c.sessionId
            confirmedTeacher = c.teacherTag
            ui.value = ui.value.copy(canLeaveEarly = true)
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
        val headline = when {
            current == null -> "Looking for your teacher"
            !heard -> "Listening for the classroom"
            else -> "Checking in"
        }
        val lines = ArrayList<String>()
        if (teacher != null) lines += teacher.name
        lines += if (heard) "Classroom sound heard" else "Classroom sound not heard yet"
        if (advertising && advertiser.status != "on") lines += "Bluetooth: ${advertiser.status}"
        if (now - startedAt > 20_000) lines += "Taking a while? Move nearer the front of the room."
        show(headline, lines, if (current != null && heard) RingState.WORKING else RingState.WAITING)
        if (now - startedAt > TIMEOUT_MS) {
            show("Not confirmed", listOf("Your teacher's phone did not confirm you. Ask your teacher to mark you by hand."), RingState.FAILED)
            stop()
        }
    }

    /** Sends waiting leave requests and collects decisions once per teacher (LV-5, LV-10). */
    private fun exchangeLeave(tag: Int, force: Boolean = false) {
        if (exchanging || (!force && tag in exchanged)) return
        val teacher = Teachers.byTag(this, tag) ?: return
        val secret = secrets[tag] ?: return
        val device = inboxes[tag] ?: return
        exchanging = true
        Thread {
            val msg = try {
                val (sent, decisions) = Leaves.exchange(this, device, teacher, secret)
                main.post { exchanged += tag }
                if (sent > 0) "Leave: $sent request(s) delivered to ${teacher.name}." else if (decisions > 0) "Leave: decisions updated." else ""
            } catch (e: Exception) {
                main.post { inboxes.remove(tag) }
                "Leave requests: could not reach ${teacher.name}'s phone yet."
            }
            main.post {
                exchanging = false
                ui.value = ui.value.copy(leaveLine = msg.ifBlank { null })
            }
        }.start()
    }

    /** LV-4: ask to leave during the session; delivered at once over the teacher's leave inbox. */
    private fun leaveEarly() {
        val teacher = Teachers.byTag(this, confirmedTeacher) ?: return
        Ui.choose(this, "Reason for leaving", LeavesActivity.TYPES) { ki ->
            Ui.ask(this, "Details", "A short note for ${teacher.name}") { reason ->
                val today = java.time.LocalDate.now().toEpochDay().toInt()
                Leaves.add(this, LeaveItem(Leaves.newId(), teacher.tag, teacher.name, "", LeavesActivity.TYPES[ki],
                    today, today, confirmedSession, reason, "", false, att.core.LeaveDecision.PENDING, att.core.LeaveDecision.NONE,
                    "", System.currentTimeMillis()))
                ui.value = ui.value.copy(canLeaveEarly = false, leaveLine = "Sending your request to ${teacher.name}.")
                exchangeLeave(teacher.tag, force = true)
            }
        }
    }

    companion object {
        const val TIMEOUT_MS = 3 * 60_000L
    }
}
