package att.student

import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.TextView
import att.android.Perms
import att.android.Scanner
import att.android.Ui
import att.core.LeaveDecision
import att.core.Wire
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate

/**
 * Leave requests (LV-1 to LV-5, LV-10): write a request, see its status, and send waiting
 * requests or collect decisions when the teacher's phone is nearby.
 */
class LeavesActivity : Activity() {

    private class Draft(val teacher: TeacherLink, val course: String, val type: String, val from: LocalDate, val to: LocalDate, val reason: String)

    private val main = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private var draft: Draft? = null

    private var scanner: Scanner? = null
    private var secrets: Map<Int, ByteArray> = emptyMap()
    private val inboxes = HashMap<Int, BluetoothDevice>()
    private val done = HashSet<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = Ui.column(this)
        col.addView(Ui.text(this, 20f, bold = true).apply { text = "Leave" })
        col.addView(Ui.button(this, "+ Apply for leave") { start() })
        col.addView(Ui.button(this, "Send and check decisions now") { exchange() })
        status = Ui.text(this, 14f)
        col.addView(status)
        list = Ui.column(this).apply { setPadding(0, 0, 0, 0) }
        col.addView(list)
        Ui.screen(this, col)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        stopScan()
        super.onDestroy()
    }

    private fun refresh() {
        list.removeAllViews()
        val items = Leaves.all(this)
        if (items.isEmpty()) list.addView(Ui.text(this, 14f).apply { text = "No leave requests yet." })
        for (x in items) {
            val days = if (x.sessionTag != 0) "left a session early" else
                if (x.fromDay == x.toDay) LocalDate.ofEpochDay(x.fromDay.toLong()).toString()
                else "${LocalDate.ofEpochDay(x.fromDay.toLong())} to ${LocalDate.ofEpochDay(x.toDay.toLong())}"
            list.addView(Ui.text(this, 14f).apply {
                text = "${x.type} · $days · ${x.teacherName}${if (x.course.isNotBlank()) ", " + x.course else ""}\n  ${x.statusText()}"
            })
        }
    }

    // ---- writing a request: a short series of questions ----

    private fun start() {
        val teachers = Teachers.all(this)
        if (teachers.isEmpty()) {
            status.text = "Register with your teacher first."
            return
        }
        Ui.choose(this, "Which teacher?", teachers.map { it.name }) { ti ->
            val t = teachers[ti]
            val courses = t.courses + "All my courses with ${t.name}"
            Ui.choose(this, "Which course?", courses) { ci ->
                val course = if (ci < t.courses.size) t.courses[ci] else ""
                Ui.choose(this, "Type of leave", TYPES) { ki ->
                    val today = LocalDate.now()
                    Ui.pickDate(this, today) { from ->
                        if (from.isBefore(today.minusDays(MAX_DAYS_LATE))) {
                            status.text = "Leave must be asked for within $MAX_DAYS_LATE days. Speak to your teacher."
                            return@pickDate
                        }
                        Ui.pickDate(this, from) { to0 ->
                            val to = if (to0.isBefore(from)) from else to0
                            Ui.ask(this, "Reason", "A short reason for your teacher") { reason ->
                                draft = Draft(t, course, TYPES[ki], from, to, reason)
                                Ui.choose(this, "Add a photo of a certificate?", listOf("Choose a photo", "No photo")) { pi ->
                                    if (pi == 0) {
                                        startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), PICK_PHOTO)
                                    } else {
                                        save(null)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Deprecated("Activity result API needs AndroidX; the platform callback is enough here")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_PHOTO) return
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            save(null)
            return
        }
        val file = try {
            val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            File(filesDir, "leave-${System.currentTimeMillis()}.jpg").also { it.writeBytes(shrink(bytes)) }
        } catch (e: Exception) {
            status.text = "Could not read the photo: ${e.message}"
            null
        }
        save(file)
    }

    /** Small enough to send over Bluetooth in a few seconds, still readable. */
    private fun shrink(bytes: ByteArray): ByteArray {
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IllegalArgumentException("not an image")
        val scale = minOf(1.0, 1000.0 / maxOf(src.width, src.height))
        val bmp = Bitmap.createScaledBitmap(src, (src.width * scale).toInt().coerceAtLeast(1), (src.height * scale).toInt().coerceAtLeast(1), true)
        var quality = 70
        while (true) {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (out.size() <= MAX_PHOTO_BYTES || quality <= 20) return out.toByteArray()
            quality -= 10
        }
    }

    private fun save(photo: File?) {
        val d = draft ?: return
        draft = null
        Leaves.add(this, LeaveItem(
            Leaves.newId(), d.teacher.tag, d.teacher.name, d.course, d.type,
            d.from.toEpochDay().toInt(), d.to.toEpochDay().toInt(), 0, d.reason, photo?.absolutePath ?: "",
            delivered = false, decision = LeaveDecision.PENDING, countsAs = LeaveDecision.NONE, comment = "", createdAt = System.currentTimeMillis(),
        ))
        status.text = "Saved. It is sent automatically the next time you check in, or tap \"Send and check decisions now\" near your teacher."
        refresh()
    }

    // ---- sending: find a teacher's leave inbox nearby ----

    private fun exchange() {
        val p = Perms.problems(this, mic = false)
        if (p.isNotEmpty()) {
            status.text = p.joinToString("\n")
            Perms.request(this, mic = true)
            return
        }
        Auth.confirm(this, "Send leave requests", onOk = {
            try {
                secrets = Vault.read(this)
            } catch (e: Exception) {
                status.text = e.message
                return@confirm
            }
            done.clear()
            status.text = "Looking for your teacher's phone… It must be taking attendance or have Leave requests open."
            scanner = Scanner(this, Wire.INBOX_PREFIX) { uuid, _, _, result ->
                Wire.parseOpen(Wire.INBOX, uuid)?.let { (tag, _) ->
                    if (tag in secrets && tag !in inboxes && tag !in done) {
                        inboxes[tag] = result.device
                        send(tag, result.device)
                    }
                }
            }.also { it.start() }
            main.postDelayed({
                stopScan()
                if (done.isEmpty()) status.text = "No teacher's phone found nearby. Try again in class."
            }, 30_000)
        }, onFail = { status.text = "Not confirmed: $it" })
    }

    private fun send(tag: Int, device: BluetoothDevice) {
        val teacher = Teachers.byTag(this, tag) ?: return
        val secret = secrets[tag] ?: return
        Thread {
            val msg = try {
                val (sent, decisions) = Leaves.exchange(this, device, teacher, secret)
                "${teacher.name}: $sent sent, $decisions decisions received."
            } catch (e: Exception) {
                inboxes.remove(tag)
                "${teacher.name}: could not connect (${e.message}). Still trying…"
            }
            main.post {
                if (msg.contains("decisions received")) done += tag
                status.text = msg
                refresh()
            }
        }.start()
    }

    private fun stopScan() {
        scanner?.stop()
        scanner = null
        inboxes.clear()
    }

    companion object {
        const val PICK_PHOTO = 5
        const val MAX_DAYS_LATE = 7L
        const val MAX_PHOTO_BYTES = 120_000
        val TYPES = listOf("Medical", "Official duty", "Personal", "Other")
    }
}
