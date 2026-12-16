package att.teacher

import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothDevice
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import att.android.Advertiser
import att.android.GattClient
import att.android.GattServer
import att.android.Perms
import att.android.Scanner
import att.android.Ui
import att.core.EcKeys
import att.core.Share
import att.core.Wire
import java.util.concurrent.ConcurrentHashMap

/**
 * Sends a course's student list to another teacher's phone nearby (SHR-1 to SHR-5).
 * Both phones show a 6-digit code; the list is sent only after this teacher confirms it matches.
 */
class ShareSendActivity : Activity() {

    private class Receiver(val address: String, val code: String, val key: ByteArray)

    private val main = Handler(Looper.getMainLooper())
    private lateinit var db: Db
    private var courseId = 0L
    private var students: List<Share.Student> = emptyList()
    private val ecdh = EcKeys.ephemeral()
    private val receivers = ConcurrentHashMap<String, Receiver>()
    private val ready = ConcurrentHashMap<String, ByteArray>()
    private var server: GattServer? = null
    private lateinit var advertiser: Advertiser

    private lateinit var status: TextView
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        db = Db(this)
        courseId = intent.getLongExtra(CourseActivity.EXTRA_COURSE, 0)
        val course = db.course(courseId) ?: return finish()
        advertiser = Advertiser(this, connectable = true)
        val col = Ui.column(this)
        col.addView(Ui.text(this, 20f, bold = true).apply { text = "Share list: ${course.name}" })
        col.addView(Ui.text(this, 13f).apply {
            text = "On the other teacher's phone: Teacher app → Receive a student list. " +
                "Their phone appears below with a code. Send only if both phones show the same code."
        })
        status = Ui.text(this, 14f)
        col.addView(status)
        list = Ui.column(this).apply { setPadding(0, 0, 0, 0) }
        col.addView(list)
        col.addView(Ui.button(this, "Finish") { finish() })
        Ui.screen(this, col)

        val roster = db.roster(courseId)
        if (roster.isEmpty()) {
            status.text = "This register has no students to share."
            return
        }
        Ui.chooseMany(this, "Students to share", roster.map { "${it.student.name} (${it.student.collegeId})" }) { picked ->
            students = picked.map { Share.Student(roster[it].student.collegeId, roster[it].student.name) }
            start(course)
        }
    }

    override fun onDestroy() {
        server?.stop()
        advertiser.stop()
        super.onDestroy()
    }

    private fun start(course: Course) {
        val p = Perms.problems(this, mic = false)
        if (p.isNotEmpty()) {
            status.text = p.joinToString("\n")
            Perms.request(this, mic = false)
            return
        }
        val pub = ecdh.public.encoded
        val info = Share.Info(Teacher.name(this), course.name, students.size, pub)
        server = GattServer(this, Wire.SHARE_SERVICE,
            readers = mapOf(
                Wire.SHARE_INFO to { _: String -> info.encode() },
                Wire.SHARE_READ to { address: String -> ready[address] },
            ),
            writers = mapOf(
                Wire.SHARE_WRITE to { address: String, theirPub: ByteArray ->
                    val z = EcKeys.sharedSecret(ecdh.private, EcKeys.publicFrom(theirPub))
                    receivers[address] = Receiver(address, Share.code(z, pub, theirPub), Share.key(z, pub, theirPub))
                    main.post { refresh() }
                    Unit
                },
            ),
        ).also { it.start() }
        advertiser.start(Wire.open(Wire.SHARE, Teacher.tag(this), EcKeys.randomInt()))
        status.text = "Ready to send ${students.size} students. Waiting for the other phone…"
    }

    private fun refresh() {
        list.removeAllViews()
        for (r in receivers.values) {
            val sent = ready.containsKey(r.address)
            list.addView(Ui.button(this, if (sent) "Sent to phone with code ${r.code}" else "Phone with code ${r.code}: tap if it matches") {
                if (!sent) {
                    Ui.confirm(this, "Code ${r.code}", "Does the other phone show exactly ${r.code}?", "Yes, send") {
                        ready[r.address] = Share.seal(r.key, Teacher.name(this), db.course(courseId)?.name ?: "", students)
                        db.audit("list_shared", "course=$courseId students=${students.size} code=${r.code}")
                        refresh()
                    }
                }
            })
        }
    }
}

