package att.teacher

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.mutableStateOf
import att.android.ui.Mark
import att.android.ui.Tone
import att.android.ui.setAppContent
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import att.android.Advertiser
import att.android.Perms
import att.android.Scanner
import att.android.Ui
import att.android.UltrasoundPlayer
import att.core.AckBoard
import att.core.BeaconMatcher
import att.core.CodeSchedule
import att.core.EcKeys
import att.core.Wire

/**
 * Attendance session (CHK-1 to CHK-13): sends the call signal and ultrasound code, recognises
 * student beacons, marks present or late, and acknowledges each student in the call signal.
 */
class AttendanceActivity : ComponentActivity() {

    private class Seen(val firstSeen: Long) {
        var count = 0
        var bestRssi = -200
        var marked = false
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var db: Db
    private lateinit var course: Course
    private var courseId = 0L
    private var sessionId = 0L
    private var sessionTag = 0
    private var startedAt = 0L
    private var running = false

    private val schedule = CodeSchedule(CODE_PERIOD_MS)
    private val player = UltrasoundPlayer(schedule)
    private lateinit var call: Advertiser
    private lateinit var scanner: Scanner
    private lateinit var matcher: BeaconMatcher
    private lateinit var board: AckBoard

    private val lock = Any()
    private val seen = HashMap<Int, Seen>()
    private var unknownBeacons = 0
    private var roster: List<RosterEntry> = emptyList()
    private var marks: Map<Long, String> = emptyMap()

