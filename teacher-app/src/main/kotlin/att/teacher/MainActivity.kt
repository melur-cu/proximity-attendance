package att.teacher

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import att.android.Perms
import att.android.Ui
import att.core.BeaconFormat

/** Home: teacher name and the list of course registers. */
class MainActivity : Activity() {

    private lateinit var db: Db
    private lateinit var who: TextView
    private lateinit var problems: TextView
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
        col.addView(Ui.text(this, 18f, bold = true).apply { text = "Course registers" })
        list = Ui.column(this).apply { setPadding(0, 0, 0, 0) }
        col.addView(list)
        col.addView(Ui.button(this, "+ New course register") {
            Ui.ask(this, "New course register", "For example: Physics 101, Semester 1, 2027") { name ->
                if (name.isNotBlank()) {
                    db.addCourse(name)
                    refresh()
                }
            }
        })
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

    private fun refresh() {
        val name = Teacher.name(this).ifBlank { "(no name yet)" }
        who.text = "$name  ·  teacher tag ${BeaconFormat.hex(Teacher.tag(this))}"
        val p = Perms.problems(this, mic = false)
        problems.text = if (p.isEmpty()) "" else p.joinToString("\n")
        list.removeAllViews()
        val courses = db.courses()
        if (courses.isEmpty()) list.addView(Ui.text(this, 14f).apply { text = "No course registers yet." })
        for (c in courses) {
            list.addView(Ui.button(this, c.name) {
                startActivity(Intent(this, CourseActivity::class.java).putExtra(CourseActivity.EXTRA_COURSE, c.id))
            })
        }
    }
}
