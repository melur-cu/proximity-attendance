package att.teacher

import android.app.AlertDialog
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import att.android.ui.Mark
import att.android.ui.setAppContent
import android.bluetooth.BluetoothDevice
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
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
class ShareSendActivity : ComponentActivity() {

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
    private val ui = mutableStateOf(ShareUi("Share list", null,
        "On the other teacher's phone: Teacher app, menu, Receive a student list. Their phone appears below with a code. " +
            "Send only if both phones show the same code.", null, false, emptyList()))
    private val rowAddress = HashMap<Long, String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        db = Db(this)
        courseId = intent.getLongExtra(CourseActivity.EXTRA_COURSE, 0)
        val course = db.course(courseId) ?: return finish()
        advertiser = Advertiser(this, connectable = true)
        ui.value = ui.value.copy(subtitle = course.name)
        setAppContent { ShareScreen(ui.value, onBack = { finish() }, onRow = { id -> rowAddress[id]?.let { confirmSend(it) } }) }

        val roster = db.roster(courseId)
        if (roster.isEmpty()) {
            ui.value = ui.value.copy(status = "This register has no students to share.")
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
            ui.value = ui.value.copy(status = p.joinToString("\n"))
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
        ui.value = ui.value.copy(status = "Ready to send ${students.size} students. Waiting for the other phone.", busy = true)
    }

    private fun refresh() {
        rowAddress.clear()
        val rows = receivers.values.mapIndexed { n, r ->
            rowAddress[n.toLong()] = r.address
            val sent = ready.containsKey(r.address)
            Line(n.toLong(), "Code ${r.code}", if (sent) "Sent" else "Tap if the other phone shows the same code",
                if (sent) Mark.OK else Mark.WAITING)
        }
        ui.value = ui.value.copy(rows = rows)
    }

    private fun confirmSend(address: String) {
        val r = receivers[address] ?: return
        if (ready.containsKey(address)) return
        Ui.confirm(this, "Code ${r.code}", "Does the other phone show exactly ${r.code}?", "Yes, send") {
            ready[address] = Share.seal(r.key, Teacher.name(this), db.course(courseId)?.name ?: "", students)
            db.audit("list_shared", "course=$courseId students=${students.size} code=${r.code}")
            ui.value = ui.value.copy(status = "Sent ${students.size} students.", busy = false)
            refresh()
        }
    }
}

/** Receives a student list from another teacher's phone and saves it into a register. */
class ShareReceiveActivity : ComponentActivity() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var db: Db
    private lateinit var scanner: Scanner
    private val found = LinkedHashMap<Int, BluetoothDevice>()
    @Volatile private var busy = false
    private val ui = mutableStateOf(ShareUi("Receive a student list", null,
        "The other teacher opens a course, then menu, Share list with a teacher.", null, true, emptyList()))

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
        setAppContent {
            ShareScreen(ui.value, onBack = { finish() }, onRow = { tag -> found[tag.toInt()]?.let { connect(it) } })
        }
    }

    override fun onResume() {
        super.onResume()
        val p = Perms.problems(this, mic = false)
        if (p.isNotEmpty()) {
            say(p.joinToString("\n"), false)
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

    private fun say(text: String?, working: Boolean) {
        ui.value = ui.value.copy(status = text, busy = working)
    }

    private fun refresh() {
        if (busy) return
        ui.value = ui.value.copy(
            status = if (found.isEmpty()) "Looking for a teacher sharing a list." else "Tap the teacher's phone.",
            busy = found.isEmpty(),
            rows = found.keys.map { Line(it.toLong(), "Teacher phone ${att.core.BeaconFormat.hex(it)}", "Sharing a list nearby") },
        )
    }

    private fun connect(device: BluetoothDevice) {
        busy = true
        ui.value = ui.value.copy(rows = emptyList())
        say("Connecting.", true)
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
        say("Code $code. Waiting for the other teacher to send.", true)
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
            say("Saved: $added new students, ${students.size - added} already there. " +
                "They register their phones with you in your first class.", false)
            found.clear()
        }
    }

    private fun fail(msg: String) {
        busy = false
        say(msg, false)
        main.postDelayed({ refresh() }, 3000)
    }
}
