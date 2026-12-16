package att.teacher

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.TextView
import att.android.Advertiser
import att.android.DeviceInfo
import att.android.GattServer
import att.android.Perms
import att.android.Ui
import att.android.UltrasoundPlayer
import att.core.CodeSchedule
import att.core.Derive
import att.core.EcKeys
import att.core.RegistrationRequest
import att.core.RegistrationResponse
import att.core.TeacherInfo
import att.core.Wire
import kotlin.math.abs

/**
 * Registration session (REG-5 to REG-8): the teacher phone opens a GATT server, advertises
 * it, and plays the ultrasound code as proof that a registering phone is in the room.
 * Requests are saved as pending until the teacher approves them.
 */
class RegistrationActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var db: Db
    private var courseId = 0L
    private val schedule = CodeSchedule(5000)
    private val player = UltrasoundPlayer(schedule)
    private lateinit var advertiser: Advertiser
    private var server: GattServer? = null
    private val responses = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    private var sessionTag = 0
    private val events = ArrayList<String>()

    private lateinit var status: TextView
    private lateinit var pending: TextView

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            main.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        db = Db(this)
        courseId = intent.getLongExtra(CourseActivity.EXTRA_COURSE, 0)
        advertiser = Advertiser(this, connectable = true)
        val course = db.course(courseId) ?: return finish()
        if (course.archived) return finish()

        val col = Ui.column(this)
        col.addView(Ui.text(this, 20f, bold = true).apply { text = "Register phones: ${course.name}" })
        col.addView(Ui.text(this, 13f).apply {
            text = "Students open the Student app and tap \"Register with a teacher\". Keep this screen open, " +
                "media volume at maximum. Check faces and ID cards, count the students registering, then approve."
        })
        status = Ui.text(this, 13f, mono = true)
        col.addView(status)
        val row = Ui.row(this)
        row.addView(Ui.button(this, "Approve all") { approveAll() }, Ui.weighted())
        row.addView(Ui.button(this, "One by one") { reviewOne() }, Ui.weighted())
        col.addView(row)
        col.addView(Ui.button(this, "Finish") { finish() })
        col.addView(Ui.text(this, 17f, bold = true).apply { text = "Waiting for approval" })
        pending = Ui.text(this, 14f)
        col.addView(pending)
        Ui.screen(this, col)
        start()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        server?.stop()
        advertiser.stop()
        player.stop()
        super.onDestroy()
    }

    private fun start() {
        val problems = Perms.problems(this, mic = false)
        if (problems.isNotEmpty()) {
            status.text = problems.joinToString("\n")
            Perms.request(this, mic = false)
            return
        }
        if (Teacher.name(this).isBlank()) {
            status.text = "Set your name on the home screen first."
            return
        }
        val course = db.course(courseId) ?: return
        sessionTag = EcKeys.randomInt()
        schedule.start(System.currentTimeMillis())
        val info = TeacherInfo(Teacher.tag(this), Teacher.name(this), course.name, sessionTag)
        server = GattServer(this, Wire.GATT_SERVICE,
            readers = mapOf(
                Wire.GATT_INFO to { _: String -> info.encode() },
                Wire.GATT_RESPONSE to { address: String -> responses[address] },
            ),
            writers = mapOf(
                Wire.GATT_REQUEST to { address: String, message: ByteArray ->
                    val response = try {
                        handle(RegistrationRequest.decode(message))
                    } catch (e: Exception) {
                        main.post { log("Bad request from a phone: ${e.message}") }
                        RegistrationResponse(RegistrationResponse.ERROR, "Request could not be read", info.teacherTag,
                            info.teacherName, info.registerName, -1, ByteArray(0))
                    }
                    responses[address] = response.encode()
                },
            ),
        ).also { if (!it.start()) log("Could not open the Bluetooth server.") }
        advertiser.start(Wire.registrationOpen(Wire.RegistrationOpen(info.teacherTag, sessionTag)))
        player.start()
        db.audit("registration_session_started", "course=$courseId")
        main.post(tick)
    }

    /** Runs on a Bluetooth thread. */
    private fun handle(req: RegistrationRequest): RegistrationResponse {
        val course = db.course(courseId)!!
        fun fail(msg: String): RegistrationResponse {
            main.post { log("Refused ${req.name.ifBlank { "a phone" }}: $msg") }
            return RegistrationResponse(RegistrationResponse.REJECTED, msg, Teacher.tag(this), Teacher.name(this), course.name, -1, ByteArray(0))
        }
        val now = System.currentTimeMillis()
        if (!req.signatureValid()) return fail("signature did not verify")
        if (req.registrationSession != sessionTag) return fail("this registration session has ended")
        if (abs(now - req.timestampMs) > 10 * 60_000) return fail("the phone's clock is wrong; set it to automatic time")
        if (req.collegeId.isBlank() || req.name.isBlank()) return fail("college ID and name are required")

        val heardRoom = schedule.isRecent(req.ultrasoundCode, now, back = 12)
        val student = db.enroll(courseId, req.collegeId.trim(), req.name.trim())
        val ecdh = EcKeys.ephemeral()
        val z = EcKeys.sharedSecret(ecdh.private, EcKeys.publicFrom(req.ecdhPublicKey))
        val secret = Derive.beaconSecret(z, ecdh.public.encoded, req.ecdhPublicKey)
        val kind = db.addRegistration(student.id, req.signingPublicKey, secret, req.phoneModel, heardRoom)
        main.post {
            log("${req.name} (${req.collegeId}) registered" + (if (heardRoom) "" else ", classroom sound NOT heard") +
                when (kind) {
                    Db.PhoneKind.NEW_PHONE -> ", new phone"
                    Db.PhoneKind.SAME_PHONE -> ", same phone as before (approved)"
                    else -> ""
                })
            refresh()
        }
        val msg = when {
            kind == Db.PhoneKind.SAME_PHONE -> "Added to ${course.name}. Your phone was already approved."
            heardRoom -> "Saved. Wait for ${Teacher.name(this)} to approve."
            else -> "Saved, but your phone did not hear the classroom sound. The teacher will check before approving."
        }
        return RegistrationResponse(RegistrationResponse.ACCEPTED, msg, Teacher.tag(this), Teacher.name(this),
            course.name, student.id.toInt(), ecdh.public.encoded)
    }

    private fun approveAll() {
        val list = db.pendingRegistrations(courseId)
        if (list.isEmpty()) return
        val flagged = list.count { !it.heardRoom || it.phoneChange }
        val note = if (flagged > 0) "\n\n$flagged are flagged (no classroom sound or a new phone). Use \"One by one\" to check them." else ""
        Ui.confirm(this, "Approve ${list.size} phones?",
            "Count the students who registered in the room. It should be ${list.size}.$note", "Approve all") {
            db.approve(list.map { it.id })
            log("Approved ${list.size} phones.")
            refresh()
        }
    }

    private fun reviewOne() {
        val list = db.pendingRegistrations(courseId)
        if (list.isEmpty()) return
        Ui.choose(this, "Choose a student", list.map { label(it) }) { i ->
            val p = list[i]
            Ui.choose(this, p.student.name, listOf("Approve", "Reject")) { a ->
                if (a == 0) db.approve(listOf(p.id)) else db.reject(p.id)
                log((if (a == 0) "Approved " else "Rejected ") + p.student.name)
                refresh()
            }
        }
    }

    private fun label(p: PendingRegistration): String =
        "${p.student.name} (${p.student.collegeId}), ${p.phoneModel}" +
            (if (!p.heardRoom) " ⚠ no classroom sound" else "") + (if (p.phoneChange) " ⚠ new phone" else "")

    private fun log(msg: String) {
        events.add(0, msg)
        while (events.size > 8) events.removeAt(events.size - 1)
    }

    private fun refresh() {
        val list = db.pendingRegistrations(courseId)
        status.text = "Bluetooth: ${advertiser.status}, ${server?.connected ?: 0} connected\n" +
            "Classroom sound: " + (player.error ?: "playing") + "\n" +
            "This phone: ${DeviceInfo.model()}\n\n" + events.joinToString("\n")
        pending.text = if (list.isEmpty()) "None." else list.joinToString("\n") { label(it) }
    }
}
