package att.teacher

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import att.android.Ui
import att.android.ui.Mark
import att.android.ui.MenuAction
import att.android.ui.setAppContent
import att.core.Csv
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One past (or still open) session: every student's mark, with changes by hand. */
class SessionActivity : ComponentActivity() {

    private lateinit var db: Db
    private var courseId = 0L
    private var sessionId = 0L
    private var marks: List<SessionMark> = emptyList()
    private val ui = mutableStateOf(SessionUi("", "", false, 0, 0, 0, 0, 0, 0, emptyList()))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Db(this)
        courseId = intent.getLongExtra(CourseActivity.EXTRA_COURSE, 0)
        sessionId = intent.getLongExtra(EXTRA_SESSION, 0)
        setAppContent {
            SessionScreen(ui.value, onBack = { finish() }, onStudent = { id -> marks.firstOrNull { it.student.id == id }?.let { change(it) } },
                menu = listOf(MenuAction("Share this session (CSV)") { share() }))
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val course = db.course(courseId) ?: return finish()
        val s = db.session(sessionId) ?: return finish()
        marks = db.sessionMarks(sessionId, courseId)
        val day = SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault())
        val time = SimpleDateFormat("HH:mm", Locale.getDefault())
        val whenText = day.format(Date(s.startedAt)) + (s.endedAt?.let { " to " + time.format(Date(it)) } ?: "")
        val rows = marks.map { m ->
            val mark = when (m.status) {
                "present" -> if (m.method == "leave") Mark.GRANTED else Mark.PRESENT
                "late" -> Mark.LATE
                "absent" -> Mark.ABSENT
                "excused" -> Mark.EXCUSED
                else -> Mark.NONE
            }
            val how = when {
                m.status == null -> "Not marked yet"
                m.method == "manual" -> "Marked by hand" + (m.reason?.let { ": ${it.lowercase()}" } ?: "")
                m.method == "leave" -> if (m.status == "excused") "On leave" else "Attendance granted (leave)"
                m.method == "beacon" && m.firstSeen != null -> "Checked in " + time.format(Date(m.firstSeen))
                m.status == "absent" -> "Not detected"
                else -> ""
            }
            Line(m.student.id, m.student.name, "${m.student.collegeId}. $how", mark)
        }
        ui.value = SessionUi(
            course.name, whenText, s.endedAt == null,
            present = marks.count { it.status == "present" },
            late = marks.count { it.status == "late" },
            absent = marks.count { it.status == "absent" },
            excused = marks.count { it.status == "excused" },
            notMarked = marks.count { it.status == null },
            total = marks.size,
            students = rows,
        )
    }

    /** TCH-5: the teacher corrects a mark after the class; always logged with a reason. */
    private fun change(m: SessionMark) {
        val statuses = listOf("present", "late", "absent", "excused")
        Ui.choose(this, m.student.name, listOf("Present", "Late", "Absent", "Excused")) { s ->
            val reasons = listOf("No smartphone", "Phone broken or out of battery", "Check-in failed", "Corrected after class", "Other")
            Ui.choose(this, "Reason", reasons) { r ->
                db.markManual(sessionId, m.student.id, statuses[s], reasons[r])
                refresh()
            }
        }
    }

    private fun share() {
        val u = ui.value
        val sb = StringBuilder(Csv.row("college_id", "name", "status", "how")).append('\n')
        for (m in marks) {
            val line = u.students.first { it.id == m.student.id }
            sb.append(Csv.row(m.student.collegeId, m.student.name, m.status ?: "", line.detail?.substringAfter(". ") ?: "")).append('\n')
        }
        Ui.share(this, "Attendance: ${u.course}, ${u.when_}", sb.toString())
    }

    companion object {
        const val EXTRA_SESSION = "session"
    }
}