/** Receives a student list from another teacher's phone and saves it into a register. */
class ShareReceiveActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var db: Db
    private lateinit var scanner: Scanner
    private val found = LinkedHashMap<Int, BluetoothDevice>()
    @Volatile private var busy = false

    private lateinit var status: TextView
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        db = Db(this)
        scanner = Scanner(this, Wire.SHARE_PREFIX) { uuid, _, _, result ->
            Wire.parseOpen(Wire.SHARE, uuid)?.let { (tag, _) ->
                if (tag != Teacher.tag(this) && tag !in found) {
                    found[tag] = result.device
                    main.post { refresh() }
                }
            }
        }
        val col = Ui.column(this)
        col.addView(Ui.text(this, 20f, bold = true).apply { text = "Receive a student list" })
        col.addView(Ui.text(this, 13f).apply { text = "The other teacher opens a course → Share list with a teacher." })
        status = Ui.text(this, 14f)
        col.addView(status)
        list = Ui.column(this).apply { setPadding(0, 0, 0, 0) }
        col.addView(list)
        Ui.screen(this, col)
    }

    override fun onResume() {
        super.onResume()
        val p = Perms.problems(this, mic = false)
        if (p.isNotEmpty()) {
            status.text = p.joinToString("\n")
            Perms.request(this, mic = false)
            return
        }
        scanner.start()
        refresh()
    }

    override fun onPause() {
        scanner.stop()
        super.onPause()
    }

    private fun refresh() {
        if (busy) return
        status.text = if (found.isEmpty()) "Looking for a teacher sharing a list…" else "Tap the teacher's phone:"
        list.removeAllViews()
        for ((tag, device) in found) list.addView(Ui.button(this, "Teacher phone ${att.core.BeaconFormat.hex(tag)}") { connect(device) })
    }

    private fun connect(device: BluetoothDevice) {
        busy = true
        list.removeAllViews()
        status.text = "Connecting…"
        Thread {
            val client = GattClient(this, device)
            try {
                client.connect(Wire.SHARE_SERVICE)
                val info = Share.Info.decode(client.read(Wire.SHARE_INFO))
                val mine = EcKeys.ephemeral()
                val myPub = mine.public.encoded
                client.writeMessage(Wire.SHARE_WRITE, myPub)
                val z = EcKeys.sharedSecret(mine.private, EcKeys.publicFrom(info.senderPublicKey))
                val code = Share.code(z, info.senderPublicKey, myPub)
                val key = Share.key(z, info.senderPublicKey, myPub)
                main.post { confirm(client, info, code, key) }
            } catch (e: Exception) {
                client.close()
                main.post { fail("Could not connect: ${e.message}") }
            }
        }.start()
    }

    private fun confirm(client: GattClient, info: Share.Info, code: String, key: ByteArray) {
        AlertDialog.Builder(this)
            .setTitle("Code $code")
            .setMessage("${info.teacherName} is sending ${info.count} students from ${info.courseName}.\n\n" +
                "Check that their phone shows exactly $code, then they tap \"Yes, send\".")
            .setCancelable(false)
            .setPositiveButton("It matches") { _, _ -> receive(client, key) }
            .setNegativeButton("It does not match") { _, _ -> client.close(); fail("Cancelled: the codes did not match.") }
            .show()
        status.text = "Code $code. Waiting for the other teacher to send…"
    }

    private fun receive(client: GattClient, key: ByteArray) {
        Thread {
            try {
                val sealed = client.readWhenReady(Wire.SHARE_READ, attempts = 120, pauseMs = 500)
                client.close()
                val opened = Share.open(key, sealed) ?: throw java.io.IOException("nothing received, or it did not decrypt")
                main.post { save(opened.first, opened.second, opened.third) }
            } catch (e: Exception) {
                client.close()
                main.post { fail("Not received: ${e.message}") }
            }
        }.start()
    }

    private fun save(from: String, courseName: String, students: List<Share.Student>) {
        val courses = db.courses().filter { !it.archived }
        val options = listOf("New register: $courseName") + courses.map { it.name }
        Ui.choose(this, "Save ${students.size} students into", options) { i ->
            val target = if (i == 0) db.addCourse(courseName) else courses[i - 1].id
            var added = 0
            for (s in students) {
                val before = db.roster(target).any { it.student.collegeId == s.collegeId }
                db.enroll(target, s.collegeId, s.name)
                if (!before) added++
            }
            db.audit("list_received", "from=$from course=$courseName into=$target students=${students.size} added=$added")
            busy = false
            status.text = "Saved: $added new students, ${students.size - added} already there. " +
                "They register their phones with you in your first class."
            found.clear()
        }
    }

    private fun fail(msg: String) {
        busy = false
        status.text = msg
        main.postDelayed({ refresh() }, 3000)
    }
}
