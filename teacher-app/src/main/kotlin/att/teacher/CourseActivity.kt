package att.teacher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import att.android.Ui
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One course register: roster with phone status, and the actions for that course. */
class CourseActivity : Activity() {

    private lateinit var db: Db
    private var courseId = 0L
    private lateinit var title: TextView
    private lateinit var roster: TextView
    private lateinit var sessions: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Db(this)
        courseId = intent.getLongExtra(EXTRA_COURSE, 0)
        val col = Ui.column(this)
        title = Ui.text(this, 20f, bold = true)
        col.addView(title)

        val r1 = Ui.row(this)
        r1.addView(Ui.button(this, "Start attendance") { open(AttendanceActivity::class.java) }, Ui.weighted())
        r1.addView(Ui.button(this, "Register phones") { open(RegistrationActivity::class.java) }, Ui.weighted())
        col.addView(r1)
        val r2 = Ui.row(this)
        r2.addView(Ui.button(this, "Share attendance (CSV)") {
            val c = db.course(courseId) ?: return@button
            Ui.share(this, "Attendance: ${c.name}", db.courseCsv(courseId))
        }, Ui.weighted())
        r2.addView(Ui.button(this, "Add student") { addStudent() }, Ui.weighted())
        col.addView(r2)
        val r3 = Ui.row(this)
        r3.addView(Ui.button(this, "Settings") { settings() }, Ui.weighted())
        r3.addView(Ui.button(this, "Check audit log") {
            val broken = db.verifyAudit()
            Ui.confirm(this, "Audit log", if (broken == null) "The audit log is intact." else "The audit log was changed outside the app at entry $broken.") {}
        }, Ui.weighted())
        col.addView(r3)

        col.addView(Ui.text(this, 17f, bold = true).apply { text = "Students" })
        roster = Ui.text(this, 13f, mono = true)
        col.addView(roster)
        col.addView(Ui.text(this, 17f, bold = true).apply { text = "Sessions" })
        sessions = Ui.text(this, 13f, mono = true)
        col.addView(sessions)
        Ui.screen(this, col)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun open(cls: Class<*>) = startActivity(Intent(this, cls).putExtra(EXTRA_COURSE, courseId))

    private fun refresh() {
        val c = db.course(courseId) ?: return finish()
        title.text = c.name
        val list = db.roster(courseId)
        val phones = list.count { it.approved }
        val sb = StringBuilder("${list.size} students, $phones with an approved phone\n\n")
        for (e in list) {
            val status = when {
                e.approved -> "phone ok"
                e.pending -> "waiting for approval"
                else -> "no phone"
            }
            sb.append(e.student.name).append(" (").append(e.student.collegeId).append(")\n    ").append(status)
            e.phone?.let { sb.append(", ").append(it) }
            sb.append('\n')
        }
        roster.text = if (list.isEmpty()) "No students yet. Run \"Register phones\" in class, or add students by hand." else sb.toString()

        val fmt = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault())
        val rows = db.sessions(courseId)
        sessions.text = if (rows.isEmpty()) "No sessions yet." else rows.joinToString("\n") {
            fmt.format(Date(it.startedAt)) + "  P ${it.present}  L ${it.late}  A ${it.absent}" + if (it.endedAt == null) "  (open)" else ""
        }
    }

    private fun addStudent() {
        Ui.ask(this, "College ID", "Student's college ID") { id ->
            if (id.isBlank()) return@ask
            Ui.ask(this, "Name", "Student's full name") { name ->
                if (name.isNotBlank()) {
                    db.enroll(courseId, id, name)
                    db.audit("student_added_by_hand", "course=$courseId college_id=$id")
                    refresh()
                }
            }
        }
    }

    private fun settings() {
        val c = db.course(courseId) ?: return
        Ui.ask(this, "Late after (minutes)", "Students first seen after this are late", c.lateAfterMin.toString()) { late ->
            Ui.ask(this, "Signal limit (dBm)", "Ignore phones weaker than this. -100 = off", c.rssiLimit.toString()) { rssi ->
                db.setCourseSettings(courseId, late.toIntOrNull() ?: c.lateAfterMin, rssi.toIntOrNull() ?: c.rssiLimit)
                refresh()
            }
        }
    }

    companion object {
        const val EXTRA_COURSE = "course"
    }
}