    private val ui = mutableStateOf(AttendanceUi("", false, "", 0, 0, 0, emptyList(), emptyList(), "", 0))
    private var problem: String? = null
    private val inboxChanged: () -> Unit = { refresh() }
    private var inboxHeld = false

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            val idx = schedule.indexAt(now)
            matcher.addCode(schedule.codeAt(now))
            val epoch = idx and 0xFF
            val page = board.nextPage(now)
            call.update(Wire.call(Wire.Call(Teacher.tag(this@AttendanceActivity), sessionTag, epoch, page, board.bits(page, epoch))))
            main.postDelayed(this, PAGE_MS)
        }
    }

    private val uiTick = object : Runnable {
        override fun run() {
            refresh()
            if (running) main.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        db = Db(this)
        courseId = intent.getLongExtra(CourseActivity.EXTRA_COURSE, 0)
        course = db.course(courseId) ?: return finish()
        if (course.archived) return finish()
        call = Advertiser(this)
        scanner = Scanner(this, Wire.BEACON_PREFIX) { uuid, rssi, now, _ -> onBeacon(uuid, rssi, now) }

        ui.value = ui.value.copy(course = course.name)
        setAppContent {
            AttendanceScreen(
                ui.value,
                onBack = { if (running) end() else finish() },
                onStudent = { id -> roster.firstOrNull { it.student.id == id }?.let { manual(it) } },
                onEnd = { if (running) end() else finish() },
                onHeadcount = { headcount() },
                onLeave = { startActivity(android.content.Intent(this, LeaveReviewActivity::class.java)) },
            )
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (running) end() else finish()
            }
        })
        start()
    }

    override fun onDestroy() {
        if (running) end(confirm = false)
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }


    private fun start() {
        val problems = Perms.problems(this, mic = false)
        if (problems.isNotEmpty()) {
            problem = problems.joinToString("\n")
            refresh()
            Perms.request(this, mic = false)
            return
        }
        roster = db.roster(courseId)
        val secrets = roster.filter { it.secret != null }.associate { it.student.id.toInt() to it.secret!! }
        sessionTag = EcKeys.randomInt()
        startedAt = System.currentTimeMillis()
        sessionId = db.startSession(courseId, sessionTag, startedAt)
        matcher = BeaconMatcher(sessionTag, secrets)
        board = AckBoard(sessionTag, secrets)
        schedule.start(startedAt)
        matcher.addCode(schedule.codeAt(startedAt))
        running = true
        player.start()
        call.start(Wire.call(Wire.Call(Teacher.tag(this), sessionTag, 0, 0, board.bits(0, 0))))
        scanner.start()
        LeaveInbox.acquire(this, inboxChanged)
        inboxHeld = true
        main.post(tick)
        main.post(uiTick)
    }

    private fun onBeacon(uuid: java.util.UUID, rssi: Int, now: Long) {
        val tag = Wire.beaconTag(uuid) ?: return
        val index = matcher.match(tag)
        synchronized(lock) {
            if (index == null) {
                unknownBeacons++
                return
            }
            if (rssi < course.rssiLimit) return
            val s = seen.getOrPut(index) { Seen(now) }
            s.count++
            s.bestRssi = maxOf(s.bestRssi, rssi)
            // Two sightings at least half a second apart (CHK-9, kept short for Phase 1).
            if (!s.marked && s.count >= 2 && now - s.firstSeen >= 500) {
                s.marked = true
                val late = now - startedAt > course.lateAfterMin * 60_000L
                db.markDetected(sessionId, index.toLong(), if (late) "late" else "present", s.firstSeen, s.bestRssi)
                board.acknowledge(index, now)
            }
        }
    }

    private fun refresh() {
        marks = if (sessionId != 0L) db.attendance(sessionId) else emptyMap()
        val present = marks.values.count { it == "present" }
        val late = marks.values.count { it == "late" }
        val noPhone = roster.count { it.secret == null }
        val elapsed = (System.currentTimeMillis() - startedAt) / 1000
        val notices = ArrayList<Pair<String, Tone>>()
        problem?.let { notices += it to Tone.ERROR }
        if (noPhone > 0) notices += "$noPhone without a registered phone. Mark them by hand." to Tone.WARNING
        player.error?.let { notices += "Classroom sound problem: $it" to Tone.ERROR }
        if (call.status.startsWith("failed")) notices += "Attendance signal ${call.status}" to Tone.ERROR
        val order = roster.sortedWith(compareBy({ marks[it.student.id] != null }, { it.student.name }))
        val rows = order.map { e ->
            val m = marks[e.student.id]
            val mark = when (m) {
                "present" -> Mark.PRESENT
                "late" -> Mark.LATE
                "absent" -> Mark.ABSENT
                "excused" -> Mark.EXCUSED
                else -> Mark.NONE
            }
            val detail = e.student.collegeId + if (e.secret == null) ", no phone" else ""
            Line(e.student.id, e.student.name, detail, mark)
        }
        ui.value = ui.value.copy(
            running = running,
            elapsed = String.format("%d:%02d", elapsed / 60, elapsed % 60),
            present = present, late = late, total = roster.size,
            students = rows, notices = notices,
            status = "Signal ${call.status}, sound ${player.error ?: "playing"}, unknown beacons $unknownBeacons, leave inbox ${LeaveInbox.status}",
            leaveWaiting = db.leaves(onlyPending = true).size,
        )
    }

    private fun manual(e: RosterEntry) {
        val statuses = listOf("present", "late", "absent")
        Ui.choose(this, e.student.name, listOf("Present", "Late", "Absent")) { s ->
            val reasons = listOf("No smartphone", "Phone broken or out of battery", "Check-in failed", "Other")
            Ui.choose(this, "Reason", reasons) { r ->
                db.markManual(sessionId, e.student.id, statuses[s], reasons[r])
                if (s != 2) board.acknowledge(e.student.id.toInt(), System.currentTimeMillis())
                refresh()
            }
        }
    }

    private fun headcount() {
        Ui.ask(this, "Headcount", "How many students are in the room?") { n ->
            val count = n.toIntOrNull() ?: return@ask
            val marked = marks.values.count { it == "present" || it == "late" }
            db.audit("headcount", "session=$sessionId counted=$count marked=$marked")
            val msg = if (count >= marked) "Counted $count, marked $marked." else
                "Counted $count but $marked are marked present. Someone may be marked without being here."
            Ui.confirm(this, "Headcount", msg) {}
        }
    }

    private fun end(confirm: Boolean = true) {
        if (!running) return finish()
        val stop = {
            running = false
            scanner.stop()
            call.stop()
            player.stop()
            if (inboxHeld) LeaveInbox.release(inboxChanged)
            inboxHeld = false
            db.endSession(sessionId, courseId)
            refresh()
        }
        if (confirm) {
            Ui.confirm(this, "End session?", "Students not marked will be recorded as absent.", "End") {
                stop()
                finish()
            }
        } else {
            stop()
        }
    }

    companion object {
        const val CODE_PERIOD_MS = 5000L
        const val PAGE_MS = 300L
    }
}
