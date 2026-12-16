package att.teacher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import att.android.Perms
import att.android.Ui
import att.core.BeaconFormat

/** Home: teacher name, course registers grouped by semester, leave requests and list sharing. */
class MainActivity : Activity() {

    private lateinit var db: Db
    private lateinit var who: TextView
    private lateinit var problems: TextView
    private lateinit var leaveButton: android.widget.Button
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        db = Db(this)
        val col = Ui.column(this)
        col.addView(Ui.text(this, 22f, bold = true).apply { text = "Attendance — Teacher" })
        who = Ui.text(this, 14f)
        col.addView(who)
        problems = Ui.text(this, 14f, bold = true)
        col.addView(problems)
        val row = Ui.row(this)
        row.addView(Ui.button(this, "Grant permissions") { Perms.request(this, mic = false) }, Ui.weighted())
        row.addView(Ui.button(this, "Change name") { askName() }, Ui.weighted())
        col.addView(row)
        leaveButton = Ui.button(this, "Leave requests") { startActivity(Intent(this, LeaveReviewActivity::class.java)) }
        col.addView(leaveButton)
        col.addView(Ui.button(this, "Receive a student list") { startActivity(Intent(this, ShareReceiveActivity::class.java)) })

        col.addView(Ui.text(this, 18f, bold = true).apply { text = "Course registers" })
        list = Ui.column(this).apply { setPadding(0, 0, 0, 0) }
        col.addView(list)
        val row2 = Ui.row(this)
        row2.addView(Ui.button(this, "+ New semester") {
            Ui.ask(this, "New semester", "For example: Semester 1, 2027") { name ->
                if (name.isNotBlank()) { db.addSemester(name); refresh() }
            }
        }, Ui.weighted())
        row2.addView(Ui.button(this, "+ New course register") { newCourse(null) }, Ui.weighted())
        col.addView(row2)
        Ui.screen(this, col)
        Perms.request(this, mic = false)
        if (Teacher.name(this).isBlank()) askName()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    private fun askName() {
        Ui.ask(this, "Your name", "Shown to students when they register", Teacher.name(this)) {
            if (it.isNotBlank()) Teacher.setName(this, it)
            refresh()
        }
    }

    private fun newCourse(semesterId: Long?) {
        val semesters = db.semesters().filter { !it.archived }
        val create = { sid: Long? ->
            Ui.ask(this, "New course register", "For example: Physics 101, section A") { name ->
                if (name.isNotBlank()) { db.addCourse(name, sid); refresh() }
            }
        }
        if (semesterId != null || semesters.isEmpty()) create(semesterId)
        else Ui.choose(this, "Which semester?", semesters.map { it.name } + "No semester") { i ->
            create(if (i < semesters.size) semesters[i].id else null)
        }
    }

    private fun refresh() {
        val name = Teacher.name(this).ifBlank { "(no name yet)" }
        who.text = "$name  ·  teacher tag ${BeaconFormat.hex(Teacher.tag(this))}"
        val p = Perms.problems(this, mic = false)
        problems.text = if (p.isEmpty()) "" else p.joinToString("\n")
        val waiting = db.leaves(onlyPending = true).size
        leaveButton.text = if (waiting > 0) "Leave requests ($waiting waiting)" else "Leave requests"

        list.removeAllViews()
        val courses = db.courses()
        val semesters = db.semesters().sortedBy { it.archived }
        for (s in semesters) {
            list.addView(Ui.button(this, "▸ ${s.name}" + if (s.archived) "  (archived)" else "") { semesterMenu(s) })
            val inside = courses.filter { it.semesterId == s.id }
            if (inside.isEmpty()) list.addView(Ui.text(this, 13f).apply { text = "    No registers yet." })
            for (c in inside) list.addView(courseButton(c))
        }
        val loose = courses.filter { it.semesterId == null }
        if (loose.isNotEmpty() && semesters.isNotEmpty()) list.addView(Ui.text(this, 15f, bold = true).apply { text = "Not in a semester" })
        for (c in loose) list.addView(courseButton(c))
        if (courses.isEmpty() && semesters.isEmpty()) list.addView(Ui.text(this, 14f).apply {
            text = "Start with a semester, then add a course register for each course you teach."
        })
    }

    private fun courseButton(c: Course) = Ui.button(this, "      ${c.name}") {
        startActivity(Intent(this, CourseActivity::class.java).putExtra(CourseActivity.EXTRA_COURSE, c.id))
    }

    private fun semesterMenu(s: Semester) {
        val options = listOf("New course register here", if (s.archived) "Unarchive" else "Archive (make read-only)")
        Ui.choose(this, s.name, options) { i ->
            when (i) {
                0 -> newCourse(s.id)
                else -> if (s.archived) { db.setArchived(s.id, false); refresh() } else Ui.confirm(this, "Archive ${s.name}?",
                    "Its registers become read-only. They stay in your records and can still be exported.", "Archive") {
                    db.setArchived(s.id, true); refresh()
                }
            }
        }
    }
}
